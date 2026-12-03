package dev.projectscarlet.theme;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java CSS custom-property parser and formatter for {@link ScarletTheme}.
 *
 * <p>Supports all four theme schema categories (Colours, Shapes, Layout, Typography),
 * strips {@code /* ... *\/} comments, accepts {@code :root { ... }} or bare declarations,
 * supports {@code #RGB}, {@code #RRGGBB}, {@code #AARRGGBB}, {@code rgb(r, g, b)}, and
 * {@code rgba(r, g, b, a)}, derives omitted secondary tokens automatically, and clamps
 * out-of-range numeric properties with non-fatal warnings.
 */
public final class ScarletThemeCss {
    // Colours (12)
    public static final String TOKEN_ACCENT = "--accent";
    public static final String TOKEN_ACCENT_PRESSED = "--accent-pressed";
    public static final String TOKEN_ON_ACCENT = "--on-accent";
    public static final String TOKEN_SCRUBBER = "--scrubber";
    public static final String TOKEN_BACKGROUND = "--background";
    public static final String TOKEN_SURFACE_LOW = "--surface-low";
    public static final String TOKEN_SURFACE = "--surface";
    public static final String TOKEN_SURFACE_HIGH = "--surface-high";
    public static final String TOKEN_NAV_BAR = "--nav-bar";
    public static final String TOKEN_BORDER = "--border";
    public static final String TOKEN_TEXT_PRIMARY = "--text-primary";
    public static final String TOKEN_TEXT_SECONDARY = "--text-secondary";

    // Shapes & Components (3)
    public static final String TOKEN_CORNER_RADIUS_SCALE = "--corner-radius-scale";
    public static final String TOKEN_BORDER_WIDTH_SCALE = "--border-width-scale";
    public static final String TOKEN_SURFACE_OPACITY = "--surface-opacity";

    // Layout & Spacing (1)
    public static final String TOKEN_SPACING_SCALE = "--spacing-scale";

    // Typography (4)
    public static final String TOKEN_FONT_FAMILY = "--font-family";
    public static final String TOKEN_FONT_SCALE = "--font-scale";
    public static final String TOKEN_FONT_WEIGHT_OFFSET = "--font-weight-offset";
    public static final String TOKEN_LETTER_SPACING = "--letter-spacing";

    public static final List<String> COLOR_TOKEN_NAMES = Collections.unmodifiableList(Arrays.asList(
            TOKEN_ACCENT,
            TOKEN_ACCENT_PRESSED,
            TOKEN_ON_ACCENT,
            TOKEN_SCRUBBER,
            TOKEN_BACKGROUND,
            TOKEN_SURFACE_LOW,
            TOKEN_SURFACE,
            TOKEN_SURFACE_HIGH,
            TOKEN_NAV_BAR,
            TOKEN_BORDER,
            TOKEN_TEXT_PRIMARY,
            TOKEN_TEXT_SECONDARY
    ));

    public static final List<String> SHAPE_TOKEN_NAMES = Collections.unmodifiableList(Arrays.asList(
            TOKEN_CORNER_RADIUS_SCALE,
            TOKEN_BORDER_WIDTH_SCALE,
            TOKEN_SURFACE_OPACITY
    ));

    public static final List<String> LAYOUT_TOKEN_NAMES = Collections.unmodifiableList(
            Collections.singletonList(TOKEN_SPACING_SCALE)
    );

    public static final List<String> TYPOGRAPHY_TOKEN_NAMES = Collections.unmodifiableList(Arrays.asList(
            TOKEN_FONT_FAMILY,
            TOKEN_FONT_SCALE,
            TOKEN_FONT_WEIGHT_OFFSET,
            TOKEN_LETTER_SPACING
    ));

    public static final List<String> ALL_TOKEN_NAMES = Collections.unmodifiableList(Arrays.asList(
            TOKEN_ACCENT,
            TOKEN_ACCENT_PRESSED,
            TOKEN_ON_ACCENT,
            TOKEN_SCRUBBER,
            TOKEN_BACKGROUND,
            TOKEN_SURFACE_LOW,
            TOKEN_SURFACE,
            TOKEN_SURFACE_HIGH,
            TOKEN_NAV_BAR,
            TOKEN_BORDER,
            TOKEN_TEXT_PRIMARY,
            TOKEN_TEXT_SECONDARY,
            TOKEN_CORNER_RADIUS_SCALE,
            TOKEN_BORDER_WIDTH_SCALE,
            TOKEN_SURFACE_OPACITY,
            TOKEN_SPACING_SCALE,
            TOKEN_FONT_FAMILY,
            TOKEN_FONT_SCALE,
            TOKEN_FONT_WEIGHT_OFFSET,
            TOKEN_LETTER_SPACING
    ));

    private static final Set<String> COLOR_TOKENS = Collections.unmodifiableSet(
            new HashSet<>(COLOR_TOKEN_NAMES)
    );
    private static final Set<String> KNOWN_TOKENS = Collections.unmodifiableSet(
            new HashSet<>(ALL_TOKEN_NAMES)
    );

    private static final Pattern RGB_PATTERN = Pattern.compile(
            "^rgb\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*\\)$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern RGBA_PATTERN = Pattern.compile(
            "^rgba\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*([0-9]*\\.?[0-9]+%?)\\s*\\)$",
            Pattern.CASE_INSENSITIVE
    );

    private ScarletThemeCss() {
        throw new AssertionError("No instances");
    }

    public static ParseResult parse(String css) {
        if (css == null || css.trim().isEmpty()) {
            return new ParseResult(
                    ScarletTheme.defaultTheme(),
                    0,
                    Collections.emptyList(),
                    Collections.emptyList()
            );
        }

        List<String> warnings = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        String stripped = stripComments(css, errors);

        List<String> declarations = extractDeclarations(stripped, errors);
        Map<String, Integer> parsedColors = new HashMap<>();
        Set<String> matchedKeys = new HashSet<>();

        float cornerRadiusScale = ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE;
        float borderWidthScale = ScarletTheme.Shapes.DEFAULT_BORDER_WIDTH_SCALE;
        float surfaceOpacity = ScarletTheme.Shapes.DEFAULT_SURFACE_OPACITY;
        float spacingScale = ScarletTheme.Layout.DEFAULT_SPACING_SCALE;
        ScarletTheme.Typography.FontFamily fontFamily = ScarletTheme.Typography.FontFamily.DEFAULT;
        float fontScale = ScarletTheme.Typography.DEFAULT_FONT_SCALE;
        int fontWeightOffset = ScarletTheme.Typography.DEFAULT_FONT_WEIGHT_OFFSET;
        float letterSpacingSp = ScarletTheme.Typography.DEFAULT_LETTER_SPACING_SP;

        for (String rawDecl : declarations) {
            String decl = rawDecl.trim();
            if (decl.isEmpty()) {
                continue;
            }
            int colon = decl.indexOf(':');
            if (colon <= 0) {
                errors.add("Malformed declaration: " + decl);
                continue;
            }
            String name = decl.substring(0, colon).trim().toLowerCase(Locale.US);
            String value = decl.substring(colon + 1).trim();
            if (value.isEmpty()) {
                errors.add("Missing value for " + name);
                continue;
            }
            if (!name.startsWith("--")) {
                warnings.add("Ignored non-token property: " + name);
                continue;
            }
            if (!KNOWN_TOKENS.contains(name)) {
                warnings.add("Unknown theme token: " + name);
                continue;
            }

            if (COLOR_TOKENS.contains(name)) {
                Integer color = parseColor(value);
                if (color == null) {
                    errors.add("Invalid color for " + name + ": " + value);
                    continue;
                }
                parsedColors.put(name, color);
                matchedKeys.add(name);
                continue;
            }

            switch (name) {
                case TOKEN_CORNER_RADIUS_SCALE: {
                    Float parsed = parseScaleNumber(value, true);
                    if (parsed == null) {
                        errors.add("Invalid number for " + name + ": " + value);
                    } else {
                        cornerRadiusScale = clampWithWarning(
                                name,
                                parsed,
                                ScarletTheme.Shapes.MIN_CORNER_RADIUS_SCALE,
                                ScarletTheme.Shapes.MAX_CORNER_RADIUS_SCALE,
                                warnings
                        );
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_BORDER_WIDTH_SCALE: {
                    Float parsed = parseScaleNumber(value, true);
                    if (parsed == null) {
                        errors.add("Invalid number for " + name + ": " + value);
                    } else {
                        borderWidthScale = clampWithWarning(
                                name,
                                parsed,
                                ScarletTheme.Shapes.MIN_BORDER_WIDTH_SCALE,
                                ScarletTheme.Shapes.MAX_BORDER_WIDTH_SCALE,
                                warnings
                        );
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_SURFACE_OPACITY: {
                    Float parsed = parseScaleNumber(value, true);
                    if (parsed == null) {
                        errors.add("Invalid opacity for " + name + ": " + value);
                    } else {
                        surfaceOpacity = clampWithWarning(
                                name,
                                parsed,
                                ScarletTheme.Shapes.MIN_SURFACE_OPACITY,
                                ScarletTheme.Shapes.MAX_SURFACE_OPACITY,
                                warnings
                        );
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_SPACING_SCALE: {
                    Float parsed = parseScaleNumber(value, true);
                    if (parsed == null) {
                        errors.add("Invalid spacing scale for " + name + ": " + value);
                    } else {
                        spacingScale = clampWithWarning(
                                name,
                                parsed,
                                ScarletTheme.Layout.MIN_SPACING_SCALE,
                                ScarletTheme.Layout.MAX_SPACING_SCALE,
                                warnings
                        );
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_FONT_FAMILY: {
                    ScarletTheme.Typography.FontFamily family =
                            ScarletTheme.Typography.FontFamily.fromCssValue(value);
                    if (family == null) {
                        errors.add("Invalid font family for " + name + ": " + value);
                    } else {
                        fontFamily = family;
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_FONT_SCALE: {
                    Float parsed = parseScaleNumber(value, true);
                    if (parsed == null) {
                        errors.add("Invalid font scale for " + name + ": " + value);
                    } else {
                        fontScale = clampWithWarning(
                                name,
                                parsed,
                                ScarletTheme.Typography.MIN_FONT_SCALE,
                                ScarletTheme.Typography.MAX_FONT_SCALE,
                                warnings
                        );
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_FONT_WEIGHT_OFFSET: {
                    Integer parsed = parseSignedInt(value);
                    if (parsed == null) {
                        errors.add("Invalid font weight offset for " + name + ": " + value);
                    } else {
                        int clamped = ScarletTheme.clampInt(
                                parsed,
                                ScarletTheme.Typography.MIN_FONT_WEIGHT_OFFSET,
                                ScarletTheme.Typography.MAX_FONT_WEIGHT_OFFSET
                        );
                        if (clamped != parsed) {
                            warnings.add("Clamped " + name + " from " + parsed + " to " + clamped);
                        }
                        fontWeightOffset = clamped;
                        matchedKeys.add(name);
                    }
                    break;
                }
                case TOKEN_LETTER_SPACING: {
                    Float parsed = parseSpValue(value);
                    if (parsed == null) {
                        errors.add("Invalid letter spacing for " + name + ": " + value);
                    } else {
                        letterSpacingSp = clampWithWarning(
                                name,
                                parsed,
                                ScarletTheme.Typography.MIN_LETTER_SPACING_SP,
                                ScarletTheme.Typography.MAX_LETTER_SPACING_SP,
                                warnings
                        );
                        matchedKeys.add(name);
                    }
                    break;
                }
                default:
                    warnings.add("Unknown theme token: " + name);
                    break;
            }
        }

        ScarletTheme.Colors colors = buildColorsWithDerivations(parsedColors);
        ScarletTheme.Shapes shapes = new ScarletTheme.Shapes(
                cornerRadiusScale,
                borderWidthScale,
                surfaceOpacity
        );
        ScarletTheme.Layout layout = new ScarletTheme.Layout(spacingScale);
        ScarletTheme.Typography typography = new ScarletTheme.Typography(
                fontFamily,
                fontScale,
                fontWeightOffset,
                letterSpacingSp
        );

        ScarletTheme theme = new ScarletTheme(colors, shapes, layout, typography);
        return new ParseResult(theme, matchedKeys.size(), warnings, errors);
    }

    public static String format(ScarletTheme theme) {
        ScarletTheme t = theme != null ? theme : ScarletTheme.defaultTheme();
        StringBuilder sb = new StringBuilder(640);
        sb.append(":root {\n");
        sb.append("  /* Colours */\n");
        appendColorToken(sb, TOKEN_ACCENT, t.colors.accent);
        appendColorToken(sb, TOKEN_ACCENT_PRESSED, t.colors.accentPressed);
        appendColorToken(sb, TOKEN_ON_ACCENT, t.colors.onAccent);
        appendColorToken(sb, TOKEN_SCRUBBER, t.colors.scrubber);
        appendColorToken(sb, TOKEN_BACKGROUND, t.colors.background);
        appendColorToken(sb, TOKEN_SURFACE_LOW, t.colors.surfaceLow);
        appendColorToken(sb, TOKEN_SURFACE, t.colors.surface);
        appendColorToken(sb, TOKEN_SURFACE_HIGH, t.colors.surfaceHigh);
        appendColorToken(sb, TOKEN_NAV_BAR, t.colors.navBar);
        appendColorToken(sb, TOKEN_BORDER, t.colors.border);
        appendColorToken(sb, TOKEN_TEXT_PRIMARY, t.colors.textPrimary);
        appendColorToken(sb, TOKEN_TEXT_SECONDARY, t.colors.textSecondary);

        sb.append("\n  /* Shapes & Components */\n");
        appendFloatToken(sb, TOKEN_CORNER_RADIUS_SCALE, t.shapes.cornerRadiusScale, "");
        appendFloatToken(sb, TOKEN_BORDER_WIDTH_SCALE, t.shapes.borderWidthScale, "");
        appendFloatToken(sb, TOKEN_SURFACE_OPACITY, t.shapes.surfaceOpacity, "");

        sb.append("\n  /* Layout & Spacing */\n");
        appendFloatToken(sb, TOKEN_SPACING_SCALE, t.layout.spacingScale, "");

        sb.append("\n  /* Typography */\n");
        sb.append("  ").append(TOKEN_FONT_FAMILY).append(": ")
                .append(t.typography.fontFamily.cssValue).append(";\n");
        appendFloatToken(sb, TOKEN_FONT_SCALE, t.typography.fontScale, "");
        sb.append("  ").append(TOKEN_FONT_WEIGHT_OFFSET).append(": ")
                .append(t.typography.fontWeightOffset).append(";\n");
        appendFloatToken(sb, TOKEN_LETTER_SPACING, t.typography.letterSpacingSp, "sp");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Parses a CSS color string ({@code #RGB}, {@code #RRGGBB}, {@code #AARRGGBB},
     * {@code rgb(r, g, b)}, or {@code rgba(r, g, b, a)}) into a 32-bit ARGB int,
     * or returns {@code null} if malformed.
     */
    public static Integer parseColor(String rawValue) {
        if (rawValue == null) {
            return null;
        }
        String value = rawValue.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.charAt(0) == '#') {
            return parseHexColor(value.substring(1));
        }

        Matcher rgbMatcher = RGB_PATTERN.matcher(value);
        if (rgbMatcher.matches()) {
            Integer r = parseByte(rgbMatcher.group(1));
            Integer g = parseByte(rgbMatcher.group(2));
            Integer b = parseByte(rgbMatcher.group(3));
            if (r == null || g == null || b == null) {
                return null;
            }
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        Matcher rgbaMatcher = RGBA_PATTERN.matcher(value);
        if (rgbaMatcher.matches()) {
            Integer r = parseByte(rgbaMatcher.group(1));
            Integer g = parseByte(rgbaMatcher.group(2));
            Integer b = parseByte(rgbaMatcher.group(3));
            Integer a = parseAlpha(rgbaMatcher.group(4));
            if (r == null || g == null || b == null || a == null) {
                return null;
            }
            return (a << 24) | (r << 16) | (g << 8) | b;
        }

        return null;
    }

    private static ScarletTheme.Colors buildColorsWithDerivations(Map<String, Integer> parsed) {
        ScarletTheme.Colors base = ScarletTheme.defaultTheme().colors;

        boolean hasAccent = parsed.containsKey(TOKEN_ACCENT);
        int accent = hasAccent ? parsed.get(TOKEN_ACCENT) : base.accent;
        int accentPressed = parsed.containsKey(TOKEN_ACCENT_PRESSED)
                ? parsed.get(TOKEN_ACCENT_PRESSED)
                : (hasAccent ? ScarletTheme.darken(accent, 0.72f) : base.accentPressed);
        int onAccent = parsed.containsKey(TOKEN_ON_ACCENT)
                ? parsed.get(TOKEN_ON_ACCENT)
                : (hasAccent ? ScarletTheme.bestOnColor(accent) : base.onAccent);
        int scrubber = parsed.containsKey(TOKEN_SCRUBBER)
                ? parsed.get(TOKEN_SCRUBBER)
                : (hasAccent ? accent : base.scrubber);

        boolean hasBackground = parsed.containsKey(TOKEN_BACKGROUND);
        int background = hasBackground ? parsed.get(TOKEN_BACKGROUND) : base.background;
        int surfaceLow = parsed.containsKey(TOKEN_SURFACE_LOW)
                ? parsed.get(TOKEN_SURFACE_LOW)
                : (hasBackground ? ScarletTheme.lighten(background, 0.08f) : base.surfaceLow);
        int surface = parsed.containsKey(TOKEN_SURFACE)
                ? parsed.get(TOKEN_SURFACE)
                : (hasBackground ? ScarletTheme.lighten(background, 0.14f) : base.surface);
        int surfaceHigh = parsed.containsKey(TOKEN_SURFACE_HIGH)
                ? parsed.get(TOKEN_SURFACE_HIGH)
                : (hasBackground ? ScarletTheme.lighten(background, 0.20f) : base.surfaceHigh);
        int navBar = parsed.containsKey(TOKEN_NAV_BAR)
                ? parsed.get(TOKEN_NAV_BAR)
                : (hasBackground ? ScarletTheme.lighten(background, 0.05f) : base.navBar);

        int textPrimary = parsed.containsKey(TOKEN_TEXT_PRIMARY)
                ? parsed.get(TOKEN_TEXT_PRIMARY)
                : base.textPrimary;
        int textSecondary = parsed.containsKey(TOKEN_TEXT_SECONDARY)
                ? parsed.get(TOKEN_TEXT_SECONDARY)
                : base.textSecondary;

        boolean canDeriveBorder = hasBackground
                || parsed.containsKey(TOKEN_SURFACE_HIGH)
                || parsed.containsKey(TOKEN_TEXT_SECONDARY);
        int border = parsed.containsKey(TOKEN_BORDER)
                ? parsed.get(TOKEN_BORDER)
                : (canDeriveBorder ? ScarletTheme.deriveBorder(surfaceHigh, textSecondary) : base.border);

        return new ScarletTheme.Colors(
                accent, accentPressed, onAccent, scrubber,
                background, surfaceLow, surface, surfaceHigh,
                navBar, border, textPrimary, textSecondary
        );
    }

    private static float clampWithWarning(
            String tokenName,
            float value,
            float min,
            float max,
            List<String> warnings
    ) {
        float clamped = ScarletTheme.clampFloat(value, min, max);
        if (Float.compare(clamped, value) != 0) {
            warnings.add(String.format(Locale.US,
                    "Clamped %s from %.2f to %.2f", tokenName, value, clamped));
        }
        return clamped;
    }

    private static Float parseScaleNumber(String raw, boolean allowPercent) {
        String s = raw.trim().toLowerCase(Locale.US);
        if (s.isEmpty()) {
            return null;
        }
        try {
            if (allowPercent && s.endsWith("%")) {
                float pct = Float.parseFloat(s.substring(0, s.length() - 1).trim());
                if (Float.isNaN(pct) || Float.isInfinite(pct)) {
                    return null;
                }
                return pct / 100.0f;
            }
            if (s.endsWith("x")) {
                s = s.substring(0, s.length() - 1).trim();
            }
            float val = Float.parseFloat(s);
            return (Float.isNaN(val) || Float.isInfinite(val)) ? null : val;
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static Integer parseSignedInt(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static Float parseSpValue(String raw) {
        String s = raw.trim().toLowerCase(Locale.US);
        if (s.isEmpty()) {
            return null;
        }
        if (s.endsWith("sp")) {
            s = s.substring(0, s.length() - 2).trim();
        }
        try {
            float val = Float.parseFloat(s);
            return (Float.isNaN(val) || Float.isInfinite(val)) ? null : val;
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static String stripComments(String input, List<String> errors) {
        StringBuilder out = new StringBuilder(input.length());
        int length = input.length();
        int i = 0;
        while (i < length) {
            if (i + 1 < length && input.charAt(i) == '/' && input.charAt(i + 1) == '*') {
                int end = input.indexOf("*/", i + 2);
                if (end < 0) {
                    errors.add("Unterminated CSS comment.");
                    break;
                }
                out.append(' ');
                i = end + 2;
            } else {
                out.append(input.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    private static List<String> extractDeclarations(String css, List<String> errors) {
        List<String> declarations = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        boolean inBlock = false;
        int length = css.length();

        for (int i = 0; i < length; i++) {
            char c = css.charAt(i);
            if (c == '{') {
                if (inBlock) {
                    errors.add("Unexpected nested '{' in CSS.");
                } else {
                    buffer.setLength(0);
                    inBlock = true;
                }
            } else if (c == '}') {
                if (!inBlock) {
                    errors.add("Unexpected '}' without matching '{' in CSS.");
                    buffer.setLength(0);
                } else {
                    flushDeclarations(buffer.toString(), declarations);
                    buffer.setLength(0);
                    inBlock = false;
                }
            } else if (c == ';') {
                flushDeclarations(buffer.toString(), declarations);
                buffer.setLength(0);
            } else {
                buffer.append(c);
            }
        }

        if (inBlock) {
            errors.add("Unclosed '{' block in CSS.");
        }
        if (buffer.length() > 0) {
            flushDeclarations(buffer.toString(), declarations);
        }
        return declarations;
    }

    private static void flushDeclarations(String segment, List<String> out) {
        String trimmed = segment.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        String[] lines = trimmed.split("\\r?\\n");
        if (lines.length <= 1) {
            out.add(trimmed);
            return;
        }
        StringBuilder current = new StringBuilder();
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (current.length() > 0 && (line.startsWith("--") || line.contains(":"))) {
                out.add(current.toString().trim());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append(' ');
            }
            current.append(line);
        }
        if (current.length() > 0) {
            out.add(current.toString().trim());
        }
    }

    private static Integer parseHexColor(String hex) {
        int len = hex.length();
        if (len != 3 && len != 6 && len != 8) {
            return null;
        }
        for (int i = 0; i < len; i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                return null;
            }
        }
        if (len == 3) {
            int r = Character.digit(hex.charAt(0), 16);
            int g = Character.digit(hex.charAt(1), 16);
            int b = Character.digit(hex.charAt(2), 16);
            return 0xFF000000 | ((r * 17) << 16) | ((g * 17) << 8) | (b * 17);
        }
        long parsed = Long.parseLong(hex, 16);
        if (len == 6) {
            return (int) (0xFF000000L | parsed);
        }
        return (int) parsed;
    }

    private static Integer parseByte(String text) {
        try {
            int value = Integer.parseInt(text);
            return (value >= 0 && value <= 255) ? value : null;
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static Integer parseAlpha(String text) {
        try {
            if (text.endsWith("%")) {
                double pct = Double.parseDouble(text.substring(0, text.length() - 1));
                if (pct < 0.0 || pct > 100.0) {
                    return null;
                }
                return (int) Math.round((pct / 100.0) * 255.0);
            }
            double alpha = Double.parseDouble(text);
            if (alpha < 0.0 || alpha > 1.0) {
                return null;
            }
            return (int) Math.round(alpha * 255.0);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static void appendColorToken(StringBuilder sb, String name, int argb) {
        sb.append("  ").append(name).append(": ")
                .append(ScarletTheme.toHexRgb(argb)).append(";\n");
    }

    private static void appendFloatToken(StringBuilder sb, String name, float value, String unit) {
        sb.append("  ").append(name).append(": ")
                .append(String.format(Locale.US, "%.2f", value))
                .append(unit).append(";\n");
    }

    public static final class ParseResult {
        public final ScarletTheme theme;
        public final int matchedTokens;
        public final List<String> warnings;
        public final List<String> errors;

        public ParseResult(
                ScarletTheme theme,
                int matchedTokens,
                List<String> warnings,
                List<String> errors
        ) {
            this.theme = theme != null ? theme : ScarletTheme.defaultTheme();
            this.matchedTokens = matchedTokens;
            this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
            this.errors = Collections.unmodifiableList(new ArrayList<>(errors));
        }

        public boolean isValid() {
            return errors.isEmpty();
        }
    }
}
