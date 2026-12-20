package dev.projectscarlet.theme;

import dev.projectscarlet.hooks.NetflixBuildRegistry;
import dev.projectscarlet.hooks.NetflixMappingProfile;
import dev.projectscarlet.hooks.NetflixRuntimeTargets;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable theme specification for Netflix 9.93.0 Hawkins Compose and Android Views.
 *
 * <p>Logically separated into four immutable sub-models ({@link Colors}, {@link Shapes},
 * {@link Layout}, {@link Typography}) with zero Android runtime dependencies so the exact
 * same token resolvers run in JVM unit tests, Theme Studio previews, and inside Netflix.
 */
public final class ScarletTheme {
    private static final int ALPHA_MASK = 0xFF000000;
    private static final int RGB_MASK = 0x00FFFFFF;
    private static final int NETFLIX_RED_RGB = 0x00E50914;
    private static final int NETFLIX_RED_ALT_1 = 0x00E52115;
    private static final int NETFLIX_RED_ALT_2 = 0x00F6121D;
    private static final int NETFLIX_RED_ALT_3 = 0x00B20710;
    private static final int NETFLIX_RED_ALT_4 = 0x00C11119;
    private static final int NETFLIX_RED_ALT_5 = 0x00D0021B;
    private static final int APP_COLOR_RES_MASK = 0xFFFF0000;
    private static final int APP_COLOR_RES_PREFIX = 0x7F060000;
    private static final int DARK_ON_COLOR = 0xFF111111;
    private static final double DARK_ON_LUMINANCE = relativeLuminance(DARK_ON_COLOR);
    private static final float CIRCLE_RADIUS_GUARD_DP = 9999.0f;
    private static final float MAX_RESOLVED_CORNER_RADIUS_DP = 32.0f;
    private static final float MAX_RESOLVED_BORDER_WIDTH_DP = 4.0f;
    private static final float MIN_SCALED_SPACING_DP = 1.0f;
    private static final float MAX_SCALED_SPACING_DP = 48.0f;

    public final Colors colors;
    public final Shapes shapes;
    public final Layout layout;
    public final Typography typography;

    // Direct color convenience fields mirroring colors.*
    public final int accent;
    public final int accentPressed;
    public final int onAccent;
    public final int scrubber;
    public final int background;
    public final int surfaceLow;
    public final int surface;
    public final int surfaceHigh;
    public final int navBar;
    public final int border;
    public final int textPrimary;
    public final int textSecondary;

    private static final List<Preset> PRESETS = buildPresets();

    public ScarletTheme(Colors colors, Shapes shapes, Layout layout, Typography typography) {
        this.colors = Objects.requireNonNull(colors, "colors");
        this.shapes = shapes != null ? shapes : Shapes.DEFAULT;
        this.layout = layout != null ? layout : Layout.DEFAULT;
        this.typography = typography != null ? typography : Typography.DEFAULT;

        this.accent = this.colors.accent;
        this.accentPressed = this.colors.accentPressed;
        this.onAccent = this.colors.onAccent;
        this.scrubber = this.colors.scrubber;
        this.background = this.colors.background;
        this.surfaceLow = this.colors.surfaceLow;
        this.surface = this.colors.surface;
        this.surfaceHigh = this.colors.surfaceHigh;
        this.navBar = this.colors.navBar;
        this.border = this.colors.border;
        this.textPrimary = this.colors.textPrimary;
        this.textSecondary = this.colors.textSecondary;
    }

    public ScarletTheme(
            int accent,
            int accentPressed,
            int onAccent,
            int scrubber,
            int background,
            int surfaceLow,
            int surface,
            int surfaceHigh,
            int navBar,
            int textPrimary,
            int textSecondary
    ) {
        this(
                new Colors(
                        accent, accentPressed, onAccent, scrubber,
                        background, surfaceLow, surface, surfaceHigh,
                        navBar, deriveBorder(surfaceHigh, textSecondary),
                        textPrimary, textSecondary
                ),
                Shapes.DEFAULT,
                Layout.DEFAULT,
                Typography.DEFAULT
        );
    }

    public static ScarletTheme defaultTheme() {
        return PRESETS.get(0).theme;
    }

    public static List<Preset> presets() {
        return PRESETS;
    }

    public static Preset findPresetById(String id) {
        if (id == null) {
            return null;
        }
        for (Preset preset : PRESETS) {
            if (preset.id.equals(id)) {
                return preset;
            }
        }
        return null;
    }

