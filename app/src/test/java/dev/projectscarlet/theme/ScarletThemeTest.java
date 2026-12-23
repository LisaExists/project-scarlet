package dev.projectscarlet.theme;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.projectscarlet.ScarletConfig;
import dev.projectscarlet.hooks.NetflixThemeEngine;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * JVM unit tests for {@link ScarletTheme}, {@link ScarletThemeCss}, official Catppuccin
 * presets, non-color dimension/opacity/typography guards, and video letterboxing locks.
 */
public final class ScarletThemeTest {

    // -------------------------------------------------------------------------
    // ScarletThemeCss.parse & format across all 4 schema categories
    // -------------------------------------------------------------------------

    @Test
    public void cssParse_validRootBlockWithAllFourSchemaCategories() {
        String css = ""
                + "/* Multi-category Scarlet theme */\n"
                + ":root {\n"
                + "  --accent: #f24; /* 3-digit hex -> #FF2244 */\n"
                + "  --accent-pressed: #991122;\n"
                + "  --on-accent: #FFFFFFFF;\n"
                + "  --scrubber: rgb(255, 69, 99);\n"
                + "  --background: #000000;\n"
                + "  --surface-low: rgba(17, 13, 15, 0.9);\n"
                + "  --surface: rgba(28, 21, 25, 100%);\n"
                + "  --surface-high: #2B2026;\n"
                + "  --nav-bar: #0A0809;\n"
                + "  --border: #44333C;\n"
                + "  --text-primary: #fff;\n"
                + "  --text-secondary: rgb(191, 178, 184);\n"
                + "  --corner-radius-scale: 1.50;\n"
                + "  --border-width-scale: 1.25x;\n"
                + "  --surface-opacity: 88%;\n"
                + "  --spacing-scale: 0.90;\n"
                + "  --font-family: serif;\n"
                + "  --font-scale: 1.10;\n"
                + "  --font-weight-offset: +100;\n"
                + "  --letter-spacing: 0.75sp;\n"
                + "}\n";

        ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(css);

        assertTrue("Expected valid CSS parse: " + result.errors, result.isValid());
        assertTrue("Unexpected warnings: " + result.warnings, result.warnings.isEmpty());
        assertEquals(20, result.matchedTokens);

        assertEquals(0xFFFF2244, result.theme.colors.accent);
        assertEquals(0xFF991122, result.theme.colors.accentPressed);
        assertEquals(0xFFFFFFFF, result.theme.colors.onAccent);
        assertEquals(0xFFFF4563, result.theme.colors.scrubber);
        assertEquals(0xFF000000, result.theme.colors.background);
        assertEquals(0xFF110D0F, result.theme.colors.surfaceLow);
        assertEquals(0xFF1C1519, result.theme.colors.surface);
        assertEquals(0xFF2B2026, result.theme.colors.surfaceHigh);
        assertEquals(0xFF0A0809, result.theme.colors.navBar);
        assertEquals(0xFF44333C, result.theme.colors.border);
        assertEquals(0xFFFFFFFF, result.theme.colors.textPrimary);
        assertEquals(0xFFBFB2B8, result.theme.colors.textSecondary);

        assertEquals(1.50f, result.theme.shapes.cornerRadiusScale, 0.0001f);
        assertEquals(1.25f, result.theme.shapes.borderWidthScale, 0.0001f);
        assertEquals(0.88f, result.theme.shapes.surfaceOpacity, 0.0001f);

        assertEquals(0.90f, result.theme.layout.spacingScale, 0.0001f);

        assertEquals(ScarletTheme.Typography.FontFamily.SERIF, result.theme.typography.fontFamily);
        assertEquals(1.10f, result.theme.typography.fontScale, 0.0001f);
        assertEquals(100, result.theme.typography.fontWeightOffset);
        assertEquals(0.75f, result.theme.typography.letterSpacingSp, 0.0001f);
    }

    @Test
    public void cssParse_bareDeclarationsAndDerivedOptionalTokensIncludingBorder() {
        String css = ""
                + "--accent: #F59E0B;\n"
                + "--background: #101018;\n";

        ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(css);

        assertTrue(result.isValid());
        assertTrue(result.warnings.isEmpty());
        assertEquals(2, result.matchedTokens);

        assertEquals(0xFFF59E0B, result.theme.colors.accent);
        assertEquals(ScarletTheme.darken(0xFFF59E0B, 0.72f), result.theme.colors.accentPressed);
        assertEquals(ScarletTheme.bestOnColor(0xFFF59E0B), result.theme.colors.onAccent);
        assertEquals(0xFFF59E0B, result.theme.colors.scrubber);

        int expectedSurfaceHigh = ScarletTheme.lighten(0xFF101018, 0.20f);
        assertEquals(0xFF101018, result.theme.colors.background);
        assertEquals(ScarletTheme.lighten(0xFF101018, 0.08f), result.theme.colors.surfaceLow);
        assertEquals(ScarletTheme.lighten(0xFF101018, 0.14f), result.theme.colors.surface);
        assertEquals(expectedSurfaceHigh, result.theme.colors.surfaceHigh);
        assertEquals(ScarletTheme.lighten(0xFF101018, 0.05f), result.theme.colors.navBar);
        assertEquals(
                ScarletTheme.deriveBorder(expectedSurfaceHigh, ScarletTheme.defaultTheme().colors.textSecondary),
                result.theme.colors.border
        );
        assertTrue(result.theme.shapes.isDefault());
        assertTrue(result.theme.layout.isDefault());
        assertTrue(result.theme.typography.isDefault());
    }

    @Test
    public void cssParse_clampsOutOfRangeNumericTokensWithNonFatalWarnings() {
        String css = ":root {\n"
                + "  --corner-radius-scale: 9.0;\n"
                + "  --border-width-scale: -1.0;\n"
                + "  --surface-opacity: 0.20;\n"
                + "  --spacing-scale: 2.0;\n"
                + "  --font-scale: 0.40;\n"
                + "  --font-weight-offset: 600;\n"
                + "  --letter-spacing: 5.0sp;\n"
                + "}\n";

        ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(css);

        assertTrue("Out-of-range values should clamp with warnings, not errors", result.isValid());
        assertEquals(7, result.matchedTokens);
        assertEquals(7, result.warnings.size());

        assertEquals(ScarletTheme.Shapes.MAX_CORNER_RADIUS_SCALE, result.theme.shapes.cornerRadiusScale, 0.0001f);
        assertEquals(ScarletTheme.Shapes.MIN_BORDER_WIDTH_SCALE, result.theme.shapes.borderWidthScale, 0.0001f);
        assertEquals(0.35f, ScarletTheme.Shapes.MIN_SURFACE_OPACITY, 0.0001f);
        assertEquals(0.35f, result.theme.shapes.surfaceOpacity, 0.0001f);
        assertEquals(ScarletTheme.Layout.MAX_SPACING_SCALE, result.theme.layout.spacingScale, 0.0001f);
        assertEquals(ScarletTheme.Typography.MIN_FONT_SCALE, result.theme.typography.fontScale, 0.0001f);
        assertEquals(ScarletTheme.Typography.MAX_FONT_WEIGHT_OFFSET, result.theme.typography.fontWeightOffset);
        assertEquals(ScarletTheme.Typography.MAX_LETTER_SPACING_SP, result.theme.typography.letterSpacingSp, 0.0001f);

        // 0.35..1.00 surface opacity values parse cleanly without clamping warnings
        ScarletThemeCss.ParseResult lowOpacity = ScarletThemeCss.parse(":root { --surface-opacity: 40%; }\n");
        assertTrue(lowOpacity.isValid());
        assertTrue("Expected no warning for 40% surface opacity: " + lowOpacity.warnings,
                lowOpacity.warnings.isEmpty());
        assertEquals(0.40f, lowOpacity.theme.shapes.surfaceOpacity, 0.0001f);
    }

