# Initial Architecture

## Product boundary

PEE is a standalone Android application that provides a practical Python development and execution environment on the device. It is not a Termux frontend, browser wrapper, or remote execution client. The app owns its UI, workspace, interpreter lifecycle, and local files.

## Proposed layers

### 1. Android presentation
- Kotlin and Jetpack Compose
- Workspace/project screen, editor, console, execution status, and settings
- ViewModels expose immutable UI state
- No interpreter or file I/O work on the main thread

### 2. Application/domain layer
- Project and file operations
- Run requests and execution-session models
- Output, error, and execution-state events
- Cancellation and timeout policy
- Runtime capability reporting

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

### 5. Developer tooling
- Gradle Wrapper is the canonical build entry point
- GitHub Actions builds debug APKs and runs automated tests
- Optional external coding assistants may help the maintainers write or review source code, but they are not app dependencies or runtime services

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
- Release signing material must never be committed.
- CI artifacts are evidence of a build, not proof of device compatibility.

## Initial package direction

Application ID: `com.pocketexecutionengine.app`
