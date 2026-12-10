"""Đường dẫn chuẩn của module đánh giá (tính từ vị trí package, không phụ thuộc thư mục làm việc)."""
from __future__ import annotations

from pathlib import Path

PYTHON_DIR = Path(__file__).resolve().parent.parent
EVAL_ROOT = PYTHON_DIR.parent              # backend/eval
BACKEND_DIR = EVAL_ROOT.parent             # backend
DATASETS = EVAL_ROOT / "datasets"
CORPUS = EVAL_ROOT / "corpus"
RESULTS = EVAL_ROOT / "results"
REPORTS = EVAL_ROOT / "reports"
CACHE = RESULTS / ".cache"


def dataset_dir(version: str = "v1") -> Path:
    return DATASETS / version


def corpus_dir(version: str = "v1") -> Path:
    return CORPUS / version


def experiment_dir(experiment_id: str) -> Path:
    return RESULTS / experiment_id
