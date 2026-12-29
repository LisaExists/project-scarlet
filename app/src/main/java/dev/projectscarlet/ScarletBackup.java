package dev.projectscarlet;

import android.content.Context;
import android.content.SharedPreferences;

import dev.projectscarlet.hooks.NetflixQolEngine;
import dev.projectscarlet.theme.CustomThemeStore;
import dev.projectscarlet.theme.ScarletThemeCss;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java serializer and strict validator for portable {@code .scarlet.json} configuration
 * backups (Schema v1), covering all feature toggles, Phase 1–3 QoL settings, active theme CSS,
 * saved custom themes. Legacy custom mapping fields are accepted but ignored on import.
 *
 * <p>Uses a lightweight zero-dependency JSON parser so it runs cleanly in both Android runtime
 * and pure-JVM JUnit 4 unit tests.
 */
public final class ScarletBackup {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public static final class Snapshot {
        public final int schemaVersion;
        public final boolean blockVideoAds;
        public final boolean blockPauseAds;
        public final boolean enableCustomTheme;
        public final String customThemeCss;
        public final boolean hideGames;
        public final boolean hideClips;
        public final boolean hideBillboard;
        public final boolean hideNewAndHot;
        public final boolean hidePromoRows;
        public final boolean hideTopTenRows;
        public final boolean autoSkipIntro;
        public final boolean autoSkipRecap;
        public final boolean autoContinueWatching;
        public final String postPlayMode;
        public final boolean rememberPlayerBrightness;
        public final boolean hideContentAdvisory;
        public final boolean hidePlayerThumbs;
        public final boolean forceHighestBitrate;
        public final boolean playerQualityPicker;
        public final boolean statsForNerds;
        public final boolean disableForcedSubtitles;
        public final boolean subtitleOverrideEnabled;
        public final float subtitleScale;
        public final int subtitleBottomOffsetDp;
        public final boolean subtitleHighContrast;
        public final boolean disableAutoplayPreviews;
        public final String defaultLaunchTab;
        public final String customMappingJson;
        public final List<CustomThemeStore.SavedTheme> savedThemes;

        public Snapshot(
                int schemaVersion,
                boolean blockVideoAds,
                boolean blockPauseAds,
                boolean enableCustomTheme,
                String customThemeCss,
                boolean hideGames,
                boolean hideClips,
                boolean hideBillboard,
                boolean hideNewAndHot,
                boolean hidePromoRows,
                boolean hideTopTenRows,
                boolean autoSkipIntro,
                boolean autoSkipRecap,
                boolean autoContinueWatching,
                String postPlayMode,
                boolean rememberPlayerBrightness,
                boolean hideContentAdvisory,
                boolean subtitleOverrideEnabled,
                float subtitleScale,
                int subtitleBottomOffsetDp,
                boolean subtitleHighContrast,
                boolean disableAutoplayPreviews,
                String defaultLaunchTab,
                String customMappingJson,
                List<CustomThemeStore.SavedTheme> savedThemes
        ) {
            this(
                    schemaVersion,
                    blockVideoAds, blockPauseAds, enableCustomTheme, customThemeCss,
                    hideGames, hideClips, hideBillboard, hideNewAndHot, hidePromoRows, hideTopTenRows,
                    autoSkipIntro, autoSkipRecap, autoContinueWatching, postPlayMode,
                    rememberPlayerBrightness, hideContentAdvisory, false,
                    subtitleOverrideEnabled, subtitleScale, subtitleBottomOffsetDp, subtitleHighContrast,
                    disableAutoplayPreviews, defaultLaunchTab, customMappingJson, savedThemes
            );
        }

