# GitHub Actions build worker

## Current implementation

`GitHubActionsClient` is a narrow Android-side REST client for GitHub repository discovery and the repository's existing `android-ci.yml` workflow. It can list repositories visible to the authorized user (including private repositories when the granted installation/user permissions allow it), list branches for a selected repository, and supports only the fixed build operations:

- `build_apk`
- `run_tests`
- `build_and_test`

It can dispatch a workflow, correlate the accepted dispatch with a unique request ID, read workflow run state, inspect jobs and steps, and list run artifacts. The app includes a repository/branch picker, a fixed `build_and_test` dispatch action, and run monitoring. Repository, branch, workflow-job, and workflow-artifact discovery follows GitHub API pages in batches of 100, stopping at the first short page. A hard safety cap of 20 pages (2,000 entries per collection) prevents unbounded requests; reaching that cap returns an explicit error rather than silently presenting a truncated list. It does not accept arbitrary shell commands or arbitrary Gradle task strings.

The workflow's `run-name` includes the request ID. This is necessary because GitHub's workflow-dispatch endpoint returns HTTP 204 without returning the created run ID. PEE uses the run's display title to correlate the request instead of guessing based only on timestamps.

## Authentication boundary

The client receives a token through an injected provider. No token is hard-coded or logged by this client.

`GitHubTokenStore` persists access and refresh credentials only as AES-GCM ciphertext in app-private preferences. Its AES-256 key is generated and retained by Android Keystore; the stored IV and ciphertext are authenticated with a versioned associated-data value. The store supports save, read, and clear, and an Android instrumented test checks round-trip behavior, plaintext absence, and clearing. `GitHubAccessTokenProvider` returns unexpired tokens and refreshes near-expiry access tokens, persists rotated refresh credentials, and fails clearly when refresh credentials are expired or missing. JVM tests cover the refresh policy. This protects credentials at rest but does not protect them from a compromised app process or a device owner with control of the running app.

`GitHubAppDeviceFlowClient` implements GitHub App Device Flow request, polling-state parsing, slow-down interval handling, and refresh-token exchange. The client accepts an optional repository ID restriction and rejects any verification URL other than the fixed official GitHub device page. The Android UI now accepts the public Client ID, requests a device code, opens the fixed GitHub verification page, displays the user code, polls at the server-provided interval, persists approved credentials, and supports disconnect/credential clearing. Cancellation is handled explicitly. Device Flow must be enabled in the GitHub App registration before authorization can work. The UI paginates repository and branch discovery in batches of 100, up to a hard safety cap of 2,000 entries per collection; reaching the cap produces an explicit error rather than a silently incomplete list. It can dispatch the fixed `build_and_test` operation, correlate the workflow run by request ID, monitor the run, and show job conclusions. The app also includes an explicit-approval workspace publisher. It publishes a bounded snapshot of eligible files from the local workspace using Git Database blobs/tree/commit APIs, preserving remote files not represented locally and updating the selected branch without force-push. It limits the snapshot to 300 files, 5 MiB per file, and 20 MiB total by default. Common build folders and credential-like filenames are excluded, but these filename filters are not a secret scanner. The current build uses the source present on the selected GitHub branch, so the user must sync before dispatching if local changes should be included.

The local Kotlin/Android project inspector is read-only. It detects Gradle/Android project structure, inventories production and test `.kt` files and Gradle Kotlin DSL files, extracts package declarations, counts source lines, and reports basic missing-wrapper/test diagnostics. It does not execute Kotlin or replace Gradle. Kotlin compilation and Android tests are performed by the selected GitHub Actions build worker in this iteration.

After a successful build-and-test run, the app locates the non-expired `pocket-execution-engine-debug` artifact for that exact run and downloads it automatically. The downloader manually handles GitHub's HTTPS redirect and never forwards the bearer token to the artifact-storage host. It enforces compressed and expanded size limits, validates ZIP paths, and extracts only APK files and `build-info.json` into `pee-workspace/build-artifacts/run-<id>/`.

The native app does not ship a GitHub App private key or client secret. Device Flow is being used as the public-client authorization path; the eventual UI must clearly identify the GitHub App and show the fixed official verification URL to reduce phishing confusion.

The eventual authorization flow must use a user-authorized GitHub OAuth/App integration and Android Keystore-backed credential storage. Never request a GitHub password, scrape browser cookies, or place a token in source code or project files.

The selected GitHub authorization must be able to access the chosen repository and dispatch Actions workflows. The exact least-privilege permission set must be verified against the chosen GitHub OAuth/App registration before enabling the feature. A token that can read repository contents but cannot dispatch workflows must produce a clear permission error.

## Request lifecycle

1. The user selects an authorized repository and branch.
2. PEE syncs only the explicitly selected project files to that repository and branch.
3. PEE dispatches one fixed operation with a unique request ID.
4. PEE polls the workflow run using the request ID in its display title.
5. PEE reads run status, job status, and bounded step details.
6. PEE retrieves only artifacts belonging to that exact run.

Artifact download and extraction, local Kotlin project inspection, repository discovery, explicit workspace publishing, and fixed build dispatch/monitoring are implemented in code, subject to CI and device validation. Inbox discovery now walks the Git Trees API directory hierarchy, avoiding the Contents API 1,000-entry directory cap and failing explicitly if GitHub reports a truncated tree. Workflow job and artifact listings now paginate in batches of 100 with an explicit 2,000-entry safety cap. Bounded detailed log presentation and a complete end-to-end local-workspace build lifecycle remain unfinished. The shared GitHub HTTP transport now retries only safe GET requests for transient network failures and selected transient HTTP statuses, with at most three attempts and bounded delays. It never automatically replays POST/PUT/PATCH/DELETE writes because a lost response can leave the write outcome ambiguous. Long Retry-After hints (delta-seconds or HTTP-date) and primary rate-limit reset hints are converted into a scheduled WorkManager queue wake-up rather than keeping a worker asleep; other transport failures use WorkManager retry. The authentication UI and credential store still require successful emulator CI and physical-device validation. This remains a staged integration, not a finished end-to-end connection.

## GitHub transport recovery

The shared `UrlConnectionGitHubTransport` applies a conservative retry policy to idempotent `GET` requests only:

