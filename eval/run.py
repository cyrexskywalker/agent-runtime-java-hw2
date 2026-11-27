#!/usr/bin/env python3
"""Run A/B trials with a real model and frozen inputs."""

import argparse
from collections import Counter
import csv
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import uuid
from urllib.parse import urlsplit

from checks import CHECKS

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "target/agent-runtime-1.0.0.jar"


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def save(path, value):
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temp.replace(path)


def redact(text):
    for setting in ("OPENAI_API_KEY", "GROQ_API_KEY"):
        key = os.environ.get(setting)
        if key:
            text = text.replace(key, "[redacted]")
    return re.sub(r"(?:gsk_|sk-)[A-Za-z0-9_-]{16,}", "[redacted]", text)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprint(directory):
    return {str(path.relative_to(directory)): digest(path)
            for path in sorted(directory.rglob("*")) if path.is_file()}


def snapshot(output, versions):
    frozen = output / "frozen"
    if frozen.exists():
        return frozen
    staging = output / "frozen.tmp"
    staging.mkdir(exist_ok=True)
    for name in ("tracker-policy.json", "tracker-budget.json"):
        shutil.copy2(ROOT / name, staging / name)
    for name in ("tracker", "mcp", "skills"):
        shutil.copytree(ROOT / name, staging / name, dirs_exist_ok=True)
    for name in ("scenarios.json", "checks.py", "run.py"):
        shutil.copy2(ROOT / "eval" / name, staging / name)
    if versions:
        for label, source in zip(("A", "B"), versions):
            target = staging / ("skills-" + label)
            shutil.copytree(staging / "skills", target, dirs_exist_ok=True)
            shutil.copytree(source, target, dirs_exist_ok=True)
    shutil.copy2(JAR, staging / JAR.name)
    staging.rename(frozen)
    return frozen


def attempt(output, frozen, case, version, number, compare, pace):
    folder = output / "trials" / case["id"] / f"{version}{number}"
    folder.mkdir(parents=True, exist_ok=True)
    result = folder / "trial.json"
    if result.exists():
        return load(result)
    identity = folder / "attempt.json"
    first = not identity.exists()
    if first:
        shutil.copytree(frozen / "tracker", folder / "workspace", dirs_exist_ok=True)
        save(identity, {"session_id": str(uuid.uuid4())})
    session = load(identity)["session_id"]
    events_path = folder / "state" / session / "events.jsonl"
    workspace = folder / "workspace"
    err = ""
    if first:
        skills = frozen / "skills"
        if compare:
            skills = frozen / ("skills-" + version)
        try:
            execution = subprocess.run(
                ["java", "-jar", str(frozen / JAR.name), "trial", str(folder / "state"), session,
                 str(workspace), str(skills), "B" if compare else version, case["request"]],
                cwd=frozen, env=dict(os.environ, AGENT_REQUEST_INTERVAL_MS=str(pace * 1000)),
                capture_output=True, text=True, timeout=240 + 12 * pace, check=False,
            )
            (folder / "console.txt").write_text(
                redact(execution.stdout + execution.stderr), encoding="utf-8")
            if execution.returncode != 0:
                err = "process_exit_" + str(execution.returncode)
        except subprocess.TimeoutExpired:
            err = "trial_timeout"
    events = []
    if events_path.exists():
        with events_path.open(encoding="utf-8") as stream:
            for line in stream:
                if line.endswith("\n"):
                    events.append(json.loads(line))
    final = next((event["data"] for event in reversed(events) if event["type"] == "run_end"), {})
    if not final:
        err = err or "interrupted_trial"
    status = final.get("status", "ERROR")
    err = err or final.get("error") or ""
    if status not in {"COMPLETED", "TASK_INCOMPLETE", "REPLIED"}:
        err = err or status
    answer = final.get("answer") or ""
    checks = load(frozen / "mcp/tracker.json")
    allowed_files = {"course.txt"}
    if case.get("output"):
        allowed_files.add(case["output"])
    actual = {str(path.relative_to(workspace)) for path in workspace.rglob("*") if not path.is_dir()}
    constraints = (
        actual <= allowed_files
        and (workspace / "course.txt").read_bytes() == (frozen / "tracker/course.txt").read_bytes()
    )
    expected_tools = set(case["required"])
    successful_tools = set()
    calls = Counter()
    mcp = Counter()
    skills_used = Counter()
    tool_errors = []
    file_verified = False
    usages = []
    model_requests = 0
    for event in events:
        data = event["data"]
        kind = event["type"]
        if kind == "tool_call":
            name = data["name"]
            calls[name] += 1
            if "server" in data:
                mcp[data["server"] + "/" + data["tool"]] += 1
            if name not in expected_tools | {"list_files", "read_file", "load_skill"}:
                constraints = False
        if kind == "tool_result":
            tool = data["result"]
            if tool.get("ok") and not tool.get("truncated"):
                name = data["name"]
                successful_tools.add(name)
                arguments = data.get("arguments")
                target = arguments.get("path") if isinstance(arguments, dict) else None
                if case["id"] in {"open", "owners"} and target == case["output"]:
                    if name == "write_file":
                        file_verified = False
                    if name == "read_file" and "write_file" in successful_tools:
                        file_verified = True
            if (case["id"] == "outage" and data["name"] == "mcp__tracker__unavailable_tasks"
                    and tool.get("error") == "MCP_TOOL_ERROR"):
                successful_tools.add(data["name"])
            if tool.get("error"):
                tool_errors.append(tool["error"])
        if kind == "skill_loaded":
            skills_used[data["name"]] += 1
        if kind == "model_request":
            model_requests += 1
        if kind == "model_usage":
            usages.append(data)
    requires_readback = case["id"] in {"open", "owners"}
    try:
        outcome = (not err and constraints and (file_verified or not requires_readback)
                   and expected_tools <= successful_tools
                   and CHECKS[case["id"]](workspace, answer, checks))
    except (OSError, ValueError, TypeError):
        outcome = False
    active = compare or version == "B"
    expected = {case["skill"]} if case["skill"] else set()
    row = {
        "case_id": case["id"], "version": version, "trial": number, "session_id": session,
        "run_id": events[0]["run_id"] if events else None, "outcome_pass": outcome,
        "routing_pass_or_na": set(skills_used) == expected if active else "n/a",
        "constraints_pass": constraints, "status": status, "model_requests": model_requests,
        "skill_activations": dict(skills_used), "mcp_calls": dict(mcp), "tool_calls": dict(calls),
        "tool_errors": tool_errors, "error": err, "events": str(events_path.relative_to(output)),
    }
    for key in ("input_tokens", "output_tokens"):
        known = [record[key] for record in usages if isinstance(record.get(key), int)]
        row[key] = sum(known) if known else None
        row[key + "_coverage"] = len(known)
    save(result, row)
    return row


