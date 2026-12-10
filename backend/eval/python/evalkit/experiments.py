"""Chạy thí nghiệm E1–E7: gọi Java runner (Maven profile "eval") cho từng biến thể rồi chấm điểm."""
from __future__ import annotations

import os
import shutil
import subprocess
from pathlib import Path

from . import paths
from .jsonio import read_json


def definitions() -> dict:
    data = read_json(paths.EVAL_ROOT / "experiments.json")
    return {k: v for k, v in data.items() if not k.startswith("_")}


def run_name(experiment: str, variant: str, mode: str, tag: str | None = None) -> str:
    # tag (vd "m35lite") phân biệt các lượt chạy bằng model chat khác model của ứng dụng.
    prefix = f"{experiment}-{tag}" if tag else experiment
    return f"{prefix}_{variant}_{mode}"


def variants(experiment: str, with_qa: bool = False) -> list[dict]:
    spec = definitions()[experiment]
    selected = list(spec["variants"])
    if with_qa:
        selected += spec.get("qa_variants", [])
    return selected


def maven_command() -> list[str]:
    """Lệnh Maven: EVAL_MVN nếu có (đường dẫn mvn/mvn.cmd), không thì mvnw của dự án, không thì mvn."""
    if os.environ.get("EVAL_MVN"):
        return [os.environ["EVAL_MVN"]]
    wrapper = paths.BACKEND_DIR / ("mvnw.cmd" if os.name == "nt" else "mvnw")
    if wrapper.exists() and (paths.BACKEND_DIR / ".mvn" / "wrapper" / "maven-wrapper.properties").exists():
        return [str(wrapper)]
    found = shutil.which("mvn")
    if not found:
        raise RuntimeError("Maven not found: install Maven, restore the Maven wrapper (.mvn/), or set EVAL_MVN.")
    return [found]


def java_command(components: list[str], props: dict, experiment_id: str, mode: str, extra: dict | None = None,
                 dry_run: bool = False) -> list[str]:
    try:
        maven = maven_command()
    except RuntimeError:
        if not dry_run:
            raise
        maven = ["mvn"]
    command = maven + ["-Peval", "test", f"-Deval.component={','.join(components)}",
                                 f"-Deval.experiment={experiment_id}", f"-Deval.mode={mode}"]
    for key, value in {**props, **(extra or {})}.items():
        command.append(f"-D{key}={value}")
    return command


def run(experiment: str, mode: str = "smoke", with_qa: bool = False, rpm: int | None = None,
        limit: int | None = None, dry_run: bool = False, tag: str | None = None,
        only: list[str] | None = None) -> list[str]:
    names = []
    for variant in variants(experiment, with_qa):
        if only and variant["name"] not in only:
            continue
        name = run_name(experiment, variant["name"], mode, tag)
        extra = {}
        # Model chat đánh giá (ghi đè model của ứng dụng chỉ trong lượt đánh giá) và hạn mức token embedding.
        if os.environ.get("EVAL_CHAT_MODEL"):
            extra["eval.chatModel"] = os.environ["EVAL_CHAT_MODEL"]
        if os.environ.get("EVAL_EMBED_TPM"):
            extra["eval.embedTpm"] = os.environ["EVAL_EMBED_TPM"]
        if rpm is not None and "eval.rpm" not in variant["props"]:
            extra["eval.rpm"] = rpm
        if limit:
            extra["eval.limit"] = limit
        command = java_command(variant["components"], variant["props"], name, mode, extra, dry_run)
        print("[evalkit] $", " ".join(command))
        if not dry_run:
            completed = subprocess.run(command, cwd=paths.BACKEND_DIR)
            if completed.returncode != 0:
                raise RuntimeError(f"Java runner failed for {name} (exit {completed.returncode}); see Maven output above.")
        names.append(name)
    return names


def run_dirs(experiment: str, mode: str, with_qa: bool = True, tag: str | None = None) -> list[Path]:
    out = []
    for variant in variants(experiment, with_qa):
        directory = paths.experiment_dir(run_name(experiment, variant["name"], mode, tag))
        if directory.exists():
            out.append(directory)
    return out
