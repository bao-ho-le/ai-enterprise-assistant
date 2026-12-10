"""Đánh giá mức liên quan (relevance judgment) giữa chunk truy xuất được và bằng chứng trong dataset.

Ground truth KHÔNG dựa vào chunk id (chunk id đổi khi đổi chunk size / index lại), mà dựa vào
trích dẫn nguyên văn (quote) của từng bằng chứng trong tài liệu gốc.

Một chunk được coi là "bao phủ" (covers) một bằng chứng khi:
  - chunk thuộc đúng tài liệu (doc_id), VÀ
  - (a) văn bản chuẩn hoá của chunk chứa trọn câu trích dẫn chuẩn hoá, HOẶC
  - (b) dãy từ liên tiếp chung dài nhất giữa chunk và trích dẫn >= COVERAGE_RATIO * số từ của trích
        dẫn (mặc định 0.6) — xử lý trường hợp trích dẫn bị cắt ngang ranh giới 2 chunk.
Chunk liên quan (relevant) = chunk bao phủ ít nhất một bằng chứng. Độ liên quan là nhị phân (0/1).
"""
from __future__ import annotations

from .textnorm import longest_common_run, normalize, words

COVERAGE_RATIO = 0.6


def covers(chunk_text: str, chunk_doc: str | None, evidence: dict, ratio: float = COVERAGE_RATIO) -> bool:
    if chunk_doc != evidence.get("doc_id"):
        return False
    quote_norm = normalize(evidence.get("quote"))
    if not quote_norm:
        return False
    if quote_norm in normalize(chunk_text):
        return True
    quote_words = words(evidence.get("quote"))
    if not quote_words:
        return False
    run = longest_common_run(quote_words, words(chunk_text))
    return run >= max(1, int(round(ratio * len(quote_words))))


def judge_hits(hits: list[dict], evidence: list[dict]) -> list[dict]:
    """Gắn cho mỗi hit: relevant (bool) và danh sách chỉ số bằng chứng mà hit bao phủ."""
    judged = []
    for hit in hits:
        covered = [i for i, ev in enumerate(evidence) if covers(hit.get("text", ""), hit.get("doc_id"), ev)]
        judged.append({**hit, "relevant": bool(covered), "covers_evidence": covered})
    return judged
