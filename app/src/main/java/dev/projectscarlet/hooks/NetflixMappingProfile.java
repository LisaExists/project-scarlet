package dev.projectscarlet.hooks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, JSON-serializable Netflix build mapping profile (Schema v1).
 *
 * <p>Decouples obfuscated Netflix class/method/field names and AAPT2 resource IDs from
 * hook implementations. Contains zero Android framework or {@code org.json} dependencies
 * so it compiles and runs identically in pure JDK 17 JVM unit tests, the Manager import UI,
 * and inside the target Netflix process.
 */
public final class NetflixMappingProfile {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    // Adblock & diagnostic probe symbol keys
    public static final String SYM_VOD_AD_BLOCKER_CLASS = "vodAdBlockerClass";
    public static final String SYM_VOD_AD_BLOCKER_METHOD = "vodAdBlockerMethod";
    public static final String SYM_VOD_AD_SEGMENT_CLASS = "vodAdSegmentClass";
    public static final String SYM_VOD_AD_PLAYGRAPH_CLASS = "vodAdPlaygraphClass";
    public static final String SYM_PAUSE_AD_EVENT_CLASS = "pauseAdEventClass";
    public static final String SYM_PAUSE_AD_METADATA_CLASS = "pauseAdMetadataClass";
    public static final String SYM_AD_BREAK_CALLBACK_CLASS = "adBreakCallbackClass";
    public static final String SYM_AD_PLAYGRAPH_BROKER_CLASS = "adPlaygraphBrokerClass";

    // Hawkins color, dimension, and typography symbol keys
    public static final String SYM_HAWKINS_COLOR_CLASS = "hawkinsColorClass";
    public static final String SYM_HAWKINS_COLOR_METHOD = "hawkinsColorMethod";
    public static final String SYM_HAWKINS_COLOR_MAP_CLASS = "hawkinsColorMapClass";
    public static final String SYM_HAWKINS_COLOR_MAP_METHOD = "hawkinsColorMapMethod";
    public static final String SYM_HAWKINS_VIEW_COLOR_CLASS = "hawkinsViewColorClass";
    public static final String SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE = "hawkinsViewColorMethodSingle";
    public static final String SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI = "hawkinsViewColorMethodMulti";
    public static final String SYM_HAWKINS_DIMEN_CLASS = "hawkinsDimenClass";
    public static final String SYM_HAWKINS_DIMEN_COMPOSE_METHOD = "hawkinsDimenComposeMethod";
    public static final String SYM_HAWKINS_DIMEN_VIEW_METHOD = "hawkinsDimenViewMethod";
    public static final String SYM_HAWKINS_TYPOGRAPHY_CLASS = "hawkinsTypographyClass";
    public static final String SYM_HAWKINS_TYPOGRAPHY_METHOD = "hawkinsTypographyMethod";
    public static final String SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS = "hawkinsViewTypographyClass";
    public static final String SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD = "hawkinsViewTypographyMethod";

    // Compose TextStyle & Snapshot state symbol keys
    public static final String SYM_COMPOSE_TEXT_STYLE_CLASS = "composeTextStyleClass";
    public static final String SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD = "composeTextStyleSpanField";
    public static final String SYM_COMPOSE_TEXT_STYLE_PARA_FIELD = "composeTextStyleParaField";
    public static final String SYM_COMPOSE_TEXT_STYLE_COPY_METHOD = "composeTextStyleCopyMethod";
    public static final String SYM_COMPOSE_FONT_WEIGHT_CLASS = "composeFontWeightClass";
    public static final String SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD = "composeFontWeightValueField";
    public static final String SYM_COMPOSE_FONT_FAMILY_CLASS = "composeFontFamilyClass";
    public static final String SYM_COMPOSE_TEXT_UNIT_CLASS = "composeTextUnitClass";
    public static final String SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS = "composeSnapshotFactoryClass";
    public static final String SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD = "composeSnapshotFactoryMethod";
    public static final String SYM_COMPOSE_SNAPSHOT_STATE_CLASS = "composeSnapshotStateClass";
    public static final String SYM_COMPOSE_SNAPSHOT_STATE_METHOD = "composeSnapshotStateMethod";
    /** Optional setter method key when R8 assigns different names to getValue() and setValue(Object). */
    public static final String SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD = "composeSnapshotStateSetMethod";

