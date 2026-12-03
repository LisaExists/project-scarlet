# Updating Project Scarlet for New Netflix Versions

Netflix obfuscates internal classes, methods, fields, and AAPT2 resource IDs on every release. To prevent crashes or mis-targeted hooks after a Netflix update, Project Scarlet uses a **Schema v1 mapping profile** gated by a strict, fail-closed `classes4.dex` SHA-256 check.

When Netflix updates, you can either let the **automated GitHub Actions updater workflow** open a verified PR automatically, or run the local discovery & registry-sync CLI in minutes to **hot-import** a JSON profile directly into Scarlet Manager (no APK rebuild needed) or ship it as a built-in profile.

> **Safety Boundary**: Project Scarlet's mapping profiles cover **only** ad-blocking, passive diagnostics, Hawkins/View theming, pure-black (`#FF000000`) video letterboxing guards, and UI declutter. They never touch Widevine/DRM, account/entitlement logic, or isolated anti-tamper processes. The APK fetcher uses documented Aurora Store dispenser, Google Play (`apkeep`), direct-URL, or local-bundle inputs only and never solves or bypasses CAPTCHAs or anti-bot challenges.

---

## 1. How the Mapping Profile, Index & Fail-Closed Gate Work

| Component | File | Role |
| --- | --- | --- |
| `NetflixMappingProfile` | `app/src/main/java/dev/projectscarlet/hooks/NetflixMappingProfile.java` | Pure-Java Schema v1 data model, JSON parser, strict validator (87 canonical symbols: 62 required core keys + 25 optional UI Declutter keys so legacy 62-symbol JSONs remain backwards-compatible, `schemaVersion == 1`, 64-char hex `classes4Sha256`, non-zero `playerRootViewId`, valid color roles), and canonical formatter. |
| `NetflixBuildRegistry` | `app/src/main/java/dev/projectscarlet/hooks/NetflixBuildRegistry.java` | Computes the SHA-256 of `classes4.dex` inside Netflix's installed APK (`sourceDir`) and resolves profiles in strict order: **1)** matching custom imported profile (`MATCHED_CUSTOM`), **2)** matching built-in profile (`MATCHED_BUILTIN`), **3)** fail closed (`UNSUPPORTED_BUILD`, `profile == null`, all hooks stay disabled). Built-in profile builders are auto-synced from `mappings/netflix-*.json` between `// BEGIN GENERATED BUILT-IN PROFILES` and `// END GENERATED BUILT-IN PROFILES`. |
| Canonical built-in JSONs & index | `mappings/netflix-9.93.0-74889.json`, `mappings/index.json` | Verified Schema v1 profiles (currently Netflix `9.93.0` / `74889`, 87 symbols, 164 color resource IDs, `classes4.dex` SHA-256 `46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76`) plus the generated `mappings/index.json` manifest sorted newest-first. |
| Discovery CLI | `tools/update_netflix_mappings.py` | Scans a JADX-decompiled Netflix APK using stable, non-obfuscated structural & semantic anchors to emit and verify a complete Schema v1 JSON profile. Supports `--apk` (standalone APK or split `.xapk`/`.apks`/directory), `--output-dir`, and `--sync-registry`. |
| Registry Sync Tool | `tools/sync_netflix_registry.py` | Validates all `mappings/netflix-*.json` files, sorts descending by `(versionCode, versionName)` so the newest build is always `getDefaultBuiltInProfile()`, regenerates `mappings/index.json` and the generated section of `NetflixBuildRegistry.java`, and supports `--check` for CI verification. |
| APK Fetcher / Normalizer | `tools/fetch_netflix_apk.py` | Fetches or normalizes `com.netflix.mediaclient` into a single `netflix-base.apk` (extracting the split APK containing `classes4.dex` and `AndroidManifest.xml`), computes its `classes4.dex` SHA-256, and checks `mappings/index.json` to skip already-mapped builds. |
| Automated CI Workflow | `.github/workflows/update-netflix-mappings.yml` | Runs weekly (`Monday 06:00 UTC`) and on manual `workflow_dispatch`: fetches the base APK, exits early if already mapped, temporarily decompiles with SHA-256-verified JADX `1.5.7`, runs discovery + `--sync-registry`, verifies Python & Gradle JVM unit tests + debug APK assembly, cleans up all temporary APK/decompiled files, and opens/updates a PR containing only `mappings/` and `NetflixBuildRegistry.java`. |

---

## 2. Automated GitHub Actions Workflow (`Update Netflix mappings`)

The `.github/workflows/update-netflix-mappings.yml` workflow keeps built-in mappings up to date without committing APKs or decompiled sources to Git.

### Workflow Triggers & Manual Dispatch Inputs

- **Scheduled**: Weekly every Monday at `06:00 UTC` (`cron: "0 6 * * 1"`), defaulting to `apk_source: auto` (automatically selecting `google-play` when `GOOGLE_PLAY_EMAIL` + `GOOGLE_PLAY_AAS_TOKEN` secrets are configured, otherwise falling back to `aurora`) and `open_pr: true`.
- **Manual (`workflow_dispatch`)** in **Actions -> Update Netflix mappings -> Run workflow**:

