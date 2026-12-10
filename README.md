# Pocket Execution Engine

Pocket Execution Engine (PEE) is a standalone Android application for running Python code directly on an Android device.

The long-term goal is more than a mobile code editor: PEE will expose its local runtime and workspace as tools that an AI agent can call. The agent can inspect project files, write or revise code, run it on the device, receive output and errors, and continue working based on those results.

## Product direction

- Native Android application built with Kotlin and Jetpack Compose.
- Embedded Python runtime, with no Termux dependency.
- Local project/workspace and file management.
- Code editor, execution controls, and console output.
- A local tool interface for an AI agent to request approved operations.
- OpenAI integration prioritized for the first agent bridge, using the official Responses API and application-run function tools.
- Later, provider adapters may support other models without changing the local runtime.
- Reproducible APK builds through GitHub Actions.

## Agent interaction model

The model does not execute Python on a remote analysis container. It requests a tool call such as `run_python`; the Android app validates and executes that request in its embedded local interpreter, then returns the result to the model. This loop can repeat until the task is complete.

The app remains a local Python environment and must remain useful without a model connection. Model access requires an appropriate API integration and billing/authentication setup; a ChatGPT consumer subscription is not itself an API credential. Never embed a shared secret in the APK or collect account passwords/session cookies.

## Current status

**Phase:** Android foundation and embedded-runtime proof of concept.

The current scaffold uses Kotlin, Jetpack Compose, and Chaquopy 17.2.0 with Python 3.13 as the first runtime candidate. The candidate must pass CI and device validation before it is treated as an established runtime choice.

## Architecture and roadmap

- [Architecture](docs/ARCHITECTURE.md)
- [Roadmap](docs/ROADMAP.md)
- [ADR 0003: Local Python tool bridge](docs/decisions/0003-local-python-tool-bridge.md)

## Project principles

1. Python execution happens on-device.
2. The app does not depend on Termux or a remote code-execution service.
3. The AI agent requests actions; the local app validates and executes approved tool calls.
4. Local execution and remote model inference remain separate.
5. The app remains usable when no model is configured or the network is unavailable.
6. No API secret, account password, or browser session is committed to source control.
7. Long-running code and network requests must not block the Android main thread.
8. Do not claim compatibility until it has been tested on an actual Android device.
