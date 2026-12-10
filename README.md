# Pocket Execution Engine

Pocket Execution Engine (PEE) is an internal Android development tool for the owner’s software-development workflow. It is not being built as a public product or a general-purpose AI app.

Its job is to give the ChatGPT assistant a reliable local execution environment so development work is not bottlenecked by the assistant's limited file, runtime, and analysis tools.

## Intended workflow

The ChatGPT model plans and edits the project. PEE runs on the Android device and exposes a narrow set of local tools so the model can:

- Inspect the selected project and its files.
- Create, read, and update source files.
- Run Python code and project checks locally.
- Receive structured stdout, stderr, errors, and execution status.
- Continue iterating based on actual execution results.

The user should not need to manually shuttle files and console output between the assistant and PEE during normal work. Human approval remains available for sensitive or destructive operations.

## Architecture boundary

- Native Android app built with Kotlin and Jetpack Compose.
- Embedded Python runtime, with no Termux dependency.
- First-class Kotlin/Android development target: Kotlin source, Kotlin scripts, Gradle Kotlin DSL, and Android project workspaces.
- Kotlin compilation and full Android Gradle builds are separate toolchain capabilities under active feasibility work; source editing does not imply code execution or APK build support.
- App-private workspace with explicit import/export through Android's document picker.
- A local tool host that validates model-requested operations and executes them on-device.
- ChatGPT is the only intended model provider for the initial implementation.
- The intended account connection is the user's own ChatGPT account, not API keys, shared credentials, other users' accounts, or other model providers.

## Execution and build strategy

- GitHub Actions is the selected remote worker for Android Gradle builds and APK artifacts; the phone does not need a full Android SDK installation.
- The current workflow supports fixed operations: `build_apk`, `run_tests`, and `build_and_test`.
- PEE-to-GitHub repository sync, workflow dispatch/polling, and APK retrieval are not yet implemented in the Android app.
- Directly exposing PEE as a ChatGPT-callable tool requires an officially supported custom-tool/MCP connection. The current Free account does not expose Developer Mode for custom MCP connections, so this is an account-level gate, not a feature we should fake.

## ChatGPT connection feasibility

Investigate the official Sign in with ChatGPT open-source flow and its Responses API scopes. Do not assume that a ChatGPT Free account can use included-plan inference: OpenAI's current documentation explicitly names eligible Plus and Pro users for ChatGPT-plan usage. The Free account must be tested for actual granted scopes and entitlement before this path is considered viable.

If the user's account is not eligible, keep local Python functionality usable and report the blocker. Do not silently switch to API-key billing, another provider, browser-session extraction, or password collection.

The OAuth flow must use PKCE, validate state/nonce and ID-token claims, verify the granted inference scope, and store rotating credentials securely with Android Keystore-backed protection. The app must never request or store the user's ChatGPT password or browser cookies.

## Current status

**Phase:** native Android foundation and embedded-runtime proof of concept.

The current scaffold uses Kotlin, Jetpack Compose, and Chaquopy 17.2.0 with Python 3.13 as a candidate. CI must pass and the app still needs real-device validation before the runtime is accepted.

## Project documents

- [Architecture](docs/ARCHITECTURE.md)
- [Roadmap](docs/ROADMAP.md)
- [ADR 0001: Embedded Python runtime](docs/decisions/0001-embedded-python-runtime.md)
- [ADR 0002: First Android slice](docs/decisions/0002-first-android-slice.md)
- [ADR 0003: ChatGPT account connection and local tool host](docs/decisions/0003-chatgpt-local-tool-host.md)
- [ADR 0004: Kotlin and Android build toolchain](docs/decisions/0004-kotlin-android-toolchain.md)
- [ADR 0005: ChatGPT-callable PEE tool](docs/decisions/0005-chatgpt-callable-pee-tool.md)
- [Kotlin toolchain independent review brief](docs/reviews/kotlin-android-toolchain-review-brief.md)

## Principles

1. PEE exists to help the assistant develop software, not to become a public product.
2. Python execution and project file operations happen locally on the device.
3. Model inference and local execution are separate; the model requests tools and PEE executes them.
4. Only the user's own ChatGPT account is in scope for the first connection.
5. No API key, account password, browser cookie, or shared secret is collected or embedded.
6. The workspace is scoped and tool requests are validated.
7. Do not claim a feature works until its relevant automated and device tests pass.