| Input | Type | Default | Description |
| --- | --- | --- | --- |
| `apk_source` | choice (`auto`, `google-play`, `aurora`, `direct-url`) | `auto` | Source used by `tools/fetch_netflix_apk.py` to obtain `com.netflix.mediaclient` (`auto` prefers `google-play` when secrets are configured, else `aurora`). |
| `apk_url` | string | `""` | Direct HTTP(S) link to a Netflix `.apk`, `.xapk`, or `.apks` bundle (required only when `apk_source == direct-url`). |
| `force_update` | boolean | `false` | Re-decompile and regenerate even if the APK's `classes4.dex` SHA-256 is already present in `mappings/index.json`. |
| `open_pr` | boolean | `true` | Push branch `chore/netflix-mapping-<version>-<code>` and open/update a Pull Request when `mappings/` or `NetflixBuildRegistry.java` change. |

### Repository Secrets & Variables

Configure the following in **Settings -> Secrets and variables -> Actions** depending on your chosen `apk_source`:

| Name | Kind | Used When | Purpose |
| --- | --- | --- | --- |
| `AURORA_DISPENSER_URL` | Secret or Variable (optional) | `apk_source == aurora` (or `auto` fallback) | Custom Aurora Store token dispenser URL. Defaults to `https://auroraoss.com/api/auth` when unset. If the public dispenser is rate-limited or unavailable, the workflow fails cleanly without bypassing challenges. |
| `GOOGLE_PLAY_EMAIL` | Secret | `apk_source == google-play` or `auto` | Google account email passed to EFF `apkeep -d google-play -e <email>`. When both Google Play secrets are set, `auto` selects `google-play` automatically. |
| `GOOGLE_PLAY_AAS_TOKEN` | Secret | `apk_source == google-play` or `auto` | Google Play AAS token passed to EFF `apkeep -d google-play -t <token> --accept-tos`. |

> **Zero leaked artifacts**: Temporary downloaded APKs (`${RUNNER_TEMP}/netflix-apk`), JADX (`${RUNNER_TEMP}/jadx`), and decompiled sources (`${RUNNER_TEMP}/decompiled`) are deleted immediately after verification and also guarded by an `if: always()` cleanup step. The PR commits **only** `mappings/` and `app/src/main/java/dev/projectscarlet/hooks/NetflixBuildRegistry.java`.

---

## 3. Check Your Installed Netflix Build in Scarlet Manager

Before generating a local mapping, check what Netflix build is installed on your device:

1. Open **Project Scarlet Manager** (`dev.projectscarlet`).
2. Scroll to the **Netflix Version & Mapping** card (**Build Compatibility**).
   - It shows the installed Netflix `versionName (versionCode)`, the live computed `classes4.dex` SHA-256 prefix, and the compatibility badge (`Verified Built-in`, `Custom Profile`, or `Update Needed`).
3. Tap **Copy Build Info** to copy the exact version and full 64-character `classes4.dex` SHA-256 to your clipboard:
   ```text
   Netflix 9.94.0 (75100) | classes4.dex SHA-256: <64-hex-chars>
   ```

---

## 4. Local Step-by-Step Workflow for a New Netflix Release

### Step 1: Fetch or Normalize the Base Netflix APK & Decompile

If you have a split bundle (`.xapk`, `.apks`, `.zip`, or directory of split APKs) or want to fetch via Aurora / Google Play (`apkeep`) / direct URL, normalize it first with `tools/fetch_netflix_apk.py`:

```bash
# Normalize a local split bundle (.xapk / .apks / .apk / directory)
python3 tools/fetch_netflix_apk.py \
  --source local \
  --input /path/to/netflix-<version>.xapk \
  --out-dir downloads/netflix-<version>

# Or fetch via Aurora dispenser (requires apkeep on PATH)
python3 tools/fetch_netflix_apk.py \
  --source aurora \
  --out-dir downloads/netflix-latest
```

