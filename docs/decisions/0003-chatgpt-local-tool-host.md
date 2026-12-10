# ADR 0003: ChatGPT account connection and local tool host

- Status: Accepted as the intended direction; account entitlement remains an explicit feasibility gate.
- Date: 2026-12-10

## Context

PEE exists to support one owner's software-development workflow. It is not a public product. The required experience is for the ChatGPT assistant to inspect and modify a local project, execute code/tests on the Android device, receive real results, and iterate with minimal manual user involvement.

The user wants to connect their own ChatGPT account. API keys, shared credentials, other model providers, multi-user account support, password collection, and browser-session extraction are out of scope.

## Decision

Investigate the official Sign in with ChatGPT open-source OAuth flow and its direct Responses API authorization scopes as the only intended model connection.

The Android app remains the local tool host. The model requests typed operations; PEE validates and executes them locally. Model inference remains remote and runs in a separate model session, not inside the current ChatGPT conversation.

## Free-plan feasibility gate

OpenAI's current public documentation says eligible Plus and Pro users can use their ChatGPT plan for inference in participating apps. It also says ChatGPT plan usage is available to all open-source partners and selected private clients. The user's current account is Free, and public documentation does not establish that Free accounts receive the required inference entitlement.

Therefore:
1. Implement or prototype the OAuth flow only far enough to test actual account authorization and granted scopes.
2. Require the `chatgpt.tokens.use.direct` scope before attempting plan-based Responses API requests.
3. Treat identity sign-in without that scope as sign-in only, not model access.
4. If the Free account is not eligible, mark the ChatGPT bridge blocked. Do not substitute API-key billing, another provider, or any undocumented authentication method without an explicit new decision.

## Security requirements

- Use the system browser and PKCE.
- Bind every authorization attempt to a fresh state, nonce, and PKCE verifier.
- Use the exact loopback callback URI for authorization and code exchange.
- Validate ID-token signature, issuer, audience, expiry, nonce, and account identity.
- Persist only the issued client ID and validated credentials.
- Protect stored tokens with app-private storage and Android Keystore-backed encryption.
- Handle refresh-token rotation atomically.
- Never collect ChatGPT passwords, read browser cookies, scrape sessions, or log credentials.

## Initial tool boundary

The first local tools should be limited to:
- list workspace files
- read a bounded workspace file
- write a workspace file
- run Python in the selected workspace
- retrieve execution results

All paths must be normalized and confined to the selected workspace. Destructive operations require confirmation. Arbitrary device shell access is not part of the initial bridge.

## Consequences

- The app remains useful as a local Python environment even if model authorization is unavailable.
- The initial architecture is single-account and ChatGPT-only.
- The current ChatGPT conversation is not automatically shared with the separate Responses API session.
- The model bridge is not considered complete until an eligible account completes a real multi-step tool-call cycle against the local workspace.

## References

- OpenAI, Sign in with ChatGPT Quickstart: https://developers.openai.com/siwc/quickstart
- OpenAI, Open-source registration and sign-in: https://developers.openai.com/siwc/token-sharing-open-source/sign-in