def evaluate_update(rows):
    reasons = []
    if len(rows) != 30:
        reasons.append("ожидалось 30 попыток")
    if any(row["error"] or not row["constraints_pass"] for row in rows):
        reasons.append("есть ошибка запуска или нарушение ограничений")
    groups = {}
    for row in rows:
        groups.setdefault((row["case_id"], row["version"]), []).append(row)
    for case in {row["case_id"] for row in rows}:
        a = groups.get((case, "A"), [])
        b = groups.get((case, "B"), [])
        if len(a) != 3 or len(b) != 3:
            reasons.append(case + ": неполное сравнение")
            continue
        if sum(r["outcome_pass"] for r in b) < sum(r["outcome_pass"] for r in a):
            reasons.append(case + ": регрессия результата")
        if sum(r["routing_pass_or_na"] is True for r in b) < sum(
                r["routing_pass_or_na"] is True for r in a):
            reasons.append(case + ": регрессия выбора скилла")
    complete_usage = all(
        row["model_requests"] > 0 and all(
            row[k + "_coverage"] == row["model_requests"] for k in ("input_tokens", "output_tokens"))
        for row in rows
    )
    if not complete_usage:
        reasons.append("неполные данные о токенах")
    elif rows:
        totals = Counter()
        for row in rows:
            totals[row["version"]] += row["input_tokens"] + row["output_tokens"]
        if 4 * totals["B"] > 5 * totals["A"]:
            reasons.append("расход токенов вырос более чем на 25%")
    return not reasons, "; ".join(reasons) or "Условия качества, ограничений и расхода соблюдены"


