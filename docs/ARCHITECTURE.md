# Architecture

## Purpose and product boundary

PEE is an internal tool for the owner's software-development workflow. It is not a public product, a multi-user service, or a general-purpose AI application.

The purpose is to let the ChatGPT assistant use a local Android execution environment during software development. The assistant should be able to inspect a project, edit files, run code and tests, receive real results, and iterate without requiring the user to manually transfer files and outputs.

## Core separation

- **ChatGPT model:** plans work, reasons about project changes, writes code, and requests tools.
- **PEE Android app:** hosts the local tools, validates each request, operates on the selected workspace, executes Python locally, and returns structured results.
- **User:** owns the device and project, and retains approval authority for sensitive or destructive operations.

The model does not run inside the Android process. Model inference is remote; Python execution and workspace operations are local. The connected model session is separate from the user's current ChatGPT conversation and does not inherit its history or memory automatically.

## Application layers

### 1. Android presentation
- Kotlin and Jetpack Compose.
- Minimal operational UI: connection state, selected workspace, tool activity, execution status, and logs.
- The app should require little routine interaction once configured.
- No interpreter, file I/O, or network work on the main thread.

### 2. Application/domain layer
- Workspace and file operations.
- Execution-session lifecycle and run requests.
- Structured tool-call validation and dispatch.
- Tool activity, confirmation policy, timeout, cancellation, and error models.
- Explicit connection and authorization state.

### 3. Python runtime adapter
- Narrow Kotlin interface around the embedded interpreter.
- Interpreter initialization and shutdown.
- Script execution on a dedicated worker.
- Separate stdout/stderr capture and structured exception reporting.
- Explicit working directory and import-path handling.
- Runtime-specific implementation isolated behind the adapter.

### 4. Workspace/storage
- App-private workspace as the reliable default.
- Project creation and file listing/read/write/rename/delete.
- Android Storage Access Framework for user-selected import/export.
- Tool operations must remain inside the selected workspace unless the user explicitly grants access to another location.
- No broad storage permission unless a verified feature requires it.

### 5. ChatGPT connection and agent loop
- ChatGPT is the only intended model provider for the initial implementation.
- Investigate the official Sign in with ChatGPT open-source OAuth flow and the Responses API scopes.
- Use the user's own ChatGPT account. Do not build multi-user account management or provider selection for this project.
- Do not use an API key, shared backend credential, account password, browser cookie, or session scraping as a substitute.
- The Free plan is a known eligibility risk: current OpenAI documentation names eligible Plus and Pro users for ChatGPT-plan inference. Connection must be tested for the actual granted scope and entitlement; identity sign-in alone is not sufficient.
- If the account does not receive the required inference scope, report that limitation and keep local PEE tools functional without pretending the model bridge works.
- When authorized, use the Responses API tool-calling loop: send model input and tool definitions, receive function calls, validate and execute them locally, return tool outputs, and continue until the model finishes.
- Preserve request IDs, tool-call IDs, conversation state, execution IDs, and error state explicitly.

## ChatGPT-callable PEE transport boundary

The built-in ChatGPT Data Analysis runtime is OpenAI-managed; an Android app cannot attach its local interpreter to that internal runtime. To make PEE tools directly callable by ChatGPT, a supported remote MCP/tool connection is required. The current Free account does not provide Developer Mode/custom MCP connections, so do not build a hosted relay or claim direct ChatGPT tool availability until the account/surface supports it. See [ADR 0005](decisions/0005-chatgpt-callable-pee-tool.md).

For immediate execution, GitHub Actions is the Android build worker. PEE will need a separate, user-authorized GitHub integration to sync project files, trigger fixed workflow operations, poll results, and retrieve APK/report artifacts. GitHub authorization is not ChatGPT authorization.

## Initial local tool contract

Start with a narrow, typed allowlist:

- `list_workspace_files`: list files under the selected workspace.
- `read_workspace_file`: read a bounded file path and return text or a clear encoding error.
- `write_workspace_file`: create or replace a file under the selected workspace.
- `run_python`: execute Python in the selected workspace and return an execution ID plus structured status/output.
- `get_execution_result`: retrieve output and final state for an execution ID.

Add directory creation, rename, delete, test runners, and build tools only after the initial boundary is reliable. Do not expose arbitrary Android shell access as a general-purpose tool.

## Tool safety and reliability

- **Current prototype limitation:** embedded Python `exec` runs inside the app process with the app's Android permissions. Workspace file APIs reject path traversal, but this is not an operating-system sandbox and does not make arbitrary Python code safe. Only run code from trusted project sources until a genuinely isolated execution design is implemented.
- Validate tool names, argument types, path normalization, file size, and workspace boundaries.
- Reject path traversal and symlink escapes.
- Apply bounded reads, output truncation metadata, and execution time/resource limits.
- Require confirmation for destructive file operations and any access outside the selected workspace.
- Keep an append-only local activity record sufficient to diagnose tool requests and results without logging credentials or unnecessary project contents.
- Implement actual cancellation semantics before exposing a Stop action.
- Recover cleanly from app backgrounding, process recreation, network loss, and model request failures.
- Never silently upload workspace contents; only the specific context needed for a model request should be sent.

## Authentication security

- Use system-browser OAuth with PKCE and a loopback callback as specified by the official open-source flow.
- Generate and validate fresh state, nonce, and PKCE values for each authorization attempt.
- Validate the ID-token signature, issuer, audience, expiry, nonce, and account identity.
- Require the granted `chatgpt.tokens.use.direct` scope before attempting ChatGPT-plan inference.
- Persist the issued client ID and rotating refresh credentials only after successful validation.
- Store credentials in app-private storage protected with Android Keystore-backed encryption.
- Never log tokens, authorization codes, or credential payloads.

## Kotlin and Android build strategy

Kotlin is a first-class development target, not merely an editor syntax option. The workspace must support `.kt`, `.kts`, Gradle Kotlin DSL, and complete Android project structures.

Do not treat Kotlin as an interpreted language equivalent to Python. Kotlin scripting compiles code under the hood and JetBrains describes the scripting technology as experimental and compilation-intensive. A small on-device Kotlin snippet runner is therefore a separate feasibility investigation, not an assumed dependency.

For real Android projects, prioritize a Gradle Wrapper-based project build/test pipeline. Kotlin compilation produces JVM bytecode, which the Android toolchain then transforms into DEX and packages with Android resources. Building an APK therefore requires a compatible JDK, Gradle/Android Gradle Plugin, Android SDK/build-tools, and project dependencies. The execution backend may be on-device only if a verified Android-compatible toolchain can be provisioned; otherwise use a clearly surfaced build worker/CI fallback. Never label file editing as Kotlin execution or a successful build without a real build result.

Keep these capabilities distinct in the tool contract and UI: source editing, Kotlin/JVM compile, Kotlin tests, Android Gradle build, APK artifact retrieval, device installation, and app launch.

## Runtime decision

Chaquopy 17.2.0 with Python 3.13 remains the proof-of-concept candidate. It is not a production commitment until build, execution, output capture, lifecycle, package compatibility, and device checks pass.

## Quality gates

- Unit tests for path validation, tool schemas, state transitions, and structured result serialization.
- Runtime tests for execution, stdout/stderr, exceptions, and persistent interpreter behavior.
- Instrumentation tests for Android lifecycle, workspace access, and OAuth callback handling.
- CI build and tests must pass before merging.
- Device compatibility claims require physical-device testing.
