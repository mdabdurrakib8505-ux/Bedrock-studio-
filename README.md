# Bedrock Studio

A mobile IDE for creating, editing, packaging, previewing, and versioning **Minecraft Bedrock Edition** add-ons on Android.

---

## Features
- **Project & File Manager**: Paired Behavior Pack (BP) + Resource Pack (RP) workspace, 5 starter templates (Blank, Custom Entity, Custom Item, Custom Block, Script API), auto-generated `manifest.json` UUIDs, hierarchical tree view, search/sort/filter, multi-select copy/move/delete with undo, pack structure auto-repair, one-tap Build & Install into Minecraft, and SAF / Google Drive workspace backup & restore.
- **Import / Export**: Zip-slip safe `.mcaddon`, `.mcpack`, `.zip`, and `.bbmodel` import with conflict resolution (`Overwrite` / `Keep Both` / `Skip`) and import report; pre-validated export with optional patch version bump.
- **Code IDE**: Multi-tab & tablet split view, syntax highlighting (JSON, JS/TS, Molang, `.mcfunction`, `.lang`), line numbers, code folding, undo/redo, regex find/replace & project-wide search/replace, autocomplete, live JSON validation with quick fixes, JSON/JS formatter, snippets, UUID generator, color picker, offline Bedrock docs, Dark / Light / AMOLED themes, and crash-safe autosave.
- **3D Model Viewer & Offline Blockbench**: OpenGL ES 2.0 geometry renderer with orbit/pan/zoom, wireframe/solid, grid, Steve scale reference, pack texture mapping, bone hierarchy tree, live pivot/origin/size JSON writeback, `.animation.json` playback, screenshot & turntable GIF export, plus bundled offline Blockbench-compatible WebView studio.
- **Asset & Debugging Tools**: Multi-layer pixel PNG editor (pencil, fill, eraser, mirror), `pack_icon.png` generator, `.lang` editor with missing-key detection, audio trimmer & `.ogg` exporter, visual recipe & loot table editors, entity AI behavior visualizer, and Minecraft version converter.
- **Version History**: Compressed local snapshots, unified & side-by-side diffs, and per-file or whole-project restore.
- **GitHub & Actions CI/CD**: Encrypted PAT / optional OAuth Device Flow, repo browser & creator, branch picker, zipball pull with diff preview, atomic multi-file Git Data API commits, commit history, and in-app GitHub Actions APK builder with live polling, failure logs, and APK installer.
- **Provider-Agnostic AI Agent**: Google Gemini, OpenAI, Anthropic, OpenRouter, and custom OpenAI-compatible endpoints with encrypted key storage, SSE streaming, plan-first tool calling, diff approval cards, auto-snapshot rollback, and voice input.

---

## Setup & Building Locally

### Prerequisites
- JDK 21 (pinned for CI and local Gradle builds)
- Android SDK (API 36)

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

---

## Adding AI Provider API Keys
1. Open the **AI** tab and tap the **Settings** gear icon.
2. Select a provider preset (**Google Gemini**, **OpenAI**, **Anthropic**, **OpenRouter**, or **Custom**), enter any model ID, and paste your API key.
3. Tap **Test** to verify connectivity and **Save**. Keys are stored exclusively in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM`) and are never logged or exported.

---

## Creating a GitHub Personal Access Token
1. On GitHub, go to **Settings → Developer settings → Personal access tokens → Fine-grained tokens**.
2. Grant **Repository permissions**:
   - **Contents**: Read and write (required for pull, push, and commits)
   - **Actions**: Read and write (required for triggering `workflow_dispatch`, polling runs, reading logs, and downloading APK artifacts)
   - **Workflows**: Read and write (required by GitHub to create or update `.github/workflows/build.yml`)
   - **Metadata**: Read-only
3. Paste the token in the **Git** tab inside Bedrock Studio.

---

## Bundling Blockbench Offline
Bedrock Studio ships with an offline voxel modeling studio at `app/src/main/assets/blockbench/index.html` served securely via `WebViewAssetLoader` (all remote network access and `file://` URLs are disabled).  
To replace it with a custom build of Blockbench Web:
1. Build Blockbench for web (`npm run build`) and copy the static `dist/` contents into `app/src/main/assets/blockbench/`.
2. Include a small adapter script calling `window.BedrockBridge.getInitialModelJson()`, `saveBedrockGeometry(json)`, and `saveBbModel(json)`.

---

## Building APK with GitHub Actions
`.github/workflows/build.yml` runs unit tests and builds a debug APK artifact (`bedrock-studio-debug-apk`) on every push to `main`/`master`, pull request, or manual `workflow_dispatch` run, plus signed release APK + AAB builds on tags matching `v*`.

> **Workflow not appearing in GitHub Actions?**  
> GitHub requires the `workflow` OAuth scope (or **Workflows: Read & write** PAT permission) to push files inside `.github/workflows/`, and hidden folders starting with `.` are often skipped by web uploads or restricted OAuth tokens. If **Android Build** does not appear in your repo's **Actions** tab, check that `.github/workflows/build.yml` exists on your repository's **default branch** (`main` or `master`), or push via `git` / create `.github/workflows/build.yml` directly in GitHub's **Actions** tab using the contents from `/.github/workflows/build.yml`.

1. **Generate an upload keystore** (never commit `.jks` files):
   ```bash
   keytool -genkeypair -v -keystore release.jks -keyalg RSA -keysize 2048 \
     -validity 10000 -alias upload
   base64 -w0 release.jks
   ```
2. **Add GitHub Repository Secrets** (`Settings → Secrets and variables → Actions`):
   - `KEYSTORE_BASE64`: Base64 output from step 1
   - `KEYSTORE_PASSWORD`: Keystore password (`STORE_PASSWORD`)
   - `KEY_PASSWORD`: Key password (`KEY_PASSWORD`)
3. **Trigger a build**:
   - Push to `main`/`master`, push a tag such as `git tag v1.0.0 && git push origin v1.0.0`, or trigger **Android Build** manually from GitHub Actions (or from **Git → Build APK** inside the app).
4. **Download the APK**:
   - Download `bedrock-studio-debug-apk` / `bedrock-studio-release` from the GitHub Actions run artifacts or the GitHub Release page, or install directly from the **Git** tab in Bedrock Studio.
