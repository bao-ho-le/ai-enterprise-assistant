"""Tính chỉ số cho từng thành phần từ kết quả thô của một lượt chạy (results/<run>/).

Mỗi hàm score_* ghi:
  results/<run>/scored/<component>.jsonl   – kết quả từng case kèm điểm
  results/<run>/metrics/<component>.json   – chỉ số tổng hợp
và trả về dict chỉ số tổng hợp. Các hàm dùng LLM (judge, RAGAS) có cờ bật/tắt để chạy được phần
xác định (deterministic) mà không tốn API.
"""
from __future__ import annotations

from collections import Counter, defaultdict
from pathlib import Path

from . import constraints, metrics_retrieval, rubrics, stats
from .jsonio import read_json, write_json, write_jsonl
from .relevance import judge_hits
from .results import corpus_texts, dataset_index, final_rows, successful

INTENT_LABELS = ["DOCUMENT_QA", "SUMMARY", "GENERAL_CHAT", "CONVERSATION_SUMMARY"]


def _dataset_version(rows: list[dict]) -> str:
    versions = {r.get("dataset_version") for r in rows if r.get("dataset_version")}
    if len(versions) > 1:
        raise ValueError(f"Mixed dataset versions in one run: {versions}")
    return versions.pop() if versions else "v1"


def _save(directory: Path, component: str, scored: list[dict], metrics: dict) -> dict:
    write_jsonl(directory / "scored" / f"{component}.jsonl", scored)
    write_json(directory / "metrics" / f"{component}.json", metrics)
    return metrics


def _status_counts(rows: list[dict]) -> dict:
    return dict(Counter(r.get("status") for r in rows))


# ------------------------------------------------------------------------------------------ intent
def score_intent(directory: Path) -> dict:
    rows = final_rows(directory, "intent")
    if not rows:
        return {}
    dataset = dataset_index(_dataset_version(rows), "intent_classification.jsonl")
    ok = successful(rows)
    y_true = [r["expected_intent"] for r in ok]
    y_pred = [r["predicted_intent"] for r in ok]
    from sklearn.metrics import accuracy_score, confusion_matrix, precision_recall_fscore_support

    precision, recall, f1, support = precision_recall_fscore_support(y_true, y_pred, labels=INTENT_LABELS,
                                                                     zero_division=0)
    macro = precision_recall_fscore_support(y_true, y_pred, labels=INTENT_LABELS, average="macro", zero_division=0)
    per_class = {label: {"precision": float(precision[i]), "recall": float(recall[i]), "f1": float(f1[i]),
                         "support": int(support[i])} for i, label in enumerate(INTENT_LABELS)}
    by_difficulty = {}
    for difficulty in sorted({dataset[r["case_id"]].get("difficulty") for r in ok}):
        subset = [r for r in ok if dataset[r["case_id"]].get("difficulty") == difficulty]
        by_difficulty[difficulty] = {"n": len(subset), "accuracy": sum(r["expected_intent"] == r["predicted_intent"] for r in subset) / len(subset)}
    scored = [{**{k: r[k] for k in ("case_id", "status", "expected_intent", "predicted_intent")},
               "correct": r.get("status") == "success" and r["expected_intent"] == r["predicted_intent"],
               "difficulty": dataset[r["case_id"]].get("difficulty"), "message": r.get("message"),
               "error": r.get("error")} for r in rows]
    metrics = {
        "component": "intent", "n_cases": len(rows), "n_scored": len(ok), "status_counts": _status_counts(rows),
        "accuracy": accuracy_score(y_true, y_pred) if ok else None,
        "macro_precision": float(macro[0]) if ok else None, "macro_recall": float(macro[1]) if ok else None,
        "macro_f1": float(macro[2]) if ok else None,
        "per_class": per_class, "by_difficulty": by_difficulty,
        "labels": INTENT_LABELS,
        "confusion_matrix": confusion_matrix(y_true, y_pred, labels=INTENT_LABELS).tolist() if ok else None,
        "note": "Cases whose Gemini call failed are excluded from the metrics (the application would fall back "
                "to GENERAL_CHAT); they are counted in status_counts.",
    }
    return _save(directory, "intent", scored, metrics)


# --------------------------------------------------------------------------------------- retrieval
def _retrieval_cases(rows: list[dict], dataset: dict, hits_key: str) -> list[dict]:
    cases = []
    for row in successful(rows):
        case = dataset[row["case_id"]]
        if not case.get("answerable", True) or not case.get("evidence"):
            continue
        cases.append({"case_id": row["case_id"], "category": case.get("category"),
                      "hits": row.get(hits_key) or [], "evidence": case["evidence"]})
    return cases