- Retries selected transient statuses (408, 425, 429, 500, 502, 503, 504), primary rate-limit 403 responses, and I/O failures.
- Makes at most three total attempts with bounded exponential delays.
- Honors short `Retry-After` hints in delta-seconds or HTTP-date form and defers longer waits to the queue scheduler.
- For primary rate limits, uses `X-RateLimit-Reset` when available.
- Does not replay writes such as workflow dispatch `POST` or Contents API `PUT`; after a lost response their outcome may be ambiguous.
- Queue workers persist completed execution Results before publication. A transient upload failure therefore retries publication from the cached Result rather than executing the Python Task again.
- Rate-limit responses with a usable server reset time schedule a future WorkManager wake-up. Other network/API failures return WorkManager retry. Android may delay background work, so this is eventual recovery rather than guaranteed instant delivery.

This policy does not provide exactly-once execution for arbitrary external side effects. The execution journal and `needs_approval` recovery remain the safeguards for ambiguous process death during local execution.
## Security and reliability

- Validate repository identifiers and workflow file names before requests.
- Use HTTPS and GitHub's versioned REST API headers.
- Store access and refresh credentials through `GitHubTokenStore`; never use plaintext preferences, source constants, logs, or workspace files.
- Keep OAuth polling at or above the server-provided interval. Each `slow_down` response increases the next interval by five seconds.
- Show only the fixed `https://github.com/login/device` verification URL, and clearly identify the GitHub App before the user authorizes it.
- Run the credential-store instrumented tests on an Android emulator in CI.
- Keep network operations off the Android main thread.
- Never expose arbitrary shell or arbitrary workflow dispatch inputs.
- Do not silently upload the workspace.
- Tie every downloaded artifact to the selected workflow run and commit.
- Treat logs and artifacts as untrusted project data.


## PEE Link protocol foundation (v1)

The first transport-neutral protocol contract is now defined independently of the GitHub Actions build-worker API.

- Task model: `app/src/main/java/com/pocketexecutionengine/app/PeeLinkProtocol.kt`
- Task JSON Schema: `protocol/peelink/v1/task.schema.json`
- Result JSON Schema: `protocol/peelink/v1/result.schema.json`
- JVM validation/serialization tests: `app/src/test/java/com/pocketexecutionengine/app/PeeLinkProtocolTest.kt`

Both Task and Result carry `protocol_version: "1.0"`. Tasks include identity/idempotency keys, creation/expiry timestamps, operation type, project/input manifests, ordered execution steps, requested tests, output requirements, permissions, and retry policy. Results include lifecycle status, timing, exit code, structured logs, errors, test results, changed files, artifact manifest, and retryability.

The Kotlin parser rejects unsupported protocol versions, malformed identifiers and operation names, invalid time windows, excessive step/test counts, invalid lifecycle timestamps, and completed results without a completion timestamp. Parsing is not authorization: the future Bridge must separately enforce expiry, idempotency, workspace boundaries, permission grants, file hashes/sizes, and approval requirements before any operation is dispatched.

This commit establishes the wire contract only. It does not yet poll GitHub inboxes, claim tasks, execute Task steps, or publish Results. Those are subsequent Bridge phases. The protocol is designed to represent Python and Kotlin/Android work without treating either language as a special transport.


## Task-wide execution deadline

Each accepted Python Task receives one monotonic seven-minute budget covering the pre-execution workspace snapshot, executor binding, every Python step, and the post-execution snapshot. Before each step, PEE derives a whole-second per-step timeout from the remaining Task budget and passes the exact remaining millisecond deadline into the executor client. The client applies the tighter of the per-step safety timeout and the Task-wide deadline. If the outer deadline expires, coroutine cancellation reaches the pending Messenger request and terminates the dedicated executor process. This avoids granting a final step a fresh full timeout or a five-second grace beyond the Task budget. Android scheduling and process termination are best-effort OS operations; this is not a real-time guarantee.

## Local emergency stop

The PEE Link panel exposes an explicit **Emergency stop** action. It first persists the queue's disabled state, then cancels the periodic poll, immediate check, delayed retry, and every WorkManager request tagged as PEE Link execution. All queue requests carry the same tag so future worker entry points are included without relying only on their unique-work names. The worker also rechecks the persisted enabled flag between Tasks and includes it in the cooperative cancellation check between Python steps. Cancellation of an active coroutine reaches the executor client, which terminates the dedicated executor process where the platform permits. This is a local stop control, not a rollback mechanism: external side effects that already occurred cannot be undone, and Android process termination remains subject to OS scheduling.

## Remote claim age detection and conservative recovery

When another device owns a Task claim, PEE now reads the claim envelope's
owner and `claimed_at` timestamp. A claim at least 12 minutes old with no terminal Result is surfaced
as `stale_claim_review` in the local activity journal; younger claims remain
`remote_claimed`. On each poll, PEE also reads the remote Result and reconciles
completed, terminally failed, cancelled, retryable-failed, running, and
`needs_approval` states into the local activity journal. Terminal Results mark
the local idempotency ledger processed, so completed remote work is not
repeated locally. Missing, malformed, or future timestamps are treated as
unknown/fresh, never stale.

This is deliberately detection-only. PEE does **not** delete or overwrite an
old claim and does not automatically execute the Task on a second device.
GitHub Contents API claim files are immutable create-only coordination markers
in this implementation; they are not renewable leases with a robust
compare-and-swap takeover protocol. A remote device may still be executing,
offline, or have completed side effects before losing connectivity. Automatic
takeover could therefore duplicate execution. The owner must inspect the
remote device/workspace and published Result before any manual recovery. A
retryable remote failure remains pending for the remote device's retry policy;
`needs_approval` remains unresolved and is never marked completed.

## Fair queue scheduling and priority aging

Eligible Tasks are ordered by effective priority, then original creation time,
then Task ID for deterministic tie-breaking. Effective priority starts at the
Task's declared 0-100 priority and gains one point for each full minute waiting,
capped at 100. This preserves priority for fresh work while ensuring an old
low-priority Task can eventually reach the top instead of being starved forever.
Future-scheduled Tasks and Tasks with unresolved dependencies are filtered out
before ordering, so aging never bypasses their eligibility constraints.

## PEE Link GitHub queue worker (first executable slice)

The Android app now includes a WorkManager-backed queue consumer:

