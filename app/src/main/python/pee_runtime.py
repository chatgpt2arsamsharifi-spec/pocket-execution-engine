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
import traceback

_lock = threading.RLock()
_namespace = {"__name__": "__main__", "__builtins__": __builtins__}
_workspace = None
_MAX_FILE_BYTES = 2 * 1024 * 1024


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


def run_task(source: str) -> str:
    """Execute one Bridge task and return a structured JSON envelope."""
    stdout, stderr = StringIO(), StringIO()
    error = None
    exit_code = 0
    with _lock:
        try:
            if _workspace is not None:
                os.chdir(_workspace)
            with redirect_stdout(stdout), redirect_stderr(stderr):
                exec(compile(source, "<pee-link-task>", "exec"), _namespace, _namespace)
        except BaseException as exc:
            exit_code = 1
            error = {
                "type": type(exc).__name__,
                "message": str(exc)[:2000],
            }
            traceback.print_exc(file=stderr)
    return json.dumps({
        "exit_code": exit_code,
        "stdout": stdout.getvalue(),
        "stderr": stderr.getvalue(),
        "error": error,
    }, ensure_ascii=False)
