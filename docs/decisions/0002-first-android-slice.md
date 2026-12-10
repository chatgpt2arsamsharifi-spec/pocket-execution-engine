# ADR 0002: First Android implementation slice

- Status: Implemented on branch; build verification pending
- Date: 2026-12-10

## Decision
Start with a native Kotlin + Jetpack Compose application and embed Python through Chaquopy. The first screen provides a basic source editor, Run action, runtime status, and output console. Python calls are dispatched to an IO coroutine dispatcher.

## Deliberate limitations
- The editor is a basic text field, not a full code editor.
- Workspace persistence and file browsing are not implemented.
- There is no stop button. Coroutine cancellation does not safely terminate arbitrary Python execution.
- The interpreter namespace persists for the process lifetime.
- Interactive stdin and package installation are not implemented.
- Only arm64-v8a and x86_64 are packaged in this initial configuration.

## Verification status
No successful build or device test is claimed until GitHub Actions and an Android emulator/device have actually run the project.
