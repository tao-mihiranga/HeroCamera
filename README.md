# HeroCamera

A production-oriented AI camera app for Android — **Kotlin + Jetpack Compose + CameraX** —
designed to run smoothly on a **Samsung Galaxy M13** (Exynos 850, Mali-G52 MP1, 4/6 GB RAM,
50 MP main + 5 MP ultrawide + 8 MP front, 1080p30 video) and scale up gracefully on newer
flagships. Dark, minimalist, iPhone/Pixel-inspired camera UI.

> Everything runs **on-device**: no accounts, no network calls, no cloud AI. ML Kit models and
> the GLSL pipeline are local; photos are saved with scoped storage to `DCIM/HeroCamera`.

---

## Build

Requirements: Android Studio (Ladybug or newer recommended), **JDK 17**, Android SDK 34.

```bash
git clone https://github.com/tao-mihiranga/HeroCamera.git
cd HeroCamera

# This repository intentionally ships without the Gradle wrapper binary.
# Generate it once with a local Gradle 8.9+ install…
gradle wrapper --gradle-version 8.9 --distribution-type bin
# …or simply open the project in Android Studio and let it sync/create the wrapper.

./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # JVM unit tests
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`minSdk 26 · targetSdk 34 · Kotlin 2.0.20 · AGP 8.5.2 · CameraX 1.3.4 · Compose BOM 2024.09.03`

---

## Deliverables map (spec §4)

| # | Deliverable | Where to look |
|---|---|---|
| 1 | Project structure & Gradle deps | `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, `app/build.gradle.kts` |
| 2 | Manifest & permissions | `app/src/main/AndroidManifest.xml`, rationale screen + launchers in `ui/CameraScreen.kt` |
| 3 | CameraX manager, lens switching, AE/AF, software EIS | `camera/CameraController.kt`, `camera/HardwareProbe.kt`, `camera/SensorFusion.kt` |
| 4 | GLSL shader engine: light correction + Photographic Styles | `camera/GlShaderEngine.kt`, `camera/GlCameraPreview.kt`, `camera/Styles.kt` |
| 5 | Gallery Ghost overlay (opacity, gestures, edge mode, clean capture, compare) | `ui/components/GhostOverlay.kt`, ghost state/logic in `ui/CameraViewModel.kt` |
| 6 | AI pipeline: enhance, scene, ISO/noise, portrait blur, quality warnings | `ai/EnhancePipeline.kt`, `ai/SceneDetector.kt`, `ai/PortraitBlur.kt`, `ai/QualityChecker.kt`, `ai/NightHdrMerger.kt` |
| 7 | Panorama & 360° guidance + stitching + viewer | `pano/PanoramaStitcher.kt`, `pano/SphereStitcher.kt`, `ui/components/SphereViewer.kt` |
| 8 | Main Compose camera screen | `ui/CameraScreen.kt`, `ui/CameraSheets.kt`, `ui/components/Controls.kt` |

---

## Architecture

Clean MVVM with a single-activity Compose UI:

```
┌──────────────────────────── UI (Compose, Material 3) ────────────────────────────┐
│ CameraScreen · Controls · GhostOverlay · EnhanceEditor · Sheets · SphereViewer   │
└───────────────▲──────────────────────────────────────────────┬───────────────────┘
                │ StateFlow                                    │ commands
┌───────────────┴──────────────────────────────────────────────▼───────────────────┐
│ CameraViewModel — capture orchestration (direct / graded / night / HDR / doc),   │
│ burst, timer, pano & sphere sessions, enhance & document sessions, settings      │
└──┬───────────────┬──────────────────┬──────────────────┬──────────────┬──────────┘
   │               │                  │                  │              │
CameraController  SensorFusion   FrameAnalyzer     ai/* pipelines   SettingsRepository
(CameraX bind,    (level, EIS,   (640×480 stats:   (enhance, scene,  (DataStore)
 lenses, focus,    yaw for        histogram,       quality, portrait,
 video, Pro        pano/360)     colour stats)    document/OCR,
 interop)                                        night/HDR merge)
   │
   ├─ GL preview path: GlCameraPreviewView → SurfaceTexture → GLSL shader quad
   └─ Fallback path:  stock PreviewView (auto-used if GL init ever fails/times out)
```

Key design decisions for the M13 class of hardware:

- **GPU preview, CPU stills.** Live grading/light-correction/EIS run in one parameterised GLSL
  program (`GlShaderEngine`). Captured JPEGs that need grading are re-graded on a background
  thread (`ai/ColorGradeProcessor`: ColorMatrix + LUT) with the same parameters. Ungraded
  captures go straight from sensor to MediaStore at full resolution — no decode, no copy.
- **Analysis is capped.** Histogram/scene stats come from a `640×480` `ImageAnalysis` stream,
  sampled every 4th pixel. AI post-processing works on ≤2048 px (enhance ≤4096 px) copies and
  recycles aggressively. The full-res sensor frame is only ever touched by the direct path.
