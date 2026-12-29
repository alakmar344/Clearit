# Clearit TrueLight™ v3 — Algorithms Reference

Every image operation in Clearit lives in pure Kotlin under `app/src/main/java/com/clearit/engine/` with **zero Android imports**, **zero ML weights**, and **zero network calls**. This reference summarizes the math behind each stage and why it avoids the artifacts of both cloud AI editors and classic 8-bit editors.

---

## 1. Linear Light & Anti-Banding (`LinearImage.kt`, `ToneMapping.kt`)

- **sRGB ↔ linear transfer:** Exact IEC 61966-2-1 decode via 256-entry `Srgb.LINEAR_LUT`; fast encode via 4096-entry linearly interpolated `Srgb.fromLinearFast` (max error `< 1e-4`).
- **Luminance:** Rec.709 weights `Y = 0.2126 R + 0.7152 G + 0.0722 B`.
- **TPDF Interleaved Gradient Noise dithering:** On final 8-bit encode, adds deterministic zero-mean triangular-PDF noise of amplitude `±0.5 LSB`:
  `n(x, y) = (ign(x, y) - ign(x + 17, y + 31)) * 0.5`
  using Jorge Jimenez's `ign(x, y) = fract(52.9829189 * fract(0.06711056 x + 0.00583715 y))`.
  Eliminates sky/backdrop posterization while staying bit-identical between preview and export.

---

## 2. Fast Guided Image Filter (`GuidedFilter.kt`)

Implements **He, Sun & Tang (2013)** with **He & Sun (2015)** subsampling (`s = 2` for `r ≥ 7`, `s = 4` for `r ≥ 16`).

- Fits local affine model `q_i = a_k · I_i + b_k` in every window `ω_k` of radius `r`, regularized by `ε`:
  `a_k = (cov(I, p)) / (var(I) + ε)`, `b_k = mean(p) - a_k · mean(I)`.
- `O(N)` complexity independent of radius via separable sliding-window box blur (`Filters.boxBlurPlaneInPlace`).
- Because `q` is locally linear in guide `I`, strong step edges do **not** overshoot — eliminating glowing halos in Clarity, Texture, Dehaze, Smart HDR, and Denoise.
- `filterWithSharedGuide` computes `meanI`, `meanII`, and `denom` once when filtering multiple chroma planes (`a`, `b`).

---

## 3. Oklab Color Science & Highlight Repair (`ColorSpace.kt`)

- **Oklab / OkLCh (Björn Ottosson):** Separates perceptual lightness `L` from opponent chroma `(a, b)` with near-constant hue lines, preventing blue→purple and red→salmon twists under exposure/contrast pushes.
- **Continuous skin-tone mask (`skinMask`):** Smoothstep angular window in `(a, b)` centered near unit direction `(0.64, 0.77)` with moderate chroma ramp (`0.015..0.22`) and lightness gate (`0.18..0.92`). No hard binary switches.
- **Soft gamut compression (`softGamutCompress`):** When linear peak `m = max(R, G, B) > 1.0`, softly desaturates toward luminance `Y` with filmic roll-off `desat = (m - 1) / ((m - 1) + 0.65)` before scaling into `[0, 1]`.
- **Chromatic highlight reconstruction (`reconstructHighlights`):** Masked normalized convolution of bright unclipped neighboring pixels repairs hue distortion when one or two channels clip near `0.92` linear.

---

## 4. Tone Curve & Exact Neutral White Balance (`ToneMapping.kt`, `OpticalRestore.kt`)

- **Linear WB & exposure gains:** Luminance-normalized so temperature/tint do not shift perceived brightness:
  - `R_g = exp(0.30 t) · exp(0.125 m)`, `G_g = exp(-0.25 m)`, `B_g = exp(-0.30 t) · exp(0.125 m)`
  - Divided by `0.2126 R_g + 0.7152 G_g + 0.0722 B_g`, then multiplied by `2^EV`.
- **Analytic WB Picker (`computeWbFromSample`):** Exact von Kries inverse of `ToneMapping.gains` for a tapped neutral grey/white sample `(r, g, b)`:
  - `temperature = clamp(-ln(r_lin / b_lin) / 0.60 · 100)`
  - `tint = clamp(-ln(sqrt(r_lin · b_lin) / g_lin) / 0.375 · 100)`