        public Snapshot(
                int schemaVersion,
                boolean blockVideoAds,
                boolean blockPauseAds,
                boolean enableCustomTheme,
                String customThemeCss,
                boolean hideGames,
                boolean hideClips,
                boolean hideBillboard,
                boolean hideNewAndHot,
                boolean hidePromoRows,
                boolean hideTopTenRows,
                boolean autoSkipIntro,
                boolean autoSkipRecap,
                boolean autoContinueWatching,
                String postPlayMode,
                boolean rememberPlayerBrightness,
                boolean hideContentAdvisory,
                boolean hidePlayerThumbs,
                boolean subtitleOverrideEnabled,
                float subtitleScale,
                int subtitleBottomOffsetDp,
                boolean subtitleHighContrast,
                boolean disableAutoplayPreviews,
                String defaultLaunchTab,
                String customMappingJson,
                List<CustomThemeStore.SavedTheme> savedThemes
        ) {
            this(
                    schemaVersion,
                    blockVideoAds, blockPauseAds, enableCustomTheme, customThemeCss,
                    hideGames, hideClips, hideBillboard, hideNewAndHot, hidePromoRows, hideTopTenRows,
                    autoSkipIntro, autoSkipRecap, autoContinueWatching, postPlayMode,
                    rememberPlayerBrightness, hideContentAdvisory, hidePlayerThumbs,
                    false, false,
                    subtitleOverrideEnabled, subtitleScale, subtitleBottomOffsetDp, subtitleHighContrast,
                    disableAutoplayPreviews, defaultLaunchTab, customMappingJson, savedThemes
            );
        }

        public Snapshot(
                int schemaVersion,
                boolean blockVideoAds,
                boolean blockPauseAds,
                boolean enableCustomTheme,
                String customThemeCss,
                boolean hideGames,
                boolean hideClips,
                boolean hideBillboard,
                boolean hideNewAndHot,
                boolean hidePromoRows,
                boolean hideTopTenRows,
                boolean autoSkipIntro,
                boolean autoSkipRecap,
                boolean autoContinueWatching,
                String postPlayMode,
                boolean rememberPlayerBrightness,
                boolean hideContentAdvisory,
                boolean hidePlayerThumbs,
                boolean forceHighestBitrate,
                boolean statsForNerds,
                boolean subtitleOverrideEnabled,
                float subtitleScale,
                int subtitleBottomOffsetDp,
                boolean subtitleHighContrast,
                boolean disableAutoplayPreviews,
                String defaultLaunchTab,
                String customMappingJson,
                List<CustomThemeStore.SavedTheme> savedThemes
        ) {
            this(
                    schemaVersion,
                    blockVideoAds, blockPauseAds, enableCustomTheme, customThemeCss,
                    hideGames, hideClips, hideBillboard, hideNewAndHot, hidePromoRows, hideTopTenRows,
                    autoSkipIntro, autoSkipRecap, autoContinueWatching, postPlayMode,
                    rememberPlayerBrightness, hideContentAdvisory, hidePlayerThumbs,
                    forceHighestBitrate, false, statsForNerds,
                    subtitleOverrideEnabled, subtitleScale, subtitleBottomOffsetDp, subtitleHighContrast,
                    disableAutoplayPreviews, defaultLaunchTab, customMappingJson, savedThemes
            );
        }

        public Snapshot(
                int schemaVersion,
                boolean blockVideoAds,
                boolean blockPauseAds,
                boolean enableCustomTheme,
                String customThemeCss,
                boolean hideGames,
                boolean hideClips,
                boolean hideBillboard,
                boolean hideNewAndHot,
                boolean hidePromoRows,
                boolean hideTopTenRows,
                boolean autoSkipIntro,
                boolean autoSkipRecap,
                boolean autoContinueWatching,
                String postPlayMode,
                boolean rememberPlayerBrightness,
                boolean hideContentAdvisory,
                boolean hidePlayerThumbs,
                boolean forceHighestBitrate,
                boolean playerQualityPicker,
                boolean statsForNerds,
                boolean subtitleOverrideEnabled,
                float subtitleScale,
                int subtitleBottomOffsetDp,
                boolean subtitleHighContrast,
                boolean disableAutoplayPreviews,
                String defaultLaunchTab,
                String customMappingJson,
                List<CustomThemeStore.SavedTheme> savedThemes
        ) {
            this(
                    schemaVersion,
                    blockVideoAds, blockPauseAds, enableCustomTheme, customThemeCss,
                    hideGames, hideClips, hideBillboard, hideNewAndHot, hidePromoRows, hideTopTenRows,
                    autoSkipIntro, autoSkipRecap, autoContinueWatching, postPlayMode,
                    rememberPlayerBrightness, hideContentAdvisory, hidePlayerThumbs,
                    forceHighestBitrate, playerQualityPicker, statsForNerds, false,
                    subtitleOverrideEnabled, subtitleScale, subtitleBottomOffsetDp, subtitleHighContrast,
                    disableAutoplayPreviews, defaultLaunchTab, customMappingJson, savedThemes
            );
        }

