"""Tổng hợp kết quả nhiều lượt chạy thành CSV, biểu đồ và một báo cáo HTML độc lập.

Chỉ đọc các file metrics/*.json và scored/*.jsonl đã được tính từ kết quả chạy THẬT; không có số liệu mẫu
nào được viết cứng. Phần nào chưa có dữ liệu thì báo cáo ghi rõ "chưa chạy".
"""
from __future__ import annotations

import base64
import csv
import html
import io
from datetime import datetime, timezone
from pathlib import Path

from . import paths
from .jsonio import read_json, read_jsonl
from .results import runs_metadata
from .validate import validate

LIMITATIONS = [
    "Bộ tài liệu v1 là tài liệu của chính dự án (báo cáo, README, hướng dẫn LangChain4j), không phải tài liệu doanh nghiệp thật; kết quả phản ánh hệ thống trên loại tài liệu kỹ thuật/học thuật này.",
    "Dataset do tác giả soạn và kiểm tra tự động (trích dẫn bằng chứng khớp nguyên văn với văn bản trích xuất); nhãn intent, câu trả lời tham chiếu và câu viết lại tham chiếu cần được thành viên nhóm duyệt lại (human_verified = false).",
    "Độ liên quan khi truy xuất được suy ra tự động từ trích dẫn bằng chứng (relevance.py), là xấp xỉ của đánh giá thủ công; một chunk chứa thông tin đúng nhưng diễn đạt khác trích dẫn có thể bị tính là không liên quan.",
    "LLM-as-a-Judge và RAGAS dùng LLM để chấm nên có sai số và thiên lệch; prompt nội bộ của RAGAS bằng tiếng Anh trong khi dữ liệu chủ yếu là tiếng Việt. Cần đối chiếu với đánh giá của người (human_agreement) trước khi kết luận.",
    "Faithfulness cao không đồng nghĩa câu trả lời đúng: nó chỉ đo mức bám vào context đã truy xuất.",
    "Gói Gemini miễn phí giới hạn số request/phút; độ trễ đo được bao gồm hàng đợi phía Google và có thể dao động theo thời điểm (đã gặp lỗi 503 'high demand'). Throughput khi có giãn cách (eval.rpm) phản ánh hạn mức API, không phải năng lực hệ thống.",
    "Token embedding là số ước lượng của ứng dụng (ký tự/4) vì Gemini không trả usage cho embedding.",
]


# -------------------------------------------------------------------------------- loading
def _load_run(directory: Path) -> dict:
    metrics = {}
    for file in (directory / "metrics").glob("*.json") if (directory / "metrics").exists() else []:
        metrics[file.stem] = read_json(file)
    scored = {}
    for file in (directory / "scored").glob("*.jsonl") if (directory / "scored").exists() else []:
        scored[file.stem] = read_jsonl(file)
    return {"name": directory.name, "dir": directory, "metrics": metrics, "scored": scored, "runs": runs_metadata(directory)}


def _experiment_of(name: str) -> tuple[str, str]:
    parts = name.split("_")
    return (parts[0], "_".join(parts[1:-1]) if len(parts) > 2 else (parts[1] if len(parts) > 1 else ""))


