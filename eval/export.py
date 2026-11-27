#!/usr/bin/env python3
"""Copy evaluation reports and event journals into a submission directory."""

import argparse
import json
from pathlib import Path
import shutil
import subprocess
import uuid


ROOT = Path(__file__).resolve().parents[1]
STATE = ROOT / ".tracker"


def copy_eval(source, target):
    source = source.resolve()
    with (source / "results.json").open(encoding="utf-8") as stream:
        rows = json.load(stream)
    target.mkdir(parents=True, exist_ok=True)
    for name in ("experiment.json", "results.json", "results.csv", "summary.md", "decision.json"):
        if (source / name).is_file():
            shutil.copy2(source / name, target / name)
    missing = 0
    for row in rows:
        journal = Path(row["events"])
        original = (source / journal).resolve()
        if not original.is_relative_to(source) or not original.is_file():
            missing += 1
            continue
        destination = target / original.relative_to(source)
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(original, destination)
    print(f"{target}: {len(rows)} попыток, {missing} журналов отсутствует")


def copy_session(session_id, target):
    session = str(uuid.UUID(session_id))
    source = STATE / session / "events.jsonl"
    doctor = subprocess.check_output(
        ["java", "-jar", str(ROOT / "target/agent-runtime-1.0.0.jar"), "session-report", session],
        cwd=ROOT,
    )
    json.loads(doctor)
    target.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, target / "events.jsonl")
    (target / "doctor.json").write_bytes(doctor)
    print(target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--session", action="append", default=[])
    parser.add_argument("--with-eval", action="store_true")
    parser.add_argument("--comparison", action="append", default=[])
    args = parser.parse_args()
    if not (args.session or args.with_eval or args.comparison):
        parser.error("Specify --session, --with-eval or --comparison")
    evidence = ROOT / "evidence"
    if args.with_eval:
        copy_eval((STATE / "eval").resolve(), evidence / "eval")
    for session in args.session:
        copy_session(session, evidence / "sessions" / str(uuid.UUID(session)))
    for key in args.comparison:
        if not key or any(character not in "abcdefghijklmnopqrstuvwxyz0123456789-" for character in key):
            parser.error("Invalid comparison key")
        source = (STATE / "market" / "checks" / key).resolve()
        target = evidence / "comparisons" / key
        copy_eval(source, target)
        if (source / "versions").is_dir():
            shutil.copytree(source / "versions", target / "versions", dirs_exist_ok=True)
        shutil.copy2(STATE / "market" / "events.jsonl", evidence / "market-events.jsonl")


if __name__ == "__main__":
    main()