    @Test
    public void cssParse_parseColorSupportsHexRgbAndRgbaAlpha() {
        assertEquals(Integer.valueOf(0xFFAA5500), ScarletThemeCss.parseColor("#a50"));
        assertEquals(Integer.valueOf(0xFFE50914), ScarletThemeCss.parseColor("#E50914"));
        assertEquals(Integer.valueOf(0x66E50914), ScarletThemeCss.parseColor("#66E50914"));
        assertEquals(Integer.valueOf(0xFF102030), ScarletThemeCss.parseColor("rgb(16, 32, 48)"));
        assertEquals(Integer.valueOf(0x80102030), ScarletThemeCss.parseColor("rgba(16, 32, 48, 0.5)"));
        assertEquals(Integer.valueOf(0xFF102030), ScarletThemeCss.parseColor("rgba(16, 32, 48, 100%)"));

        assertNull(ScarletThemeCss.parseColor(null));
        assertNull(ScarletThemeCss.parseColor(""));
        assertNull(ScarletThemeCss.parseColor("#1234"));
        assertNull(ScarletThemeCss.parseColor("#GGGGGG"));
        assertNull(ScarletThemeCss.parseColor("rgb(256, 0, 0)"));
        assertNull(ScarletThemeCss.parseColor("rgba(0, 0, 0, 1.5)"));
        assertNull(ScarletThemeCss.parseColor("red"));
    }

    @Test
    public void cssParse_reportsMalformedColorsTypographyAndSyntaxErrors() {
        String badCss = ":root {\n"
                + "  --accent: #ZZZZZZ;\n"
                + "  --background: rgb(999, 0, 0);\n"
                + "  --surface: ;\n"
                + "  --font-family: comic-sans;\n"
                + "  --font-weight-offset: bold;\n"
                + "  --letter-spacing: wide;\n"
                + "  broken-line-without-colon;\n";

        ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(badCss);

        assertFalse(result.isValid());
        assertTrue("Expected at least 8 errors, got " + result.errors, result.errors.size() >= 8);
        assertEquals(0, result.matchedTokens);
    }

    @Test
    public void cssParse_reportsUnknownTokenWarningsWithoutFailingValidity() {
        String css = ":root {\n"
                + "  --accent: #A855F7;\n"
                + "  --unknown-token: #123456;\n"
                + "  color: #FFFFFF;\n"
                + "}\n";

        ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(css);

        assertTrue(result.isValid());
        assertEquals(1, result.matchedTokens);
        assertEquals(2, result.warnings.size());
        assertEquals(0xFFA855F7, result.theme.colors.accent);
    }

    @Test
    public void cssFormatAndParse_losslessRoundTripForAllElevenPresetsAndCustomTheme() {
        for (ScarletTheme.Preset preset : ScarletTheme.presets()) {
            String formatted = ScarletThemeCss.format(preset.theme);
            assertTrue(formatted.contains("/* Colours */"));
            assertTrue(formatted.contains("/* Shapes & Components */"));
            assertTrue(formatted.contains("/* Layout & Spacing */"));
            assertTrue(formatted.contains("/* Typography */"));

            ScarletThemeCss.ParseResult reparsed = ScarletThemeCss.parse(formatted);
            assertTrue("Preset " + preset.id + " CSS should be valid", reparsed.isValid());
            assertTrue("Preset " + preset.id + " CSS should have no warnings", reparsed.warnings.isEmpty());
            assertEquals(20, reparsed.matchedTokens);
            assertEquals("Round-trip mismatch for preset " + preset.id, preset.theme, reparsed.theme);
        }

        ScarletTheme custom = ScarletTheme.builder()
                .accent(0xFF123456)
                .accentPressed(0xFF0A1E30)
                .onAccent(0xFFFAFAFA)
                .scrubber(0xFF345678)
                .background(0xFF040608)
                .surfaceLow(0xFF0D1116)
                .surface(0xFF161C24)
                .surfaceHigh(0xFF222B36)
                .navBar(0xFF070A0E)
                .border(0xFF334155)
                .textPrimary(0xFFF0F4F8)
                .textSecondary(0xFF9AA6B2)
                .cornerRadiusScale(1.75f)
                .borderWidthScale(1.50f)
                .surfaceOpacity(0.85f)
                .spacingScale(1.15f)
                .fontFamily(ScarletTheme.Typography.FontFamily.MONOSPACE)
                .fontScale(1.05f)
                .fontWeightOffset(-100)
                .letterSpacingSp(0.50f)
                .build();
        ScarletThemeCss.ParseResult roundTrip = ScarletThemeCss.parse(ScarletThemeCss.format(custom));
        assertTrue(roundTrip.isValid());
        assertTrue(roundTrip.warnings.isEmpty());
        assertEquals(20, roundTrip.matchedTokens);
        assertEquals(custom, roundTrip.theme);
    }

    // -------------------------------------------------------------------------
    // Built-in presets & official Catppuccin flavours
    // -------------------------------------------------------------------------

    @Test
    public void presets_containsElevenDistinctImmutablePresetsWithValidOpaqueColors() {
        List<ScarletTheme.Preset> presets = ScarletTheme.presets();
        assertEquals(11, presets.size());

        Set<String> ids = new HashSet<>();
        for (ScarletTheme.Preset preset : presets) {
            assertNotNull(preset.id);
            assertFalse(preset.id.trim().isEmpty());
            assertNotNull(preset.name);
            assertFalse(preset.name.trim().isEmpty());
            assertNotNull(preset.description);
            assertFalse(preset.description.trim().isEmpty());
            assertNotNull(preset.theme);
            assertTrue("Duplicate preset id: " + preset.id, ids.add(preset.id));

            for (String token : ScarletThemeCss.COLOR_TOKEN_NAMES) {
                Integer color = preset.theme.getTokenColor(token);
                assertNotNull("Missing token " + token + " in preset " + preset.id, color);
                assertEquals(
                        "Token " + token + " in preset " + preset.id + " must be opaque",
                        0xFF,
                        (color >>> 24) & 0xFF
                );
            }

            assertEquals(preset, ScarletTheme.findPresetById(preset.id));
            assertEquals(preset, ScarletTheme.matchPreset(preset.theme));
        }
    }

