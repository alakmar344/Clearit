# Clearit TrueLight™ Architecture (v2.0.0)

## Layers

```
MainActivity  ──observes──▶  EditorViewModel  ──calls──▶  engine (pure Kotlin, zero Android imports)
   │  (tabs, Auto profiles,       │  (state, history,       ImageProcessor, OpticalFilters, GuidedFilter,
   │   proof report, dialogs)     │   metrics, export)      LinearImage, Oklab, AutoEnhancer, ImageAnalyzer
   ▼                              ▼
ui/CompareImageView         io/BitmapIO  (decode / encode / MediaStore / GPS-free EXIF / Proof Card)
ui/HistogramView
```

- **`engine/`** has zero Android imports. All algorithms are unit-tested on the JVM and behave
  identically in preview and export.
- **`LinearImage`** stores 32-bit float planar linear-light RGB arrays (`r`, `g`, `b`, plus
  optional `a` allocated only when non-opaque pixels exist).
- **`io/BitmapIO`** handles decoding, encoding, MediaStore, GPS-stripped EXIF copying, and
  optional side-by-side **Proof Card** composition.

## Processing pipeline (`ImageProcessor.process`)

Neutral edits (`adj.isIdentity`) short-circuit immediately and return an exact copy. Otherwise:

| # | Stage | Algorithm |
|---|---|---|
| 1 | Geometry | Lossless 90°/180°/270° rotation and horizontal/vertical flip. |
| 2 | Noise reduction | Heteroscedastic Anscombe-like `sqrt(luma)` self-guided filter + **Oklab joint-guided chroma filter** guided by luminance `L` (zero color bleed across edges). |
| 3 | Highlight reconstruction | Masked normalized convolution repairs single-channel clipped highlights (sunsets, flash) from nearby unclipped color ratios. |
| 4 | Dehaze | He et al. dark-channel prior with **per-channel airlight** (top 0.1% dark-channel pixels) and **Fast Guided Filter** transmission refinement (zero skyline halos). |
| 5 | Document flattening | Optional `DOC_CLEAN` guided local illumination normalization with dark-ink stroke protection. |
| 6 | TrueLight Smart HDR | Multi-scale log-luminance guided base/detail decomposition (`coarse` + `mid` + `detail`) compresses only illumination around mid-grey while keeping shading and fine detail crisp. |
| 7 | Tone & Color | Luminance-normalized linear WB & exposure gains → **AgX-inspired soft gamut compression** (hue-preserving highlight rolloff) → Fritsch–Carlson monotone curve → **Oklab hue-locked vibrance & saturation** with continuous skin-tone protection. |
| 8 | Clarity & Texture | Zero-halo guided log-luminance local contrast (midtone-masked Clarity; noise-gated Texture). |
| 9 | Focus Rescue | Damped, noise-gated **Richardson-Lucy optical PSF deconvolution** in linear luminance at **native sensor resolution** (before upscaling — physically exact and 4×–16× faster). |
| 10 | Super-Resolution | Gamma-correct linear-light **Lanczos-3** resampling followed by **Irani–Peleg Iterative Back-Projection (IBP)** (3 luminance residual iterations, noise-damped). |
| 11 | Output sharpening | Thresholded guided luma detail pass restoring minor resampling softness. |
| 12 | Vignette | Radial optical falloff in linear light. |
| 13 | Encode | Fast 4096-entry interpolated linear→sRGB LUT + deterministic **TPDF Interleaved Gradient Noise dithering** (±0.5 LSB, zero banding). |

## Fast Guided Image Filter (`GuidedFilter`)

Implements He, Sun & Tang (2013) with He & Sun (2015) subsampling (`s = 2` for `r >= 7`, `s = 4`
for `r >= 16`). Fits local affine models `q = a·I + b` in `O(N)` time independent of radius,
preserving sharp edges without gradient-reversal halos. `filterWithSharedGuide` computes the guide
statistics once when filtering multiple chroma planes (`a`, `b`).

## Optical Analyzer & Auto Profiles

`ImageAnalyzer.analyze` computes:
- RGB + luma histograms, percentiles (`p01/p05/median/p95/p99`), clipping fractions
- Grey-world + white-patch linear-light neutral estimate over low-chroma candidates
- Global & dark-block Immerkær noise σ (`noiseSigma`, `shadowNoiseSigma`)
- Mean absolute Laplacian (`sharpness`) and **Edge-Spread Function (ESF) optical blur σ** (`blurSigma`)
- Effective dynamic range in linear photographic EV stops (`dynamicRangeStops`)
- Dark-channel haze density (`hazeScore`), bimodal lighting score (`backlitScore`), and Oklab `skinFraction`
- Automatic `SceneProfile` classification (`BALANCED`, `BACKLIT_HDR`, `LOW_LIGHT_NIGHT`, `HAZY_FOG`, `SOFT_FOCUS`, `PORTRAIT`, `DOCUMENT_TEXT`)

`AutoEnhancer.suggest` maps the analysis + chosen `AutoProfile` directly onto standard editable
`Adjustments` sliders. `ImageAnalyzer.measureMetrics` runs on every committed preview to compute
live **Before → After** proof metrics.

## Android UI & Inspection Overlays

- **`CompareImageView`** renders draggable split Before/After with sleek pill handle & badges,
  press-and-hold peek, 8× pinch zoom, and live diagnostic overlays computed from the preview:
  - **Clipping Zebras**: electric cyan-blue for crushed blacks (`≤ 2`), crimson for blown whites (`≥ 253`).
  - **Focus Peaking**: emerald Laplacian edge overlay highlighting razor-sharp in-focus details.
- **`BitmapIO.maxProcessingPixels`** budgets `heap / 32` (halved on low-RAM devices, clamped 4–48 MP).
- **`BitmapIO.composeProofCard`** renders an optional side-by-side comparison PNG/JPEG/WebP stamped
  with measured Before → After optical metrics.

## Testing

```bash
./gradlew testDebugUnitTest
```

Includes `TrueLightOpticalTest` (15 objective optical-physics tests covering guided zero-halo
overshoot, Oklab round-trip & skin protection, soft gamut hue lock, highlight reconstruction,
Smart HDR backlit rescue, RL deconvolution sharpness gain, joint chroma edge isolation,
Lanczos-3 IBP MSE vs bicubic, document flattening, TPDF anti-banding, blur σ estimation,
profile validity, alpha preservation, encoding round-trip, and speed), plus existing engine tests
and `MainActivityTest` (Robolectric end-to-end UI + Proof Card export).
