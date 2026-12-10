"""Tests for the bounded PEE GitHub execution worker."""
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

RUNNER_PATH = Path(__file__).resolve().parents[1] / ".github" / "scripts" / "pee_agent_runner.py"
SPEC = importlib.util.spec_from_file_location("pee_agent_runner", RUNNER_PATH)
runner = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runner)


class AgentRunnerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        (self.root / ".pee").mkdir()
        (self.root / "pee-scripts").mkdir()
        runner.ROOT = self.root
        runner.REQUEST = self.root / ".pee" / "request.json"
        runner.RESULTS = self.root / ".pee" / "results"
        os.environ["GITHUB_REPOSITORY"] = "test/private-repo"
        os.environ["GITHUB_SHA"] = "abc123"
        os.environ["GITHUB_RUN_ID"] = "42"
        os.environ["GITHUB_REF"] = "refs/heads/test"
        os.environ["ACTIONS_RUNTIME_TOKEN"] = "must-not-reach-script"

    def tearDown(self):
        self.temp.cleanup()
        os.environ.pop("ACTIONS_RUNTIME_TOKEN", None)

    def write_request(self, **values):
        request = {
            "version": 1,
            "request_id": "unit-test-1",
            "operation": "run_python",
            "script": "pee-scripts/task.py",
        }
        request.update(values)
        runner.REQUEST.write_text(json.dumps(request), encoding="utf-8")

    def test_runs_script_and_captures_structured_output(self):
        (self.root / "pee-scripts" / "task.py").write_text(
            "import os\nprint('agent-output')\nprint(6 * 7)\n"
            "print(os.getenv('ACTIONS_RUNTIME_TOKEN'))\n",
            encoding="utf-8",
        )
        self.write_request()

        exit_code = runner.main()

        result = json.loads((runner.RESULTS / "result.json").read_text(encoding="utf-8"))
        self.assertEqual(exit_code, 0)
        self.assertEqual(result["status"], "success")
        self.assertEqual(result["request_id"], "unit-test-1")
        self.assertEqual(result["commit"], "abc123")
        self.assertIn("agent-output", result["stdout"])
        self.assertIn("42", result["stdout"])
        self.assertEqual(result["stderr"], "")
        self.assertNotIn("must-not-reach-script", result["stdout"])

    def test_rejects_path_traversal(self):
        self.write_request(script="pee-scripts/../../outside.py")

        exit_code = runner.main()

        result = json.loads((runner.RESULTS / "result.json").read_text(encoding="utf-8"))
        self.assertEqual(exit_code, 1)
        self.assertEqual(result["status"], "error")
        self.assertIn("Invalid script path", result["error"])

    def test_rejects_unknown_operation(self):
        self.write_request(operation="run_shell")

        exit_code = runner.main()

        result = json.loads((runner.RESULTS / "result.json").read_text(encoding="utf-8"))
        self.assertEqual(exit_code, 1)
        self.assertEqual(result["status"], "error")
        self.assertIn("Unsupported operation", result["error"])


if __name__ == "__main__":
    unittest.main()