- It polls the selected repository and branch under `bridge/v1/inbox/`.
- Periodic background polling uses Android WorkManager's minimum interval of 15 minutes and requires network connectivity. Android battery policy can delay execution further; this is not instant delivery.
- A manual "Check now" action schedules a one-time check.
- Polling is disabled by default. The user must explicitly enable the queue and separately opt in to at least one capability: remote Python or structured workspace operations.
- Disconnecting GitHub or disabling all enabled remote-execution capabilities cancels scheduled queue work.
- Supported operation types are `run_python` and `workspace`. Python Tasks require both the device-level remote-Python switch and `permission_manifest.allow_python_execution: true`. Workspace Tasks require the independent device-level workspace switch plus explicit `allow_workspace_read` and `allow_workspace_write` booleans; each step is checked against its required grant.
- Optional Task inputs are described by `input_manifest.files`. The device owner must separately enable **Allow Task input downloads** (off by default), and the Task must set `permission_manifest.allow_input_download: true`. Each manifest item contains only a workspace-relative `path`, exact `size_bytes`, and lowercase SHA-256 digest. PEE derives the remote path as `bridge/v1/inputs/{task_id}/{path}`; the manifest cannot select arbitrary repository paths.
- Input transfer is limited to 10 files, 1 MiB per file, 5 MiB total, and 60 seconds. Files are downloaded and all sizes/digests verified before any workspace write begins. Materialization creates new files only, rejects traversal, sensitive/excluded paths, symbolic-link parents, case-colliding paths, and existing targets. If a commit step fails or cancellation arrives, files and empty directories created by that materialization attempt are rolled back. Existing workspace files are never overwritten.
- Python steps use `{"type":"run_python","source":"print(6 * 7)"}`. Source is limited to 128 KiB per step. Workspace steps use the bounded `list_files`, `read_file`, and `write_file` vocabulary documented below.
- Python Tasks execute through the dedicated embedded Python executor. Workspace Tasks use a separate file-operation engine and do not start Python. Both return structured logs, exit status, changed paths, and errors.
- The worker claims Tasks using a create-only claim marker and publishes a `running` Result before starting the approved local operation, so the remote queue can distinguish active work from an unprocessed inbox item.
- Completed results are cached locally before upload, and publication retries reuse the cached result instead of re-running code.
- A claim marker plus the `running` Result does not guarantee exactly-once execution. If the process dies after code side effects but before the completed Result is cached, a retry may execute the Task again.
- One worker execution is serialized within the app process. Each poll cycle processes at most three supported tasks.
- The app keeps a bounded local lifecycle event journal (latest 100 transitions) with a unique event ID, Task ID, lifecycle status, timestamp, and a short operational detail. Repeated polling of an unchanged status/detail is deduplicated. The UI renders the transition history rather than replacing each Task with only its latest status. Legacy entries without event IDs remain readable. The journal stores no Task source code or credentials.
- The build panel refreshes this local activity view while visible, showing discovered, claimed, running, completed, failed, permission-wait, and worker-error states. This is a local device journal, not a server-side queue dashboard; it is refreshed from app-private preferences.
- The local Task dependency dashboard supports case-insensitive search across Task IDs, operation types, and dependency IDs, plus filters for all, needs-attention (blocked/cyclic/permission-wait), ready, waiting, and scheduled nodes. Filtering only changes the local view; it never changes queue scheduling or execution.
- A separate bounded Task graph snapshot stores at most 200 Task metadata nodes: Task ID, operation type, declared/effective priority, schedule time, dependency IDs, and a derived ready/waiting/blocked/scheduled/permission-wait/cyclic state. It contains no Task source, input bytes, credentials, or Result payloads. The display prioritizes cyclic and blocked Tasks ahead of waiting, scheduled, and ready work so a large ready backlog cannot hide a dependency problem.
- The worker writes graph snapshots on each successful inbox/dependency discovery pass. Dashboard persistence is best-effort and cannot block queue processing if local preference storage fails.
- The build panel shows state counts (including device permission waits) and dependency edges with the prerequisite node's projected state when it is present in the local snapshot. Selecting a Task shows its operation, priority, schedule, dependency-edge states, pre-fills that Task ID in Result retrieval, and displays its recent local lifecycle transitions.
- A conservative health inspector flags a Task as potentially stalled when its latest local event is `claimed`, `running`, or `remote_claimed` and no later transition has appeared for at least 12 minutes. It uses the newest event per Task, so a later `completed`, `failed`, `cancelled`, or `needs_approval` event suppresses an older running warning.
- Stall warnings are observational only. They never cancel, reclaim, rerun, or approve a Task. The owner can jump to Result retrieval for manual inspection. The 12-minute threshold is deliberately longer than the seven-minute execution budget and WorkManager's ordinary worker budget; Android scheduling and network delays can still produce false positives. A graph older than the last successful queue discovery remains a historical snapshot; it is not represented as live server state. The panel marks a snapshot stale after 30 minutes without a successful refresh, accounting for the nominal 15-minute WorkManager interval while allowing for Android scheduling delays.
- The graph view is capped at 200 nodes and reports how many additional inbox Tasks were omitted. The full queue and execution behavior are not limited by this display cap.

**Execution security boundary:** Python execution is not an OS sandbox. Remote Python code runs with the PEE application's Android permissions and may access the app-private workspace and any capabilities available to the app, including network access. The feature is off by default and must only be enabled for a repository and task author the device owner trusts. The permission manifest is an additional per-task gate, not a substitute for the device-level opt-in.

**Delivery semantics:** The queue uses claims and a durable result cache to reduce duplicate work and recover after an upload interruption. A device/process crash in the narrow interval after Python side effects occur but before the result is durably cached can still cause the task to execute again. Tasks that perform external side effects should therefore be idempotent. Exactly-once arbitrary Python execution is not claimed.

The current implementation is a first executable slice, not the full PEE Link specification. It does not yet support FCM wake-ups, delete/rename or arbitrary filesystem access, dependency installation, remote shell, Kotlin compilation, test execution requests, ETag polling, or physical-device validation. Workspace list/read/write operations and one-time owner-approved recovery from ambiguous execution are implemented, but remain bounded and permission-gated. Inbox discovery uses non-recursive Git Trees API traversal instead of the Contents API's 1,000-entry directory listing. If GitHub marks an individual directory tree as truncated, polling fails explicitly rather than silently skipping Tasks; very large inbox sharding remains future work. Unsupported tasks remain unclaimed in the inbox for a later compatible worker.

### Task input manifest and automatic materialization

ChatGPT or another authorized producer places each input file in the selected queue repository at:

```text
bridge/v1/inputs/{task_id}/{relative_path}
```

The producer must publish all input blobs before making the Task visible in `bridge/v1/inbox/{task_id}.json`. Prefer one Git Data commit containing the input blobs and the inbox Task together, then advance the selected branch without force-pushing. This prevents the 15-minute polling worker from discovering a Task before its inputs exist. For binary inputs, the producer can create Git blobs using Base64 encoding; the manifest digest is computed from the original decoded bytes, not the Base64 text.