    public static Preset matchPreset(ScarletTheme theme) {
        if (theme == null) {
            return null;
        }
        for (Preset preset : PRESETS) {
            if (preset.theme.equals(theme)) {
                return preset;
            }
        }
        return null;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public Colors getColors() {
        return colors;
    }

    public Shapes getShapes() {
        return shapes;
    }

    public Layout getLayout() {
        return layout;
    }

    public Typography getTypography() {
        return typography;
    }

    public int getAccent() {
        return colors.accent;
    }

    public int getAccentPressed() {
        return colors.accentPressed;
    }

    public int getOnAccent() {
        return colors.onAccent;
    }

    public int getScrubber() {
        return colors.scrubber;
    }

    public int getBackground() {
        return colors.background;
    }

    public int getSurfaceLow() {
        return colors.surfaceLow;
    }

    public int getSurface() {
        return colors.surface;
    }

    public int getSurfaceHigh() {
        return colors.surfaceHigh;
    }

    public int getNavBar() {
        return colors.navBar;
    }

    public int getBorder() {
        return colors.border;
    }

    public int getTextPrimary() {
        return colors.textPrimary;
    }

    public int getTextSecondary() {
        return colors.textSecondary;
    }

    public ScarletTheme withColors(Colors newColors) {
        return new ScarletTheme(newColors, shapes, layout, typography);
    }

    public ScarletTheme withShapes(Shapes newShapes) {
        return new ScarletTheme(colors, newShapes, layout, typography);
    }

    public ScarletTheme withLayout(Layout newLayout) {
        return new ScarletTheme(colors, shapes, newLayout, typography);
    }

    public ScarletTheme withTypography(Typography newTypography) {
        return new ScarletTheme(colors, shapes, layout, newTypography);
    }

    public ScarletTheme withAccent(int color) {
        return toBuilder().accent(color).build();
    }

    public ScarletTheme withAccentPressed(int color) {
        return toBuilder().accentPressed(color).build();
    }

    public ScarletTheme withOnAccent(int color) {
        return toBuilder().onAccent(color).build();
    }

    public ScarletTheme withScrubber(int color) {
        return toBuilder().scrubber(color).build();
    }

    public ScarletTheme withBackground(int color) {
        return toBuilder().background(color).build();
    }

    public ScarletTheme withSurfaceLow(int color) {
        return toBuilder().surfaceLow(color).build();
    }

    public ScarletTheme withSurface(int color) {
        return toBuilder().surface(color).build();
    }

    public ScarletTheme withSurfaceHigh(int color) {
        return toBuilder().surfaceHigh(color).build();
    }

    public ScarletTheme withNavBar(int color) {
        return toBuilder().navBar(color).build();
    }

    public ScarletTheme withBorder(int color) {
        return toBuilder().border(color).build();
    }

    public ScarletTheme withTextPrimary(int color) {
        return toBuilder().textPrimary(color).build();
    }

    public ScarletTheme withTextSecondary(int color) {
        return toBuilder().textSecondary(color).build();
    }

    public ScarletTheme withCornerRadiusScale(float scale) {
        return toBuilder().cornerRadiusScale(scale).build();
    }

    public ScarletTheme withBorderWidthScale(float scale) {
        return toBuilder().borderWidthScale(scale).build();
    }

    public ScarletTheme withSurfaceOpacity(float opacity) {
        return toBuilder().surfaceOpacity(opacity).build();
    }

    public ScarletTheme withSpacingScale(float scale) {
        return toBuilder().spacingScale(scale).build();
    }

    public ScarletTheme withFontFamily(Typography.FontFamily family) {
        return toBuilder().fontFamily(family).build();
    }

    public ScarletTheme withFontScale(float scale) {
        return toBuilder().fontScale(scale).build();
    }

    public ScarletTheme withFontWeightOffset(int offset) {
        return toBuilder().fontWeightOffset(offset).build();
    }

    public ScarletTheme withLetterSpacingSp(float sp) {
        return toBuilder().letterSpacingSp(sp).build();
    }

    /** Returns the opaque ARGB color for a CSS color property name, or {@code null} if unknown. */
    public Integer getTokenColor(String cssTokenName) {
        if (cssTokenName == null) {
            return null;
        }
        switch (cssTokenName) {
            case ScarletThemeCss.TOKEN_ACCENT:
                return colors.accent;
            case ScarletThemeCss.TOKEN_ACCENT_PRESSED:
                return colors.accentPressed;
            case ScarletThemeCss.TOKEN_ON_ACCENT:
                return colors.onAccent;
            case ScarletThemeCss.TOKEN_SCRUBBER:
                return colors.scrubber;
            case ScarletThemeCss.TOKEN_BACKGROUND:
                return colors.background;
            case ScarletThemeCss.TOKEN_SURFACE_LOW:
                return colors.surfaceLow;
            case ScarletThemeCss.TOKEN_SURFACE:
                return colors.surface;
            case ScarletThemeCss.TOKEN_SURFACE_HIGH:
                return colors.surfaceHigh;
            case ScarletThemeCss.TOKEN_NAV_BAR:
                return colors.navBar;
            case ScarletThemeCss.TOKEN_BORDER:
                return colors.border;
            case ScarletThemeCss.TOKEN_TEXT_PRIMARY:
                return colors.textPrimary;
            case ScarletThemeCss.TOKEN_TEXT_SECONDARY:
                return colors.textSecondary;
            default:
                return null;
        }
    }

    /** Returns a copy with the specified CSS color property updated, or {@code this} if unknown. */
    public ScarletTheme withTokenColor(String cssTokenName, int color) {
        if (cssTokenName == null) {
            return this;
        }
        switch (cssTokenName) {
            case ScarletThemeCss.TOKEN_ACCENT:
                return withAccent(color);
            case ScarletThemeCss.TOKEN_ACCENT_PRESSED:
                return withAccentPressed(color);
            case ScarletThemeCss.TOKEN_ON_ACCENT:
                return withOnAccent(color);
            case ScarletThemeCss.TOKEN_SCRUBBER:
                return withScrubber(color);
            case ScarletThemeCss.TOKEN_BACKGROUND:
                return withBackground(color);
            case ScarletThemeCss.TOKEN_SURFACE_LOW:
                return withSurfaceLow(color);
            case ScarletThemeCss.TOKEN_SURFACE:
                return withSurface(color);
            case ScarletThemeCss.TOKEN_SURFACE_HIGH:
                return withSurfaceHigh(color);
            case ScarletThemeCss.TOKEN_NAV_BAR:
                return withNavBar(color);
            case ScarletThemeCss.TOKEN_BORDER:
                return withBorder(color);
            case ScarletThemeCss.TOKEN_TEXT_PRIMARY:
                return withTextPrimary(color);
            case ScarletThemeCss.TOKEN_TEXT_SECONDARY:
                return withTextSecondary(color);
            default:
                return this;
        }
    }

    /**
     * Maps a verified Netflix 9.93.0 Hawkins color token name to this theme's target color
     * while preserving the original token's alpha channel. Elevated surface tokens also apply
     * {@link Shapes#surfaceOpacity}; root canvas, scrims, overlays, and transparent tokens are
     * never alpha-modulated.
     */
    public Integer resolveHawkinsToken(String tokenName, int originalArgb) {
        return resolveHawkinsToken(tokenName, originalArgb, true);
    }

    /**
     * Maps a verified Netflix 9.93.0 Hawkins color token name to this theme's target color.
     *
     * @param allowBlackSurface when {@code false} (e.g. while a fullscreen video player activity
     *                          is resumed), raw {@code "black"} is left untouched so video
     *                          letterboxing remains pure {@code #FF000000}.
     */
    public Integer resolveHawkinsToken(
            String tokenName,
            int originalArgb,
            boolean allowBlackSurface
    ) {
        if (tokenName == null || tokenName.isEmpty()) {
            return null;
        }
        if ((originalArgb >>> 24) == 0) {
            return null;
        }
        if (tokenName.contains("scrim")
                || tokenName.contains("overlay")
                || tokenName.contains("transparent")
                || tokenName.contains("video")
                || tokenName.contains("player")
                || tokenName.contains("letterbox")) {
            return null;
        }
        // Never tint black-t* scrims/gradients over poster artwork or player overlays.
        if (tokenName.startsWith("black-t")) {
            return null;
        }

        switch (tokenName) {
            // Player scrubber & progress track/knob
            case "progress--surface-track":
            case "progress--surface-knob":
                return preserveAlpha(originalArgb, colors.scrubber);

            // Brand / accent pressed states
            case "button--surface-brand-pressed":
            case "button-icon--surface-brand-pressed":
            case "button-icon--border-brand-pressed":
            case "button--surface-primary-pressed":
            case "button-icon--surface-primary-pressed":
            case "chip--surface-selected-pressed":
            case "switch--surface-android-selected-pressed":
            case "red-600":
                return preserveAlpha(originalArgb, colors.accentPressed);

            // High-contrast foreground on brand / primary / selected accent surfaces
            case "button--foreground-brand":
            case "button--foreground-brand-disabled":
            case "button--foreground-brand-pressed":
            case "button--foreground-primary":
            case "button--foreground-primary-disabled":
            case "button-icon--foreground-brand":
            case "button-icon--foreground-brand-disabled":
            case "button-icon--foreground-primary":
            case "button-icon--foreground-primary-disabled":
            case "chip--foreground-selected":
            case "chip--foreground-selected-disabled":
            case "checkbox--foreground":
            case "switch--foreground-android-selected":
            case "switch--foreground-android-selected-disabled":
            case "switch--surface-android-slider-selected":
            case "switch--surface-android-slider-selected-disabled":
            case "foreground-on-surface-product-brand":
            case "tag--foreground-offers-trailing":
                return preserveAlpha(originalArgb, colors.onAccent);

            // Brand / accent primary & selected states
            case "surface-product-brand":
            case "foreground-product-brand":
            case "border-product-brand":
            case "button--surface-brand":
            case "button--surface-brand-disabled":
            case "button--surface-brand-ripple":
            case "button--surface-primary":
            case "button--surface-primary-disabled":
            case "button--surface-primary-ripple":
            case "button-icon--border-brand":
            case "button-icon--border-brand-disabled":
            case "button-icon--surface-brand":
            case "button-icon--surface-brand-disabled":
            case "button-icon--surface-brand-ripple":
            case "button-icon--surface-primary":
            case "button-icon--surface-primary-disabled":
            case "button-icon--surface-primary-ripple":
            case "chip--surface-selected":
            case "chip--surface-selected-disabled":
            case "chip--surface-selected-ripple":
            case "checkbox--surface-selected":
            case "checkbox--surface-selected-disabled":
            case "switch--surface-android-selected":
            case "switch--surface-android-selected-disabled":
            case "progress--surface":
            case "loader--surface-android":
            case "loader--surface-android-brand":
            case "tab-item--border-accent":
            case "tag--surface-offers-trailing":
            case "red-500":
                return preserveAlpha(originalArgb, colors.accent);

            // Root canvas / background (never modulated by surfaceOpacity)
            case "surface":
            case "card--surface-canvas":
            case "surface-system-info-subtle":
                return preserveAlpha(originalArgb, colors.background);

            // Raw black canvas: strictly guarded when video player is active
            case "black":
                return allowBlackSurface ? preserveAlpha(originalArgb, colors.background) : null;

            // Low elevation surfaces (apply surfaceOpacity)
            case "surface-low":
            case "dialog--surface":
            case "dialog--surface-content":
            case "banner--surface":
            case "input--surface":
            case "input--surface-disabled":
            case "input-text-area--surface":
            case "input-text-area--surface-disabled":
            case "input-pin-code--surface":
            case "input-pin-code--surface-disabled":
            case "input-phone-number--surface":
            case "input-phone-number--surface-disabled":
            case "button--surface-supplemental":
            case "button--surface-supplemental-disabled":
            case "button--surface-supplemental-pressed":
            case "button--surface-supplemental-ripple":
            case "button-icon--surface-supplemental":
            case "button-icon--surface-supplemental-disabled":
            case "button-icon--surface-supplemental-pressed":
            case "button-icon--surface-supplemental-ripple":
            case "content-bar--surface":
            case "placeholder--surface":
            case "avatar--surface-placeholder":
            case "gray-950":
            case "gray-900":
            case "gray-800":
                return applySurfaceOpacity(originalArgb, colors.surfaceLow, shapes.surfaceOpacity);

            // Mid elevation surfaces & floating chrome (apply surfaceOpacity; gray-700 = BottomNav!)
            case "surface-mid":
            case "sheet--surface":
            case "popover--surface":
            case "action-list-item--surface":
            case "card--surface-standard":
            case "chip--surface":
            case "chip--surface-disabled":
            case "chip--surface-pressed":
            case "chip--surface-ripple":
            case "checkbox--surface":
            case "checkbox--surface-ripple":
            case "switch--surface-android":
            case "switch--surface-android-disabled":
            case "switch--surface-android-pressed":
            case "placeholder--surface-loading":
            case "tag--surface-fill":
            case "tag--surface-supplemental":
            case "tooltip--surface":
            case "toast--surface":
            case "button--surface-secondary":
            case "button--surface-secondary-disabled":
            case "button--surface-secondary-pressed":
            case "button--surface-secondary-ripple":
            case "button--surface-tertiary":
            case "button--surface-tertiary-pressed":
            case "button--surface-tertiary-ripple":
            case "button-icon--surface-secondary":
            case "button-icon--surface-secondary-disabled":
            case "button-icon--surface-secondary-pressed":
            case "button-icon--surface-secondary-ripple":
            case "button-icon--surface-tertiary":
            case "button-icon--surface-tertiary-pressed":
            case "button-icon--surface-tertiary-ripple":
            case "gray-700":
                return applySurfaceOpacity(originalArgb, colors.surface, shapes.surfaceOpacity);

            // High elevation & highlighted surfaces (apply surfaceOpacity)
            case "surface-high":
            case "surface-highlight":
            case "surface-highlight-dim":
            case "surface-highlight-subtle":
            case "card--surface-utility":
            case "gray-600":
            case "gray-500":
                return applySurfaceOpacity(originalArgb, colors.surfaceHigh, shapes.surfaceOpacity);

            // Active BottomNav tab pill & subtle translucent accent highlights
            case "white-t04":
            case "gray-t04":
                return preserveAlpha(originalArgb, colors.accent);

            // Translucent chrome borders & subtle pill fills (BottomNav border white-t10, chips, etc.)
            case "white-t02":
            case "white-t10":
            case "white-t20":
            case "white-t30":
            case "gray-t02":
            case "gray-t10":
            case "gray-t20":
            case "gray-t30":
                return preserveAlpha(originalArgb, colors.border);

            // Mid translucent white/gray overlays (PinotChipRow white-t60, labels, icons)
            case "white-t40":
            case "white-t50":
            case "white-t60":
            case "white-t70":
            case "gray-t40":
            case "gray-t50":
            case "gray-t60":
            case "gray-t70":
                return preserveAlpha(originalArgb, colors.textSecondary);

            case "white-t80":
            case "white-t90":
            case "gray-t80":
            case "gray-t90":
                return preserveAlpha(originalArgb, colors.textPrimary);

            // Borders, outlines, and dividers
            case "border":
            case "border-subtle":
            case "border-dim":
            case "border-highlight":
            case "border-highlight-subtle":
            case "border-highlight-dim":
            case "card--border-standard":
            case "dialog--border":
            case "dialog--border-content":
            case "chip--border":
            case "chip--border-disabled":
            case "input--border":
            case "input--border-disabled":
            case "input--border-focused":
            case "button--border-supplemental":
            case "button--border-supplemental-disabled":
            case "button--border-supplemental-pressed":
            case "divider--border-low":
            case "divider--border-high":
                return preserveAlpha(originalArgb, colors.border);

            // Primary foreground text & icons (raw white maps to textPrimary so light themes stay readable!)
            case "white":
            case "gray-50":
            case "gray-100":
            case "foreground":
            case "dialog--foreground-headline":
            case "sheet--foreground":
            case "popover--foreground":
            case "banner--foreground":
            case "action-list-item--foreground":
            case "action-list-item--foreground-icon":
            case "tab-item--foreground-selected":
            case "tab-item--foreground-pressed":
            case "text-link--foreground-primary":
            case "text-link--foreground-primary-pressed":
            case "text-link--foreground-primary-disabled":
            case "button--foreground-secondary":
            case "button--foreground-secondary-disabled":
            case "button--foreground-tertiary":
            case "button--foreground-tertiary-disabled":
            case "button--foreground-supplemental":
            case "button--foreground-supplemental-disabled":
            case "button-icon--foreground-secondary":
            case "button-icon--foreground-secondary-disabled":
            case "button-icon--foreground-supplemental":
            case "button-icon--foreground-supplemental-disabled":
            case "button-icon--foreground-tertiary":
            case "button-icon--foreground-tertiary-disabled":
            case "button-icon-stacked--foreground":
            case "button-icon-stacked--foreground-pressed":
            case "button-icon-stacked--foreground-disabled":
            case "content-bar--foreground":
            case "tooltip--foreground":
            case "toast--foreground":
            case "metadatabar--foreground":
            case "static-list--foreground-high":
            case "input--foreground-filled":
            case "input-text-area--foreground-filled":
            case "input-pin-code--foreground":
            case "input-phone-number--foreground-filled":
            case "checkbox--foreground-label":
            case "tag--foreground":
            case "tag--foreground-fill":
            case "tag--foreground-supplemental":
            case "switch--foreground-android":
            case "switch--surface-android-slider":
                return preserveAlpha(originalArgb, colors.textPrimary);

            // Secondary / subtle foreground text & icons
            case "gray-200":
            case "gray-300":
            case "gray-400":
            case "foreground-subtle":
            case "foreground-dim":
            case "dialog--foreground":
            case "dialog--foreground-fine-print":
            case "popover--foreground-body":
            case "tab-item--foreground":
            case "tab-item--foreground-disabled":
            case "chip--foreground":
            case "chip--foreground-disabled":
            case "text-link--foreground-secondary":
            case "text-link--foreground-secondary-pressed":
            case "text-link--foreground-secondary-disabled":
            case "metadatabar--foreground-separator":
            case "static-list--foreground-low":
            case "sheet--foreground-grabber":
            case "placeholder--foreground":
            case "avatar--foreground-placeholder":
            case "input--foreground-label":
            case "input--foreground-label-disabled":
            case "input--foreground-description":
            case "input--foreground-filled-disabled":
            case "input-text-area--foreground-label":
            case "input-text-area--foreground-label-disabled":
            case "input-text-area--foreground-description":
            case "input-text-area--foreground-filled-disabled":
            case "input-pin-code--foreground-label":
            case "input-pin-code--foreground-description":
            case "input-pin-code--foreground-disabled":
            case "input-phone-number--foreground-label":
            case "input-phone-number--foreground-label-disabled":
            case "input-phone-number--foreground-description":
            case "input-phone-number--foreground-filled-disabled":
            case "checkbox--foreground-label-disabled":
            case "checkbox--foreground-description":
            case "checkbox--foreground-description-disabled":
            case "switch--foreground-android-disabled":
            case "switch--surface-android-slider-disabled":
            case "action-list-item--foreground-description":
                return preserveAlpha(originalArgb, colors.textSecondary);

            default:
                if (tokenName.startsWith("red-t")) {
                    return preserveAlpha(originalArgb, colors.accent);
                }
                if (isGenericNeutralBorderToken(tokenName)) {
                    return preserveAlpha(originalArgb, colors.border);
                }
                return null;
        }
    }

    /**
     * Maps a verified Netflix 9.93.0 Hawkins {@code Token$c} dimension token name (Dp).
     *
     * <p>Never modifies {@code viewport-*} or {@code max-width} tokens, preserves circular
     * radii ({@code >= 9999f}) and zero-width borders, and clamps radii to {@code [0, 32]dp}
     * and border widths to {@code [0, 4]dp}. Returns {@code null} when unchanged.
     */
    public Float resolveHawkinsDimensionDp(String tokenName, float originalDp) {
        if (tokenName == null || tokenName.isEmpty()
                || Float.isNaN(originalDp) || Float.isInfinite(originalDp)) {
            return null;
        }
        if (tokenName.contains("viewport") || tokenName.contains("max-width")) {
            return null;
        }
        if (tokenName.contains("border-radius")) {
            if (shapes.cornerRadiusScale == Shapes.DEFAULT_CORNER_RADIUS_SCALE
                    || originalDp <= 0.0f
                    || originalDp >= CIRCLE_RADIUS_GUARD_DP) {
                return null;
            }
            return resolveBorderRadiusDp(originalDp);
        }
        if (tokenName.contains("border-width")) {
            if (shapes.borderWidthScale == Shapes.DEFAULT_BORDER_WIDTH_SCALE
                    || originalDp <= 0.0f) {
                return null;
            }
            return resolveBorderWidthDp(originalDp);
        }
        if (isSpacingToken(tokenName)) {
            if (layout.spacingScale == Layout.DEFAULT_SPACING_SCALE || originalDp <= 0.0f) {
                return null;
            }
            return resolveSpacingDp(originalDp);
        }
        return null;
    }

    /** Scales a Dp corner radius with circle ({@code >= 9999dp}) and {@code [0, 32]dp} guards. */
    public float resolveCornerRadiusDp(float originalDp) {
        return resolveBorderRadiusDp(originalDp);
    }

    /** Scales a Dp border radius with circle ({@code >= 9999dp}) and {@code [0, 32]dp} guards. */
    public float resolveBorderRadiusDp(float originalDp) {
        if (Float.isNaN(originalDp) || Float.isInfinite(originalDp)
                || originalDp <= 0.0f || originalDp >= CIRCLE_RADIUS_GUARD_DP) {
            return originalDp;
        }
        return clampFloat(originalDp * shapes.cornerRadiusScale, 0.0f, MAX_RESOLVED_CORNER_RADIUS_DP);
    }

    /** Scales a Dp border width keeping {@code 0dp} intact and clamping to {@code [0, 4]dp}. */
    public float resolveBorderWidthDp(float originalDp) {
        if (Float.isNaN(originalDp) || Float.isInfinite(originalDp) || originalDp <= 0.0f) {
            return originalDp;
        }
        return clampFloat(originalDp * shapes.borderWidthScale, 0.0f, MAX_RESOLVED_BORDER_WIDTH_DP);
    }

    /**
     * Scales a Dp spacing/padding value by {@link Layout#spacingScale}.
     *
     * <p>Strictly limited to {@code [1.0, 48.0]dp} so zero padding, negative values, and large
     * window/status/navigation bar insets ({@code > 48dp}) are never distorted.
     */
    public float resolveSpacingDp(float originalDp) {
        if (Float.isNaN(originalDp) || Float.isInfinite(originalDp)
                || originalDp < MIN_SCALED_SPACING_DP
                || originalDp > MAX_SCALED_SPACING_DP) {
            return originalDp;
        }
        return Math.max(0.0f, originalDp * layout.spacingScale);
    }

    /** Scales a non-zero pixel spacing value by {@link Layout#spacingScale}. */
    public int resolveSpacingPx(int px) {
        if (px <= 0 || layout.spacingScale == Layout.DEFAULT_SPACING_SCALE) {
            return px;
        }
        return Math.max(0, Math.round(px * layout.spacingScale));
    }

    /** Scales a View corner radius in pixels while preserving {@code <= 0} values. */
    public int resolveViewCornerRadiusPx(int originalRadiusPx) {
        if (originalRadiusPx <= 0) {
            return originalRadiusPx;
        }
        int maxPx = Math.max(originalRadiusPx * 3, 96);
        return clampInt(Math.round(originalRadiusPx * shapes.cornerRadiusScale), 0, maxPx);
    }

    /** Scales a View border/stroke width in pixels while preserving {@code <= 0} values. */
    public int resolveBorderWidthPx(int originalStrokePx) {
        return resolveViewStrokeWidthPx(originalStrokePx);
    }

    /** Scales a View border/stroke width in pixels while preserving {@code <= 0} values. */
    public int resolveViewStrokeWidthPx(int originalStrokePx) {
        if (originalStrokePx <= 0) {
            return originalStrokePx;
        }
        int maxPx = Math.max(originalStrokePx * 3, 24);
        return clampInt(Math.round(originalStrokePx * shapes.borderWidthScale), 0, maxPx);
    }

    /** Scales a font size (or proportional line-height) in sp by {@link Typography#fontScale}. */
    public float resolveFontSizeSp(float originalSp) {
        if (originalSp <= 0.0f) {
            return originalSp;
        }
        return originalSp * typography.fontScale;
    }

    /** Applies {@link Typography#fontWeightOffset} clamped strictly to {@code [100, 900]}. */
    public int resolveFontWeight(int originalWeight) {
        return clampInt(originalWeight + typography.fontWeightOffset, 100, 900);
    }

    /**
     * Maps a verified Netflix Android color resource ID to this theme's target color
     * using the default built-in Netflix 9.93.0 color-role mapping.
     *
     * <p>Elevated surface and navigation bar resources also apply {@link Shapes#surfaceOpacity};
     * root canvas/background resources are never alpha-modulated. Applies a Netflix-brand-red
     * RGB fallback strictly for app-package {@code 0x7f06xxxx} color resource IDs.
     */
    public Integer resolveResourceColor(int resId, int originalArgb) {
        return resolveResourceColor(
                resId,
                originalArgb,
                true,
                NetflixBuildRegistry.getDefaultBuiltInProfile().colorRoles
        );
    }

    /**
     * Maps a verified Netflix Android color resource ID to this theme's target color
     * using the default built-in Netflix 9.93.0 color-role mapping.
     *
     * @param allowBlackSurface when {@code false} (e.g. while a fullscreen video player activity
     *                          is resumed), {@code #FF000000} canvas/letterboxing resources return
     *                          {@code null} so video letterboxing stays pure black.
     */
    public Integer resolveResourceColor(int resId, int originalArgb, boolean allowBlackSurface) {
        return resolveResourceColor(
                resId,
                originalArgb,
                allowBlackSurface,
                NetflixBuildRegistry.getDefaultBuiltInProfile().colorRoles
        );
    }

    /**
     * Maps a Netflix Android color resource ID to this theme's target color using the
     * runtime-discovered {@link NetflixRuntimeTargets#getResourceColorRoles()} table.
     */
    public Integer resolveResourceColor(
            int resId,
            int originalArgb,
            NetflixRuntimeTargets targets
    ) {
        return resolveResourceColor(resId, originalArgb, true, targets);
    }

    /**
     * Maps a Netflix Android color resource ID to this theme's target color using the
     * runtime-discovered {@link NetflixRuntimeTargets#getResourceColorRoles()} table.
     *
     * <p>Falls back to the Netflix-brand-red RGB heuristic strictly for app-package
     * {@code 0x7f06xxxx} resource IDs when not explicitly listed in {@code targets}.
     */
    public Integer resolveResourceColor(
            int resId,
            int originalArgb,
            boolean allowBlackSurface,
            NetflixRuntimeTargets targets
    ) {
        Map<Integer, String> colorRoles = targets != null
                ? targets.getResourceColorRoles()
                : Collections.emptyMap();
        return resolveResourceColor(resId, originalArgb, allowBlackSurface, colorRoles);
    }

    /**
     * Maps a Netflix Android color resource ID to this theme's target color using the supplied
     * build-specific {@code colorRoles} table (from {@link NetflixRuntimeTargets#getResourceColorRoles()}
     * or {@link NetflixMappingProfile#colorRoles}).
     *
     * <p>Falls back to the Netflix-brand-red RGB heuristic strictly for app-package
     * {@code 0x7f06xxxx} resource IDs when not explicitly listed in {@code colorRoles}.
     */
    public Integer resolveResourceColor(
            int resId,
            int originalArgb,
            boolean allowBlackSurface,
            Map<Integer, String> colorRoles
    ) {
        if ((originalArgb >>> 24) == 0) {
            return null;
        }

        String role = colorRoles != null ? colorRoles.get(resId) : null;
        if (role != null) {
            switch (role) {
                case NetflixMappingProfile.ROLE_BACKGROUND_BLACK:
                    return allowBlackSurface
                            ? preserveAlpha(originalArgb, colors.background)
                            : null;
                case NetflixMappingProfile.ROLE_BACKGROUND:
                    return preserveAlpha(originalArgb, colors.background);
                case NetflixMappingProfile.ROLE_SURFACE_LOW:
                    return applySurfaceOpacity(originalArgb, colors.surfaceLow, shapes.surfaceOpacity);
                case NetflixMappingProfile.ROLE_SURFACE:
                    return applySurfaceOpacity(originalArgb, colors.surface, shapes.surfaceOpacity);
                case NetflixMappingProfile.ROLE_SURFACE_HIGH:
                    return applySurfaceOpacity(originalArgb, colors.surfaceHigh, shapes.surfaceOpacity);
                case NetflixMappingProfile.ROLE_NAV_BAR:
                    return applySurfaceOpacity(originalArgb, colors.navBar, shapes.surfaceOpacity);
                case NetflixMappingProfile.ROLE_ACCENT:
                    return preserveAlpha(originalArgb, colors.accent);
                case NetflixMappingProfile.ROLE_ACCENT_PRESSED:
                    return preserveAlpha(originalArgb, colors.accentPressed);
                case NetflixMappingProfile.ROLE_TEXT_PRIMARY:
                    return preserveAlpha(originalArgb, colors.textPrimary);
                case NetflixMappingProfile.ROLE_TEXT_SECONDARY:
                case NetflixMappingProfile.ROLE_TEXT_MUTED:
                    return preserveAlpha(originalArgb, colors.textSecondary);
                case NetflixMappingProfile.ROLE_BORDER:
                    return preserveAlpha(originalArgb, colors.border);
                default:
                    break;
            }
        }

        if ((resId & APP_COLOR_RES_MASK) == APP_COLOR_RES_PREFIX
                && isNetflixBrandRedRgb(originalArgb)) {
            return preserveAlpha(originalArgb, colors.accent);
        }
        return null;
    }

    /** Returns {@code true} if {@code argb}'s RGB channels match a verified Netflix brand red. */
    public static boolean isNetflixBrandRedRgb(int argb) {
        int rgb = argb & RGB_MASK;
        return rgb == NETFLIX_RED_RGB
                || rgb == NETFLIX_RED_ALT_1
                || rgb == NETFLIX_RED_ALT_2
                || rgb == NETFLIX_RED_ALT_3
                || rgb == NETFLIX_RED_ALT_4
                || rgb == NETFLIX_RED_ALT_5;
    }

    public static int darken(int argb, float factor) {
        float clamped = clampFloat(factor, 0.0f, 1.0f);
        int a = (argb >>> 24) & 0xFF;
        int r = clampChannel(Math.round(((argb >>> 16) & 0xFF) * clamped));
        int g = clampChannel(Math.round(((argb >>> 8) & 0xFF) * clamped));
        int b = clampChannel(Math.round((argb & 0xFF) * clamped));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static int lighten(int argb, float amount) {
        float clamped = clampFloat(amount, 0.0f, 1.0f);
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        r = clampChannel(r + Math.round((255 - r) * clamped));
        g = clampChannel(g + Math.round((255 - g) * clamped));
        b = clampChannel(b + Math.round((255 - b) * clamped));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static int blend(int colorA, int colorB, float ratio) {
        float t = clampFloat(ratio, 0.0f, 1.0f);
        int rA = (colorA >>> 16) & 0xFF;
        int gA = (colorA >>> 8) & 0xFF;
        int bA = colorA & 0xFF;
        int rB = (colorB >>> 16) & 0xFF;
        int gB = (colorB >>> 8) & 0xFF;
        int bB = colorB & 0xFF;
        int r = clampChannel(Math.round(rA + (rB - rA) * t));
        int g = clampChannel(Math.round(gA + (gB - gA) * t));
        int b = clampChannel(Math.round(bA + (bB - bA) * t));
        return ALPHA_MASK | (r << 16) | (g << 8) | b;
    }

    public static int deriveBorder(int surfaceHigh, int textSecondary) {
        return blend(opaque(surfaceHigh), opaque(textSecondary), 0.25f);
    }

    /**
     * Selects high-contrast foreground ({@code #FFFFFF} or {@code #111111}) against
     * {@code bgArgb} using WCAG 2.1 relative luminance contrast ratios.
     */
    public static int bestOnColor(int bgArgb) {
        double lum = relativeLuminance(bgArgb);
        double contrastWhite = 1.05 / (lum + 0.05);
        double contrastDark = (lum + 0.05) / (DARK_ON_LUMINANCE + 0.05);
        return contrastWhite >= contrastDark ? 0xFFFFFFFF : DARK_ON_COLOR;
    }

    public static String toHexRgb(int argb) {
        return String.format(Locale.US, "#%06X", argb & RGB_MASK);
    }

    public static int preserveAlpha(int originalArgb, int targetRgb) {
        return (originalArgb & ALPHA_MASK) | (targetRgb & RGB_MASK);
    }

    public static int applySurfaceOpacity(int originalArgb, int targetRgb, float surfaceOpacity) {
        int origAlpha = (originalArgb >>> 24) & 0xFF;
        float clamped = clampFloat(surfaceOpacity, Shapes.MIN_SURFACE_OPACITY, Shapes.MAX_SURFACE_OPACITY);
        int scaledAlpha = clampChannel(Math.round(origAlpha * clamped));
        return (scaledAlpha << 24) | (targetRgb & RGB_MASK);
    }

    private static boolean isGenericNeutralBorderToken(String tokenName) {
        if (tokenName.startsWith("border-system-")
                || tokenName.contains("product-brand")
                || tokenName.contains("accent")
                || tokenName.contains("error")
                || tokenName.contains("warning")
                || tokenName.contains("success")
                || tokenName.contains("announce")
                || tokenName.contains("border-radius")
                || tokenName.contains("border-width")) {
            return false;
        }
        return tokenName.endsWith("--border")
                || tokenName.contains("--border-")
                || tokenName.startsWith("divider--border");
    }

    private static boolean isSpacingToken(String tokenName) {
        return tokenName.startsWith("space")
                || tokenName.contains("--space")
                || tokenName.contains("-space-");
    }

    static int opaque(int argb) {
        return ALPHA_MASK | (argb & RGB_MASK);
    }

    private static int clampChannel(int value) {
        return Math.max(0, Math.min(255, value));
    }

    static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    static float clampFloat(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    static float clampOrDefault(float value, float min, float max, float defaultValue) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return defaultValue;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static double relativeLuminance(int argb) {
        double r = linearizeChannel(((argb >>> 16) & 0xFF) / 255.0);
        double g = linearizeChannel(((argb >>> 8) & 0xFF) / 255.0);
        double b = linearizeChannel((argb & 0xFF) / 255.0);
        return (0.2126 * r) + (0.7152 * g) + (0.0722 * b);
    }

    private static double linearizeChannel(double srgb) {
        return srgb <= 0.03928 ? (srgb / 12.92) : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    private static ScarletTheme presetTheme(
            int accent, int accentPressed, int onAccent, int scrubber,
            int background, int surfaceLow, int surface, int surfaceHigh,
            int navBar, int border, int textPrimary, int textSecondary
    ) {
        return new ScarletTheme(
                new Colors(
                        accent, accentPressed, onAccent, scrubber,
                        background, surfaceLow, surface, surfaceHigh,
                        navBar, border, textPrimary, textSecondary
                ),
                Shapes.DEFAULT,
                Layout.DEFAULT,
                Typography.DEFAULT
        );
    }

    private static List<Preset> buildPresets() {
        ScarletTheme scarlet = presetTheme(
                0xFFFF2A4B, 0xFFB81430, 0xFFFFFFFF, 0xFFFF4563,
                0xFF000000, 0xFF110D0F, 0xFF1C1519, 0xFF2B2026,
                0xFF0A0809, 0xFF3D2E36, 0xFFFFFFFF, 0xFFBFB2B8
        );
        ScarletTheme amoled = presetTheme(
                0xFFFF1744, darken(0xFFFF1744, 0.72f), bestOnColor(0xFFFF1744), 0xFFFF1744,
                0xFF000000, 0xFF080808, 0xFF121212, 0xFF1E1E1E,
                0xFF000000, 0xFF2E2E2E, 0xFFFFFFFF, 0xFFA3A3A3
        );
        ScarletTheme amethyst = presetTheme(
                0xFFA855F7, darken(0xFFA855F7, 0.72f), bestOnColor(0xFFA855F7), 0xFFC084FC,
                0xFF09070F, 0xFF130F1F, 0xFF1D1730, 0xFF2A2245,
                0xFF0E0B18, 0xFF423666, 0xFFF8F5FF, 0xFFB4A9D6
        );
        ScarletTheme emerald = presetTheme(
                0xFF10B981, darken(0xFF10B981, 0.72f), bestOnColor(0xFF10B981), 0xFF34D399,
                0xFF060D0A, 0xFF0E1A15, 0xFF152720, 0xFF1F382E,
                0xFF09120E, 0xFF315446, 0xFFF2FFF9, 0xFF9ECBB8
        );
        ScarletTheme cyan = presetTheme(
                0xFF06B6D4, darken(0xFF06B6D4, 0.72f), bestOnColor(0xFF06B6D4), 0xFF22D3EE,
                0xFF050B14, 0xFF0C1626, 0xFF132238, 0xFF1C314F,
                0xFF08101C, 0xFF2E4C73, 0xFFF0FAFF, 0xFF9AB8D4
        );
        ScarletTheme amber = presetTheme(
                0xFFF59E0B, darken(0xFFF59E0B, 0.72f), 0xFF1A1200, 0xFFFBBF24,
                0xFF0D0A06, 0xFF1A140C, 0xFF261D12, 0xFF36291A,
                0xFF120E08, 0xFF523E29, 0xFFFFF9F0, 0xFFC9B89E
        );
        ScarletTheme classic = presetTheme(
                0xFFE50914, 0xFF99161D, 0xFFFFFFFF, 0xFFE50914,
                0xFF000000, 0xFF161616, 0xFF232323, 0xFF2D2D2D,
                0xFF121212, 0xFF424242, 0xFFFFFFFF, 0xFFB3B3B3
        );
        // Official Catppuccin flavours (https://catppuccin.com/palette)
        ScarletTheme catppuccinLatte = presetTheme(
                0xFF8839EF, 0xFF6625BA, 0xFFFFFFFF, 0xFFD20F39,
                0xFFEFF1F5, 0xFFE6E9EF, 0xFFCCD0DA, 0xFFBCC0CC,
                0xFFDCE0E8, 0xFFACB0BE, 0xFF4C4F69, 0xFF6C6F85
        );
        ScarletTheme catppuccinFrappe = presetTheme(
                0xFFCA9EE6, 0xFFA97AC9, 0xFF232634, 0xFFE78284,
                0xFF303446, 0xFF292C3C, 0xFF414559, 0xFF51576D,
                0xFF232634, 0xFF626880, 0xFFC6D0F5, 0xFFA5ADCE
        );
        ScarletTheme catppuccinMacchiato = presetTheme(
                0xFFC6A0F6, 0xFFA27AD6, 0xFF181926, 0xFFED8796,
                0xFF24273A, 0xFF1E2030, 0xFF363A4F, 0xFF494D64,
                0xFF181926, 0xFF5B6078, 0xFFCAD3F5, 0xFFA5ADCB
        );
        ScarletTheme catppuccinMocha = presetTheme(
                0xFFCBA6F7, 0xFFA67FD6, 0xFF11111B, 0xFFF38BA8,
                0xFF1E1E2E, 0xFF181825, 0xFF313244, 0xFF45475A,
                0xFF11111B, 0xFF585B70, 0xFFCDD6F4, 0xFFA6ADC8
        );

        return Collections.unmodifiableList(Arrays.asList(
                new Preset("scarlet", "Scarlet Obsidian",
                        "Signature crimson accents on obsidian surfaces", scarlet),
                new Preset("amoled", "AMOLED Midnight",
                        "True pitch-black OLED canvas with vivid ruby highlights", amoled),
                new Preset("amethyst", "Amethyst Velvet",
                        "Deep velvet violet canvas with glowing lavender controls", amethyst),
                new Preset("emerald", "Emerald Noir",
                        "Forest-tinted noir surfaces with crisp mint accents", emerald),
                new Preset("cyan", "Cyber Cyan",
                        "Midnight navy layers with electric cyan highlights", cyan),
                new Preset("amber", "Warm Amber",
                        "Cinema gold accents on warm espresso dark surfaces", amber),
                new Preset("classic", "Classic Netflix",
                        "Original Netflix 9.93.0 dark palette", classic),
                new Preset("catppuccin-latte", "Catppuccin Latte",
                        "Official Catppuccin light pastel palette with Mauve accent", catppuccinLatte),
                new Preset("catppuccin-frappe", "Catppuccin Frappé",
                        "Official Catppuccin muted slate dark palette", catppuccinFrappe),
                new Preset("catppuccin-macchiato", "Catppuccin Macchiato",
                        "Official Catppuccin medium-contrast midnight palette", catppuccinMacchiato),
                new Preset("catppuccin-mocha", "Catppuccin Mocha",
                        "Official Catppuccin deepest soothing dark palette", catppuccinMocha)
        ));
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ScarletTheme)) {
            return false;
        }
        ScarletTheme that = (ScarletTheme) other;
        return colors.equals(that.colors)
                && shapes.equals(that.shapes)
                && layout.equals(that.layout)
                && typography.equals(that.typography);
    }

    @Override
    public int hashCode() {
        return Objects.hash(colors, shapes, layout, typography);
    }

    @Override
    public String toString() {
        return "ScarletTheme{accent=" + toHexRgb(colors.accent)
                + ", background=" + toHexRgb(colors.background)
                + ", surface=" + toHexRgb(colors.surface)
                + ", border=" + toHexRgb(colors.border)
                + ", shapes=" + shapes
                + ", layout=" + layout
                + ", typography=" + typography + "}";
    }

    /** Immutable colour palette section of a {@link ScarletTheme}. */
    public static final class Colors {
        public final int accent;
        public final int accentPressed;
        public final int onAccent;
        public final int scrubber;
        public final int background;
        public final int surfaceLow;
        public final int surface;
        public final int surfaceHigh;
        public final int navBar;
        public final int border;
        public final int textPrimary;
        public final int textSecondary;

        public Colors(
                int accent,
                int accentPressed,
                int onAccent,
                int scrubber,
                int background,
                int surfaceLow,
                int surface,
                int surfaceHigh,
                int navBar,
                int border,
                int textPrimary,
                int textSecondary
        ) {
            this.accent = opaque(accent);
            this.accentPressed = opaque(accentPressed);
            this.onAccent = opaque(onAccent);
            this.scrubber = opaque(scrubber);
            this.background = opaque(background);
            this.surfaceLow = opaque(surfaceLow);
            this.surface = opaque(surface);
            this.surfaceHigh = opaque(surfaceHigh);
            this.navBar = opaque(navBar);
            this.border = opaque(border);
            this.textPrimary = opaque(textPrimary);
            this.textSecondary = opaque(textSecondary);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Colors)) {
                return false;
            }
            Colors that = (Colors) other;
            return accent == that.accent
                    && accentPressed == that.accentPressed
                    && onAccent == that.onAccent
                    && scrubber == that.scrubber
                    && background == that.background
                    && surfaceLow == that.surfaceLow
                    && surface == that.surface
                    && surfaceHigh == that.surfaceHigh
                    && navBar == that.navBar
                    && border == that.border
                    && textPrimary == that.textPrimary
                    && textSecondary == that.textSecondary;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    accent, accentPressed, onAccent, scrubber,
                    background, surfaceLow, surface, surfaceHigh,
                    navBar, border, textPrimary, textSecondary
            );
        }
    }

