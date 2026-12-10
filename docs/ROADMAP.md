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

## Phase 3: Make the local environment an AI tool
- [ ] Define a narrow local tool contract and strict argument schemas
- [ ] Implement local tools for listing, reading, and writing workspace files
- [ ] Implement a local Python execution tool and structured result format
- [ ] Add the OpenAI Responses API client and conversation handling
- [ ] Implement the complete function-call / local-execution / tool-result loop
- [ ] Support sequential tool calls, errors, timeouts, and output truncation
- [ ] Add user-visible tool activity and confirmation for destructive actions
- [ ] Design safe API credential configuration; never embed shared secrets in the APK
- [ ] Verify the model can complete a multi-step task using only local tools
- [ ] Keep the Python environment fully usable without an AI connection

## Phase 4: Runtime capabilities and quality
- [ ] Working-directory and relative-file support
- [ ] Multi-file Python projects and imports
- [ ] Interactive input (stdin) bridge
- [ ] Safe execution interruption and timeout behavior
- [ ] Dependency/package installation strategy
- [ ] Common Python standard-library compatibility checks
- [ ] Optional data-analysis library compatibility assessment
- [ ] Runtime, storage, editor, and tool-contract tests
- [ ] Error reporting, crash recovery, performance, memory, and startup review
- [ ] Accessibility, Persian/English localization, and UI polish

## Phase 5: Additional providers and release preparation
- [ ] Evaluate DeepSeek and xAI/Grok tool-calling adapters
- [ ] Device compatibility matrix
- [ ] Release build and signing procedure
- [ ] Reproducible release workflow
- [ ] APK and source archive publication

## Milestone rule

A task is complete only when its code is committed and relevant checks have passed. Features requiring physical-device validation remain explicitly unverified until tested on hardware. The AI model requests operations; the Android app executes them locally under the app's tool and permission policies.
