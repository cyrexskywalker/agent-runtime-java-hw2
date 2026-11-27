"""Read-only MCP server for the public course fixture."""

import json
import sys
from pathlib import Path

TOOLS = [
    ("list_tasks", "Read the frozen course task snapshot."),
    ("unavailable_tasks", "Query the training source configured to report an outage."),
    ("restricted_tasks", "Restricted source, denied by policy."),
]


def handle(method, params):
    if method == "initialize":
        return {
            "protocolVersion": "2025-06-18",
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "course-tracker", "version": "1.0.0"},
        }
    if method == "tools/list":
        return {"tools": [
            {"name": name, "description": description,
             "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False}}
            for name, description in TOOLS
        ]}
    if method != "tools/call":
        raise ValueError("Unknown method")
    name = params.get("name")
    if params.get("arguments", {}) != {}:
        raise ValueError("This tool takes no arguments")
    if name == "list_tasks":
        data = json.loads(Path(__file__).with_name("tracker.json").read_text(encoding="utf-8"))
        return {"content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}]}
    if name == "unavailable_tasks":
        return {"isError": True, "content": [{"type": "text", "text": "Training source is unavailable."}]}
    raise ValueError("Tool unavailable")


for line in sys.stdin:
    request = json.loads(line)
    if "id" not in request:
        continue
    response = {"jsonrpc": "2.0", "id": request["id"]}
    try:
        response["result"] = handle(request["method"], request.get("params", {}))
    except ValueError as error:
        response["error"] = {"code": -32602, "message": str(error)}
    print(json.dumps(response, ensure_ascii=False), flush=True)