    @Test
    public void catppuccinPresets_matchOfficialCanonicalPalettesAndRemainImmutable() {
        // Catppuccin Latte
        ScarletTheme.Preset latte = ScarletTheme.findPresetById("catppuccin-latte");
        assertNotNull(latte);
        assertEquals("Catppuccin Latte", latte.name);
        assertEquals(0xFFEFF1F5, latte.theme.colors.background);
        assertEquals(0xFFE6E9EF, latte.theme.colors.surfaceLow);
        assertEquals(0xFFCCD0DA, latte.theme.colors.surface);
        assertEquals(0xFFBCC0CC, latte.theme.colors.surfaceHigh);
        assertEquals(0xFFDCE0E8, latte.theme.colors.navBar);
        assertEquals(0xFFACB0BE, latte.theme.colors.border);
        assertEquals(0xFF8839EF, latte.theme.colors.accent);
        assertEquals(0xFF6625BA, latte.theme.colors.accentPressed);
        assertEquals(0xFFFFFFFF, latte.theme.colors.onAccent);
        assertEquals(0xFFD20F39, latte.theme.colors.scrubber);
        assertEquals(0xFF4C4F69, latte.theme.colors.textPrimary);
        assertEquals(0xFF6C6F85, latte.theme.colors.textSecondary);

        // Catppuccin Frappé
        ScarletTheme.Preset frappe = ScarletTheme.findPresetById("catppuccin-frappe");
        assertNotNull(frappe);
        assertEquals("Catppuccin Frappé", frappe.name);
        assertEquals(0xFF303446, frappe.theme.colors.background);
        assertEquals(0xFF292C3C, frappe.theme.colors.surfaceLow);
        assertEquals(0xFF414559, frappe.theme.colors.surface);
        assertEquals(0xFF51576D, frappe.theme.colors.surfaceHigh);
        assertEquals(0xFF232634, frappe.theme.colors.navBar);
        assertEquals(0xFF626880, frappe.theme.colors.border);
        assertEquals(0xFFCA9EE6, frappe.theme.colors.accent);
        assertEquals(0xFFA97AC9, frappe.theme.colors.accentPressed);
        assertEquals(0xFF232634, frappe.theme.colors.onAccent);
        assertEquals(0xFFE78284, frappe.theme.colors.scrubber);
        assertEquals(0xFFC6D0F5, frappe.theme.colors.textPrimary);
        assertEquals(0xFFA5ADCE, frappe.theme.colors.textSecondary);

        // Catppuccin Macchiato
        ScarletTheme.Preset macchiato = ScarletTheme.findPresetById("catppuccin-macchiato");
        assertNotNull(macchiato);
        assertEquals("Catppuccin Macchiato", macchiato.name);
        assertEquals(0xFF24273A, macchiato.theme.colors.background);
        assertEquals(0xFF1E2030, macchiato.theme.colors.surfaceLow);
        assertEquals(0xFF363A4F, macchiato.theme.colors.surface);
        assertEquals(0xFF494D64, macchiato.theme.colors.surfaceHigh);
        assertEquals(0xFF181926, macchiato.theme.colors.navBar);
        assertEquals(0xFF5B6078, macchiato.theme.colors.border);
        assertEquals(0xFFC6A0F6, macchiato.theme.colors.accent);
        assertEquals(0xFFA27AD6, macchiato.theme.colors.accentPressed);
        assertEquals(0xFF181926, macchiato.theme.colors.onAccent);
        assertEquals(0xFFED8796, macchiato.theme.colors.scrubber);
        assertEquals(0xFFCAD3F5, macchiato.theme.colors.textPrimary);
        assertEquals(0xFFA5ADCB, macchiato.theme.colors.textSecondary);

        // Catppuccin Mocha
        ScarletTheme.Preset mocha = ScarletTheme.findPresetById("catppuccin-mocha");
        assertNotNull(mocha);
        assertEquals("Catppuccin Mocha", mocha.name);
        assertEquals(0xFF1E1E2E, mocha.theme.colors.background);
        assertEquals(0xFF181825, mocha.theme.colors.surfaceLow);
        assertEquals(0xFF313244, mocha.theme.colors.surface);
        assertEquals(0xFF45475A, mocha.theme.colors.surfaceHigh);
        assertEquals(0xFF11111B, mocha.theme.colors.navBar);
        assertEquals(0xFF585B70, mocha.theme.colors.border);
        assertEquals(0xFFCBA6F7, mocha.theme.colors.accent);
        assertEquals(0xFFA67FD6, mocha.theme.colors.accentPressed);
        assertEquals(0xFF11111B, mocha.theme.colors.onAccent);
        assertEquals(0xFFF38BA8, mocha.theme.colors.scrubber);
        assertEquals(0xFFCDD6F4, mocha.theme.colors.textPrimary);
        assertEquals(0xFFA6ADC8, mocha.theme.colors.textSecondary);

        // Customizing a preset returns a new immutable copy and never mutates the built-in definition.
        ScarletTheme customized = mocha.theme
                .withAccent(0xFFFF0000)
                .withCornerRadiusScale(2.0f)
                .withFontScale(1.15f);
        assertNotEquals(mocha.theme, customized);
        assertEquals(0xFFCBA6F7, ScarletTheme.findPresetById("catppuccin-mocha").theme.colors.accent);
        assertEquals(1.0f, ScarletTheme.findPresetById("catppuccin-mocha").theme.shapes.cornerRadiusScale, 0.0001f);
        assertEquals(1.0f, ScarletTheme.findPresetById("catppuccin-mocha").theme.typography.fontScale, 0.0001f);
    }

    // -------------------------------------------------------------------------
    // Hawkins Color, Border, and Surface Opacity Resolution
    // -------------------------------------------------------------------------