- **Monotone parametric tone curve (`MonotoneCurve`):** Fritsch–Carlson cubic Hermite interpolation through control knots `{0, 0.25, 0.5, 0.75, 1}` guaranteeing zero overshoot and zero tonal inversions.

---

## 5. Multi-Scale Smart HDR, Dehaze & Document Flattening (`OpticalFilters.kt`)

- **TrueLight Smart HDR (`smartHdr`):** Decomposes `log(Y + ε)` into `baseCoarse` (`r = 0.04 L`), `baseMed` (`r = 0.01 L`), `midLayer = baseMed - baseCoarse`, and `detailLayer = logY - baseMed`. Compresses only `baseCoarse` around the image's natural median with noise-gated detail retention and mild shadow saturation compensation.
- **Guided dark-channel dehaze (`dehaze`):** Per-channel atmospheric airlight `(Ar, Ag, Ab)` sampled from the top `0.1%` brightest dark-channel pixels (handles fog, smoke, dust & underwater casts), refined via `GuidedFilter` on linear luminance.
- **Document illumination flattening (`flattenDocumentIllumination`):** Divides by a smooth guided background envelope toward `0.80` linear while protecting dark ink strokes (`luma / bg < 0.55`).
- **Heteroscedastic guided denoise (`reduceNoise`):** Variance-stabilizing `sqrt(Y)` self-guided luma smoothing + `L`-guided Oklab `(a, b)` chroma smoothing (zero edge color bleed).

---

## 6. Isotropic & Directional Richardson-Lucy Deconvolution (`OpticalFilters.kt`, `OpticalRestore.kt`)

Both run in linear luminance **at native sensor resolution before upscaling** with luma-ratio color transfer (100% hue lock):

- **Focus Rescue (`deconvolveFocus`):** Separable Gaussian PSF with radius `σ` derived from the measured Edge-Spread Function (`estimateBlurRadius`, `step / peakGrad = sqrt(2π) σ`).
- **Motion Deblur (`deconvolveMotion`):** Sparse, centrally symmetric sub-pixel bilinear line PSF of length `2..11 px` at `angleDeg`. Angle & anisotropy come from the 2×2 gradient structure tensor (`estimateMotionBlur`): motion blur suppresses gradients *along* the shake trajectory, so the **minor eigenvector** points directly along the true camera-shake angle.
- **Artifact suppression:** Multiplicative update noise-floor damping + soft-clipped final luma delta (`delta / (1 + |delta| / 0.35)`) prevents flat-sky grain explosion and Gibbs ringing.

---

## 7. JPEG Deblocking, Lateral CA Defringe & Skin Smooth (`OpticalRestore.kt`)

- **JPEG Deblock (`deblockJpeg`):** H.264/HEVC-inspired **6-tap strong flat-block loop filter** (`p2, p1, p0 | q0, q1, q2`) strictly aligned to `x % 8 == 0` and `y % 8 == 0` when the boundary step lies below the real-edge threshold `α` and block interiors are locally flat (`< β`). Followed by flat-zone self-guided ringing cleanup and `L`-guided Oklab 4:2:0 chroma deblocking.
- **Lateral CA Defringe (`defringe`):** Computes local Oklab `L` standard deviation (`localStd`) and gradient magnitude (`grad`) to isolate high-contrast backlit transitions, then gently suppresses purple/magenta (`a > 0, b < 0.035`) and green/cyan (`a < 0, b > -0.035`) fringes while leaving flat interiors untouched.
- **Frequency-Separation Skin Smooth (`skinSmooth`):** Inside a feathered `Oklab.skinMask` gated against sharp facial features (eyes, brows, lashes, lips), splits `L` into:
  - `midBase` (broad 3D lighting — **100% preserved**)
  - `midBlotch = fineBase - midBase` (uneven patches/redness — **74% smoothed**)
  - `microPores = L - fineBase` (authentic pores & hair — **88% preserved**)
  Plus subtle `L`-guided chroma evening inside skin to calm redness blotches.

---

