import json
import tempfile
import unittest
from pathlib import Path

from pee_runtime import configure_workspace, delete_file, list_files, read_file, run_code, run_task, write_file


class WorkspaceRuntimeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        configure_workspace(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def test_write_read_and_list(self):
        write_file("src/main.py", "print('hello')")
        self.assertEqual(read_file("src/main.py"), "print('hello')")
        entries = list_files("src")
        self.assertEqual(entries[0]["name"], "main.py")
        self.assertFalse(entries[0]["is_dir"])

    def test_delete_file(self):
        write_file("remove.txt", "temporary")
        self.assertTrue(delete_file("remove.txt"))
        with self.assertRaises(FileNotFoundError):
            read_file("remove.txt")

    def test_reject_path_traversal(self):
        with self.assertRaises(ValueError):
            write_file("../outside.txt", "nope")

    def test_persistent_execution_namespace(self):
        self.assertEqual(run_code("answer = 41"), "(no output)")
        self.assertIn("42", run_code("print(answer + 1)"))


    def test_structured_task_success(self):
        result = json.loads(run_task("print(6 * 7)"))
        self.assertEqual(result["exit_code"], 0)
        self.assertEqual(result["stdout"].strip(), "42")
        self.assertIsNone(result["error"])

    def test_structured_task_failure(self):
        result = json.loads(run_task("raise ValueError('bad input')"))
        self.assertEqual(result["exit_code"], 1)
        self.assertEqual(result["error"]["type"], "ValueError")
        self.assertIn("bad input", result["stderr"])

    def test_task_output_is_bounded(self):
        result = json.loads(run_task("print('x' * 200000)"))
        self.assertEqual(result["exit_code"], 0)
        self.assertTrue(result["output_truncated"])
        self.assertLessEqual(len(result["stdout"]), 64 * 1024)
        self.assertIn("PEE output truncated", result["stdout"])

    def test_task_cooperative_timeout_stops_python_loop(self):
        result = json.loads(run_task("while True:\\n    pass", timeout_seconds=0.02))
        self.assertEqual(result["exit_code"], 1)
        self.assertEqual(result["error"]["type"], "TimeoutError")
        self.assertIn("cooperative execution deadline", result["error"]["message"])

    def test_task_timeout_must_be_bounded(self):
        with self.assertRaises(ValueError):
            run_task("pass", timeout_seconds=301)

    def test_relative_file_io_uses_workspace(self):
        run_code("open('created.txt', 'w').write('local')")
        self.assertEqual(read_file("created.txt"), "local")


if __name__ == "__main__":
    unittest.main()
