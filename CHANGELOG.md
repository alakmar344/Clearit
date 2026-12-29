# Changelog

## v3.0.0 — Zero-AI Restoration Suite & Permanent Signing

Doubles down on Clearit's deterministic, watermark-free, zero-hallucination optical pipeline — adding classical computational-photography replacements for the top cloud "AI photo editor" workflows, plus permanent release signing so future updates install in place.

### Added
- **Smart Heal / Object Eraser** (`Inpainter`, `HealMode.REMOVE`): local bounding-box harmonic boundary diffusion + best-match exemplar high-frequency texture transfer (blemishes, dust, wires, small text).
- **Red-Eye Flash Fix** (`HealMode.RED_EYE`): chromaticity-ratio red reflection neutralization preserving corneal catchlights.
- **Exact White-Balance Neutral Picker** (`OpticalRestore.computeWbFromSample`): analytic von Kries inverse matching `ToneMapping.gains`.
- **4-Corner Perspective Rectify & Auto Doc Quad** (`Perspective`): exact 8-DOF projective homography solved via partial-pivot Gaussian elimination + classical connected-component document detector.
- **Straighten & Horizon Auto-Level** (`Perspective.straighten`, `estimateHorizonAngle`): `-15°..+15°` inscribed-crop tilt correction + Sobel edge-angle histogram auto-level.
- **JPEG Deblock & Artifact Rescue** (`DEBLOCK` slider, `OpticalRestore.deblockJpeg`, `SceneProfile.COMPRESSED_JPEG`, `AutoProfile.ARTIFACT_CLEAN`): adaptive 8×8 macroblock boundary filter + 4:2:0 Oklab chroma deblocking + flat-zone ringing cleanup.
- **Directional Motion Deblur** (`MOTION_DEBLUR` + `MOTION_ANGLE` sliders, `OpticalRestore.deconvolveMotion`): 2×2 structure-tensor anisotropy/angle estimator + sparse oriented line-PSF Richardson-Lucy deconvolution.
- **Pore-Preserving Skin Smooth** (`SKIN_SMOOTH` slider, `OpticalRestore.skinSmooth`): Oklab dual-band frequency separation smoothing blotches while keeping authentic micro-pores and sharp facial features.
- **Optical Defringe (Lateral CA)** (`DEFRINGE` slider, `OpticalRestore.defringe`): edge-localized purple/magenta & green/cyan fringe suppression.
- **Interactive Retouch tab** (`Tab.RETOUCH`), custom saved local recipes (`SharedPreferences`), and **Copy / Paste Edit Recipe** clipboard actions.
- **3 new flagship presets** (17 total): Clean JPEG, Smooth Portrait, De-Shake.
- **Upgraded Optical Proof Report & Proof Card v3** showing JPEG blockiness %, CA fringe %, shake anisotropy/angle, and tilt°.
- **Permanent 4096-bit RSA release signing** configured via GitHub Actions secrets; `Release.yml` now refuses to silently publish debug-signed APKs on `alakmar344/Clearit` and prints the public signing cert SHA-256.

### Note on updating from v2.0.0
Because v2.0.0 was signed with an ephemeral runner debug key, updating from v2.0.0 → v3.0.0 requires **one final uninstall**. All future updates from v3.0.0 onward install seamlessly in place.

## v2.0.0 — TrueLight Optical Clarity Engine

A complete upgrade of Clearit's image engine to a 32-bit float linear-light, Oklab, and guided optical-physics pipeline — 100% on-device with zero AI hallucinations.