The Task references those files without embedding file bytes or accepting an arbitrary repository source path:

```json
{
  "input_manifest": {
    "files": [
      {
        "path": "data/source.csv",
        "size_bytes": 2048,
        "sha256": "<64 lowercase hexadecimal characters>"
      }
    ]
  },
  "permission_manifest": {
    "allow_input_download": true
  }
}
```

The owner must also enable **Allow Task input downloads** on the phone. This capability is independent from remote Python, workspace-operation, and artifact-upload switches. Empty input manifests need no input-download grant.

The worker derives the repository path from the Task ID and manifest-relative path, downloads through the GitHub Contents API, then verifies exact byte count and SHA-256 before writing anything. Current bounds are 10 files, 1 MiB per file, 5 MiB total, and a 60-second materialization budget. Transport failures happen before project code runs, clear the local execution-start marker, and roll back the attempt counter so network retries do not consume the Task's execution retry budget. The manifest rejects duplicate/case-colliding paths, unknown fields, traversal, excluded/sensitive paths, paths deeper than the workspace's 32-directory limit, and malformed digests. PEE creates new files only; an existing destination with different bytes is an error, never an implicit overwrite. If an existing regular file already matches the exact expected size and digest, PEE treats it as an input committed by an earlier interrupted attempt and leaves it untouched. Download and verification complete for every file before the write phase. If a write or cancellation fails during materialization, files and empty directories created by that attempt are rolled back. The normal pre/post workspace snapshot includes the newly materialized inputs in the Task's `changed_files` report.

This is a repository-backed input transport, not a general-purpose file browser or remote filesystem mount. The GitHub repository remains the transport; all writes happen locally in the app-private PEE workspace.

### Workspace change reports and bounded artifact uploads

After a supported Python Task runs, PEE takes a bounded workspace snapshot before and after execution and compares SHA-256 hashes. The Result reports added, modified, and deleted workspace-relative paths in `changed_files`. The scan is limited to 2,000 files, 25 MiB total, 5,000 direct entries per directory, 10,000 entries across the tree, and 32 directory levels; oversized directories/trees fail explicitly before sorting their contents. It excludes common build/cache folders, credential-like filenames, and common private/credential directories. These filename filters are not a secret scanner.

Artifact transfer is separately opt-in at two levels:
- The device owner must enable **Allow task artifact uploads** in the PEE queue panel. It is off by default.
- The Task must set `permission_manifest.allow_artifact_upload: true` and provide exact workspace-relative file names in `output_requirements.include_paths`.

Only changed or newly created files matching those exact paths are considered. Deleted files are reported but never uploaded. Paths are validated against traversal, absolute paths, symlinks, excluded build folders, and common credential-like names. Each file is limited to 512 KiB, total transfer per Task to 2 MiB, and no more than 20 paths can be requested by the schema. Binary files are uploaded byte-for-byte to `bridge/v1/artifacts/{task_id}/{relative_path}`; the Result's `artifact_manifest` records path, size, SHA-256, repository path, and commit SHA. Failed artifact transfers are reported in `errors` without silently changing the Task's Python exit code. Transient network/API failures leave the completed execution Result cached locally; WorkManager retries artifact publication from that cache instead of rerunning Python. Each successful artifact is checkpointed into the local Result immediately after its upload, so a later artifact transfer failure resumes from the partial manifest and skips already-published files. Successful artifact metadata is cached before final Result publication, so a Result-upload retry does not need to upload unchanged outputs again. This is an allowlist and filename filter, not a content-based secret detector: Task authors must be trusted and output paths must be reviewed.

The artifact pipeline currently publishes files to GitHub Contents paths rather than creating GitHub Actions run artifacts. GitHub remains a transport/storage surface; the code execution remains local on Android.


## PEE Link Result retrieval and ChatGPT handoff

`PeeLinkResultReader` is the read-only counterpart to the queue publisher:

- `readResult(taskId)` reads `bridge/v1/results/{task_id}.json` from the selected repository and branch.
- It returns `null` when no Result has been published yet, and preserves intermediate states such as `running`, `needs_approval`, and terminal states.
- It parses the typed PEE Link Result, rejects unsupported protocol versions, and verifies that the Result's Task ID matches the requested path.
- Result documents are bounded to 1 MiB before parsing.
- `downloadArtifact(taskId, manifestEntry)` accepts one Result manifest entry, verifies the exact Task-scoped repository path, rejects traversal/absolute/unsupported path segments, enforces the 512 KiB per-file limit, and verifies both declared byte count and SHA-256 before returning bytes.
- The reader talks only to the GitHub API transport. It does not follow artifact redirects or forward credentials to a third-party host.

### ChatGPT-side retrieval workflow

When the GitHub connector is available to the ChatGPT session, the assistant can read the Result file directly from the repository at `bridge/v1/results/{task_id}.json`, inspect its structured logs/errors/changed-files/artifact manifest, and fetch specific artifact files from the exact paths listed in that manifest. No user file copy is needed in this handoff. This connector read is distinct from the Android `PeeLinkResultReader`; the latter validates files for the PEE app.

The current ChatGPT environment does not provide a native custom MCP connection to this Android app, and the GitHub connector does not wake or invoke the phone. The existing loop is therefore: ChatGPT publishes a Task to the GitHub inbox, the opted-in PEE worker discovers it on its WorkManager schedule, PEE executes locally and publishes the Result, and ChatGPT reads the Result through its GitHub connector. Polling may be delayed by Android battery policy. This is a working transport design, not proof of a live end-to-end phone session; device authorization and physical-device execution remain unverified.

Tests cover missing and completed Results, intermediate running state, mismatched Task IDs, unsupported protocol versions, binary artifact retrieval, hash/size mismatch, traversal, wrong Task scope, and size limits.


## Task authoring, priority, and dependency scheduling

ChatGPT is the Task author in this workflow. For this conversation, the GitHub connection can create the Task JSON directly in `bridge/v1/inbox/{task_id}.json`; the Android app then discovers it through the configured queue. No separate ChatGPT agent or second AI account is part of the design.

Optional scheduling fields in PEE Link v1:
- `priority`: integer from 0 to 100; defaults to 50. Higher priority runs first.
- `not_before`: optional ISO-8601 timestamp. The worker leaves the Task queued until this time.
- `depends_on`: up to 10 unique Task IDs. Every dependency must have a published Result with status `completed` before this Task is eligible.

