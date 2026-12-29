# AGENTS.md — Clearit Engineering Guide & Rules

This file gives coding agents everything needed to understand, extend, verify, and release **Clearit** safely without breaking its architecture, privacy guarantees, or permanent release signing.

---

## 1. Mission & Non-Negotiable Rules

Clearit is an **offline, deterministic, zero-AI optical photo enhancer & restoration suite for Android** (`com.clearit`). Its value proposition is everything generative AI photo editors *cannot* guarantee: **zero hallucinations, zero watermarks, zero plastic wax skin, zero cloud uploads, instant on-device speed, and transparent human control.**

### Hard Rules (Never Violate)
1. **No AI / ML / cloud dependencies.** Do not add neural-network models, TFLite/ONNX runtimes, cloud APIs, or black-box filters. Implement capabilities with deterministic computational photography, signal processing, projective geometry, and perceptual color science.
2. **No network or tracking permissions.** Never add `android.permission.INTERNET`, analytics, telemetry, login flows, or ad SDKs. Keep GPS EXIF stripping intact in `BitmapIO.copyExif`.
3. **Keep `engine/` pure Kotlin.** Files under `app/src/main/java/com/clearit/engine/` must have **zero `android.*` imports**. Every filter must run identically in preview, export, and JVM unit tests.
4. **Never break `Adjustments.decode()` backward compatibility.** Saved state (`SavedStateHandle`), custom local recipes (`SharedPreferences`), and clipboard recipes rely on `key=value;...` encoding. Unknown keys must stay ignored; new keys must have safe neutral defaults.
5. **Never touch or commit signing secrets.** Keystores and passwords live strictly in GitHub Actions secrets (`CLEARIT_KEYSTORE_BASE64`, `CLEARIT_KEYSTORE_PASSWORD`, `CLEARIT_KEY_ALIAS`, `CLEARIT_KEY_PASSWORD`). Deleting or replacing them breaks in-place updates for all users.
6. **Never push directly to `main`.** Work on a feature/docs/fix branch (`feat/...`, `fix/...`, `docs/...`) and open a pull request. Merging `main` automatically triggers the signed **Release** workflow.
7. **Always keep CI workflow mirrors in sync.** Any change to `.github/workflows/Release.yml` or `.github/workflows/build-apk.yml` must be mirrored in `ci/workflows/`.
8. **Preserve existing comments/docstrings** unrelated to your edits, and avoid adding unrelated refactors.
9. **Verify objective outcomes.** Every new optical filter or estimator must have an objective unit test asserting measurable physical improvement (not just "didn't crash") and checking edge cases (flat images, solid colors, alpha preservation, identity short-circuit, cancellation/progress monotonicity).

---

## 2. Repository Map

