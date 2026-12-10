# External independent review missions

These missions are intended for independent AI reviewers. Reviewers must inspect the attached source snapshot and the named files rather than assume access to the private GitHub repository.

## Shared project brief

Pocket Execution Engine (PEE) is a private, single-owner Android development tool. It should let ChatGPT-assisted development inspect/edit project files, run trusted Python tasks, run tests, build Android APKs through GitHub Actions, and return structured results. It is not a consumer chatbot.

Current implementation:
- Native Android app: Kotlin + Jetpack Compose.
- Embedded Python proof of concept: Chaquopy 17.2.0 / Python 3.13.
- App-private workspace with path-bounded file operations and a persistent Python namespace.
- GitHub Actions builds debug APKs and runs tests.
- A separate GitHub Actions PEE agent runner accepts a versioned JSON request, executes one Python script under `pee-scripts/`, and uploads structured output as an artifact.
- Direct custom MCP integration into the owner's current ChatGPT Free account is not available in the documented product surface. Do not propose scraping sessions or embedding the built-in Data Analysis runtime.
- The PEE agent runner is a remote GitHub-hosted execution path, not execution on the phone and not a direct ChatGPT internal tool.

Reviewers must distinguish proven behavior, source-level inference, and unverified assumptions. Do not claim code was run unless you actually ran it.

## Mission A: Deep technical architecture review

You are an independent senior Android/build-systems architect. Review the PEE architecture and propose the smallest reliable implementation path from the current state to a useful personal development tool.

Focus:
1. Android app architecture and workspace model.
2. Embedded Python runtime viability and lifecycle.
3. Kotlin source editing versus actual Kotlin/JVM execution.
4. Full Android Gradle build strategy using GitHub Actions.
5. Practical PEE-to-GitHub request/result loop.
6. What should remain local on Android versus run on GitHub.
7. Avoiding unnecessary infrastructure and abstractions.

Deliver:
- Top 10 technical risks ranked by severity and likelihood.
- Exact file/module changes recommended next.
- A staged implementation sequence with acceptance tests.
- Any architecture decisions you disagree with and why.
- A minimal end-to-end milestone achievable before adding more features.

Do not redesign this into a public multi-user product, generic cloud IDE, or second chatbot.

## Mission B: Security and execution-boundary audit

You are an independent application-security reviewer. Audit the PEE source, especially:
- `.github/scripts/pee_agent_runner.py`
- `.github/workflows/pee-agent.yml`
- `.github/workflows/android-ci.yml`
- `tests/test_pee_agent_runner.py`
- `app/src/main/python/pee_runtime.py`
- Android workspace and execution code.

Focus:
1. Path traversal, symlink escapes, malformed request JSON, oversized files/output.
2. Secrets and environment-variable exposure to executed Python.
3. GitHub Actions permissions, untrusted PR behavior, artifact integrity and provenance.
4. Whether arbitrary Python code can access repository files, network, runner filesystem, or credentials.
5. Android app process permissions and why workspace path validation is not an OS sandbox.
6. Credential storage and future GitHub OAuth requirements.

Deliver:
- Findings ranked Critical/High/Medium/Low with exact file/line references.
- Reproducible proof or a clear explanation of why a finding is theoretical.
- Minimal fixes for each actionable issue.
- Tests that should be added.
- Explicit statement of what is and is not sandboxed.

Do not recommend collecting passwords, browser cookies, or scraping sessions. Do not overstate protection from a hosted runner.

## Mission C: Independent QA and CI diagnosis

You are an independent Android/Gradle/CI engineer. Review the project source and workflow configuration for build correctness and a reliable APK delivery pipeline.

Focus:
1. Android Gradle Plugin, Gradle, JDK, Kotlin, Compose, Chaquopy, and Python version compatibility.
2. Whether the current GitHub Actions workflow can actually build the debug APK.
3. Why prior CI attempts were cancelled and how concurrency should be configured.
4. Whether Python tests and Android unit tests are actually discovered and run.
5. Artifact upload paths, build metadata, and exact commit/run provenance.
6. How PEE should trigger a build, poll status, retrieve logs, and download the correct APK.

Deliver:
- Compatibility matrix with official documentation links.
- Likely build blockers and exact corrections.
- A minimal workflow diff or YAML replacement.
- Acceptance criteria for a successful APK build.
- A checklist for testing the APK on a physical Android device.

Do not claim APK generation succeeded unless a successful run and artifact are visible.

## Review standard

Be critical and specific. Prefer a small number of high-value findings over generic best practices. State uncertainty. Do not invent repository files, test results, APIs, or product entitlements.
