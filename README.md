# VortexAE
https://muse.ai/files/1485127134687584/1524499189524726/q6cq1vwmeazf1uxsis9xyymk/VortexAE-audit-debug.apk
**Vortex Animation Engine — Desktop-grade VFX on Mobile**

A modular, **100% local-first** native Android video editor.
Kotlin + Jetpack Compose UI, C++20 NDK engine, CMake, OpenGL ES 3.0.
Package ID: `com.vortexae.editor` • Projects: `Documents/VortexAE/Projects`
(`.vae` project files, `.vaepreset` preset files — portable JSON inside).

> Phase 4 status: 3D workspace + VFX tools + universal AE/Alight importer — local project manager
> (search, favorite presets, 30-day trash), multi-track timeline editing
> (drag/trim/split/snap/precision scrub, Alight-style color palette),
> hardware decode + OpenGL ES preview compositing with RAM/proxy cache,
> and MediaCodec 1080p/2K/4K export in a foreground service with
> pause/resume and thermal/safe-mode pass splitting.
> Known MVP limits: preview decodes the topmost video layer (export
> composites all layers); export is video-only until the audio DSP phase.

## Core rules (strict)

1. **100% local-first.** Projects, media, cache and exports live on the
   user's phone storage. No backend video hosting, no TikTok-style feed.
   The app manifest deliberately has **no `INTERNET` permission**.
2. **Zero paid server dependencies.** Any future cloud/AI feature uses
   **BYOK** (Bring Your Own API Key) — see
   `app/.../settings/ByokSettings.kt`. The core editor must always work
   fully offline with no key.
3. **CI on every push.** `.github/workflows/build-apk.yml` runs C++ host
   tests, Kotlin unit tests, and builds a debug APK artifact.

## Modules

| Module | What it is |
|---|---|
| `app/` | Jetpack Compose UI: preview viewport, timeline dock, inspector, responsive phone/tablet/DeX layouts, local storage |
| `engine/` | C++20 render/DSP core via JNI (`libengine.so`): GPU probe, Auto-Safe Mode decisions. Pure logic is host-testable |
| `shaders/` | GLSL ES 3.0 assets only (`assets/shaders/*.vert\|*.frag`), versioned independently |

## Auto-Safe Mode

On preview-surface creation the C++ engine probes the live GLES 3.0 context
on the GL thread: GPU vendor (Mali / Adreno / PowerVR / Xclipse / Tensor /
Emulator), max texture size, fragment `highp` precision support, float FBO
and ASTC extensions. It then decides safe-mode flags — mediump shaders,
no float render targets, capped preview resolution, single-pass effects —
so budget phones degrade gracefully instead of crashing. The decision logic
(`engine/src/main/cpp/src/gpu_probe.cpp`) is pure C++ and unit-tested on the
host; the Inspector panel shows the live report on-device.

## Build

Requirements: JDK 17, Android SDK platform 34, NDK 26.3.11579264, CMake 3.22.1.

```bash
# C++ host tests (no Android device/emulator needed)
cmake -S engine/src/main/cpp -B build/host -DCMAKE_BUILD_TYPE=Release
cmake --build build/host
ctest --test-dir build/host --output-on-failure

# Kotlin unit tests + debug APK
./gradlew testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` (not committed) must point at your SDK:
`sdk.dir=/path/to/Android/Sdk`. In CI this is handled by the workflow.

## Local storage layout

```
<app-specific storage>/VortexAE/
  projects/<projectId>/project.json + media/
  cache/     thumbnails, proxies, waveforms (safe to delete)
  exports/   rendered videos
```

## Tech versions

Gradle 8.7 · AGP 8.5.2 · Kotlin 2.0.20 · Compose BOM 2024.09.03 ·
compileSdk/targetSdk 34 · minSdk 26 · NDK r26d · C++20 · OpenGL ES 3.0
ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64` (emulator).

## Roadmap (phases)

- Phase 0: foundation, shell UI, GPU probe + safe mode, CI. ✅
- Phase 1: project manager, timeline editing, hardware preview,
  MediaCodec export. ✅
- Phase 2: keyframe + dual graph editor (value/speed, bezier
  handles, separate X/Y/Z, stretch, layer presets), pro VFX shaders
  (motion blur, glow/glint, displacement, colorama, light sweep 360°,
  chromatic/VHS, shadows/highlights), .cube LUT import/export, split-screen
  before/after, waveform + RGB parade + histogram scopes, custom GLSL
  shader editor with live compile diagnostics and GPU fallback. ✅
- Phase 3: nested pre-compositions (recursive, cycle-safe),
  adjustment layers, auto-numbered Null layers + parenting, track mattes
  (Alpha/Luma ± inverted), bezier pen masking (per-vertex feather,
  expansion, path keyframes), AE expressions on sandboxed QuickJS in C++
  (wiggle/time/valueAtTime/loopOut/linear/ease/index/thisComp.layer,
  8 MB + 50 ms limits, no file/network), touch pick-whip with circular
  link prevention, FFT audio analysis + Sound Keys band links,
  1-tap auto beat-sync markers, Cut Silences. ✅
- **Phase 4 (this):** true 3D workspace (X/Y/Z transforms, camera with
  focal length + depth of field, Point/Spot/Ambient lights with shadow
  mapping, Active/Top/Front/Side multi-view), .glb/.obj model loader,
  extruded 3D text with PBR materials; puppet-pin triangulated mesh warp,
  planar corner-pin tracker (template matching + homography), optical-flow
  frame interpolation with low-RAM/Mali downscale fallback; universal
  importer — Alight Motion .xml, AE .aepx, partial .aep/.ffx RIFX,
  AE/Sapphire/BCC effect mapping table to built-in GLSL, Collect Files
  .zip + auto media relink + gallery picker, import compatibility report;
  zero-server .vaepreset/.json preset bundles shareable via any messenger. ✅
- Phase 3: audio DSP in C++ + audio export mixing, BYOK AI hooks (opt-in).
