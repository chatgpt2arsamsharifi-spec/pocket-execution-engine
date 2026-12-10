# Roadmap

PEE is an internal development tool for the owner's software projects. The goal is to let the ChatGPT assistant use local files, execution, and test tools without routine manual file transfer. This is not a public product roadmap.

## Phase 0: Foundation and quality gate
- [x] Create private repository.
- [x] Establish Android-native architecture.
- [x] Select an embedded Python proof-of-concept candidate.
- [x] Create the first Android scaffold and CI workflow.
- [x] Enable BuildConfig generation to fix the unit-test compilation failure.
- [ ] Pass CI build and automated tests.
- [ ] Keep PR #2 unmerged until its checks pass.

## Phase 1: Prove local Python execution
- [ ] Build and install the app.
- [x] Initialize embedded Python from the Android app (device verification pending).
- [x] Execute basic scripts and expressions (device verification pending).
- [ ] Capture stdout and stderr separately.
- [ ] Return structured syntax/runtime errors.
- [x] Add persistent interpreter behavior and host-side tests (Android verification pending).
- [ ] Verify backgrounding, foregrounding, and process recreation.
- [ ] Record tested Android versions, ABIs, and APK size.

## Phase 2: Workspace and file operations
- [ ] Create and open a workspace.
- [ ] File tree with bounded list/read/write operations.
- [ ] Create folders and files.
- [ ] Save and restore project files.
- [ ] Import/export through Android document picker.
- [x] Enforce workspace path boundaries and add path-traversal tests (device validation pending).
- [ ] Add project snapshots or recovery checkpoints before bulk edits.

## Phase 3: ChatGPT account feasibility
- [ ] Read and implement the official Sign in with ChatGPT open-source flow.
- [ ] Use system browser, PKCE, loopback callback, state, and nonce.
- [ ] Validate ID tokens and granted scopes.
- [ ] Test whether this user's Free account receives `chatgpt.tokens.use.direct` and is eligible for plan inference.
- [ ] If the required scope is not granted, clearly record the limitation; do not silently substitute API-key billing or another provider.
- [ ] Securely store and rotate credentials using Android Keystore-backed protection.
- [ ] Add reconnect, sign-out, and credential-reset handling for the single intended account.

## Phase 4: Local agent tool bridge
- [ ] Define strict schemas for local tools.
- [ ] Implement `list_workspace_files`, `read_workspace_file`, and `write_workspace_file`.
- [ ] Implement `run_python` and structured execution results.
- [ ] Implement the Responses API function-call / local execution / tool-result loop.
- [ ] Support sequential and multiple tool calls.
- [ ] Add execution IDs, bounded outputs, timeout handling, and actual cancellation.
- [ ] Show concise tool activity and require confirmation for destructive operations.
- [ ] Verify a multi-step coding task can be completed using local tools with minimal user intervention.

## Phase 5: Kotlin and Android development toolchain

Kotlin support is a first-class project requirement because the primary target projects are Android applications.

- [x] Make the workspace editor file-path agnostic so it can store and reopen `.kt`, `.kts`, Gradle Kotlin DSL, and other source files.
- [ ] Add Kotlin syntax-aware editing and project file navigation.
- [ ] Choose a supported Kotlin execution path for standalone snippets; do not assume Kotlin scripts are a lightweight interpreter.
- [ ] Add a Gradle Wrapper task runner for existing Kotlin/JVM and Android projects.
- [ ] Provide Android SDK / build-tools provisioning or a verified remote build fallback.
- [ ] Build debug APKs, collect Gradle logs, test reports, and artifacts.
- [ ] Add explicit capability detection: Kotlin/JVM compile, Android Gradle build, device install, and app launch are separate capabilities.
- [ ] Test against a real Kotlin Android sample project.

## Phase 6: GitHub build-worker integration
- [x] Select GitHub Actions as the Android build worker instead of installing the Android SDK on the phone.
- [x] Add fixed workflow-dispatch operations: APK build, tests, or both.
- [x] Upload APK and build metadata as a workflow artifact.
- [ ] Add user-authorized GitHub connection in PEE.
- [ ] Add repository and branch selection.
- [ ] Sync the selected PEE workspace to the selected repository without silently uploading unrelated files.
- [ ] Trigger the fixed workflow operation and associate it with the exact commit.
- [ ] Poll run status and expose bounded logs/errors.
- [ ] Download APK and test-report artifacts into the PEE workspace.
- [ ] Verify the complete build/download cycle on a physical Android device.

## Phase 7: ChatGPT-callable tool integration
- [ ] Re-check official ChatGPT custom-tool/MCP availability for the user's account.
- [ ] If supported, expose only the typed PEE workspace and execution tools through a secure MCP transport.
- [ ] If unsupported, do not add a cloud relay as dead infrastructure; keep GitHub-backed execution usable independently.
- [ ] Verify an actual multi-step ChatGPT-to-PEE tool-call loop before calling the integration complete.

## Phase 8: Development workflow capabilities
- [ ] Multi-file Python projects and imports.
- [ ] Test runner integration.
- [ ] Git-aware project status and diff inspection.
- [ ] Build/test adapters for Android projects where practical.
- [ ] Dependency/package installation strategy.
- [ ] Interactive stdin bridge if needed.
- [ ] Crash recovery, memory, performance, and startup review.
- [ ] Persian/English localization and minimal UI polish.

## Completion rule

A task is complete only when code is committed and relevant checks pass. Device-only behavior remains unverified until tested on hardware. The model requests operations; PEE validates and executes them locally. If ChatGPT account entitlement is unavailable, the local development environment remains useful, but the model bridge must be marked blocked rather than simulated.
