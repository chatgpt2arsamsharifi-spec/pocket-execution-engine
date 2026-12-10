# Roadmap

## Phase 0: Foundation
- [x] Create private repository
- [x] Establish product boundary and initial architecture
- [x] Select an embedded Python proof-of-concept candidate
- [x] Create the first native Android scaffold and CI workflow
- [ ] Pass the first CI build and automated tests

## Phase 1: Runtime proof of concept
- [ ] Launch the app on Android
- [ ] Initialize embedded Python
- [ ] Execute a simple script
- [ ] Capture stdout and stderr
- [ ] Surface syntax/runtime errors
- [ ] Verify execution isolation, cancellation, and app lifecycle behavior
- [ ] Record tested Android versions and ABIs

## Phase 2: Usable local execution environment
- [ ] Workspace and project creation
- [ ] File browser and editor improvements
- [ ] Run controls and execution-state handling
- [ ] Console with clear output states
- [ ] Import/export through Android document picker
- [ ] Reliable persistence of projects and editor state

## Phase 3: AI-assisted analysis
- [ ] Define provider-neutral AI interface and capability model
- [ ] Add secure provider configuration and credential handling
- [ ] Integrate official OpenAI API
- [ ] Integrate official DeepSeek API
- [ ] Integrate official xAI/Grok API
- [ ] Add model selection, request status, error handling, and usage visibility
- [ ] Add user-controlled sharing of code, files, console output, and datasets
- [ ] Add analysis workflows for Python code and tabular data
- [ ] Keep local execution fully usable when remote providers are unavailable

## Phase 4: Reliability and developer experience
- [ ] Runtime, storage, and provider contract tests
- [ ] Error reporting and crash handling
- [ ] Dependency/package strategy
- [ ] Performance, network, and app-size review
- [ ] Accessibility and localization
- [ ] Privacy and security review

## Phase 5: Release preparation
- [ ] Device compatibility matrix
- [ ] Release build and signing procedure
- [ ] Reproducible release workflow
- [ ] APK and source archive publication

## Milestone rule

A task is complete only when its code is committed and the relevant checks have passed. Features that require physical-device validation remain explicitly marked as unverified until tested on hardware. Remote AI analysis must never be presented as local Python execution, and no user data is sent to a provider without a clear user action.
