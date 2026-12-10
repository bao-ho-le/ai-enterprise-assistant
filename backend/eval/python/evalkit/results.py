"""Đọc kết quả thô (JSONL do Java runner xuất) và ghép với dataset."""
from __future__ import annotations

from pathlib import Path

from . import paths
from .jsonio import read_json, read_jsonl


def run_dir(name: str) -> Path:
    path = Path(name)
    return path if path.is_dir() else paths.experiment_dir(name)


def attempts(directory: Path, component: str) -> list[dict]:
    file = directory / f"{component}.jsonl"
    return read_jsonl(file) if file.exists() else []


def final_rows(directory: Path, component: str) -> list[dict]:
    """Dòng cuối cùng (lần thử cuối) của mỗi case — dùng để tính chỉ số chất lượng."""
    latest: dict[str, dict] = {}
    for row in attempts(directory, component):
        if row.get("final_attempt", True):
            latest[row["case_id"]] = row
    return list(latest.values())


def successful(rows: list[dict]) -> list[dict]:
    return [r for r in rows if r.get("status") == "success"]


def runs_metadata(directory: Path) -> list[dict]:
    file = directory / "runs.jsonl"
    return read_jsonl(file) if file.exists() else []


def dataset_index(version: str, file_name: str) -> dict[str, dict]:
    return {row["id"]: row for row in read_jsonl(paths.dataset_dir(version) / file_name)}


def corpus_texts(version: str = "v1") -> dict[str, str]:
    manifest = read_json(paths.corpus_dir(version) / "manifest.json")
    texts = {}
    for doc in manifest["documents"]:
        file = paths.corpus_dir(version) / "extracted" / f"{doc['doc_id']}.pages.txt"
        texts[doc["doc_id"]] = file.read_text(encoding="utf-8") if file.exists() else ""
    return texts


def corpus_titles(version: str = "v1") -> dict[str, str]:
    manifest = read_json(paths.corpus_dir(version) / "manifest.json")
    return {doc["doc_id"]: doc["title"] for doc in manifest["documents"]}
