# Clearit

**Clearit is an optical-physics photo enhancer for Android — zero cloud, zero subscriptions, zero AI hallucinations.** Open a photo, pick **Smart Auto** (or one of 7 physical restoration profiles), fine-tune 20 transparent sliders running in **32-bit float linear light**, inspect with live **Clipping Zebras** and **Focus Peaking**, and save a full-resolution result (or a measured **Before / After Proof Card**).

Current version: **v2.0.0** · Android 8.0+ (API 26) · [Changelog](CHANGELOG.md)

## Why Clearit v2.0.0 leads the category

Most mobile editors force an ugly compromise:
- **Cloud AI enhancers** upload your photos, charge subscriptions, smear micro-texture into plastic wax, and **hallucinate fake faces and garbled text**.
- **Classic 8-bit editors** band smooth skies, twist hues under bright highlights, and leave **glowing halos** around mountains, rooflines, and silhouettes whenever you push Clarity, Dehaze, or HDR.

**Clearit's TrueLight™ Engine takes a third path — deterministic computational photography:**

| Capability | What Clearit v2.0.0 delivers |
|---|---|
| **32-bit float linear light** | Every filter, blur, deconvolution, and resize runs in unclamped linear-light floats, finished with deterministic **TPDF Interleaved Gradient Noise dithering** (zero sky banding, zero gamma-error fringes). |
| **Zero-halo Fast Guided Filters** | Replaces box-blur unsharp masking with He, Sun & Tang local linear filtering for **Smart HDR**, **Clarity**, **Texture**, **Dehaze**, and **Denoise** — crisp edges with zero glowing rings. |
| **Oklab perceptual color science** | Hue-locked Vibrance/Saturation with continuous skin-tone protection, AgX-inspired soft highlight gamut compression, and masked **chromatic highlight reconstruction** for clipped sunsets and flash reflections. |
| **Real optical deconvolution** | **Focus Rescue** runs damped, noise-gated **Richardson-Lucy PSF deconvolution** in linear luminance at native sensor resolution — recovering genuine sharpness from soft lenses and blurry text without thick white outlines or invented characters. |
| **Document & whiteboard clarity** | **Doc & Board** evens harsh page shadows using guided illumination flattening while protecting dark ink strokes. |
| **Optical super-resolution** | Linear-light **Lanczos-3** resampling + **Irani–Peleg Iterative Back-Projection (IBP)** (2×–4×) guarantees provable pixel faithfulness to the original photo. |
| **Heteroscedastic guided denoise** | Anscombe-like sqrt-domain luma smoothing + **Oklab joint-guided chroma denoising** (guided by `L`) eradicates blotches with zero color bleeding across edges. |
| **Optical proof & inspection** | Live **Optical Proof Report** (measured Before → After DR EV, clipping %, noise σ, detail %, blur σ), **Clipping Zebras**, **Focus Peaking**, and optional side-by-side **Proof Card** export. |

## Features

| Area | What you get |
|---|---|
| **Auto** | 7 transparent physical profiles (*Smart Auto*, *Backlit HDR*, *Night Clean*, *Haze Cut*, *Focus Rescue*, *Doc & Board*, *Portrait*) with adjustable strength (0–150 %), Light/Color/Detail scope, and live Optical Proof Report. |
| **Presets** | 14 editable looks: Original, **TrueLight HDR**, **Focus Rescue**, **Doc & Text**, Clearit, Vivid, Portrait, Landscape, Low light, Crisp, Soft matte, Warm, Cool, Black & white. |
| **Light** | **Smart HDR**, Exposure (±3 EV, linear light), Contrast, Highlights, Shadows, Whites, Blacks. |
| **Color** | Temperature, Tint, Vibrance (Oklab skin-tone protected), Saturation. |
| **Detail** | **Focus rescue**, **Doc & board**, Clarity, Texture, Dehaze, Sharpening, Noise reduction, Color noise reduction. |
| **Effects** | Linear-light radial Vignette. |
| **Size & Rotate** | Lossless rotate 90° left/right, flip horizontal/vertical, optical super-resolution 1×/2×/3×/4×. |
| **Compare & Inspect** | Split view with sleek pill handle & badges, press-and-hold peek, pinch zoom (8×), live **Histogram**, **Clipping Zebras**, and **Focus Peaking**. |
| **Export** | Full-resolution JPEG / PNG / WebP to `Pictures/Clearit` (EXIF preserved, GPS stripped), optional **Before / After Proof Card**, direct Share. |
| **Privacy** | Zero internet permission, no accounts, no analytics — photos never leave the device. |

## Install

Download `clearit-v2.0.0.apk` from the
[GitHub Releases page](https://github.com/alakmar344/Clearit/releases) and open it on your
phone (allow “install unknown apps” when prompted). Verify with `clearit-v2.0.0.apk.sha256`.

## Build & Verify

```bash
./gradlew testDebugUnitTest   # 62 JVM + Robolectric tests (including TrueLightOpticalTest)
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease     # R8-minified, resource-shrunk release APK
```

Requires JDK 17+ and Android SDK (platform 34). The **Release** workflow builds and publishes
GitHub Release **v2.0.0** automatically whenever `main` is updated.

## Project layout

```
app/src/main/java/com/clearit/
├── MainActivity.kt          UI: toolbar, overlays, Auto profiles, proof report, sliders, export
├── EditorViewModel.kt       State, preview/draft rendering, live QualityMetrics, Proof Card export
├── engine/                  Pure-Kotlin TrueLight engine (no Android dependencies)
│   ├── LinearImage.kt       32-bit float planar linear-light buffer + TPDF IGN dithering
│   ├── ColorSpace.kt        Oklab/OkLCh, soft gamut compression, skin mask, highlight reconstruction
│   ├── GuidedFilter.kt      Fast edge-aware Guided Image Filter (He, Sun & Tang)
│   ├── OpticalFilters.kt    Guided denoise, dehaze, Smart HDR, doc flatten, RL deconvolution, vignette
│   ├── ToneMapping.kt       sRGB transfer + fast 4096-entry LUT, monotone Fritsch–Carlson curve
│   ├── Filters.kt           O(1) separable box blur primitives & legacy helpers
│   ├── Geometry.kt          Rotate/flip + Lanczos-3 linear-light IBP super-resolution
│   ├── ImageAnalyzer.kt     Histograms, WB, noise/shadow noise, blur σ, DR EV, SceneProfile, metrics
│   ├── AutoEnhancer.kt      7 transparent physical restoration profiles
│   ├── Adjustments.kt       Immutable edit model (20 sliders + geometry + upscale)
│   ├── Presets.kt           14 built-in editable looks
│   └── ImageProcessor.kt    13-stage TrueLight pipeline
├── io/BitmapIO.kt           Decode, encode, MediaStore, GPS-free EXIF copy, Proof Card composer
└── ui/                      CompareImageView (split, zebras, focus peaking, zoom), HistogramView
```

## Documentation
- [docs/USER_GUIDE.md](docs/USER_GUIDE.md)
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- [docs/BUILDING.md](docs/BUILDING.md)
- [CHANGELOG.md](CHANGELOG.md)
