# Initial Architecture

## Product boundary

PEE is an Android app, not a web page wrapped around a Termux server. The installed app must own its UI, workspace, execution lifecycle, and embedded interpreter.

## Proposed layers

### 1. Android presentation
- Kotlin
- Jetpack Compose
- Screens for workspace, editor, console, execution status, and settings
- ViewModels expose immutable UI state
- No interpreter work on the main thread

### 2. Application/domain layer
- Project and file operations
- Run request and execution-session models
- Output and error events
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
- Android Storage Access Framework for user-selected import/export locations
- No broad storage permission unless a verified feature requires it

## Runtime decision: OPEN

The Python embedding technology is deliberately not frozen yet.

The first technical spike must compare:
- Android ABI coverage and native packaging
- Python version availability
- Compatibility with current Android Gradle Plugin and Gradle
- Dependency installation and native Python packages
- App size and startup time
- Licensing and distribution constraints
- Debugging, cancellation, and standard-stream integration
- Maintenance health and reproducible CI builds

A candidate is accepted only after a minimal APK can launch on Android, initialize Python, execute a script, capture output and errors, and pass a device/emulator smoke test.

## Build and quality

- Gradle Wrapper is the canonical build entry point.
- GitHub Actions builds debug APKs and runs available automated tests.
- Unit tests cover domain logic and runtime-adapter contracts.
- Instrumentation tests cover Android integration.
- Release signing material must never be committed to the repository.
- CI artifacts are evidence of a build, not proof of device compatibility.

## Initial package direction

Application ID proposal: `com.pocketexecutionengine.app`

This can be changed before the first published build.
