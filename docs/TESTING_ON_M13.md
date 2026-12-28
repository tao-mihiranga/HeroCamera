# Galaxy M13 test notes

Target device profile: Samsung Galaxy M13 (SM-M135F et al.), Exynos 850, Mali-G52 MP1,
4/6 GB RAM, Android 12 (API 31), 50 MP main (f/1.8), 5 MP ultrawide (f/2.2), 8 MP front,
1080p30 max video, LIMITED hardware level, no OIS.

## What to verify first

1. **Cold start & preview** — GL shader path should bind within ~1 s. If the viewfinder is black
   for >3 s the app automatically falls back to a stock `PreviewView`; either path is acceptable,
   but capture logcat (`GlRenderer`, `CameraController`, `FrameAnalyzer`) when reporting bugs.
2. **Thermal/perf sanity** — leave the viewfinder open 5 minutes with Vivid + Light Correction on.
   The M13 should stay at ~30 fps without the device becoming hot; analysis is sampled and capped.
3. **Memory** — shoot 20 photos in a row mixing direct (Standard style) and graded (Vivid)
   captures, then a Night shot and an Enhance save. No LMK kills / OOM restarts expected:
   processed stills are capped at 4096 px, merging happens in row strips.
4. **Lens switching** — 0.5× (ultrawide) and 1× pills come from probed focal lengths; confirm the
   ultrawide FOV really widens and front camera flip works from every mode.
5. **Ghost workflow** — import a photo, align at 35% opacity, capture, and confirm via a file
   manager that the saved JPEG contains *only* the new scene. Confirm the compare dialog appears.
6. **Video** — record 1080p30 with audio allowed and denied; pause/resume; Slo-mo chip must show
   the 30 fps fallback note rather than crashing or recording black frames.
7. **Permissions** — deny camera at first prompt (rationale + Open-system-settings path), deny
   microphone in Video (recording continues silently).

## Expected M13-specific fallbacks (not bugs)

- Pro sliders for manual ISO/shutter/focus may be disabled with an explanation if the HAL does
  not expose the ranges — tap-to-focus and EV remain available.
- Recorded video stabilisation depends on the HAL advertising a video-stabilisation mode
  (usually absent); preview EIS still applies through the shader crop.
- Panorama/360 quality is good in daylight with texture; flat white walls may drift — the
  strip-matcher reports its best overlap regardless.