# -------------------------------------------------------------------------------- CSV
def aggregate_rows(runs: list[dict]) -> list[dict]:
    rows = []

    def add(run, component, metric, value, **extra):
        if value is None:
            return
        experiment, variant = _experiment_of(run["name"])
        rows.append({"run": run["name"], "experiment": experiment, "variant": variant, "component": component,
                     "metric": metric, "value": value, **extra})

    for run in runs:
        m = run["metrics"]
        if "intent" in m:
            intent = m["intent"]
            for key in ("accuracy", "macro_precision", "macro_recall", "macro_f1"):
                add(run, "intent", key, intent.get(key))
            for label, values in intent.get("per_class", {}).items():
                for key in ("precision", "recall", "f1"):
                    add(run, "intent", key, values[key], category=label)
            for difficulty, values in intent.get("by_difficulty", {}).items():
                add(run, "intent", "accuracy", values["accuracy"], category=f"difficulty={difficulty}")
        if "retrieval" in m:
            r = m["retrieval"]
            for row in r.get("sweep", []):
                for key in ("hit", "recall", "precision", "mrr", "ndcg", "empty"):
                    add(run, "retrieval", key, row[key], k=row["k"], threshold=row["threshold"], chunk_size=r.get("chunk_size"))
            for row in r.get("by_category_no_threshold", []):
                add(run, "retrieval", "recall", row["recall"], k=row["k"], category=row["category"], chunk_size=r.get("chunk_size"))
        if "qa" in m:
            q = m["qa"]
            extra = {"top_k": q.get("top_k"), "threshold": q.get("score_threshold"), "chunk_size": q.get("chunk_size")}
            for key, value in q.get("answerable", {}).items():
                if key != "n":
                    add(run, "qa", key, value, category="answerable", **extra)
            for key, value in q.get("unanswerable", {}).items():
                if key != "n":
                    add(run, "qa", key, value, category="unanswerable", **extra)
            for category, values in q.get("by_category", {}).items():
                for key, value in values.items():
                    if key != "n":
                        add(run, "qa", key, value, category=category, **extra)
        if "rewrite" in m:
            w = m["rewrite"]
            for name, values in w.get("retrieval_before_vs_after", {}).items():
                add(run, "rewrite", f"{name}_before", values["before"])
                add(run, "rewrite", f"{name}_after", values["after"])
                add(run, "rewrite", f"{name}_sign_test_p", values["sign_test_p"])
            for key in ("changed_rate_when_needed", "unchanged_rate_when_self_contained"):
                add(run, "rewrite", key, w.get(key))
            for key, value in (w.get("judge_means") or {}).items():
                add(run, "rewrite", f"judge_{key}", value)
        if "generation" in m:
            g = m["generation"]
            add(run, "generation", "overall", g.get("overall"))
            add(run, "generation", "constraint_pass_rate", g.get("constraint_pass_rate"))
            for kind, values in g.get("by_type", {}).items():
                add(run, "generation", "overall", values.get("overall"), category=kind)
                add(run, "generation", "constraint_pass_rate", values.get("constraint_pass_rate"), category=kind)
                for criterion, value in values.get("criteria", {}).items():
                    add(run, "generation", criterion, value, category=kind)
        if "performance" in m:
            for component, values in m["performance"].get("components", {}).items():
                for key in ("mean", "p50", "p95", "p99"):
                    add(run, "performance", f"latency_total_{key}_ms", values["latency_total_ms"].get(key), category=component)
                for stage, summary in values.get("stages_ms", {}).items():
                    for key in ("mean", "p50", "p95"):
                        add(run, "performance", f"{stage}_{key}_ms", summary.get(key), category=component)
                add(run, "performance", "error_rate_final", values.get("error_rate_final"), category=component)
                add(run, "performance", "input_tokens_total", values["tokens"]["input_total"], category=component)
                add(run, "performance", "output_tokens_total", values["tokens"]["output_total"], category=component)
                add(run, "performance", "estimated_cost_usd_total", values.get("estimated_cost_usd_total"), category=component)
    return rows


def write_csv(rows: list[dict], file: Path) -> None:
    columns = ["run", "experiment", "variant", "component", "metric", "category", "k", "threshold", "top_k",
               "chunk_size", "value"]
    file.parent.mkdir(parents=True, exist_ok=True)
    with open(file, "w", encoding="utf-8-sig", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=columns, extrasaction="ignore")
        writer.writeheader()
        writer.writerows(rows)


