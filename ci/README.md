# CI workflow mirrors

The live GitHub Actions workflows run directly from `.github/workflows/`:

| Live workflow | Mirror in `ci/workflows/` | Purpose |
|---|---|---|
| `.github/workflows/Release.yml` | `workflows/release.yml` | Validates permanent signing secrets, runs unit tests, builds R8-minified signed `clearit-v<versionName>.apk` + `.sha256`, records cert SHA-256, and creates/updates the GitHub Release (`releases/latest`). |
| `.github/workflows/build-apk.yml` | `workflows/build-apk.yml` | Runs unit tests, builds debug APK, and uploads test reports and APK artifacts on every push and PR. |

Whenever you edit `.github/workflows/Release.yml` or `.github/workflows/build-apk.yml`, mirror the exact same change in `ci/workflows/` (historically maintained here for tooling without `workflow` scope).

See [`../docs/BUILDING.md`](../docs/BUILDING.md) for signing secrets and versioning rules.
