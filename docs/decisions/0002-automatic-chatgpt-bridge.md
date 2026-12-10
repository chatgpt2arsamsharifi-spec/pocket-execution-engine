# ADR 0002: Automatic ChatGPT-to-PEE bridge without per-task manual transfer

- Status: Accepted for prototype validation
- Date: 2026-12-10

## Context

The product must support a workflow where ChatGPT can enqueue work and the Android app can execute it and return results without the user manually exporting/importing files for every task. Purchases, paid API usage, and a permanently hosted custom server are excluded. GitHub is acceptable as a fallback and must not become a dependency of the local execution engine.

The current repository is still at foundation stage: there is no Android application source tree or runnable app yet. Therefore this ADR is an architecture decision, not a claim that the end-to-end flow has already been implemented or device-tested.

## Options evaluated

### A. Direct connection from the ChatGPT mobile app to a phone-local service

Rejected for the initial implementation.

A service bound to localhost or the phone's LAN is not reachable by the remote ChatGPT service. The current ChatGPT custom MCP connection flow is web/workspace-scoped and does not provide a direct mobile-to-localhost bridge for this account. Making it reachable would require a public relay/tunnel or another supported hosting path, which adds availability, security, and setup dependencies.

### B. LAN socket / WebSocket / local HTTP

Useful for communication between apps or devices on the same local network, but not a bridge from the hosted ChatGPT conversation to the phone. Keep as a future transport adapter only.

### C. Peer-to-peer WebRTC

Potentially avoids a permanent application server, but still needs signaling and often STUN/TURN infrastructure. NAT, background execution, and mobile lifecycle make it unsuitable as the primary zero-purchase path.

### D. GitHub task queue with automatic Android polling

Accepted as the reliable baseline.

- ChatGPT writes a task envelope into a dedicated queue path in the private repository using the connected GitHub integration.
- PEE authenticates the user once, then polls the queue while foregrounded and processes pending tasks locally.
- PEE writes result envelopes and output artifacts back to a dedicated results path.
- ChatGPT reads the result through the GitHub integration.
- The user does not manually transfer task/result files per job.
- GitHub is a transport/queue only. The actual execution, project files, tests, and workspace remain on-device.

### E. GitHub queue plus Firebase Cloud Messaging wake-up

Accepted as an optional acceleration layer, not a requirement.

- A small GitHub Actions workflow runs when a new task is committed.
- The workflow sends a data-only FCM wake-up containing only a task identifier, not source code or secrets.
- PEE wakes, fetches the authoritative task from GitHub, validates it, and executes locally.
- Results return through the GitHub queue.
- Firebase Cloud Messaging is listed as no-cost on Firebase's Spark plan. GitHub Actions on a private repository remains subject to the account's included usage quota.
- If FCM or Actions is unavailable, the GitHub polling path remains functional.

This uses no permanently hosted custom server. GitHub Actions is a short-lived notification relay only; it must never execute project workloads.

## Proposed topology

ChatGPT / connected GitHub integration
  -> private repository task queue
  -> optional Actions -> FCM wake-up
  -> PEE Android app
  -> local execution engine and workspace
  -> private repository result queue
  -> ChatGPT reads result

## Queue contract

Suggested paths:

- `bridge/v1/inbox/<task-id>.json`
- `bridge/v1/claimed/<task-id>.json`
- `bridge/v1/results/<task-id>.json`
- `bridge/v1/artifacts/<task-id>/...`
- `bridge/v1/control/cancel/<task-id>.json`

Task envelope requirements:

- Protocol version and unique task ID
- Created-at timestamp and expiry
- Task type and bounded operation list
- Project/workspace reference
- Input file manifest with hashes and size limits
- Requested outputs and validation criteria
- Explicit capability grants (network, project write, package install, build)
- Idempotency key and retry policy

Result envelope requirements:

- Same task ID and protocol version
- Status: accepted, running, completed, failed, cancelled, or needs_approval
- Start/end timestamps and execution duration
- Exit status, structured logs, and test summary
- Changed-file manifest with hashes
- Artifact manifest and bounded upload sizes
- Error category and retryability

## Authentication and security

- Prefer an OAuth authorization-code flow with PKCE for the native public client; do not embed a confidential client secret in the APK.
- Store credentials using Android Keystore-backed encrypted storage.
- Request only the repository access needed for the bridge. Do not request organization administration.
- Validate task schema, repository identity, task expiry, file hashes, and size limits before execution.
- Treat repository task contents as untrusted input. Never execute arbitrary task payloads without applying the app's capability policy.
- Network access, package installation, writes outside the selected workspace, and destructive operations require separate capability grants or user approval.
- Never send source files or secrets in FCM payloads. FCM is a wake-up hint only.
- Keep an append-only local audit log and support immediate disconnect/revocation.

## Scheduling and reliability

- Foreground mode: adaptive short polling while the app is open, with ETag/conditional requests and backoff.
- Background mode: WorkManager periodic sync, respecting Android's minimum periodic interval and battery optimizations; do not promise instant background execution.
- FCM: best-effort wake-up when configured; it is not the source of truth.
- On reconnect, reconcile inbox/claimed/results by task ID and idempotency key.
- Use exponential backoff and honor GitHub rate-limit headers. Do not spin on 403/429.
- Keep the local engine fully usable when GitHub is unavailable.

## Validation plan

The prototype is accepted only after these tests pass:

1. OAuth/PKCE login and disconnect/revoke behavior.
2. Task creation by ChatGPT integration and discovery by PEE without manual file transfer.
3. Duplicate task delivery does not execute twice.
4. App foreground polling receives a task within the configured target latency.
5. FCM wake-up causes a fetch of the authoritative task; forged/stale FCM payloads do nothing.
6. FCM disabled or unavailable falls back to polling.
7. App process death/restart recovers queued and interrupted work.
8. Background/Doze behavior is measured on a physical Android device.
9. Result and artifact upload can resume after network loss.
10. GitHub 403/429 and secondary rate-limit responses trigger backoff, not request loops.
11. Invalid schema, expired task, oversized file, hash mismatch, and missing capability are rejected.
12. Repository outage does not block local project execution.
13. Secrets never appear in logs, task payloads, result payloads, or FCM messages.
14. Full round trip: ChatGPT -> GitHub queue -> PEE local execution -> GitHub result -> ChatGPT.

## Acceptance boundary

- No per-task manual file transfer is required in the GitHub bridge mode after one-time account authorization and configuration.
- No paid API or permanently hosted custom server is required.
- Background delivery is best-effort, not guaranteed real-time.
- The end-to-end integration is not considered tested until the Android app exists and the physical-device test matrix is completed.
