# Bedrock Studio

A mobile IDE for creating, editing, packaging, previewing, and versioning **Minecraft Bedrock Edition** add-ons on Android.

---

## Features
- **Project, Bundle & Multi-Pack Manager**:
  - Paired Behavior Pack (BP) + Resource Pack (RP) workspace, 5 starter templates (Blank, Custom Entity, Custom Item, Custom Block, Script API), auto-generated `manifest.json` UUIDs, hierarchical tree view, search/sort/filter, multi-select copy/move/delete with undo, **Project Overview** modal, **Rename**, **Duplicate**, multi-project batch delete, and a **30-day Trash** bin (`files/trash/`) with 10-second Undo snackbar.
  - **Multi-Addon Archives, Bundles & Folder Import**: Recursive nested archive unpacking (preserving `models/*.geo.zip` files), zip-bomb/zip-slip guards, BOM/JSONC/trailing-comma tolerant manifest detection, BP/RP auto-pairing (UUID then name similarity) + manual re-pairing picker, duplicate UUID conflict prompt (`Keep both`, `Replace`, `Skip`), expandable **Bundle** project cards with independent child actions, and SAF folder import (`OpenDocumentTree`).
  - Dependency-aware impact confirmation before deleting or renaming referenced files.
  - One-tap Build & Install into Minecraft plus SAF / workspace backup bundles.
- **Project-Scoped Animations, Blending & Controllers**:
  - Strictly scoped per `projectId` in `AnimationRepository` with automatic cache invalidation on project changes and deletes.
  - Prioritizes client entity / attachable & `animation_controller` linked Resource Pack animations first, followed by RP animations matching model bones (`Not linked (matches N of M bones)`), while segregating Behavior Pack animations into a collapsed `"Behavior pack (server side)"` section.
  - Supports `hold_on_last_frame`, `override_previous_animation`, `step`/`linear`/`catmullrom`/`bezier` curves, `pre`/`post` keyframes, 1.8.0 formats, case-insensitive bone resolution, controller state switching, and 200ms crossfade blending.
  - Remembers last-opened model/animation/display state per `(projectId, modelPath)`.
- **Smart Import / Export & Version Validation**:
  - Zip-slip safe `.mcaddon`, `.mcpack`, `.zip`, `.bbmodel`, nested multi-pack archives, and folder tree import with 4-step live progress UI (`Unpacking` -> `Detecting packs` -> `Indexing` -> `Validating`).
  - **Zero False Version Warnings**: External version catalog (`assets/validation/minecraft_versions.json`) supporting `AUTO` (reads `min_engine_version` & `format_version`), `LATEST`, and `PINNED` modes without flagging custom Bedrock components/events.
  - **Import Report Dialog**: Unclipped multi-line title, BP/RP pack names & UUID health, content breakdown, severity filter chips, collapsible rule groups with per-rule Ignore, Copy report, & jump-to-file.
- **Runtime Freeze Diagnostics & Recovery** (`Settings` -> `Runtime Diagnostics`):
  - Main-thread stall watchdog (>200ms threshold + stack capture + probable cause classification), touch latency traces, heap/native/direct buffer sampling, OpenGL handle/WebView/Bitmap counters, active coroutine job tracking, and StrictMode debug checks.
  - Redacted diagnostics report copy & `.zip` problem bundle export (`diagnostics_report.txt` + redacted crash log), plus **Reset UI State** and **Restart Workers** recovery triggers.
- **Code IDE (Sora-Editor)**:
  - Built on `io.github.rosemoe:editor-bom` (`sora-editor` + `sora-language-textmate`) wrapped cleanly inside Compose without hoarding full document strings in Compose state.
  - TextMate grammars (JSON, JS/TS, custom Molang, `.mcfunction`, and `.lang`), bounded 5-tab LRU pool with dirty-tab spill recovery, streaming file opening, sparse `LargeTextDocument` paged fallback for large files, diagnostics gutter markers, regex find/replace, snippets, and AI inline diff/edit actions.
- **3D Model Viewer (OpenGL ES 3.0) & Offline Blockbench**:
  - Full `poly_mesh` + Cube rendering, dynamic bounding-sphere framing (0.2u props to 200+u titans), 3D bone locators, texture provenance chip, and offline Blockbench studio via `WebViewAssetLoader`.