def score_retrieval(directory: Path) -> dict:
    rows = final_rows(directory, "retrieval")
    if not rows:
        return {}
    dataset = dataset_index(_dataset_version(rows), "document_qa.jsonl")
    cases = _retrieval_cases(rows, dataset, "hits")
    sweep = metrics_retrieval.sweep(cases)
    overall = metrics_retrieval.aggregate(sweep)
    by_category = metrics_retrieval.aggregate([r for r in sweep if r["threshold"] == "none"], ("category", "k"))
    collection = rows[0].get("collection")
    metrics = {"component": "retrieval", "collection": collection, "chunk_size": rows[0].get("chunk_size"),
               "n_cases": len(rows), "n_scored": len(cases), "status_counts": _status_counts(rows),
               "sweep": overall, "by_category_no_threshold": by_category,
               "method": "One ranked list per question at depth 10 without threshold; K and cosine threshold are "
                         "applied post hoc (see metrics_retrieval.py)."}
    return _save(directory, "retrieval", sweep, metrics)


# --------------------------------------------------------------------------------------------- QA
def score_qa(directory: Path, use_judge: bool = True, use_ragas: bool = True) -> dict:
    rows = final_rows(directory, "qa")
    if not rows:
        return {}
    dataset = dataset_index(_dataset_version(rows), "document_qa.jsonl")
    ok = successful(rows)
    judge = None
    if use_judge:
        from .judge import Judge
        judge = Judge()
    scored = []
    for row in ok:
        case = dataset[row["case_id"]]
        contexts = row.get("contexts") or []
        judged = judge_hits(contexts, case.get("evidence", []))
        covered = {i for h in judged for i in h["covers_evidence"]}
        item = {"case_id": row["case_id"], "category": case["category"], "difficulty": case.get("difficulty"),
                "answerable": case.get("answerable", True), "question": case["question"],
                "reference_answer": case["reference_answer"], "answer": row.get("answer"),
                "n_contexts": len(contexts),
                "source_hit": any(h["relevant"] for h in judged) if case.get("evidence") else None,
                "source_recall": (len(covered) / len(case["evidence"])) if case.get("evidence") else None,
                "abstained_heuristic": constraints.looks_like_abstention(row.get("answer")),
                "top_k": row.get("top_k"), "score_threshold": row.get("score_threshold")}
        if judge:
            prompt, schema = rubrics.qa_check_prompt(case["question"], row.get("answer") or "",
                                                     [c.get("text", "") for c in contexts], item["answerable"],
                                                     case["reference_answer"] if item["answerable"] else None)
            verdict = judge.evaluate(prompt, schema, rubrics.QA_PROMPT_VERSION, rubrics.qa_check_validator)
            result = verdict["result"] or {}
            item.update({"abstained": result.get("abstained"), "unsupported_claims": result.get("unsupported_claims"),
                         "judge_correct": result.get("correct"), "judge_rationale": result.get("rationale"),
                         "judge_error": verdict["judge_error"], "judge_model": verdict["judge_model"],
                         "judge_prompt_version": verdict["judge_prompt_version"]})
        abstained = item.get("abstained") if item.get("abstained") is not None else item["abstained_heuristic"]
        item["abstained_final"] = abstained
        # Ảo giác: câu không có đáp án mà vẫn trả lời; hoặc câu trả lời có mệnh đề không có trong context.
        item["hallucination"] = (not item["answerable"] and not abstained) or bool(item.get("unsupported_claims"))
        scored.append(item)

    if use_ragas:
        from .ragas_eval import evaluate_rows
        samples = [{"case_id": s["case_id"], "user_input": s["question"], "response": s["answer"] or "",
                    "retrieved_contexts": [c.get("text", "") for c in
                                           next(r for r in ok if r["case_id"] == s["case_id"]).get("contexts") or []],
                    "reference": s["reference_answer"]}
                   for s in scored if s["answerable"]]
        ragas = evaluate_rows(samples) if samples else {}
        for item in scored:
            item.update(ragas.get(item["case_id"], {}))

    answerable = [s for s in scored if s["answerable"]]
    unanswerable = [s for s in scored if not s["answerable"]]
    metrics = {
        "component": "qa", "n_cases": len(rows), "n_scored": len(scored), "status_counts": _status_counts(rows),
        "top_k": rows[0].get("top_k"), "score_threshold": rows[0].get("score_threshold"),
        "collection": rows[0].get("collection"), "chunk_size": rows[0].get("chunk_size"),
        "answerable": {
            "n": len(answerable),
            "source_hit_rate": stats.mean([1.0 if s["source_hit"] else 0.0 for s in answerable if s["source_hit"] is not None]),
            "source_recall": stats.mean([s["source_recall"] for s in answerable]),
            "false_abstention_rate": stats.mean([1.0 if s["abstained_final"] else 0.0 for s in answerable]),
            "judge_correct_rate": stats.mean([1.0 if s.get("judge_correct") else 0.0 for s in answerable if s.get("judge_correct") is not None]),
            "unsupported_claim_rate": stats.mean([1.0 if s.get("unsupported_claims") else 0.0 for s in answerable if s.get("unsupported_claims") is not None]),
            **{f"ragas_{m}": stats.mean([s.get(m) for s in answerable]) for m in
               ("faithfulness", "answer_relevancy", "llm_context_precision_with_reference", "context_recall", "answer_correctness")},
        },
        "unanswerable": {
            "n": len(unanswerable),
            "abstention_rate": stats.mean([1.0 if s["abstained_final"] else 0.0 for s in unanswerable]),
            "hallucination_rate": stats.mean([1.0 if s["hallucination"] else 0.0 for s in unanswerable]),
        },
        "by_category": {cat: {"n": len(group),
                              "judge_correct_rate": stats.mean([1.0 if g.get("judge_correct") else 0.0 for g in group if g.get("judge_correct") is not None]),
                              "faithfulness": stats.mean([g.get("faithfulness") for g in group]),
                              "answer_correctness": stats.mean([g.get("answer_correctness") for g in group])}
                        for cat, group in _group(scored, "category").items()},
        "judge": {"model": judge.model if judge else None, "calls": judge.calls if judge else 0,
                  "cache_hits": judge.cache_hits if judge else 0,
                  "errors": sum(1 for s in scored if s.get("judge_error"))},
        "notes": ["Faithfulness measures support by the retrieved context, not factual truth; read it together "
                  "with answer_correctness / judge_correct_rate.",
                  "abstained_final uses the LLM judge when available, otherwise the keyword heuristic."],
    }
    return _save(directory, "qa", scored, metrics)


