"""CLI của module đánh giá. Chạy từ thư mục backend/eval/python:

    python -m evalkit validate
    python -m evalkit run E1 --mode smoke --rpm 12
    python -m evalkit score E1_base_smoke [--no-judge] [--no-ragas]
    python -m evalkit score-exp E3 --mode smoke
    python -m evalkit report --mode smoke --name smoke
    python -m evalkit human-sample E6_base_full generation --n 40
    python -m evalkit agreement E6_base_full generation reports/human/E6_base_full_generation_sample.csv
    python -m evalkit corpus-docx ../../BCDK2_C02.docm
    python -m evalkit selftest
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from . import experiments, paths, scoring


def _score(directory: Path, judge: bool, ragas: bool) -> dict:
    if not directory.exists():
        raise SystemExit(f"Run directory not found: {directory}")
    summary = {}
    for component, function in (("intent", lambda: scoring.score_intent(directory)),
                                ("retrieval", lambda: scoring.score_retrieval(directory)),
                                ("rewrite", lambda: scoring.score_rewrite(directory, use_judge=judge)),
                                ("qa", lambda: scoring.score_qa(directory, use_judge=judge, use_ragas=ragas)),
                                ("generation", lambda: scoring.score_generation(directory, use_judge=judge))):
        if (directory / f"{component}.jsonl").exists():
            print(f"[evalkit] scoring {directory.name}/{component} ...")
            summary[component] = function()
    summary["performance"] = scoring.score_performance(directory)
    return summary


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="evalkit", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("validate", help="validate datasets against schema and extracted corpus text")

    run = sub.add_parser("run", help="run the Java runner for an experiment (real Gemini/Qdrant)")
    run.add_argument("experiment", choices=sorted(experiments.definitions()))
    run.add_argument("--mode", choices=["smoke", "full"], default="smoke")
    run.add_argument("--with-qa", action="store_true", help="also run the costly end-to-end QA variants")
    run.add_argument("--rpm", type=int, default=12, help="Gemini chat requests per minute budget (free tier: 15)")
    run.add_argument("--limit", type=int, default=None)
    run.add_argument("--dry-run", action="store_true")
    run.add_argument("--score", action="store_true", help="score the runs right after they finish")
    run.add_argument("--tag", default=None, help="run-name tag, e.g. the evaluation chat model")
    run.add_argument("--only", nargs="*", default=None, help="only these variant names")

    score = sub.add_parser("score", help="compute metrics for one or more run directories")
    score.add_argument("runs", nargs="+")
    score.add_argument("--no-judge", action="store_true")
    score.add_argument("--no-ragas", action="store_true")

    score_exp = sub.add_parser("score-exp", help="score every variant of an experiment")
    score_exp.add_argument("experiment", choices=sorted(experiments.definitions()))
    score_exp.add_argument("--mode", choices=["smoke", "full"], default="smoke")
    score_exp.add_argument("--no-judge", action="store_true")
    score_exp.add_argument("--no-ragas", action="store_true")
    score_exp.add_argument("--tag", default=None)

    report = sub.add_parser("report", help="build aggregate CSV, charts and the HTML report")
    report.add_argument("--runs", nargs="*", help="run directory names (default: all runs of --mode)")
    report.add_argument("--mode", choices=["smoke", "full"], default=None)
    report.add_argument("--name", default=None)

    human = sub.add_parser("human-sample", help="export a blind sample for human rating")
    human.add_argument("run")
    human.add_argument("component", choices=["generation", "rewrite", "qa"])
    human.add_argument("--n", type=int, default=40)

    agree = sub.add_parser("agreement", help="compare filled human ratings with the LLM judge")
    agree.add_argument("run")
    agree.add_argument("component", choices=["generation", "rewrite", "qa"])
    agree.add_argument("csv")

    corpus = sub.add_parser("corpus-docx", help="convert the report .docm into the corpus .docx (drops VBA only)")
    corpus.add_argument("docm")
    corpus.add_argument("--out", default=str(paths.corpus_dir("v1") / "bao_cao_do_an_c02.docx"))

    sub.add_parser("selftest", help="unit tests of the deterministic metric code")

    args = parser.parse_args(argv)
    if args.command == "validate":
        from .validate import validate
        report_data = validate()
        print(json.dumps(report_data, ensure_ascii=False, indent=2))
        return 1 if any(v["errors"] for v in report_data.values()) else 0
    if args.command == "run":
        names = experiments.run(args.experiment, args.mode, args.with_qa, args.rpm, args.limit, args.dry_run,
                                args.tag, args.only)
        if args.score and not args.dry_run:
            for name in names:
                _score(paths.experiment_dir(name), True, True)
        return 0
    if args.command == "score":
        for name in args.runs:
            _score(paths.experiment_dir(name) if not Path(name).is_dir() else Path(name), not args.no_judge, not args.no_ragas)
        return 0
    if args.command == "score-exp":
        for directory in experiments.run_dirs(args.experiment, args.mode, tag=args.tag):
            _score(directory, not args.no_judge, not args.no_ragas)
        return 0
    if args.command == "report":
        from .report import build
        if args.runs:
            directories = [paths.experiment_dir(r) if not Path(r).is_dir() else Path(r) for r in args.runs]
        else:
            suffix = f"_{args.mode}" if args.mode else ""
            directories = sorted(d for d in paths.RESULTS.iterdir()
                                 if d.is_dir() and not d.name.startswith((".", "index", "corpus")) and d.name.endswith(suffix))
        if not directories:
            raise SystemExit("No run directories found to report on.")
        file = build(directories, args.name or (args.mode or "custom"))
        print(f"[evalkit] report written to {file}")
        return 0
    if args.command == "human-sample":
        from .human_agreement import export_sample
        print(export_sample(paths.experiment_dir(args.run), args.component, args.n))
        return 0
    if args.command == "agreement":
        from .human_agreement import agreement
        print(json.dumps(agreement(paths.experiment_dir(args.run), args.component, Path(args.csv)), ensure_ascii=False, indent=2))
        return 0
    if args.command == "corpus-docx":
        from .corpus import docm_to_docx
        print(docm_to_docx(Path(args.docm), Path(args.out)))
        return 0
    if args.command == "selftest":
        import unittest
        from . import selftest
        result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromModule(selftest))
        return 0 if result.wasSuccessful() else 1
    return 1


if __name__ == "__main__":
    sys.exit(main())
