"""LLM-as-a-Judge dùng Gemini qua SDK google-genai, đầu ra JSON có schema.

Nguyên tắc:
- Model chấm (EVAL_JUDGE_MODEL, mặc định gemini-3.5-flash-lite; gemini-2.5-flash không còn cấp cho tài khoản mới - lỗi 404 ngày 10/12/2026) nên KHÁC model sinh câu trả lời của ứng dụng
  (gemini-3.1-flash-lite) để giảm thiên lệch tự chấm.
- temperature = 0, response_mime_type = application/json + response_schema để Gemini trả đúng cấu trúc.
- Mỗi kết quả được KIỂM TRA (đủ trường, điểm nguyên trong khoảng cho phép); sai thì gọi lại 1 lần, vẫn sai
  thì ghi judge_error và KHÔNG gán điểm (không tự bịa điểm mặc định).
- Cache trên đĩa theo SHA-256 của (model, phiên bản prompt, nội dung prompt): chạy lại báo cáo không tốn
  thêm lượt gọi. Mỗi bản ghi lưu judge_model và judge_prompt_version.
- Giới hạn tốc độ (EVAL_JUDGE_RPM) và thử lại khi 429/503.
Kết quả của judge là đánh giá hỗ trợ, KHÔNG phải ground truth tuyệt đối (xem human_agreement.py).
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import time

from . import paths

DEFAULT_JUDGE_MODEL = "gemini-3.5-flash-lite"


class JudgeError(RuntimeError):
    pass


def judge_model() -> str:
    return os.environ.get("EVAL_JUDGE_MODEL", DEFAULT_JUDGE_MODEL)


def _api_key() -> str:
    key = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY")
    if not key:
        raise JudgeError("Set GEMINI_API_KEY (or GOOGLE_API_KEY) in the environment to run LLM-as-a-Judge.")
    return key


class Judge:
    def __init__(self, model: str | None = None, rpm: int | None = None, max_retries: int = 4):
        self.model = model or judge_model()
        self.rpm = rpm if rpm is not None else int(os.environ.get("EVAL_JUDGE_RPM", "8"))
        self.max_retries = max_retries
        self._client = None
        self._last_call = 0.0
        self.cache_dir = paths.CACHE / "judge"
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self.calls = 0
        self.cache_hits = 0

    def _client_or_create(self):
        if self._client is None:
            from google import genai  # import muộn: các lệnh không cần judge vẫn chạy khi thiếu SDK
            self._client = genai.Client(api_key=_api_key())
        return self._client

    def _pace(self):
        if self.rpm and self.rpm > 0:
            wait = self._last_call + 60.0 / self.rpm - time.monotonic()
            if wait > 0:
                time.sleep(wait)
        self._last_call = time.monotonic()

    def _cache_path(self, prompt_version: str, prompt: str):
        digest = hashlib.sha256(json.dumps([self.model, prompt_version, prompt], ensure_ascii=False).encode("utf-8")).hexdigest()
        return self.cache_dir / f"{digest}.json"

    def evaluate(self, prompt: str, schema: dict, prompt_version: str, validator) -> dict:
        """Trả {"result": dict|None, "judge_error": str|None, "judge_model", "judge_prompt_version", "cached"}."""
        cache_file = self._cache_path(prompt_version, prompt)
        if cache_file.exists():
            self.cache_hits += 1
            cached = json.loads(cache_file.read_text(encoding="utf-8"))
            cached["cached"] = True
            return cached
        from google.genai import types

        last_error = None
        for attempt in range(self.max_retries + 1):
            self._pace()
            try:
                self.calls += 1
                response = self._client_or_create().models.generate_content(
                    model=self.model,
                    contents=prompt,
                    config=types.GenerateContentConfig(
                        temperature=0,
                        response_mime_type="application/json",
                        response_schema=schema,
                    ),
                )
                data = json.loads(response.text)
                problem = validator(data)
                if problem:
                    last_error = f"invalid judge output: {problem}"
                    if attempt >= 1:   # một lần gọi lại cho lỗi định dạng là đủ
                        break
                    continue
                record = {"result": data, "judge_error": None, "judge_model": self.model,
                          "judge_prompt_version": prompt_version, "cached": False}
                cache_file.write_text(json.dumps(record, ensure_ascii=False), encoding="utf-8")
                return record
            except Exception as error:  # noqa: BLE001 - phân loại theo thông báo của API
                message = str(error)
                last_error = message[:500]
                transient = any(code in message for code in ("429", "RESOURCE_EXHAUSTED", "503", "UNAVAILABLE"))
                if not transient or attempt == self.max_retries:
                    break
                match = re.search(r"retry in ([0-9.]+)s", message)
                time.sleep(min(90.0, float(match.group(1)) + 1 if match else 5 * 2 ** attempt))
        return {"result": None, "judge_error": last_error, "judge_model": self.model,
                "judge_prompt_version": prompt_version, "cached": False}


def score_validator(fields: list[str], low: int = 1, high: int = 5):
    """Kiểm tra mỗi trường là số nguyên trong [low, high]."""
    def check(data: dict) -> str | None:
        if not isinstance(data, dict):
            return "not an object"
        for field in fields:
            value = data.get(field)
            if not isinstance(value, int) or isinstance(value, bool) or not low <= value <= high:
                return f"{field}={value!r} is not an integer in [{low}, {high}]"
        return None
    return check