# -------------------------------------------------------------------------------- charts
def _fig_to_data_uri(fig, file: Path) -> str:
    buffer = io.BytesIO()
    fig.savefig(buffer, format="png", dpi=130, bbox_inches="tight")
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_bytes(buffer.getvalue())
    import matplotlib.pyplot as plt
    plt.close(fig)
    return "data:image/png;base64," + base64.b64encode(buffer.getvalue()).decode("ascii")


def charts(runs: list[dict], out_dir: Path) -> dict[str, str]:
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    images: dict[str, str] = {}
    chart_dir = out_dir / "charts"

    for run in runs:
        intent = run["metrics"].get("intent")
        if intent and intent.get("confusion_matrix"):
            labels = intent["labels"]
            matrix = intent["confusion_matrix"]
            fig, ax = plt.subplots(figsize=(5.5, 4.5))
            ax.imshow(matrix, cmap="Blues")
            ax.set_xticks(range(len(labels)), [l.replace("_", "\n") for l in labels], fontsize=7)
            ax.set_yticks(range(len(labels)), [l.replace("_", "\n") for l in labels], fontsize=7)
            ax.set_xlabel("Predicted")
            ax.set_ylabel("Expected")
            for i, row in enumerate(matrix):
                for j, value in enumerate(row):
                    ax.text(j, i, value, ha="center", va="center", fontsize=9)
            ax.set_title(f"Intent confusion matrix ({run['name']})", fontsize=9)
            images[f"intent_cm_{run['name']}"] = _fig_to_data_uri(fig, chart_dir / f"intent_cm_{run['name']}.png")

    retrieval_runs = [r for r in runs if "retrieval" in r["metrics"]]
    if retrieval_runs:
        fig, ax = plt.subplots(figsize=(6, 3.8))
        for run in retrieval_runs:
            sweep = [s for s in run["metrics"]["retrieval"]["sweep"] if s["threshold"] == "none"]
            ax.plot([s["k"] for s in sweep], [s["recall"] for s in sweep], marker="o",
                    label=f"{run['name']} (chunk {run['metrics']['retrieval'].get('chunk_size')})")
        ax.set_xlabel("K")
        ax.set_ylabel("Recall@K (no threshold)")
        ax.set_ylim(0, 1.05)
        ax.grid(alpha=.3)
        ax.legend(fontsize=7)
        ax.set_title("Retrieval Recall@K", fontsize=9)
        images["retrieval_recall_k"] = _fig_to_data_uri(fig, chart_dir / "retrieval_recall_k.png")

        base = retrieval_runs[0]["metrics"]["retrieval"]["sweep"]
        thresholds = [t for t in dict.fromkeys(s["threshold"] for s in base)]
        fig, ax = plt.subplots(figsize=(6, 3.8))
        for threshold in thresholds:
            rows = [s for s in base if s["threshold"] == threshold]
            ax.plot([s["k"] for s in rows], [s["recall"] for s in rows], marker="o", label=f"threshold {threshold}")
        ax.set_xlabel("K")
        ax.set_ylabel("Recall@K")
        ax.set_ylim(0, 1.05)
        ax.grid(alpha=.3)
        ax.legend(fontsize=7)
        ax.set_title(f"Top-K x similarity threshold ({retrieval_runs[0]['name']})", fontsize=9)
        images["retrieval_threshold"] = _fig_to_data_uri(fig, chart_dir / "retrieval_threshold.png")

        chunk_runs = sorted(retrieval_runs, key=lambda r: r["metrics"]["retrieval"].get("chunk_size") or 0)
        if len({r["metrics"]["retrieval"].get("chunk_size") for r in chunk_runs}) > 1:
            fig, ax = plt.subplots(figsize=(6, 3.8))
            sizes = [str(r["metrics"]["retrieval"].get("chunk_size")) for r in chunk_runs]
            width = 0.25
            for offset, k in enumerate((3, 5, 10)):
                values = [next((s["recall"] for s in r["metrics"]["retrieval"]["sweep"] if s["k"] == k and s["threshold"] == "none"), 0) for r in chunk_runs]
                ax.bar([i + (offset - 1) * width for i in range(len(sizes))], values, width, label=f"Recall@{k}")
            ax.set_xticks(range(len(sizes)), sizes)
            ax.set_xlabel("Chunk size (characters)")
            ax.set_ylim(0, 1.05)
            ax.legend(fontsize=7)
            ax.set_title("Chunk size comparison", fontsize=9)
            images["chunk_size"] = _fig_to_data_uri(fig, chart_dir / "chunk_size.png")

    qa_runs = [r for r in runs if "qa" in r["metrics"]]
    if qa_runs:
        keys = ["ragas_faithfulness", "ragas_answer_relevancy", "ragas_llm_context_precision_with_reference",
                "ragas_context_recall", "ragas_answer_correctness", "judge_correct_rate", "source_hit_rate"]
        fig, ax = plt.subplots(figsize=(7.5, 3.8))
        width = 0.8 / len(qa_runs)
        for index, run in enumerate(qa_runs):
            values = [run["metrics"]["qa"]["answerable"].get(k) or 0 for k in keys]
            ax.bar([i + index * width for i in range(len(keys))], values, width, label=run["name"])
        ax.set_xticks([i + width * (len(qa_runs) - 1) / 2 for i in range(len(keys))],
                      [k.replace("ragas_", "").replace("llm_context_precision_with_reference", "context_precision").replace("_", "\n") for k in keys], fontsize=7)
        ax.set_ylim(0, 1.05)
        ax.legend(fontsize=7)
        ax.set_title("Document QA metrics (answerable questions)", fontsize=9)
        images["qa_metrics"] = _fig_to_data_uri(fig, chart_dir / "qa_metrics.png")

    for run in runs:
        rewrite = run["metrics"].get("rewrite")
        if rewrite:
            ks = (1, 3, 5, 10)
            before = [rewrite["retrieval_before_vs_after"][f"recall@{k}"]["before"] or 0 for k in ks]
            after = [rewrite["retrieval_before_vs_after"][f"recall@{k}"]["after"] or 0 for k in ks]
            fig, ax = plt.subplots(figsize=(6, 3.6))
            ax.bar([i - 0.2 for i in range(len(ks))], before, 0.4, label="original question")
            ax.bar([i + 0.2 for i in range(len(ks))], after, 0.4, label="rewritten question")
            ax.set_xticks(range(len(ks)), [f"Recall@{k}" for k in ks])
            ax.set_ylim(0, 1.05)
            ax.legend(fontsize=7)
            ax.set_title(f"Question rewriting: retrieval before/after ({run['name']})", fontsize=9)
            images[f"rewrite_{run['name']}"] = _fig_to_data_uri(fig, chart_dir / f"rewrite_{run['name']}.png")

        generation = run["metrics"].get("generation")
        if generation and generation.get("by_type"):
            fig, ax = plt.subplots(figsize=(7, 3.8))
            types = list(generation["by_type"].keys())
            criteria = sorted({c for t in types for c in generation["by_type"][t].get("criteria", {})})
            width = 0.8 / max(1, len(types))
            for index, kind in enumerate(types):
                values = [generation["by_type"][kind]["criteria"].get(c) or 0 for c in criteria]
                ax.bar([i + index * width for i in range(len(criteria))], values, width, label=kind)
            ax.set_xticks([i + width * (len(types) - 1) / 2 for i in range(len(criteria))],
                          [c.replace("_", "\n") for c in criteria], fontsize=6)
            ax.set_ylim(0, 5.2)
            ax.legend(fontsize=7)
            ax.set_title(f"Content generation rubric scores (1-5) ({run['name']})", fontsize=9)
            images[f"generation_{run['name']}"] = _fig_to_data_uri(fig, chart_dir / f"generation_{run['name']}.png")

    latency = {}
    for run in runs:
        for component in ("intent", "rewrite", "retrieval", "qa", "generation", "pipeline"):
            file = run["dir"] / f"{component}.jsonl"
            if file.exists():
                values = [r["latency_ms_total"] for r in read_jsonl(file) if r.get("status") == "success" and r.get("final_attempt", True)]
                if values:
                    latency[f"{component}\n{run['name']}"] = values
    if latency:
        fig, ax = plt.subplots(figsize=(max(6, 1.1 * len(latency)), 4))
        ax.boxplot(list(latency.values()), showfliers=True)
        ax.set_xticks(range(1, len(latency) + 1), list(latency.keys()), fontsize=6)
        ax.set_ylabel("Latency per case (ms)")
        ax.set_title("Latency distribution (successful cases)", fontsize=9)
        ax.grid(alpha=.3, axis="y")
        images["latency"] = _fig_to_data_uri(fig, chart_dir / "latency.png")
    return images