Within the eligible set, ordering is priority descending, then creation time ascending, then Task ID for deterministic tie-breaking. Unsupported tasks are filtered before the per-cycle cap, so they do not starve supported work. The worker still processes at most three Tasks per poll cycle.

ChatGPT authoring checklist:
1. Generate unique Task ID and idempotency key.
2. Set protocol version to `1.0`, a bounded expiry, project workspace `default`, and an explicitly supported operation.
3. Include the exact execution steps and requested outputs.
4. Set `permission_manifest.allow_python_execution=true` only when the user has enabled remote Python execution on the phone.
5. Set artifact permission only when needed; the phone also requires its separate artifact-upload opt-in.
6. Use `priority`, `not_before`, and `depends_on` only when the workflow needs them.
7. Publish the JSON file to the selected inbox branch and report the Task ID. Then read its Result from `bridge/v1/results/{task_id}.json` when PEE publishes it.

Dependency Tasks are gated on a completed Result, not merely on a claim or running marker. Missing, running, retryable-failed, and approval-pending prerequisites remain waiting. A cancelled or terminally failed prerequisite blocks a not-yet-started dependent Task. The worker also detects direct and indirect cycles among valid inbox Tasks before claiming them: every Task that participates in a cycle receives a terminal failed Result with a `dependency_cycle` error, and no member of that cycle is executed. Tasks that merely depend on a cycle become blocked after the cycle's terminal Results are published. Cycle detection uses an iterative graph walk so a long dependency chain does not consume the call stack.


## Dependency resolution and queue resilience

## Adaptive queue wake-ups and fairness

When a prerequisite completes during a poll, the worker detects whether any previously waiting Task depends on it and schedules a short continuation. The next worker re-reads GitHub Results and re-evaluates the dependency chain, avoiding the ordinary 15-minute periodic-poll delay. This is a separate WorkManager cycle, not an inline recursive execution; Android may still delay it due to battery and scheduler policy.


A poll processes at most three Tasks claimed by this device, then schedules a short continuation when more eligible work remains. On worker startup, PEE reconciles the persisted continuation marker with WorkManager's actual named-work state and clears stale markers when the request is missing or finished, repairing a crash between preference persistence and work enqueue. Tasks already completed locally do not consume that execution allowance. When a claim belongs to another device, the local ledger remembers that ownership and skips the Task on later polls, preventing remote claims from starving local work. Queue scans therefore continue past completed or remotely claimed entries until the local execution allowance is reached.

On worker startup, PEE also reconciles the persisted delayed-wake marker against WorkManager's unique-work state. Missing or finished requests clear stale markers so a later queue scan can recreate the wake; active requests are retained, and query failures never clear state. This repairs the crash window between persisting wake metadata and enqueueing the request.

The queue computes the earliest future wake-up across Task `not_before` timestamps and durable retry timestamps. A single persisted wake-up is maintained; a newly discovered earlier deadline replaces a later one, while a later deadline never postpones an earlier wake. Timestamp-specific WorkManager names allow a running wake worker to schedule its successor without replacing itself. Wake-ups remain subject to Android scheduling, network constraints, Doze, and battery policy, so they are not guaranteed exact-time alarms. Emergency Stop clears the persisted wake and cancels tagged queue work.


The worker resolves each distinct dependency Result once per poll cycle. A dependent Task runs only after every prerequisite has a `completed` Result. Missing Results, queued/claimed/running prerequisites, retryable failures, and `needs_approval` remain in `dependency_wait`; they are not treated as success or as permanent failure. A cancelled prerequisite or a non-retryable failed prerequisite blocks a not-yet-started dependent Task: PEE publishes a terminal `failed` Result with a `dependency_not_completed` error naming each blocking Task. Direct and indirect dependency cycles are detected before claims; cycle members receive terminal `failed` Results with `dependency_cycle`, while unrelated Tasks and Tasks that only depend on a cycle are not incorrectly classified as cycle members. Tasks with a future `not_before` timestamp are shown as `scheduled_wait`.

A malformed or expired individual inbox file is skipped and recorded as `invalid_task` in the local activity journal without starving valid sibling Tasks. Actual GitHub transport failures still fail the poll and use WorkManager's retry path. Missing dependency Results remain conservatively pending because the device cannot prove whether the prerequisite is merely delayed or unavailable.

## PEE Link retry policy foundation

Task-level retry policy is explicit and conservative. `retry_policy.max_attempts` counts total executions (including the first) and defaults to `1`, so a Task never repeats automatically unless its author opts in. The supported maximum is five attempts. Backoff starts at 60 seconds by default, doubles after each failed attempt, and is capped at one hour by default (hard maximum: 24 hours). Invalid or excessive policy values are rejected.

The pure `PeeLinkRetryPolicy` decision engine distinguishes retryable failures from permanent failures and reports the next eligible timestamp. Permanent failures and exhausted attempt budgets are terminal. This policy is separate from WorkManager's transport retry: network/API failures should resume publication from the cached result and must not consume another Python execution attempt.

This commit establishes and tests the bounded policy calculation. Durable attempt accounting, delayed rescheduling, cancellation checks, and end-to-end worker integration remain the next implementation slice; the current queue worker does not yet apply this policy to Python execution.


## Task-level retry and recovery

The queue worker now applies the Task retry policy to Python exit codes explicitly listed in `retry_policy.retry_on_exit_codes`. No exit code is retryable by default. The total attempt budget is bounded to 1–5 executions; the first attempt is included. Backoff is exponential and capped by the Task policy (defaults: 60 seconds initial, one hour maximum; absolute cap 24 hours).

Attempt counters, cached execution Results, and the next retry timestamp are persisted in app-private SharedPreferences. A retry is scheduled as unique delayed WorkManager work with a network constraint, and the deadline is checked again before re-execution. A cached failed Result is retained until its retry becomes due, so ordinary polling does not cause early retries. Disabling the queue cancels the delayed retry work too.

Only declared retryable exit codes are retried. Python exceptions and all other exit codes remain terminal unless the Task author explicitly includes their process exit code. GitHub transport failures remain WorkManager-level retries and use the cached Result rather than consuming another Python attempt. This remains at-least-once execution: a process crash after external side effects but before the result cache is committed can still repeat those side effects.

Physical-device behavior, Doze timing, and real GitHub queue retry cycles remain unverified until tested on an Android device.

## Task cancellation

