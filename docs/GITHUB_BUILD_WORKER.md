# GitHub Actions build worker

## Current implementation

`GitHubActionsClient` is a narrow Android-side REST client for the repository's existing `android-ci.yml` workflow. It supports only the fixed operations:

- `build_apk`
- `run_tests`
- `build_and_test`

It can dispatch a workflow, correlate the accepted dispatch with a unique request ID, read workflow run state, inspect jobs and steps, and list run artifacts. It does not accept arbitrary shell commands or arbitrary Gradle task strings.

The workflow's `run-name` includes the request ID. This is necessary because GitHub's workflow-dispatch endpoint returns HTTP 204 without returning the created run ID. PEE uses the run's display title to correlate the request instead of guessing based only on timestamps.

## Authentication boundary

The client receives a token through an injected provider. No token is hard-coded, logged, or persisted by this client. Android OAuth, secure token storage, repository discovery, and the UI are separate unfinished work.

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
- Keep network operations off the Android main thread.
- Never expose arbitrary shell or arbitrary workflow dispatch inputs.
- Do not silently upload the workspace.
- Tie every downloaded artifact to the selected workflow run and commit.
- Treat logs and artifacts as untrusted project data.
