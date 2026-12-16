# Project Scarlet Theme System — Developer Documentation

This document describes the architecture, data model, CSS parser, Netflix 9.93.0 runtime hooks, live preview pipeline, customization workflows, testing strategy, and intentional safety exclusions of the Project Scarlet Theme System (`dev.projectscarlet`).

> **Scope & Build Pinning**: All runtime hooks are strictly scoped to `com.netflix.mediaclient` `9.93.0` (build `74889`, `classes4.dex` SHA-256 `46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76`), disabled by default, quiet by default, and **fail closed** on unknown builds or core reflection mismatches.


> **Runtime migration status (December 2026):** The legacy 9.93.0 mappings described below are historical implementation details and test fixtures, not a current runtime compatibility guarantee. The DexKit migration now resolves selected ad-blocking and playgraph targets directly from the installed APK. Theme/Hawkins methods, player UI classes, and AAPT2 resource IDs do not yet have runtime resolvers on this branch, so those theme hooks must remain fail-closed until that separate discovery work is complete. See [Netflix Runtime Discovery](updating-netflix.md) for the current resolver lifecycle and supported target set.

---

## Table of Contents

1. [Architecture Overview](#1-architecture-overview)
2. [`ScarletTheme` Schema & Extensibility](#2-scarlettheme-schema--extensibility)
3. [`ScarletThemeCss` Parser & Formatter](#3-scarletthemecss-parser--formatter)
4. [Token Derivation, Alpha Preservation & Guards](#4-token-derivation-alpha-preservation--guards)
5. [Netflix 9.93.0 Runtime Mappings (Android & Hawkins Compose)](#5-netflix-9930-runtime-mappings-android--hawkins-compose)
6. [Hook Safety, Build Pinning & Fail-Closed Design](#6-hook-safety-build-pinning--fail-closed-design)
7. [Supported Colour Properties (12 Tokens)](#7-supported-colour-properties-12-tokens)
8. [Supported Structural, Layout & Typography Properties (8 Tokens)](#8-supported-structural-layout--typography-properties-8-tokens)
9. [Built-in Presets & Official Catppuccin Palettes](#9-built-in-presets--official-catppuccin-palettes)
10. [Creating, Customizing & Sharing CSS Themes](#10-creating-customizing--sharing-css-themes)
11. [Saving, Reloading & Distributing Custom Themes](#11-saving-reloading--distributing-custom-themes)
12. [Preview Architecture (In-Netflix Live Preview & In-Studio Preview)](#12-preview-architecture-in-netflix-live-preview--in-studio-preview)
13. [How to Add a New Customizable Property](#13-how-to-add-a-new-customizable-property)
14. [Testing Themes](#14-testing-themes)
15. [Properties That Cannot or Must Not Be Themed](#15-properties-that-cannot-or-must-not-be-themed)

---

## 1. Architecture Overview

The Theme System spans two Android processes connected through **LSPosed API 102 Remote Preferences** (`ScarletConfig.REMOTE_PREFS_GROUP = "project-scarlet"`), sharing a pure-Java core (`ScarletTheme` + `ScarletThemeCss`) with zero Android runtime dependencies so that JVM unit tests, Theme Studio's in-app preview, and Netflix runtime hooks execute the **exact same token resolvers**.

```mermaid
flowchart LR
    subgraph Manager["Manager Process (dev.projectscarlet)"]
        MA["MainActivity\n(Toggle + 6-dot Swatch + Preview Banner)"]
        TE["ThemeEditorActivity\n(Colours | Appearance | CSS Tabs)"]
        TTSV["ThemeTokenSpecimenView\n(Honest M3 Token & Style Specimen)"]
        CTS["CustomThemeStore\n(Private JSON SharedPreferences)"]
        TE <--> CTS
        TE --> TTSV
        MA --> TE
    end

    subgraph IPC["LSPosed API 102 Remote Preferences (project-scarlet)"]
        RP["Saved: enableCustomTheme, customThemeCss\nDraft: previewThemeActive, previewThemeCss,\npreviewThemeNonce, previewThemeToken"]
    end

    subgraph Netflix["Hooked Process (com.netflix.mediaclient 9.93.0)"]
        SM["ScarletModule\n(OnSharedPreferenceChangeListener)"]
        NTE["NetflixThemeEngine\n(effectiveTheme() + Compose & View Hooks)"]
        SNAP["Compose Snapshot State\n(o.ayz.d / o.ayw.a)"]
        HUD["Collapsible Live Preview Panel\n(Pill + Drawer: Presets, 5 Sliders,\nApply / Edit in Studio / Discard)"]
        UI["Netflix Hawkins Compose\n+ Android Views / Epoxy / Resources"]
        SM --> NTE
        NTE --> SNAP
        SNAP --> UI
        NTE --> UI
        NTE --> HUD
    end

    MA -- "Write (XposedService)" --> RP
    TE -- "Write (XposedService)" --> RP
    RP -- "Read-only + Change Callback" --> SM
    HUD -- "Explicit Intent + EXTRA_PREVIEW_TOKEN\n+ EXTRA_PREVIEW_DRAFT_CSS" --> TE
```

### Key Process Responsibilities

| Component | Package / File | Role |
| --- | --- | --- |
| `ScarletConfig` | `app/src/main/java/dev/projectscarlet/ScarletConfig.java` | Defines Remote Preferences group (`project-scarlet`), saved theme keys, live-preview draft keys, and authenticated preview HUD intent actions/extras (`EXTRA_PREVIEW_TOKEN`, `EXTRA_PREVIEW_DRAFT_CSS`). |
| `ScarletTheme` | `app/src/main/java/dev/projectscarlet/theme/ScarletTheme.java` | Pure-Java immutable theme schema (`Colors`, `Shapes`, `Layout`, `Typography`), 11 immutable built-in presets, and production token resolvers shared between runtime hooks and Theme Studio's token specimen. |
| `ScarletThemeCss` | `app/src/main/java/dev/projectscarlet/theme/ScarletThemeCss.java` | Pure-Java CSS custom-property parser, validator, derived-token generator, and lossless `:root { ... }` formatter. |
| `CustomThemeStore` | `app/src/main/java/dev/projectscarlet/theme/CustomThemeStore.java` | Local private JSON-backed `SharedPreferences` (`scarlet_custom_themes`) for user-saved custom themes (never modifies built-in presets). |
| `ScarletModule` | `app/src/main/java/dev/projectscarlet/hooks/ScarletModule.java` | Xposed API 102 entry point inside `com.netflix.mediaclient`; listens to Remote Preferences and enables `NetflixThemeEngine` whenever `enableCustomTheme || previewThemeActive`. |
| `NetflixThemeEngine` | `app/src/main/java/dev/projectscarlet/hooks/NetflixThemeEngine.java` | Installs build-pinned Hawkins Compose, Compose shape/border/spacing primitive, Android View/Epoxy/Resources, Activity window, letterboxing lock, and collapsible Floating Preview Panel hooks; triggers live Compose recomposition (`o.ayz.d`/`o.ayw.a`) and active View tree invalidation. |
| `ThemeEditorActivity` | `app/src/main/java/dev/projectscarlet/ThemeEditorActivity.java` | Material 3 categorized Theme Studio (`Colours`, `Appearance`, `CSS`), Saved Themes manager, In-Netflix Live Preview launcher, and `PREF_PREVIEW_TOKEN`-authenticated HUD callback handler (with `EXTRA_PREVIEW_DRAFT_CSS` round-trip). |
| `ThemeTokenSpecimenView` | `app/src/main/java/dev/projectscarlet/ThemeTokenSpecimenView.java` | Honest Material 3 token & style specimen (8 labeled swatch pills + real Android `GradientDrawable`/`TextView` samples over a checkerboard backdrop) styled live by `ScarletTheme`'s production resolvers. Replaces the old `NetflixPreviewView` Canvas mockup. |

### Remote Preference Keys (`ScarletConfig`)

| Constant | Key | Type | Default | Purpose |
| --- | --- | --- | --- | --- |
| `PREF_ENABLE_CUSTOM_THEME` | `enableCustomTheme` | `boolean` | `false` | Master toggle for saved custom theme. |
| `PREF_CUSTOM_THEME_CSS` | `customThemeCss` | `String` | `""` | Saved CSS string formatted by `ScarletThemeCss.format(...)`. |
| `PREF_PREVIEW_ACTIVE` | `previewThemeActive` | `boolean` | `false` | Activates isolated In-Netflix Live Preview mode without modifying saved theme settings. |
| `PREF_PREVIEW_THEME_CSS` | `previewThemeCss` | `String` | `""` | Draft theme CSS active during live preview. |
| `PREF_PREVIEW_NONCE` | `previewThemeNonce` | `long` | `0L` | Monotonic timestamp bumped on every draft edit to guarantee live Compose recomposition. |
| `PREF_PREVIEW_TOKEN` | `previewThemeToken` | `String` | `""` | Random per-session UUID authenticating `ACTION_PREVIEW_*` intents dispatched from the in-Netflix HUD back to `ThemeEditorActivity`. |
| `PREF_DEBUG_LOGGING` | `debugLogging` | `boolean` | `false` | Gates routine `Log.INFO`/`Log.WARN` diagnostics across all hooks (bounded to 200 events). |

---

## 2. `ScarletTheme` Schema & Extensibility

`ScarletTheme` is an immutable, Android-free value class divided into four logically separated sub-models:

```java
public final class ScarletTheme {
    public final Colors colors;         // 12 opaque ARGB colour tokens
    public final Shapes shapes;         // cornerRadiusScale, borderWidthScale, surfaceOpacity
    public final Layout layout;         // spacingScale
    public final Typography typography; // fontFamily, fontScale, fontWeightOffset, letterSpacingSp
    ...
}
```

### Sub-Model Details

1. **`ScarletTheme.Colors`** (12 immutable opaque `int` fields — alpha channel normalized to `0xFF` via `opaque()`):
   - Brand & Player: `accent`, `accentPressed`, `onAccent`, `scrubber`
   - Surfaces & Borders: `background`, `surfaceLow`, `surface`, `surfaceHigh`, `navBar`, `border`
   - Typography & Icons: `textPrimary`, `textSecondary`
   - Flat convenience fields (`theme.accent`, `theme.border`, etc.), getters (`getAccent()`, `getColors()`, etc.), `getTokenColor(cssVar)`, and `withTokenColor(cssVar, argb)` mirror `colors.*`.

2. **`ScarletTheme.Shapes`** (singleton `Shapes.DEFAULT`, clamps out-of-range/NaN/infinite inputs in constructor):
   - `cornerRadiusScale`: `float`, default `1.0f`, range `[0.0f, 2.5f]`
   - `borderWidthScale`: `float`, default `1.0f`, range `[0.0f, 2.5f]`
   - `surfaceOpacity`: `float`, default `1.00f`, range `[0.35f, 1.00f]` (`35%`–`100%`)
   - `isDefault()` allows runtime hooks to fast-path when no shape customization is active.

3. **`ScarletTheme.Layout`** (singleton `Layout.DEFAULT`):
   - `spacingScale`: `float`, default `1.0f`, range `[0.80f, 1.25f]`
   - `isDefault()` fast-path check.

4. **`ScarletTheme.Typography`** (singleton `Typography.DEFAULT`):
   - `fontFamily`: `FontFamily` enum — `DEFAULT("default")`, `SANS_SERIF("sans-serif")`, `SERIF("serif")`, `MONOSPACE("monospace")`, `CURSIVE("cursive")` (with `fromCssValue(String)` supporting quoted or unquoted case-insensitive names)
   - `fontScale`: `float`, default `1.0f`, range `[0.85f, 1.20f]`
   - `fontWeightOffset`: `int`, default `0`, range `[-200, 200]`
   - `letterSpacingSp`: `float`, default `0.0f`, range `[-0.5f, 2.0f]`
   - `isDefault()` fast-path check.

### Extensibility Model

- **Immutable Copy-on-Write**: `theme.toBuilder()`, `theme.withColors(...)`, `theme.withShapes(...)`, `theme.withLayout(...)`, `theme.withTypography(...)`, and per-property `with*` helpers always construct a new `ScarletTheme`, keeping presets and active runtime snapshots thread-safe for `volatile` publication across UI and binder threads.
- **Section Isolation**: Adding a property to `Shapes`, `Layout`, or `Typography` — or adding a fifth sub-model — keeps `Colors` and all existing preset color definitions untouched because every sub-model provides a `DEFAULT` instance and clamps invalid values defensively in its constructor.

---

## 3. `ScarletThemeCss` Parser & Formatter

`ScarletThemeCss` is the canonical serialization format stored in Remote Preferences (`customThemeCss`, `previewThemeCss`), stored in `CustomThemeStore`, edited in Theme Studio's CSS tab, and shared via clipboard.

### Syntax Support

- Accepts either a standard `:root { ... }` block or bare `--token: value;` declarations separated by semicolons and/or newlines.
- Strips `/* ... */` block comments before parsing (an unterminated `/*` records an error).
- Token names are case-insensitive (normalized with `Locale.US`) and must match one of the 20 tokens in `ALL_TOKEN_NAMES` (`COLOR_TOKEN_NAMES` 12 + `SHAPE_TOKEN_NAMES` 3 + `LAYOUT_TOKEN_NAMES` 1 + `TYPOGRAPHY_TOKEN_NAMES` 4).
- Empty or blank CSS returns `ScarletTheme.defaultTheme()` with `matchedTokens = 0`, zero warnings, and zero errors.

### Supported Value Formats

| Category | Accepted Formats | Notes |
| --- | --- | --- |
| **Colours** (`parseColor`) | `#RGB`, `#RRGGBB`, `#AARRGGBB`, `rgb(r, g, b)`, `rgba(r, g, b, a)` | `#RGB` expands each nibble (`c * 17`); `rgb`/`rgba` channels must be `0..255`; `rgba` alpha accepts `0.0..1.0` or `0%..100%`. Stored palette colors are normalized opaque (`0xFFRRGGBB`); Netflix's original token alpha is preserved dynamically at resolution time. |
| **Scale numbers** (`parseScaleNumber`) | Plain float (`1.25`), `x`-suffixed (`1.25x`), percentage (`125%` → `1.25`) | Used by `--corner-radius-scale`, `--border-width-scale`, `--surface-opacity`, `--spacing-scale`, and `--font-scale`. Rejects `NaN`/`Infinity`. |
| **Signed integers** (`parseSignedInt`) | Signed or unsigned integer (`-200`, `0`, `+100`, `200`) | Used by `--font-weight-offset`. |
| **Scaled pixels** (`parseSpValue`) | Float with optional `sp` suffix (`0.5sp`, `-0.5`, `1.25sp`) | Used by `--letter-spacing`. |
| **Font family** (`FontFamily.fromCssValue`) | Unquoted or single/double-quoted enum CSS value (`default`, `sans-serif`, `'serif'`, `"monospace"`, `cursive`) | Case-insensitive. |

### Validation Diagnostics (`ParseResult`)

`ScarletThemeCss.parse(String css)` never throws on user input and always returns a usable `ParseResult`:

- `result.theme`: Always non-null (falls back to `ScarletTheme.defaultTheme()` for unspecified/invalid tokens).
- `result.matchedTokens`: Number of distinct known tokens successfully parsed.
- `result.errors`: Fatal syntax/type errors (`isValid()` is `errors.isEmpty()`):
  - Unterminated CSS comment, unexpected nested `{`, unmatched `}`, unclosed `{`
  - Malformed declaration (missing `:`), missing value
  - Invalid color, invalid numeric scale/opacity/weight/letter-spacing, or unknown `--font-family` value
- `result.warnings`: Non-fatal notices (`isValid()` remains `true`):
  - Ignored non-token CSS properties (not starting with `--`)
  - Unknown `--*` theme tokens (forward compatibility)
  - Out-of-range numeric properties automatically clamped to their schema bounds (e.g., `Clamped --surface-opacity from 0.20 to 0.35`)

### Lossless Formatting

`ScarletThemeCss.format(ScarletTheme)` emits a clean, deterministic `:root { ... }` block grouped with section comments (`/* Colours */`, `/* Shapes & Components */`, `/* Layout & Spacing */`, `/* Typography */`), formatting colors as `#RRGGBB`, floats to `%.2f` (with `sp` unit on `--letter-spacing`), integers verbatim, and font families as canonical CSS values. Parsing the formatted output reproduces an equal `ScarletTheme` (`ScarletThemeCss.parse(ScarletThemeCss.format(t)).theme.equals(t)`).

---

## 4. Token Derivation, Alpha Preservation & Guards

### Automatic Secondary Token Derivation

When a CSS theme omits secondary color tokens, `ScarletThemeCss.buildColorsWithDerivations(...)` automatically derives harmonious values from the provided `--accent` and/or `--background` (otherwise falling back to `ScarletTheme.defaultTheme()`, Scarlet Obsidian):

| Omitted Token | Trigger | Derivation Formula |
| --- | --- | --- |
| `--accent-pressed` | `--accent` specified | `ScarletTheme.darken(accent, 0.72f)` (scales R/G/B by `0.72`) |
| `--on-accent` | `--accent` specified | `ScarletTheme.bestOnColor(accent)` — WCAG 2.1 relative luminance contrast ratio comparing `#FFFFFF` (`1.05 / (L + 0.05)`) vs `#111111` (`(L + 0.05) / (L_dark + 0.05)`), picking whichever has higher contrast |
| `--scrubber` | `--accent` specified | Same color as `--accent` |
| `--surface-low` | `--background` specified | `ScarletTheme.lighten(background, 0.08f)` |
| `--surface` | `--background` specified | `ScarletTheme.lighten(background, 0.14f)` |
| `--surface-high` | `--background` specified | `ScarletTheme.lighten(background, 0.20f)` |
| `--nav-bar` | `--background` specified | `ScarletTheme.lighten(background, 0.05f)` |
| `--border` | Any of `--background`, `--surface-high`, or `--text-secondary` specified | `ScarletTheme.deriveBorder(surfaceHigh, textSecondary)` = `blend(surfaceHigh, textSecondary, 0.25f)` |

### Alpha Preservation & Elevated Surface Opacity

- **Original Alpha Preservation**: `preserveAlpha(originalArgb, targetRgb)` copies the upper 8 alpha bits `(originalArgb & 0xFF000000)` onto the themed RGB bits. Translucent Netflix tokens (such as disabled states, `white-t*`/`gray-t*` translucent chrome, or `red-t*` tints) keep their exact transparency.
- **Transparent / Scrim / Player Exclusion**: `resolveHawkinsToken` immediately returns `null` (unchanged) when `(originalArgb >>> 24) == 0`, when `tokenName` starts with `"black-t"` (poster/player scrims), or when `tokenName` contains `"scrim"`, `"overlay"`, `"transparent"`, `"video"`, `"player"`, or `"letterbox"`. Raw `"black"` and `#FF000000` canvas color resources (`0x7f060033`, `0x7f060126`, etc.) also take an `allowBlackSurface` flag that is `false` whenever a fullscreen video player activity is resumed so video letterboxing stays pure `#FF000000`.
- **Single-Modulation Guard (`o.fDf.c`)**: Netflix builds its Hawkins color map (`C11403fDi`) inside `o.fDf.c(o.pcc, o.avO, int)` (`classes2.dex`) by calling `o.fDg.e(...)`. `NetflixThemeEngine` tracks `HAWKINS_COLOR_MAP_BUILD_DEPTH` inside `o.fDf.c` so `C11403fDi` caches raw unmodulated colors and `o.fDg.e` applies `surfaceOpacity` exactly once at draw time (preventing alpha squaring like `0.5² = 0.25`).
- **Elevated-Only Surface Opacity**: `applySurfaceOpacity(originalArgb, targetRgb, shapes.surfaceOpacity)` multiplies the original alpha channel by `shapes.surfaceOpacity` (`0.35..1.00`, i.e. `35%`–`100%`) **only** for elevated surface tokens and elevated `colors.xml` resources:
  - Low: `surface-low`, `dialog--surface`, `dialog--surface-content`, `banner--surface`, `input--surface*`, `button--surface-supplemental*`, `button-icon--surface-supplemental*`, `content-bar--surface`, `placeholder--surface`, `avatar--surface-placeholder`, `gray-950/900/800`
  - Mid: `surface-mid`, `sheet--surface`, `popover--surface`, `action-list-item--surface`, `card--surface-standard`, `chip--surface*`, `checkbox--surface*`, `switch--surface-android*`, `tag--surface-fill/supplemental`, `tooltip--surface`, `toast--surface`, `button--surface-secondary/tertiary*`, `button-icon--surface-secondary/tertiary*`, `gray-700` (BottomNav!)
  - High: `surface-high`, `surface-highlight`, `surface-highlight-dim`, `surface-highlight-subtle`, `card--surface-utility`, `gray-600/500`
  - Android `colors.xml`: elevated low/mid/high surface IDs and navigation bar IDs (`0x7f060039`, `0x7f06001c`, `0x7f060091`).
  - Root canvas tokens (`surface`, `card--surface-canvas`, `surface-system-info-subtle`, `black`) and root canvas resources (`0x7f060033`, `0x7f060126`, etc.) always use `preserveAlpha` so the app backdrop never becomes translucent.

### Dimension & Layout Guards

`ScarletTheme` enforces strict structural invariants across both Hawkins tokens (`resolveHawkinsDimensionDp`) and direct Compose/View primitive hooks:

1. **Responsive Breakpoint Guard**: Any token whose name contains `"viewport"` or `"max-width"` immediately returns `null`. This protects Netflix's 12 layout breakpoint tokens (`viewport-width-*-min`, `viewport-height-*-min`, `sheet--max-width`, `toast--max-width`) so phone/tablet layouts never break.
2. **Circle / Full-Pill Radius Guard (`>= 9999f` Dp, `>= 999px` GradientDrawable)**: `resolveCornerRadiusDp` / `resolveBorderRadiusDp` and `NetflixThemeEngine.resolveComposeCornerPx` leave `<= 0dp` and `>= 9999dp` (`avatar--border-radius-circle`, `border-radius-9999`, circular icon buttons) untouched. Non-circular Dp radii are scaled by `cornerRadiusScale` and clamped to **`[0, 32]dp`**. For `GradientDrawable`, `shouldScaleGradientCornerPx` skips `<= 0px` and `>= 999px`.
3. **Zero-Width Border Guard**: `resolveBorderWidthDp` keeps `<= 0dp` (e.g. `border-width-0`) untouched; positive widths are scaled by `borderWidthScale` and clamped to **`[0, 4]dp`**.
4. **Spacing Token & Window-Inset Guard (`[1.0, 48.0]dp`)**: `resolveSpacingDp` scales only values in `[1.0, 48.0]dp` so zero padding, negative values, and large window/status/navigation bar insets (`> 48dp`) are never distorted. `resolveSpacingPx` leaves `<= 0px` untouched.
5. **View Pixel Guards**:
   - `resolveViewCornerRadiusPx(origPx)`: leaves `<= 0` untouched; clamps `round(origPx * cornerRadiusScale)` to `[0, max(origPx * 3, 96)]`.
   - `resolveBorderWidthPx(origPx)` / `resolveViewStrokeWidthPx(origPx)`: leaves `<= 0` untouched; clamps `round(origPx * borderWidthScale)` to `[0, max(origPx * 3, 24)]`.
6. **Typography Clamping**:
   - `resolveFontWeight(origWeight)`: clamps `origWeight + fontWeightOffset` strictly to `[100, 900]`.
   - Compose `TextStyle` scaling checks `isSpTextUnit` (`(packed & 0xFF00000000L) == 0x100000000L`) and scales both `fontSize` and `lineHeight` proportionally by `fontScale`.
   - View `TextView` scaling (`o.fRJ.e`, `o.gTW.<init>`) records per-view baselines in `WeakHashMap`s so live slider drags rescale idempotently without compounding.

---

## 5. Netflix 9.93.0 Runtime Mappings (Android & Hawkins Compose)

All hook targets below were verified directly against decompiled Netflix `9.93.0` (build `74889`).

### Compose Hawkins & Primitive Hooks

| Subsystem | DEX | Class & Signature | Role in `NetflixThemeEngine` |
| --- | --- | --- | --- |
| **Token Name** | `classes2.dex` | `com.netflix.hawkins.consumer.tokens.Token.d() : String` | Reads the canonical Hawkins token string (implemented by `Token$a` Color, `Token$c` Dimension, `Token$d` Typography). |
| **Color Map Build Guard** | `classes2.dex` | `o.fDf.c(o.pcc, o.avO, int) : o.fDi` | Tracks `HAWKINS_COLOR_MAP_BUILD_DEPTH` while `C11403fDi` populates its cached token map so `o.fDg.e` does not double-modulate `surfaceOpacity`. |
| **Compose Color** | `classes2.dex` | `o.fDg.e(Token$a, o.avO) : long` | Central Compose Hawkins color resolver (1,858 call sites). Subscribes to Compose Snapshot state (`touchSnapshotState()`), skips while building `o.fDf.c` or Scarlet HUD, checks sRGB packed format `(colorLong & 63L) == 0L`, resolves via `resolveHawkinsToken(..., !isVideoPlayerResumed())`, and repacks `((long) mapped) << 32`. |
| **Compose Dimensions (Snapshot + Static)** | `classes2.dex` | `o.fDl.a(Token$c, o.avO) : float` & `o.fDl.b(Token$c) : float` | `o.fDl.a` subscribes to Snapshot state only (actual Compose corner/border/spacing scaling happens at primitive hooks below to guarantee zero `scale²` double-scaling); static `o.fDl.b` scales non-Compose Hawkins dimensions via `resolveHawkinsDimensionDp`. |
| **Compose Corner Radius** | `classes.dex` | `o.Wr.e(long, o.bbi) : float` (field `a: float` Dp) & `o.Wx.b(float)` / `o.Wx.d(float,float,float,float)` | Hooks Compose `DpCornerSize.toPx` (`o.Wr.e`) using `resolveComposeCornerPx` (preserving `0dp` and `>= 9999dp` circles, clamping to `[0, 32]dp`) and touches Snapshot state in `o.Wx` (`RoundedCornerShape`) factories for live recomposition. |
| **Compose Border Width** | `classes.dex` | `o.Gl.<init>(float, o.aGX, o.aHO)` & `o.Ge.b/e` / `o.Gj.a` | Hooks Compose `BorderModifierNodeElement` (`o.Gl.<init>`) to scale positive border widths via `resolveBorderWidthDp` (`[0, 4]dp`) with zero double-scaling; touches Snapshot state in `o.Ge` / `o.Gj` factories for live updates. |
| **Compose Spacing & Padding** | `classes.dex` | `o.NA$i.<init>(float, boolean, o.NA$f)`, `o.OT.<init>(float,float,float,float,boolean,o.pbN)`, `o.Pa.<init>(float,float,float,float)` | Hooks `Arrangement.spacedBy` (`o.NA$i`), `Modifier.padding` (`o.OT`), and `PaddingValuesImpl` (`o.Pa`) via `resolveSpacingDp` (`[1, 48]dp` guard) with Snapshot subscription for live density updates. |
| **Compose Typography** | `classes2.dex` | `o.fDL.a(Token$d, o.avO) : o.aXn` | Central Compose Hawkins `TextStyle` resolver (281 call sites). Subscribes to Snapshot state; clones `o.aXn` via its 13-arg copy method `o.aXn.c(...)` (`classes.dex`), updating `fontSize`, `lineHeight`, `fontWeight` (`o.aYK`), `fontFamily` (`o.aYy`), and `letterSpacing`. |
| **Live Recomposition State** | `classes.dex` | `o.ayz.d(Object)` & `o.ayw.a()` / `o.ayw.a(Object)` | Allocates a single `ParcelableSnapshotMutableState<Integer>` initialized to `0`. Compose hooks read `.a()` to subscribe; preference or live-panel edits increment the revision on `Looper.getMainLooper()`, recomposing active Compose screens immediately. |

### Android View, Epoxy & Resource Hooks

| Subsystem | DEX / Framework | Class & Signature | Role in `NetflixThemeEngine` |
| --- | --- | --- | --- |
| **Hawkins View Colors** | `classes2.dex` | `o.fRG.a(Token$a) : int` & `o.fRG.e(Token$a, Appearance, int) : int` | Maps Hawkins View `ColorInt` tokens via `resolveHawkinsToken(..., !isVideoPlayerResumed())`. `o.fRG.e` respects explicit `Appearance.Light` unless `(flags & 1) != 0`. |
| **View Outlines (Live)** | `classes2.dex` & `classes3.dex` | `o.dSM.getOutline(View, Outline)`, `o.gTY.getOutline(View, Outline)`, `o.gUO.getOutline(View, Outline)` | Dynamically scales poster/boxart (`o.dSM`), `NetflixTextButton` (`o.gTY`), and top-rounded card (`o.gUO`) corner radii at outline draw time via `resolveViewCornerRadiusPx`, refreshed live via `view.invalidateOutline()`. |
| **Image Border Drawable** | `classes3.dex` | `o.gUi.c() : void` | Idempotently scales `NetflixImageView` rounded corner radii (`a`), stroke width (`d`), and neutral border color (`b`) using `WeakHashMap<Object, GuiBaseline>` so live drags never compound. |
| **XML & Programmatic Shapes** | Android Framework & `classes3.dex` | `GradientDrawable.{setCornerRadius, setCornerRadii, setStroke, inflate}` & `o.gTJ.<init>(o.gTG)` | Scales View `<shape>` corners (guarded by `shouldScaleGradientCornerPx`, `< 999px`), stroke widths (`resolveBorderWidthPx`), and `o.gTJ` ripple `ShapeDrawable` mask (`RoundRectShape`). |
| **Epoxy List Spacing** | `classes.dex` | `o.bXm.getItemOffsets(Rect, View, RecyclerView, RecyclerView.s)` | Scales Epoxy `ItemDecoration` insets via `resolveSpacingPx` (skipping video player contexts); refreshed live via `RecyclerView.invalidateItemDecorations()`. |
| **View Typography** | `classes2.dex` & `classes3.dex` | `o.fRJ.e(View, Token$d)` & `o.gTW.<init>(Context, AttributeSet, int)` | Applies `fontScale`, `fontFamily` + `fontWeightOffset` (`Typeface.create(base, weight, italic)` on API 28+), and `letterSpacingSp` to Hawkins Views and `NetflixTextView` (`o.gTW`) using `WeakHashMap` baselines. |
| **Android Resources & Attributes** | Android Framework | `Resources.getColor`, `Resources.getColorStateList`, `TypedArray.getColor`, `TypedArray.getColorStateList`, `Resources.Theme.resolveAttribute` | Remaps verified Netflix 9.93.0 `0x7f06xxxx` color IDs via `resolveResourceColor(..., !isVideoPlayerResumed())` (single-state `ColorStateList`s only via `shouldRemapColorStateList`), plus a scoped `isNetflixBrandRedRgb` fallback for `0x7f06xxxx` and `0x7f04xxxx` color attributes. |
| **Activity Window & Panel** | Android Framework | `Activity.onResume()` & `Activity.onWindowFocusChanged(boolean)` | Tracks current resumed `Activity`, applies status/nav/opaque `DecorView` colors on non-player activities, locks video player windows to `#FF000000`, and syncs the collapsible Floating Preview Panel (guarded by `HUD_BUILD_DEPTH`). |
| **Letterboxing Guards** | Framework + `classes3.dex` | `View.setBackgroundColor(int)` (`0x7f0b00a8`), `o.jfT.onAttachedToWindow()`, `o.jfX.<init>(Context)` | Enforces pure `#FF000000` on `PlayerFragment` root (`0x7f0b00a8`), `PlaylistVideoView` (`o.jfT`), and `SimpleVideoView` (`o.jfX`). |

### Verified Netflix 9.93.0 Android Color Resource IDs (`resolveResourceColor`)

| Target Theme Role | Verified `0x7f06xxxx` Resource IDs (Sample / Key IDs) |
| --- | --- |
| `--accent` | `0x7f06003e`, `0x7f0609f2`, `0x7f0609b0`, `0x7f0602d4`, `0x7f0604ec`, `0x7f0609e1` (`#e52115` BottomNav badge), `0x7f0609d2` (`#f6121d`), `0x7f0609af`, `0x7f060065` (`#d0021b`) — plus any `0x7f06xxxx` matching `isNetflixBrandRedRgb` (`#E50914`, `#E52115`, `#F6121D`, `#B20710`, `#C11119`, `#D0021B`) |
| `--accent-pressed` | `0x7f0609d3`, `0x7f060972` (`#b20710`), `0x7f0603ef`, `0x7f0604ae` |
| `--background` *(guarded off in player)* | `0x7f060033`, `0x7f060023`, `0x7f060024`, `0x7f0604da`, `0x7f060126`, `0x7f060986`, `0x7f0609c6`, `0x7f0609e9`, `0x7f060a1f` |
| `--nav-bar` *(applies `surfaceOpacity`)* | `0x7f060039`, `0x7f06001c`, `0x7f060091` |
| `--surface-low` *(applies `surfaceOpacity`)* | `0x7f0604e4`, `0x7f0604f8`, `0x7f060a20`, `0x7f0600ca`, `0x7f060603`, `0x7f060998`, `0x7f0609e5` |
| `--surface` *(applies `surfaceOpacity`)* | `0x7f06003c` (`#221f1f`), `0x7f060082`, `0x7f0605f6`, `0x7f0605fe`, `0x7f0608cb`, `0x7f0602f4`, `0x7f0602f5`, `0x7f0604d4`, `0x7f0604e6`, `0x7f0600cb`, `0x7f06091a`, `0x7f06091b`, `0x7f0609d5` |
| `--surface-high` *(applies `surfaceOpacity`)* | `0x7f0600cc`, `0x7f0600b5`, `0x7f0608ca`, `0x7f0600a8`, `0x7f0600cd`, `0x7f0609b2`, `0x7f0600b3`, `0x7f0602f0`, `0x7f060050`, `0x7f0608c9`, `0x7f0605fa`, `0x7f060038`, `0x7f0600ce`, `0x7f0600cf`, and aliases |
| `--text-primary` | `0x7f060a27`, `0x7f0602c4`, `0x7f0604dd`, `0x7f0609d9`, `0x7f060040`, `0x7f060985`, `0x7f0609ea`, `0x7f0600d7`, `0x7f0604e7`, `0x7f0605f9`, `0x7f0605fb`, and aliases |
| `--text-secondary` | `0x7f0602d6`, `0x7f060a14`, `0x7f0605f5`, `0x7f0600d6`, `0x7f0605fd`, `0x7f06099a`, `0x7f0609eb`, `0x7f0600d5`, `0x7f0600d4`, `0x7f0600d3`, `0x7f0609bb`, `0x7f0600d2`, `0x7f0600d1`, `0x7f0600d0`, and aliases |

---

## 6. Hook Safety, Build Pinning & Fail-Closed Design

1. **Exact Build Gate (`Netflix993Build`)**:
   - Before reflecting on any Netflix symbol, `NetflixThemeEngine.install()` runs `Netflix993Build.matches(apkPath)`.
   - It opens the base APK `ZipFile`, computes the SHA-256 of `classes4.dex`, and requires an exact match against `46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76`. Unknown Netflix versions refuse installation silently (or log a debug warning when `debugLogging = true`).
2. **Process & Framework Guards (`ScarletModule`)**:
   - Both `onModuleLoaded` and `onPackageReady` immediately return for any process/package other than `com.netflix.mediaclient`.
   - Requires `getApiVersion() >= XposedInterface.API_102` and `(getFrameworkProperties() & PROP_CAP_REMOTE) != 0L`.
   - `META-INF/xposed/module.prop` declares `staticScope=true` with `scope.list` restricted solely to `com.netflix.mediaclient`.
3. **Fail-Closed Atomic Rollback for Core Hooks**:
   - Core hooks (`Token.d`, `o.fDg.e`, `o.fRG.a`, `o.fRG.e`, `Resources.getColor`, `Activity.onResume`, `Activity.onWindowFocusChanged`, `View.setBackgroundColor`) are verified and collected into a `pending` list.
   - If any core signature check or `module.hook(...)` call throws, the `catch` block immediately unhooks every handle in `pending`, leaves `installed = false`, and logs a single error class name — never leaving half-installed hooks.
   - Optional secondary hook groups (`o.fDf.c`, `Resources.getColorStateList`, `TypedArray.*`, `Resources.Theme.resolveAttribute`, `o.jfT`/`o.jfX`, `o.fDl`, `o.Wr`/`o.Wx`, `o.Gl`/`o.Ge`/`o.Gj`, `o.NA$i`/`o.OT`/`o.Pa`, `o.dSM`/`o.gTY`/`o.gUO`/`o.gUi`/`GradientDrawable`/`o.gTJ`, `o.bXm`, `o.fDL`/`o.fRJ`/`o.gTW`, `o.ayz`) catch and isolate reflection failures individually so core color theming and player window letterboxing locks remain functional even if an optional hook is skipped.
   - **HUD Self-Exclusion Guard**: Building and syncing the Floating Preview Panel increments a thread-local `HUD_BUILD_DEPTH` counter so Scarlet's own `GradientDrawable`/`TextView`/resource lookups are never intercepted by Scarlet's own hooks.
4. **Quiet Default & Privacy-Preserving Logging**:
   - All routine `Log.INFO` and `Log.WARN` diagnostics are gated on `debugLogging` (`false` by default).
   - High-frequency hook events use `logBounded(...)`, capped at `MAX_LOG_EVENTS = 200` per process lifetime, and emit only token names, resource IDs, or numeric dimension transitions — never user credentials, titles, URLs, or account data.
5. **Zero DRM / Entitlement / Anti-Tamper Touch**:
   - `NetflixThemeEngine` never hooks Widevine/DRM, authentication, session/entitlement checks, playback manifest/streaming pipelines, or Netflix's isolated anti-tamper processes (`:c:o.dQb`, `:a:o.dQc`, `:e:o.dQh`).

---

## 7. Supported Colour Properties (12 Tokens)

All 12 colour tokens are editable in the Theme Studio **Colours** tab (grouped into **Brand & Player**, **Surfaces & Borders**, and **Typography & Icons**) and in the **CSS** tab. Default values below correspond to the default preset (`Scarlet Obsidian`).

| CSS Property | Default | Group | Auto-Derived When Omitted? | Affected Netflix UI Surfaces & Tokens |
| --- | --- | --- | --- | --- |
| `--accent` | `#FF2A4B` | Brand & Player | Defaults to `#FF2A4B` | Primary brand buttons (`button--surface-brand`), brand borders (`border-product-brand`, `button-icon--border-brand`), brand foreground (`foreground-product-brand`), Android loader (`loader--surface-android-brand`), active tab indicator (`tab-item--border-accent`), `red-500`, `red-t*`, and `#E50914` resources. |
| `--accent-pressed` | `#B81430` | Brand & Player | `darken(--accent, 0.72)` | Pressed brand buttons (`button--surface-brand-pressed`, `button-icon--border-brand-pressed`), `red-600`, `0x7f0609d3`. |
| `--on-accent` | `#FFFFFF` | Brand & Player | `bestOnColor(--accent)` (WCAG `#FFFFFF`/`#111111`) | Text and icons rendered on top of `--accent` surfaces (`button--foreground-brand*`, `foreground-on-surface-product-brand`, `tag--foreground-offers-trailing`). |
| `--scrubber` | `#FF4563` | Brand & Player | Copies `--accent` | Video player progress track and thumb (`progress--surface-track`, `progress--surface-knob`) and Continue Watching progress bars. |
| `--background` | `#000000` | Surfaces & Borders | Defaults to `#000000` | Root app canvas (`surface`, `card--surface-canvas`, `surface-system-info-subtle`), opaque non-player `DecorView` & status bar, and `0x7f060033` / `0x7f060023` / `0x7f060024` / `0x7f0604da`. **Never applied to fullscreen video letterboxing.** |
| `--surface-low` | `#110D0F` | Surfaces & Borders | `lighten(--background, 0.08)` | Low-elevation cards, dialogs, banners, text inputs, supplemental buttons (`surface-low`, `dialog--surface`, `banner--surface`, `input--surface`, `button--surface-supplemental`). Alpha-modulated by `--surface-opacity`. |
| `--surface` | `#1C1519` | Surfaces & Borders | `lighten(--background, 0.14)` | Mid-elevation sheets, popovers, standard cards, action list items (`surface-mid`, `sheet--surface`, `popover--surface`, `action-list-item--surface`, `card--surface-standard`). Alpha-modulated by `--surface-opacity`. |
| `--surface-high` | `#2B2026` | Surfaces & Borders | `lighten(--background, 0.20)` | High-elevation surfaces, utility cards, elevated dialog controls (`surface-high`, `card--surface-utility`, `0x7f0600cc`, `0x7f0600cd`). Alpha-modulated by `--surface-opacity`. |
| `--nav-bar` | `#0A0809` | Surfaces & Borders | `lighten(--background, 0.05)` | Bottom navigation bar and opaque system navigation bar (`0x7f060039`, `0x7f06001c`, `Window.setNavigationBarColor` on non-player activities). |
| `--border` | `#3D2E36` | Surfaces & Borders | `blend(--surface-high, --text-secondary, 0.25)` | Neutral outlines, card/dialog/chip/input/supplemental button borders, and dividers (`border`, `border-subtle`, `border-dim`, `border-highlight*`, `card--border-standard`, `dialog--border*`, `chip--border*`, `input--border*`, `button--border-supplemental*`, `divider--border-*`, plus generic neutral `--border*` tokens excluding semantic error/warning/success/system/brand tokens). |
| `--text-primary` | `#FFFFFF` | Typography & Icons | Defaults to `#FFFFFF` | Primary text, headlines, active tab labels, primary links, and primary icons (`foreground`, `dialog--foreground-headline`, `sheet--foreground`, `popover--foreground`, `banner--foreground`, `action-list-item--foreground*`, `tab-item--foreground-selected`, `text-link--foreground-primary`, `button--foreground-secondary/tertiary/supplemental`). |
| `--text-secondary` | `#BFB2B8` | Typography & Icons | Defaults to `#BFB2B8` | Secondary descriptions, subtle captions, unselected tabs, chips, and input labels (`foreground-subtle`, `foreground-dim`, `dialog--foreground`, `dialog--foreground-fine-print`, `popover--foreground-body`, `tab-item--foreground`, `chip--foreground`, `input--foreground-label/description`, `action-list-item--foreground-description`). |

---

## 8. Supported Structural, Layout & Typography Properties (8 Tokens)

All 8 non-colour properties are backed by verified Netflix 9.93.0 hooks and exposed in the Theme Studio **Appearance** tab (with live readouts and per-property Reset buttons) as well as the **CSS** tab.

| CSS Property | Section | Default | Clamped Range | Accepted CSS Units | Verified Hooks & Guardrails |
| --- | --- | --- | --- | --- | --- |
| `--corner-radius-scale` | Shapes & Components | `1.00` | `0.00` – `2.50` | float, `x`, `%` | `o.Wr.e` / `o.Wx` (Compose `DpCornerSize.toPx`, skips `0dp` and `>= 9999dp` circles/pills, clamps `[0, 32]dp`), `o.fDl.b` (static Hawkins dimens), `o.dSM`/`o.gTY`/`o.gUO.getOutline` (live View outlines), `o.gUi.c` (`NetflixImageView` borders), `GradientDrawable.{setCornerRadius,setCornerRadii,inflate}` (`< 999px` guard), and `o.gTJ.<init>` (legacy button ripple mask). |
| `--border-width-scale` | Shapes & Components | `1.00` | `0.00` – `2.50` | float, `x`, `%` | `o.Gl.<init>` / `o.Ge` / `o.Gj` (Compose `BorderModifierNodeElement`, keeps `0dp` untouched, clamps `[0, 4]dp`, zero double-scaling), `o.fDl.b` (static Hawkins dimens), `o.gUi.c` (idempotent `NetflixImageView` stroke), and `GradientDrawable.setStroke`. |
| `--surface-opacity` | Shapes & Components | `1.00` | `0.35` – `1.00` (`35%`–`100%`) | float, `x`, `%` | `o.fDg.e` (with `o.fDf.c` single-modulation guard), `o.fRG.a/e`, and `resolveResourceColor` via `applySurfaceOpacity` — modulates elevated surface tokens & resources only (`surface-low/mid/high`, `gray-700`, dialogs, sheets, popovers, banners, cards, nav bar); never root canvas or scrims. |
| `--spacing-scale` | Layout & Spacing | `1.00` | `0.80` – `1.25` | float, `x`, `%` | `o.NA$i.<init>` (`Arrangement.spacedBy`), `o.OT.<init>` (`Modifier.padding`), `o.Pa.<init>` (`PaddingValuesImpl`) via `resolveSpacingDp` (`[1, 48]dp` window-inset guard), `o.bXm.getItemOffsets` (Epoxy `RecyclerView` spacing + live `invalidateItemDecorations`), and `o.fDl.b` (excludes `viewport*` and `max-width`). Studio offers quick chips: **Compact** (`0.85x`), **Default** (`1.00x`), **Comfortable** (`1.15x`). |
| `--font-family` | Typography | `default` | `default`, `sans-serif`, `serif`, `monospace`, `cursive` | keyword (quoted/unquoted) | `o.fDL.a` (maps to Compose `o.aYy` `c`/`e`/`d`/`b`/`a`), `o.fRJ.e` (Hawkins View), and `o.gTW.<init>` (`NetflixTextView`). |
| `--font-scale` | Typography | `1.00` | `0.85` – `1.20` | float, `x`, `%` | `o.fDL.a` (scales Compose `sp` `fontSize` and `lineHeight` proportionally), `o.fRJ.e`, and `o.gTW.<init>` (idempotent `WeakHashMap` baseline scaling). |
| `--font-weight-offset` | Typography | `0` | `-200` – `+200` | signed int (Studio step `100`) | `o.fDL.a` (shifts Compose `o.aYK` weight, clamped `[100, 900]`), `o.fRJ.e`, and `o.gTW.<init>` (`Typeface.create(base, weight, italic)` on API 28+). |
| `--letter-spacing` | Typography | `0.00sp` | `-0.50sp` – `2.00sp` | float or `sp` | `o.fDL.a` (packs Compose `sp` text unit into `o.aXn.c`), `o.fRJ.e`, and `o.gTW.<init>` (converts `sp` to `em` via `letterPx / targetPx`). |

---

## 9. Built-in Presets & Official Catppuccin Palettes

Built-in presets are declared in `ScarletTheme.buildPresets()` and exposed as an unmodifiable list via `ScarletTheme.presets()`. Every built-in preset starts with `Shapes.DEFAULT`, `Layout.DEFAULT`, and `Typography.DEFAULT`.

### Immutability Guarantees

- `ScarletTheme.presets()` returns `Collections.unmodifiableList(...)` containing immutable `ScarletTheme.Preset` records wrapping immutable `ScarletTheme` instances.
- Editing any color, shape, layout, or typography property in Theme Studio never mutates a preset; user customizations are saved separately in `CustomThemeStore`.
- Tapping **Restore Preset** or any individual property **Reset** icon always restores the exact original values of the selected `basePresetId`.

### All 11 Built-in Presets

| ID | Display Name | `--accent` | `--background` | `--surface` | `--nav-bar` | `--border` | `--text-primary` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `scarlet` | Scarlet Obsidian *(default)* | `#FF2A4B` | `#000000` | `#1C1519` | `#0A0809` | `#3D2E36` | `#FFFFFF` |
| `amoled` | AMOLED Midnight | `#FF1744` | `#000000` | `#121212` | `#000000` | `#2E2E2E` | `#FFFFFF` |
| `amethyst` | Amethyst Velvet | `#A855F7` | `#09070F` | `#1D1730` | `#0E0B18` | `#423666` | `#F8F5FF` |
| `emerald` | Emerald Noir | `#10B981` | `#060D0A` | `#152720` | `#09120E` | `#315446` | `#F2FFF9` |
| `cyan` | Cyber Cyan | `#06B6D4` | `#050B14` | `#132238` | `#08101C` | `#2E4C73` | `#F0FAFF` |
| `amber` | Warm Amber | `#F59E0B` | `#0D0A06` | `#261D12` | `#120E08` | `#523E29` | `#FFF9F0` |
| `classic` | Classic Netflix | `#E50914` | `#000000` | `#232323` | `#121212` | `#424242` | `#FFFFFF` |
| `catppuccin-latte` | **Catppuccin Latte** *(light)* | `#8839EF` | `#EFF1F5` | `#CCD0DA` | `#DCE0E8` | `#ACB0BE` | `#4C4F69` |
| `catppuccin-frappe` | **Catppuccin Frappé** | `#CA9EE6` | `#303446` | `#414559` | `#232634` | `#626880` | `#C6D0F5` |
| `catppuccin-macchiato` | **Catppuccin Macchiato** | `#C6A0F6` | `#24273A` | `#363A4F` | `#181926` | `#5B6078` | `#CAD3F5` |
| `catppuccin-mocha` | **Catppuccin Mocha** | `#CBA6F7` | `#1E1E2E` | `#313244` | `#11111B` | `#585B70` | `#CDD6F4` |

### Official Catppuccin Canonical 12-Token Mapping

| Token | Catppuccin Latte | Catppuccin Frappé | Catppuccin Macchiato | Catppuccin Mocha | Catppuccin Role |
| --- | --- | --- | --- | --- | --- |
| `--accent` | `#8839EF` | `#CA9EE6` | `#C6A0F6` | `#CBA6F7` | Mauve |
| `--accent-pressed` | `#6625BA` | `#A97AC9` | `#A27AD6` | `#A67FD6` | Pressed Mauve |
| `--on-accent` | `#FFFFFF` | `#232634` | `#181926` | `#11111B` | High-contrast on Mauve |
| `--scrubber` | `#D20F39` | `#E78284` | `#ED8796` | `#F38BA8` | Red (Latte/Frappé/Macchiato) / Pink (Mocha) |
| `--background` | `#EFF1F5` | `#303446` | `#24273A` | `#1E1E2E` | Base |
| `--surface-low` | `#E6E9EF` | `#292C3C` | `#1E2030` | `#181825` | Mantle |
| `--surface` | `#CCD0DA` | `#414559` | `#363A4F` | `#313244` | Surface0 |
| `--surface-high` | `#BCC0CC` | `#51576D` | `#494D64` | `#45475A` | Surface1 |
| `--nav-bar` | `#DCE0E8` | `#232634` | `#181926` | `#11111B` | Crust |
| `--border` | `#ACB0BE` | `#626880` | `#5B6078` | `#585B70` | Surface2 |
| `--text-primary` | `#4C4F69` | `#C6D0F5` | `#CAD3F5` | `#CDD6F4` | Text |
| `--text-secondary` | `#6C6F85` | `#A5ADCE` | `#A5ADCB` | `#A6ADC8` | Subtext0 |

---

## 10. Creating, Customizing & Sharing CSS Themes

### Customizing an Existing Preset in Theme Studio

1. Open **Project Scarlet** → **Appearance & Themes** → **Open Theme Studio**.
2. Tap any preset chip in **Built-in Presets** (e.g., **Catppuccin Mocha**). This sets it as the reference `basePresetId`.
3. Switch between the three synchronized editor tabs:
   - **Colours**: Tap any of the 12 colour rows to adjust RGB sliders or `#RRGGBB` hex in the Material 3 Color Picker dialog. Modified rows reveal an inline **Reset** icon to revert that single colour back to the base preset.
   - **Appearance**: Adjust **Shapes & Components** (Corner Radius Scale, Border Width Scale, Surface Opacity), **Layout & Spacing** (UI Spacing Density slider or Compact / Default / Comfortable chips), and **Typography** (Font Family chips, Font Scale, Font Weight Offset, Letter Spacing). Each control shows its live value and an individual **Reset** icon whenever it differs from the base preset.
   - **CSS**: View or edit the generated `:root { ... }` stylesheet directly. Edits in **Colours**, **Appearance**, and **CSS** stay **two-way synchronized** immediately.
4. Tap **Preview in Netflix** to verify in the live Netflix app, **Save Custom** to store a named copy in **Saved Themes**, or **Apply Theme** to persist and enable it.

### Creating a Theme from Scratch with Minimal Derived CSS

Because `ScarletThemeCss` automatically derives pressed states, contrast foregrounds, surface hierarchy, navigation bar, and neutral borders, a valid custom theme only needs `--accent` and `--background`:

```css
/* Minimal Solarized Teal — secondary surfaces, borders, scrubber & on-accent auto-derived */
:root {
  --accent: #2AA198;
  --background: #002B36;
  --text-primary: #FDF6E3;
  --text-secondary: #93A1A1;
}
```

When parsed, `ScarletThemeCss` automatically computes:
- `--accent-pressed`: `darken(#2AA198, 0.72)`
- `--on-accent`: `#111111` or `#FFFFFF` via WCAG 2.1 contrast
- `--scrubber`: `#2AA198`
- `--surface-low` / `--surface` / `--surface-high` / `--nav-bar`: `lighten(#002B36, 0.08 / 0.14 / 0.20 / 0.05)`
- `--border`: `blend(--surface-high, #93A1A1, 0.25)`

### Complete Multi-Category CSS Example (All 20 Tokens)

```css
/* Catppuccin Mocha — Compact & Crisp Edition */
:root {
  /* Colours */
  --accent: #CBA6F7;
  --accent-pressed: #A67FD6;
  --on-accent: #11111B;
  --scrubber: #F38BA8;
  --background: #1E1E2E;
  --surface-low: #181825;
  --surface: #313244;
  --surface-high: #45475A;
  --nav-bar: #11111B;
  --border: #585B70;
  --text-primary: #CDD6F4;
  --text-secondary: #A6ADC8;

  /* Shapes & Components */
  --corner-radius-scale: 1.35;
  --border-width-scale: 1.25;
  --surface-opacity: 0.94;

  /* Layout & Spacing */
  --spacing-scale: 0.90;

  /* Typography */
  --font-family: sans-serif;
  --font-scale: 1.05;
  --font-weight-offset: 100;
  --letter-spacing: 0.20sp;
}
```

---

## 11. Saving, Reloading & Distributing Custom Themes

### Local Storage (`CustomThemeStore`)

User-created themes are persisted privately inside the Manager app by `CustomThemeStore`:

- **Backing store**: `SharedPreferences("scarlet_custom_themes", Context.MODE_PRIVATE)`, key `saved_themes_v1`.
- **Format**: JSON array of `SavedTheme` objects:
  - `id`: UUID string
  - `name`: User display name (sanitized; defaults to `"Custom Theme"` if blank)
  - `basePresetId`: ID of the preset the user started from (used by **Restore Preset** and per-property **Reset** icons)
  - `css`: Canonical `ScarletThemeCss.format(currentTheme)` output
  - `updatedAtMs`: Epoch milliseconds (used to sort `listAll()` newest-first)
- **Operations in Theme Studio**:
  - **Save Custom**: Opens `dialog_save_theme.xml` offering **Save as New** and (if a saved theme is currently loaded) **Overwrite "\<name\>"**.
  - **Reload**: Tap any chip in the **Saved Themes** horizontal strip to load its CSS and restore its `basePresetId`. `MainActivity` also checks `CustomThemeStore.listAll()` so the home screen displays the matching saved theme name next to the 6-dot swatch strip.
  - **Delete**: Tap the close (`×`) icon on any saved theme chip and confirm in the delete dialog. Built-in presets are never affected.

### Distributing & Importing Themes

Themes are portable plain-text CSS snippets:

1. **Export**: Open the **CSS** tab in Theme Studio and tap **Copy CSS** (optionally tap **Format CSS** first for canonical formatting).
2. **Import**: Paste any `:root { ... }` snippet into the **CSS** tab; Theme Studio validates syntax live, displays matched token counts or warnings/errors, updates the preview immediately, and lets you **Save Custom**, **Preview in Netflix**, or **Apply Theme**.

---

## 12. Preview Architecture (In-Netflix Live Preview & In-Studio Preview)

Project Scarlet pairs **In-Netflix Live Preview Mode** (true native rendering + live interactive tuning directly inside the real Netflix app) with an honest **In-Studio Token Specimen** (`ThemeTokenSpecimenView`) inside Theme Studio. The old synthetic Canvas mockup (`NetflixPreviewView`) has been removed so Theme Studio never misrepresents how Netflix renders.

### Why Cross-Process Netflix Layout Inflation (`createPackageContext`) Is Impossible

Inflating Netflix's Compose or XML layouts directly inside `dev.projectscarlet` via `createPackageContext("com.netflix.mediaclient", CONTEXT_INCLUDE_CODE)` is fundamentally unworkable on modern Android:

1. **Android 10+/11+ (`targetSdk = 35`) restrictions**: Package visibility filtering and cross-app code loading restrictions block instantiating another app's classes safely inside an unprivileged manager process.
2. **Split APKs & Custom Process Initialization**: Netflix `9.93.0` ships split APKs (`splits0.xml`, `extractNativeLibs="false"`), a custom `Application` (`o.gLZ`), and `zygotePreloadName="o.dQr"`. Its screens expect initialized Hilt/Dagger DI graphs (`o.kfy$e`, `ImageLoader`, `gZP.e(context)`) that immediately throw outside Netflix's process.
3. **R8-Obfuscated Jetpack Compose Runtime**: Netflix bundles its own R8-obfuscated Compose runtime (`o.avO`, `o.aXn`, `o.ayz`), which collides with Scarlet's classloader and resource table.

### In-Netflix Live Preview Mode + Collapsible Interactive Floating Preview Panel

Instead of attempting fragile cross-process inflation, **Preview in Netflix** runs inside the **real `com.netflix.mediaclient` process** using the exact production `NetflixThemeEngine`:

1. **Isolated Draft State**:
   - Tapping **Preview in Netflix** (from the Theme Studio hero card or bottom action bar) generates a per-session random UUID (`PREF_PREVIEW_TOKEN`), writes `PREF_PREVIEW_ACTIVE = true`, `PREF_PREVIEW_THEME_CSS`, `PREF_PREVIEW_NONCE`, and `PREF_PREVIEW_TOKEN` to Remote Preferences, and leaves `PREF_ENABLE_CUSTOM_THEME` and `PREF_CUSTOM_THEME_CSS` completely untouched.
   - Inside Netflix, `ScarletModule` enables `NetflixThemeEngine` whenever `customThemeEnabled || previewActive`, and `effectiveTheme()` evaluates:
     ```java
     previewActive ? previewTheme : (enabled ? savedTheme : null)
     ```
2. **Instant Live Compose Recomposition & View Tree Invalidation**:
   - Mutating a `volatile ScarletTheme` alone does not cause Jetpack Compose or existing Views to redraw.
   - `NetflixThemeEngine.initComposeSnapshotState()` creates one Compose `ParcelableSnapshotMutableState` via `o.ayz.d(0)` (`classes.dex`). Compose hooks (`o.fDg.e`, `o.fDl.a`, `o.Wr.e`, `o.Wx`, `o.Gl`, `o.Ge`, `o.Gj`, `o.NA$i`, `o.OT`, `o.Pa`, `o.fDL.a`) invoke `state.a()` (`o.ayw.a()`) during composition, subscribing active composables.
   - Whenever Remote Preferences fires a change — or while dragging sliders inside the in-Netflix preview panel — `notifyThemeChanged(...)` posts `state.a(snapshotVersion.incrementAndGet())` onto `Looper.getMainLooper()`, re-applies `applyActivityWindowTheme`, and runs `invalidateActiveViewTree(...)` (invalidating `o.dSM`/`o.gTY`/`o.gUO` outlines, calling `RecyclerView.invalidateItemDecorations()` for `o.bXm`, refreshing `o.gUi` borders, and updating `o.gTW` typography).
3. **Collapsible Interactive Floating Preview Panel (No `SYSTEM_ALERT_WINDOW` Permission Required)**:
   - While `previewActive == true`, `syncPreviewHud(activity, forceRebuild)` attaches an idempotent overlay (`PREVIEW_HUD_TAG = "scarlet_preview_hud_v2"`) directly to the active Activity's `DecorView` (`FrameLayout`), wrapped in `HUD_BUILD_DEPTH` so Scarlet never hooks its own overlay views.
   - It is automatically removed when `previewActive` becomes `false` and **always suppressed on fullscreen video player activities**.
   - **Collapsed Pill** (bottom-center, `84dp` bottom margin): `Scarlet Preview` + **Tune** (expands drawer), **Apply**, and **Discard**.
   - **Expanded Drawer** (capped to ~36% screen height / `280dp` so real Netflix stays visible above):
     - Header with **Reset** (resets Shapes/Layout/Typography to defaults while keeping palette) and **Hide** (collapses back to pill).
     - Horizontal strip of all **11 built-in preset chips** (switching palettes live while preserving current slider adjustments).
     - **5 live sliders** directly over real Netflix: **Corner Radius** (`0.00x`–`2.50x`), **Border Width** (`0.00x`–`2.50x`), **Surface Opacity** (`35%`–`100%`), **Spacing / Density** (`0.80x`–`1.25x`), and **Font Scale** (`0.85x`–`1.20x`).
     - Action row: **Discard**, **Edit in Studio**, and **Apply**.
4. **Authenticated IPC + `EXTRA_PREVIEW_DRAFT_CSS` Round-Trip Back to Manager**:
   - Under libxposed API 102, `getRemotePreferences(...)` inside the hooked process (`com.netflix.mediaclient`) is **read-only** (`edit()` throws `UnsupportedOperationException`). Only `dev.projectscarlet` (via `XposedService`) can write preferences.
   - To let the in-Netflix panel apply, edit, or discard a preview securely — including any live preset/slider tweaks made directly inside Netflix — `ThemeEditorActivity` is declared `android:exported="true"` with `android:launchMode="singleTop"` in `AndroidManifest.xml`, and `AndroidManifest.xml` declares `<queries><package android:name="com.netflix.mediaclient" /></queries>`.
   - Each action button sends an explicit intent (`ACTION_PREVIEW_APPLY`, `ACTION_PREVIEW_DISCARD`, or `ACTION_PREVIEW_EDIT`) carrying `EXTRA_PREVIEW_TOKEN`, and on `Apply` / `Edit in Studio` also attaches **`ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS`** containing `ScarletThemeCss.format(effectiveTheme())`.
   - `ThemeEditorActivity.handlePreviewActionIntent(...)` verifies `storedToken.equals(providedToken)` against Remote Preferences before performing any write, parses `EXTRA_PREVIEW_DRAFT_CSS` (falling back to stored `PREF_PREVIEW_THEME_CSS` if omitted), updates Theme Studio & Remote Preferences accordingly, and clears `intent.setAction(null)` afterwards to prevent duplicate execution on recreation.
   - Both `ThemeEditorActivity` and `MainActivity` display an active-preview banner with a **Discard Preview** button whenever `PREF_PREVIEW_ACTIVE` is `true`.
5. **Split-Screen / Multi-Window Caveat**:
   - Netflix `9.93.0` explicitly declares **`android:resizeableActivity="false"`** in its manifest. On stock phones, launching with `FLAG_ACTIVITY_LAUNCH_ADJACENT` forces fullscreen unless Developer Options → *Force activities to be resizable* is enabled (Android 12L+ tablets/foldables with `sw >= 600dp` ignore the flag).
   - Therefore, full-launch + Collapsible Interactive Floating Preview Panel is the primary workflow; `ThemeEditorActivity` adds `FLAG_ACTIVITY_LAUNCH_ADJACENT` only adaptively when `isInMultiWindowMode() || smallestScreenWidthDp >= 600` (where side-by-side slider dragging updates Netflix live via `syncDraftToLivePreviewIfActive()` + Compose Snapshot recomposition).

### Honest In-Studio Token Specimen (`ThemeTokenSpecimenView`)

Inside Theme Studio, `ThemeTokenSpecimenView` replaces the old Canvas mockup (`NetflixPreviewView`) with an honest, compact Material 3 token specimen driven directly by `ScarletTheme`'s production resolvers:

- **8 Labeled Swatch Pills**: Background, Surface, Elevated (`surfaceHigh`), Primary (`accent`), Scrubber, Border, Text (`textPrimary`), and Muted (`textSecondary`).
- **Live Styled Android View Stage**: Real `LinearLayout`, `TextView`, and `GradientDrawable` specimens rendered with `resolveBorderRadiusDp`, `resolveBorderWidthDp`, `applySurfaceOpacity` (over a rounded `CheckerboardDrawable` backdrop so `35%`–`100%` opacity is immediately visible), `resolveSpacingDp`, `resolveFontSizeSp`, `resolveFontWeight`, `typography.fontFamily`, and `typography.letterSpacingSp`.
- **Primary Preview CTA**: Prominent **Launch Live Preview in Netflix** button right inside the Theme Studio hero card so users test real Netflix screens directly rather than relying on a simulated mockup.

---

## 13. How to Add a New Customizable Property

Follow this 6-step checklist whenever adding a new theme property. **Never expose a UI control without a verified Netflix 9.93.0 hook.**

1. **Schema (`app/src/main/java/dev/projectscarlet/theme/ScarletTheme.java`)**:
   - Add the field, `MIN_*`/`MAX_*`/`DEFAULT_*` constants, constructor clamping, `isDefault()` check, `equals`/`hashCode`/`toString`, `Builder` setter, and `with*` helper in the appropriate sub-model (`Colors`, `Shapes`, `Layout`, or `Typography`).
2. **CSS Serialization (`app/src/main/java/dev/projectscarlet/theme/ScarletThemeCss.java`)**:
   - Add `TOKEN_*` constant, register it in the category `*_TOKEN_NAMES` list and `ALL_TOKEN_NAMES`, parse & clamp with warnings in `parse(...)`, and emit it in `format(...)` (guaranteeing lossless `format -> parse` round-trip).
3. **Pure-Java Production Resolver (`ScarletTheme.java`)**:
   - Implement or update a pure-Java resolver (e.g., `resolveHawkinsToken`, `resolveHawkinsDimensionDp`, or a dedicated helper) with strict safety guards (break-point/circle/zero/alpha/player exclusions).
4. **Netflix Runtime Hook (`app/src/main/java/dev/projectscarlet/hooks/NetflixThemeEngine.java`)**:
   - Verify the target class/method signature against `decompiled/netflix-9.93.0/sources/`.
   - Add the hook inside a fail-safe installer helper; call `touchSnapshotState()` if hooking a Compose resolver so In-Netflix Live Preview updates immediately.
   - Never touch DRM, playback pipelines, or video letterboxing.
5. **Theme Studio UI & Specimen (`ThemeTokenSpecimenView.java`, `activity_theme_editor.xml`, `strings.xml`, `ThemeEditorActivity.java`)**:
   - Wire the new resolver into `ThemeTokenSpecimenView` (and optionally the collapsible in-Netflix live preview drawer if it belongs in the quick-tune sliders).
   - Add the categorized control, live readout, and per-property Reset button to `ThemeEditorActivity` and keep it two-way synced with the CSS tab and `syncDraftToLivePreviewIfActive()`.
6. **Tests & Documentation**:
   - Add JVM unit tests in `app/src/test/java/dev/projectscarlet/theme/ScarletThemeTest.java` covering defaults, CSS parse/clamp/round-trip, and resolver guards.
   - Add static-contract signature assertions in `tests/test_netflix_993_adblock_contracts.py`.
   - Document the new property and hook in `docs/theming.md`.

---

## 14. Testing Themes

### 1. Python Static-Contract Regression Tests

Verifies Netflix 9.93.0 decompiled hook signatures, manifest `<queries>` / `singleTop`, `PREF_PREVIEW_TOKEN` validation, quiet-logging defaults, and scope invariants:

```bash
# Against local decompiled Netflix 9.93.0 sources
python3 -m unittest tests/test_netflix_993_playgraph_signatures.py tests/test_netflix_993_adblock_contracts.py -v

# Also verify CI fallback mode (when decompiled/ is absent)
SCARLET_DECOMPILED_SOURCES=/nonexistent SCARLET_DECOMPILED_MANIFEST=/nonexistent \
  python3 -m unittest tests/test_netflix_993_playgraph_signatures.py tests/test_netflix_993_adblock_contracts.py -v
```

### 2. JVM JUnit 4 Unit Tests

Exercises `ScarletTheme`, `ScarletThemeCss`, all 11 presets (including the 4 Catppuccin flavours), dimension/opacity/typography resolvers, and player letterboxing classifiers without an Android device:

```bash
./gradlew :app:testDebugUnitTest
```

### 3. On-Device Visual Verification Checklist

Test with **at least one dark theme** (e.g., *Scarlet Obsidian* or *Catppuccin Mocha*) **and one light theme** (e.g., ***Catppuccin Latte*** `#EFF1F5`, which immediately exposes any unintended letterboxing or scrim leaks):

- **Home & Browse**: Top bar, Hero banner, Continue Watching cards & progress bars, Bottom navigation bar (`gray-700`, `white-t04`, `white-t10`), Compose & View card corner radii (`o.Wr.e`, `o.dSM`/`o.gTY`/`o.gUO.getOutline`, `o.gUi.c`, `GradientDrawable`), border widths (`o.Gl.<init>`, `o.gUi.c`, `GradientDrawable.setStroke`), spacing density (`o.NA$i`/`o.OT`/`o.Pa`, `o.bXm.getItemOffsets`), and typography scale/family/weight (`o.fDL.a`, `o.fRJ.e`, `o.gTW`).
- **Dialogs, Sheets & Chips**: Audio/Subtitles sheet, Episodes dialog, Popovers, neutral borders (`--border`), and elevated `--surface-opacity` down to `35%` (verifying root canvas stays opaque and `o.fDf.c` prevents alpha squaring).
- **In-Netflix Live Preview**:
  - Tap **Launch Live Preview in Netflix** → Floating pill appears over Home/Details, saved theme preferences remain unchanged.
  - Tap **Tune** → Expanded drawer opens with preset chips and 5 live sliders; dragging sliders updates Compose & Views immediately without restarting Netflix.
  - Tap **Edit in Studio** → Returns to Theme Studio with `EXTRA_PREVIEW_DRAFT_CSS` preserving all in-Netflix slider/preset adjustments.
  - Tap **Discard** → Netflix reverts to saved state and panel detaches.
  - Tap **Apply** → Saved theme updates (using `EXTRA_PREVIEW_DRAFT_CSS`) and enables, panel detaches.
- **Video Playback & Letterboxing (Critical — Test on Catppuccin Latte `#EFF1F5`)**:
  - **Pillarbox (vertical left/right bars)**: Play 16:9 or 4:3 content in landscape on a 20:9/21:9 device → both side bars and display cutout area must be pure `#FF000000` (controls hidden AND visible).
  - **Letterbox (horizontal top/bottom bars)**: Play 2.39:1 cinemascope in landscape and 16:9 in portrait → top/bottom bars and status/navigation bars must be pure `#FF000000`.
  - **Transitions**: Enter/exit Picture-in-Picture, rotate portrait↔landscape, toggle pinch-to-zoom, enter & exit Moments Creation, and open a fullscreen LightBox game trailer (`o.mao`) → letterboxing must never flash `#EFF1F5`.
  - **Floating HUD Suppression**: Confirm the Preview HUD never renders over fullscreen video playback.
  - **Themeable Player UI**: Confirm scrubber track/knob uses `--scrubber`, transport/header icons use `--text-primary`/`--text-secondary`, and player sheets (Episodes, Speed, Audio & Subtitles) remain themed.

---

## 15. Properties That Cannot or Must Not Be Themed

### Video Letterboxing — Permanently Locked to `#FF000000`

#### Root Cause in Netflix 9.93.0's Player View Hierarchy

Reverse-engineering Netflix `9.93.0` (`classes3.dex`, `classes4.dex`, `classes6.dex`) revealed why naïve window or resource theming tints video letterboxing/pillarboxing bars:

1. `PlayerActivity` (`classes4.dex`), its subclass `o.ngu` (`NonMemberPlayerActivity`, `classes6.dex`), and `o.mao` (`LightBoxActivity`, `classes4.dex`) all use style `0x7f150545` (`android:windowBackground="@android:color/black"`).
2. Every view wrapping the video surface inside `PlayerActivity` is **transparent**:
   - `PhoneWindow.DecorView` (`#FF000000`)
   - → `PlayerActivity` content root `FrameLayout` (`layout/0x7f0e0271`, `id=0x7f0b05f5`) — transparent
   - → `PlayerFragment` (`o.nhk`) root `FrameLayout` (`layout/0x7f0e0272`, `id=0x7f0b00a8`) — `@color/0x7f060a18` (`#00000000`)
   - → `o.jfT` (`PlaylistVideoView`, `classes3.dex`, `layout/0x7f0e0274`, `id=0x7f0b05f3`) — transparent
   - → `o.jgo` (`VideoViewContainer` extends `o.bGy` `AspectRatioFrameLayout`) — shrinks to the active video aspect ratio and holds a `SurfaceView`. Outside `o.jgo`'s bounds (including display cutouts via `layoutInDisplayCutoutMode = 3` in `o.nhk:4707`), there is no `SurfaceView`, so pixels fall straight through to `DecorView`.
3. Secondary Compose `AndroidView` players (PostPlay, Vertical Feed/Clips, Promo previews) use `o.jfX` (`SimpleVideoView`, `classes3.dex`), which also has a transparent background by default.
4. Exiting Moments Creation (`o.nkn:370`) executes `playerRoot.setBackgroundColor(getResources().getColor(0x7f060033, null))` on `0x7f0b00a8`. Because `0x7f060033` remaps to `--background` elsewhere in the app, leaving `0x7f0b00a8` unguarded would paint the player backdrop with `--background` upon exiting Moments Creation.

#### Three-Layer `#FF000000` Enforcement in `NetflixThemeEngine`

1. **Player Activity Window Lock**: `isVideoPlayerActivity(...)` detects `PlayerActivity`, `o.ngu`, `o.mao`, and `NetflixActivity.isPlayerActivity()`. In both `Activity.onResume()` and `Activity.onWindowFocusChanged(true)`, `applyActivityWindowTheme` explicitly enforces `Color.BLACK` (`#FF000000`) on `window.setBackgroundDrawable`, `setStatusBarColor`, `setNavigationBarColor`, `0x7f0b00a8` (if a non-transparent `ColorDrawable`, preserving Moments Creation's `GradientDrawable`), and `0x7f0b05f3` (`o.jfT`).
2. **Video Container Hooks**: `o.jfT.onAttachedToWindow()` and `o.jfX.<init>(Context)` enforce `setBackgroundColor(0xFF000000)`. `ViewGroup.dispatchDraw` paints this black background behind `o.jgo`'s aspect-ratio-fitted `SurfaceView` without obscuring placeholder artwork or video frames.
3. **Moments Creation Root Guard**: `View.setBackgroundColor(int)` uses an O(1) ID fast-path (`if (view.getId() != 0x7f0b00a8) return chain.proceed();`) to force `#FF000000` on `0x7f0b00a8` inside video player contexts — while keeping `Resources.getColor(0x7f060033)` enabled so player dialogs/sheets (Episodes, Audio & Subtitles, Speed) and player controls/scrubber remain fully themeable.

### Intentionally Excluded / Non-Themeable Properties

The following properties are **deliberately not exposed** in `ScarletTheme` or Theme Studio because static analysis of Netflix `9.93.0` proves they cannot be reliably themed without creating fake controls or breaking UI/playback:

| Excluded Property | Reason Verified Against Netflix 9.93.0 |
| --- | --- |
| **Elevation / Drop Shadows** | `HawkinsTheme` defines **zero** elevation/shadow tokens; Hawkins Compose `Button` (`o.ejN:199`) hardcodes `tonalElevation = 0f, shadowElevation = 0f` on `Surface` (`o.aqr.a`). An elevation slider would be a no-op. |
| **Bottom Nav Bar Height & Pill Shape** | `o.kfJ` (`classes4.dex`) and `o.erm` (`classes2.dex`) hardcode `60dp`/`64dp` height, `12dp`/`8dp` padding, `32dp` pill (`Wx.b(32f)`), and `1dp` border; `o.gTC` (`classes3.dex`) is only an immersive spacer. Only bottom nav **colours** (`--nav-bar`, `--accent`, `--text-primary`, `--text-secondary`, `--border`) are safely themeable. |
| **Global `Resources.getDimension*` Scaling** | Netflix's `dimens.xml` contains 855 obfuscated entries (`_2131165xxx_res_0x7f070xxx`); scaling them globally breaks touch target sizes, window insets, `RecyclerView` math, and player controls. |
| **Animation Duration & Easing** | `o.fDp.d(Token$b, o.avO)` has only 3 call sites and `o.fDr.c(Token$e, o.avO)` has only 11 call sites app-wide — negligible visual impact. |
| **Unchecked `RoundedCornerShape` Scaling Without Guards** | `o.Wx.b(float)` is called from 375 sites; scaling both `o.fDl.a` and `o.Wx.b` would double-scale (`scale²`) and distort circular icons. Instead, `o.fDl.a` only touches Snapshot state, `o.Wx` only touches Snapshot state, and `o.Wr.e` (`DpCornerSize.toPx`) performs guarded single-pass scaling (`0dp` and `>= 9999dp` untouched, `[0, 32]dp` clamp). |
| **DRM, Subtitles, Playback Pipelines & Anti-Tamper** | Widevine/DRM, caption rendering, streaming playback pipelines, authentication/entitlements, and isolated integrity processes (`:c:o.dQb`, `:a:o.dQc`, `:e:o.dQh`) are permanently out of scope. |
