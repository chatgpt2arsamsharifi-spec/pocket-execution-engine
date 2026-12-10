"""Execute one bounded PEE agent request on an ephemeral GitHub runner.

Supported operations are deliberately allowlisted. No shell command is accepted.
"""
from __future__ import annotations

import contextlib
import json
import os
from pathlib import Path
import runpy
import sys
import time
import traceback

ROOT = Path(__file__).resolve().parents[2]
REQUEST = ROOT / ".pee" / "request.json"
RESULTS = ROOT / ".pee" / "results"
MAX_OUTPUT = 200_000
MAX_RUNTIME_SECONDS = 120


def write_result(payload: dict) -> None:
    RESULTS.mkdir(parents=True, exist_ok=True)
    (RESULTS / "result.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
    )


def main() -> int:
    started = time.time()
    metadata = {
        "repository": os.environ.get("GITHUB_REPOSITORY"),
        "commit": os.environ.get("GITHUB_SHA"),
        "run_id": os.environ.get("GITHUB_RUN_ID"),
        "ref": os.environ.get("GITHUB_REF"),
    }
    try:
        request = json.loads(REQUEST.read_text(encoding="utf-8"))
        if request.get("version") != 1:
            raise ValueError("Unsupported request version")
        operation = request.get("operation")
        if operation != "run_python":
            raise ValueError("Unsupported operation. Allowed: run_python")
        script = request.get("script")
        if not isinstance(script, str) or not script.startswith("pee-scripts/"):
            raise ValueError("Script must be inside pee-scripts/")
        relative = Path(script)
        if relative.is_absolute() or ".." in relative.parts:
            raise ValueError("Invalid script path")
        target = (ROOT / relative).resolve()
        scripts_root = (ROOT / "pee-scripts").resolve()
        if scripts_root not in target.parents or not target.is_file():
            raise FileNotFoundError("Requested script does not exist inside pee-scripts/")
        if target.stat().st_size > 1_000_000:
            raise ValueError("Script exceeds 1 MB limit")

        stdout_path = RESULTS / "stdout.txt"
        stderr_path = RESULTS / "stderr.txt"
        RESULTS.mkdir(parents=True, exist_ok=True)
        started_exec = time.time()
        # The runner has a hard job timeout. This process-level timeout is
        # enforced by the workflow's 5-minute job limit as a final guard.
        with stdout_path.open("w", encoding="utf-8") as out, stderr_path.open("w", encoding="utf-8") as err:
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                runpy.run_path(str(target), run_name="__main__")
        stdout = stdout_path.read_text(encoding="utf-8")[:MAX_OUTPUT]
        stderr = stderr_path.read_text(encoding="utf-8")[:MAX_OUTPUT]
        payload = {
            **metadata,
            "request_id": request.get("request_id"),
            "operation": operation,
            "status": "success",
            "exit_code": 0,
            "duration_seconds": round(time.time() - started_exec, 3),
            "stdout": stdout,
            "stderr": stderr,
            "truncated": len(stdout) >= MAX_OUTPUT or len(stderr) >= MAX_OUTPUT,
        }
        write_result(payload)
        return 0
    except BaseException as exc:
        payload = {
            **metadata,
            "status": "error",
            "error_type": type(exc).__name__,
            "error": str(exc),
            "traceback": traceback.format_exc()[-MAX_OUTPUT:],
            "duration_seconds": round(time.time() - started, 3),
        }
        write_result(payload)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