- **Entity Preview, Molang AST Playground & Dependency Graph**:
  - Entity & attachable evaluator (`render_controllers`, `animation_controllers`, `scale`, `collision_box`), full recursive-descent Molang AST playground with waveform plotting & Molang Finder, and cached 19-node-type Dependency Graph (`insights`, PNG/SVG/Mermaid/JSON export).
- **Version History, GitHub CI/CD & Provider-Agnostic AI**:
  - Compressed snapshots, unified/side-by-side diffs, encrypted PAT / OAuth Device Flow, GitHub Actions APK builder, and multi-provider SSE AI agent with Keystore-encrypted keys.

---

## Automated JVM / Robolectric Checks
Automated unit & Robolectric suites verify non-GPU logic locally without an emulator (`gradle :app:testDebugUnitTest`):
- `BedrockStudioUnitTests` & `FileManagerUiTest`: Model geometry parsing, manifest UUID linting, zip-slip protection, snapshot diffing, and project CRUD/Search/Delete flows.
- `SoraEditorAcceptanceTest`: `LargeTextDocument` sparse paging, streaming open/save without OOM, undo/redo, JSON/Molang formatting, and TextMate syntax tokenization.
- `StudioUpgradeAcceptanceTest`: `poly_mesh` + `.geo.zip` parsing, 200-unit mesh bounds & camera distance math, `AUTO`/`LATEST`/`PINNED` version validation, Trash move/restore/expiry, Molang AST evaluation, and Dependency Graph indexing/export.
- `StudioV4UpgradeTest`: Runtime diagnostics stall capture, secret redaction & zip export, strict per-project animation scoping & BP segregation, curve/blending math, Room `MIGRATION_2_3` v2->v3 schema upgrade, multi-pack nested archive classification & bundle child isolation, zip-bomb rejection, and scripted multi-cycle soak stress test.

## Manual On-Device Verification Checklist (Requires Physical Device / Emulator GPU)
The following hardware/UI behaviors require manual testing on an Android device or emulator:
1. **3D OpenGL ES 3.0 Rendering & Gestures**:
   - Load pure `poly_mesh` and `200`-unit models in **Models -> Viewer**: confirm real GPU frames render smoothly at 60fps, pinch/orbit/pan responsiveness feels natural, and textures/alpha-cutout/wireframe display modes switch without artifacts.
   - Switch between animation controller states (`idle`, `walk`, `attack`) and verify smooth crossfade visual blending and per-`(projectId, modelPath)` persistence across app restarts.
2. **SAF Folder Import & Archive Preview UI**:
   - Tap the **Import Folder** button in Projects top bar -> pick a multi-pack add-on directory via Android's `OpenDocumentTree` picker -> toggle checkboxes/RP pairing/bundle grouping inside `ArchiveContentsDialog` -> verify expandable Bundle card + independent child deletion/selection.
3. **Runtime Diagnostics & Freeze Recovery**:
   - Open **Settings -> Runtime Diagnostics** -> verify live memory, GL handles, recomposition metrics, Copy redacted report, Share `.zip` diagnostics bundle, and **Reset UI State** / **Restart Workers** buttons.
4. **Launch in Minecraft Intent & Blockbench WebView**:
   - Tap **Run in MC** (`FileProvider` `.mcaddon` intent) and switch to **Models -> Blockbench** to verify offline Chromium `WebViewAssetLoader` model edit/save round-trip.

---

## Setup & Building Locally

### Prerequisites
- JDK 21
- Android SDK (API 36)

```bash
gradle :app:testDebugUnitTest
gradle assembleDebug
```

---

## Bundling Blockbench Offline
Bedrock Studio ships with an offline voxel modeling studio at `app/src/main/assets/blockbench/index.html` served securely via `WebViewAssetLoader` (all remote network access and `file://` URLs are disabled).

---

## Building APK with GitHub Actions
`.github/workflows/build.yml` runs unit tests (`testDebugUnitTest`) and builds a debug APK artifact (`bedrock-studio-debug-apk`) on every push, pull request, or manual `workflow_dispatch` run, plus signed release APK + AAB builds on tags matching `v*`.