    @Test
    public void resolveHawkinsToken_mapsColorsBordersAndElevatedSurfaceOpacityOnly() {
        ScarletTheme theme = ScarletTheme.findPresetById("amethyst").theme
                .withSurfaceOpacity(0.80f);

        // Brand / accent & alpha preservation
        assertEquals(Integer.valueOf(theme.colors.accent),
                theme.resolveHawkinsToken("surface-product-brand", 0xFFE50914));
        assertEquals(Integer.valueOf((0x66 << 24) | (theme.colors.accent & 0x00FFFFFF)),
                theme.resolveHawkinsToken("button--surface-brand-disabled", 0x66E50914));
        assertEquals(Integer.valueOf(theme.colors.accentPressed),
                theme.resolveHawkinsToken("button--surface-brand-pressed", 0xFF99161D));
        assertEquals(Integer.valueOf(theme.colors.onAccent),
                theme.resolveHawkinsToken("button--foreground-brand", 0xFFFFFFFF));

        // Scrubber
        assertEquals(Integer.valueOf(theme.colors.scrubber),
                theme.resolveHawkinsToken("progress--surface-track", 0xFFE50914));
        assertEquals(Integer.valueOf(theme.colors.scrubber),
                theme.resolveHawkinsToken("progress--surface-knob", 0xFFE50914));

        // Root canvas is NEVER alpha-modulated by surfaceOpacity
        assertEquals(Integer.valueOf(theme.colors.background),
                theme.resolveHawkinsToken("surface", 0xFF000000));
        assertEquals(Integer.valueOf(theme.colors.background),
                theme.resolveHawkinsToken("card--surface-canvas", 0xFF000000));

        // Elevated surfaces apply surfaceOpacity (0xFF * 0.80 = 204 = 0xCC)
        assertEquals(Integer.valueOf((0xCC << 24) | (theme.colors.surfaceLow & 0x00FFFFFF)),
                theme.resolveHawkinsToken("surface-low", 0xFF161616));
        assertEquals(Integer.valueOf((0xCC << 24) | (theme.colors.surfaceLow & 0x00FFFFFF)),
                theme.resolveHawkinsToken("dialog--surface", 0xFF161616));
        assertEquals(Integer.valueOf((0xCC << 24) | (theme.colors.surface & 0x00FFFFFF)),
                theme.resolveHawkinsToken("sheet--surface", 0xFF232323));
        assertEquals(Integer.valueOf((0xCC << 24) | (theme.colors.surfaceHigh & 0x00FFFFFF)),
                theme.resolveHawkinsToken("surface-high", 0xFF2D2D2D));

        // Neutral border / outline / divider tokens map to colors.border
        assertEquals(Integer.valueOf(theme.colors.border),
                theme.resolveHawkinsToken("border", 0xFF404040));
        assertEquals(Integer.valueOf(theme.colors.border),
                theme.resolveHawkinsToken("card--border-standard", 0xFF404040));
        assertEquals(Integer.valueOf(theme.colors.border),
                theme.resolveHawkinsToken("dialog--border", 0xFF404040));
        assertEquals(Integer.valueOf(theme.colors.border),
                theme.resolveHawkinsToken("divider--border-low", 0xFF404040));
        assertEquals(Integer.valueOf((0x80 << 24) | (theme.colors.border & 0x00FFFFFF)),
                theme.resolveHawkinsToken("custom-panel--border-muted", 0x80404040));

        // Semantic system/error/warning borders stay unmapped so status indicators stay clear
        assertNull(theme.resolveHawkinsToken("border-system-error", 0xFFFF0000));
        assertNull(theme.resolveHawkinsToken("input--border-error", 0xFFFF0000));

        // Scrim / overlay / transparent / unknown tokens always return null
        assertNull(theme.resolveHawkinsToken("surface-product-brand", 0x00E50914));
        assertNull(theme.resolveHawkinsToken("dialog--surface-scrim", 0xB3000000));
        assertNull(theme.resolveHawkinsToken("surface-overlay", 0x80000000));
        assertNull(theme.resolveHawkinsToken("surface-transparent", 0xFF000000));
        assertNull(theme.resolveHawkinsToken("unknown-custom-token", 0xFFFFFFFF));
    }

    @Test
    public void resolveHawkinsToken_expandedPaletteChromeAndPlayerBlackGuard() {
        ScarletTheme theme = ScarletTheme.findPresetById("catppuccin-latte").theme
                .withSurfaceOpacity(0.50f);

        // gray-700 (BottomNav) -> colors.surface with surfaceOpacity (0xFF * 0.50 = 128 = 0x80)
        assertEquals(
                Integer.valueOf((0x80 << 24) | (theme.colors.surface & 0x00FFFFFF)),
                theme.resolveHawkinsToken("gray-700", 0xFF333333)
        );

        // Translucent white-t* tokens map to accent / border / textSecondary preserving alpha
        assertEquals(
                Integer.valueOf((0x1A << 24) | (theme.colors.border & 0x00FFFFFF)),
                theme.resolveHawkinsToken("white-t10", 0x1AFFFFFF)
        );
        assertEquals(
                Integer.valueOf((0x0A << 24) | (theme.colors.accent & 0x00FFFFFF)),
                theme.resolveHawkinsToken("white-t04", 0x0AFFFFFF)
        );
        assertEquals(
                Integer.valueOf((0x99 << 24) | (theme.colors.textSecondary & 0x00FFFFFF)),
                theme.resolveHawkinsToken("white-t60", 0x99FFFFFF)
        );

        // Raw white maps to textPrimary so light themes remain readable
        assertEquals(
                Integer.valueOf(theme.colors.textPrimary),
                theme.resolveHawkinsToken("white", 0xFFFFFFFF)
        );

        // Raw black maps to background when allowBlackSurface=true, untouched (null) when false
        assertEquals(
                Integer.valueOf(theme.colors.background),
                theme.resolveHawkinsToken("black", 0xFF000000, true)
        );
        assertNull(theme.resolveHawkinsToken("black", 0xFF000000, false));

        // black-t* scrims/overlays are NEVER modified regardless of allowBlackSurface
        assertNull(theme.resolveHawkinsToken("black-t50", 0x80000000, true));
        assertNull(theme.resolveHawkinsToken("black-t50", 0x80000000, false));

        // Expanded primary/secondary/chip/dialog/highlight component tokens
        assertEquals(
                Integer.valueOf(theme.colors.accent),
                theme.resolveHawkinsToken("button--surface-primary", 0xFFFFFFFF)
        );
        assertEquals(
                Integer.valueOf(theme.colors.onAccent),
                theme.resolveHawkinsToken("button--foreground-primary", 0xFF000000)
        );
        assertEquals(
                Integer.valueOf((0x80 << 24) | (theme.colors.surface & 0x00FFFFFF)),
                theme.resolveHawkinsToken("button-icon--surface-secondary", 0xFF333333)
        );
        assertEquals(
                Integer.valueOf(theme.colors.accent),
                theme.resolveHawkinsToken("chip--surface-selected", 0xFFFFFFFF)
        );
        assertEquals(
                Integer.valueOf((0x80 << 24) | (theme.colors.surfaceLow & 0x00FFFFFF)),
                theme.resolveHawkinsToken("dialog--surface-content", 0xFF161616)
        );
        assertEquals(
                Integer.valueOf((0x80 << 24) | (theme.colors.surfaceHigh & 0x00FFFFFF)),
                theme.resolveHawkinsToken("surface-highlight-dim", 0xFF3A3A3A)
        );
    }

    @Test
    public void resolveHawkinsToken_detailsAndSheetsPolishTokens() {
        ScarletTheme theme = ScarletTheme.findPresetById("catppuccin-mocha").theme
                .withSurfaceOpacity(0.80f);

        // foreground-highlight* -> textPrimary (alpha preserved, no surfaceOpacity)
        assertEquals(
                Integer.valueOf(theme.colors.textPrimary),
                theme.resolveHawkinsToken("foreground-highlight", 0xFFFFFFFF)
        );
        assertEquals(
                Integer.valueOf((0xCC << 24) | (theme.colors.textPrimary & 0x00FFFFFF)),
                theme.resolveHawkinsToken("foreground-highlight-subtle", 0xCCFFFFFF)
        );
        assertEquals(
                Integer.valueOf((0x99 << 24) | (theme.colors.textPrimary & 0x00FFFFFF)),
                theme.resolveHawkinsToken("foreground-highlight-dim", 0x99FFFFFF)
        );

        // action-list-item--surface-pressed & tab-item--surface-ripple -> surfaceHigh (with surfaceOpacity)
        // 0xFF * 0.80 = 204 = 0xCC; 0x80 * 0.80 = 102 = 0x66
        assertEquals(
                Integer.valueOf((0xCC << 24) | (theme.colors.surfaceHigh & 0x00FFFFFF)),
                theme.resolveHawkinsToken("action-list-item--surface-pressed", 0xFF3A3A3A)
        );
        assertEquals(
                Integer.valueOf((0x66 << 24) | (theme.colors.surfaceHigh & 0x00FFFFFF)),
                theme.resolveHawkinsToken("tab-item--surface-ripple", 0x80ABABAB)
        );

        // divider--foreground -> border (alpha preserved)
        assertEquals(
                Integer.valueOf((0x2F << 24) | (theme.colors.border & 0x00FFFFFF)),
                theme.resolveHawkinsToken("divider--foreground", 0x2FFFFFFF)
        );
    }