    // Compose shape, border, and spacing symbol keys
    public static final String SYM_COMPOSE_CORNER_CLASS = "composeCornerClass";
    public static final String SYM_COMPOSE_CORNER_METHOD = "composeCornerMethod";
    public static final String SYM_COMPOSE_CORNER_DP_FIELD = "composeCornerDpField";
    public static final String SYM_COMPOSE_SHAPE_FACTORY_CLASS = "composeShapeFactoryClass";
    public static final String SYM_COMPOSE_BORDER_NODE_CLASS = "composeBorderNodeClass";
    public static final String SYM_COMPOSE_BORDER_MOD_CLASS = "composeBorderModClass";
    public static final String SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS =
            "composeBorderStrokeFactoryClass";
    public static final String SYM_COMPOSE_SPACED_BY_CLASS = "composeSpacedByClass";
    public static final String SYM_COMPOSE_PADDING_ELEMENT_CLASS = "composePaddingElementClass";
    public static final String SYM_COMPOSE_PADDING_VALUES_CLASS = "composePaddingValuesClass";

    // Epoxy & Android View symbol keys
    public static final String SYM_EPOXY_SPACING_DECORATOR_CLASS = "epoxySpacingDecoratorClass";
    public static final String SYM_VIEW_OUTLINE_HELPER_CLASS = "viewOutlineHelperClass";
    public static final String SYM_VIEW_OUTLINE_PROVIDER_CLASS = "viewOutlineProviderClass";
    public static final String SYM_VIEW_OUTLINE_RADIUS_FIELD = "viewOutlineRadiusField";
    public static final String SYM_VIEW_OUTLINE_TOP_ONLY_FIELD = "viewOutlineTopOnlyField";
    public static final String SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD = "viewOutlineBottomOnlyField";
    public static final String SYM_NETFLIX_BUTTON_OUTLINE_CLASS = "netflixButtonOutlineClass";
    public static final String SYM_NETFLIX_BUTTON_VIEW_CLASS = "netflixButtonViewClass";
    public static final String SYM_NETFLIX_BUTTON_ATTRS_CLASS = "netflixButtonAttrsClass";
    public static final String SYM_NETFLIX_BUTTON_DRAWABLE_CLASS = "netflixButtonDrawableClass";
    public static final String SYM_NETFLIX_CARD_OUTLINE_CLASS = "netflixCardOutlineClass";
    public static final String SYM_NETFLIX_IMAGE_BORDER_CLASS = "netflixImageBorderClass";
    public static final String SYM_NETFLIX_TEXT_VIEW_CLASS = "netflixTextViewClass";

    // Player & letterboxing symbol keys
    public static final String SYM_PLAYER_ACTIVITY_CLASS = "playerActivityClass";
    public static final String SYM_PLAYER_OVERLAY_HOST_CLASS = "playerOverlayHostClass";
    public static final String SYM_PLAYER_AUX_HOST_CLASS = "playerAuxHostClass";
    public static final String SYM_PLAYER_VIDEO_SURFACE_CLASS = "playerVideoSurfaceClass";
    public static final String SYM_PLAYER_VIDEO_CANVAS_CLASS = "playerVideoCanvasClass";

    // UI Declutter symbol keys (optional in Schema v1 for backward compatibility with older JSONs)
    public static final String SYM_DEPP_ELEMENT_BASE_CLASS = "deppElementBaseClass";
    public static final String SYM_DEPP_ELEMENT_TYPE_METHOD = "deppElementTypeMethod";
    public static final String SYM_DEPP_ELEMENT_DATA_METHOD = "deppElementDataMethod";
    public static final String SYM_DEPP_CONTAINER_INTERFACE = "deppContainerInterface";
    public static final String SYM_DEPP_CONTAINER_CHILDREN_METHOD = "deppContainerChildrenMethod";
    public static final String SYM_DEPP_FILTER_REGISTRY_CLASS = "deppFilterRegistryClass";
    public static final String SYM_DEPP_FILTER_SKIP_METHOD = "deppFilterSkipMethod";
    public static final String SYM_PINOT_SECTION_DATA_CLASS = "pinotSectionDataClass";
    public static final String SYM_PINOT_SECTION_LOGGING_FIELD = "pinotSectionLoggingField";
    public static final String SYM_PINOT_LOGGING_FEATURE_FIELD = "pinotLoggingFeatureField";
    public static final String SYM_BILLBOARD_BG_CONTROLLER_CLASS = "billboardBgControllerClass";
    public static final String SYM_BILLBOARD_UI_BG_CLASS = "billboardUiBgClass";
    public static final String SYM_BOTTOM_TAB_GAMES_CLASS = "bottomTabGamesClass";
    public static final String SYM_BOTTOM_TAB_CLIPS_CLASS = "bottomTabClipsClass";
    public static final String SYM_BOTTOM_TAB_UP_NEXT_CLASS = "bottomTabUpNextClass";
    public static final String SYM_BOTTOM_TAB_VISIBLE_METHOD = "bottomTabVisibleMethod";
    public static final String SYM_CONTENT_BAR_BUILDER_CLASS = "contentBarBuilderClass";
    public static final String SYM_CONTENT_BAR_BUILDER_METHOD = "contentBarBuilderMethod";
    public static final String SYM_MOMENTS_FEATURES_CLASS = "momentsFeaturesClass";
    public static final String SYM_MOMENTS_FEATURES_ENABLED_METHOD = "momentsFeaturesEnabledMethod";
    public static final String SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS = "playerFeatureFlagsBuilderClass";
    public static final String SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD = "playerFeatureFlagsBuilderMethod";
    public static final String SYM_PLAYER_FEATURE_FLAGS_CLASS = "playerFeatureFlagsClass";
    public static final String SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD = "playerFeatureFlagsMomentsField";
    public static final String SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD = "playerFeatureFlagsAdsMomentsField";

