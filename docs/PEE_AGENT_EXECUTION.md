# PEE Agent Execution Protocol v1

This protocol is the first usable assistant-to-execution loop while the Android app's direct ChatGPT tool transport is blocked by current Free-account custom-MCP availability.

## How the loop works

1. The assistant writes or updates a task script under `pee-scripts/`.
2. The assistant creates or updates `.pee/request.json` with the request schema below.
3. That commit triggers **PEE Agent Execution** on the development branch.
4. The runner validates the request and executes the Python script on an ephemeral GitHub-hosted runner.
5. The workflow uploads a result artifact containing `result.json`, `stdout.txt`, and `stderr.txt`.
6. The assistant reads the workflow result and continues iterating.

This is a remote execution bridge, not execution on the Android phone. The PEE app remains the future local workspace/runtime client. Do not describe this as a direct connection to OpenAI's built-in Data Analysis runtime.

## Request format

```json
{
  "version": 1,
  "request_id": "unique-task-id",
  "operation": "run_python",
  "script": "pee-scripts/task.py"
}
```

Only `run_python` is currently supported. The script must be inside `pee-scripts/`, must not traverse outside that directory, and must be at most 1 MB. The workflow has a five-minute job timeout. Standard output and standard error are capped in the structured result.

## Security boundary

- No shell-command field exists.
- No repository write token or deployment secret is exposed to the job.
- Checkout credentials are not persisted.
- The runner has read-only repository permission.
- Do not put credentials, private keys, personal data, or unrelated project secrets in task scripts or artifacts.
- Python is arbitrary code execution on an ephemeral hosted runner, so only scripts authored/reviewed for this private repository should be committed.
- Results are tied to the exact commit and workflow run.

## Current limitations

- The bridge runs on GitHub-hosted Linux, not on the Android device.
- It currently supports Python tasks only; Android APK builds remain in the separate Android CI workflow.
- Automatic app-side repository sync, dispatch/polling, and artifact download are not yet implemented.
- Direct custom MCP access from the current ChatGPT Free account is not available, so this is the practical connector-based approximation.