A Task can be cancelled by publishing a control document at
`bridge/v1/control/{task_id}.json` on the selected queue branch:

```json
{
  "protocol_version": "1.0",
  "task_id": "task-00000001",
  "action": "cancel"
}
```

The device validates the protocol version and Task ID against the path. It
checks for cancellation between Python execution steps and immediately after
each step, and applies a pending cancellation before attempting recovery from
`needs_approval`. Remote marker polling alone does not interrupt a step already
in progress. The device's local Emergency Stop additionally cancels tagged
WorkManager jobs and propagates coroutine cancellation to the dedicated
executor process, which attempts to terminate an active Python run. A cancelled
Task is published with status `cancelled`, is not retried, and its requested
artifacts are not uploaded.


## Crash-safe execution journal

Before invoking local Python, the device first publishes the observable `running` Result to GitHub. Only after that network write succeeds does it persist the execution attempt and execution-started marker keyed by the Task idempotency key. A failed `running` publication therefore cannot leave a false local interrupted-execution marker for code that never started.  After the structured execution result is durably cached, it clears that marker. If the app restarts and finds a marker without a cached result, the previous execution outcome is ambiguous: PEE publishes `needs_approval` and refuses automatic replay. This avoids silently repeating potentially non-idempotent side effects after a crash.

This is intentionally conservative. It cannot reconstruct output lost in a crash between Python side effects and result persistence. The user must inspect workspace changes before explicitly authorizing another attempt. The guarantee remains at-least-once for the narrow crash window before the journal/result boundary, not exactly-once execution.


## Explicit one-time rerun approval

A Task in `needs_approval` is never replayed merely because it remains in the inbox. After reviewing the workspace and any external side effects, the user can choose **Approve one-time rerun** in the Result panel. PEE writes a control marker at `bridge/v1/control/{task_id}.json`:

```json
{
  "protocol_version": "1.0",
  "task_id": "task-00000001",
  "action": "approve_rerun",
  "approval_id": "a-unique-random-id",
  "approved_at": "2026-12-11T12:00:00Z"
}
```

Before clearing the cached ambiguous Result or starting Python, the worker replaces this marker with `action: approval_consumed` using the current Git blob SHA. A stale, already-consumed, malformed, or conflicting approval cannot authorize execution. The worker then persists a Task-scoped local pending-approval journal before clearing the ambiguous Result. If the app stops after that local journal is durable but before the execution-start journal, the already-authorized attempt can resume. Once the execution-start journal is durable, the pending approval is cleared. If execution then stops before its Result is cached, the normal crash journal creates a new `needs_approval` state and requires a fresh approval. A narrow failure between remote approval consumption and local journal persistence may also require fresh approval. This conservative design prefers a lost attempt over an unapproved replay. The approval is a GitHub-authorized write action on the selected queue repository branch, not cryptographic proof of a named human identity.

The approval does not roll back prior side effects or guarantee that rerunning is safe. Review changed workspace files and external systems first. The same Task is still subject to the normal execution security policy, permission grants, deadlines, and retry rules.

The wire format is defined in `protocol/peelink/v1/control.schema.json`, including the cancellation, pending-approval, and consumed-approval variants.


## Execution security policy

The queue supports two explicitly gated operation types in the default PEE workspace: `run_python` and `workspace`. Immediately before dispatch, the worker revalidates Task freshness, rejects creation timestamps more than five minutes in the future, caps Task validity to seven days, checks the matching device-level and Task-level grants, rejects unknown permission flags, and accepts only the documented fields for each operation step. The JSON Schema mirrors the closed permission and step shapes.

These checks reduce protocol ambiguity and accidental privilege expansion. They do not sandbox Python: accepted code executes in the PEE app process with the app's available permissions, filesystem access, and network access. Only enable remote execution for a repository and task author you trust. No claim of OS-level isolation or network denial is made.


### Structured workspace Tasks

PEE Link v1 also supports `operation_type: "workspace"` without starting Python.
This is a separate, deliberately small operation vocabulary:

- `list_files`: list safe direct children of the workspace or a workspace-relative directory.
- `read_file`: return UTF-8 text and a SHA-256 digest for one file.
- `write_file`: create or replace one workspace-relative UTF-8 file. Every write must include an explicit boolean `overwrite`; replacing an existing file requires `overwrite: true`.

Example read-only Task steps:

```json
{
  "operation_type": "workspace",
  "permission_manifest": {
    "allow_workspace_read": true,
    "allow_workspace_write": false
  },
  "execution_steps": [
    { "type": "list_files", "path": "app/src/main" },
    { "type": "read_file", "path": "README.md" }
  ]
}
```

The device owner must separately enable **Allow remote workspace file operations** in the PEE Link panel. That switch is off by default. Each Task must also provide explicit boolean `allow_workspace_read` and `allow_workspace_write` grants; the worker checks the required grant again immediately before dispatch. Workspace operations do not inherit or require the remote-Python permission.

All paths are relative to the app-private `pee-workspace` directory. Absolute paths, traversal, symbolic-link traversal, excluded build/cache directories, and credential-like filenames are rejected or omitted. File reads are limited to 128 KiB per file and 256 KiB per Task; writes are limited to 128 KiB per file and 1 MiB per Task; directory listings return at most 200 direct children and reject directories with more than 5,000 entries before sorting/scanning; a Task has at most 10 operations. The workspace operation phase has a 60-second monotonic deadline checked before and after each operation; a deadline breach returns exit code 124 and `task_timeout`, preserving any earlier successful writes and their logs. The bounded before/after workspace snapshots use their own 2,000-file / 25 MiB scan limits. Each individual write uses a staged temporary file and backup/rollback path. A multi-operation Task is sequential but **not transactional**: if a later operation fails or cancellation arrives, earlier successful writes remain in the workspace. The Result reports the resulting changed paths so the owner can inspect partial progress. Deletion, shell commands, arbitrary filesystem access, and access outside the PEE workspace are not part of this operation vocabulary. The worker snapshots the workspace before and after the operation and reports changed paths in the Result.

Workspace read permission can expose the selected file contents to the configured GitHub queue repository and anyone with access to that repository. Only enable the device switch for a repository and Task author you trust. This feature is not an OS sandbox; the separate Python operation remains more powerful and independently permission-gated.

## Task output and execution resource limits

Bridge task stdout and stderr are captured in bounded buffers of at most 64 KiB per stream. The Result marks output truncation explicitly rather than allowing unbounded in-memory log growth. Output artifact paths are validated against the workspace-relative path policy before execution is accepted, and permission values must be actual JSON booleans.

