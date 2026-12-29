# Clearit User Guide

This guide covers every feature in **Clearit TrueLight™ v3** — a 100% offline, deterministic, zero-AI photo enhancer and restoration suite for Android 8.0+.

Always download the newest APK from **[GitHub Releases → Latest](https://github.com/alakmar344/Clearit/releases/latest)**.

## Contents
1. [Opening a photo](#1-opening-a-photo)
2. [The screen](#2-the-screen)
3. [Auto enhance & Optical proof report](#3-auto-enhance--optical-proof-report)
4. [Presets & your saved recipes](#4-presets--your-saved-recipes)
5. [Manual adjustments (25 sliders)](#5-manual-adjustments-25-sliders)
6. [Retouch tab (Zero-AI tools)](#6-retouch-tab-zero-ai-tools)
7. [Size & Rotate (Straighten, Horizon & Super-Res)](#7-size--rotate)
8. [Comparing, zooming & inspection overlays](#8-comparing-zooming--inspection-overlays)
9. [Undo, redo, Copy/Paste recipe & reset](#9-undo-redo-copypaste-recipe--reset)
10. [Saving, sharing & Proof Cards](#10-saving-sharing--proof-cards)
11. [Tips for common problems](#11-tips-for-common-problems)
12. [FAQ](#12-faq)

---

## 1. Opening a photo

- Tap **Open photo** (center of the empty screen, or the image icon in the toolbar). The Android photo picker opens — no storage permission is required.
- Or, from any gallery / file manager / messaging app: **Share → Clearit**, or **Open with / Edit with → Clearit**.

Supported formats: JPEG, PNG, WebP, HEIC/HEIF (Android 9+), GIF/BMP (first frame). EXIF rotation is applied automatically. Wide-gamut (Display P3) photos are decoded into sRGB. Opening a new photo starts a fresh edit (sliders reset, history cleared).

---

## 2. The screen

```text
┌ Toolbar: Open · Undo · Redo · Compare · Save · ⋮ (Share, Histogram, Zebras, Focus peaking, Copy/Paste recipe, Reset, Help, About)
├ Preview (pinch / pan / double-tap / long-press peek / Retouch tool gestures)
├ Tabs: Auto · Presets · Light · Color · Detail · Retouch · Effects · Size & Rotate
└ Panel with controls for the selected tab
```

While dragging a slider, the preview renders at fast draft resolution (`800 px` long edge); releasing commits to undo history and re-renders at full preview quality (`1600 px` long edge).

---

## 3. Auto enhance & Optical proof report

Open **Auto** → pick a physical restoration profile (or keep **Smart Auto**) → tap **Auto enhance**.

Clearit measures your photo with optical physics and sets **transparent, editable sliders** — nothing is hidden inside a black-box model.

| Profile | Best for |
|---|---|
| **Smart Auto** | Auto-detects the scene and picks the matching physical strategy |
| **Backlit HDR** | Dark foreground subjects against bright skies or windows (zero-halo Smart HDR) |
| **Night Clean** | Dark, noisy photos needing shadow-aware luma + Oklab chroma denoising |
| **Haze Cut** | Fog, smoke, dust, smog, and washed-out distant scenes |
| **Focus Rescue** | Soft focus, mild diffraction blur, and handheld camera shake |
| **Doc & Board** | Photos of receipts, notes, books, and whiteboards with uneven shadows |
| **Portrait** | Skin-tone-protected light, gentle warmth, and pore-preserving skin smoothing |
| **Clean JPEG** | Heavily compressed WhatsApp, Telegram, web, and screenshot JPEGs with 8×8 blocks |

Use **Strength** (`0–150%`) and the **Light / Color / Detail** scope chips to limit what Auto touches. Re-running Auto always analyzes the *original* photo, so it never stacks.

The **Optical proof report** displays measured stats: detected scene, optical blur σ (px), median luma & dynamic range (EV stops), color cast, noise σ (global & shadow), haze %, JPEG blockiness %, chromatic aberration fringe %, horizon tilt°, shake anisotropy & angle°, clipping %, and live **Before → After** deltas once edited.

---

## 4. Presets & your saved recipes

### Built-in presets (17)
Presets replace all slider values while preserving **rotation, flip, straighten, perspective quad, heal spots, and upscale**:

| Preset | Purpose |
|---|---|
| Original | Neutral sliders |
| TrueLight HDR | Halo-free dynamic range rescue for harsh light |
| Focus Rescue | Isotropic optical deconvolution for soft lenses & text |
| Doc & Text | Illumination flattening + deblocking + crisp ink contrast |
| Clean JPEG | Adaptive 8×8 deblock + 4:2:0 chroma cleanup + defringe |
| Smooth Portrait | Pore-preserving frequency-separation skin smooth + natural warmth |
| De-Shake | Directional motion-shake deconvolution + optical focus rescue |
| Clearit | Classic Clearit look (recovered highlights, lifted shadows, crisp) |
| Vivid | Punchy contrast and Oklab vibrance |
| Portrait | Gentle portrait light and softer micro-contrast |
| Landscape | Highlight recovery, shadows, dehaze, clarity, vibrance |
| Low light | Brighter exposure, lifted shadows, strong denoise |
| Crisp | Strong local contrast, texture, and sharpening |
| Soft matte | Lifted blacks and filmic lower contrast |
| Warm / Cool | Luminance-neutral white balance shift |
| Black & white | Clean Rec.709 monochrome with contrast & clarity |

### Your saved recipes (on-device)
- Tap **Save current look** in **Presets** to store the current slider recipe in app-local storage (`SharedPreferences` — never leaves your device).
- **Tap** a saved recipe chip to apply it; **long-press** a chip to delete it.

---

## 5. Manual adjustments (25 sliders)

All sliders start at `0`. **Long-press any slider name** to reset just that slider.

### Light (7)
| Slider | Range | What it does |
|---|---|---|
| Smart HDR | `0…100` | Halo-free multi-scale log-luminance local tone mapping for backlit & high-contrast scenes |
| Exposure | `−3…+3 EV` | Linear-light exposure with hue-preserving soft highlight roll-off |
| Contrast | `−100…+100` | Monotone Fritsch–Carlson S-curve around mid-grey |
| Highlights | `−100…+100` | Negative recovers skies/windows with chromatic highlight reconstruction |
| Shadows | `−100…+100` | Positive opens dark regions cleanly |
| Whites | `−100…+100` | Adjusts the upper white point |
| Blacks | `−100…+100` | Negative deepens blacks; positive lifts to matte |

### Color (4)
| Slider | Range | What it does |
|---|---|---|
| Temperature | `−100…+100` | Cool/blue ↔ warm/amber (luminance-neutral linear gains) |
| Tint | `−100…+100` | Green ↔ magenta (luminance-neutral linear gains) |
| Vibrance | `−100…+100` | Hue-locked Oklab boost favoring muted colors with continuous skin-tone protection |
| Saturation | `−100…+100` | Uniform Oklab chroma scale (`−100` = pure monochrome) |

### Detail (13)
| Slider | Range | What it does |
|---|---|---|
| Focus rescue | `0…100` | Damped, noise-gated isotropic Richardson-Lucy PSF deconvolution (native sensor resolution) |
| Motion deblur | `0…100` | Directional line-PSF Richardson-Lucy deconvolution for handheld camera shake |
| Shake angle | `0…179°` | Direction of camera shake (`0°` = horizontal, `90°` = vertical; auto-filled by Auto) |
| Doc & board | `0…100` | Guided page illumination flattening with dark-ink stroke protection |
| JPEG deblock | `0…100` | 6-tap H.264/HEVC-style 8×8 macroblock loop filter + 4:2:0 Oklab chroma deblocking |
| Defringe (CA) | `0…100` | Suppresses purple/magenta and green/cyan fringes along high-contrast backlit edges |
| Skin smooth | `0…100` | Frequency separation evens mid-frequency blotches inside skin tones while preserving pores & facial edges |
| Clarity | `−100…+100` | Zero-halo guided midtone local contrast |
| Texture | `−100…+100` | Zero-halo, noise-gated fine micro-contrast |
| Dehaze | `−100…+100` | Per-channel dark-channel prior + guided transmission refinement |
| Sharpening | `0…100` | Thresholded guided luma output sharpening |
| Noise reduction | `0…100` | Heteroscedastic `sqrt(luma)` self-guided denoising |
| Color noise reduction | `0…100` | Oklab chroma denoising guided by luminance `L` (zero color bleed across edges) |

### Effects (1)
| Slider | Range | What it does |
|---|---|---|
| Vignette | `−100…+100` | Radial optical lens falloff in linear light |

---

## 6. Retouch tab (Zero-AI tools)

The **Retouch** tab provides five modes on a horizontally scrollable bar. Switching away from Retouch automatically returns the canvas to **View**.

| Tool | How to use | Notes |
|---|---|---|
| **View** | Pan, pinch-zoom, peek, compare | Default safe navigation mode |
| **Heal** | Adjust **Brush size**, then brush over pimples, dust specks, wires, scratches, or small text | Fills via local harmonic diffusion + copied real surrounding texture — zero hallucinations. Clear perspective/straighten first before painting spots. |
| **Red-eye** | Adjust **Brush size** and tap directly on each red flash pupil | Neutralizes red reflection while leaving white specular catchlights untouched |
| **Pick WB** | Tap any neutral white or grey surface in the photo | Computes exact linear-light inverse `Temperature` & `Tint` immediately (sampled from the un-edited oriented image) |
| **Perspective** | Tap **Auto-detect** or drag the 4 corner pins over a document/whiteboard/sign, then tap **Apply flatten** | Exact 8-DOF projective homography warp; **Clear warp** removes it anytime |

Use **Undo spot** or **Clear spots** when Heal/Red-eye strokes exist (`Spots: N`). All retouch strokes are stored in normalized source-image space, so rotating or flipping keeps spots pinned to the exact pixels.

---

## 7. Size & Rotate

- **Rotate left / right (90°)** and **Flip horizontal / vertical** — lossless index remapping (also rotates/flips any active perspective quad).
- **Straighten (−15°…+15°)** — smooth tilt correction with automatic inscribed zoom (zero black corner triangles). Long-press the label to reset to `0.0°`.
- **Auto-level horizon** — detects dominant horizontal/vertical structure via a smoothed Sobel edge-angle histogram and applies the exact corrective rotation.
- **Optical super-resolution (1× / 2× / 3× / 4×)** — linear-light **Lanczos-3** resampling + **Irani–Peleg Iterative Back-Projection (IBP)** applied on save. **Output** displays the exact final resolution (or memory-capped size on lower-RAM devices).

---

## 8. Comparing, zooming & inspection overlays

| Control | Action |
|---|---|
| Long-press photo (in View mode) | Temporarily peek at the original |
| Toolbar **Compare** | Draggable split-screen Before / After divider |
| Pinch / Drag / Double-tap | Zoom up to 8×, pan, or toggle 1× ↔ 3× |
| ⋮ → **Histogram** | Live RGB + luma histogram (remembered across sessions) |
| ⋮ → **Clipping zebras** | Cyan = crushed shadows (`≤ 2`), crimson = blown highlights (`≥ 253`) |
| ⋮ → **Focus peaking** | Emerald overlay highlighting sharp, in-focus edges |

---

## 9. Undo, redo, Copy/Paste recipe & reset

- **Undo / Redo** in the toolbar stores up to **100** steps (including heal strokes, WB picks, straighten, perspective warps, presets, and Auto runs).
- **⋮ → Copy edit recipe** copies a compact `clearit-recipe:...` text string of your current slider values (excluding another photo's dust spots or crop) to the clipboard.
- **⋮ → Paste edit recipe** applies a copied recipe onto any open photo.
- **⋮ → Reset all** resets everything back to neutral (undoable).

---

## 10. Saving, sharing & Proof Cards

Tap **Save** (or **⋮ → Share**):

| Format | Notes |
|---|---|
| **JPEG** | Quality 50–100 (default 95). Preserves camera EXIF (date, camera, lens, exposure); **GPS is stripped** for privacy. Tags `Software = Clearit TrueLight`. |
| **PNG** | Lossless, keeps alpha transparency. |
| **WebP** | Compact lossy format, keeps alpha transparency. |

Tick **Save as Before / After proof card** to export a side-by-side comparison stamped with `BEFORE` / `AFTER · TrueLight v3 (Zero AI)` and real measured deltas (`DR`, `Clip`, `Noise σ`, `Detail %`, `Block %`).

Files save to **`Pictures/Clearit`**. Your original file is never modified.

---

## 11. Tips for common problems

| Problem | Recommended starting point |
|---|---|
| Forwarded WhatsApp / blurry web JPEG | **Auto → Clean JPEG**, or `JPEG deblock 65–80`, `Color NR 40`, `Focus rescue 25` |
| Handheld camera shake | **De-Shake** preset, adjust `Shake angle` until edges lock crisp |
| Crooked receipt or whiteboard | **Retouch → Perspective → Auto-detect → Apply flatten**, then **Doc & Text** preset |
| Uneven skin blotches (keep pores!) | **Smooth Portrait** preset or `Skin smooth 35–55` |
| Purple/green glow on tree branches vs sky | `Defringe (CA) 45–80` |
| Dark subject against bright window | **Auto → Backlit HDR** or `Smart HDR 60–80`, `Highlights −30` |
| Tilted horizon | **Size & Rotate → Auto-level horizon** |
| Mixed/weird indoor color cast | **Retouch → Pick WB** and tap a white wall, napkin, or grey shirt |
| Flash red eyes | **Retouch → Red-eye** and tap each red pupil |
| Tiny pimple, dust speck, or stray wire | **Retouch → Heal**, size brush slightly larger than spot, brush/tap |
| Small photo for printing | **Size & Rotate → 2× or 3×** |

---

## 12. FAQ

- **Does Clearit use AI or upload my photos?** No. Clearit has zero `INTERNET` permission, zero cloud calls, zero analytics, and zero generative AI models.
- **Why do I have to uninstall v2 once to install v3?** Earlier releases were signed with ephemeral CI debug keys. Starting with **v3.0.0**, Clearit uses a permanent 4096-bit RSA release keystore, so all future updates install cleanly in place.
- **Why does painting Heal spots ask to clear Perspective/Straighten first?** Heal strokes are stored in source-image coordinates so rotations never shift them; apply Heal spots before straightening/flattening for 1:1 pixel accuracy.
- **Is the super-resolution upscaler AI?** No — it uses gamma-correct linear-light **Lanczos-3** + **Irani–Peleg Iterative Back-Projection (IBP)**, which strictly respects the real captured pixels without inventing faces or text.
- **Where are my photos saved?** `Pictures/Clearit` (never overwrites originals).
