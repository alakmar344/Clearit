# Clearit

**Clearit is a zero-AI, optical-physics photo enhancer & restoration suite for Android — zero cloud, zero subscriptions, zero watermarks, zero hallucinations.** Open a photo, run **Smart Auto** (or one of 8 physical restoration profiles), fine-tune 25 transparent sliders in **32-bit float linear light**, retouch spots/red-eye/WB/perspective deterministically, inspect with **Clipping Zebras** and **Focus Peaking**, and save a full-resolution result (or a measured **Before / After Proof Card**).

Current version: **v3.0.0** · Android 8.0+ (API 26) · [Changelog](CHANGELOG.md)

## Why Clearit v3.0.0 replaces cloud AI editors

- **Cloud AI enhancers** upload your photos, add watermarks or paywalls, smear micro-texture into plastic wax, and **hallucinate fake faces, limbs, and garbled text**.
- **Classic 8-bit editors** band smooth skies, twist hues under highlights, and leave **glowing halos** around edges.
- **Clearit TrueLight v3** runs fast, verifiable, 100% deterministic math on-device — keeping every real pixel authentic:

| Capability | What Clearit v3.0.0 delivers |
|---|---|
| **Smart Heal / Erase (Zero AI)** | Local bounding-box harmonic diffusion + exemplar high-frequency texture transfer removes blemishes, dust, wires & small text using real surrounding pixels. |
| **Red-Eye Flash Fix** | Chromaticity-ratio neutralization restores natural pupils while keeping specular white catchlights intact. |
| **JPEG Deblock & Artifact Rescue** | Adaptive 8×8 macroblock loop filter + 4:2:0 Oklab chroma deblocking restores heavily compressed WhatsApp/web/screenshot JPEGs without blurring real edges. |
| **Focus & Motion Shake Rescue** | Both isotropic PSF **Focus Rescue** and structure-tensor **Directional Motion Deblur** run damped, noise-gated Richardson-Lucy deconvolution at native resolution. |
| **Pore-Preserving Skin Smooth** | Oklab dual-band frequency separation smooths uneven mid-frequency blotches while preserving ~88% of authentic micro-pore texture and sharp eyes/brows/lips. |
| **Optical Defringe (Lateral CA)** | Suppresses purple/magenta and green/cyan lens fringes along high-contrast backlit edges without desaturating real colored interiors. |
| **Perspective & Horizon Level** | Exact 8-DOF projective homography + classical auto doc-quad detection flattens skewed receipts/boards; Sobel edge-angle auto-level straightens tilted horizons with inscribed crop. |
| **Exact White-Balance Picker** | Tap any grey/white area for the exact analytic von Kries inverse `Temperature` & `Tint`. |
| **32-bit Linear Light & Oklab** | Zero-halo Fast Guided Filters, Smart HDR, highlight reconstruction, soft gamut compression, Lanczos-3 IBP super-res (2×–4×), and TPDF anti-banding dithering. |
| **Local Recipes & Proof Cards** | Save custom on-device recipes, Copy/Paste edits via clipboard, inspect live Optical Proof Reports, and export side-by-side **Zero-AI Proof Cards**. |

## Install & seamless updates

Download `clearit-v3.0.0.apk` from the
[GitHub Releases page](https://github.com/alakmar344/Clearit/releases) and open it on your
phone (Android 8.0+). Verify with `clearit-v3.0.0.apk.sha256`.

> **One-time migration from v2.0.0:** Earlier releases were signed with an ephemeral runner debug key. Starting with **v3.0.0**, releases are signed with Clearit's permanent 4096-bit RSA key (SHA-256 `18:64:24:EF:5A:CA:83:CD:0D:E2:65:13:90:F0:29:62:8D:FA:E9:18:EF:EB:9B:A4:A3:3A:DF:FA:D0:07:B2:6D`), so uninstall v2 once and every update from v3 onward installs cleanly in place.

## Build & Verify

```bash
./gradlew testDebugUnitTest   # Pure-Kotlin engine + Robolectric UI tests
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease     # R8-minified, resource-shrunk release APK
```

Requires JDK 17+ and Android SDK (platform 34). The **Release** workflow builds and publishes
GitHub Release **v3.0.0** automatically whenever `main` is updated.

## Project layout

```
app/src/main/java/com/clearit/
├── MainActivity.kt          UI: 8 tabs incl. Retouch, Auto profiles, proof report, local recipes, export
├── EditorViewModel.kt       State, preview/draft rendering, heal/WB/perspective actions, Proof Card export
├── engine/                  Pure-Kotlin TrueLight v3 engine (zero Android dependencies)
│   ├── OpticalRestore.kt    JPEG deblock, CA defringe, frequency-sep skin smooth, motion deblur, WB picker
│   ├── Inpainter.kt         Harmonic + exemplar Smart Heal / Erase & Red-Eye fixer
│   ├── Perspective.kt       Straighten, horizon auto-level, 8-DOF homography & doc-quad detector
│   ├── LinearImage.kt       32-bit float planar linear-light buffer + TPDF IGN dithering
│   ├── ColorSpace.kt        Oklab/OkLCh, soft gamut compression, skin mask, highlight reconstruction
│   ├── GuidedFilter.kt      Fast edge-aware Guided Image Filter (He, Sun & Tang)
│   ├── OpticalFilters.kt    Guided denoise, dehaze, Smart HDR, doc flatten, isotropic RL deconvolution, vignette
│   ├── ToneMapping.kt       sRGB transfer + fast 4096-entry LUT, monotone Fritsch–Carlson curve
│   ├── Filters.kt           O(1) separable box blur primitives
│   ├── Geometry.kt          Rotate/flip + Lanczos-3 linear-light IBP super-resolution
│   ├── ImageAnalyzer.kt     Blockiness, CA fringe, motion tensor, blur σ, DR EV, SceneProfile, metrics
│   ├── AutoEnhancer.kt      8 transparent physical restoration profiles
│   ├── Adjustments.kt       Immutable edit model (25 sliders + geometry + quad + heal strokes + recipe encode)
│   ├── Presets.kt           17 built-in editable looks
│   └── ImageProcessor.kt    14-stage TrueLight v3 pipeline
├── io/BitmapIO.kt           Decode, encode, MediaStore, GPS-free EXIF copy, Proof Card composer
└── ui/                      CompareImageView (split, zebras, peaking, heal/WB/perspective tools), HistogramView
```

## Documentation
- [docs/USER_GUIDE.md](docs/USER_GUIDE.md)
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- [docs/BUILDING.md](docs/BUILDING.md)
- [CHANGELOG.md](CHANGELOG.md)
