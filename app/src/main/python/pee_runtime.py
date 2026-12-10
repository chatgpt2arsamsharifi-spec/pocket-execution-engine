"""Stateful Python execution bridge for the Android proof of concept."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import threading
import traceback

_lock = threading.RLock()
_namespace = {"__name__": "__main__", "__builtins__": __builtins__}

def run_code(source: str) -> str:
    """Execute source in a persistent namespace and return captured output."""
    stdout = StringIO()
    stderr = StringIO()
    with _lock:
        try:
            with redirect_stdout(stdout), redirect_stderr(stderr):
                exec(compile(source, "<editor>", "exec"), _namespace, _namespace)
        except BaseException:
            traceback.print_exc(file=stderr)
    out, err = stdout.getvalue(), stderr.getvalue()
    if err:
        return out + ("\n" if out and not out.endswith("\n") else "") + err
    return out or "(no output)"
