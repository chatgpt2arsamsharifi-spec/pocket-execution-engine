# GitHub Actions build worker

## Current implementation

`GitHubActionsClient` is a narrow Android-side REST client for the repository's existing `android-ci.yml` workflow. It supports only the fixed operations:

- `build_apk`
- `run_tests`
- `build_and_test`

It can dispatch a workflow, correlate the accepted dispatch with a unique request ID, read workflow run state, inspect jobs and steps, and list run artifacts. It does not accept arbitrary shell commands or arbitrary Gradle task strings.

The workflow's `run-name` includes the request ID. This is necessary because GitHub's workflow-dispatch endpoint returns HTTP 204 without returning the created run ID. PEE uses the run's display title to correlate the request instead of guessing based only on timestamps.

## Authentication boundary

The client receives a token through an injected provider. No token is hard-coded or logged by this client.

`GitHubTokenStore` now persists an access token only as AES-GCM ciphertext in app-private preferences. Its AES-256 key is generated and retained by Android Keystore; the stored IV and ciphertext are authenticated with a versioned associated-data value. The store supports save, read, and clear, and an Android instrumented test checks round-trip behavior, plaintext absence, and clearing. This protects the credential at rest but does not protect it from a compromised app process or a device owner with control of the running app.

`GitHubAppDeviceFlowClient` now implements GitHub App Device Flow request, polling-state parsing, slow-down interval handling, and refresh-token exchange. The client accepts an optional repository ID restriction and rejects any verification URL other than the fixed official GitHub device page. The Android UI that displays the code, opens that page, polls at the required interval, saves credentials, and supports disconnect is still unfinished. Device Flow must be enabled in the GitHub App registration before this can work.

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

The full upload, artifact-download, retry, and cancellation lifecycle is not yet implemented. Until those steps are complete and tested on a physical Android device, this is a build-worker client foundation, not a finished end-to-end integration.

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
