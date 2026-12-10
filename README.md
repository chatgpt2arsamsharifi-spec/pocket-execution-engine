# Pocket Execution Engine

Pocket Execution Engine (PEE) is a standalone Android application that provides an integrated Python execution environment.

The app is intended to run Python locally on Android without requiring Termux, a separately installed terminal, or a permanently running external service.

## Product direction

- Native Android application and interface.
- Embedded Python runtime packaged with the app.
- Local project/workspace management.
- Code editor and execution controls.
- Console output, errors, and execution state.
- Reliable cancellation and lifecycle handling.
- Reproducible APK builds through GitHub Actions.

## Current status

**Phase:** project foundation and technical validation.

The repository currently contains the initial Android-oriented ignore rules. Chaquopy 17.2.0 with Python 3.13 is the current proof-of-concept candidate. This is not a production commitment: it must pass the Android execution, output-capture, cancellation, and device smoke tests documented in the runtime ADR.

## Architecture

See [Architecture](docs/ARCHITECTURE.md) and [Roadmap](docs/ROADMAP.md).

## Build

Build instructions will be added after the Android Gradle project and runtime spike are in place.

## Project principles

1. Standalone means no Termux dependency at install time or runtime.
2. Python execution must happen on-device by default.
3. UI, execution, and workspace layers should remain separated.
4. Long-running code must not block the Android main thread.
5. File access must follow Android's storage model and explicit user grants.
6. Every milestone should be buildable and testable in CI.
7. Do not claim compatibility until it has been tested on an actual Android device.
