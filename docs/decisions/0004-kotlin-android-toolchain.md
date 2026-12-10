# ADR 0004: First-class Kotlin and Android build support

- Status: Accepted
- Date: 2026-12-10

## Context

The primary projects using PEE are Android applications, and Kotlin is the main implementation language for those projects. Python-only execution would leave a major part of the development workflow outside PEE.

## Decision

Kotlin is a first-class PEE target. The workspace/editor must handle .kt, .kts, Gradle Kotlin DSL, and Android project layouts.

The project distinguishes:
1. Editing and inspecting Kotlin source.
2. Compiling/running standalone Kotlin/JVM code.
3. Running Kotlin/JVM tests.
4. Building an Android application with Gradle and the Android SDK.
5. Retrieving APKs, installing them, and launching them on a device.

These are separate capabilities and must each report verified outcomes.

## Technical constraints

Kotlin is compiled, not interpreted like Python. Kotlin scripting compiles under the hood and JetBrains describes the scripting technology as experimental and compilation-intensive. Do not embed a full Kotlin compiler into the Android app until a small proof-of-concept establishes compatibility, startup cost, memory use, and execution correctness.

A real Android build requires a compatible JDK, Gradle/Android Gradle Plugin, Android SDK/build-tools, and project dependencies. Prefer a Gradle Wrapper-based build/test interface. First investigate whether the required toolchain can be provisioned reliably on-device; if not, implement an explicit remote build-worker/CI fallback rather than pretending a local build occurred.

## Current implementation

The editor now accepts a workspace-relative file path, allowing .kt, .kts, Gradle Kotlin DSL, and other source files to be saved and reopened. Python execution remains restricted to .py files. Kotlin compilation and Android Gradle execution are not yet implemented.

## Acceptance criteria

- Kotlin files can be created, opened, edited, and saved within the workspace.
- Standalone Kotlin compile/run capability is backed by an actual compiler and runtime test.
- Android Gradle builds produce a real APK artifact and preserve complete build logs.
- Kotlin/JVM tests return structured test results.
- Unsupported tasks are clearly marked unavailable; no synthetic success states.
- The backend reports whether a task ran locally or through a remote build worker.

## References

- Kotlin scripting status: https://blog.jetbrains.com/kotlin/2024/11/state-of-kotlin-scripting-2024/
- Kotlin command-line compiler: https://kotlinlang.org/docs/command-line.html
- Android build overview: https://developer.android.com/build
- Android Kotlin FAQ: https://developer.android.com/kotlin/faq