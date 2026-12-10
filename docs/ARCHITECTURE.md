# Initial Architecture

## Product boundary

PEE is a standalone Android application that provides a practical Python development and execution environment on the device. It is not a Termux frontend, browser wrapper, or remote execution client. The app owns its UI, workspace, interpreter lifecycle, and local files.

A key product capability is an AI agent that can operate the local environment through explicit tools. The model plans and requests actions; the Android application is the tool host that validates requests, executes them locally, and returns results.

## Proposed layers

### 1. Android presentation
- Kotlin and Jetpack Compose
- Workspace/project screen, editor, console, execution status, and settings
- ViewModels expose immutable UI state
- No interpreter, file I/O, or network work on the main thread

### 2. Application/domain layer
- Project and file operations
- Run requests and execution-session models
- Output, error, and execution-state events
- Cancellation and timeout policy
- Runtime capability reporting
- Tool-call validation and permission/confirmation policy

### 3. Python runtime adapter
- A narrow Kotlin interface around the embedded interpreter
- Interpreter initialization and shutdown
- Script execution on a dedicated worker
- Standard output/error capture
- Explicit working-directory and import-path handling
- Runtime-specific implementation kept behind the adapter

### 4. Workspace/storage
- App-private workspace as the reliable default
- Project creation, file listing, rename, delete, and persistence
- Android Storage Access Framework for user-selected import/export locations
- No broad storage permission unless a verified feature requires it

### 5. Agent integration layer
- First integration target: OpenAI through the official Responses API
- Define application-run function tools that expose narrow local capabilities, for example: list project files, read a file, write a file, run Python, and retrieve execution output
- The model may request a tool call, but the Android app owns execution and returns the tool result to the model
- Implement the full request/tool-call/result loop, including multiple sequential tool calls
- Keep conversation state, tool-call IDs, request status, and errors explicit
- Later provider adapters may implement equivalent tool-calling behavior for other model providers
- Model/network failure must not disable local Python functionality

The agent is not the Python runtime. Python runs inside the Android app; model inference happens through the configured provider API. A ChatGPT consumer subscription does not automatically grant API access. Do not scrape consumer apps, reuse browser session cookies, or ask users to paste account passwords.

API credentials must not be hard-coded in the APK or committed to source control. Prefer a small authenticated backend for shared credentials. If a personal-key mode is later offered, explain its risks and store the key using Android Keystore-backed protection where feasible. Never silently upload workspace contents: tool access should be scoped, visible, and controlled by the user.

## Tool boundary and safeguards

- Start with a small allowlist of tools and strict argument schemas.
- Scope file operations to the app workspace; require explicit user selection for external locations.
- Show the user which local action the agent is requesting.
- Require confirmation for destructive operations and external sharing.
- Apply execution time/resource limits and implement real cancellation before exposing a Stop action.
- Do not expose arbitrary device shell access as a general-purpose tool.
- Return structured results, stdout, stderr, exit/error state, and truncation metadata.

## Runtime decision

Chaquopy 17.2.0 with Python 3.13 is the current proof-of-concept candidate. It remains a candidate until build, runtime, output-capture, and device checks pass. Keep the runtime behind the adapter so it can be replaced if evidence requires it.

## Execution safety and lifecycle

- Never execute user code on the Android main thread.
- Represent idle, initializing, running, completed, and failed states explicitly.
- Do not expose a Stop control until interruption semantics are implemented and tested.
- Keep interpreter state and output handling predictable across consecutive runs.
- Treat arbitrary Python code as capable of consuming substantial time and memory; execution limits and recovery behavior need explicit design.

## Build and quality

- Unit tests cover domain logic and runtime-adapter contracts.
- Instrumentation tests cover Android integration.
- Release signing material and API credentials must never be committed.
- CI artifacts are evidence of a build, not proof of device compatibility.

## Initial package direction

Application ID: `com.pocketexecutionengine.app`