# -------------------------------------------------------------------------------- HTML
def _fmt(value) -> str:
    if value is None:
        return "—"
    if isinstance(value, float):
        return f"{value:.3f}"
    return html.escape(str(value))


def _table(header: list[str], rows: list[list]) -> str:
    head = "".join(f"<th>{html.escape(h)}</th>" for h in header)
    body = "".join("<tr>" + "".join(f"<td>{_fmt(c)}</td>" for c in row) + "</tr>" for row in rows)
    return f"<table><thead><tr>{head}</tr></thead><tbody>{body}</tbody></table>"


def _img(images: dict, key: str) -> str:
    return f'<img alt="{html.escape(key)}" src="{images[key]}">' if key in images else ""


def build_html(runs: list[dict], images: dict, title: str) -> str:
    parts = []
    # 1. metadata
    meta_rows = []
    for run in runs:
        for meta in run["runs"]:
            meta_rows.append([run["name"], meta.get("component"), meta.get("started_at"),
                              (meta.get("git") or {}).get("commit", "")[:10] + (" (dirty)" if (meta.get("git") or {}).get("source_dirty") else ""),
                              meta.get("dataset_version"), (meta.get("models") or {}).get("chat_model"),
                              (meta.get("models") or {}).get("embedding_model"),
                              (meta.get("retrieval") or {}).get("chunk_size"), (meta.get("retrieval") or {}).get("qa_top_k"),
                              (meta.get("retrieval") or {}).get("score_threshold_cosine"),
                              (meta.get("result_summary") or {}).get("success"), (meta.get("result_summary") or {}).get("failed")])
    parts.append("<h2>1. Experiment metadata</h2>" + (_table(
        ["run", "component", "started", "git commit", "dataset", "chat model", "embedding", "chunk", "top-k", "threshold", "ok", "failed"],
        meta_rows) if meta_rows else "<p>Chưa có lượt chạy nào.</p>"))
    prompt_versions = next((m.get("prompt_versions") for r in runs for m in r["runs"] if m.get("prompt_versions")), None)
    if prompt_versions:
        parts.append("<details><summary>Prompt versions (SHA-256, 12 ký tự)</summary>" +
                     _table(["prompt", "version"], [[k, v] for k, v in prompt_versions.items()]) + "</details>")

    # 2. dataset
    try:
        info = validate()
        parts.append("<h2>2. Dataset information</h2>" + _table(
            ["dataset", "cases", "smoke", "breakdown", "validation errors"],
            [[name, v["cases"], v["smoke"], ", ".join(f"{k}: {c}" for k, c in (v.get("by_category") or v.get("by_label") or v.get("by_type") or {}).items()),
              len(v["errors"])] for name, v in info.items()]) +
            "<p>Trạng thái xác minh: dữ liệu do tác giả soạn, trích dẫn bằng chứng được kiểm tra tự động; "
            "chưa được người thứ hai duyệt (human_verified = false).</p>")
    except Exception as error:  # noqa: BLE001
        parts.append(f"<h2>2. Dataset information</h2><p>Không đọc được dataset: {html.escape(str(error))}</p>")

    # 3. overall summary
    summary_rows = []
    for run in runs:
        m = run["metrics"]
        if "intent" in m:
            summary_rows.append([run["name"], "Intent", "accuracy / macro-F1", f"{_fmt(m['intent'].get('accuracy'))} / {_fmt(m['intent'].get('macro_f1'))}", m["intent"]["n_scored"]])
        if "retrieval" in m:
            sweep = {(s["k"], s["threshold"]): s for s in m["retrieval"]["sweep"]}
            s5 = sweep.get((5, 0.65)) or sweep.get((5, "none"))
            if s5:
                summary_rows.append([run["name"], "Retrieval", "Hit@5 / Recall@5 / MRR@5 / nDCG@5 (cos ≥ 0.65)",
                                     " / ".join(_fmt(s5[k]) for k in ("hit", "recall", "mrr", "ndcg")), s5["n"]])
        if "qa" in m:
            a = m["qa"]["answerable"]
            u = m["qa"]["unanswerable"]
            summary_rows.append([run["name"], "Document QA", "faithfulness / answer correctness / judge-correct",
                                 " / ".join(_fmt(a.get(k)) for k in ("ragas_faithfulness", "ragas_answer_correctness", "judge_correct_rate")), a["n"]])
            summary_rows.append([run["name"], "Document QA", "abstention / hallucination (unanswerable)",
                                 f"{_fmt(u.get('abstention_rate'))} / {_fmt(u.get('hallucination_rate'))}", u["n"]])
        if "rewrite" in m:
            r5 = m["rewrite"]["retrieval_before_vs_after"]["recall@5"]
            summary_rows.append([run["name"], "Question rewriting", "Recall@5 before → after (p)",
                                 f"{_fmt(r5['before'])} → {_fmt(r5['after'])} (p={_fmt(r5['sign_test_p'])})", m["rewrite"]["n_scored"]])
        if "generation" in m:
            summary_rows.append([run["name"], "Generation", "rubric mean (1-5) / constraint pass",
                                 f"{_fmt(m['generation'].get('overall'))} / {_fmt(m['generation'].get('constraint_pass_rate'))}", m["generation"]["n_scored"]])
    parts.append("<h2>3. Overall metric summary</h2>" + (_table(["run", "component", "metric", "value", "n"], summary_rows)
                                                         if summary_rows else "<p>Chưa có chỉ số nào được tính.</p>"))

    # 4. by component
    parts.append("<h2>4. Results by component</h2>")
    for run in runs:
        m = run["metrics"]
        if "intent" in m:
            intent = m["intent"]
            parts.append(f"<h3>Intent classification — {run['name']}</h3>" + _table(
                ["class", "precision", "recall", "F1", "support"],
                [[k, v["precision"], v["recall"], v["f1"], v["support"]] for k, v in intent["per_class"].items()]) +
                _table(["difficulty", "n", "accuracy"], [[k, v["n"], v["accuracy"]] for k, v in intent["by_difficulty"].items()]) +
                _img(images, f"intent_cm_{run['name']}"))
        if "retrieval" in m:
            parts.append(f"<h3>Retrieval — {run['name']}</h3>" + _table(
                ["K", "threshold", "n", "Hit", "Recall", "Precision", "MRR", "nDCG", "Empty"],
                [[s["k"], s["threshold"], s["n"], s["hit"], s["recall"], s["precision"], s["mrr"], s["ndcg"], s["empty"]] for s in m["retrieval"]["sweep"]]))
        if "qa" in m:
            q = m["qa"]
            parts.append(f"<h3>Document QA — {run['name']} (top-k {q.get('top_k')}, threshold {q.get('score_threshold')})</h3>" +
                         _table(["metric", "value"], [[k, v] for k, v in q["answerable"].items()]) +
                         _table(["unanswerable metric", "value"], [[k, v] for k, v in q["unanswerable"].items()]) +
                         _table(["category", "n", "judge correct", "faithfulness", "answer correctness"],
                                [[c, v["n"], v.get("judge_correct_rate"), v.get("faithfulness"), v.get("answer_correctness")] for c, v in q["by_category"].items()]))
        if "rewrite" in m:
            w = m["rewrite"]
            parts.append(f"<h3>Question rewriting — {run['name']}</h3>" + _table(
                ["metric", "before", "after", "improved", "worsened", "unchanged", "sign test p"],
                [[k, v["before"], v["after"], v["improved"], v["worsened"], v["unchanged"], v["sign_test_p"]] for k, v in w["retrieval_before_vs_after"].items()]) +
                _table(["metric", "value"], [["changed when needed", w.get("changed_rate_when_needed")],
                                              ["unchanged when self-contained", w.get("unchanged_rate_when_self_contained")]] +
                       [[f"judge {k} (1-5)", v] for k, v in (w.get("judge_means") or {}).items()]) +
                _img(images, f"rewrite_{run['name']}"))
        if "generation" in m:
            g = m["generation"]
            parts.append(f"<h3>Content generation — {run['name']}</h3>" + _table(
                ["type", "n", "rubric mean", "constraint pass"] ,
                [[k, v["n"], v.get("overall"), v.get("constraint_pass_rate")] for k, v in g["by_type"].items()]) +
                _table(["constraint", "pass rate"], [[k, v] for k, v in g.get("constraint_pass_by_type", {}).items()]) +
                _img(images, f"generation_{run['name']}"))

    # 5. configuration comparison
    comparison = "".join(_img(images, key) for key in ("retrieval_recall_k", "retrieval_threshold", "chunk_size", "qa_metrics"))
    parts.append("<h2>5. Configuration comparison</h2>" + (comparison or "<p>Chưa có đủ lượt chạy để so sánh cấu hình.</p>"))

    # 6. failed cases
    failed_rows = []
    for run in runs:
        for component in ("intent", "rewrite", "retrieval", "qa", "generation", "pipeline"):
            file = run["dir"] / f"{component}.jsonl"
            if file.exists():
                for row in read_jsonl(file):
                    if row.get("status") != "success" and row.get("final_attempt", True):
                        failed_rows.append([run["name"], component, row["case_id"], row["status"], (row.get("error") or "")[:240]])
        for row in run["scored"].get("intent", []):
            if row.get("status") == "success" and not row.get("correct"):
                failed_rows.append([run["name"], "intent (misclassified)", row["case_id"],
                                    f"{row['expected_intent']} → {row['predicted_intent']}", row.get("message")])
        for row in run["scored"].get("qa", []):
            if row.get("answerable") and row.get("judge_correct") is False:
                failed_rows.append([run["name"], "qa (judged incorrect)", row["case_id"], row.get("category"),
                                    (row.get("judge_rationale") or "")[:240]])
    parts.append("<h2>6. Failed test cases</h2>" + (_table(["run", "component", "case", "status / detail", "message"], failed_rows[:300])
                                                    if failed_rows else "<p>Không có case lỗi trong các lượt chạy đã chấm.</p>"))

    # 7. hallucinations
    hall = []
    for run in runs:
        for row in run["scored"].get("qa", []):
            if row.get("hallucination"):
                hall.append([run["name"], row["case_id"], "unanswerable" if not row["answerable"] else "answerable",
                             row["question"], (row.get("answer") or "")[:400], row.get("unsupported_claims"), (row.get("judge_rationale") or "")[:240]])
    parts.append("<h2>7. Representative hallucination cases</h2>" + (_table(
        ["run", "case", "type", "question", "answer", "unsupported claims", "judge rationale"], hall[:10])
        if hall else "<p>Không phát hiện trường hợp ảo giác trong các lượt đã chấm (hoặc QA chưa được chấm).</p>"))

    # 8. performance
    perf_rows = []
    for run in runs:
        perf = run["metrics"].get("performance")
        if not perf:
            continue
        for component, values in perf["components"].items():
            lat = values["latency_total_ms"]
            perf_rows.append([run["name"], component, values["n_success"], values["n_final"], values.get("error_rate_final"),
                              lat.get("mean"), lat.get("p50"), lat.get("p95"), lat.get("p99"),
                              values["tokens"]["input_total"], values["tokens"]["output_total"], values.get("estimated_cost_usd_total")])
            for stage, summary in values.get("stages_ms", {}).items():
                perf_rows.append([run["name"], f"  stage: {stage}", summary["n"], "", "", summary["mean"], summary["p50"], summary["p95"], summary["p99"], "", "", ""])
    parts.append("<h2>8. Performance results</h2>" + (_table(
        ["run", "component / stage", "n ok", "n final", "error rate", "mean ms", "p50", "p95", "p99", "input tok", "output tok", "cost USD"], perf_rows)
        if perf_rows else "<p>Chưa có số liệu hiệu năng.</p>") + _img(images, "latency"))

    # 9. limitations & observations (chỉ từ số liệu đã tính)
    observations = []
    for run in runs:
        perf = run["metrics"].get("performance")
        if perf:
            for component, values in perf["components"].items():
                counts = values.get("attempt_status_counts", {})
                transient = counts.get("rate_limited", 0) + counts.get("unavailable", 0)
                if transient:
                    observations.append(f"{run['name']} / {component}: {transient} lần thử gặp lỗi quota/quá tải của Gemini "
                                        f"(trên {values['n_attempts']} lần thử).")
    parts.append("<h2>9. Limitations and observations</h2><ul>" + "".join(f"<li>{html.escape(t)}</li>" for t in LIMITATIONS) +
                 "".join(f"<li>{html.escape(t)}</li>" for t in observations) + "</ul>")

    generated = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    style = """
    body{font-family:Segoe UI,Arial,sans-serif;margin:24px auto;max-width:1150px;padding:0 16px;color:#1d1d1f;background:#fff}
    h1{font-size:22px}h2{font-size:18px;margin-top:32px;border-bottom:1px solid #ddd;padding-bottom:4px}h3{font-size:15px;margin-top:20px}
    table{border-collapse:collapse;margin:8px 0 14px;font-size:12px;width:100%}th,td{border:1px solid #d0d0d0;padding:4px 6px;text-align:left;vertical-align:top}
    th{background:#f3f4f6}img{max-width:100%;margin:6px 0;border:1px solid #eee}code{background:#f3f4f6;padding:1px 4px}
    .note{color:#555;font-size:12px}"""
    return (f"<!doctype html><html lang='vi'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
            f"<title>{html.escape(title)}</title><style>{style}</style></head><body><h1>{html.escape(title)}</h1>"
            f"<p class='note'>Tạo lúc {generated} từ {len(runs)} lượt chạy: {html.escape(', '.join(r['name'] for r in runs))}. "
            f"Mọi số liệu được tính từ kết quả chạy thật trong backend/eval/results.</p>" + "".join(parts) + "</body></html>")


def build(run_directories: list[Path], name: str, title: str | None = None) -> Path:
    runs = [_load_run(d) for d in run_directories]
    out_dir = paths.REPORTS / name
    out_dir.mkdir(parents=True, exist_ok=True)
    rows = aggregate_rows(runs)
    write_csv(rows, out_dir / "aggregate.csv")
    images = charts(runs, out_dir)
    file = out_dir / "report.html"
    file.write_text(build_html(runs, images, title or f"AI evaluation report — {name}"), encoding="utf-8")
    return file