        public Snapshot(
                int schemaVersion,
                boolean blockVideoAds,
                boolean blockPauseAds,
                boolean enableCustomTheme,
                String customThemeCss,
                boolean hideGames,
                boolean hideClips,
                boolean hideBillboard,
                boolean hideNewAndHot,
                boolean hidePromoRows,
                boolean hideTopTenRows,
                boolean autoSkipIntro,
                boolean autoSkipRecap,
                boolean autoContinueWatching,
                String postPlayMode,
                boolean rememberPlayerBrightness,
                boolean hideContentAdvisory,
                boolean hidePlayerThumbs,
                boolean forceHighestBitrate,
                boolean playerQualityPicker,
                boolean statsForNerds,
                boolean disableForcedSubtitles,
                boolean subtitleOverrideEnabled,
                float subtitleScale,
                int subtitleBottomOffsetDp,
                boolean subtitleHighContrast,
                boolean disableAutoplayPreviews,
                String defaultLaunchTab,
                String customMappingJson,
                List<CustomThemeStore.SavedTheme> savedThemes
        ) {
            this.schemaVersion = schemaVersion;
            this.blockVideoAds = blockVideoAds;
            this.blockPauseAds = blockPauseAds;
            this.enableCustomTheme = enableCustomTheme;
            this.customThemeCss = customThemeCss != null ? customThemeCss : "";
            this.hideGames = hideGames;
            this.hideClips = hideClips;
            this.hideBillboard = hideBillboard;
            this.hideNewAndHot = hideNewAndHot;
            this.hidePromoRows = hidePromoRows;
            this.hideTopTenRows = hideTopTenRows;
            this.autoSkipIntro = autoSkipIntro;
            this.autoSkipRecap = autoSkipRecap;
            this.autoContinueWatching = autoContinueWatching;
            this.postPlayMode = NetflixQolEngine.normalizePostPlayMode(postPlayMode);
            this.rememberPlayerBrightness = rememberPlayerBrightness;
            this.hideContentAdvisory = hideContentAdvisory;
            this.hidePlayerThumbs = hidePlayerThumbs;
            this.forceHighestBitrate = forceHighestBitrate;
            this.playerQualityPicker = playerQualityPicker;
            this.statsForNerds = statsForNerds;
            this.disableForcedSubtitles = disableForcedSubtitles;
            this.subtitleOverrideEnabled = subtitleOverrideEnabled;
            this.subtitleScale = NetflixQolEngine.clampSubtitleScale(subtitleScale);
            this.subtitleBottomOffsetDp =
                    NetflixQolEngine.clampSubtitleOffsetDp(subtitleBottomOffsetDp);
            this.subtitleHighContrast = subtitleHighContrast;
            this.disableAutoplayPreviews = disableAutoplayPreviews;
            this.defaultLaunchTab = NetflixQolEngine.normalizeDefaultLaunchTab(defaultLaunchTab);
            this.customMappingJson = customMappingJson != null ? customMappingJson : "";
            this.savedThemes = savedThemes != null
                    ? Collections.unmodifiableList(new ArrayList<>(savedThemes))
                    : Collections.emptyList();
        }

        public String toJson() {
            return ScarletBackup.toJson(this);
        }
    }

    public static final class ParseResult {
        public final Snapshot snapshot;
        public final String error;

        private ParseResult(Snapshot snapshot, String error) {
            this.snapshot = snapshot;
            this.error = error;
        }

        public boolean isValid() {
            return snapshot != null && error == null;
        }

        static ParseResult ok(Snapshot snapshot) {
            return new ParseResult(snapshot, null);
        }

        static ParseResult error(String error) {
            return new ParseResult(null, error);
        }
    }

    private ScarletBackup() {
        throw new AssertionError("No instances");
    }