    // -------------------------------------------------------------------------
    // Non-color Dimension, View Shape, and Typography Guards
    // -------------------------------------------------------------------------

    @Test
    public void dimensionAndShapeGuards_preserveCirclesZeroBordersAndViewportBreakpoints() {
        ScarletTheme theme = ScarletTheme.defaultTheme().toBuilder()
                .cornerRadiusScale(2.0f)
                .borderWidthScale(2.5f)
                .spacingScale(1.20f)
                .build();

        // Corner radius scales normally and clamps to [0, 32]dp
        assertEquals(Float.valueOf(8.0f), theme.resolveHawkinsDimensionDp("button--border-radius", 4.0f));
        assertEquals(Float.valueOf(32.0f), theme.resolveHawkinsDimensionDp("toast--border-radius", 24.0f));

        // Circle/pill radii (>= 9999dp) and <= 0dp are NEVER altered
        assertNull(theme.resolveHawkinsDimensionDp("avatar--border-radius-circle", 9999.0f));
        assertNull(theme.resolveHawkinsDimensionDp("border-radius-9999", 10000.0f));
        assertNull(theme.resolveHawkinsDimensionDp("button--border-radius", 0.0f));
        assertEquals(9999.0f, theme.resolveBorderRadiusDp(9999.0f), 0.0001f);

        // Border width keeps 0dp at 0dp and clamps positive widths to [0, 4]dp
        assertNull(theme.resolveHawkinsDimensionDp("border-width-0", 0.0f));
        assertEquals(0.0f, theme.resolveBorderWidthDp(0.0f), 0.0001f);
        assertEquals(Float.valueOf(2.5f), theme.resolveHawkinsDimensionDp("card--border-width", 1.0f));
        assertEquals(Float.valueOf(4.0f), theme.resolveHawkinsDimensionDp("tab-item--border-width-selected", 4.0f));

        // Spacing tokens scale while viewport-* and max-width tokens are strictly skipped
        Float spaceMedium = theme.resolveHawkinsDimensionDp("space-medium", 12.0f);
        assertNotNull(spaceMedium);
        assertEquals(14.4f, spaceMedium.floatValue(), 0.001f);
        Float dialogPadding = theme.resolveHawkinsDimensionDp("dialog--space-padding", 16.0f);
        assertNotNull(dialogPadding);
        assertEquals(19.2f, dialogPadding.floatValue(), 0.001f);
        assertNull(theme.resolveHawkinsDimensionDp("viewport-width-medium-min", 600.0f));
        assertNull(theme.resolveHawkinsDimensionDp("viewport-height-large-min", 900.0f));
        assertNull(theme.resolveHawkinsDimensionDp("sheet--max-width", 560.0f));
        assertNull(theme.resolveHawkinsDimensionDp("toast--max-width", 420.0f));

        // Android View pixel helpers preserve <= 0 and scale positive values
        assertEquals(0, theme.resolveViewCornerRadiusPx(0));
        assertEquals(24, theme.resolveViewCornerRadiusPx(12));
        assertEquals(0, theme.resolveViewStrokeWidthPx(0));
        assertEquals(5, theme.resolveViewStrokeWidthPx(2));

        // Direct Dp & Px dimension/spacing helpers
        assertEquals(0.0f, theme.resolveCornerRadiusDp(0.0f), 0.0001f);
        assertEquals(9999.0f, theme.resolveCornerRadiusDp(9999.0f), 0.0001f);
        assertEquals(24.0f, theme.resolveCornerRadiusDp(12.0f), 0.0001f);
        assertEquals(32.0f, theme.resolveCornerRadiusDp(20.0f), 0.0001f); // clamped at 32dp

        assertEquals(0.0f, theme.resolveBorderWidthDp(0.0f), 0.0001f);
        assertEquals(3.75f, theme.resolveBorderWidthDp(1.5f), 0.0001f);
        assertEquals(4.0f, theme.resolveBorderWidthDp(2.0f), 0.0001f); // clamped at 4dp
        assertEquals(0, theme.resolveBorderWidthPx(0));
        assertEquals(5, theme.resolveBorderWidthPx(2));

        assertEquals(0.0f, theme.resolveSpacingDp(0.0f), 0.0001f);
        assertEquals(0.5f, theme.resolveSpacingDp(0.5f), 0.0001f); // < 1dp untouched
        assertEquals(14.4f, theme.resolveSpacingDp(12.0f), 0.001f);
        assertEquals(64.0f, theme.resolveSpacingDp(64.0f), 0.0001f); // > 48dp window/bar inset untouched

        assertEquals(0, theme.resolveSpacingPx(0));
        assertEquals(-4, theme.resolveSpacingPx(-4));
        assertEquals(19, theme.resolveSpacingPx(16));
    }

    @Test
    public void typographyResolution_scalesFontClampsWeightAndParsesFontFamilies() {
        ScarletTheme theme = ScarletTheme.defaultTheme().toBuilder()
                .fontFamily(ScarletTheme.Typography.FontFamily.MONOSPACE)
                .fontScale(1.15f)
                .fontWeightOffset(200)
                .letterSpacingSp(0.6f)
                .build();

        assertEquals(ScarletTheme.Typography.FontFamily.MONOSPACE, theme.typography.fontFamily);
        assertEquals(18.4f, theme.resolveFontSizeSp(16.0f), 0.001f);
        assertEquals(0.0f, theme.resolveFontSizeSp(0.0f), 0.001f);
        assertEquals(600, theme.resolveFontWeight(400));
        assertEquals(900, theme.resolveFontWeight(800)); // clamped upper bound

        ScarletTheme lightWeight = theme.withFontWeightOffset(-200);
        assertEquals(100, lightWeight.resolveFontWeight(200)); // clamped lower bound
        assertEquals(0.6f, theme.typography.letterSpacingSp, 0.0001f);

        assertEquals(ScarletTheme.Typography.FontFamily.DEFAULT,
                ScarletTheme.Typography.FontFamily.fromCssValue("default"));
        assertEquals(ScarletTheme.Typography.FontFamily.SANS_SERIF,
                ScarletTheme.Typography.FontFamily.fromCssValue("Sans-Serif"));
        assertEquals(ScarletTheme.Typography.FontFamily.SERIF,
                ScarletTheme.Typography.FontFamily.fromCssValue("'serif'"));
        assertEquals(ScarletTheme.Typography.FontFamily.MONOSPACE,
                ScarletTheme.Typography.FontFamily.fromCssValue("\"monospace\""));
        assertEquals(ScarletTheme.Typography.FontFamily.CURSIVE,
                ScarletTheme.Typography.FontFamily.fromCssValue("cursive"));
        assertNull(ScarletTheme.Typography.FontFamily.fromCssValue("unknown-font"));
    }

    // -------------------------------------------------------------------------
    // Android Resource Color Resolution
    // -------------------------------------------------------------------------

