# Roadmap

## Phase 0: Foundation
- [x] Create private repository
- [x] Establish product boundary and initial architecture
- [x] Select an embedded Python proof-of-concept candidate
- [x] Create the first native Android scaffold and CI workflow
- [ ] Pass CI build and automated tests

## Phase 1: Prove local Python execution
- [ ] Build and install the app
- [ ] Initialize embedded Python reliably
- [ ] Execute basic scripts and expressions
- [ ] Capture stdout and stderr separately
- [ ] Display syntax and runtime errors clearly
- [ ] Verify persistent interpreter behavior across runs
- [ ] Verify app backgrounding, foregrounding, and process recreation
- [ ] Record tested Android versions and ABIs

## Phase 2: Core Python workspace
- [ ] Create, open, rename, and delete projects
- [ ] File browser with folders and common file operations
- [ ] Editor with line numbers, indentation, and basic syntax highlighting
- [ ] Run controls and explicit execution states
- [ ] Console with stdout/stderr distinction and clear/copy actions
- [ ] Save and restore editor contents
- [ ] Import/export through Android document picker

## Phase 3: Runtime capabilities
- [ ] Working-directory and relative-file support
- [ ] Multi-file Python projects and imports
- [ ] Interactive input (stdin) bridge
- [ ] Safe execution interruption and timeout behavior
- [ ] Dependency/package installation strategy
- [ ] Common Python standard-library compatibility checks
- [ ] Optional data-analysis library compatibility assessment

## Phase 4: Product quality
- [ ] Runtime, storage, and editor tests
- [ ] Error reporting and crash recovery
- [ ] Performance, memory, startup-time, and APK-size review
- [ ] Accessibility and Persian/English localization
- [ ] UI polish and responsive layouts
- [ ] Privacy and security review

## Phase 5: Release preparation
- [ ] Device compatibility matrix
- [ ] Release build and signing procedure
- [ ] Reproducible release workflow
- [ ] APK and source archive publication

## Milestone rule

A task is complete only when its code is committed and relevant checks have passed. Features requiring physical-device validation remain explicitly unverified until tested on hardware. External coding assistants are development aids only; the app must run locally without them.
