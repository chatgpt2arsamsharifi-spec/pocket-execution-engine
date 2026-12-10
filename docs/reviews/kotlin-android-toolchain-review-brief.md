# External engineering review brief: Kotlin and Android toolchain

Purpose: independently investigate how PEE can support Kotlin and Android application builds while keeping the Android phone as the primary user-facing environment.

Do not modify the repository. Return a technical report with official documentation links, compatibility constraints, estimated APK/app-size impact, RAM/storage needs, licensing considerations, and a minimal proof-of-concept plan. Clearly distinguish verified facts from assumptions.

## Mission A: Kotlin snippet execution on Android

Investigate whether a Kotlin compiler and execution runtime can realistically run inside a native Android application process.

Answer:
- Can Kotlin/JVM compiler components run on Android ART without a full desktop/server JVM?
- Are there Android API incompatibilities or missing JDK modules?
- Can compiled JVM bytecode be converted to DEX and loaded safely, and what are the practical limits?
- Is Kotlin scripting a viable embedded route, given that scripts compile under the hood?
- Compare alternatives: Kotlin scripting, embedded compiler, Kotlin/Native-based helper, and remote compiler.
- Propose the smallest reproducible proof of concept and exact acceptance tests.

## Mission B: Full Android Gradle builds

Investigate whether complete Android Gradle builds can run on a current Android phone without Termux.

Answer:
- Can a compatible JDK, Gradle, Android Gradle Plugin, Android SDK command-line tools, build-tools, and platform packages be installed and executed inside an app-private environment?
- Which components fail or require unavailable host facilities?
- What are realistic storage, memory, CPU, and thermal constraints?
- Can Gradle Wrapper projects be built reliably on-device?
- Compare on-device build, self-hosted remote worker, and GitHub Actions/CI fallback.
- Recommend one primary architecture and one fallback, with a minimal proof of concept.

## Mission C: Independent architecture review

Review ADR 0004 and the current PEE architecture. Identify any incorrect assumptions, missing security boundaries, licensing issues, or major compatibility risks. Pay particular attention to the difference between Kotlin source editing, Kotlin/JVM execution, Android Gradle builds, APK installation, and device launch.

## Required report format

1. Executive recommendation.
2. Feasibility matrix with each capability marked proven, plausible, uncertain, or impractical.
3. Official sources and exact version constraints.
4. Smallest proof-of-concept steps.
5. Risks and mitigations.
6. A recommendation that does not assume the user will manually shuttle files or logs.

Do not recommend collecting account passwords, scraping browser sessions, weakening Android app sandboxing, or claiming unsupported execution paths work.