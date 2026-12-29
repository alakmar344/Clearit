# Clearit TrueLight™ v3 Architecture (v3.0.0)

## Layers

```
MainActivity  ──observes──▶  EditorViewModel  ──calls──▶  engine (pure Kotlin, zero Android imports)
   │  (8 tabs, Retouch,           │  (state, history,       ImageProcessor, OpticalRestore, Inpainter,
   │   recipes, proof report)     │   heal/WB/quad, export) Perspective, OpticalFilters, GuidedFilter,
   ▼                              ▼                         LinearImage, Oklab, AutoEnhancer, ImageAnalyzer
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
| 1a | Orientation | Lossless 90°/180°/270° rotation and horizontal/vertical flip. |
| 2 | Retouch Heal & Red-Eye | Mapped source-space strokes: local bounding-box harmonic diffusion + best-match exemplar texture synthesis (`REMOVE`) or catchlight-preserving flash red-eye neutralizer (`RED_EYE`). |
| 1b | Perspective & Straighten | Exact 8-DOF projective homography (`Perspective.warpQuad`) and `-15°..+15°` inscribed-crop tilt correction (`Perspective.straighten`). |
| 3 | JPEG Deblock & Clean | Adaptive 8×8 macroblock loop filter + guided flat-zone ringing cleanup + 4:2:0 Oklab chroma deblocking (`OpticalRestore.deblockJpeg`). |
| 4 | Noise reduction | Heteroscedastic Anscombe-like `sqrt(luma)` self-guided filter + **Oklab joint-guided chroma filter** guided by luminance `L`. |
| 5 | Highlight repair & Defringe | Masked chromatic highlight reconstruction + edge-localized purple/green lateral CA defringe (`OpticalRestore.defringe`). |
| 6 | Dehaze | He et al. dark-channel prior with per-channel airlight and Fast Guided Filter transmission refinement. |
| 7 | Document flattening | Guided local illumination normalization with dark-ink stroke protection. |
| 8 | TrueLight Smart HDR | Multi-scale log-luminance guided base/detail decomposition. |
| 9 | Tone & Color | Luminance-normalized linear WB & exposure gains → AgX-inspired soft gamut compression → Fritsch–Carlson monotone curve → Oklab hue-locked vibrance & saturation with skin protection. |
| 10 | Skin smooth | Oklab dual-band frequency separation smoothing mid-frequency blotches inside feathered `skinMask` while preserving micro-pores & edge landmarks (`OpticalRestore.skinSmooth`). |
| 11 | Clarity & Texture | Zero-halo guided log-luminance local contrast & noise-gated texture. |
| 12 | Focus & Motion Rescue | Isotropic RL PSF deconvolution + sparse oriented line-PSF directional motion RL deconvolution at native sensor resolution (`OpticalRestore.deconvolveMotion`). |
| 13 | Super-Resolution | Gamma-correct linear-light **Lanczos-3** + **Irani–Peleg Iterative Back-Projection (IBP)**. |
| 14 | Output Sharpen, Vignette & Encode | Thresholded guided luma sharpening, linear radial vignette, and deterministic **TPDF Interleaved Gradient Noise dithering**. |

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