    /** Immutable shape and component appearance section of a {@link ScarletTheme}. */
    public static final class Shapes {
        public static final float MIN_CORNER_RADIUS_SCALE = 0.0f;
        public static final float MAX_CORNER_RADIUS_SCALE = 2.5f;
        public static final float DEFAULT_CORNER_RADIUS_SCALE = 1.0f;

        public static final float MIN_BORDER_WIDTH_SCALE = 0.0f;
        public static final float MAX_BORDER_WIDTH_SCALE = 2.5f;
        public static final float DEFAULT_BORDER_WIDTH_SCALE = 1.0f;

        public static final float MIN_SURFACE_OPACITY = 0.35f;
        public static final float MAX_SURFACE_OPACITY = 1.00f;
        public static final float DEFAULT_SURFACE_OPACITY = 1.00f;

        public static final Shapes DEFAULT = new Shapes(
                DEFAULT_CORNER_RADIUS_SCALE,
                DEFAULT_BORDER_WIDTH_SCALE,
                DEFAULT_SURFACE_OPACITY
        );

        public final float cornerRadiusScale;
        public final float borderWidthScale;
        public final float surfaceOpacity;

        public Shapes(float cornerRadiusScale, float borderWidthScale, float surfaceOpacity) {
            this.cornerRadiusScale = clampOrDefault(
                    cornerRadiusScale,
                    MIN_CORNER_RADIUS_SCALE,
                    MAX_CORNER_RADIUS_SCALE,
                    DEFAULT_CORNER_RADIUS_SCALE
            );
            this.borderWidthScale = clampOrDefault(
                    borderWidthScale,
                    MIN_BORDER_WIDTH_SCALE,
                    MAX_BORDER_WIDTH_SCALE,
                    DEFAULT_BORDER_WIDTH_SCALE
            );
            this.surfaceOpacity = clampOrDefault(
                    surfaceOpacity,
                    MIN_SURFACE_OPACITY,
                    MAX_SURFACE_OPACITY,
                    DEFAULT_SURFACE_OPACITY
            );
        }

