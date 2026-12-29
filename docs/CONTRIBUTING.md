# Contributing to Clearit

Thank you for helping keep Clearit fast, honest, private, and 100% free of AI hallucinations.

## Core Principles (Non-Negotiable)
1. **Zero AI / Zero Hallucinations:** Every feature must be deterministic classical math, optical physics, or perceptual color science. No neural networks, diffusion models, or black-box weights.
2. **Zero Network / Privacy First:** Never add `INTERNET`, analytics, accounts, crash trackers, or cloud SDKs. GPS stays stripped on JPEG export.
3. **Pure-Kotlin Engine:** All image math lives in `app/src/main/java/com/clearit/engine/` with zero Android imports so it runs fast on JVM tests and matches 1:1 between preview and export.
4. **Transparent Controls:** Auto profiles and presets must map directly onto visible, user-editable sliders and geometry fields.

## Development Workflow
1. Fork or branch from `main` (e.g. `feat/my-improvement` or `fix/bug-name`). Never push directly to `main`.
2. Keep changes focused and add objective JVM unit tests (under `app/src/test/java/com/clearit/engine/`) and/or Robolectric UI tests (`MainActivityTest.kt`).
3. Verify locally before opening a pull request:
   ```bash
   ./gradlew testDebugUnitTest
   ./gradlew assembleDebug
   ./gradlew lintDebug
   ```
4. Open a PR against `main` with a brief summary of what changed and how you verified it. GitHub Actions (**Build Android APK**) runs tests and builds the debug APK automatically.

## Releases & Signing
- Do **not** commit keystores, passwords, or secrets.
- Official release signing uses repository secrets on `alakmar344/Clearit` (see [BUILDING.md](BUILDING.md)).
- Merging into `main` runs `.github/workflows/Release.yml`, which builds, signs with the permanent release key, and publishes/updates **[Releases → Latest](https://github.com/alakmar344/Clearit/releases/latest)**.
- When cutting a new major/minor/patch version:
  1. Bump `versionName` and `versionCode` in `version.properties`.
  2. Add `docs/releases/v<versionName>.md`.
  3. Update `CHANGELOG.md` and `docs/` if user-facing behavior changed.

For a deeper repository guide, playbooks, and known edge cases, read [`../AGENTS.md`](../AGENTS.md).
