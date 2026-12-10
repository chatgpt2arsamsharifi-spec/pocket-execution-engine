""""Execute one bounded PEE agent request on an ephemeral GitHub runner.

Supported operations are deliberately allowlisted. No shell command is accepted.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import subprocess
import sys
import time
import traceback

ROOT = Path(__file__).resolve().parents[2]
REQUEST = ROOT / ".pee" / "request.json"
RESULTS = ROOT / ".pee" / "results"
MAX_OUTPUT = 200_000
MAX_RUNTIME_SECONDS = 120
SAFE_ENV_KEYS = (
    "PATH", "HOME", "LANG", "LC_ALL", "SYSTEMROOT", "WINDIR",
    "TEMP", "TMP", "TMPDIR",
)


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
        if not isinstance(request, dict):
            raise ValueError("Request must be a JSON object")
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

        child_env = {key: os.environ[key] for key in SAFE_ENV_KEYS if key in os.environ}
        child_env.update({
            "CI": "1",
            "PYTHONDONTWRITEBYTECODE": "1",
            "PYTHONNOUSERSITE": "1",
        })
        try:
            completed = subprocess.run(
                [sys.executable, "-I", str(target)],
                cwd=ROOT,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=MAX_RUNTIME_SECONDS,
                check=False,
                env=child_env,
            )
            stdout = completed.stdout
            stderr = completed.stderr
            exit_code = completed.returncode
            status = "success" if exit_code == 0 else "error"
        except subprocess.TimeoutExpired as exc:
            stdout = exc.stdout or ""
            stderr = (exc.stderr or "") + (
                f"\nExecution timed out after {MAX_RUNTIME_SECONDS} seconds."
            )
            if isinstance(stdout, bytes):
                stdout = stdout.decode("utf-8", errors="replace")
            if isinstance(stderr, bytes):
                stderr = stderr.decode("utf-8", errors="replace")
            exit_code = 124
            status = "timeout"

        payload = {
            **metadata,
            "request_id": request.get("request_id"),
            "operation": operation,
            "status": status,
            "exit_code": exit_code,
            "duration_seconds": round(time.time() - started, 3),
            "stdout": stdout[:MAX_OUTPUT],
            "stderr": stderr[:MAX_OUTPUT],
            "truncated": len(stdout) > MAX_OUTPUT or len(stderr) > MAX_OUTPUT,
        }
        RESULTS.mkdir(parents=True, exist_ok=True)
        (RESULTS / "stdout.txt").write_text(stdout[:MAX_OUTPUT], encoding="utf-8")
        (RESULTS / "stderr.txt").write_text(stderr[:MAX_OUTPUT], encoding="utf-8")
        write_result(payload)
        return 0 if status == "success" else 1
    except Exception as exc:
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