        public boolean isDefault() {
            return cornerRadiusScale == DEFAULT_CORNER_RADIUS_SCALE
                    && borderWidthScale == DEFAULT_BORDER_WIDTH_SCALE
                    && surfaceOpacity == DEFAULT_SURFACE_OPACITY;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Shapes)) {
                return false;
            }
            Shapes that = (Shapes) other;
            return Float.compare(cornerRadiusScale, that.cornerRadiusScale) == 0
                    && Float.compare(borderWidthScale, that.borderWidthScale) == 0
                    && Float.compare(surfaceOpacity, that.surfaceOpacity) == 0;
        }

        @Override
        public int hashCode() {
            return Objects.hash(cornerRadiusScale, borderWidthScale, surfaceOpacity);
        }

        @Override
        public String toString() {
            return String.format(Locale.US, "Shapes{radius=%.2fx, border=%.2fx, opacity=%.2f}",
                    cornerRadiusScale, borderWidthScale, surfaceOpacity);
        }
    }

    /** Immutable layout and spacing density section of a {@link ScarletTheme}. */
    public static final class Layout {
        public static final float MIN_SPACING_SCALE = 0.80f;
        public static final float MAX_SPACING_SCALE = 1.25f;
        public static final float DEFAULT_SPACING_SCALE = 1.0f;

        public static final Layout DEFAULT = new Layout(DEFAULT_SPACING_SCALE);

        public final float spacingScale;

        public Layout(float spacingScale) {
            this.spacingScale = clampOrDefault(
                    spacingScale,
                    MIN_SPACING_SCALE,
                    MAX_SPACING_SCALE,
                    DEFAULT_SPACING_SCALE
            );
        }

        public boolean isDefault() {
            return spacingScale == DEFAULT_SPACING_SCALE;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Layout)) {
                return false;
            }
            Layout that = (Layout) other;
            return Float.compare(spacingScale, that.spacingScale) == 0;
        }

        @Override
        public int hashCode() {
            return Float.hashCode(spacingScale);
        }

        @Override
        public String toString() {
            return String.format(Locale.US, "Layout{spacing=%.2fx}", spacingScale);
        }
    }

    /** Immutable typography section of a {@link ScarletTheme}. */
    public static final class Typography {
        public static final float MIN_FONT_SCALE = 0.85f;
        public static final float MAX_FONT_SCALE = 1.20f;
        public static final float DEFAULT_FONT_SCALE = 1.0f;

        public static final int MIN_FONT_WEIGHT_OFFSET = -200;
        public static final int MAX_FONT_WEIGHT_OFFSET = 200;
        public static final int DEFAULT_FONT_WEIGHT_OFFSET = 0;

        public static final float MIN_LETTER_SPACING_SP = -0.5f;
        public static final float MAX_LETTER_SPACING_SP = 2.0f;
        public static final float DEFAULT_LETTER_SPACING_SP = 0.0f;

        public static final Typography DEFAULT = new Typography(
                FontFamily.DEFAULT,
                DEFAULT_FONT_SCALE,
                DEFAULT_FONT_WEIGHT_OFFSET,
                DEFAULT_LETTER_SPACING_SP
        );

        public enum FontFamily {
            DEFAULT("default", "Default"),
            SANS_SERIF("sans-serif", "Sans-Serif"),
            SERIF("serif", "Serif"),
            MONOSPACE("monospace", "Monospace"),
            CURSIVE("cursive", "Cursive");

            public final String cssValue;
            public final String displayName;

            FontFamily(String cssValue, String displayName) {
                this.cssValue = cssValue;
                this.displayName = displayName;
            }

            public static FontFamily fromCssValue(String raw) {
                if (raw == null) {
                    return null;
                }
                String normalized = raw.trim().toLowerCase(Locale.US);
                if (normalized.length() >= 2
                        && ((normalized.startsWith("\"") && normalized.endsWith("\""))
                        || (normalized.startsWith("'") && normalized.endsWith("'")))) {
                    normalized = normalized.substring(1, normalized.length() - 1).trim();
                }
                for (FontFamily family : values()) {
                    if (family.cssValue.equals(normalized)) {
                        return family;
                    }
                }
                return null;
            }
        }

        public final FontFamily fontFamily;
        public final float fontScale;
        public final int fontWeightOffset;
        public final float letterSpacingSp;

        public Typography(
                FontFamily fontFamily,
                float fontScale,
                int fontWeightOffset,
                float letterSpacingSp
        ) {
            this.fontFamily = fontFamily != null ? fontFamily : FontFamily.DEFAULT;
            this.fontScale = clampOrDefault(
                    fontScale,
                    MIN_FONT_SCALE,
                    MAX_FONT_SCALE,
                    DEFAULT_FONT_SCALE
            );
            this.fontWeightOffset = clampInt(
                    fontWeightOffset,
                    MIN_FONT_WEIGHT_OFFSET,
                    MAX_FONT_WEIGHT_OFFSET
            );
            this.letterSpacingSp = clampOrDefault(
                    letterSpacingSp,
                    MIN_LETTER_SPACING_SP,
                    MAX_LETTER_SPACING_SP,
                    DEFAULT_LETTER_SPACING_SP
            );
        }

        public boolean isDefault() {
            return fontFamily == FontFamily.DEFAULT
                    && fontScale == DEFAULT_FONT_SCALE
                    && fontWeightOffset == DEFAULT_FONT_WEIGHT_OFFSET
                    && letterSpacingSp == DEFAULT_LETTER_SPACING_SP;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Typography)) {
                return false;
            }
            Typography that = (Typography) other;
            return fontFamily == that.fontFamily
                    && Float.compare(fontScale, that.fontScale) == 0
                    && fontWeightOffset == that.fontWeightOffset
                    && Float.compare(letterSpacingSp, that.letterSpacingSp) == 0;
        }

        @Override
        public int hashCode() {
            return Objects.hash(fontFamily, fontScale, fontWeightOffset, letterSpacingSp);
        }

        @Override
        public String toString() {
            return String.format(Locale.US,
                    "Typography{family=%s, scale=%.2fx, weightOffset=%d, letterSpacing=%.2fsp}",
                    fontFamily.cssValue, fontScale, fontWeightOffset, letterSpacingSp);
        }
    }

    public static final class Preset {
        public final String id;
        public final String name;
        public final String description;
        public final ScarletTheme theme;

        public Preset(String id, String name, String description, ScarletTheme theme) {
            this.id = Objects.requireNonNull(id, "id");
            this.name = Objects.requireNonNull(name, "name");
            this.description = Objects.requireNonNull(description, "description");
            this.theme = Objects.requireNonNull(theme, "theme");
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public String getDescription() {
            return description;
        }

        public ScarletTheme getTheme() {
            return theme;
        }
    }

    public static final class Builder {
        private int accent;
        private int accentPressed;
        private int onAccent;
        private int scrubber;
        private int background;
        private int surfaceLow;
        private int surface;
        private int surfaceHigh;
        private int navBar;
        private int border;
        private int textPrimary;
        private int textSecondary;

        private float cornerRadiusScale;
        private float borderWidthScale;
        private float surfaceOpacity;
        private float spacingScale;
        private Typography.FontFamily fontFamily;
        private float fontScale;
        private int fontWeightOffset;
        private float letterSpacingSp;

        public Builder() {
            this(defaultTheme());
        }

        public Builder(ScarletTheme source) {
            ScarletTheme base = source != null ? source : defaultTheme();
            this.accent = base.colors.accent;
            this.accentPressed = base.colors.accentPressed;
            this.onAccent = base.colors.onAccent;
            this.scrubber = base.colors.scrubber;
            this.background = base.colors.background;
            this.surfaceLow = base.colors.surfaceLow;
            this.surface = base.colors.surface;
            this.surfaceHigh = base.colors.surfaceHigh;
            this.navBar = base.colors.navBar;
            this.border = base.colors.border;
            this.textPrimary = base.colors.textPrimary;
            this.textSecondary = base.colors.textSecondary;

            this.cornerRadiusScale = base.shapes.cornerRadiusScale;
            this.borderWidthScale = base.shapes.borderWidthScale;
            this.surfaceOpacity = base.shapes.surfaceOpacity;
            this.spacingScale = base.layout.spacingScale;
            this.fontFamily = base.typography.fontFamily;
            this.fontScale = base.typography.fontScale;
            this.fontWeightOffset = base.typography.fontWeightOffset;
            this.letterSpacingSp = base.typography.letterSpacingSp;
        }

        public Builder accent(int color) {
            this.accent = opaque(color);
            return this;
        }

        public Builder accentPressed(int color) {
            this.accentPressed = opaque(color);
            return this;
        }

        public Builder onAccent(int color) {
            this.onAccent = opaque(color);
            return this;
        }

        public Builder scrubber(int color) {
            this.scrubber = opaque(color);
            return this;
        }

        public Builder background(int color) {
            this.background = opaque(color);
            return this;
        }

        public Builder surfaceLow(int color) {
            this.surfaceLow = opaque(color);
            return this;
        }

        public Builder surface(int color) {
            this.surface = opaque(color);
            return this;
        }

        public Builder surfaceHigh(int color) {
            this.surfaceHigh = opaque(color);
            return this;
        }

        public Builder navBar(int color) {
            this.navBar = opaque(color);
            return this;
        }

        public Builder border(int color) {
            this.border = opaque(color);
            return this;
        }

        public Builder textPrimary(int color) {
            this.textPrimary = opaque(color);
            return this;
        }

        public Builder textSecondary(int color) {
            this.textSecondary = opaque(color);
            return this;
        }

        public Builder cornerRadiusScale(float scale) {
            this.cornerRadiusScale = scale;
            return this;
        }

        public Builder borderWidthScale(float scale) {
            this.borderWidthScale = scale;
            return this;
        }

        public Builder surfaceOpacity(float opacity) {
            this.surfaceOpacity = opacity;
            return this;
        }

        public Builder spacingScale(float scale) {
            this.spacingScale = scale;
            return this;
        }

        public Builder fontFamily(Typography.FontFamily family) {
            this.fontFamily = family != null ? family : Typography.FontFamily.DEFAULT;
            return this;
        }

        public Builder fontScale(float scale) {
            this.fontScale = scale;
            return this;
        }

        public Builder fontWeightOffset(int offset) {
            this.fontWeightOffset = offset;
            return this;
        }

        public Builder letterSpacingSp(float sp) {
            this.letterSpacingSp = sp;
            return this;
        }

        public ScarletTheme build() {
            return new ScarletTheme(
                    new Colors(
                            accent, accentPressed, onAccent, scrubber,
                            background, surfaceLow, surface, surfaceHigh,
                            navBar, border, textPrimary, textSecondary
                    ),
                    new Shapes(cornerRadiusScale, borderWidthScale, surfaceOpacity),
                    new Layout(spacingScale),
                    new Typography(fontFamily, fontScale, fontWeightOffset, letterSpacingSp)
            );
        }
    }
}
