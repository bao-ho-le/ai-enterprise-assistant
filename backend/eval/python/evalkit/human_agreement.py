"""Đối chiếu đánh giá của người với LLM-as-a-Judge.

1. export_sample(): lấy ngẫu nhiên (seed cố định) N case đã được judge chấm, xuất CSV cho người chấm —
   KHÔNG kèm điểm của judge (chấm mù). Các cột human_* để trống cho người điền.
2. agreement(): đọc lại CSV đã điền, so với điểm judge (lấy từ scored/<component>.jsonl):
   - thang 1–5: tỉ lệ trùng khớp tuyệt đối, tỉ lệ lệch ≤ 1, MAE, Cohen's kappa có trọng số bậc hai;
   - nhị phân (QA): tỉ lệ trùng khớp, Cohen's kappa.
   Liệt kê các case bất đồng để thảo luận trong báo cáo.
"""
from __future__ import annotations

import csv
import random
from pathlib import Path

from . import paths
from .jsonio import read_jsonl, write_json

FIELDS = {
    "generation": ("scores", None),
    "rewrite": ("judge", ["intent_preservation", "standalone", "faithfulness"]),
    "qa": ("bool", ["abstained", "judge_correct"]),
}


def export_sample(run_directory: Path, component: str, n: int = 40, seed: int = 42) -> Path:
    scored = [r for r in read_jsonl(run_directory / "scored" / f"{component}.jsonl") if not r.get("judge_error")]
    random.Random(seed).shuffle(scored)
    sample = scored[:n]
    out = paths.REPORTS / "human" / f"{run_directory.name}_{component}_sample.csv"
    out.parent.mkdir(parents=True, exist_ok=True)
    if component == "generation":
        criteria = sorted({c for r in sample for c in (r.get("scores") or {})})
        header = ["case_id", "type", "output"] + [f"human_{c}" for c in criteria] + ["human_notes"]
        rows = [[r["case_id"], r["type"], r["output"]] + [""] * len(criteria) + [""] for r in sample]
    elif component == "rewrite":
        fields = FIELDS["rewrite"][1]
        header = ["case_id", "question", "reference_rewrite", "rewritten"] + [f"human_{f}" for f in fields] + ["human_notes"]
        rows = [[r["case_id"], r["question"], r["reference_rewrite"], r["rewritten"]] + [""] * len(fields) + [""] for r in sample]
    else:
        header = ["case_id", "answerable", "question", "reference_answer", "answer", "human_abstained (true/false)",
                  "human_judge_correct (true/false)", "human_notes"]
        rows = [[r["case_id"], r["answerable"], r["question"], r["reference_answer"], r["answer"], "", "", ""] for r in sample]
    with open(out, "w", encoding="utf-8-sig", newline="") as handle:
        writer = csv.writer(handle)
        writer.writerow(header)
        writer.writerows(rows)
    return out


def _parse_bool(value: str):
    value = (value or "").strip().lower()
    return {"true": True, "1": True, "yes": True, "có": True, "false": False, "0": False, "no": False, "không": False}.get(value)


def agreement(run_directory: Path, component: str, filled_csv: Path) -> dict:
    from sklearn.metrics import cohen_kappa_score

    scored = {r["case_id"]: r for r in read_jsonl(run_directory / "scored" / f"{component}.jsonl")}
    with open(filled_csv, encoding="utf-8-sig") as handle:
        human_rows = list(csv.DictReader(handle))
    report = {"component": component, "run": run_directory.name, "n_rows": len(human_rows), "fields": {},
              "disagreements": []}
    if component in ("generation", "rewrite"):
        fields = sorted({k[len("human_"):] for k in human_rows[0] if k.startswith("human_") and k != "human_notes"})
        for field in fields:
            pairs = []
            for row in human_rows:
                raw = (row.get(f"human_{field}") or "").strip()
                judge_row = scored.get(row["case_id"], {})
                judge_value = (judge_row.get("scores") or {}).get(field) if component == "generation" else judge_row.get(f"judge_{field}")
                if raw and judge_value is not None:
                    pairs.append((int(raw), int(judge_value), row["case_id"]))
            if not pairs:
                continue
            human = [p[0] for p in pairs]
            judge = [p[1] for p in pairs]
            report["fields"][field] = {
                "n": len(pairs),
                "exact_agreement": sum(h == j for h, j in zip(human, judge)) / len(pairs),
                "within_one": sum(abs(h - j) <= 1 for h, j in zip(human, judge)) / len(pairs),
                "mae": sum(abs(h - j) for h, j in zip(human, judge)) / len(pairs),
                "quadratic_weighted_kappa": float(cohen_kappa_score(human, judge, weights="quadratic", labels=[1, 2, 3, 4, 5])),
            }
            report["disagreements"] += [{"case_id": c, "field": field, "human": h, "judge": j}
                                        for h, j, c in pairs if abs(h - j) >= 2]
    else:
        for field, column in (("abstained", "human_abstained (true/false)"), ("judge_correct", "human_judge_correct (true/false)")):
            pairs = []
            for row in human_rows:
                human = _parse_bool(row.get(column))
                judge_value = scored.get(row["case_id"], {}).get(field if field != "abstained" else "abstained_final")
                if human is not None and judge_value is not None:
                    pairs.append((human, bool(judge_value), row["case_id"]))
            if not pairs:
                continue
            report["fields"][field] = {
                "n": len(pairs),
                "agreement": sum(h == j for h, j, _ in pairs) / len(pairs),
                "cohen_kappa": float(cohen_kappa_score([p[0] for p in pairs], [p[1] for p in pairs])),
            }
            report["disagreements"] += [{"case_id": c, "field": field, "human": h, "judge": j} for h, j, c in pairs if h != j]
    write_json(run_directory / "metrics" / f"human_agreement_{component}.json", report)
    return report
