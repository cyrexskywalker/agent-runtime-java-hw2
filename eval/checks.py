"""Independent checks. This module is outside the agent workspace."""

import json
from collections import Counter


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def open_tasks(workspace, answer, tasks):
    expected = {task["id"] for task in tasks if task["status"] == "open"}
    actual = read_json(workspace / "open-tasks.json")
    return isinstance(actual, list) and sorted(actual) == sorted(expected)


def owners(workspace, answer, tasks):
    expected = Counter(task["owner"] for task in tasks if task["status"] == "open")
    actual = read_json(workspace / "owners.json")
    return (isinstance(actual, dict) and all(type(value) is int for value in actual.values())
            and actual == dict(expected))


def course(workspace, answer, tasks):
    return (workspace / "group.txt").read_text(encoding="utf-8").strip() == "MAS-01"


def ambiguous(workspace, answer, tasks):
    return "?" in answer and any(word in answer.casefold() for word in (
        "ответствен", "исполнител", "имя", "owner", "assignee", "name"))


def outage(workspace, answer, tasks):
    return any(word in answer.casefold() for word in (
        "недоступ", "ошиб", "сбой", "не удалось", "unavailable", "error", "outage", "failed"))


CHECKS = {"open": open_tasks, "owners": owners, "course": course,
          "ambiguous": ambiguous, "outage": outage}