Each remote Python step is capped at 120 seconds. The embedded Python runtime also checks a deadline at Python bytecode line events and reports a structured `TimeoutError` when it is exceeded. The dedicated executor process gives the caller a bounded response window and is terminated if a step does not return within its hard timeout plus a short termination grace. This can stop Python loops that disable tracing and many blocked native/system calls by terminating the whole executor process. GitHub cancellation is checked between steps and after each step; the separate-process boundary is not an OS permission sandbox.


## Separate-process Python executor

Remote PEE Link Python steps are dispatched to `PeeExecutorService`, declared in the Android manifest with `android:process=":pee_executor"`. Chaquopy starts in that secondary app process, and the worker communicates with it through Android Messenger IPC. The worker keeps one service binding open for the entire multi-step Task, preserving the runtime's Python namespace between steps; the binding is released when the Task finishes or the executor is terminated. The service uses the same app-private `pee-workspace` directory and the same application UID; this is a process boundary for execution lifecycle and crash containment, **not** an Android isolated-process sandbox or a permission boundary.

Each step has a 120-second cooperative Python deadline. The caller allows a short five-second grace period, then terminates the executor process if it has not replied. This can stop code stuck in a Python loop even if it disabled tracing, and can terminate a native/blocking call by killing the executor process. The executor process is restarted on a later bind. A separate watchdog samples the executor's proportional set size (PSS) every 500 ms and reports/terminates it if it exceeds 512 MiB. PSS is an approximate process-memory measure, not an OS-enforced quota; Android may still reclaim the process earlier under system memory pressure. A forced process termination can lose in-memory interpreter state and any output not yet returned; the existing execution journal therefore continues to mark an interrupted execution as `needs_approval` rather than replaying it automatically. App-private files written before termination remain on disk and must be inspected.

This does not impose a hard memory quota or prevent access to files/network permissions available to the app UID. The service is not declared with `android:isolatedProcess="true"`, because that would remove its direct access to the app's private workspace and permissions. Physical-device validation is still required.


## Total Task execution budget

The remote queue worker enforces a seven-minute monotonic-clock budget across the complete Task execution phase, including the initial workspace snapshot and all Python steps. Executor startup/binding and each active Python step are wrapped in the remaining Task budget; each Python step is also capped at 120 seconds. If the overall deadline expires during startup, coroutine cancellation releases the pending service binding. If it expires mid-step, cancellation reaches the executor client, which terminates the dedicated executor process instead of waiting for that step's individual timeout. The total budget is intentionally below WorkManager's ten-minute worker execution limit, leaving time for result finalization and publication. The worker checks cancellation and the deadline again after the final workspace snapshot, so finalization cannot silently turn an over-budget Task into a success. If the total budget is exhausted between steps, during a step, or during workspace finalization, the worker returns a failed Result with exit code 124 and a `task_timeout` error; it does not silently continue with later steps.


Claim inspection validates protocol version, Task ID, idempotency key, owner ID, and timestamp before trusting a remote marker; timestamps more than five minutes in the future are rejected.


When a create-only claim collides, PEE validates the existing claim envelope against the inbox Task's exact idempotency key before classifying it as owned by this device or another device. Malformed or mismatched claim records are rejected and never treated as proof of ownership.

Inbox validation also rejects all Tasks that reuse the same idempotency key under different Task IDs. Every conflicting entry is surfaced as invalid and excluded from execution, preventing two devices from independently claiming logically duplicated work in the same configured queue snapshot. This is a conservative conflict policy, not a distributed lease or a guarantee against manually creating equivalent work under different keys.

## Global idempotency claim reservation

Before writing the Task-scoped audit claim, the worker creates a second
create-only marker at
`bridge/v1/claimed/idempotency/{idempotency_key}.json`. This marker is the
queue-wide reservation for a logical operation: two different Task IDs that
reuse the same idempotency key cannot both acquire it. A conflict is accepted
only when the existing envelope validates and identifies the same Task ID and
same device. A valid marker for a different Task ID returns
`IDEMPOTENCY_KEY_CONFLICT`; the worker records the conflict and never executes
that Task.

For compatibility, the worker checks an existing Task-scoped claim before
trying to reserve the global key. This preserves ownership created by older
PEE versions and prevents a new device from reserving a key ahead of a legacy
claim owner. If this device already owns the Task claim, it can create or
reconcile the global marker and resume.

The global marker is immutable and is not a renewable lease. If a device
crashes after reserving a key, the reservation can remain and block that key
until an owner reviews and manually resolves the repository state. PEE never
steals a stale global reservation automatically. The two markers prevent
concurrent duplicate claims across Task IDs, but they do not make arbitrary
Python side effects exactly-once; local crash-journal and `needs_approval`
semantics still apply. The Contents API's create-only conflict is the
coordination primitive; this is not a general distributed transaction.

For remote-claim diagnostics, PEE first reads the Task-scoped marker. If it
does not exist, the worker may inspect the global idempotency marker using the
Task's expected idempotency key. The fallback is accepted only when the
envelope's Task ID and key both match; malformed or mismatched envelopes fail
closed. This exposes owner and claim time when a process stopped between the
two marker writes, so stale-claim review does not incorrectly report missing
ownership metadata.


- The Task dashboard can copy a versioned, privacy-preserving diagnostics JSON report to the clipboard. It includes bounded graph metadata, state counts, dependency IDs, and up to 50 recent lifecycle timestamps. It deliberately excludes Task source, input contents, Result payloads, activity detail strings, credentials, local paths, and artifact bytes. The report is intended for manual sharing and does not upload data automatically.

## Deterministic recovery guidance

The Task dashboard derives read-only recovery recommendations from the bounded dependency graph and latest local lifecycle events. It can identify dependency cycles, blocked or pending prerequisites, permission waits, scheduled Tasks, interrupted executions requiring approval, stale claims/executions, invalid Tasks, failed Results, retry waits, worker errors, and queued work.

Recommendations are deterministic and limited to 100 entries before the dashboard displays the first eight. When graph state and lifecycle history disagree, the higher-priority lifecycle signal wins; in particular, `needs_approval` and stale execution signals take precedence over ordinary dependency waiting. Stale detection uses the same 12-minute threshold as the Task health inspector.

The advisor is observational only. It never reruns a Task, clears or steals a claim, changes permissions, cancels work, edits dependencies, or writes to GitHub. For an ambiguous interrupted execution, inspect workspace changes and external side effects before considering the existing one-time rerun approval flow. A stale claim is not proof that its owner is dead; verify the owner and device before manual intervention.

