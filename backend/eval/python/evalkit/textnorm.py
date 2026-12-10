"""Chuẩn hoá văn bản dùng chung cho việc đối chiếu bằng chứng (evidence) với chunk.

Quy tắc (cố định để kết quả tái lập được):
  1. Unicode NFC (tránh lệch dấu tiếng Việt dựng sẵn / tổ hợp).
  2. Chữ thường.
  3. Xoá ký tự nhấn mạnh Markdown ** __ ` (không để lại khoảng trắng), thay ký tự cấu trúc | # >
     (bảng/tiêu đề Markdown) và bullet "·" "•" do trích xuất DOCX tạo ra bằng dấu cách.
  4. Gộp mọi khoảng trắng (xuống dòng, tab, nhiều dấu cách) thành một dấu cách.
Ô bảng trong DOCX được trích xuất thành từng dòng, nên sau bước 4 một hàng bảng trở thành chuỗi các ô
cách nhau bởi dấu cách, khớp với cách viết trích dẫn trong dataset.
"""
from __future__ import annotations

import re
import unicodedata

_EMPHASIS = re.compile(r"\*\*|__|`")
_STRUCTURE = re.compile(r"\||#|>|·|•")
_SPACES = re.compile(r"\s+")
_WORD = re.compile(r"\w+", re.UNICODE)


def normalize(text: str | None) -> str:
    if not text:
        return ""
    text = unicodedata.normalize("NFC", text).lower()
    text = _EMPHASIS.sub("", text)
    text = _STRUCTURE.sub(" ", text)
    return _SPACES.sub(" ", text).strip()


def words(text: str | None) -> list[str]:
    return _WORD.findall(normalize(text))


def longest_common_run(a: list[str], b: list[str]) -> int:
    """Độ dài dãy từ liên tiếp chung dài nhất (word-level longest common substring)."""
    if not a or not b:
        return 0
    best = 0
    prev = [0] * (len(b) + 1)
    for i in range(1, len(a) + 1):
        cur = [0] * (len(b) + 1)
        ai = a[i - 1]
        for j in range(1, len(b) + 1):
            if ai == b[j - 1]:
                cur[j] = prev[j - 1] + 1
                if cur[j] > best:
                    best = cur[j]
        prev = cur
    return best