def _group(items: list[dict], key: str) -> dict:
    groups = defaultdict(list)
    for item in items:
        groups[item.get(key)].append(item)
    return dict(groups)


# ------------------------------------------------------------------------------------------ rewrite
def score_rewrite(directory: Path, use_judge: bool = True) -> dict:
    rows = final_rows(directory, "rewrite")
    if not rows:
        return {}
    dataset = dataset_index(_dataset_version(rows), "question_rewriting.jsonl")
    ok = successful(rows)
    judge = None
    if use_judge:
        from .judge import Judge, score_validator
        judge = Judge()
    scored = []
    for row in ok:
        case = dataset[row["case_id"]]
        item = {"case_id": row["case_id"], "rewrite_type": case["rewrite_type"], "question": case["question"],
                "reference_rewrite": case["reference_rewrite"], "rewritten": row.get("rewritten_question"),
                "changed": row.get("changed"), "should_change": case.get("should_change", True)}
        for k in (1, 3, 5, 10):
            before = metrics_retrieval.case_metrics(row.get("retrieval_original") or [], case["evidence"], k, None)
            after = metrics_retrieval.case_metrics(row.get("retrieval_rewritten") or [], case["evidence"], k, None)
            item[f"recall@{k}_before"] = before["recall"]
            item[f"recall@{k}_after"] = after["recall"]
            item[f"hit@{k}_before"] = before["hit"]
            item[f"hit@{k}_after"] = after["hit"]
            item[f"mrr@{k}_before"] = before["mrr"]
            item[f"mrr@{k}_after"] = after["mrr"]
        if judge:
            prompt, schema, fields = rubrics.rewrite_prompt(case, row.get("rewritten_question") or "")
            verdict = judge.evaluate(prompt, schema, rubrics.REWRITE_PROMPT_VERSION, score_validator(fields))
            item.update({f"judge_{f}": (verdict["result"] or {}).get(f) for f in fields})
            item.update({"judge_rationale": (verdict["result"] or {}).get("rationale"), "judge_error": verdict["judge_error"],
                         "judge_model": verdict["judge_model"], "judge_prompt_version": verdict["judge_prompt_version"]})
        scored.append(item)

    def paired(metric: str, k: int) -> dict:
        before = [s[f"{metric}@{k}_before"] for s in scored]
        after = [s[f"{metric}@{k}_after"] for s in scored]
        improved = sum(1 for b, a in zip(before, after) if a > b)
        worsened = sum(1 for b, a in zip(before, after) if a < b)
        return {"before": stats.mean(before), "after": stats.mean(after), "improved": improved, "worsened": worsened,
                "unchanged": len(scored) - improved - worsened, "sign_test_p": stats.sign_test(improved, worsened)}

    needs_change = [s for s in scored if s["should_change"]]
    no_change = [s for s in scored if not s["should_change"]]
    metrics = {
        "component": "rewrite", "n_cases": len(rows), "n_scored": len(scored), "status_counts": _status_counts(rows),
        "retrieval_before_vs_after": {f"{m}@{k}": paired(m, k) for m in ("recall", "hit", "mrr") for k in (1, 3, 5, 10)},
        "changed_rate_when_needed": stats.mean([1.0 if s["changed"] else 0.0 for s in needs_change]),
        "unchanged_rate_when_self_contained": stats.mean([0.0 if s["changed"] else 1.0 for s in no_change]),
        "judge_means": {f: stats.mean([s.get(f"judge_{f}") for s in scored])
                        for f in ("intent_preservation", "standalone", "faithfulness")} if judge else None,
        "by_type": {t: {"n": len(g), "recall@5_before": stats.mean([x["recall@5_before"] for x in g]),
                        "recall@5_after": stats.mean([x["recall@5_after"] for x in g])}
                    for t, g in _group(scored, "rewrite_type").items()},
        "judge": {"model": judge.model if judge else None, "calls": judge.calls if judge else 0,
                  "errors": sum(1 for s in scored if s.get("judge_error"))},
        "notes": ["Primary evidence is the paired downstream retrieval change; LLM-judge scores are supplementary.",
                  "sign_test_p: two-sided sign test over cases whose metric changed."],
    }
    return _save(directory, "rewrite", scored, metrics)


