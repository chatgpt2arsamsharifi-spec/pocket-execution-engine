# Roadmap

## Phase 0: Foundation
- [x] Create private repository
- [x] Establish product boundary and initial architecture
- [ ] Validate Python embedding candidates
- [ ] Select Android SDK, Gradle, and runtime versions
- [ ] Create minimal Android project and CI build

## Phase 1: Runtime proof of concept
- [ ] Launch the app on Android
- [ ] Initialize embedded Python
- [ ] Execute a simple script
- [ ] Capture stdout and stderr
- [ ] Surface syntax/runtime errors
- [ ] Verify cancellation and app lifecycle behavior
- [ ] Record tested Android versions and ABIs

## Phase 2: Usable execution environment
- [ ] Workspace and project creation
- [ ] File browser
- [ ] Code editor
- [ ] Run/stop controls
- [ ] Console with clear output states
- [ ] Import/export through Android document picker

## Phase 3: Reliability and developer experience
- [ ] Runtime and storage tests
- [ ] Error reporting and crash handling
- [ ] Dependency/package strategy
- [ ] Performance and app-size review
- [ ] Accessibility and localization

## Phase 4: Release preparation
- [ ] Device compatibility matrix
- [ ] Release build and signing procedure
- [ ] Security and privacy review
- [ ] Reproducible release workflow
- [ ] APK and source archive publication

## Milestone rule

A task is complete only when its code is committed and the relevant checks have passed. Features that require physical-device validation remain explicitly marked as unverified until tested on hardware.