    @Test
    public void resolveResourceColor_usesOnlyRuntimeDiscoveredResourceRoles() {
        ScarletTheme theme = ScarletTheme.findPresetById("cyan").theme;
        java.util.Map<Integer, String> discovered = new java.util.HashMap<>();
        discovered.put(0x7f060001, "accent");
        discovered.put(0x7f060002, "background");
        discovered.put(0x7f060003, "surface_low");

        assertEquals(Integer.valueOf(theme.colors.accent),
                theme.resolveResourceColor(0x7f060001, 0xFFE50914, true, discovered));
        assertEquals(Integer.valueOf(theme.colors.background),
                theme.resolveResourceColor(0x7f060002, 0xFF000000, true, discovered));
        assertEquals(Integer.valueOf(theme.colors.surfaceLow),
                theme.resolveResourceColor(0x7f060003, 0xFF161616, true, discovered));

        // Unmapped IDs and non-color resources are never guessed from historical resource IDs.
        assertNull(theme.resolveResourceColor(0x7f060004, 0xFFE50914, true, discovered));
        assertNull(theme.resolveResourceColor(0x7f080001, 0xFFE50914, true, discovered));
        assertNull(theme.resolveResourceColor(0x01060001, 0xFFE50914, true, discovered));
    }

    @Test
    public void resolveResourceColor_preservesAlphaAndSurfaceOpacityForDiscoveredRoles() {
        ScarletTheme theme = ScarletTheme.findPresetById("emerald").theme
                .withSurfaceOpacity(0.50f);
        java.util.Map<Integer, String> discovered = new java.util.HashMap<>();
        discovered.put(0x7f060010, "accent");
        discovered.put(0x7f060011, "surface");

        assertEquals(Integer.valueOf((0x66 << 24) | (theme.colors.accent & 0x00FFFFFF)),
                theme.resolveResourceColor(0x7f060010, 0x66E50914, true, discovered));
        assertEquals(Integer.valueOf((0x80 << 24) | (theme.colors.surface & 0x00FFFFFF)),
                theme.resolveResourceColor(0x7f060011, 0xFF221F1F, true, discovered));
        assertNull(theme.resolveResourceColor(0x7f060010, 0x00E50914, true, discovered));

        assertTrue(ScarletTheme.isNetflixBrandRedRgb(0xFFE50914));
        assertTrue(ScarletTheme.isNetflixBrandRedRgb(0x80E52115));
        assertTrue(ScarletTheme.isNetflixBrandRedRgb(0xFFF6121D));
        assertFalse(ScarletTheme.isNetflixBrandRedRgb(0xFF000000));
        assertFalse(ScarletTheme.isNetflixBrandRedRgb(0xFF123456));
    }