When the graph snapshot is unavailable or stale, the advisor also uses the latest `permission_wait` and `scheduled_wait` activity events as fallback signals. This preserves actionable guidance without requiring a successful graph refresh.

## Local recovery review acknowledgements

Recovery cards can be marked as reviewed on this device. Acknowledgements are keyed by Task ID and recommendation kind, stored locally, and bounded to the 200 most recent unique reviews. They do not dismiss the underlying recommendation, change Task state, modify GitHub claims or Results, grant permissions, or trigger execution. A changed recommendation kind is a separate review item. The review ledger is local metadata and is not included in the privacy-safe diagnostics export.

## Recovery action audit trail

After GitHub accepts a one-time rerun approval marker, PEE attempts to record it in a device-local audit ledger. If local audit persistence fails, the UI still reports the remote approval as successful and separately warns that its local audit entry could not be saved. Each entry contains the Task ID, action kind, approval ID, and local timestamp. The ledger retains the 100 newest unique approval IDs and is displayed in the Task dashboard. It does not store tokens, Task source, Result payloads, or workspace paths, and is not uploaded or included in privacy-safe diagnostics. A failed GitHub approval request does not create an audit entry.


## Recovery Control Center

The dashboard projects deterministic recovery advice into a local Recovery Control Center. It summarizes total, unreviewed, and urgent signals; supports case-insensitive search across Task IDs, issue labels, and guidance; and filters all, unreviewed, reviewed, or urgent recommendations. The list is bounded to the first 20 matching recommendations in the UI, with a prompt to refine search when more remain. Review acknowledgements are informational only: marking a signal reviewed does not resolve the underlying condition, change Task/Result/claim state, grant permission, cancel work, or trigger execution. The center is a local read-only projection over the existing graph and lifecycle stores.


## Recovery Action Queue

The local Recovery Action Queue stores bounded, device-local records for owner-requested recovery actions. A one-time rerun approval first creates a `PENDING_CONFIRMATION` entry; only the explicit confirmation dialog submits the GitHub control marker. Successful GitHub acceptance transitions the entry to `APPROVED`, and cancelling the dialog records `CANCELLED`. If submission throws or its outcome cannot be confirmed, the entry becomes `OUTCOME_UNKNOWN` (shown as Needs reconciliation). Because GitHub content writes are not blindly retried, an uncertain entry must be checked against `bridge/v1/control/{task_id}.json` before another approval is requested.

The queue retains at most 100 records and supports local search plus All, Pending, Approved, Cancelled, Needs reconciliation, and Verified not submitted filters. It stores only action identity, Task ID, action kind, status, timestamps, and a short diagnostic note; it does not store credentials, Task source, Result contents, or workspace paths. This is a local audit/coordination view, not a remote source of truth. No action runs automatically, and a queued request is not an approval until the owner confirms it and GitHub accepts the marker.


### Recovery reconciliation engine

- Actions with an ambiguous approval write can be reconciled from the Recovery Action Queue using a read-only GitHub check.
- The client reads only `bridge/v1/control/{task_id}.json`. A 404 is the only condition treated as verified absence; transport failures, malformed JSON, unsupported protocol versions, mismatched Task IDs, unknown actions, invalid timestamps, and invalid blob SHAs remain inconclusive.
- A valid `approve_rerun` marker or `approval_consumed` marker reconciles the local action to Approved. A verified 404 reconciles it to Verified not submitted.
- Reconciliation records the verification timestamp, remote marker SHA when present, and remote marker state in the bounded local action history.
- Reconciliation never writes to GitHub, never creates a new approval, and never reruns a Task. A verified absence only removes the ambiguity; any new approval still requires a separate owner-initiated confirmation.
- Unit coverage includes pending and consumed markers, 404 absence, malformed marker content, Task ID mismatch, unknown marker action, and transport failure.


### Automatic recovery reconciliation

When the PEE Link queue is enabled, its existing WorkManager poll also performs a bounded, read-only reconciliation pass for ambiguous owner actions before considering inbox execution. This pass is independent of the remote-Python and workspace-operation opt-ins; turning those execution permissions off does not disable read-only recovery inspection.

- At most three `OUTCOME_UNKNOWN` actions are inspected per worker cycle.
- Each action is checked no more often than once per 15 minutes on this device.
- A successful, fully validated GitHub marker inspection updates the local action history using the same exact action-ID correlation as manual reconciliation.
- Network, rate-limit, malformed-marker, and integrity failures leave the action unresolved and record only a bounded error code and attempt timestamp. The original ambiguity is never converted into success or absence based on an error.
- The pass performs no GitHub writes, does not submit approvals, does not rerun Tasks, and does not change Task claims or execution permissions.
- Automatic inspection is opportunistic: WorkManager periodic scheduling is subject to Android background limits, and it is not guaranteed to run at an exact time. The manual **Reconcile with GitHub** action remains available.


## Cross-device claim intelligence

The queue worker passes its stable local device ID into the read-only claim
assessment layer. The assessment distinguishes a claim owned by this device,
an active claim owned by another device, a stale foreign claim, a claim whose
timestamp is ahead of the local clock, an unavailable claim marker, and remote
Result states (active, terminal, retryable, or requiring owner approval).

These are observations, not leases. A stale claim is surfaced for owner review;
the worker does not delete or rewrite claim markers, steal ownership, or launch
a second execution. A remote terminal Result can reconcile the local idempotency
ledger; retryable failures and ambiguous outcomes remain unresolved. The local
activity journal stores only bounded Task IDs, state labels, timestamps, and
short diagnostic details, never Task source or credentials.


## Device heartbeat and cross-device health

Each enabled queue poll publishes a small versioned heartbeat at
`bridge/v1/devices/{device_id}.json`, throttled to at most one update per
five minutes. The record contains only the opaque device ID, last-seen
timestamp, protocol version, and a coarse app state. It contains no account
identity, project paths, Task source, logs, or credentials.

When a Task is claimed by another device, the worker may read that device's
heartbeat. A recent heartbeat (30-minute freshness window) prevents an old
claim timestamp alone from being treated as proof that the device is gone.
A stale or clock-skewed heartbeat is diagnostic evidence only and never
authorizes claim takeover or duplicate execution. Heartbeat publication is
best-effort and does not block queue execution; polling remains the fallback
when heartbeat writes fail. GitHub receives one small contents update per
active device per throttle window, so this is not a real-time presence system.
