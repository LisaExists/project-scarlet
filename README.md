# Project Scarlet

**Make the Android Netflix app cleaner, ad-free, and genuinely yours.**

[![Android Module Build](https://github.com/LisaExists/project-scarlet/actions/workflows/android-build.yml/badge.svg)](https://github.com/LisaExists/scarlet/actions/workflows/android-build.yml)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![libxposed API 102](https://img.shields.io/badge/libxposed-API%20102-B3261E)
![Runtime Discovery](https://img.shields.io/badge/Netflix-runtime%20discovery-E50914?logo=netflix&logoColor=white)

Project Scarlet is an Xposed (`libxposed` API 102) module for the official Netflix Android app. It lets you block ads, automate tedious playback prompts, strip out UI clutter, customize subtitles, and re-theme the entire app — all from a clean Material 3 Manager app.

Every feature is **off by default**, so you only turn on what you actually want.

---

## Features

### Ad Blocking
- **Skip video ads** — Skips pre-roll, mid-roll, and post-roll VOD ads while leaving ad-free titles and live streams untouched.
- **Hide pause ads** — Removes the display ads that pop up when you pause playback, keeping normal pause and resume controls intact.

### Playback & Player Comfort
- **Auto-Skip Intro & Recap** — Automatically hits Skip Intro and Skip Recap as soon as they appear.
- **Auto-Dismiss "Still Watching?"** — Keeps playback going without interrupting your binge.
- **Post-Play Control** — Choose Netflix's default countdown, jump straight to the next episode, or stay full-screen to watch the credits.
- **Hide Player Thumbs & Rating** — Removes the rating buttons from the player top bar so long episode titles stop wrapping awkwardly.
- **Hide Maturity Rating Banner** — Removes the age/content advisory overlay at the start of episodes.
- **Remember Player Brightness** — Saves your manual player brightness slider level and restores it across episodes and restarts.
- **Custom Subtitles** — Adjust subtitle size (`75%`–`175%`), raise subtitles higher from the bottom edge (`0`–`96 dp`), and enable high-contrast styling.

### Declutter & Browsing
Turn off any combination of clutter without leaving awkward blank spaces behind:
- **Hide Games** — Removes the Games tab, filter chips, and game rows.
- **Hide Clips & Moments** — Removes the Clips tab, Moments shelves, and the player Clip button.
- **Hide Home Billboard** — Removes the giant featured banner at the top of Home.
- **Hide New & Hot Tab** — Removes the New & Hot tab and filter chip.
- **Hide Promo & Banner Rows** — Strips out Tudum promos, trailer rows, and upsell shelves.
- **Hide Top 10 Rows** — Hides ranked Top 10 carousels.
- **Disable Autoplay Previews** — Stops preview trailers from auto-playing and making noise while browsing (fullscreen playback and PiP still work normally).
- **Default Launch Tab** — Open Netflix directly into **Home**, **Search**, or **My Netflix**.

### Themes & Theme Studio
- **11 Built-in Presets** — Includes all 4 Catppuccin flavours (**Latte**, **Frappé**, **Macchiato**, **Mocha**), **AMOLED Midnight**, **Scarlet Obsidian**, **Amethyst Velvet**, **Emerald Noir**, **Cyber Cyan**, **Warm Amber**, and **Classic Netflix**.
- **Visual & CSS Editing** — Tweak colors, corner radius, borders, surface transparency (`35%`–`100%`), spacing, and typography visually or via CSS variables, and save your own themes.
- **In-Netflix Live Preview** — Test draft themes directly inside Netflix with a collapsible tuning bar. Hitting **Apply** or **Discard** closes Live Preview cleanly so it won't pop back up on your next launch.
- **True Black Letterboxing** — Video player backgrounds stay locked to `#000000` so dark themes never tint black bars.

### Manager App
- Organized into 5 tabs (**Home**, **AdBlock**, **Playback**, **Declutter**, **Themes**) with quick presets and instant in-app search.
- **Backup & Restore** — Export and import settings and saved themes as a single `.scarlet.json` file.
- **Runtime Discovery Status** — View the installed APK fingerprint and whether semantic target discovery has completed.

---

## Getting Started

### What You Need
- **Android 8.0 or newer**
- A **rooted device** running **LSPosed** or **Vector** with **libxposed API 102** support
- **Netflix for Android** (`com.netflix.mediaclient`). The current static-analysis baseline is `9.96.1` (build `74920`); runtime compatibility still requires device validation. The resolver is not gated to a hardcoded version list.

### Setup
1. Grab the latest APK from [GitHub Releases](https://github.com/LisaExists/project-scarlet/releases) and install it.
2. Open **LSPosed / Vector Manager**, enable **Project Scarlet**, select **only Netflix (`com.netflix.mediaclient`)** in its scope, and tap **Apply**.
   > **Vector tip:** Project Scarlet locks its allowed scope to Netflix only (`staticScope=true`), but Vector still asks you to manually check Netflix and tap **Apply** once.
3. Open **Project Scarlet** and confirm the status card shows **Module Active** and runtime-discovery status.
4. Toggle on the features you want, then tap **App Info → Force Stop** and reopen Netflix.

---

## When Netflix Updates

Netflix obfuscates its app differently on every release. Project Scarlet fingerprints the installed APK and discovers hook targets from semantic DEX evidence and structural signatures. An APK update invalidates the previous cache and triggers a fresh discovery pass automatically. If a target is missing or ambiguous, the affected feature remains disabled rather than using a stale mapping.

There is no per-release mapping JSON, registry sync, or manual mapping update step. See [the runtime discovery guide](docs/updating-netflix.md) for the resolver lifecycle and extension process.

---

## Safety & Privacy

- **Netflix-only scope** — Never loads into or hooks any other app.
- **Hands off sensitive internals** — Never touches DRM/Widevine, login/accounts, subscription entitlements, or Netflix's isolated anti-tamper processes.
- **Safe by default** — Every feature starts disabled, and any unrecognized Netflix build or mismatched hook fails closed automatically.
- **No noisy or invasive logs** — Routine logging is off unless you explicitly unlock hidden diagnostics (tap the version pill 7 times), and diagnostic logs never record tokens, URLs, titles, or account info.

---

## Documentation & Development

Want to dig into how theming works, map a new Netflix build, or compile Project Scarlet yourself?

- **[Theme System & Developer Guide](docs/theming.md)** — Token schema, CSS variable syntax, Live Preview architecture, and letterboxing rules.
- **[Netflix Runtime Discovery](docs/updating-netflix.md)** — DexKit discovery, APK fingerprint cache, structural validation, and adding semantic resolvers.
- **[Netflix 9.93.0 Investigation Notes](docs/investigation/initial-netflix-ad-analysis.md)** — Initial static analysis log.

<details>
<summary><strong>Building & testing locally</strong></summary>

### Prerequisites
- JDK 17
- Android SDK (`platforms;android-37.0` and `build-tools;37.0.0`)
- Gradle 9.5.1
- Python 3

### Run Tests & Build Debug APK
```bash
# Python source-contract & runtime-discovery tests
python3 -m unittest discover -s tests -v

# JVM unit tests + debug APK (outputs to app/build/outputs/apk/debug/app-debug.apk)
gradle :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

### Runtime discovery tests
```bash
python3 -m unittest discover -s tests -v
gradle :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

</details>
