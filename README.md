# Bedrock Studio

A mobile IDE for creating, editing, packaging, previewing, and versioning **Minecraft Bedrock Edition** add-ons on Android.

---

## Features
- **Project & File Manager**:
  - Paired Behavior Pack (BP) + Resource Pack (RP) workspace, 5 starter templates (Blank, Custom Entity, Custom Item, Custom Block, Script API), auto-generated `manifest.json` UUIDs, hierarchical tree view, search/sort/filter, multi-select copy/move/delete with undo, **Project Overview** modal, **Rename**, **Duplicate**, multi-project batch delete, and a **30-day Trash** bin (`files/trash/`) with 10-second Undo snackbar.
  - Dependency-aware impact confirmation before deleting or renaming referenced files.
  - One-tap Build & Install into Minecraft plus SAF / workspace backup bundles.
- **Smart Import / Export & Version Validation**:
  - Zip-slip safe `.mcaddon`, `.mcpack`, `.zip`, `.bbmodel`, and nested `.geo.zip` import with 4-step live progress UI (`Unpacking` -> `Detecting packs` -> `Indexing` -> `Validating`).
  - **Zero False Version Warnings**: External version catalog (`assets/validation/minecraft_versions.json`) supporting `AUTO` (reads `min_engine_version` & `format_version`), `LATEST`, and `PINNED` modes without flagging custom Bedrock components/events.
  - **Redesigned Import Report Dialog**: Unclipped multi-line title, BP/RP pack names & UUID health, content breakdown, severity filter chips, collapsible rule groups with per-rule Ignore & jump-to-file, plus auto-skip with concise Snackbar confirmation when an archive imports cleanly.
- **Code IDE (Sora-Editor)**:
  - Built on `io.github.rosemoe:editor-bom` (`sora-editor` + `sora-language-textmate`) wrapped cleanly inside Compose without hoarding full document strings in Compose state.
  - TextMate grammars (JSON, JS/TS, custom Molang, `.mcfunction`, and `.lang`), bounded 5-tab LRU pool with dirty-tab spill recovery, streaming file opening, sparse `LargeTextDocument` paged fallback for 50–200 MB+ files, diagnostics gutter markers, regex find/replace, snippets, and AI inline diff/edit actions.
- **3D Model Viewer (OpenGL ES 3.0) & Offline Blockbench**:
  - **Full `poly_mesh` + Cube Rendering**: Triangulates quads & n-gons (`positions`, `normals`, `uvs`, `polys`), handles normalized and pixel UVs, mixes cubes + `poly_mesh` inside the same bone/model, and extracts `.geo.zip` archives cleanly.
  - **Dynamic Bounding-Sphere Framing**: Automatically fits tiny props (`0.2` units) and colossal titans (`200+` units) with adaptive camera distance, near/far planes, zoom bounds, and adaptive ground grid.
  - **Clean Viewport UX**: Bottom-Start Stats HUD separated from Top-End toolbar, 1 searchable Model Picker + 1 searchable Animation Picker, consolidated Display Mode dropdown & `More Tools` menu, 3D Bone Locator markers + dismissible pill, Texture Provenance chip (`client_entity`, `render_controller`, `stem`, `manual`), and bundled offline Blockbench studio via `WebViewAssetLoader`.
- **Entity & Attachables Preview** (`Models` -> `Entity`):
  - Evaluates RP `client_entity`, `attachables`, `render_controllers` (including Molang conditions, array lookups, `part_visibility`), `animation_controllers` state machines, `materials`, linked BP `minecraft:scale` & `minecraft:collision_box`, per-bone "driven by" badges, missing-link `"Fix link"` stub creator, and synced `v.*`/`q.*` sliders.
- **Molang AST Evaluator & Playground** (`Models` -> `Molang`):
  - Full recursive-descent Lexer + AST Parser + Evaluator (`'string'` literals, arrays `[a,b]`, structs `v.a.b`, `??`, `?:`, `->`, `;`, `loop`, `for_each`, `break`/`continue`/`return`, degree `math.*`, character-accurate error offsets).
  - Live waveform `Canvas` plot (`0s..4s`), presets, Bedrock reference, **Molang Finder** (`file:line` jump), and AI `Explain`/`Fix`/`Write` actions.
- **Dependency Graph** (`Models` -> `Graph` + Command Palette):
  - Incremental cached indexer for 19 Bedrock asset node types + edges, off-main-thread clustered layout, pan/zoom `Canvas` with LOD labels, filter chips, node inspection & Isolate mode, Insights (`Broken`, `Orphans`, `Duplicates`, `Cycles`), PNG/SVG/Mermaid/JSON export, and compact Graph Summary injection into AI agent context.
- **Version History, GitHub CI/CD & Provider-Agnostic AI**:
  - Compressed snapshots, unified/side-by-side diffs, encrypted PAT / OAuth Device Flow, GitHub Actions APK builder, and multi-provider SSE AI agent with Keystore-encrypted keys.

---

## Manual Verification Checklist
1. **Model Viewer (`poly_mesh`, Colossal Titans & Clean Controls)**:
   - Open a pure `poly_mesh` model (0 cubes) -> verify triangles, UVs, and skinning render smoothly and `Stats HUD` displays `c / p / tri` without overlapping toolbar icons.
   - Open a `200`-unit model (`Pure Titans` scale) -> verify auto-framing places the whole entity cleanly in view and grid scales smoothly without clipping.
   - Tap the locator pill -> toggle 3D bone locators on/off or dismiss the pill cleanly.
2. **Import & False Version Warnings**:
   - Import a modern add-on (`min_engine_version` `1.26.60`, `format_version` `1.21.90`) under default `AUTO` validation mode -> verify 0 false version warnings and auto-skip dialog when clean.
   - Switch target to `PINNED` (`1.21.0`) from the clickable top-bar badge -> verify version notices appear as `INFO` (not `WARNING`), collapsible by `ruleCode` inside `ImportReportDialog`.
3. **Project Removal, Undo & 30-Day Trash**:
   - Tap `X` on a project chip -> test `"Remove from list only"`, `"Export backup then delete"`, and `"Delete project and files"`.
   - Tap **Undo** on the 10s snackbar or open **Settings -> Storage, 30-Day Trash & Backup** to restore or permanently purge.
4. **Entity Preview, Molang Playground & Dependency Graph**:
   - Switch `Models` segmented control between `Viewer`, `Entity`, `Molang`, and `Graph`:
     - Verify Entity renders with scale/hitbox readout, controller state chips, and live `v.*`/`q.*` sliders.
     - Test a complex Molang expression (`loop`, `??`, `for_each`), verify waveform curve + **Molang Finder** line jump.
     - Pan/zoom **Dependency Graph**, inspect **Insights** (`Broken`, `Orphans`, `Duplicates`, `Cycles`), and export SVG/JSON/Mermaid/PNG.

---

## Setup & Building Locally

### Prerequisites
- JDK 21
- Android SDK (API 36)

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

---

## Bundling Blockbench Offline
Bedrock Studio ships with an offline voxel modeling studio at `app/src/main/assets/blockbench/index.html` served securely via `WebViewAssetLoader` (all remote network access and `file://` URLs are disabled).

---

## Building APK with GitHub Actions
`.github/workflows/build.yml` runs unit tests (`testDebugUnitTest`) and builds a debug APK artifact (`bedrock-studio-debug-apk`) on every push, pull request, or manual `workflow_dispatch` run, plus signed release APK + AAB builds on tags matching `v*`.
