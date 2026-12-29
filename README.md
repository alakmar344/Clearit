# Clearit

**Zero-AI, offline Android photo enhancer & restoration suite — zero cloud, zero subscriptions, zero watermarks, zero hallucinations.**

[![Latest Release](https://img.shields.io/github/v/release/alakmar344/Clearit?label=latest%20release&color=00c88c)](https://github.com/alakmar344/Clearit/releases/latest)
[![Build Android APK](https://github.com/alakmar344/Clearit/actions/workflows/build-apk.yml/badge.svg)](https://github.com/alakmar344/Clearit/actions/workflows/build-apk.yml)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3ddc84)
![Zero AI · Offline](https://img.shields.io/badge/AI-Zero%20%C2%B7%20100%25%20Offline-1e293b)

### **[Download the latest APK → GitHub Releases (Latest)](https://github.com/alakmar344/Clearit/releases/latest)**

Open a photo, pick **Smart Auto** (or one of **8 physical restoration profiles**), fine-tune **25 transparent sliders** in **32-bit float linear light**, retouch blemishes/red-eye/white-balance/perspective deterministically, inspect with **Clipping Zebras** and **Focus Peaking**, and export a full-resolution result — or a measured **Before / After Proof Card**.

---

## Why Clearit beats cloud AI & classic 8-bit editors

- **Cloud AI enhancers** upload your photos, lock features behind subscriptions or watermarks, smear micro-texture into plastic wax, and **hallucinate fake faces, teeth, limbs, and garbled text**.
- **Classic 8-bit editors** band smooth skies, twist hues under bright highlights, and leave **glowing halos** around mountains, rooflines, and silhouettes.
- **Clearit TrueLight™ v3** runs fast, verifiable, **100% deterministic optical physics & classical computer vision** right on your phone — every output pixel is grounded in your real photo.

| What people usually ask AI to do | How Clearit does it deterministically (Zero AI) |
|---|---|
| **Magic Eraser / Blemish & Wire Heal** | Local bounding-box **harmonic boundary diffusion** + best-match **exemplar high-frequency texture transfer** copied from real surrounding pixels. |
| **Red-Eye Flash Fix** | Chromaticity-ratio neutralization restores natural pupils while keeping bright white specular catchlights untouched. |
| **Restore Compressed WhatsApp / Web JPEGs** | 6-tap H.264/HEVC-style **8×8 macroblock loop filter** + **4:2:0 Oklab chroma deblocking** + flat-zone ringing cleanup (no blurry wax). |
| **Motion Unblur & Soft-Focus Rescue** | **Isotropic PSF** Focus Rescue + 2×2 structure-tensor **directional line-PSF** Motion Deblur via damped, noise-gated Richardson-Lucy deconvolution. |
| **Skin Retouch (without plastic wax)** | Oklab **dual-band frequency separation** evens mid-frequency blotches inside a feathered skin mask while keeping ~88% of authentic micro-pore texture and crisp eyes/brows/lips. |
| **Fix Purple/Green Backlit Lens Fringes** | Edge-localized **Oklab lateral chromatic aberration defringe** leaves flat flowers, foliage, and clothing vivid. |
| **Document Scanner & Horizon Fix** | Exact **8-DOF projective homography** + classical connected-component quad detector + Sobel edge-angle **auto-level horizon** with inscribed crop. |
| **Auto White Balance** | Analytic **von Kries inverse** neutral picker (`Pick WB`) + grey-world/white-patch estimator over low-chroma candidates. |
| **Backlit HDR & Haze Removal** | Halo-free **Fast Guided Filter** multi-scale log-luminance Smart HDR + per-channel dark-channel dehaze + chromatic highlight reconstruction. |
| **Upscaling (2×–4×)** | Gamma-correct linear-light **Lanczos-3** + **Irani–Peleg Iterative Back-Projection (IBP)** for provable pixel faithfulness. |

---

## Key Features at a Glance

- **8 Restoration Profiles (`Auto`):** *Smart Auto*, *Backlit HDR*, *Night Clean*, *Haze Cut*, *Focus Rescue*, *Doc & Board*, *Portrait*, and *Clean JPEG* — with adjustable strength (0–150%), Light/Color/Detail scope, and live **Optical Proof Report**.
- **17 Built-in Presets + Local Recipes:** Including *TrueLight HDR*, *Focus Rescue*, *Doc & Text*, *Clean JPEG*, *Smooth Portrait*, and *De-Shake*, plus **Your saved recipes** (stored on-device) and **Copy / Paste edit recipe** via clipboard.
- **25 Transparent Sliders:**
  - *Light (7):* Smart HDR, Exposure (±3 EV), Contrast, Highlights, Shadows, Whites, Blacks.
  - *Color (4):* Temperature, Tint, Vibrance (skin-tone protected), Saturation.
  - *Detail (13):* Focus rescue, Motion deblur, Shake angle, Doc & board, JPEG deblock, Defringe (CA), Skin smooth, Clarity, Texture, Dehaze, Sharpening, Noise reduction, Color noise reduction.
  - *Effects (1):* Linear-light radial Vignette.
- **Interactive Retouch Tab (Zero AI):** **Heal**, **Red-eye**, **Pick WB**, and **Perspective** (4 draggable corner pins + classical Auto-Detect).
- **Size & Rotate:** Lossless 90°/flip, **Straighten** (−15°…+15° with inscribed crop), **Auto-level horizon**, and 1×/2×/3×/4× optical super-resolution.
- **Compare & Inspect:** Draggable split view, press-and-hold peek, 8× pinch zoom, live **Histogram**, **Clipping Zebras**, and **Focus Peaking**.
- **Export & Privacy:** Full-resolution **JPEG / PNG / WebP** to `Pictures/Clearit` (camera EXIF preserved, GPS stripped), optional **Before / After Zero-AI Proof Card**, direct Share, and **zero `INTERNET` permission**.

---

## Install & Updates

1. Always grab the newest APK from **[Releases → Latest](https://github.com/alakmar344/Clearit/releases/latest)**.
2. Open the downloaded `clearit-v*.apk` on Android 8.0+ (allow “install unknown apps” if prompted).
3. Optional: verify the file checksum against the attached `.sha256` file and confirm the permanent signing certificate SHA-256:
   `18:64:24:EF:5A:CA:83:CD:0D:E2:65:13:90:F0:29:62:8D:FA:E9:18:EF:EB:9B:A4:A3:3A:DF:FA:D0:07:B2:6D`

> **One-time migration notice:** Releases before `v3.0.0` used ephemeral debug keys on CI. Uninstall any `v1`/`v2` build **once** when moving to `v3.0.0+`; from `v3.0.0` onward every future update installs cleanly in place with your saved recipes intact.

---

## Build & Verify

```bash
./gradlew testDebugUnitTest   # Pure-Kotlin engine + Robolectric UI tests
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease     # R8-minified, resource-shrunk release APK
./gradlew lintDebug           # Android lint
```

Requires **JDK 17+** and **Android SDK platform 34** (`build-tools;34.0.0`). See [docs/BUILDING.md](docs/BUILDING.md) for signing and automated release publishing details.

---

## Project Layout

```text
├── AGENTS.md                  Complete rules, invariants, playbooks & roadmap for AI agents
├── version.properties         Single source of truth for versionName & versionCode
├── .github/workflows/         CI build (build-apk.yml) & signed release (Release.yml)
├── docs/
│   ├── USER_GUIDE.md          End-user manual (all 8 tabs, Retouch, recipes & export)
│   ├── ARCHITECTURE.md        Layers, 14-stage pipeline, analyzer & UI architecture
│   ├── ALGORITHMS.md          Mathematical reference for every non-AI optical filter
│   ├── BUILDING.md            Local builds, permanent RSA signing & release workflow
│   ├── CONTRIBUTING.md        Branch/PR guidelines, coding rules & verification steps
│   └── releases/              Per-version release notes
└── app/src/main/java/com/clearit/
    ├── MainActivity.kt        8-tab Material 3 editor, Retouch controls, recipes & dialogs
    ├── EditorViewModel.kt     State, draft/preview rendering, heal/WB/quad actions & export
    ├── engine/                Pure-Kotlin TrueLight v3 engine (zero Android imports)
    ├── io/BitmapIO.kt         Decode, encode, MediaStore, GPS-free EXIF & Proof Card
    └── ui/                    CompareImageView (overlays & retouch tools), HistogramView
```

---

## Documentation

- **[Latest Release Download](https://github.com/alakmar344/Clearit/releases/latest)** — always links to the newest signed APK
- **[User Guide](docs/USER_GUIDE.md)** — step-by-step walkthrough of every feature, tool, preset & tip
- **[Architecture](docs/ARCHITECTURE.md)** — layers, 14-stage pipeline, analyzer & memory model
- **[Algorithms Reference](docs/ALGORITHMS.md)** — formulas & computational-photography details
- **[Building & Releasing](docs/BUILDING.md)** — SDK setup, permanent release signing & CI workflows
- **[Contributing](docs/CONTRIBUTING.md)** — workflow, conventions & test expectations
- **[Agent Guide (`AGENTS.md`)](AGENTS.md)** — full rules, repo map, playbooks & invariants for coding agents
- **[Changelog](CHANGELOG.md)** — version-by-version history