- **Probe everything, assume nothing.** `HardwareProbe` reads `CameraCharacteristics` at startup
  (hardware level, lenses/focal lengths, ISO/shutter ranges, flash, OIS/vendor EIS, RAW, max
  photo/video sizes, fps ranges). Unsupported features hide or fall back instead of crashing.
- **Every bind is failure-tolerant.** Pro interop is applied inside a retry: if the HAL rejects
  a bind, we rebind without Pro, then with the default lens selector.

---

## Features

**Modes** (pill selector; swipe the preview horizontally to flip Photographic Styles):
Photo · Portrait (software bokeh + blur slider) · Document (edge quad → perspective warp →
autocontrast → ML Kit OCR with copy/save) · Panorama (gyro-guided, strip-match stitching) ·
360° (16 gyro targets → equirectangular stitch + interactive sphere viewer) · Night
(4-frame EV stacking) · Video (pause/resume, 1080p cap, vendor EIS when advertised) ·
Pro (ISO, shutter, EV, WB presets, manual focus — gated by probe) · Selfie (mirror, screen
assist, smoothing).

**Photographic Styles** (16, live at viewfinder rate, 0–100% intensity slider):
Standard, Vivid, Vivid Warm/Cool, Rich Contrast, Vibrant (skin-protecting saturation),
Warm Golden, Cool Crisp, Dramatic/Warm/Cool, Mono, Silvertone, Noir, Cinematic Film, Vintage.
The same parameters grade saved stills.

**AI Light Correction:** live luminance histogram drives shadow lift / highlight recovery /
gamma uniforms in the shader and the matching CPU stills pass.

**AI Scene Optimizer:** colour/histogram heuristics (skin, sky, green, warm, edge density,
luminance) classify Night/Food/Landscape/Sky/Portrait/Document and subtly tune the style.

**Gallery Ghost:** pick any photo (Photo Picker, no storage permission) → float it over the
viewfinder at 0–100% opacity (default 35%). Drag/pinch/twist to align, lock it, hide it with
the eye toggle, or switch blend mode: **Ghost / Split slider / Canny-style edge outline**.
The shutter **never** bakes the ghost into the saved photo; an optional side-by-side compare
dialog appears after a ghost-matched capture.

**AI Enhance editor:** one-tap pipeline (percentile histogram stretch, shadow lift, dark-area
denoise, saturation/micro-contrast, unsharp overlay) with a draggable before/after split,
optional portrait background blur, preview at 1600 px and full-pipeline save (≤4096 px).

**Quality gate:** after each photo, Laplacian sharpness + ML Kit eye-open probabilities warn
about blurry/closed-eye shots with one-tap **Retake** (deletes the flawed file) or **Keep**.

**Essentials:** tap-to-focus, long-press AE/AF lock with floating EV slider, zoom pills from
real detected lenses (0.5×/1×… on the M13) + pinch zoom, grids (3×3/4×4/golden/cross),
aspect ratios (Full/4:3/16:9/1:1), self-timer 0/3/5/10 s, hold-shutter burst, volume-key
shutter, torch, front/back flip, mini-gallery thumbnail opening the Enhance editor.

---

## Galaxy M13 behaviour matrix

| Hardware reality | HeroCamera behaviour |
|---|---|
| Exynos 850 + Mali-G52, 4 GB RAM | Preview shader is one fullscreen quad (no per-pixel Kotlin); analysis 640×480 sampled; AI copies capped & recycled; row-chunked mergers |
| LIMITED camera HAL, vendor extensions absent | No extension dependency: HDR/Night are manual EV brackets + software merge |
| Max 1080p30 video | Recorder asks FHD with graceful fallback; Slo-mo/Time-lapse chips explain the 30 fps ceiling instead of failing |
| No OIS | Software EIS: gyro/rotation fusion → shader crop offset for preview; Camera2 `CONTROL_VIDEO_STABILIZATION_MODE_ON` requested only when the HAL advertises it |
| 5 MP ultrawide (0.5×) + 50 MP main (1×) | Lenses discovered from focal lengths; pills switch physical cameras, pinch zooms digitally beyond |
| No RAW on most units | Probe detects & settings report it; capture stays JPEG (no fake RAW toggle) |
| Android 12 scoped storage | MediaStore `DCIM/HeroCamera`; Photo Picker for imports; **no** broad media permission |

---

## Permissions

| Permission | When | Why |
|---|---|---|
| `CAMERA` | First launch (rationale screen first) | Capture |
| `RECORD_AUDIO` | First entry to Video mode | Optional clip audio; denied ⇒ silent recording, video still works |
| `WRITE_EXTERNAL_STORAGE` | Max SDK 28 only | Legacy devices; ignored on the M13 (API 31) |
| *(none)* for gallery | Photo Picker (`PickVisualMedia`) | Ghost imports & enhance sources need no permission |

---

## Honest limitations (by design, documented in code)

