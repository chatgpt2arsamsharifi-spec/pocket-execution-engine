"""Local Python execution and workspace bridge for Pocket Execution Engine.

The workspace is an app-private directory supplied by the Android host. All
file operations are constrained to that directory.
"""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import json
import os
import sys
import threading
import time
import traceback

_lock = threading.RLock()
_namespace = {"__name__": "__main__", "__builtins__": __builtins__}
_workspace = None
_MAX_FILE_BYTES = 2 * 1024 * 1024
_MAX_TASK_OUTPUT_CHARS = 64 * 1024


class _BoundedStringIO(StringIO):
    """String buffer that caps captured task output to avoid unbounded growth."""

    def __init__(self, limit: int):
        super().__init__()
        self._limit = limit
        self.truncated = False

    def write(self, value: str) -> int:
        if not isinstance(value, str):
            value = str(value)
        remaining = self._limit - self.tell()
        if remaining <= 0:
            self.truncated = self.truncated or bool(value)
            return len(value)
        accepted = value[:remaining]
        super().write(accepted)
        if len(accepted) < len(value):
            self.truncated = True
        return len(value)

    def captured(self) -> str:
        value = self.getvalue()
        if self.truncated:
            marker = "\\n[PEE output truncated at 64 KiB]"
            value = value[:max(0, self._limit - len(marker))] + marker
        return value


def configure_workspace(path: str) -> str:
    """Set up the app-private workspace and return its absolute path."""
    global _workspace
    root = Path(path).expanduser().resolve()
    root.mkdir(parents=True, exist_ok=True)
    with _lock:
        _workspace = root
        _namespace["WORKSPACE"] = str(root)
        if str(root) not in sys.path:
            sys.path.insert(0, str(root))
        os.chdir(root)
    return str(root)


def _safe_path(relative_path: str) -> Path:
    if _workspace is None:
        raise RuntimeError("Workspace is not configured")
    candidate = (_workspace / relative_path).resolve()
    if candidate != _workspace and _workspace not in candidate.parents:
        raise ValueError("Path is outside the workspace")
    return candidate


def list_files(relative_dir: str = ".") -> list:
    """List files and directories within the workspace."""
    directory = _safe_path(relative_dir)
    if not directory.exists():
        return []
    if not directory.is_dir():
        raise NotADirectoryError(relative_dir)
    return [
        {"name": item.name, "path": str(item.relative_to(_workspace)),
         "is_dir": item.is_dir(), "size": item.stat().st_size if item.is_file() else 0}
        for item in sorted(directory.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower()))
    ]


def read_file(relative_path: str) -> str:
    path = _safe_path(relative_path)
    if not path.is_file():
        raise FileNotFoundError(relative_path)
    if path.stat().st_size > _MAX_FILE_BYTES:
        raise ValueError("File exceeds the 2 MiB read limit")
    return path.read_text(encoding="utf-8")


def write_file(relative_path: str, content: str) -> str:
    path = _safe_path(relative_path)
    if len(content.encode("utf-8")) > _MAX_FILE_BYTES:
        raise ValueError("File exceeds the 2 MiB write limit")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")
    return str(path)


def delete_file(relative_path: str) -> bool:
    path = _safe_path(relative_path)
    if not path.is_file():
        raise FileNotFoundError(relative_path)
    path.unlink()
    return True


def run_code(source: str) -> str:
    """Execute source in a persistent namespace and return stdout/stderr."""
    stdout, stderr = StringIO(), StringIO()
    with _lock:
        try:
            if _workspace is not None:
                os.chdir(_workspace)
            with redirect_stdout(stdout), redirect_stderr(stderr):
                exec(compile(source, "<editor>", "exec"), _namespace, _namespace)
        except BaseException:
            traceback.print_exc(file=stderr)
    out, err = stdout.getvalue(), stderr.getvalue()
    if err:
        return out + ("\n" if out and not out.endswith("\n") else "") + err
    return out or "(no output)"


def run_task(source: str, timeout_seconds: float = 120.0) -> str:
    """Execute one Bridge task with a cooperative bytecode deadline."""
    if isinstance(timeout_seconds, bool) or not isinstance(timeout_seconds, (int, float)):
        raise ValueError("timeout_seconds must be a number")
    if not 0 < timeout_seconds <= 300:
        raise ValueError("timeout_seconds must be between 0 and 300 seconds")
    stdout, stderr = _BoundedStringIO(_MAX_TASK_OUTPUT_CHARS), _BoundedStringIO(_MAX_TASK_OUTPUT_CHARS)
    error = None
    exit_code = 0
    with _lock:
        previous_trace = sys.gettrace()
        deadline = time.monotonic() + float(timeout_seconds)

        def deadline_trace(frame, event, arg):
            if time.monotonic() >= deadline:
                raise TimeoutError("PEE task exceeded its cooperative execution deadline")
            return deadline_trace

        try:
            if _workspace is not None:
                os.chdir(_workspace)
            sys.settrace(deadline_trace)
            try:
                with redirect_stdout(stdout), redirect_stderr(stderr):
                    exec(compile(source, "<pee-link-task>", "exec"), _namespace, _namespace)
            except BaseException as exc:
                # Restore tracing before formatting the traceback so an expired
                # deadline cannot interrupt error reporting itself.
                sys.settrace(previous_trace)
                exit_code = 1
                error = {
                    "type": type(exc).__name__,
                    "message": str(exc)[:2000],
                }
                traceback.print_exc(file=stderr)
        finally:
            sys.settrace(previous_trace)
    return json.dumps({
        "exit_code": exit_code,
        "stdout": stdout.captured(),
        "stderr": stderr.captured(),
        "output_truncated": stdout.truncated or stderr.truncated,
        "error": error,
    }, ensure_ascii=False)