## 8. Non-AI Smart Heal / Erase & Red-Eye (`Inpainter.kt`)

- **Coordinate invariance:** Strokes are stored in normalized source-image `[0, 1]` coordinates (`HealStroke`) and mapped through rotation/flip before applying.
- **`HealMode.REMOVE`:** Runs strictly on a tight padded bounding box around each capsule stroke:
  1. Initializes the hole with mean perimeter color and runs Successive Over-Relaxation (SOR, `ω = 1.62`) Gauss-Seidel **harmonic diffusion** (`∇²u = 0`) for seamless color continuity.
  2. Searches 8 surrounding compass donor offsets for the lowest luminance-variance unmasked patch and transfers its clamped real high-frequency detail onto the membrane fill (cosine-feathered edges). Result: zero plastic blur patch, zero invented objects.
- **`HealMode.RED_EYE`:** Neutralizes pixels inside the circular brush where `R / (0.5(G+B)) > 1.35` and `R - max(G, B) > 0.03`, skipping bright white specular catchlights (`min(R, G, B) > 0.45`).

---

## 9. Projective Homography, Doc Quad & Horizon Auto-Level (`Perspective.kt`)

- **Straighten (`straighten`):** Rotates by `−15°…+15°` with exact inscribed same-aspect scale `min(w / (w|cos| + h|sin|), h / (h|cos| + w|sin|))` so corners never show black triangles.
- **Horizon Auto-Level (`estimateHorizonAngle`):** Pre-smooths luma (`radius = 3, passes = 2`) to eliminate 1-px stair-step bias, builds a gradient-weighted `0.25°`-bin Sobel orientation histogram folded into `[-12°, +12°]`, smooths across `±1.5°` (2 passes, `radius = 6`) so periodic raster lobes coalesce onto the true tilt angle, and returns the negated corrective rotation.
- **4-Corner Homography (`warpQuad`):** Solves the exact 8×8 linear projective system `dst → src` via Gaussian elimination with partial pivoting and resamples with bilinear interpolation.
- **Auto Doc Quad (`detectDocumentQuad`):** Classical offline BFS finding the largest connected bright neutral region (`luma ≥ 0.92 · p55`, `sat < 0.32`) and returning its four extremal corners `(min/max x+y, min/max x-y)`.

---

## 10. Optical Super-Resolution (`Geometry.kt`)

- **Lanczos-3 + Irani–Peleg IBP (`superResolveLinear`):** Upscales in gamma-correct linear light with 6-tap Lanczos-3 resampling (eliminating dark sRGB edge fringes), then performs 3 noise-gated luminance **Iterative Back-Projection** steps simulating exact box downsampling back to the source grid and projecting the residual error forward. Guarantees measurable round-trip fidelity to the real captured photo.

---

## 11. Scene & Quality Estimators (`ImageAnalyzer.kt`)

| Metric | Method |
|---|---|
| `noiseSigma`, `shadowNoiseSigma` | Immerkær (1996) `[1 -2 1; -2 4 -2; 1 -2 1]` robust block percentile (global & dark `< 90` blocks) |
| `blurSigma` | Edge-Spread Function ratio `step / maxGrad = sqrt(2π) σ` (30th percentile across strong edges) |
| `jpegBlockiness` | Mean `|ΔY|` across `x%8==0` / `y%8==0` boundaries vs interior (including flat `dx == 0` interiors!) |
| `fringeScore` | Fraction of strong edges (`|gx| + |gy| > 34`) carrying purple/green Oklab CA hues |
| `motionAnisotropy`, `motionAngleDeg` | Eigenvalues/eigenvectors of the 2×2 gradient structure tensor |
| `horizonAngleDeg` | Smoothed Sobel edge-angle histogram peak (`Perspective.estimateHorizonAngle`) |
| `dynamicRangeStops` | Linear EV span between `p01` and `p99` |
| `hazeScore` | Weighted blend of lifted `p01`, mean dark channel, and reduced saturation |
| `backlitScore` | Bimodal shadow + highlight mass `sqrt(shadowFrac · highlightFrac) · 4.5` |
| `skinFraction` | Sampled `Oklab.skinMask > 0.45` fraction |
