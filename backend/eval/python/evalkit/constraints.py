"""Kiểm tra ràng buộc xác định (không dùng LLM) cho nội dung sinh ra và câu trả lời QA."""
from __future__ import annotations

import re
import unicodedata

# Chữ cái có dấu đặc trưng tiếng Việt (sau NFC).
_VI_CHARS = set("ăâđêôơưàảãáạằẳẵắặầẩẫấậèẻẽéẹềểễếệìỉĩíịòỏõóọồổỗốộờởỡớợùủũúụừửữứựỳỷỹýỵ")
_MD_PATTERNS = [
    (re.compile(r"^\s{0,3}#{1,6}\s", re.M), "markdown heading (#)"),
    (re.compile(r"\*\*[^*\n]+\*\*"), "bold (**)"),
    (re.compile(r"^\s*[-*]\s+\S", re.M), "markdown bullet (- or *)"),
    (re.compile(r"```"), "code fence"),
    (re.compile(r"^\s*>\s", re.M), "block quote (>)"),
]


def vietnamese_ratio(text: str) -> float:
    letters = [c for c in unicodedata.normalize("NFC", text.lower()) if c.isalpha()]
    return sum(1 for c in letters if c in _VI_CHARS) / len(letters) if letters else 0.0


def detect_language(text: str) -> str:
    # Văn bản tiếng Việt có dấu thường có >10% chữ cái mang dấu; tiếng Anh ~0%.
    ratio = vietnamese_ratio(text)
    if ratio >= 0.03:
        return "vi"
    if ratio <= 0.005:
        return "en"
    return "unknown"


def check_constraint(constraint: dict, text: str) -> dict:
    kind = constraint["type"]
    if kind == "language":
        found = detect_language(text)
        return {"type": kind, "passed": found == constraint["value"], "detail": f"expected {constraint['value']}, detected {found}"}
    if kind == "no_markdown":
        problems = [name for pattern, name in _MD_PATTERNS if pattern.search(text)]
        return {"type": kind, "passed": not problems, "detail": ", ".join(problems) or "ok"}
    if kind == "must_mention":
        normalized = unicodedata.normalize("NFC", text).lower()
        missing = [v for v in constraint["values"] if unicodedata.normalize("NFC", v).lower() not in normalized]
        return {"type": kind, "passed": not missing, "detail": "missing: " + ", ".join(missing) if missing else "ok"}
    if kind == "numbered_sections":
        headings = re.findall(r"^\s*(\d+)\.\s+(\S.*)$", text, re.M)
        has_conclusion = bool(headings) and bool(re.search(r"conclusion|kết luận", headings[-1][1], re.I))
        passed = len(headings) >= 2 and has_conclusion
        return {"type": kind, "passed": passed,
                "detail": f"{len(headings)} numbered headings, ends with conclusion: {has_conclusion}"}
    return {"type": kind, "passed": None, "detail": "unknown constraint type"}


def check_all(constraints: list[dict], text: str) -> list[dict]:
    return [check_constraint(c, text or "") for c in constraints]


# Cụm từ cho thấy câu trả lời từ chối vì thiếu thông tin — chỉ dùng làm tín hiệu phụ, judge là chính.
_ABSTAIN = [
    "không đủ thông tin", "không có thông tin", "không tìm thấy", "không đề cập", "không nêu", "không được đề cập",
    "chưa có thông tin", "không chứa thông tin", "không chứa đủ", "không có đủ", "không có dữ liệu",
    "tài liệu không", "đoạn trích không",
    "not contain", "does not mention", "do not mention", "doesn't mention", "no information", "not provided",
    "insufficient", "not enough information", "cannot find", "can't find", "not specified", "not available",
]


def looks_like_abstention(answer: str | None) -> bool:
    text = unicodedata.normalize("NFC", (answer or "")).lower()
    return any(phrase in text for phrase in _ABSTAIN)
