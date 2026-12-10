# ADR 0005: PEE as a ChatGPT-callable execution tool

- Status: Accepted with an account-availability gate
- Date: 2026-12-10

## Context

The required experience is not a second chatbot. ChatGPT should be able to call typed PEE tools, receive real execution results, inspect files, make changes, and continue iterating. The user compares this to ChatGPT's built-in data-analysis execution tool.

The built-in data-analysis runtime is an OpenAI-managed capability. An Android application cannot attach its local Python process to that internal runtime or make itself a first-party tool merely by being installed.

## Decision

Keep three layers separate:

1. **PEE local runtime:** Android app, project workspace, Python execution, file operations, and eventually local project diagnostics.
2. **Build worker:** GitHub Actions for Gradle/Android SDK builds, tests, APK artifacts, and build logs.
3. **ChatGPT tool transport:** a remote MCP server or another officially supported tool integration, only when the user's ChatGPT account and client surface can connect to it.

Do not build an always-on cloud relay or tunnel as a prerequisite until the user's account can actually connect custom tools. That would add infrastructure, credentials, hosting, and operational work without delivering a usable ChatGPT tool on the current Free account.

## Current account limitation

OpenAI's current ChatGPT pricing information lists Developer Mode as unavailable on Free. Current custom MCP connection documentation describes custom MCP server connections for Business and Enterprise/Edu workspaces. Therefore, a direct custom PEE tool in the user's current Free ChatGPT account is not an available integration path today.

This is an external product limitation, not a PEE implementation failure. Re-check official availability before implementing the final ChatGPT transport. Do not promise that PEE can appear beside built-in Data Analysis on Free.

## Immediate practical route

Use GitHub Actions as a remote execution worker:

- PEE will eventually authenticate to GitHub through an official user-authorized flow.
- A selected project repository/branch becomes the source of truth for a build.
- PEE syncs approved workspace changes to the branch.
- A push or explicit workflow dispatch starts the build.
- GitHub Actions runs a fixed allowlist of build/test operations.
- PEE polls the workflow run, retrieves status and bounded logs, and downloads APK/report artifacts.
- The assistant can already work with the connected GitHub integration in this development workflow, but this does not make the Android app itself a callable ChatGPT tool.

The build worker must never execute arbitrary user-supplied shell strings. Workflow operations remain a fixed enum. Release signing is a separate later feature and must not be added to debug-build credentials.

## Security and consent

- GitHub authorization is separate from ChatGPT authorization.
- Never ask for a GitHub password or scrape browser sessions.
- Store OAuth credentials using Android Keystore-backed encryption.
- Limit repository access to explicitly selected repositories where possible.
- Show the target repository, branch, commit, and operation before a remote build.
- Do not upload workspace contents without an explicit user action or configured project sync.
- Do not expose arbitrary shell, unrestricted Gradle task strings, or general device access as model tools.
- Keep artifact downloads tied to the exact workflow run and commit that produced them.

## Acceptance criteria

- A real Android device can authorize the intended GitHub account.
- PEE can select a repository and branch.
- A known project commit triggers the expected workflow.
- PEE can observe queued, running, success, and failure states.
- PEE can retrieve logs and download the exact APK artifact.
- A ChatGPT-callable MCP transport is tested only on an account/surface that officially supports it.
- Until those checks pass, the feature is described as planned or partially implemented, never as a working end-to-end agent loop.

## References

- OpenAI ChatGPT pricing: https://chatgpt.com/pricing/
- OpenAI custom MCP server connections: https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt
- OpenAI MCP server guide: https://developers.openai.com/api/docs/guides/tools-connectors-mcp
