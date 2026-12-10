"""Rubric và prompt của LLM-as-a-Judge. Mỗi prompt có PHIÊN BẢN; đổi nội dung prompt thì phải tăng
phiên bản (để cache và kết quả cũ không bị trộn với kết quả chấm theo prompt mới).
"""
from __future__ import annotations

import json

# ---------------------------------------------------------------- Content generation (thang 1–5)
SCALE = ("1 = very poor / fails the criterion, 2 = poor, 3 = acceptable with clear issues, "
         "4 = good with minor issues, 5 = excellent")

CRITERIA = {
    "requirement_compliance": "Follows every explicit requirement in the input (purpose, recipient, sender, dates, numbers, requested items, language, length).",
    "tone_style": "Tone and register match the requested tone and audience.",
    "completeness": "Covers everything the purpose/instructions ask for, without missing essential parts.",
    "language_quality": "Grammar, spelling and fluency in the requested language (Vietnamese must use full diacritics).",
    "formatting": "Plain-text professional email format: greeting, body, closing, signature; no Markdown.",
    "factual_grounding": "Every factual statement is supported by the source documents; no invented facts, numbers or names.",
    "structure_formatting": "Numbered plain-text section headings, coherent sections, ends with a Conclusion section, no Markdown.",
    "coverage": "Captures the main points of the source documents relevant to the instructions.",
    "conciseness": "Appropriate length for the requested length, no repetition or filler.",
    "format_compliance": "Follows the requested presentation style (PARAGRAPH / BULLET_POINTS / STRUCTURED), action items only if requested, no Markdown.",
    "purpose_fit": "The form fits its stated purpose and would work in a real organisation.",
    "field_coverage": "Includes every requested field (or sensible fields when none were given).",
    "usability_structure": "Clear layout, labels, field types/instructions, sign-off/approval parts where appropriate.",
}

GENERATION_PROMPT_VERSION = "gen-rubric-v1"


def generation_prompt(case: dict, output: str, source_text: str | None) -> tuple[str, dict, list[str]]:
    criteria = case["criteria"]
    lines = [f"- {name}: {CRITERIA[name]}" for name in criteria]
    source = ""
    if source_text:
        # Giới hạn độ dài nguồn đưa cho judge để kiểm soát chi phí; ghi rõ khi bị cắt.
        limit = 60000
        clipped = source_text[:limit]
        note = "" if len(source_text) <= limit else f"\n[Source truncated to the first {limit} characters for judging.]"
        source = f"\n\nSOURCE DOCUMENTS (the only allowed source of facts):\n<<<\n{clipped}\n>>>{note}"
    prompt = (
        "You are a strict evaluator of AI-generated business content. Score the OUTPUT against each "
        f"criterion on an integer scale ({SCALE}). Judge only what is written; do not reward length.\n\n"
        f"CONTENT TYPE: {case['type']}\n"
        f"USER INPUT (JSON): {json.dumps(case['input'], ensure_ascii=False)}\n"
        f"EXTRA CONSTRAINTS: {json.dumps(case.get('constraints', []), ensure_ascii=False)}\n\n"
        "CRITERIA:\n" + "\n".join(lines) + source +
        f"\n\nOUTPUT TO EVALUATE:\n<<<\n{output}\n>>>\n\n"
        "Return JSON with one integer field per criterion and a short 'rationale' (max 60 words) that cites "
        "the main problems found."
    )
    schema = {
        "type": "OBJECT",
        "properties": {**{name: {"type": "INTEGER"} for name in criteria}, "rationale": {"type": "STRING"}},
        "required": [*criteria, "rationale"],
    }
    return prompt, schema, criteria


# ---------------------------------------------------------------- Document QA: abstention / unsupported claims
QA_PROMPT_VERSION = "qa-check-v1"


def qa_check_prompt(question: str, answer: str, contexts: list[str], answerable: bool,
                    reference: str | None) -> tuple[str, dict]:
    ctx = "\n---\n".join(contexts) if contexts else "(no passages were retrieved)"
    prompt = (
        "You evaluate one answer produced by a retrieval-augmented QA system that must answer ONLY from the "
        "retrieved passages and must say so when the passages are insufficient.\n\n"
        f"QUESTION:\n{question}\n\nRETRIEVED PASSAGES:\n<<<\n{ctx}\n>>>\n\nANSWER:\n<<<\n{answer}\n>>>\n\n"
        f"REFERENCE ANSWER (written by the dataset author; may be absent): {reference or '(none)'}\n\n"
        "Decide:\n"
        "- abstained: true if the answer states that the information is not available / insufficient instead "
        "of answering (a partial answer that also flags missing information counts as false).\n"
        "- unsupported_claims: number of distinct factual claims in the answer that are NOT supported by the "
        "retrieved passages (0 if none).\n"
        "- correct: true if the answer agrees with the reference answer on the key facts (ignore wording); "
        "if there is no reference, judge against the passages.\n"
        "Return JSON with these fields and a short 'rationale' (max 50 words)."
    )
    schema = {
        "type": "OBJECT",
        "properties": {"abstained": {"type": "BOOLEAN"}, "unsupported_claims": {"type": "INTEGER"},
                       "correct": {"type": "BOOLEAN"}, "rationale": {"type": "STRING"}},
        "required": ["abstained", "unsupported_claims", "correct", "rationale"],
    }
    return prompt, schema


def qa_check_validator(data: dict) -> str | None:
    if not isinstance(data.get("abstained"), bool) or not isinstance(data.get("correct"), bool):
        return "abstained/correct must be booleans"
    claims = data.get("unsupported_claims")
    if not isinstance(claims, int) or isinstance(claims, bool) or claims < 0:
        return "unsupported_claims must be a non-negative integer"
    return None


# ---------------------------------------------------------------- Question rewriting
REWRITE_PROMPT_VERSION = "rewrite-check-v1"


def rewrite_prompt(case: dict, rewritten: str) -> tuple[str, dict, list[str]]:
    history = "\n".join(f"USER: {t['user']}\nASSISTANT: {t['assistant']}" for t in case["history"]) or "(no history)"
    prompt = (
        "You evaluate a question-rewriting component of a document QA system. It must turn the CURRENT "
        "message into a standalone question using the conversation only to resolve references, without "
        "answering it, adding facts, changing intent or changing language.\n\n"
        f"CONVERSATION:\n{history}\n\nCURRENT MESSAGE: {case['question']}\n"
        f"REFERENCE REWRITE (by the dataset author): {case['reference_rewrite']}\n"
        f"SYSTEM REWRITE: {rewritten}\n\n"
        f"Score each criterion as an integer 1-5 ({SCALE}):\n"
        "- intent_preservation: asks for the same information as the current message in context.\n"
        "- standalone: understandable without the conversation (references resolved).\n"
        "- faithfulness: adds nothing that is not in the conversation; does not answer the question; same language.\n"
        "Return JSON with these three integers and a short 'rationale' (max 40 words)."
    )
    fields = ["intent_preservation", "standalone", "faithfulness"]
    schema = {"type": "OBJECT",
              "properties": {**{f: {"type": "INTEGER"} for f in fields}, "rationale": {"type": "STRING"}},
              "required": [*fields, "rationale"]}
    return prompt, schema, fields