    // Optional Player QoL & Compose state symbol keys (Schema v1, backward-compatible)
    public static final String SYM_PLAYER_UI_STATE_CLASS = "playerUiStateClass";
    public static final String SYM_PLAYER_TOP_BAR_STATE_CLASS = "playerTopBarStateClass";
    public static final String SYM_PLAYER_THUMBS_INPUT_CLASS = "playerThumbsInputClass";
    public static final String SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS = "playerContentAdvisoryStateClass";
    public static final String SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS = "playerBrightnessSliderStateClass";
    public static final String SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS = "playerBrightnessChangedEventClass";
    public static final String SYM_PLAYER_STARTED_EVENT_CLASS = "playerStartedEventClass";
    public static final String SYM_PLAYER_SVOD_EXPERIENCE_CLASS = "playerSvodExperienceClass";
    public static final String SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS = "playerInterrupterExperienceClass";
    public static final String SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS = "playerNextEpisodeSeamlessClass";
    public static final String SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS = "playerSkipCreditsClickEventClass";
    public static final String SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS = "playerContinueWatchingClickEventClass";
    public static final String SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS = "playerNextEpisodeClickEventClass";
    public static final String SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS = "playerWatchCreditsClickEventClass";

    /** All required symbol keys in Schema v1 (62 keys). */
    public static final List<String> REQUIRED_SYMBOL_KEYS = Collections.unmodifiableList(Arrays.asList(
            SYM_VOD_AD_BLOCKER_CLASS,
            SYM_VOD_AD_BLOCKER_METHOD,
            SYM_VOD_AD_SEGMENT_CLASS,
            SYM_VOD_AD_PLAYGRAPH_CLASS,
            SYM_PAUSE_AD_EVENT_CLASS,
            SYM_PAUSE_AD_METADATA_CLASS,
            SYM_AD_BREAK_CALLBACK_CLASS,
            SYM_AD_PLAYGRAPH_BROKER_CLASS,

            SYM_HAWKINS_COLOR_CLASS,
            SYM_HAWKINS_COLOR_METHOD,
            SYM_HAWKINS_COLOR_MAP_CLASS,
            SYM_HAWKINS_COLOR_MAP_METHOD,
            SYM_HAWKINS_VIEW_COLOR_CLASS,
            SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE,
            SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI,
            SYM_HAWKINS_DIMEN_CLASS,
            SYM_HAWKINS_DIMEN_COMPOSE_METHOD,
            SYM_HAWKINS_DIMEN_VIEW_METHOD,
            SYM_HAWKINS_TYPOGRAPHY_CLASS,
            SYM_HAWKINS_TYPOGRAPHY_METHOD,
            SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS,
            SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD,

            SYM_COMPOSE_TEXT_STYLE_CLASS,
            SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD,
            SYM_COMPOSE_TEXT_STYLE_PARA_FIELD,
            SYM_COMPOSE_TEXT_STYLE_COPY_METHOD,
            SYM_COMPOSE_FONT_WEIGHT_CLASS,
            SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD,
            SYM_COMPOSE_FONT_FAMILY_CLASS,
            SYM_COMPOSE_TEXT_UNIT_CLASS,
            SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS,
            SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD,
            SYM_COMPOSE_SNAPSHOT_STATE_CLASS,
            SYM_COMPOSE_SNAPSHOT_STATE_METHOD,

            SYM_COMPOSE_CORNER_CLASS,
            SYM_COMPOSE_CORNER_METHOD,
            SYM_COMPOSE_CORNER_DP_FIELD,
            SYM_COMPOSE_SHAPE_FACTORY_CLASS,
            SYM_COMPOSE_BORDER_NODE_CLASS,
            SYM_COMPOSE_BORDER_MOD_CLASS,
            SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS,
            SYM_COMPOSE_SPACED_BY_CLASS,
            SYM_COMPOSE_PADDING_ELEMENT_CLASS,
            SYM_COMPOSE_PADDING_VALUES_CLASS,

            SYM_EPOXY_SPACING_DECORATOR_CLASS,
            SYM_VIEW_OUTLINE_HELPER_CLASS,
            SYM_VIEW_OUTLINE_PROVIDER_CLASS,
            SYM_VIEW_OUTLINE_RADIUS_FIELD,
            SYM_VIEW_OUTLINE_TOP_ONLY_FIELD,
            SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD,
            SYM_NETFLIX_BUTTON_OUTLINE_CLASS,
            SYM_NETFLIX_BUTTON_VIEW_CLASS,
            SYM_NETFLIX_BUTTON_ATTRS_CLASS,
            SYM_NETFLIX_BUTTON_DRAWABLE_CLASS,
            SYM_NETFLIX_CARD_OUTLINE_CLASS,
            SYM_NETFLIX_IMAGE_BORDER_CLASS,
            SYM_NETFLIX_TEXT_VIEW_CLASS,

            SYM_PLAYER_ACTIVITY_CLASS,
            SYM_PLAYER_OVERLAY_HOST_CLASS,
            SYM_PLAYER_AUX_HOST_CLASS,
            SYM_PLAYER_VIDEO_SURFACE_CLASS,
            SYM_PLAYER_VIDEO_CANVAS_CLASS
    ));