    /** Captures a {@link Snapshot} from remote preferences and local custom theme storage. */
    public static Snapshot captureFrom(
            SharedPreferences remotePrefs,
            List<CustomThemeStore.SavedTheme> savedThemes
    ) {
        if (remotePrefs == null) {
            return new Snapshot(
                    CURRENT_SCHEMA_VERSION,
                    false, false, false, "",
                    false, false, false, false, false, false,
                    false, false, false, ScarletConfig.POST_PLAY_DEFAULT,
                    false, false, false,
                    false, false, false, false,
                    false,
                    NetflixQolEngine.DEFAULT_SUBTITLE_SCALE,
                    NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP,
                    false,
                    false, ScarletConfig.LAUNCH_TAB_DEFAULT,
                    "",
                    savedThemes
            );
        }
        return new Snapshot(
                CURRENT_SCHEMA_VERSION,
                remotePrefs.getBoolean(ScarletConfig.PREF_BLOCK_VIDEO_ADS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_BLOCK_PAUSE_ADS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_ENABLE_CUSTOM_THEME, false),
                remotePrefs.getString(ScarletConfig.PREF_CUSTOM_THEME_CSS, ""),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_GAMES, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_CLIPS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_BILLBOARD, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_NEW_AND_HOT, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_PROMO_ROWS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_TOP_TEN_ROWS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_AUTO_SKIP_INTRO, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_AUTO_SKIP_RECAP, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_AUTO_CONTINUE_WATCHING, false),
                remotePrefs.getString(
                        ScarletConfig.PREF_POST_PLAY_MODE, ScarletConfig.POST_PLAY_DEFAULT),
                remotePrefs.getBoolean(ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_CONTENT_ADVISORY, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_HIDE_PLAYER_THUMBS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_FORCE_HIGHEST_BITRATE, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_PLAYER_QUALITY_PICKER, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_STATS_FOR_NERDS, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_DISABLE_FORCED_SUBTITLES, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED, false),
                remotePrefs.getFloat(
                        ScarletConfig.PREF_SUBTITLE_SCALE,
                        NetflixQolEngine.DEFAULT_SUBTITLE_SCALE),
                remotePrefs.getInt(
                        ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP,
                        NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP),
                remotePrefs.getBoolean(ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST, false),
                remotePrefs.getBoolean(ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS, false),
                remotePrefs.getString(
                        ScarletConfig.PREF_DEFAULT_LAUNCH_TAB, ScarletConfig.LAUNCH_TAB_DEFAULT),
                "",
                savedThemes
        );
    }

    /** Restores a validated {@link Snapshot} into remote preferences and custom theme store. */
    public static void applyTo(Snapshot snapshot, SharedPreferences remotePrefs, Context context) {
        if (snapshot == null) {
            return;
        }
        if (remotePrefs != null) {
            SharedPreferences.Editor editor = remotePrefs.edit()
                    .putBoolean(ScarletConfig.PREF_BLOCK_VIDEO_ADS, snapshot.blockVideoAds)
                    .putBoolean(ScarletConfig.PREF_BLOCK_PAUSE_ADS, snapshot.blockPauseAds)
                    .putBoolean(ScarletConfig.PREF_ENABLE_CUSTOM_THEME, snapshot.enableCustomTheme)
                    .putString(ScarletConfig.PREF_CUSTOM_THEME_CSS, snapshot.customThemeCss)
                    .putBoolean(ScarletConfig.PREF_HIDE_GAMES, snapshot.hideGames)
                    .putBoolean(ScarletConfig.PREF_HIDE_CLIPS, snapshot.hideClips)
                    .putBoolean(ScarletConfig.PREF_HIDE_BILLBOARD, snapshot.hideBillboard)
                    .putBoolean(ScarletConfig.PREF_HIDE_NEW_AND_HOT, snapshot.hideNewAndHot)
                    .putBoolean(ScarletConfig.PREF_HIDE_PROMO_ROWS, snapshot.hidePromoRows)
                    .putBoolean(ScarletConfig.PREF_HIDE_TOP_TEN_ROWS, snapshot.hideTopTenRows)
                    .putBoolean(ScarletConfig.PREF_AUTO_SKIP_INTRO, snapshot.autoSkipIntro)
                    .putBoolean(ScarletConfig.PREF_AUTO_SKIP_RECAP, snapshot.autoSkipRecap)
                    .putBoolean(
                            ScarletConfig.PREF_AUTO_CONTINUE_WATCHING,
                            snapshot.autoContinueWatching)
                    .putString(ScarletConfig.PREF_POST_PLAY_MODE, snapshot.postPlayMode)
                    .putBoolean(
                            ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS,
                            snapshot.rememberPlayerBrightness)
                    .putBoolean(
                            ScarletConfig.PREF_HIDE_CONTENT_ADVISORY,
                            snapshot.hideContentAdvisory)
                    .putBoolean(
                            ScarletConfig.PREF_HIDE_PLAYER_THUMBS,
                            snapshot.hidePlayerThumbs)
                    .putBoolean(
                            ScarletConfig.PREF_FORCE_HIGHEST_BITRATE,
                            snapshot.forceHighestBitrate)
                    .putBoolean(
                            ScarletConfig.PREF_PLAYER_QUALITY_PICKER,
                            snapshot.playerQualityPicker)
                    .putBoolean(
                            ScarletConfig.PREF_STATS_FOR_NERDS,
                            snapshot.statsForNerds)
                    .putBoolean(
                            ScarletConfig.PREF_DISABLE_FORCED_SUBTITLES,
                            snapshot.disableForcedSubtitles)
                    .putBoolean(
                            ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED,
                            snapshot.subtitleOverrideEnabled)
                    .putFloat(ScarletConfig.PREF_SUBTITLE_SCALE, snapshot.subtitleScale)
                    .putInt(
                            ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP,
                            snapshot.subtitleBottomOffsetDp)
                    .putBoolean(
                            ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST,
                            snapshot.subtitleHighContrast)
                    .putBoolean(
                            ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS,
                            snapshot.disableAutoplayPreviews)
                    .putString(
                            ScarletConfig.PREF_DEFAULT_LAUNCH_TAB, snapshot.defaultLaunchTab);
            editor.apply();
        }
        if (context != null && !snapshot.savedThemes.isEmpty()) {
            CustomThemeStore store = new CustomThemeStore(context);
            for (CustomThemeStore.SavedTheme theme : snapshot.savedThemes) {
                store.save(theme);
            }
        }
    }

    /** Formats a {@link Snapshot} as pretty-printed Schema v1 {@code .scarlet.json}. */
    public static String toJson(Snapshot s) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n");
        sb.append("  \"schemaVersion\": ").append(CURRENT_SCHEMA_VERSION).append(",\n");
        sb.append("  \"format\": \"project-scarlet-backup\",\n");
        sb.append("  \"settings\": {\n");
        appendBoolField(sb, "blockVideoAds", s.blockVideoAds, true);
        appendBoolField(sb, "blockPauseAds", s.blockPauseAds, true);
        appendBoolField(sb, "enableCustomTheme", s.enableCustomTheme, true);
        appendStringField(sb, "customThemeCss", s.customThemeCss, true);
        appendBoolField(sb, "hideGames", s.hideGames, true);
        appendBoolField(sb, "hideClips", s.hideClips, true);
        appendBoolField(sb, "hideBillboard", s.hideBillboard, true);
        appendBoolField(sb, "hideNewAndHot", s.hideNewAndHot, true);
        appendBoolField(sb, "hidePromoRows", s.hidePromoRows, true);
        appendBoolField(sb, "hideTopTenRows", s.hideTopTenRows, true);
        appendBoolField(sb, "autoSkipIntro", s.autoSkipIntro, true);
        appendBoolField(sb, "autoSkipRecap", s.autoSkipRecap, true);
        appendBoolField(sb, "autoContinueWatching", s.autoContinueWatching, true);
        appendStringField(sb, "postPlayMode", s.postPlayMode, true);
        appendBoolField(sb, "rememberPlayerBrightness", s.rememberPlayerBrightness, true);
        appendBoolField(sb, "hideContentAdvisory", s.hideContentAdvisory, true);
        appendBoolField(sb, "hidePlayerThumbs", s.hidePlayerThumbs, true);
        appendBoolField(sb, "forceHighestBitrate", s.forceHighestBitrate, true);
        appendBoolField(sb, "playerQualityPicker", s.playerQualityPicker, true);
        appendBoolField(sb, "statsForNerds", s.statsForNerds, true);
        appendBoolField(sb, "disableForcedSubtitles", s.disableForcedSubtitles, true);
        appendBoolField(sb, "subtitleOverrideEnabled", s.subtitleOverrideEnabled, true);
        sb.append("    \"subtitleScale\": ")
                .append(String.format(Locale.US, "%.2f", s.subtitleScale))
                .append(",\n");
        sb.append("    \"subtitleBottomOffsetDp\": ")
                .append(s.subtitleBottomOffsetDp)
                .append(",\n");
        appendBoolField(sb, "subtitleHighContrast", s.subtitleHighContrast, true);
        appendBoolField(sb, "disableAutoplayPreviews", s.disableAutoplayPreviews, true);
        appendStringField(sb, "defaultLaunchTab", s.defaultLaunchTab, false);
        sb.append("  },\n");

        sb.append("  \"savedThemes\": [");
        if (!s.savedThemes.isEmpty()) {
            sb.append('\n');
            for (int i = 0; i < s.savedThemes.size(); i++) {
                CustomThemeStore.SavedTheme t = s.savedThemes.get(i);
                sb.append("    {\n");
                sb.append("      \"id\": ").append(quote(t.id)).append(",\n");
                sb.append("      \"name\": ").append(quote(t.name)).append(",\n");
                sb.append("      \"basePresetId\": ").append(quote(t.basePresetId)).append(",\n");
                sb.append("      \"css\": ").append(quote(t.css)).append(",\n");
                sb.append("      \"updatedAtMs\": ").append(t.updatedAtMs).append('\n');
                sb.append("    }");
                if (i + 1 < s.savedThemes.size()) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            sb.append("  ");
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /** Parses and strictly validates a {@code .scarlet.json} backup payload. */
    @SuppressWarnings("unchecked")
    public static ParseResult parseJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return ParseResult.error("Backup file is empty.");
        }
        final Object parsed;
        try {
            parsed = new SimpleJsonParser(json).parse();
        } catch (IllegalArgumentException error) {
            return ParseResult.error("Invalid backup JSON: " + error.getMessage());
        }
        if (!(parsed instanceof Map)) {
            return ParseResult.error("Backup root must be a JSON object.");
        }
        Map<String, Object> root = (Map<String, Object>) parsed;
        Long schema = asLong(root.get("schemaVersion"));
        if (schema == null || schema != CURRENT_SCHEMA_VERSION) {
            return ParseResult.error("Unsupported backup schemaVersion (expected "
                    + CURRENT_SCHEMA_VERSION + ").");
        }
        Object rawSettings = root.get("settings");
        if (!(rawSettings instanceof Map)) {
            return ParseResult.error("Backup is missing required 'settings' object.");
        }
        Map<String, Object> settings = (Map<String, Object>) rawSettings;

        String customThemeCss = asString(settings.get("customThemeCss"), "");
        if (!customThemeCss.trim().isEmpty()) {
            ScarletThemeCss.ParseResult cssCheck = ScarletThemeCss.parse(customThemeCss);
            if (!cssCheck.isValid()) {
                return ParseResult.error("Backup customThemeCss is invalid.");
            }
        }

        // Older backups may contain customMappingJson. It is intentionally ignored:
        // runtime targets are discovered from the installed Netflix APK and are never imported.
        String customMappingJson = "";

        List<CustomThemeStore.SavedTheme> themes = new ArrayList<>();
        Object rawThemes = root.get("savedThemes");
        if (rawThemes instanceof List) {
            for (Object item : (List<?>) rawThemes) {
                if (!(item instanceof Map)) {
                    continue;
                }
                Map<String, Object> tm = (Map<String, Object>) item;
                String id = asString(tm.get("id"), "").trim();
                String name = asString(tm.get("name"), "").trim();
                String css = asString(tm.get("css"), "");
                if (id.isEmpty() || name.isEmpty()) {
                    continue;
                }
                String basePresetId = asString(tm.get("basePresetId"), "");
                Long updated = asLong(tm.get("updatedAtMs"));
                themes.add(new CustomThemeStore.SavedTheme(
                        id, name, basePresetId, css, updated != null ? updated : 0L));
            }
        }

        Snapshot snapshot = new Snapshot(
                CURRENT_SCHEMA_VERSION,
                asBoolean(settings.get("blockVideoAds"), false),
                asBoolean(settings.get("blockPauseAds"), false),
                asBoolean(settings.get("enableCustomTheme"), false),
                customThemeCss,
                asBoolean(settings.get("hideGames"), false),
                asBoolean(settings.get("hideClips"), false),
                asBoolean(settings.get("hideBillboard"), false),
                asBoolean(settings.get("hideNewAndHot"), false),
                asBoolean(settings.get("hidePromoRows"), false),
                asBoolean(settings.get("hideTopTenRows"), false),
                asBoolean(settings.get("autoSkipIntro"), false),
                asBoolean(settings.get("autoSkipRecap"), false),
                asBoolean(settings.get("autoContinueWatching"), false),
                asString(settings.get("postPlayMode"), ScarletConfig.POST_PLAY_DEFAULT),
                asBoolean(settings.get("rememberPlayerBrightness"), false),
                asBoolean(settings.get("hideContentAdvisory"), false),
                asBoolean(settings.get("hidePlayerThumbs"), false),
                asBoolean(settings.get("forceHighestBitrate"), false),
                asBoolean(settings.get("playerQualityPicker"), false),
                asBoolean(settings.get("statsForNerds"), false),
                asBoolean(settings.get("disableForcedSubtitles"), false),
                asBoolean(settings.get("subtitleOverrideEnabled"), false),
                asFloat(settings.get("subtitleScale"), NetflixQolEngine.DEFAULT_SUBTITLE_SCALE),
                asInt(
                        settings.get("subtitleBottomOffsetDp"),
                        NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP),
                asBoolean(settings.get("subtitleHighContrast"), false),
                asBoolean(settings.get("disableAutoplayPreviews"), false),
                asString(settings.get("defaultLaunchTab"), ScarletConfig.LAUNCH_TAB_DEFAULT),
                customMappingJson,
                themes
        );
        return ParseResult.ok(snapshot);
    }

    private static void appendBoolField(StringBuilder sb, String key, boolean val, boolean comma) {
        sb.append("    ").append(quote(key)).append(": ").append(val);
        if (comma) {
            sb.append(',');
        }
        sb.append('\n');
    }

    private static void appendStringField(StringBuilder sb, String key, String val, boolean comma) {
        sb.append("    ").append(quote(key)).append(": ").append(quote(val != null ? val : ""));
        if (comma) {
            sb.append(',');
        }
        sb.append('\n');
    }

    static String quote(String raw) {
        String s = raw != null ? raw : "";
        StringBuilder out = new StringBuilder(s.length() + 8);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\b':
                    out.append("\\b");
                    break;
                case '\f':
                    out.append("\\f");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        out.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
        return out.toString();
    }

    static boolean asBoolean(Object obj, boolean fallback) {
        return obj instanceof Boolean ? (Boolean) obj : fallback;
    }

    static String asString(Object obj, String fallback) {
        return obj instanceof String ? (String) obj : fallback;
    }

    static Long asLong(Object obj) {
        if (obj instanceof Long) {
            return (Long) obj;
        }
        if (obj instanceof Integer) {
            return ((Integer) obj).longValue();
        }
        if (obj instanceof Double) {
            double d = (Double) obj;
            if (!Double.isNaN(d) && !Double.isInfinite(d) && Math.floor(d) == d) {
                return (long) d;
            }
        }
        return null;
    }

    static int asInt(Object obj, int fallback) {
        Long l = asLong(obj);
        return l != null ? l.intValue() : fallback;
    }

    static float asFloat(Object obj, float fallback) {
        if (obj instanceof Number) {
            return ((Number) obj).floatValue();
        }
        return fallback;
    }

    /** Minimal RFC 8259 JSON parser used by backup import. */
    static final class SimpleJsonParser {
        private final String input;
        private int pos;

        SimpleJsonParser(String input) {
            this.input = input;
        }

        Object parse() {
            skipWs();
            Object value = parseValue();
            skipWs();
            if (pos != input.length()) {
                throw new IllegalArgumentException("Unexpected trailing character at index " + pos);
            }
            return value;
        }

        private Object parseValue() {
            skipWs();
            if (pos >= input.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = input.charAt(pos);
            switch (c) {
                case '{':
                    return parseObject();
                case '[':
                    return parseArray();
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
                    throw new IllegalArgumentException("Unexpected token '" + c + "' at " + pos);
            }
        }

        private Map<String, Object> parseObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (!peek('"')) {
                    throw new IllegalArgumentException("Expected string key at " + pos);
                }
                String key = parseString();
                skipWs();
                if (!peek(':')) {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("Expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("Expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= input.length()) {
                        throw new IllegalArgumentException("Unterminated escape sequence");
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
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException("Short unicode escape");
                            }
                            int code = Integer.parseInt(input.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Bad escape \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            while (pos < input.length() && Character.isDigit(input.charAt(pos))) {
                pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                while (pos < input.length() && Character.isDigit(input.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                while (pos < input.length() && Character.isDigit(input.charAt(pos))) {
                    pos++;
                }
            }
            String token = input.substring(start, pos);
            try {
                return isFloat ? Double.parseDouble(token) : Long.parseLong(token);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("Invalid number: " + token);
            }
        }

        private void expectLiteral(String lit) {
            if (!input.startsWith(lit, pos)) {
                throw new IllegalArgumentException("Expected '" + lit + "' at " + pos);
            }
            pos += lit.length();
        }

        private boolean peek(char c) {
            return pos < input.length() && input.charAt(pos) == c;
        }

        private void skipWs() {
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }
    }
}
