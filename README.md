# Bedrock Studio

A mobile IDE for creating, editing, packaging, previewing, and versioning **Minecraft Bedrock Edition** add-ons on Android.

---

## Features
- **Project & File Manager**: Paired Behavior Pack (BP) + Resource Pack (RP) workspace, 5 starter templates (Blank, Custom Entity, Custom Item, Custom Block, Script API), auto-generated `manifest.json` UUIDs, hierarchical tree view, search/sort/filter, multi-select copy/move/delete with undo, pack structure auto-repair, one-tap Build & Install into Minecraft, and SAF / Google Drive workspace backup & restore.
- **Import / Export**: Zip-slip safe `.mcaddon`, `.mcpack`, `.zip`, and `.bbmodel` import with conflict resolution (`Overwrite` / `Keep Both` / `Skip`) and import report; pre-validated export with optional patch version bump.
- **Code IDE (Sora-Editor)**: Built on `io.github.rosemoe:editor-bom` (`sora-editor` + `sora-language-textmate`) wrapped cleanly inside Compose without hoarding full document strings in Compose state. Features TextMate grammars (JSON, JS/TS, custom Molang, `.mcfunction`, and `.lang`), bounded 5-tab LRU pool with dirty-tab spill recovery, streaming `InputStream`/`ContentIO` file opening with cancel + atomic temp-file save, sparse `LargeTextDocument` paged fallback for 50–200 MB+ files, automatic **Large File Mode** with "Enable full features" override, diagnostics gutter markers, font ligatures, pinch zoom, regex find/replace, snippets, UUID generator, and AI inline diff/edit actions.
- **3D Model Viewer (OpenGL ES 3.0) & Offline Blockbench**:
  - **Streaming Zero-DOM Parser**: `android.util.JsonReader` parses `minecraft:geometry` (1.12+, multi-geometry picker), legacy `1.8.0` `geometry.*`, and `.bbmodel` (`elements` + `outliner`) directly into compact primitive vertex/32-bit index buffers (`BakedModelMesh`) without retaining giant JSON ASTs, plus optional **Simplified View** above 15,000 cubes.
  - **Single-Draw-Call Batched ES 3.0 Renderer**: All cubes batch into a single `VAO`/`VBO`/`GL_UNSIGNED_INT` `EBO` with `GL_RGBA32F` bone-matrix texture + `texelFetch` GPU skinning (plus CPU fallback) and `MolangEvaluator` (`query.*`, `math.*`, `catmullrom` keyframes).
  - **Fixed Colours, UVs & Textures**: Exact Bedrock box-UV cross unwrapping & per-face UVs (`mirror`, `inflate`, `uv_size`, UV rotation), client entity & render-controller texture auto-pairing + device **Photo Picker** (`PickVisualMedia`), `inJustDecodeBounds` downsampling (>2048px), `GL_NEAREST` / `GL_CLAMP_TO_EDGE` with cutout alpha & double-sided toggle, hemispherical/directional lighting, 6 display modes (`Textured`, `Solid`, `Bones`, `UV Checker`, `Normals`, `Wireframe`), and automatic texture re-upload across EGL context recreation.
  - **Interactive Tools**: Inertial orbit/pan/zoom, Reset Camera, tap-to-pick bone highlight, bone visibility & solo toggles, JSON line jump, live pivot/origin/size JSON writeback, live FPS/memory stats HUD, screenshot & turntable GIF export, plus bundled offline Blockbench-compatible WebView studio.
- **Asset & Debugging Tools**: Multi-layer pixel PNG editor, `pack_icon.png` generator, `.lang` editor with missing-key detection, audio trimmer & `.ogg` exporter, visual recipe & loot table editors, entity AI behavior visualizer, and Minecraft version converter.
- **Version History, GitHub CI/CD & Provider-Agnostic AI**: Compressed snapshots, unified/side-by-side diffs, encrypted PAT / OAuth Device Flow, atomic commits, GitHub Actions APK builder, and multi-provider SSE AI agent with plan-first diff approval cards.

---

## Dependency & Asset Notes
- **Sora-Editor**: `io.github.rosemoe:editor-bom:0.24.4` (`editor`, `language-textmate`) with JDK 17 core library desugaring (`com.android.tools:desugar_jdk_libs:2.1.5`).
- **TextMate Grammars & Themes**: Bundled under `app/src/main/assets/textmate/` (`languages.json`, JSON, JavaScript/TypeScript, Molang, `.mcfunction`, `.lang`, and `obsidian-dark`, `amoled-dark`, `daylight` themes).
- **OpenGL ES 3.0**: Uses `android.opengl.GLES30` (`GLSurfaceView.setEGLContextClientVersion(3)`) compatible with Android API 26+.

---

## Setup & Building Locally

### Prerequisites
- JDK 17+ / JDK 21 (pinned in CI)
- Android SDK (API 36)

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

---

## Manual Verification Checklist
1. **Large Code Editor**:
   - Open a small `.json` / `.js` / `.mcfunction` / `.lang` file -> verify TextMate highlighting, line numbers, diagnostics markers, and undo/redo.
   - Open a 10 MB+ file -> verify streaming progress bar, automatic Large File Mode banner + "Enable full features" override, smooth scrolling, and atomic save.
   - Open 8+ tabs -> verify LRU eviction preserves dirty edits cleanly and memory stays flat.
2. **3D Model Viewer**:
   - Load a multi-bone entity `.geo.json` -> verify crisp pixel colors (no pitch-black faces), correct box/per-face UVs, lighting shading, and paired RP texture.
   - Switch between `Textured`, `Solid`, `Bones`, `UV Checker`, `Normals`, and `Wireframe` display modes + background presets.
   - Test Photo Picker (`Pick Texture`), bone hide/solo eye toggles, tap-on-model bone pick, Molang animation playback/scrub/loop, Reset Camera, and backgrounding/resuming the app to verify texture reload.
   - Open a complex/high-cube model or toggle Simplified View -> verify smooth 1-draw-call rendering and live Stats HUD (`fps`, `cubes`, `verts`, `dc`, `tex`, `MB`, `ms`).

---

## Adding AI Provider API Keys
1. Open the **AI** tab and tap the **Settings** gear icon.
2. Select a provider preset (**Google Gemini**, **OpenAI**, **Anthropic**, **OpenRouter**, or **Custom**), enter any model ID, and paste your API key.
3. Tap **Test** to verify connectivity and **Save**. Keys are stored exclusively in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM`) and are never logged or exported.

---

## Bundling Blockbench Offline
Bedrock Studio ships with an offline voxel modeling studio at `app/src/main/assets/blockbench/index.html` served securely via `WebViewAssetLoader` (all remote network access and `file://` URLs are disabled).  
To replace it with a custom build of Blockbench Web:
1. Build Blockbench for web (`npm run build`) and copy the static `dist/` contents into `app/src/main/assets/blockbench/`.
2. Include an adapter calling `window.BedrockBridge.getInitialModelJson()`, `saveBedrockGeometry(json)`, and `saveBbModel(json)`.

---

## Building APK with GitHub Actions
`.github/workflows/build.yml` runs unit tests and builds a debug APK artifact (`bedrock-studio-debug-apk`) on every push, pull request, or manual `workflow_dispatch` run, plus signed release APK + AAB builds on tags matching `v*`.