    /** Optional UI declutter symbol keys in Schema v1 (25 keys). */
    public static final List<String> OPTIONAL_DECLUTTER_SYMBOL_KEYS = Collections.unmodifiableList(
            Arrays.asList(
                    SYM_DEPP_ELEMENT_BASE_CLASS,
                    SYM_DEPP_ELEMENT_TYPE_METHOD,
                    SYM_DEPP_ELEMENT_DATA_METHOD,
                    SYM_DEPP_CONTAINER_INTERFACE,
                    SYM_DEPP_CONTAINER_CHILDREN_METHOD,
                    SYM_DEPP_FILTER_REGISTRY_CLASS,
                    SYM_DEPP_FILTER_SKIP_METHOD,
                    SYM_PINOT_SECTION_DATA_CLASS,
                    SYM_PINOT_SECTION_LOGGING_FIELD,
                    SYM_PINOT_LOGGING_FEATURE_FIELD,
                    SYM_BILLBOARD_BG_CONTROLLER_CLASS,
                    SYM_BILLBOARD_UI_BG_CLASS,
                    SYM_BOTTOM_TAB_GAMES_CLASS,
                    SYM_BOTTOM_TAB_CLIPS_CLASS,
                    SYM_BOTTOM_TAB_UP_NEXT_CLASS,
                    SYM_BOTTOM_TAB_VISIBLE_METHOD,
                    SYM_CONTENT_BAR_BUILDER_CLASS,
                    SYM_CONTENT_BAR_BUILDER_METHOD,
                    SYM_MOMENTS_FEATURES_CLASS,
                    SYM_MOMENTS_FEATURES_ENABLED_METHOD,
                    SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS,
                    SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD,
                    SYM_PLAYER_FEATURE_FLAGS_CLASS,
                    SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD,
                    SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD
            )
    );

    // Valid color role strings in resources.colors
    public static final String ROLE_BACKGROUND_BLACK = "background_black";
    public static final String ROLE_BACKGROUND = "background";
    public static final String ROLE_SURFACE_LOW = "surface_low";
    public static final String ROLE_SURFACE = "surface";
    public static final String ROLE_SURFACE_HIGH = "surface_high";
    public static final String ROLE_NAV_BAR = "nav_bar";
    public static final String ROLE_ACCENT = "accent";
    public static final String ROLE_ACCENT_PRESSED = "accent_pressed";
    public static final String ROLE_TEXT_PRIMARY = "text_primary";
    public static final String ROLE_TEXT_SECONDARY = "text_secondary";
    public static final String ROLE_TEXT_MUTED = "text_muted";
    public static final String ROLE_BORDER = "border";

