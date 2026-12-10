"""Thống kê mô tả không cần thư viện ngoài (để phần tính toán cốt lõi chạy được và kiểm thử được)."""
from __future__ import annotations

import math


def percentile(values: list[float], q: float) -> float | None:
    """Percentile theo phương pháp nội suy tuyến tính (giống numpy 'linear')."""
    data = sorted(v for v in values if v is not None)
    if not data:
        return None
    if len(data) == 1:
        return data[0]
    pos = (len(data) - 1) * q / 100.0
    low = math.floor(pos)
    high = math.ceil(pos)
    return data[low] + (data[high] - data[low]) * (pos - low)


def summarize(values: list[float], min_n_for_p99: int = 100) -> dict:
    data = [v for v in values if v is not None]
    if not data:
        return {"n": 0, "mean": None, "p50": None, "p95": None, "p99": None, "min": None, "max": None}
    return {
        "n": len(data),
        "mean": sum(data) / len(data),
        "p50": percentile(data, 50),
        "p95": percentile(data, 95),
        # P99 chỉ có ý nghĩa khi đủ mẫu; ít hơn thì để trống thay vì báo một con số gần bằng max.
        "p99": percentile(data, 99) if len(data) >= min_n_for_p99 else None,
        "min": min(data),
        "max": max(data),
    }


def mean(values) -> float | None:
    data = [v for v in values if v is not None]
    return sum(data) / len(data) if data else None


def sign_test(improved: int, worsened: int) -> float | None:
    """p-value hai phía của sign test (bỏ các cặp bằng nhau) — so sánh cặp trước/sau viết lại câu hỏi."""
    n = improved + worsened
    if n == 0:
        return None
    k = min(improved, worsened)
    tail = sum(math.comb(n, i) for i in range(0, k + 1)) / (2 ** n)
    return min(1.0, 2 * tail)


def bootstrap_ci(values: list[float], iterations: int = 2000, alpha: float = 0.05, seed: int = 42) -> tuple | None:
    """Khoảng tin cậy bootstrap (percentile) cho giá trị trung bình; seed cố định để tái lập."""
    import random
    data = [v for v in values if v is not None]
    if len(data) < 2:
        return None
    rng = random.Random(seed)
    means = sorted(sum(rng.choice(data) for _ in data) / len(data) for _ in range(iterations))
    return (percentile(means, 100 * alpha / 2), percentile(means, 100 * (1 - alpha / 2)))