Then decompile the normalized `netflix-base.apk` with [`jadx`](https://github.com/skylot/jadx):

```bash
jadx --show-bad-code --threads-count 2 \
  -d decompiled/netflix-<version> \
  downloads/netflix-<version>/netflix-base.apk
```

Verify the output directory contains both `sources/p000o/` and `resources/AndroidManifest.xml`. (Both `downloads/` and `decompiled/` are listed in `.gitignore`.)

### Step 2: Run the Automated Mapping Discovery CLI & Registry Sync

Run `tools/update_netflix_mappings.py` with `--output-dir mappings --sync-registry` to write `mappings/netflix-<version>-<code>.json` and automatically regenerate `mappings/index.json` + `NetflixBuildRegistry.java`:

```bash
python3 tools/update_netflix_mappings.py \
  decompiled/netflix-<ver> \
  --apk downloads/netflix-<ver>/netflix-base.apk \
  --output-dir mappings \
  --sync-registry
```

Useful CLI flags:

- `--apk <path>` — Computes `classes4.dex` SHA-256 from a standalone `.apk`, split bundle (`.xapk`/`.apks`/`.zip`), or split-APK directory.
- `--classes4-sha256 <hex>` — Supplies the 64-char hex digest manually (from **Copy Build Info**) when the APK file isn't local.
- `--output <file.json>` — Writes the generated Schema v1 mapping JSON to an exact path.
- `--output-dir <dir>` — Automatically writes `netflix-<versionName>-<versionCode>.json` inside `<dir>`.
- `--sync-registry` — Invokes `tools/sync_netflix_registry.py` after writing to regenerate `mappings/index.json` and `NetflixBuildRegistry.java`.
- `--verify <expected.json>` — Verifies 100% exact match against an existing mapping JSON (exits non-zero on any diff).
- `--dry-run` — Runs full discovery, anchor reporting, and Schema v1 validation without writing files or syncing the registry.

You can also run the registry sync/check tool standalone at any time:

```bash
# Regenerate mappings/index.json and NetflixBuildRegistry.java from mappings/netflix-*.json
python3 tools/sync_netflix_registry.py

# Verify mappings/index.json and NetflixBuildRegistry.java are in sync (CI check)
python3 tools/sync_netflix_registry.py --check
```

### Step 3A: Hot-Import Immediately in Scarlet Manager (No Rebuild Required)

Once `mappings/netflix-<ver>-<code>.json` is generated:

1. Transfer the `.json` file to your device (or copy its JSON text).
2. Open **Project Scarlet Manager** and scroll to **Netflix Version & Mapping**.
3. Tap **Import Mapping** and choose either:
   - **Import .json File** (opens Android's document picker; max 512 KB), or
   - **Paste Mapping JSON** (validates live before saving).
4. Scarlet validates the Schema v1 JSON via `NetflixBuildRegistry.validateCustomMappingJson`, saves it to LSPosed Remote Preferences (`customMappingJson`), and updates the compatibility badge to **Custom Profile** when the `classes4.dex` hash matches your installed Netflix build.
5. Tap **App Info** in the top Quick Actions bar (or open Android App Info for Netflix) and tap **Force stop**, then relaunch Netflix so `ScarletModule` binds the new profile cleanly.

To revert back to built-in profiles at any time, tap **Reset to Built-in Mapping**.

### Step 3B: Ship as a Built-in Profile and Rebuild (Optional)

When using `--output-dir mappings --sync-registry` (or after running `python3 tools/sync_netflix_registry.py`):

1. Review the updated `mappings/netflix-<ver>-<code>.json`, `mappings/index.json`, and `app/src/main/java/dev/projectscarlet/hooks/NetflixBuildRegistry.java`.
2. Run the full verification suite:
   ```bash
   python3 tools/sync_netflix_registry.py --check
   python3 -m unittest discover -s tests -v
   gradle :app:testDebugUnitTest :app:assembleDebug --no-daemon
   ```

---

## 5. Troubleshooting Partial Matches & Anchor Updates

If a major Netflix refactor changes an internal string, class hierarchy, or layout structure, `tools/update_netflix_mappings.py` prints a structured per-symbol report (`[OK]` vs `[FAIL]`) and exits non-zero rather than writing a broken profile.

Common cases and how to resolve them:

- **`0 candidates` for a symbol**: Search `decompiled/netflix-<ver>/sources/` for nearby stable strings (e.g., `LogCompanion` tag, Kotlin `toString()` field names, public `com.netflix.*` class references, or Hawkins `Token` imports), then update the matching byte-filter bucket and resolver in `tools/update_netflix_mappings.py`.
- **`Multiple candidates` (ambiguous match)**: Tighten the secondary structural check (field types, constructor parameter count, or cross-reference from an already-resolved symbol) so exactly one class matches.
- **`resources.playerRootViewId` unresolved**: Check `PlayerActivity.java` for the fragment field inflating the player layout XML, then verify the root view's `android:id` resolves in `resources/res/values/public.xml` or via its `_res_0x7f......` suffix.
- **Aurora dispenser HTTP 403 / 429 / HTML challenge**: Public Aurora Store dispensers occasionally rate-limit shared GitHub runners. Set `AURORA_DISPENSER_URL` to a self-hosted dispenser, switch `apk_source` to `google-play` with `GOOGLE_PLAY_EMAIL` + `GOOGLE_PLAY_AAS_TOKEN`, or trigger `workflow_dispatch` with `apk_source: direct-url`.
- **`Imported mapping ... but installed build hash differs`**: Netflix frequently rolls out split APKs or regional builds with the same `versionName` (`9.94.0`) but a different `versionCode` / `classes4.dex` SHA-256. Re-verify using **Copy Build Info** on the target device and make sure you decompiled the exact base APK installed on that device.
- **Hooks still inactive after hot-import**: Confirm LSPosed/Vector is connected, `com.netflix.mediaclient` is checked in scope, the **Build Compatibility** badge shows **Custom Profile** (or **Verified Built-in**), individual feature toggles are switched on, and Netflix was **Force stopped** after importing.
