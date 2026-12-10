"""Kiểm tra dataset trước khi chạy (không gọi API, chỉ dùng thư viện chuẩn).

- Đủ trường bắt buộc, id không trùng, giá trị enum hợp lệ.
- Mọi doc_id có trong corpus manifest.
- Mọi trích dẫn bằng chứng (evidence.quote) xuất hiện nguyên văn (sau chuẩn hoá) trong văn bản đã
  trích xuất bằng chính extractor của ứng dụng (corpus/<v>/extracted/<doc>.pages.txt, tạo bởi
  component "extract" của Java runner).
"""
from __future__ import annotations

from collections import Counter

from . import paths
from .jsonio import read_json, read_jsonl
from .textnorm import normalize

INTENTS = {"DOCUMENT_QA", "SUMMARY", "GENERAL_CHAT", "CONVERSATION_SUMMARY"}
QA_CATEGORIES = {"factual", "multi_evidence", "table_numeric", "multi_section", "unanswerable"}
GEN_TYPES = {"EMAIL", "REPORT", "SUMMARY", "FORM"}


def _corpus_text(corpus_version: str) -> dict[str, str]:
    manifest = read_json(paths.corpus_dir(corpus_version) / "manifest.json")
    texts = {}
    for doc in manifest["documents"]:
        extracted = paths.corpus_dir(corpus_version) / "extracted" / f"{doc['doc_id']}.pages.txt"
        texts[doc["doc_id"]] = normalize(extracted.read_text(encoding="utf-8")) if extracted.exists() else None
    return texts


def _check_evidence(case_id: str, evidence: list[dict], texts: dict, errors: list[str]) -> None:
    for i, ev in enumerate(evidence):
        doc = ev.get("doc_id")
        if doc not in texts:
            errors.append(f"{case_id}: evidence[{i}] unknown doc_id {doc!r}")
            continue
        if texts[doc] is None:
            errors.append(f"{case_id}: corpus text for {doc!r} not extracted yet (run the Java 'extract' component)")
            continue
        if normalize(ev.get("quote")) not in texts[doc]:
            errors.append(f"{case_id}: evidence[{i}] quote not found verbatim in {doc!r}: {ev.get('quote')[:80]!r}")


def validate(dataset_version: str = "v1", corpus_version: str = "v1") -> dict:
    texts = _corpus_text(corpus_version)
    directory = paths.dataset_dir(dataset_version)
    report: dict[str, dict] = {}

    def common(name: str, rows: list[dict], required: list[str]) -> list[str]:
        errors = []
        dupes = [k for k, v in Counter(r.get("id") for r in rows).items() if v > 1]
        if dupes:
            errors.append(f"duplicate ids: {dupes}")
        for row in rows:
            missing = [f for f in required if f not in row or row[f] in (None, "")]
            if missing:
                errors.append(f"{row.get('id')}: missing {missing}")
        return errors

    qa = read_jsonl(directory / "document_qa.jsonl")
    errors = common("document_qa", qa, ["id", "question", "category", "difficulty", "reference_answer", "attached_docs"])
    for row in qa:
        if row["category"] not in QA_CATEGORIES:
            errors.append(f"{row['id']}: bad category {row['category']}")
        if row.get("answerable") and not row.get("evidence"):
            errors.append(f"{row['id']}: answerable case without evidence")
        for doc in row["attached_docs"]:
            if doc not in texts:
                errors.append(f"{row['id']}: unknown attached doc {doc}")
        _check_evidence(row["id"], row.get("evidence", []), texts, errors)
    report["document_qa"] = {"cases": len(qa), "smoke": sum(1 for r in qa if r.get("smoke")),
                             "by_category": dict(Counter(r["category"] for r in qa)), "errors": errors}

    intents = read_jsonl(directory / "intent_classification.jsonl")
    errors = common("intent", intents, ["id", "message", "expected_intent"])
    errors += [f"{r['id']}: bad label {r['expected_intent']}" for r in intents if r["expected_intent"] not in INTENTS]
    report["intent_classification"] = {"cases": len(intents), "smoke": sum(1 for r in intents if r.get("smoke")),
                                       "by_label": dict(Counter(r["expected_intent"] for r in intents)),
                                       "errors": errors}

    rewrites = read_jsonl(directory / "question_rewriting.jsonl")
    errors = common("rewrite", rewrites, ["id", "history", "question", "reference_rewrite", "attached_docs"])
    for row in rewrites:
        _check_evidence(row["id"], row.get("evidence", []), texts, errors)
    report["question_rewriting"] = {"cases": len(rewrites), "smoke": sum(1 for r in rewrites if r.get("smoke")),
                                    "by_type": dict(Counter(r.get("rewrite_type") for r in rewrites)),
                                    "errors": errors}

    generation = read_jsonl(directory / "content_generation.jsonl")
    errors = common("generation", generation, ["id", "type", "input", "criteria"])
    for row in generation:
        if row["type"] not in GEN_TYPES:
            errors.append(f"{row['id']}: bad type {row['type']}")
        if row["type"] in ("REPORT", "SUMMARY") and not row.get("source_docs"):
            errors.append(f"{row['id']}: {row['type']} requires source_docs")
        for doc in row.get("source_docs", []):
            if doc not in texts:
                errors.append(f"{row['id']}: unknown source doc {doc}")
        _check_evidence(row["id"], row.get("reference_facts", []), texts, errors)
    report["content_generation"] = {"cases": len(generation), "smoke": sum(1 for r in generation if r.get("smoke")),
                                    "by_type": dict(Counter(r["type"] for r in generation)), "errors": errors}
    return report