```text
Clearit/
├── AGENTS.md                        # This guide (rules, map, playbooks, pitfalls, roadmap)
├── README.md                        # Public overview, badges & always-latest release link
├── CHANGELOG.md                     # Version history (keep newest at top)
├── version.properties               # Single source of truth: versionName & versionCode
├── build.gradle.kts / settings.gradle.kts / gradle.properties
├── .github/workflows/
│   ├── build-apk.yml                # PR + push CI: testDebugUnitTest + assembleDebug
│   └── Release.yml                  # Push main/tag v*: validates secrets, signed release APK
├── ci/                              # Mirrors of .github/workflows/ + ci/README.md
├── docs/
│   ├── USER_GUIDE.md                # Full end-user manual
│   ├── ARCHITECTURE.md              # Layers, pipeline table & analyzer overview
│   ├── ALGORITHMS.md                # Mathematical reference for every engine filter
│   ├── BUILDING.md                  # SDK, permanent signing cert SHA-256 & CI docs
│   ├── CONTRIBUTING.md              # Human contributor guidelines
│   └── releases/v<versionName>.md   # Release notes appended by Release.yml
└── app/
    ├── build.gradle.kts             # SDK 26..34, JDK 17, R8 minify, env-var release signing
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml  # No INTERNET permission; SEND/VIEW/EDIT image intents
        │   ├── java/com/clearit/
        │   │   ├── MainActivity.kt          # 8-tab Material 3 UI, Retouch controls, local recipes, dialogs
        │   │   ├── EditorViewModel.kt       # StateFlow, draft/full preview, undo/redo (100), export
        │   │   ├── io/BitmapIO.kt           # Decode (ImageDecoder+legacy), MediaStore, EXIF, Proof Card
        │   │   ├── ui/CompareImageView.kt   # Split view, zoom/pan/peek, zebras, focus peaking, tool canvas
        │   │   ├── ui/HistogramView.kt      # Live RGB + luma histogram overlay
        │   │   └── engine/                  # Pure Kotlin — ZERO Android imports
        │   │       ├── Adjustments.kt       # Immutable edit model + Adjustment metadata + encode/decode
        │   │       ├── ImageProcessor.kt    # 14-stage TrueLight v3 pipeline + applyGeometry/outputSize
        │   │       ├── LinearImage.kt       # 32-bit float planar linear RGB (+ optional alpha) + TPDF IGN
        │   │       ├── ColorSpace.kt        # Oklab/OkLCh, skinMask, softGamutCompress, highlight repair
        │   │       ├── GuidedFilter.kt      # Fast O(N) Guided Image Filter (He, Sun & Tang / subsampling)
        │   │       ├── OpticalFilters.kt    # Guided denoise, dehaze, Smart HDR, doc flatten, iso RL, vignette
        │   │       ├── OpticalRestore.kt    # JPEG deblock, CA defringe, skin smooth, motion RL, WB picker
        │   │       ├── Inpainter.kt         # HealMode.REMOVE (SOR+exemplar), RED_EYE, source↔oriented maps
        │   │       ├── Perspective.kt       # DocQuad, straighten, horizon auto-level, 8-DOF homography, doc detect
        │   │       ├── ToneMapping.kt       # Srgb LUTs, MonotoneCurve (Fritsch–Carlson), WB/EV gains
        │   │       ├── Filters.kt           # ProgressCallback + O(1) separable box blur primitives
        │   │       ├── Geometry.kt          # Rotate/flip + Lanczos-3 linear-light IBP super-resolution
        │   │       ├── ImageAnalyzer.kt     # Histograms, scene profile, noise/blur/block/fringe/motion metrics
        │   │       ├── AutoEnhancer.kt      # 8 transparent restoration profiles → Adjustments
        │   │       ├── Presets.kt           # 17 built-in presets
        │   │       └── PixelImage.kt        # Packed ARGB IntArray wrapper + Px bit helpers
        │   └── res/
        │       ├── values/strings.xml       # All UI copy (must escape literal % as %%)
        │       ├── menu/main_menu.xml       # Toolbar + overflow actions (incl. Copy/Paste recipe)
        │       └── layout/                  # activity_main.xml, dialog_export.xml, item_adjustment.xml
        └── test/java/com/clearit/
            ├── engine/
            │   ├── TestImages.kt            # Synthetic test generators (scene, noise, rgb)
            │   ├── AdjustmentsTest.kt
            │   ├── FiltersTest.kt
            │   ├── GeometryTest.kt
            │   ├── ToneMappingTest.kt
            │   ├── ProcessorAndAutoTest.kt
            │   ├── TrueLightOpticalTest.kt  # v2 objective optical-physics tests
            │   └── ClearitV3RestorationTest.kt # v3 objective restoration tests
            └── ui/MainActivityTest.kt       # Robolectric end-to-end UI, tabs, export & Proof Card tests
```

---

## 3. Architecture & Coordinate Contracts

### Processing Pipeline (`ImageProcessor.process`)
Always run neutral edits through `if (adj.isIdentity) return source.copy()`. Pipeline order matters:
1. **1a — Orientation (`Geometry.apply`)**: lossless rotate (`0/90/180/270`) + flip (`H/V`).
2. **2 — Local Retouch (`Inpainter.apply`)**: runs in **oriented** space *before* any warp/deblock/resize so `healStrokes` align 1:1 with real pixels.
3. **1b — Warp (`Perspective.warpQuad`, `Perspective.straighten`)**: 8-DOF homography then inscribed-crop straighten.
4. **3 — JPEG Deblock (`OpticalRestore.deblockJpeg`)**: removes 8×8 grid jumps *before* sharpening/deconvolution amplifies them.
5. **4 — Denoise (`OpticalFilters.reduceNoise`)**: heteroscedastic `sqrt(Y)` luma + `L`-guided Oklab chroma.
6. **5 — Highlight repair & CA Defringe**: `Oklab.reconstructHighlights` + `OpticalRestore.defringe`.
7. **6 — Dehaze**, **7 — Doc flatten**, **8 — Smart HDR**.
8. **9 — Tone & Color (`applyColorLinear`)**: linear gains → `softGamutCompress` → monotone curve → Oklab vibrance/sat.
9. **10 — Skin Smooth (`OpticalRestore.skinSmooth`)**: Oklab dual-band frequency separation.
10. **11 — Clarity & Texture**: zero-halo `guidedDetail`.
11. **12 — Focus Rescue & Motion Deblur**: native-resolution RL deconvolution *before* upscaling.
12. **13 — Super-Resolution (`Resampler.superResolveLinear`)**: linear-light Lanczos-3 + IBP.
13. **14 — Output sharpen, vignette & deterministic TPDF dither encode**.

