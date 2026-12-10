# Pocket Execution Engine

Pocket Execution Engine (PEE) is a standalone Android application for running Python locally and using AI models to assist with coding and data analysis.

## Product direction

- Native Android application and interface.
- Embedded Python runtime, with no Termux dependency.
- Local project/workspace management.
- Code editor, execution controls, and console output.
- Data-analysis workflows built around locally executed Python.
- Optional connections to OpenAI, DeepSeek, and xAI/Grok through their official APIs.
- User-controlled sharing of selected code, files, or analysis inputs with remote AI providers.
- Reproducible APK builds through GitHub Actions.

## Current status

**Phase:** Android foundation and embedded-runtime proof of concept.

The current scaffold uses Kotlin, Jetpack Compose, and Chaquopy 17.2.0 with Python 3.13 as the first runtime candidate. The candidate must pass CI and device validation before it is treated as an established runtime choice.

## Architecture and roadmap

- [Architecture](docs/ARCHITECTURE.md)
- [Roadmap](docs/ROADMAP.md)

## Project principles

1. Standalone means no Termux dependency at install time or runtime.
2. Python execution happens on-device by default.
3. AI assistance is optional and uses official provider APIs.
4. Local execution and remote model analysis remain clearly separated.
5. No code, files, console output, or datasets are sent to an AI provider without an explicit user action.
6. Provider credentials are never committed to the repository.
7. Long-running code and network requests must not block the Android main thread.
8. Do not claim compatibility until it has been tested on an actual Android device.
