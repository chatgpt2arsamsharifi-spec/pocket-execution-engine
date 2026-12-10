# Initial Architecture

## Product boundary

PEE is a standalone Android app, not a web page wrapped around a Termux server. The installed app owns its UI, local workspace, execution lifecycle, and embedded interpreter. Python runs on-device by default.

## Proposed layers

### 1. Android presentation
- Kotlin and Jetpack Compose
- Screens for workspace, editor, console, execution status, AI-assisted analysis, and settings
- ViewModels expose immutable UI state
- No interpreter or network work on the main thread

### 2. Application/domain layer
- Project and file operations
- Run request and execution-session models
- Output and error events
- Cancellation and timeout policy
- Runtime and AI-provider capability reporting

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

### 5. AI provider layer
- A provider-neutral interface for model capabilities such as chat, code review, data-analysis assistance, and structured responses
- Separate adapters for OpenAI, DeepSeek, and xAI/Grok where their official APIs support the required capability
- Provider selection, model selection, request status, usage/error reporting, and configurable request limits
- Network requests run separately from local Python execution; the app remains useful when no AI provider is configured
- Secrets stored using Android Keystore-backed secure storage where feasible; never commit credentials or place them in source control
- Explicit user consent before sending code, files, console output, or datasets to a remote provider
- Clear distinction between local execution and remote AI analysis

The AI layer must use official, documented authentication and API routes. A ChatGPT subscription or consumer account does not automatically grant OpenAI API access. Do not scrape consumer apps, reuse browser session cookies, or ask users to paste account passwords. Provider credentials are configured independently and can be revoked by the user.

## Runtime decision

Chaquopy 17.2.0 with Python 3.13 is the current proof-of-concept candidate in the Android scaffold. It remains a candidate until the build, runtime, output-capture, and device checks pass. Keep the runtime behind the adapter so it can be replaced if evidence requires it.

## Build and quality

- Gradle Wrapper is the canonical build entry point.
- GitHub Actions builds debug APKs and runs available automated tests.
- Unit tests cover domain logic and runtime-adapter contracts.
- Instrumentation tests cover Android integration.
- Release signing material and API credentials must never be committed.
- CI artifacts are evidence of a build, not proof of device compatibility.

## Initial package direction

Application ID: `com.pocketexecutionengine.app`
