# ADR 0001: Embedded Python runtime candidate

- Status: Accepted for proof-of-concept, not yet accepted for production
- Date: 2026-12-10

## Context

The product requires a Python interpreter packaged inside a native Android application. It must not depend on Termux or a separate local server.

## Candidate

Use Chaquopy 17.2.0 as the first implementation candidate, integrated into the app's Gradle build.

Reasons:
- It is designed to embed Python in Android applications.
- It provides Kotlin/Java-to-Python integration.
- It integrates with the standard Android Gradle build.
- Its current compatibility matrix includes Python 3.10 through 3.15, Android Gradle Plugin 7.3 through 9.5, and minSdk 24.
- It supports current Android ABIs including arm64-v8a and x86_64.

## Initial Python target

Python 3.13 is the first target for the proof-of-concept.

Rationale:
- It is modern and is explicitly recommended by the runtime documentation for better compatibility with Android devices using 16 KB memory pages.
- Python 3.14 and 3.15 are supported by the plugin, but their Android package/wheel ecosystems need separate validation before choosing them.
- Python 3.13 gives a more conservative starting point than immediately selecting the newest interpreter.

## Known constraints to test

- Some standard-library modules are unavailable on Android.
- `sys.stdin` returns EOF by default. An interactive input feature will need an explicit app-to-runtime input bridge; it must not be assumed to work like a desktop terminal.
- Native third-party packages require compatible Android wheels. A package available on desktop is not automatically available on Android.
- Each packaged ABI increases APK size.
- Runtime initialization, cancellation, process isolation, and app lifecycle behavior need device-level tests.

## Proof-of-concept acceptance criteria

1. Build a debug APK in GitHub Actions.
2. Install and launch it on an Android device or emulator.
3. Initialize the embedded interpreter.
4. Execute a script and capture stdout.
5. Capture syntax errors and runtime exceptions without crashing the UI.
6. Verify execution occurs off the main thread.
7. Verify a long-running script can be cancelled safely.
8. Verify the app can be backgrounded and resumed during/after execution.
9. Record APK size and tested ABI/API level.

## Decision boundary

This ADR selects Chaquopy only for a bounded technical spike. If the spike fails on core requirements, especially execution lifecycle, required packages, or input handling, evaluate an alternative before building product features on top of it.