# --------------------------------------------------------------------------------------- generation
def score_generation(directory: Path, use_judge: bool = True) -> dict:
    rows = final_rows(directory, "generation")
    if not rows:
        return {}
    version = _dataset_version(rows)
    dataset = dataset_index(version, "content_generation.jsonl")
    texts = corpus_texts()
    ok = successful(rows)
    judge = None
    if use_judge:
        from .judge import Judge, score_validator
        judge = Judge()
    scored = []
    for row in ok:
        case = dataset[row["case_id"]]
        output = row.get("output") or ""
        checks = constraints.check_all(case.get("constraints", []), output)
        item = {"case_id": row["case_id"], "type": case["type"], "output_chars": len(output),
                "output_words": len(output.split()), "constraints": checks,
                "constraint_pass_rate": stats.mean([1.0 if c["passed"] else 0.0 for c in checks if c["passed"] is not None]),
                "output": output}
        if judge:
            source = "\n\n".join(texts.get(d, "") for d in case.get("source_docs", [])) or None
            prompt, schema, fields = rubrics.generation_prompt(case, output, source)
            verdict = judge.evaluate(prompt, schema, rubrics.GENERATION_PROMPT_VERSION, score_validator(fields))
            result = verdict["result"] or {}
            item["scores"] = {f: result.get(f) for f in fields}
            item["overall"] = stats.mean(list(item["scores"].values())) if verdict["result"] else None
            item.update({"judge_rationale": result.get("rationale"), "judge_error": verdict["judge_error"],
                         "judge_model": verdict["judge_model"], "judge_prompt_version": verdict["judge_prompt_version"]})
        scored.append(item)

    by_type = {}
    for kind, group in _group(scored, "type").items():
        criteria = sorted({c for g in group for c in (g.get("scores") or {})})
        by_type[kind] = {"n": len(group),
                         "constraint_pass_rate": stats.mean([g["constraint_pass_rate"] for g in group]),
                         "overall": stats.mean([g.get("overall") for g in group]),
                         "criteria": {c: stats.mean([(g.get("scores") or {}).get(c) for g in group]) for c in criteria}}
    constraint_types = defaultdict(list)
    for item in scored:
        for check in item["constraints"]:
            if check["passed"] is not None:
                constraint_types[check["type"]].append(1.0 if check["passed"] else 0.0)
    metrics = {"component": "generation", "n_cases": len(rows), "n_scored": len(scored),
               "status_counts": _status_counts(rows),
               "overall": stats.mean([s.get("overall") for s in scored]),
               "constraint_pass_rate": stats.mean([s["constraint_pass_rate"] for s in scored]),
               "constraint_pass_by_type": {k: stats.mean(v) for k, v in constraint_types.items()},
               "by_type": by_type,
               "judge": {"model": judge.model if judge else None, "calls": judge.calls if judge else 0,
                         "prompt_version": rubrics.GENERATION_PROMPT_VERSION,
                         "errors": sum(1 for s in scored if s.get("judge_error"))}}
    return _save(directory, "generation", scored, metrics)