### Coordinate Spaces (Critical!)
- **`healStrokes` (`HealStroke.points`)**: normalized `[0, 1]` in **source** (pre-rotation, pre-flip) image space. Map via `Inpainter.mapSourceToOriented` when rendering and `Inpainter.mapOrientedToSource` when recording UI touches.
- **`quad` (`DocQuad`)**: normalized `[0, 1]` in **oriented** (post-rotation, post-flip, pre-warp) space with **positive convex winding** (`TL → TR → BR → BL`). Use `rotatedClockwise()`, `rotatedCounterClockwise()`, `flippedHorizontal()`, and `flippedVertical()` on `Adjustments` so `quad` transforms accurately and preserves winding.
- **Draft vs Preview vs Export**:
  - Draft while dragging slider: `DRAFT_LONG_EDGE = 800`, `includeUpscale = false`.
  - Committed preview: `PREVIEW_LONG_EDGE = 1600`, `includeUpscale = false` (also updates histogram & `afterMetrics`).
  - Export: full decoded image capped by `BitmapIO.maxProcessingPixels` (`heap / 32`, halved on low-RAM devices, clamped `4..48 MP`), `includeUpscale = true`.
- **Progress callbacks**: Call `stages.done(fraction)` monotonically from `0` to `1` and periodically invoke the callback so coroutines can cancel cleanly via `ensureActive()`.
- **Resolution independence**: Spatial radii use `Filters.scaledRadius(longEdge, fraction, min)` so the `1600 px` preview matches full-resolution exports.

---

## 4. Common Agent Playbooks

### A. Add a New Slider
1. Add field (default `0f`) to `Adjustments` data class in `Adjustments.kt`.
2. Add corresponding enum entry to `Adjustment` with unique `key`, `group`, `min`, `max`, `step`, `read`, `write` (UI generates sliders automatically from this table!).
3. If the slider is a parameter (like `MOTION_ANGLE`) that has no effect when another slider is `0`, exclude it in `Adjustments.isToneNeutral`.
4. Add string label in `app/src/main/res/values/strings.xml` and map it in `MainActivity.adjustmentName(field)`.
5. Add custom display formatting in `MainActivity.formatValue(field, v)` if non-numeric (e.g. EV, degrees).
6. Implement the pure-Kotlin filter in `OpticalFilters.kt` or `OpticalRestore.kt` and wire into `ImageProcessor.process` at the physically correct stage.
7. Update `MainActivityTest.kt` if a slider count assertion for that tab changes, and add an objective test in `app/src/test/java/com/clearit/engine/`.

### B. Add a New Preset
1. Add entry to `Preset` enum in `Presets.kt` (unique `key`).
2. Add string in `strings.xml` and map in `MainActivity.presetName(preset)`.
3. Existing tests automatically verify encoding round-trip, valid slider ranges, geometry preservation, and progress monotonicity for every `Preset.entries` item!

### C. Add a New `AutoProfile` or `SceneProfile`
1. Add enum entry to `SceneProfile` (`ImageAnalyzer.kt`) and/or `AutoProfile` (`AutoEnhancer.kt`).
2. Update `ImageAnalyzer.classifyScene` and `AutoEnhancer.resolvedProfile` + `suggestLight`/`suggestColor`/`suggestDetail`.
3. Add strings in `strings.xml` and map in `MainActivity.sceneName` / `MainActivity.profileName`.
4. Note: `AutoProfile` suggestions must always clamp via `Adjustment.*.clamp(...)` and stay neutral when `AutoOptions(strength = 0f)`.

### D. Add a New Retouch Canvas Tool
1. Add enum entry to `CanvasTool` (`CompareImageView.kt`), add drawing/touch handling using `screenToNorm` / `normToScreenX/Y`, and ensure multi-touch pinch zoom still passes through.
2. Add ViewModel action (`EditorViewModel.kt`) operating on the exact coordinate space (`source` or `oriented`).
3. Add button inside `toolToggleGroup` in `MainActivity.buildRetouchPanel()` (already wrapped in a `HorizontalScrollView`), update `syncRetouchControls`, `renderInfo`, and `strings.xml`.
4. Ensure switching away from `Tab.RETOUCH` resets `compareView.activeTool = CanvasTool.VIEW`.

### E. Ship a New Version / Release
1. Bump `versionName` and `versionCode` in `version.properties` (never leave `versionCode` unchanged or lower).
2. Create `docs/releases/v<versionName>.md`.
3. Prepend release entry in `CHANGELOG.md` and update `docs/USER_GUIDE.md` / `docs/ALGORITHMS.md` / `README.md` if needed.
4. Keep download links pointing to **`https://github.com/alakmar344/Clearit/releases/latest`** (never hardcode a stale APK filename in README).
5. Open a PR, wait for `Build Android APK` CI green, merge to `main`. `Release.yml` automatically signs with the permanent keystore and publishes the new release.

---

## 5. Verification Commands

