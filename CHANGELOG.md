# Changelog

All notable changes to **Bedrock Studio** are documented in this file.

## [4.0.0] - 2026-12-06
### Added
- **Project-Scoped Animations & Blending (`AnimationRepository`)**:
  - Strict `projectId` scoping with automatic cache invalidation on project file mutations, imports, deletes, and trash restores.
  - Prioritizes entity/attachable & animation-controller linked Resource Pack animations, falls back to RP animations matching model bones (`Not linked (matches N of M bones)`), and segregates Behavior Pack animations into a collapsed `"Behavior pack (server side)"` section.
  - Added support for `hold_on_last_frame`, `override_previous_animation`, `step`/`linear`/`catmullrom`/`bezier` curves, `pre`/`post` keyframes, 1.8.0 formats, case-insensitive bone resolution, animation controller state switching, 200ms crossfade blending, and per-`(projectId, modelPath)` persistence.
- **Multi-Addon Archives, Bundles & SAF Folder Import**:
  - Recursive nested archive unpacking (`maxDepth = 4`) with zip-slip/zip-bomb entry/byte/ratio guards while preserving `models/*.geo.zip` model files intact.
  - Tolerant BOM/comment/trailing-comma `manifest.json` parser classifying `Behavior`, `Resource`, `Skin Pack`, `World Template`, and `Script API` packs.
  - Auto BP-RP pairing (UUID dependency then name similarity), manual RP pairing picker, duplicate UUID conflict prompt (`Keep both (new UUIDs)`, `Replace existing`, `Skip`), and pre-import `ArchiveContentsDialog`.
  - Added SAF workspace folder import (`OpenDocumentTree`), Room v2 -> v3 `MIGRATION_2_3` (`bundleId`, `bundleName`), and expandable Bundle selector cards in `ProjectsScreen` with independent child actions.
- **Runtime Freeze Diagnostics & Recovery (`StudioDiagnostics`)**:
  - Watchdog thread (>200ms main-thread stall stack capture & cause classifier), touch dispatch latency traces, heap/native/direct buffer history, GL handle/WebView/Bitmap counters, active job registry, StrictMode debug support, redacted report copy/zip export, and **Reset UI State** / **Restart Workers** recovery triggers.
- **UI Polish & Automated Soak Verification**:
  - Added `imePadding()`, `navigationBarsPadding()`, scrollable dialog bodies, and `"Copy details"` buttons on validation/problems/Git failure error cards.
  - Added `StudioV4UpgradeTest` covering diagnostics, scoped animations, blending, multi-pack bundles, `MIGRATION_2_3`, and a 60-cycle soak test.

### Fixed
- Eliminated main-thread project storage calculation (`calculateStorageBytes`) and Git config/diff disk walks by offloading them asynchronously to `Dispatchers.IO`.
- Removed 60fps `ModelsUiState` full-copy animation recomposition churn via direct renderer time updates + throttled playback slider emission (~15fps).
- Fixed runaway overlapping file-load, intelligence, search, project scan, and Git jobs via explicit job cancellation, `StudioDiagnostics` tracking, and `try/finally` busy-flag cleanup guards across `ProjectsViewModel`, `ModelsViewModel`, `EditorViewModel`, `AiViewModel`, and `GitViewModel`.
- Fixed stray Behavior Pack and cross-project animation leakage in the Models animation picker.