### Added
- **32-bit float linear-light pipeline** (`LinearImage`) with deterministic **TPDF Interleaved Gradient Noise dithering** to eliminate banding and gamma-error fringes.
- **Fast Guided Image Filter** (`GuidedFilter`) powering zero-halo Clarity, Texture, Dehaze, Smart HDR, and denoising.
- **TrueLight Smart HDR** (`SMART_HDR` slider) for multi-scale log-luminance backlit/dynamic-range recovery without glowing HDR halos.
- **Oklab / OkLCh color science** (`Oklab`): hue-locked vibrance/saturation, continuous skin-tone protection, AgX-inspired soft highlight gamut compression, and masked chromatic highlight reconstruction.
- **Focus Rescue** (`FOCUS_RESCUE` slider): damped, noise-gated Richardson-Lucy optical PSF deconvolution at native sensor resolution before upscaling.
- **Document & Whiteboard clarity** (`DOC_CLEAN` slider): guided local illumination flattening with dark-ink stroke protection.
- **Optical super-resolution** (`Resampler.superResolveLinear`): linear-light Lanczos-3 resampling + Irani–Peleg Iterative Back-Projection (IBP).
- **Per-channel dark-channel dehaze** with guided transmission refinement.
- **Heteroscedastic guided luma + Oklab joint-guided chroma denoising**.
- **Optical scene analyzer** (`estimateBlurRadius`, `dynamicRangeStops`, `hazeScore`, `backlitScore`, `shadowNoiseSigma`, `skinFraction`, `SceneProfile`, `QualityMetrics`).
- **7 Auto restoration profiles**: Smart Auto, Backlit HDR, Night Clean, Haze Cut, Focus Rescue, Doc & Board, Portrait.
- **Live Optical Proof Report** with measured Before → After deltas in the Auto panel.
- **Clipping Zebras** and **Focus Peaking** inspection overlays in `CompareImageView`.
- **Before / After Proof Card** export option with measured optical metrics footer.
- **3 new presets**: TrueLight HDR, Focus Rescue, and Doc & Text.
- **Objective computational-photography test suite** (`TrueLightOpticalTest`, 62 total tests).

### Changed
- `ImageProcessor` runs natively in 32-bit float linear light with identity short-circuiting and memory budget tuned to `heap / 32` (capped at 48 MP).
- Upgraded `CompareImageView` split divider with sleek pill grip handle and crisp `BEFORE` / `AFTER` badges.
- Updated `EXIF` Software tag on JPEG exports to `Clearit TrueLight`.

## v1.new — first full release

Clearit is now a complete, real on-device image enhancer.

### Added
- **New enhancement engine** (pure Kotlin, unit-tested): linear-light exposure with highlight
  roll-off, white balance, monotone tone curve (contrast/highlights/shadows/whites/blacks),
  vibrance & saturation, edge-preserving luminance and colour noise reduction, dark-channel
  dehaze, clarity, texture, thresholded sharpening, vignette, rotation/flip and 2×–4×
  Catmull-Rom upscaling.
- **Auto enhance** based on real analysis (histogram, grey-world + white-patch white balance,
  Immerkær noise estimation, sharpness) with strength (0–150 %) and Light/Color/Detail scope.
- **Manual mode**: 17 sliders in Light, Color, Detail and Effects tabs; long-press to reset.
- **11 presets**: Original, Clearit, Vivid, Portrait, Landscape, Low light, Crisp, Soft matte,
  Warm, Cool, Black & white.
- **Live preview** with fast draft rendering while dragging.
- **Compare**: split view with draggable divider and press-and-hold original; pinch zoom (8×),
  pan and double-tap zoom.
- **Histogram** overlay, **undo/redo** (100 steps), **reset all**.
- **Export** to JPEG, PNG or WebP with quality setting at full resolution into
  `Pictures/Clearit`; EXIF (without GPS) preserved for JPEG; memory-aware output limit;
  **Share** after saving.
- Open photos via the system photo picker, **Share to Clearit** and **Open/Edit with Clearit**.
- Edits survive screen rotation and process death.
- Adaptive app icon, dark theme, landscape layout.
- Documentation: user guide, architecture, building & releasing.
- Release workflow publishing signed APKs to GitHub Releases; committed Gradle wrapper.

### Removed
- Video enhancement. The previous "video pipeline" used a stub FFmpeg replacement that only
  copied the input file, so it never enhanced anything.