    /** All valid color role values accepted in {@code resources.colors}. */
    public static final Set<String> VALID_COLOR_ROLES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    ROLE_BACKGROUND_BLACK,
                    ROLE_BACKGROUND,
                    ROLE_SURFACE_LOW,
                    ROLE_SURFACE,
                    ROLE_SURFACE_HIGH,
                    ROLE_NAV_BAR,
                    ROLE_ACCENT,
                    ROLE_ACCENT_PRESSED,
                    ROLE_TEXT_PRIMARY,
                    ROLE_TEXT_SECONDARY,
                    ROLE_TEXT_MUTED,
                    ROLE_BORDER
            ))
    );

    public final int schemaVersion;
    public final String versionName;
    public final long versionCode;
    public final String classes4Sha256;
    public final Map<String, String> symbols;
    public final int playerRootViewId;
    public final Map<Integer, String> colorRoles;
    public final boolean builtIn;

    public NetflixMappingProfile(
            int schemaVersion,
            String versionName,
            long versionCode,
            String classes4Sha256,
            Map<String, String> symbols,
            int playerRootViewId,
            Map<Integer, String> colorRoles,
            boolean builtIn
    ) {
        this.schemaVersion = schemaVersion;
        this.versionName = Objects.requireNonNull(versionName, "versionName").trim();
        this.versionCode = versionCode;
        this.classes4Sha256 = normalizeSha256(classes4Sha256);
        this.symbols = Collections.unmodifiableMap(new LinkedHashMap<>(
                Objects.requireNonNull(symbols, "symbols")));
        this.playerRootViewId = playerRootViewId;
        this.colorRoles = Collections.unmodifiableMap(new LinkedHashMap<>(
                Objects.requireNonNull(colorRoles, "colorRoles")));
        this.builtIn = builtIn;
    }

    /** Returns the mapped obfuscated symbol for {@code key}, or {@code null} if absent. */
    public String symbol(String key) {
        if (key == null) {
            return null;
        }
        return symbols.get(key);
    }

    /** Returns the mapped symbol for {@code key}, or {@code fallback} when absent/empty. */
    public String symbolOrDefault(String key, String fallback) {
        String value = symbol(key);
        return (value != null && !value.isEmpty()) ? value : fallback;
    }

    /** Total count of mapped symbols in this profile. */
    public int symbolCount() {
        return symbols.size();
    }

    /**
     * Returns {@code true} when this profile populates the UI declutter symbols.
     *
     * <p>{@link #SYM_BOTTOM_TAB_GAMES_CLASS} is build-dependent (Netflix 9.94.0+ removed the
     * dedicated Games bottom tab while keeping Games top chips and feed rows) and may be omitted.
     */
    public boolean hasDeclutterSymbols() {
        for (String key : OPTIONAL_DECLUTTER_SYMBOL_KEYS) {
            if (SYM_BOTTOM_TAB_GAMES_CLASS.equals(key)) {
                continue;
            }
            String value = symbols.get(key);
            if (value == null || value.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** Total count of mapped color resource IDs in this profile. */
    public int colorCount() {
        return colorRoles.size();
    }

    /** First 12 hex characters of {@link #classes4Sha256} for compact UI display. */
    public String shortSha256() {
        if (classes4Sha256 == null) {
            return "";
        }
        return classes4Sha256.length() > 12 ? classes4Sha256.substring(0, 12) : classes4Sha256;
    }

    /** Parses and strictly validates a Schema v1 mapping JSON string. */
    public static ParseResult parseJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return ParseResult.error("Mapping JSON is empty.");
        }
        final Object parsed;
        try {
            parsed = new MiniJsonParser(json).parse();
        } catch (JsonSyntaxException error) {
            return ParseResult.error("Invalid JSON syntax: " + error.getMessage());
        }

        if (!(parsed instanceof Map)) {
            return ParseResult.error("Root JSON value must be an object.");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;

        // schemaVersion == 1
        Long schemaLong = asExactLong(root.get("schemaVersion"));
        if (schemaLong == null) {
            return ParseResult.error("Missing or non-integer required field: schemaVersion.");
        }
        if (schemaLong != CURRENT_SCHEMA_VERSION) {
            return ParseResult.error("Unsupported schemaVersion " + schemaLong
                    + " (expected " + CURRENT_SCHEMA_VERSION + ").");
        }

        // versionName
        Object versionNameObj = root.get("versionName");
        if (!(versionNameObj instanceof String) || ((String) versionNameObj).trim().isEmpty()) {
            return ParseResult.error("Missing or empty required string field: versionName.");
        }
        String versionName = ((String) versionNameObj).trim();

        // versionCode > 0
        Long versionCodeObj = asExactLong(root.get("versionCode"));
        if (versionCodeObj == null || versionCodeObj <= 0L) {
            return ParseResult.error("Field versionCode must be a positive integer.");
        }
        long versionCode = versionCodeObj;

        // classes4Sha256: exactly 64 hex chars
        Object shaObj = root.get("classes4Sha256");
        if (!(shaObj instanceof String)) {
            return ParseResult.error("Missing required string field: classes4Sha256.");
        }
        String sha256 = normalizeSha256((String) shaObj);
        if (!isValidSha256Hex(sha256)) {
            return ParseResult.error("Field classes4Sha256 must be a 64-character hex SHA-256.");
        }

        // symbols object
        Object symbolsObj = root.get("symbols");
        if (!(symbolsObj instanceof Map)) {
            return ParseResult.error("Missing required object field: symbols.");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> rawSymbols = (Map<String, Object>) symbolsObj;
        Map<String, String> validatedSymbols = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawSymbols.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (!(val instanceof String) || ((String) val).trim().isEmpty()) {
                return ParseResult.error("Symbol '" + key + "' must be a non-empty string.");
            }
            validatedSymbols.put(key, ((String) val).trim());
        }

        List<String> missingSymbols = new ArrayList<>();
        for (String requiredKey : REQUIRED_SYMBOL_KEYS) {
            String value = validatedSymbols.get(requiredKey);
            if (value == null || value.isEmpty()) {
                missingSymbols.add(requiredKey);
            }
        }
        if (!missingSymbols.isEmpty()) {
            return ParseResult.error("Missing required symbol(s): "
                    + joinPreview(missingSymbols, 5) + ".");
        }

        // resources object
        Object resourcesObj = root.get("resources");
        if (!(resourcesObj instanceof Map)) {
            return ParseResult.error("Missing required object field: resources.");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> resources = (Map<String, Object>) resourcesObj;

        Integer playerRootId = parseResourceId(resources.get("playerRootViewId"));
        if (playerRootId == null || playerRootId == 0) {
            return ParseResult.error(
                    "Field resources.playerRootViewId must be a non-zero hex string (0x...) or integer.");
        }

        Object colorsObj = resources.get("colors");
        if (!(colorsObj instanceof Map)) {
            return ParseResult.error("Missing required object field: resources.colors.");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> rawColors = (Map<String, Object>) colorsObj;
        Map<Integer, String> validatedColors = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawColors.entrySet()) {
            Integer resId = parseResourceId(entry.getKey());
            if (resId == null || resId == 0) {
                return ParseResult.error("Invalid color resource ID '" + entry.getKey()
                        + "' in resources.colors.");
            }
            Object roleObj = entry.getValue();
            if (!(roleObj instanceof String)) {
                return ParseResult.error("Color role for " + formatHexId(resId)
                        + " must be a string.");
            }
            String role = ((String) roleObj).trim();
            if (!VALID_COLOR_ROLES.contains(role)) {
                return ParseResult.error("Unknown color role '" + role + "' for "
                        + formatHexId(resId) + ".");
            }
            validatedColors.put(resId, role);
        }

        NetflixMappingProfile profile = new NetflixMappingProfile(
                CURRENT_SCHEMA_VERSION,
                versionName,
                versionCode,
                sha256,
                validatedSymbols,
                playerRootId,
                validatedColors,
                false
        );
        return ParseResult.ok(profile);
    }

    /** Formats this profile as clean, pretty-printed Schema v1 JSON. */
    public String toJson() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"schemaVersion\": ").append(schemaVersion).append(",\n");
        sb.append("  \"versionName\": ");
        appendJsonString(sb, versionName);
        sb.append(",\n");
        sb.append("  \"versionCode\": ").append(versionCode).append(",\n");
        sb.append("  \"classes4Sha256\": ");
        appendJsonString(sb, classes4Sha256);
        sb.append(",\n");

        sb.append("  \"symbols\": {\n");
        int symIndex = 0;
        int symSize = symbols.size();
        for (Map.Entry<String, String> entry : symbols.entrySet()) {
            sb.append("    ");
            appendJsonString(sb, entry.getKey());
            sb.append(": ");
            appendJsonString(sb, entry.getValue());
            if (++symIndex < symSize) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  },\n");

        sb.append("  \"resources\": {\n");
        sb.append("    \"playerRootViewId\": ");
        appendJsonString(sb, formatHexId(playerRootViewId));
        sb.append(",\n");
        sb.append("    \"colors\": {\n");
        int colorIndex = 0;
        int colorSize = colorRoles.size();
        for (Map.Entry<Integer, String> entry : colorRoles.entrySet()) {
            sb.append("      ");
            appendJsonString(sb, formatHexId(entry.getKey()));
            sb.append(": ");
            appendJsonString(sb, entry.getValue());
            if (++colorIndex < colorSize) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("    }\n");
        sb.append("  }\n");
        sb.append("}\n");
        return sb.toString();
    }

    static String normalizeSha256(String sha256) {
        if (sha256 == null) {
            return "";
        }
        return sha256.trim().toLowerCase(Locale.US);
    }

    static boolean isValidSha256Hex(String sha256) {
        if (sha256 == null || sha256.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = sha256.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    static String formatHexId(int id) {
        return String.format(Locale.US, "0x%08x", id);
    }

    private static Long asExactLong(Object value) {
        if (value instanceof Long) {
            return (Long) value;
        }
        if (value instanceof Integer) {
            return ((Integer) value).longValue();
        }
        return null;
    }

    private static Integer parseResourceId(Object value) {
        if (value instanceof Long) {
            long raw = (Long) value;
            if (raw < 0L || raw > 0xFFFFFFFFL) {
                return null;
            }
            return (int) raw;
        }
        if (value instanceof Integer) {
            return (Integer) value;
        }
        if (value instanceof String) {
            String trimmed = ((String) value).trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
                    String hex = trimmed.substring(2);
                    if (hex.isEmpty() || hex.length() > 8) {
                        return null;
                    }
                    return Integer.parseUnsignedInt(hex, 16);
                }
                long parsed = Long.parseLong(trimmed, 10);
                if (parsed < 0L || parsed > 0xFFFFFFFFL) {
                    return null;
                }
                return (int) parsed;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String joinPreview(List<String> items, int maxShown) {
        StringBuilder sb = new StringBuilder();
        int count = Math.min(items.size(), maxShown);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(items.get(i));
        }
        if (items.size() > maxShown) {
            sb.append(" (+").append(items.size() - maxShown).append(" more)");
        }
        return sb.toString();
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"':
                        sb.append("\\\"");
                        break;
                    case '\\':
                        sb.append("\\\\");
                        break;
                    case '\b':
                        sb.append("\\b");
                        break;
                    case '\f':
                        sb.append("\\f");
                        break;
                    case '\n':
                        sb.append("\\n");
                        break;
                    case '\r':
                        sb.append("\\r");
                        break;
                    case '\t':
                        sb.append("\\t");
                        break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                        break;
                }
            }
        }
        sb.append('"');
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof NetflixMappingProfile)) {
            return false;
        }
        NetflixMappingProfile that = (NetflixMappingProfile) other;
        return schemaVersion == that.schemaVersion
                && versionCode == that.versionCode
                && playerRootViewId == that.playerRootViewId
                && versionName.equals(that.versionName)
                && classes4Sha256.equals(that.classes4Sha256)
                && symbols.equals(that.symbols)
                && colorRoles.equals(that.colorRoles);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                schemaVersion,
                versionName,
                versionCode,
                classes4Sha256,
                symbols,
                playerRootViewId,
                colorRoles
        );
    }

    @Override
    public String toString() {
        return "NetflixMappingProfile{version=" + versionName
                + " (" + versionCode + "), sha256=" + shortSha256()
                + ", symbols=" + symbols.size()
                + ", colors=" + colorRoles.size()
                + ", builtIn=" + builtIn + "}";
    }

    /** Result of parsing and validating a Schema v1 mapping JSON document. */
    public static final class ParseResult {
        public final NetflixMappingProfile profile;
        public final String error;

        private ParseResult(NetflixMappingProfile profile, String error) {
            this.profile = profile;
            this.error = error;
        }

        public boolean isValid() {
            return profile != null && error == null;
        }

        public static ParseResult ok(NetflixMappingProfile profile) {
            return new ParseResult(Objects.requireNonNull(profile, "profile"), null);
        }

        public static ParseResult error(String error) {
            return new ParseResult(null, error != null ? error : "Invalid mapping JSON.");
        }
    }

    // -------------------------------------------------------------------------
    // Pure-Java recursive-descent JSON parser (zero external dependencies)
    // -------------------------------------------------------------------------

    private static final class JsonSyntaxException extends Exception {
        private static final long serialVersionUID = 1L;

        JsonSyntaxException(String message) {
            super(message);
        }
    }

    private static final class MiniJsonParser {
        private static final int MAX_DEPTH = 32;

        private final String input;
        private final int length;
        private int pos;

        MiniJsonParser(String input) {
            this.input = input;
            this.length = input.length();
        }

        Object parse() throws JsonSyntaxException {
            skipWhitespace();
            Object value = parseValue(0);
            skipWhitespace();
            if (pos != length) {
                throw new JsonSyntaxException("Unexpected trailing character at position " + pos);
            }
            return value;
        }

        private Object parseValue(int depth) throws JsonSyntaxException {
            if (depth > MAX_DEPTH) {
                throw new JsonSyntaxException("Maximum JSON nesting depth exceeded.");
            }
            skipWhitespace();
            if (pos >= length) {
                throw new JsonSyntaxException("Unexpected end of JSON input.");
            }
            char c = input.charAt(pos);
            switch (c) {
                case '{':
                    return parseObject(depth + 1);
                case '[':
                    return parseArray(depth + 1);
                case '"':
                    return parseString();
                case 't':
                    expectLiteral("true");
                    return Boolean.TRUE;
                case 'f':
                    expectLiteral("false");
                    return Boolean.FALSE;
                case 'n':
                    expectLiteral("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw new JsonSyntaxException("Unexpected character '" + c
                            + "' at position " + pos);
            }
        }

        private Map<String, Object> parseObject(int depth) throws JsonSyntaxException {
            pos++; // consume '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (pos < length && input.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (pos >= length || input.charAt(pos) != '"') {
                    throw new JsonSyntaxException("Expected object key string at position " + pos);
                }
                String key = parseString();
                skipWhitespace();
                if (pos >= length || input.charAt(pos) != ':') {
                    throw new JsonSyntaxException("Expected ':' after key '" + key
                            + "' at position " + pos);
                }
                pos++; // consume ':'
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (pos >= length) {
                    throw new JsonSyntaxException("Unterminated JSON object.");
                }
                char next = input.charAt(pos);
                if (next == '}') {
                    pos++;
                    return map;
                }
                if (next != ',') {
                    throw new JsonSyntaxException("Expected ',' or '}' at position " + pos);
                }
                pos++; // consume ','
            }
        }

        private List<Object> parseArray(int depth) throws JsonSyntaxException {
            pos++; // consume '['
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (pos < length && input.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (pos >= length) {
                    throw new JsonSyntaxException("Unterminated JSON array.");
                }
                char next = input.charAt(pos);
                if (next == ']') {
                    pos++;
                    return list;
                }
                if (next != ',') {
                    throw new JsonSyntaxException("Expected ',' or ']' at position " + pos);
                }
                pos++; // consume ','
            }
        }

        private String parseString() throws JsonSyntaxException {
            pos++; // consume opening '"'
            StringBuilder sb = new StringBuilder();
            while (pos < length) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw new JsonSyntaxException("Unescaped control character in string at position "
                            + (pos - 1));
                }
                if (c == '\\') {
                    if (pos >= length) {
                        throw new JsonSyntaxException("Unterminated escape sequence.");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"':
                            sb.append('"');
                            break;
                        case '\\':
                            sb.append('\\');
                            break;
                        case '/':
                            sb.append('/');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (pos + 4 > length) {
                                throw new JsonSyntaxException("Incomplete unicode escape.");
                            }
                            String hex = input.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException error) {
                                throw new JsonSyntaxException("Invalid unicode escape: \\u" + hex);
                            }
                            break;
                        default:
                            throw new JsonSyntaxException("Invalid escape character '\\" + esc + "'.");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new JsonSyntaxException("Unterminated JSON string.");
        }

        private Number parseNumber() throws JsonSyntaxException {
            int start = pos;
            if (input.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= length) {
                throw new JsonSyntaxException("Invalid number at position " + start);
            }
            char first = input.charAt(pos);
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                while (pos < length && isDigit(input.charAt(pos))) {
                    pos++;
                }
            } else {
                throw new JsonSyntaxException("Invalid number at position " + start);
            }

            boolean isFloat = false;
            if (pos < length && input.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                int fracStart = pos;
                while (pos < length && isDigit(input.charAt(pos))) {
                    pos++;
                }
                if (pos == fracStart) {
                    throw new JsonSyntaxException("Missing fraction digits at position " + pos);
                }
            }
            if (pos < length && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < length && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                    pos++;
                }
                int expStart = pos;
                while (pos < length && isDigit(input.charAt(pos))) {
                    pos++;
                }
                if (pos == expStart) {
                    throw new JsonSyntaxException("Missing exponent digits at position " + pos);
                }
            }

            String token = input.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.valueOf(Double.parseDouble(token));
                }
                return Long.valueOf(Long.parseLong(token));
            } catch (NumberFormatException error) {
                throw new JsonSyntaxException("Number out of range: " + token);
            }
        }

        private void expectLiteral(String literal) throws JsonSyntaxException {
            int len = literal.length();
            if (pos + len > length || !input.regionMatches(pos, literal, 0, len)) {
                throw new JsonSyntaxException("Expected '" + literal + "' at position " + pos);
            }
            pos += len;
        }

        private void skipWhitespace() {
            while (pos < length) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