    @Test
    public void resolveThemeResourceColor_usesApkResourceIndexForObfuscatedNumericNamesAndGuardsBlack() {
        ScarletTheme theme = ScarletTheme.findPresetById("catppuccin-latte").theme
                .withSurfaceOpacity(0.50f);

        java.util.Map<Integer, String> discovered = new java.util.HashMap<>();
        discovered.put(0x7f060033, "background_black");
        discovered.put(0x7f0609a2, "background_black");
        discovered.put(0x7f06003e, "accent");
        discovered.put(0x7f0600d4, "text_primary");
        discovered.put(0x7f0600d0, "text_secondary");
        discovered.put(0x7f060a03, "surface_high");
        discovered.put(0x7f060a09, "border");

        // Obfuscated numeric entry names (Netflix 9.96.1 resources.arsc) fail without ApkResourceIndex
        assertNull(NetflixThemeEngine.resolveThemeResourceColor(
                theme, null, 0x7f06003e, "2131099648", 0xFFE50914, true));
        assertNull(NetflixThemeEngine.resolveThemeResourceColor(
                theme, null, 0x7f060033, "2131099699", 0xFF000000, true));

        // With ApkResourceIndex roles, numeric resource names resolve accurately across all roles
        assertEquals(
                Integer.valueOf(theme.colors.accent),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f06003e, "2131099648", 0xFFE50914, true)
        );
        assertEquals(
                Integer.valueOf(theme.colors.textPrimary),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f0600d4, "2131099860", 0xFFE6E6E6, true)
        );
        assertEquals(
                Integer.valueOf(theme.colors.textSecondary),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f0600d0, "2131099856", 0xFF8C8C8C, true)
        );
        // 0x38 * 0.50 = 28 = 0x1C (surface_high applies surfaceOpacity)
        assertEquals(
                Integer.valueOf((0x1C << 24) | (theme.colors.surfaceHigh & 0x00FFFFFF)),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f060a03, "2131102211", 0x38ABABAB, true)
        );
        // Border preserves alpha without surfaceOpacity modulation
        assertEquals(
                Integer.valueOf((0x2F << 24) | (theme.colors.border & 0x00FFFFFF)),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f060a09, "2131102217", 0x2FFFFFFF, true)
        );

        // background_black (#FF000000 Details root & #E7000000 Season modal):
        // remapped when allowBlackSurface=true (Details), untouched (null) when false (PlayerActivity)
        assertEquals(
                Integer.valueOf(theme.colors.background),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f060033, "2131099699", 0xFF000000, true)
        );
        assertEquals(
                Integer.valueOf((0xE7 << 24) | (theme.colors.background & 0x00FFFFFF)),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f0609a2, "2131102114", 0xE7000000, true)
        );
        assertNull(NetflixThemeEngine.resolveThemeResourceColor(
                theme, discovered, 0x7f060033, "2131099699", 0xFF000000, false));
        assertNull(NetflixThemeEngine.resolveThemeResourceColor(
                theme, discovered, 0x7f0609a2, "2131102114", 0xE7000000, false));

        // Non-obfuscated entry-name heuristic still works as fallback when ID is absent from map
        assertEquals(
                Integer.valueOf(theme.colors.background),
                NetflixThemeEngine.resolveThemeResourceColor(
                        theme, discovered, 0x7f060fff, "background_black", 0xFF000000, true)
        );
        assertNull(NetflixThemeEngine.resolveThemeResourceColor(
                theme, discovered, 0x7f060fff, "background_black", 0xFF000000, false));
    }

    // -------------------------------------------------------------------------
    // NetflixThemeEngine Pure-Java Policy Helpers (no reflection on engine!)
    // -------------------------------------------------------------------------

    @Test
    public void themeEngineHelpers_cslCornerAndGradientPoliciesBehaveSafely() {
        // shouldRemapColorStateList: single-state 0x7f06xxxx only
        assertTrue(NetflixThemeEngine.shouldRemapColorStateList(0x7f06003e, false));
        assertFalse(NetflixThemeEngine.shouldRemapColorStateList(0x7f06003e, true));
        assertFalse(NetflixThemeEngine.shouldRemapColorStateList(0x0106000b, false));
        assertFalse(NetflixThemeEngine.shouldRemapColorStateList(0x7f08003e, false));

        // resolveComposeCornerPx: proportional scaling with 0dp / 9999dp / 32dp guards
        ScarletTheme scaledTheme = ScarletTheme.defaultTheme().withCornerRadiusScale(2.0f);
        ScarletTheme defaultTheme = ScarletTheme.defaultTheme();
        assertEquals(72.0f, NetflixThemeEngine.resolveComposeCornerPx(36.0f, 12.0f, scaledTheme), 0.001f);
        // 24dp * 2.0 = 48dp -> clamped to 32dp -> 72px * (32 / 24) = 96px
        assertEquals(96.0f, NetflixThemeEngine.resolveComposeCornerPx(72.0f, 24.0f, scaledTheme), 0.001f);
        assertEquals(0.0f, NetflixThemeEngine.resolveComposeCornerPx(0.0f, 0.0f, scaledTheme), 0.001f);
        assertEquals(29997.0f, NetflixThemeEngine.resolveComposeCornerPx(29997.0f, 9999.0f, scaledTheme), 0.001f);
        assertEquals(36.0f, NetflixThemeEngine.resolveComposeCornerPx(36.0f, 12.0f, defaultTheme), 0.001f);
        assertEquals(36.0f, NetflixThemeEngine.resolveComposeCornerPx(36.0f, 12.0f, null), 0.001f);

        // shouldScaleGradientCornerPx: positive finite radii strictly below 999px pill guard
        assertTrue(NetflixThemeEngine.shouldScaleGradientCornerPx(12.0f));
        assertTrue(NetflixThemeEngine.shouldScaleGradientCornerPx(998.5f));
        assertFalse(NetflixThemeEngine.shouldScaleGradientCornerPx(0.0f));
        assertFalse(NetflixThemeEngine.shouldScaleGradientCornerPx(-4.0f));
        assertFalse(NetflixThemeEngine.shouldScaleGradientCornerPx(999.0f));
        assertFalse(NetflixThemeEngine.shouldScaleGradientCornerPx(1200.0f));
        assertFalse(NetflixThemeEngine.shouldScaleGradientCornerPx(Float.NaN));
        assertFalse(NetflixThemeEngine.shouldScaleGradientCornerPx(Float.POSITIVE_INFINITY));
    }

    // -------------------------------------------------------------------------
    // Video Letterboxing Protection (#FF000000 lock under Light & Dark Themes)
    // -------------------------------------------------------------------------

    @Test
    public void videoLetterboxing_locksPlayerActivitiesToBlackWhileControlsStayThemeable() {
        // Player & LightBox activities are classified as fullscreen video players
        String playerActivity = "com.netflix.mediaclient.ui.player.PlayerActivity";
        String nonMemberPlayer = "com.netflix.mediaclient.ui.player.NonMemberPlayerActivity";
        String lightBox = "com.netflix.mediaclient.ui.games.impl.lightbox.LightBoxActivity";
        String homeActivity = "com.netflix.mediaclient.ui.home.HomeActivity";

        assertTrue(NetflixThemeEngine.isVideoPlayerClassName(playerActivity));
        assertTrue(NetflixThemeEngine.isVideoPlayerClassName(nonMemberPlayer));
        assertTrue(NetflixThemeEngine.isVideoPlayerClassName(lightBox));
        assertFalse(NetflixThemeEngine.isVideoPlayerClassName(homeActivity));
        assertFalse(NetflixThemeEngine.isVideoPlayerClassName(null));
        assertFalse(NetflixThemeEngine.isVideoPlayerClassName(""));

        ScarletTheme latte = ScarletTheme.findPresetById("catppuccin-latte").theme; // #EFF1F5 light bg
        ScarletTheme amethyst = ScarletTheme.findPresetById("amethyst").theme;     // #09070F dark bg

        for (ScarletTheme theme : new ScarletTheme[]{latte, amethyst}) {
            // Player window background is strictly #FF000000 even under light Catppuccin Latte
            assertEquals(0xFF000000, NetflixThemeEngine.resolveWindowBackgroundColor(playerActivity, theme));
            assertEquals(0xFF000000, NetflixThemeEngine.resolveWindowBackgroundColor(nonMemberPlayer, theme));
            assertEquals(0xFF000000, NetflixThemeEngine.resolveWindowBackgroundColor(lightBox, theme));

            // Non-player HomeActivity still receives the theme's background color
            assertEquals(theme.colors.background,
                    NetflixThemeEngine.resolveWindowBackgroundColor(homeActivity, theme));

            // Resource IDs are not persisted across APK updates; unknown IDs fail open to
            // the requested theme color rather than applying a stale build-specific mapping.
            assertEquals(theme.colors.background,
                    NetflixThemeEngine.resolvePlayerRootBackgroundColor(
                            0x7f0b00a8, playerActivity, theme.colors.background));
            assertEquals(theme.colors.background,
                    NetflixThemeEngine.resolvePlayerRootBackgroundColor(
                            0x7f0b0001, playerActivity, theme.colors.background));

            // Player scrubber, controls, and sheets remain fully themeable!
            assertEquals(Integer.valueOf(theme.colors.scrubber),
                    theme.resolveHawkinsToken("progress--surface-track", 0xFFE50914));
            assertEquals(Integer.valueOf(theme.colors.scrubber),
                    theme.resolveHawkinsToken("progress--surface-knob", 0xFFE50914));
            assertEquals(Integer.valueOf(theme.colors.textPrimary),
                    theme.resolveHawkinsToken("foreground", 0xFFFFFFFF));
            assertEquals(Integer.valueOf(theme.colors.textSecondary),
                    theme.resolveHawkinsToken("foreground-subtle", 0xFFFFFFFF));
            assertEquals(Integer.valueOf(theme.colors.surface),
                    theme.resolveHawkinsToken("sheet--surface", 0xFF232323));
            assertEquals(Integer.valueOf(theme.colors.surfaceLow),
                    theme.resolveHawkinsToken("dialog--surface", 0xFF161616));
            assertEquals(Integer.valueOf(theme.colors.accent),
                    theme.resolveHawkinsToken("foreground-product-brand", 0xFFE50914));
        }
    }

    @Test
    public void splashAndLaunchActivities_stayPureBlackWhileHomeToolbarBackgroundThemes() {
        String[] launchActivities = new String[]{
                "com.netflix.mediaclient.ui.launch.LaunchActivity",
                "com.netflix.mediaclient.ui.launch.UIWebViewActivity",
                "com.netflix.mediaclient.ui.launch.UIWebViewTabletActivity",
                "com.netflix.mediaclient.ui.launch.NetflixComLaunchActivity"
        };
        String homeActivity = "o.mSD";
        String legacyHomeActivity = "com.netflix.mediaclient.ui.home.HomeActivity";

        for (String launchClass : launchActivities) {
            assertTrue("Expected splash/launch match for " + launchClass,
                    NetflixThemeEngine.isSplashOrLaunchClassName(launchClass));
        }
        assertFalse(NetflixThemeEngine.isSplashOrLaunchClassName(homeActivity));
        assertFalse(NetflixThemeEngine.isSplashOrLaunchClassName(legacyHomeActivity));
        assertFalse(NetflixThemeEngine.isSplashOrLaunchClassName(null));
        assertFalse(NetflixThemeEngine.isSplashOrLaunchClassName(""));

        ScarletTheme latte = ScarletTheme.findPresetById("catppuccin-latte").theme;
        ScarletTheme mocha = ScarletTheme.findPresetById("catppuccin-mocha").theme;
        java.util.Map<Integer, String> discovered = java.util.Collections.singletonMap(
                0x7f060033, "background_black");

        for (ScarletTheme theme : new ScarletTheme[]{latte, mocha}) {
            for (String launchClass : launchActivities) {
                assertEquals(0xFF000000,
                        NetflixThemeEngine.resolveWindowBackgroundColor(launchClass, theme));
            }
            assertEquals(theme.colors.background,
                    NetflixThemeEngine.resolveWindowBackgroundColor(homeActivity, theme));
            assertEquals(theme.colors.background,
                    NetflixThemeEngine.resolveWindowBackgroundColor(legacyHomeActivity, theme));

            // Home toolbarBackground (0x7f060033 -> background_black) remaps when
            // allowBlackSurface=true (HomeActivity) and stays null when false (Launch/Player)
            assertEquals(
                    Integer.valueOf(theme.colors.background),
                    NetflixThemeEngine.resolveThemeResourceColor(
                            theme, discovered, 0x7f060033, "2131099699", 0xFF000000, true)
            );
            assertNull(NetflixThemeEngine.resolveThemeResourceColor(
                    theme, discovered, 0x7f060033, "2131099699", 0xFF000000, false));
        }
    }

    // -------------------------------------------------------------------------
    // Preview HUD Intent Contract
    // -------------------------------------------------------------------------

    @Test
    public void previewHudIntentContract_constantsAreNonEmptyAndDistinct() {
        assertEquals("dev.projectscarlet.action.PREVIEW_APPLY", ScarletConfig.ACTION_PREVIEW_APPLY);
        assertEquals("dev.projectscarlet.action.PREVIEW_DISCARD", ScarletConfig.ACTION_PREVIEW_DISCARD);
        assertEquals("dev.projectscarlet.action.PREVIEW_EDIT", ScarletConfig.ACTION_PREVIEW_EDIT);
        assertEquals("dev.projectscarlet.extra.PREVIEW_ACTION", ScarletConfig.EXTRA_PREVIEW_ACTION);
        assertEquals("dev.projectscarlet.extra.PREVIEW_TOKEN", ScarletConfig.EXTRA_PREVIEW_TOKEN);
        assertEquals("dev.projectscarlet.extra.PREVIEW_DRAFT_CSS", ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS);
    }

    // -------------------------------------------------------------------------
    // R8 Full-Mode Hawkins Reflection Derivation (Netflix 9.94.0+)
    // -------------------------------------------------------------------------

    private abstract static class SyntheticObfTokenBase {
        private final String slug;

        SyntheticObfTokenBase(String slug) {
            this.slug = slug;
        }

        public final String a() {
            return slug;
        }
    }

    private static final class SyntheticObfColorToken extends SyntheticObfTokenBase {
        SyntheticObfColorToken(String slug) {
            super(slug);
        }
    }

    private abstract static class SyntheticInlinedTokenBase {
        final String f;

        SyntheticInlinedTokenBase(String slug) {
            this.f = slug;
        }
    }

    private static final class SyntheticInlinedColorToken extends SyntheticInlinedTokenBase {
        SyntheticInlinedColorToken(String slug) {
            super(slug);
        }
    }

    private static final class SyntheticAmbiguousToken {
        public String debugSummary() {
            return "TokenColor(id=42, desc=primary brand color)";
        }

        public String x() {
            return "progress--surface-track";
        }
    }

    private enum SyntheticObfAppearance {
        Dark,
        Light
    }

    private interface SyntheticObfComposer {
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfViewResolver {
        public static int d(SyntheticObfColorToken token) {
            return 0xFFE50914;
        }

        public static int b(SyntheticObfColorToken token, SyntheticObfAppearance app, int flags) {
            return 0xFFE50914;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfComposeResolver {
        public static long b(SyntheticObfColorToken token, SyntheticObfComposer composer) {
            return 0xFFE5091400000000L;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfFontFamily {
        static final SyntheticObfFontFamily z1 = new SyntheticObfFontFamily("FontFamily.Default");
        static final SyntheticObfFontFamily z2 = new SyntheticObfFontFamily("FontFamily.SansSerif");
        static final SyntheticObfFontFamily z3 = new SyntheticObfFontFamily("FontFamily.Serif");
        static final SyntheticObfFontFamily z4 = new SyntheticObfFontFamily("FontFamily.Monospace");
        static final SyntheticObfFontFamily z5 = new SyntheticObfFontFamily("FontFamily.Cursive");

        private final String label;

        SyntheticObfFontFamily(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    @Test
    public void r8FullModeHawkinsDerivation_resolvesObfuscatedTypesTokensAndFonts() throws Exception {
        // Derive Token$Color, Appearance, and Composer purely from obfuscated resolver methods
        Method viewDark = NetflixThemeEngine.findViewColorDarkResolver(
                SyntheticObfViewResolver.class, "d");
        Class<?> derivedColorToken = viewDark.getParameterTypes()[0];
        assertEquals(SyntheticObfColorToken.class, derivedColorToken);

        Method viewAppearance = NetflixThemeEngine.findViewColorAppearanceResolver(
                SyntheticObfViewResolver.class, "b", derivedColorToken);
        Class<?> derivedAppearance = viewAppearance.getParameterTypes()[1];
        assertEquals(SyntheticObfAppearance.class, derivedAppearance);
        assertEquals(
                SyntheticObfAppearance.Light,
                NetflixThemeEngine.resolveLightAppearance(derivedAppearance)
        );

        Method composeColor = NetflixThemeEngine.findComposeColorResolver(
                SyntheticObfComposeResolver.class, "b", derivedColorToken);
        assertEquals(SyntheticObfComposer.class, composeColor.getParameterTypes()[1]);

        // R8-renamed getter (a() on superclass instead of d())
        NetflixThemeEngine.TokenNameAccessor renamedAccessor =
                NetflixThemeEngine.resolveTokenNameAccessor(SyntheticObfColorToken.class);
        assertNotNull(renamedAccessor);
        assertEquals("background", renamedAccessor.read(new SyntheticObfColorToken("background")));

        // R8-inlined getter (no 0-arg String method, direct String field on superclass)
        NetflixThemeEngine.TokenNameAccessor inlinedAccessor =
                NetflixThemeEngine.resolveTokenNameAccessor(SyntheticInlinedColorToken.class);
        assertNotNull(inlinedAccessor);
        assertEquals(
                "foreground-subtle",
                inlinedAccessor.read(new SyntheticInlinedColorToken("foreground-subtle"))
        );

        // Multi-method disambiguation via Hawkins token slug heuristic
        NetflixThemeEngine.TokenNameAccessor ambiguousAccessor =
                NetflixThemeEngine.resolveTokenNameAccessor(SyntheticAmbiguousToken.class);
        assertNotNull(ambiguousAccessor);
        assertEquals(
                "progress--surface-track",
                ambiguousAccessor.read(new SyntheticAmbiguousToken())
        );

        // Scrambled static FontFamily fields resolved by toString()
        Object[] families = NetflixThemeEngine.resolveComposeFontFamilies(
                SyntheticObfFontFamily.class);
        assertEquals(SyntheticObfFontFamily.z1, families[0]);
        assertEquals(SyntheticObfFontFamily.z2, families[1]);
        assertEquals(SyntheticObfFontFamily.z3, families[2]);
        assertEquals(SyntheticObfFontFamily.z4, families[3]);
        assertEquals(SyntheticObfFontFamily.z5, families[4]);
    }
}