- **Recorded-video EIS** uses the vendor HAL mode when advertised; the gyro crop stabilises the
  *preview* surface. On devices without vendor EIS (M13) recordings rely on the sensor's default
  stabilisation — we don't pretend otherwise.
- **Portrait blur** uses an ML Kit face-box ellipse mask (robust, zero-model). The blur API is
  mask-ready for a future MediaPipe/Subject-Segmentation swap.
- **Panorama/360 stitching** is dependency-free (strip matching / planar equirect placement with
  feathering & smear fill). Optical-flow stitching libraries can replace the engines behind the
  same contracts on devices that can afford them.
- **Graded stills** are capped at a 4096 px long edge for memory safety; direct captures keep
  full sensor resolution. Live shader grading and CPU stills grading are equivalent, not
  bit-identical.
- **White balance** uses Camera2 presets (Daylight/Cloudy/…); Camera2 has no portable Kelvin API.
- Slow-motion/time-lapse depend on advertised fps ranges; unsupported devices fall back to the
  highest available rate with a message.

---

## Manual QA checklist (on-device)

1. Cold start → rationale → grant → viewfinder appears (GL path; check `adb logcat -s GlRenderer CameraController`).
2. Switch 0.5×/1× pills, pinch to 4×, flip to selfie, torch on/off.
3. Tap to focus (ring + EV slider drag), long-press to lock, tap unlock pill.
4. Cycle every Photographic Style + intensity; swipe preview horizontally.
5. Import a gallery photo as Ghost → opacity/drag/pinch/rotate, Split, Edge, eye-hide, lock → capture → confirm saved photo has **no ghost** and compare dialog appears.
6. Portrait + selfie captures; Night (hold steady); Auto HDR on/off in Settings.
7. Video: record with audio granted/denied, pause/resume, stop; Slo-mo chip shows fallback note.
8. Pro mode on a device with manual support vs M13 (unsupported sliders explain themselves).
9. Panorama sweep & finish; 360 target walk & finish; open the sphere viewer from the globe button.
10. Document: frame a page → quad overlay → Extract text → copy/save.
11. Enhance: open last photo from thumbnail → split wipe → sliders → save enhanced.
12. Rotate/lock-screen, background/foreground mid-recording, deny camera permission → rationale → system settings path.

## Troubleshooting

- **Black viewfinder:** the GL path falls back to `PreviewView` automatically after ~3 s or on
  any GL error (log tag `GlRenderer`). Check logcat for `CameraController` bind retries.
- **Slow enhance:** expected on the M13 for 12 MP-class sources; previews are 1600 px and the
  editor shows progress. Turn off *Auto Enhance after capture* for instant saves.
- **Lens pill missing:** only real, probed lenses are shown — a single-lens device correctly
  shows just `1×`.

---

## Project structure

```
app/src/main/java/com/herocamera/app/
├── MainActivity.kt                  # edge-to-edge host + volume shutter bus
├── domain/Models.kt                 # modes, lenses, capabilities, stats, pro settings
├── camera/
│   ├── CameraController.kt          # CameraX binding, lenses, focus, video, Pro interop
│   ├── HardwareProbe.kt             # Camera2 capability detection (M13-safe)
│   ├── GlShaderEngine.kt            # GLSL: light correction + Photographic Styles + EIS crop
│   ├── GlCameraPreview.kt           # GLSurfaceView + SurfaceTexture preview feed (+fallback)
│   ├── FrameAnalyzer.kt             # 640×480 histogram/colour statistics
│   └── SensorFusion.kt              # gravity level, gyro EIS, yaw tracking
├── ai/
│   ├── ColorGradeProcessor.kt       # CPU stills equivalent of the shader
│   ├── EnhancePipeline.kt           # histogram stretch, denoise, sharpen
│   ├── SceneDetector.kt             # heuristic scene classification
│   ├── QualityChecker.kt            # blur + blink detection (ML Kit Face)
│   ├── PortraitBlur.kt              # software bokeh (mask-ready)
│   ├── DocumentScanner.kt           # quad detect, warp, OCR (ML Kit Text)
│   └── NightHdrMerger.kt            # multi-frame average & HDR merge
├── pano/
│   ├── PanoramaStitcher.kt          # strip-match panorama
│   └── SphereStitcher.kt            # equirectangular 360° stitch
├── data/
│   ├── MediaRepository.kt           # scoped-storage MediaStore I/O
│   └── SettingsRepository.kt        # DataStore preferences
├── ui/
│   ├── CameraViewModel.kt           # orchestration & session state
│   ├── CameraScreen.kt              # viewfinder screen, gestures, toolbars
│   ├── CameraSheets.kt              # settings, Pro, compare, document, guidance
│   ├── theme/Theme.kt
│   └── components/                  # Controls, GhostOverlay, EnhanceEditor, SphereViewer
└── util/BitmapUtils.kt              # memory-safe bitmap helpers
```

## License

MIT — see `LICENSE` if present in your copy, otherwise treat as MIT.
