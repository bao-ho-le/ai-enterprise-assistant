"""Kiểm thử đơn vị cho phần tính toán xác định (không gọi API, không cần thư viện ngoài).
Dữ liệu ở đây là ví dụ nhỏ dựng tay để kiểm tra công thức, KHÔNG phải kết quả đánh giá."""
from __future__ import annotations

import math
import unittest

from . import constraints, metrics_retrieval, stats
from .relevance import covers, judge_hits
from .textnorm import longest_common_run, normalize


class TextNormTest(unittest.TestCase):
    def test_markdown_and_table_cells_are_normalized(self):
        self.assertEqual(normalize("**Bold** `code`\n| a |  b |"), "bold code a b")
        self.assertEqual(normalize("token_hash\nVARCHAR(512)\nNOT NULL, UNIQUE"), "token_hash varchar(512) not null, unique")

    def test_longest_common_run(self):
        self.assertEqual(longest_common_run(["a", "b", "c", "d"], ["x", "b", "c", "d", "y"]), 3)


class RelevanceTest(unittest.TestCase):
    EVIDENCE = [{"doc_id": "d", "quote": "refresh token có thời hạn hiệu lực 24 giờ"}]

    def test_full_quote_in_chunk(self):
        self.assertTrue(covers("... sinh refresh token có thời hạn hiệu lực 24 giờ, trạng thái ...", "d", self.EVIDENCE[0]))

    def test_wrong_document_is_not_relevant(self):
        self.assertFalse(covers("refresh token có thời hạn hiệu lực 24 giờ", "other", self.EVIDENCE[0]))

    def test_quote_split_across_chunks_uses_coverage_ratio(self):
        # 6/9 từ liên tiếp (>= 60%) nằm trong chunk -> vẫn tính là bao phủ
        self.assertTrue(covers("đoạn cuối: refresh token có thời hạn hiệu lực", "d", self.EVIDENCE[0]))
        self.assertFalse(covers("refresh token", "d", self.EVIDENCE[0]))


class RetrievalMetricTest(unittest.TestCase):
    EVIDENCE = [{"doc_id": "d", "quote": "alpha beta gamma"}, {"doc_id": "d", "quote": "delta epsilon zeta"}]
    HITS = [
        {"rank": 1, "doc_id": "d", "cosine": 0.80, "text": "unrelated text"},
        {"rank": 2, "doc_id": "d", "cosine": 0.70, "text": "xx alpha beta gamma yy"},
        {"rank": 3, "doc_id": "d", "cosine": 0.60, "text": "delta epsilon zeta"},
    ]

    def test_metrics_without_threshold(self):
        m = metrics_retrieval.case_metrics(self.HITS, self.EVIDENCE, k=3, threshold=None)
        self.assertEqual(m["hit"], 1.0)
        self.assertEqual(m["recall"], 1.0)
        self.assertAlmostEqual(m["precision"], 2 / 3)
        self.assertAlmostEqual(m["mrr"], 0.5)
        dcg = 1 / math.log2(3) + 1 / math.log2(4)
        idcg = 1 / math.log2(2) + 1 / math.log2(3)
        self.assertAlmostEqual(m["ndcg"], dcg / idcg)

    def test_k_cut_and_threshold(self):
        m = metrics_retrieval.case_metrics(self.HITS, self.EVIDENCE, k=1, threshold=None)
        self.assertEqual((m["hit"], m["recall"], m["mrr"]), (0.0, 0.0, 0.0))
        m = metrics_retrieval.case_metrics(self.HITS, self.EVIDENCE, k=3, threshold=0.65)
        self.assertEqual(m["recall"], 0.5)
        self.assertEqual(m["returned"], 2)
        m = metrics_retrieval.case_metrics(self.HITS, self.EVIDENCE, k=3, threshold=0.9)
        self.assertEqual((m["empty"], m["hit"]), (1.0, 0.0))

    def test_sweep_and_aggregate(self):
        rows = metrics_retrieval.sweep([{"case_id": "c1", "category": "x", "hits": self.HITS, "evidence": self.EVIDENCE}],
                                       ks=(1, 3), thresholds=(None,))
        agg = metrics_retrieval.aggregate(rows)
        self.assertEqual([a["k"] for a in agg], [1, 3])
        self.assertEqual(agg[1]["recall"], 1.0)

    def test_judge_hits_marks_relevance(self):
        judged = judge_hits(self.HITS, self.EVIDENCE)
        self.assertEqual([h["relevant"] for h in judged], [False, True, True])


class StatsTest(unittest.TestCase):
    def test_percentiles(self):
        values = list(range(1, 101))
        self.assertAlmostEqual(stats.percentile(values, 50), 50.5)
        self.assertAlmostEqual(stats.percentile(values, 95), 95.05)
        self.assertIsNone(stats.summarize(values[:20])["p99"])
        self.assertIsNotNone(stats.summarize(values)["p99"])

    def test_sign_test(self):
        self.assertAlmostEqual(stats.sign_test(5, 0), 0.0625)
        self.assertEqual(stats.sign_test(0, 0), None)


class ConstraintTest(unittest.TestCase):
    def test_language(self):
        self.assertEqual(constraints.detect_language("Kính gửi anh Minh, em xin đề nghị gia hạn thêm năm ngày."), "vi")
        self.assertEqual(constraints.detect_language("Dear John, please send the quotation by Friday."), "en")

    def test_markdown_detection(self):
        self.assertFalse(constraints.check_constraint({"type": "no_markdown"}, "## Title\n- item")["passed"])
        self.assertTrue(constraints.check_constraint({"type": "no_markdown"}, "1. Introduction\nPlain text • bullet")["passed"])

    def test_numbered_sections(self):
        text = "Báo cáo\n\n1. Tóm tắt\nNội dung\n\n2. Kết luận\nHết."
        self.assertTrue(constraints.check_constraint({"type": "numbered_sections"}, text)["passed"])

    def test_abstention_heuristic(self):
        self.assertTrue(constraints.looks_like_abstention("Tài liệu không đề cập đến phiên bản Redis."))
        self.assertFalse(constraints.looks_like_abstention("Refresh token có hiệu lực 24 giờ."))


if __name__ == "__main__":
    unittest.main()
