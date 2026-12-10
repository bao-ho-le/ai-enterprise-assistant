"""Chỉ số truy xuất xác định (deterministic) — không gọi LLM.

Đầu vào mỗi case: danh sách hit đã xếp hạng (rank, doc_id, cosine, text) lấy ở độ sâu D (mặc định 10)
KHÔNG áp ngưỡng, cùng danh sách bằng chứng (evidence) của dataset. Cấu hình (K, ngưỡng t) được mô
phỏng bằng cách lọc hit có cosine >= t rồi lấy K hit đầu — tương đương chạy lại retriever với
maxResults=K, minScore=t vì Qdrant trả kết quả theo điểm giảm dần (xem README, mục phương pháp).

Định nghĩa (độ liên quan nhị phân, xem relevance.py):
  Hit@K      = 1 nếu có ít nhất một chunk liên quan trong top-K, ngược lại 0.
  Recall@K   = số bằng chứng được bao phủ bởi top-K / tổng số bằng chứng của câu hỏi.
  Precision@K= số chunk liên quan trong top-K / số chunk thực sự trả về (sau ngưỡng).
  MRR@K      = 1 / thứ hạng của chunk liên quan đầu tiên trong top-K (0 nếu không có).
  nDCG@K     = DCG@K / IDCG@K, DCG = sum(rel_i / log2(i+1)); IDCG tính trên số chunk liên quan tìm thấy
               trong toàn bộ danh sách độ sâu D (pooling) — nếu không có chunk liên quan nào thì nDCG = 0.
  Empty@K    = 1 nếu sau khi áp ngưỡng không còn hit nào (QA sẽ nhận "No relevant passages were found.").
Giá trị trung bình là macro-average trên các câu hỏi.
"""
from __future__ import annotations

import math

from .relevance import judge_hits

DEFAULT_KS = (1, 3, 5, 10)
DEFAULT_THRESHOLDS = (None, 0.5, 0.65, 0.75)


def _dcg(relevances: list[int]) -> float:
    return sum(rel / math.log2(i + 2) for i, rel in enumerate(relevances))


def case_metrics(hits: list[dict], evidence: list[dict], k: int, threshold: float | None,
                 judged: list[dict] | None = None) -> dict:
    judged = judged if judged is not None else judge_hits(hits, evidence)
    pool_relevant = sum(1 for h in judged if h["relevant"])
    filtered = [h for h in judged if threshold is None or (h.get("cosine") is not None and h["cosine"] >= threshold)]
    top = filtered[:k]
    rels = [1 if h["relevant"] else 0 for h in top]
    covered = set()
    for h in top:
        covered.update(h["covers_evidence"])
    first = next((i for i, rel in enumerate(rels) if rel), None)
    ideal = _dcg([1] * min(k, pool_relevant))
    return {
        "hit": 1.0 if any(rels) else 0.0,
        "recall": len(covered) / len(evidence) if evidence else None,
        "precision": (sum(rels) / len(top)) if top else 0.0,
        "mrr": 1.0 / (first + 1) if first is not None else 0.0,
        "ndcg": (_dcg(rels) / ideal) if ideal > 0 else 0.0,
        "empty": 1.0 if not top else 0.0,
        "returned": len(top),
    }


def sweep(cases: list[dict], ks=DEFAULT_KS, thresholds=DEFAULT_THRESHOLDS) -> list[dict]:
    """cases: [{"case_id", "category", "hits", "evidence"}] -> một dòng / (case, K, ngưỡng)."""
    rows = []
    for case in cases:
        judged = judge_hits(case["hits"], case["evidence"])
        for threshold in thresholds:
            for k in ks:
                m = case_metrics(case["hits"], case["evidence"], k, threshold, judged)
                rows.append({"case_id": case["case_id"], "category": case.get("category"), "k": k,
                             "threshold": "none" if threshold is None else threshold, **m})
    return rows


def aggregate(rows: list[dict], group_keys=("k", "threshold")) -> list[dict]:
    groups: dict[tuple, list[dict]] = {}
    for row in rows:
        groups.setdefault(tuple(row[g] for g in group_keys), []).append(row)
    out = []
    # Sắp số theo giá trị số (K = 1, 3, 5, 10), chuỗi ("none", tên nhóm) theo thứ tự chữ.
    def order(value):
        return (0, value, "") if isinstance(value, (int, float)) else (1, 0, str(value))

    for key, members in sorted(groups.items(), key=lambda item: tuple(order(x) for x in item[0])):
        agg = dict(zip(group_keys, key))
        agg["n"] = len(members)
        for metric in ("hit", "recall", "precision", "mrr", "ndcg", "empty"):
            values = [m[metric] for m in members if m[metric] is not None]
            agg[metric] = sum(values) / len(values) if values else None
        out.append(agg)
    return out