### Standard (preferred)
```bash
./gradlew --no-daemon testDebugUnitTest assembleDebug assembleRelease lintDebug
```

### Offline / Maven Central 429 Fallback (Pure-Kotlin `engine/` Only)
If Gradle cannot download plugins in a rate-limited sandbox, compile and execute all `engine/` unit tests directly using Gradle's bundled Kotlin 1.9.22 compiler (`kotlin-compiler-embeddable-1.9.22.jar` + `kotlin-stdlib-1.9.22.jar` + `annotations-*.jar` under `~/.gradle/wrapper/dists/.../gradle-8.7/lib/`) with a tiny `org.junit.{Test,Assert}` stub, then validate Android XML resources with Python `xml.etree.ElementTree`, push the feature branch, and confirm **GitHub Actions `Build Android APK`** passes green (including Robolectric `MainActivityTest`).

---

## 6. Known Pitfalls & Lessons Learned

- **`estimateBlockiness` flat interiors:** Heavily quantized JPEG macroblocks have `dx == 0` inside each 8×8 block. Never discard `dx < 0.5f`, or the detector goes blind on the most blocky photos! Also scan full rows and columns rather than arbitrary strides that can alias/skip `x % 8 == 0` or `y % 8 == 0`.
- **`estimateHorizonAngle` stair-stepping:** Discrete tilted binary edges create periodic Sobel lobes off the true angle unless luma is pre-smoothed (`radius = 3, passes = 2`) *and* the angle histogram is smoothed (`±1.5°`, 2 passes).
- **Structure tensor on 1D stripes:** A synthetic test image with only vertical stripes has `Jyy == 0`, so its minor eigenvector degenerates. Test directional motion blur on a 2D pattern (checkerboard, grid, or real scene).
- **WB picker clamping:** `ToneMapping.gains` spans `±100` (`TEMPERATURE_STRENGTH = 0.30f`, `exp(0.60) ≈ 1.82×` R/B ratio). Stronger casts clamp cleanly to `±100`; do not change `TEMPERATURE_STRENGTH` without updating existing presets and `AutoEnhancer`.
- **Material Slider step snapping:** Material `Slider` crashes if `value` is not on the exact `valueFrom + k * stepSize` grid. Always pass values through `Adjustment.clamp(...)`.
- **`strings.xml` formatting:** Escape literal `%` as `%%` in any string containing positional `%1$s` / `%2$.1f` format specifiers (Android lint catches `StringFormatInvalid`).
- **Scene classification priority:** Check `jpegBlockiness > 0.35f -> SceneProfile.COMPRESSED_JPEG` *before* `DOCUMENT_TEXT`, otherwise heavily blocked grayscale screenshots/photos miss deblocking.
- **No `TestImages.solid`:** Use `PixelImage.filled(w, h, color)` in unit tests.
- **Signing cert SHA-256 (public):** `18:64:24:EF:5A:CA:83:CD:0D:E2:65:13:90:F0:29:62:8D:FA:E9:18:EF:EB:9B:A4:A3:3A:DF:FA:D0:07:B2:6D`. If `Release.yml` fails on missing secrets, check repository secrets — do **not** bypass the failure check or fall back to debug signing on `alakmar344/Clearit`.
- **GitHub release URL:** Always use `https://github.com/alakmar344/Clearit/releases/latest` as the permanent download link.

---

## 7. High-Leverage Roadmap (v3.1+ Zero-AI Ideas)

Future agents looking to extend Clearit should double down on deterministic, real-physics capabilities:
1. **Interactive Tone Curves & Levels Editor:** Direct editable RGB/Luma `MonotoneCurve` control points in `Color`/`Light`.
2. **Local Adjustment Masks:** Radial and linear gradient masks applying Exposure/Shadows/Clarity/Temp smoothly in linear light.
3. **Lens Distortion & Vignette Correction:** Brown–Conrady radial barrel/pincushion (`k1`, `k2`) + automatic flat-field falloff compensation.
4. **Moiré & Banding Removal:** Tile-based 2D FFT notch filter for screen-of-screen photos and striped fabrics.
5. **Guided Scratches / Dust Auto-Detector:** Morphological top-hat / bottom-hat speck detection proposing reviewable `HealStroke` spots (user approves before apply!).
6. **Batch Export Queue & Preset Application:** Apply a saved recipe across multiple selected photos offline.
7. **RAW / DNG Decode Support:** Linear 16-bit sensor demosaic/decode feeding straight into `LinearImage` before ISP baking.
8. **Tablet / Landscape Dual-Pane Polish & Undo Scrubber:** Visual history timeline letting users jump to any previous edit state.
9. **Before/After Split Orientation & Export Options:** Horizontal vs vertical split, customizable Proof Card footer/metadata toggle, and explicit EXIF keep/strip toggle.
