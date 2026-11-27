import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

from run import JAR, ROOT


class LocalMarketTest(unittest.TestCase):
    def test_offline_candidate_and_invalid_package_preserve_active_version(self):
        self.assertTrue(JAR.is_file(), "Build the jar before running the integration test")
        with TemporaryDirectory() as temporary:
            root = Path(temporary)
            for directory in ("market", "tracker"):
                shutil.copytree(ROOT / directory, root / directory)
            state = root / ".tracker"
            state.mkdir()
            settings = state / "settings.json"
            market = state / "market"
            env = {key: value for key, value in os.environ.items()
                   if key not in {"OPENAI_API_KEY", "OPENAI_MODEL", "OPENAI_BASE_URL"}}

            def configured(version):
                settings.write_text(json.dumps({"marketVersion": version, "marketCheck": True,
                                                "autoUpdate": False}), encoding="utf-8")

            def chat(*lines):
                subprocess.run(["java", "-jar", str(JAR), "chat"], cwd=root, env=env,
                               input="\n".join((*lines, "/exit")) + "\n", text=True,
                               capture_output=True, check=True, timeout=15)
                return json.loads((market / "state.json").read_text(encoding="utf-8"))

            configured("v1")
            installed = chat("/market install open-task-export")
            active = installed["installed"]["open-task-export"]["active"]
            self.assertEqual(active["version"], "1.0.0")

            configured("v2")
            updated = chat("/market check")
            item = updated["installed"]["open-task-export"]
            self.assertEqual(item["candidate"]["version"], "1.1.0")
            self.assertEqual(item["active"], active)
            self.assertFalse((market / "checks").exists())

            configured("v3")
            package = root / "market/v3/open-task-export"
            package.mkdir(parents=True)
            (package.parent / "index.json").write_text('{"open-task-export":"1.2.0"}')
            (package / "SKILL.md").write_text("invalid skill")
            broken = chat()
            self.assertEqual(broken["installed"]["open-task-export"]["active"], active)
            self.assertTrue(broken["lastCheck"]["errors"])

            events = [json.loads(line) for line in (market / "events.jsonl").read_text().splitlines()]
            self.assertEqual(sum(event["type"] == "candidate" for event in events), 1)
            self.assertEqual(sum(event["type"] == "installed" for event in events), 1)
            self.assertTrue(any(event["type"] == "package_error" for event in events))