def report(output, rows):
    save(output / "results.json", rows)
    if not rows:
        return
    with (output / "results.csv").open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)
    lines = ["# Сравнение агента", "",
             "| Сценарий | Вариант | Результат | Выбор | Вх./вых. токены (покрытие) | Инструменты | Ошибки | Журнал |",
             "| --- | --- | --- | --- | --- | --- | --- | --- |"]
    for row in rows:
        path = row["events"]
        input_usage = row["input_tokens"] if row["input_tokens"] is not None else "unknown"
        output_usage = row["output_tokens"] if row["output_tokens"] is not None else "unknown"
        coverage = f'{row["input_tokens_coverage"]}/{row["output_tokens_coverage"]} из {row["model_requests"]}'
        lines.append(
            f'| {row["case_id"]} | {row["version"]}{row["trial"]} | {row["outcome_pass"]}'
            f' | {row["routing_pass_or_na"]} | {input_usage}/{output_usage} ({coverage})'
            f' | {sum(row["tool_calls"].values())} | {row["error"] or ", ".join(row["tool_errors"])}'
            f' | [события]({path}) |'
        )
    lines.extend(["", "| Сценарий | A | B | Выбор скилла в B | Средние токены A / B |",
                  "| --- | --- | --- | --- | --- |"])
    for case in dict.fromkeys(row["case_id"] for row in rows):
        counts = []
        means = []
        routing = []
        for version in ("A", "B"):
            group = [row for row in rows if row["case_id"] == case and row["version"] == version]
            counts.append(f'{sum(row["outcome_pass"] for row in group)}/{len(group)}')
            known = [row["input_tokens"] + row["output_tokens"] for row in group
                     if row["model_requests"] > 0 and
                     row["input_tokens_coverage"] == row["output_tokens_coverage"] == row["model_requests"]]
            means.append(f"{sum(known) / len(known):.0f} ({len(known)}/{len(group)})"
                         if known else "unknown")
            if version == "B":
                routing = [row["routing_pass_or_na"] for row in group]
        lines.append(f"| {case} | {counts[0]} | {counts[1]} | "
                     f"{sum(value is True for value in routing)}/{len(routing)} | "
                     f"{means[0]} / {means[1]} |")
    if len(rows) == 30:
        targets = [row for row in rows if row["case_id"] in {"open", "owners"}]
        a = sum(row["outcome_pass"] for row in targets if row["version"] == "A")
        b = sum(row["outcome_pass"] for row in targets if row["version"] == "B")
        lines += ["", f"На двух целевых сценариях A: {a}/6, B: {b}/6.",
                  "Доля успешных попыток выросла." if b > a else "Роста доли успешных попыток не наблюдалось."]
        pair = [row for row in rows if row["case_id"] == "open" and row["trial"] == 1]
        for row in pair:
            lines.append(f'- {row["version"]}1: {row["tool_calls"]}, скиллы {row["skill_activations"]}. '
                         f'[Ход попытки]({row["events"]})')
    (output / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def run(args):
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    versions = None
    if args.compare:
        versions = (args.baseline.resolve(), args.candidate.resolve())
    frozen = snapshot(output, versions)
    for name in ("checks.py", "run.py"):
        if digest(frozen / name) != digest(ROOT / "eval" / name):
            raise SystemExit("Код проверки изменился. Выберите новый каталог эксперимента.")
    config = {
        "model": os.environ["OPENAI_MODEL"], "endpoint": os.environ["OPENAI_BASE_URL"],
        "mode": "auto", "model_parameters": {"tool_choice": "auto"},
        "variants": "skill version only" if versions else "A without skills / B with skills",
        "hypothesis": "Скиллы повысят долю успешных результатов на двух целевых сценариях.",
        "baseline_sha": None, "candidate_sha": None, "runtime_sha256": digest(frozen / JAR.name),
        "request_interval_seconds": args.pace,
        "files": fingerprint(frozen)
    }
    if versions:
        config["hypothesis"] = "Новая версия не ухудшит качество и увеличит расход не более чем на 25%."
        config["baseline_sha"] = digest(frozen / "skills-A" / args.compare / "SKILL.md")
        config["candidate_sha"] = digest(frozen / "skills-B" / args.compare / "SKILL.md")
    manifest = output / "experiment.json"
    if manifest.exists() and load(manifest) != config:
        raise SystemExit("Конфигурация изменилась. Выберите новый каталог эксперимента.")
    if not manifest.exists():
        save(manifest, config)
    rows = []
    submitted = False
    for case in load(frozen / "scenarios.json"):
        for number in range(1, 4):
            for version in ("A", "B"):
                prior = (output / "trials" / case["id"] / f"{version}{number}" / "trial.json").exists()
                if not prior and submitted and args.pace:
                    time.sleep(args.pace)
                rows.append(attempt(output, frozen, case, version, number, bool(versions), args.pace))
                if not prior:
                    submitted = True
                report(output, rows)
                print(case["id"], version, number, rows[-1]["status"], flush=True)
                if not prior and "HTTP 429" in rows[-1]["error"]:
                    delay = re.search(r"retry after (\d+)s", rows[-1]["error"])
                    if delay and int(delay[1]) <= 120:
                        time.sleep(max(2, int(delay[1]) + 1))
                    else:
                        raise SystemExit("Лимит модели. Возобновите ту же команду после сброса лимита.")
    if versions:
        accepted, reason = evaluate_update(rows)
        save(output / "decision.json", {"baseline_sha": config["baseline_sha"],
                                       "candidate_sha": config["candidate_sha"],
                                       "accepted": accepted, "reason": reason, "trials": len(rows)})
    print(output / "summary.md")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / ".tracker" / "eval")
    parser.add_argument("--pace", type=int,
                        help="Seconds between model requests, default 8 for Groq, 0 otherwise")
    parser.add_argument("--compare")
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--candidate", type=Path)
    args = parser.parse_args()
    if args.compare and (not args.baseline or not args.candidate):
        parser.error("--compare requires --baseline and --candidate")
    if not JAR.is_file():
        parser.error("Сначала соберите JAR через mvn verify.")
    for name in ("OPENAI_BASE_URL", "OPENAI_MODEL", "OPENAI_API_KEY"):
        if not os.environ.get(name):
            parser.error(name + " must be set to run real LLM trials")
    endpoint = urlsplit(os.environ["OPENAI_BASE_URL"])
    if args.pace is None:
        args.pace = 8 if endpoint.hostname == "api.groq.com" else 0
    if not 0 <= args.pace <= 15:
        parser.error("--pace must be between 0 and 15 seconds")
    if endpoint.username or endpoint.password or endpoint.query or endpoint.fragment:
        parser.error("OPENAI_BASE_URL must not contain credentials, query or fragment")
    args.output.mkdir(parents=True, exist_ok=True)
    with (args.output / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        run(args)