# -------------------------------------------------------------------------------------- performance
STAGE_KEYS = ["intent", "rewrite", "embedding", "retrieval", "generation"]


def _pricing() -> dict:
    from . import paths
    file = paths.EVAL_ROOT / "pricing.json"
    return read_json(file) if file.exists() else {}


def _cost(usage: dict, pricing: dict) -> float | None:
    total = 0.0
    for model, counts in (usage or {}).get("by_model", {}).items():
        price = pricing.get("models", {}).get(model)
        if not price or price.get("usd_per_1m_input_tokens") is None:
            return None
        total += counts.get("input_tokens", 0) / 1e6 * price["usd_per_1m_input_tokens"]
        total += counts.get("output_tokens", 0) / 1e6 * (price.get("usd_per_1m_output_tokens") or 0.0)
    return total


def score_performance(directory: Path, components=("intent", "rewrite", "retrieval", "qa", "generation", "pipeline")) -> dict:
    from .results import attempts, runs_metadata
    pricing = _pricing()
    out = {"component": "performance", "pricing_source": pricing.get("source"), "components": {}}
    runs = runs_metadata(directory)
    for component in components:
        all_attempts = attempts(directory, component)
        if not all_attempts:
            continue
        final = final_rows(directory, component)
        ok = successful(final)
        stage = {}
        for key in STAGE_KEYS:
            values = [r["timings_ms"].get(key) for r in ok if r.get("timings_ms", {}).get(key) is not None]
            if values:
                stage[key] = stats.summarize(values)
        if component in ("qa", "pipeline"):
            processing = []
            for r in ok:
                t = r.get("timings_ms", {})
                if "step:qa" in t:
                    processing.append(max(0.0, t["step:qa"] - sum(t.get(k, 0.0) for k in ("embedding", "retrieval", "generation"))))
            if processing:
                stage["context_processing_other"] = stats.summarize(processing)
        costs = [_cost(r.get("usage"), pricing) for r in ok]
        summary = [m.get("result_summary", {}) for m in runs if m.get("component") == component]
        out["components"][component] = {
            "n_attempts": len(all_attempts), "n_final": len(final), "n_success": len(ok),
            "attempt_status_counts": _status_counts(all_attempts),
            "final_status_counts": _status_counts(final),
            "error_rate_final": 1 - len(ok) / len(final) if final else None,
            "latency_total_ms": stats.summarize([r.get("latency_ms_total") for r in ok]),
            "stages_ms": stage,
            "tokens": {"input_total": sum(r.get("usage", {}).get("input_tokens", 0) for r in ok),
                       "output_total": sum(r.get("usage", {}).get("output_tokens", 0) for r in ok),
                       "input_mean": stats.mean([r.get("usage", {}).get("input_tokens", 0) for r in ok]),
                       "output_mean": stats.mean([r.get("usage", {}).get("output_tokens", 0) for r in ok])},
            "estimated_cost_usd_total": (sum(costs) if costs and all(c is not None for c in costs) else None),
            "throughput_runs": [{"throughput_cases_per_second": s.get("throughput_cases_per_second"),
                                 "case_interval_ms": s.get("case_interval_ms"),
                                 "wall_seconds": s.get("wall_seconds")} for s in summary],
        }
    out["notes"] = ["Latency excludes the pacing wait between cases (pacing happens before the timer starts).",
                    "Throughput is measured with pacing enabled unless the run used eval.rpm=0; with pacing it reflects the quota, not the system.",
                    "Embedding input tokens are estimated by the application as characters/4 (Gemini does not return usage for embeddings).",
                    "Cost is reported only when pricing.json has a price for every model used."]
    write_json(directory / "metrics" / "performance.json", out)
    return out
