package dev.projectscarlet.hooks;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.accessibility.CaptioningManager;
import android.widget.TextView;

import dev.projectscarlet.ScarletConfig;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runtime Quality-of-Life (QoL) automation & viewing comfort engine for Netflix.
 *
 * <p>Architecture notes for zero cold-start impact:
 * <ul>
 *   <li>NEVER hooks hot boot-classpath methods like {@code View.setVisibility},
 *       {@code TextView.setText}, or {@code Window.setAttributes} (which can trigger
 *       ART/LSPlant deoptimization stalls or splash black screens on Android 14–16).</li>
 *   <li>Core lifecycle uses ONLY {@link Activity#onResume} and {@link Activity#onPause}
 *       plus a lightweight main-thread player view scan that runs <b>exclusively while a
 *       video player Activity is visibly resumed</b> and stops immediately on pause.</li>
 *   <li>Optional {@link CaptioningManager} and browse preview hooks are installed lazily
 *       ONLY when their specific toggles are enabled, and unhooked immediately when off.</li>
 * </ul>
 */
public final class NetflixQolEngine {
    private static final String TAG = "ProjectScarlet";
    private static final String LOCAL_STATE_PREFS = "scarlet_qol_state";
    private static final String KEY_SAVED_BRIGHTNESS = "saved_player_brightness";
    private static final int MAX_LOG_EVENTS = 200;
    private static final long PLAYER_SCAN_INTERVAL_MS = 450L;
    private static final long ACTION_CLICK_DELAY_MS = 250L;
    private static final long ACTION_COOLDOWN_MS = 2500L;
    private static final long BRIGHTNESS_RESTORE_GRACE_MS = 1800L;
    private static final long LAUNCH_TAB_DELAY_MS = 500L;
    private static final float EXO_DEFAULT_FRACTIONAL_TEXT_SIZE = 0.0533f;
    private static final String PLAYER_EXTRAS_CLASS =
            "com.netflix.mediaclient.ui.player.PlayerExtras";
    private static final int MAX_CLICKABLE_ANCESTOR_HOPS = 4;
    private static final int MAX_VIEW_SCAN_DEPTH = 16;
    private static final int MAX_VIEW_SCAN_NODES = 220;
    private static final int MAX_COMPOSE_SCAN_NODES = 140;

    public static final float MIN_SUBTITLE_SCALE = 0.75f;
    public static final float MAX_SUBTITLE_SCALE = 1.75f;
    public static final float DEFAULT_SUBTITLE_SCALE = 1.0f;
    public static final int MIN_SUBTITLE_OFFSET_DP = 0;
    public static final int MAX_SUBTITLE_OFFSET_DP = 96;
    public static final int DEFAULT_SUBTITLE_OFFSET_DP = 0;

    /** Classification of automated Netflix player UI actions. */
    public enum PlayerActionKind {
        SKIP_INTRO,
        SKIP_RECAP,
        CONTINUE_WATCHING,
        NEXT_EPISODE,
        WATCH_CREDITS
    }

    /** Immutable snapshot of all Phase 1–3 QoL preferences (all default-disabled). */
    public static final class Config {
        public static final Config EMPTY = new Config(
                false,
                false,
                false,
                ScarletConfig.POST_PLAY_DEFAULT,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                DEFAULT_SUBTITLE_SCALE,
                DEFAULT_SUBTITLE_OFFSET_DP,
                false,
                false,
                ScarletConfig.LAUNCH_TAB_DEFAULT
        );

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

        public Config(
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
                String defaultLaunchTab
        ) {
            this(
                    autoSkipIntro,
                    autoSkipRecap,
                    autoContinueWatching,
                    postPlayMode,
                    rememberPlayerBrightness,
                    hideContentAdvisory,
                    false,
                    false,
                    false,
                    subtitleOverrideEnabled,
                    subtitleScale,
                    subtitleBottomOffsetDp,
                    subtitleHighContrast,
                    disableAutoplayPreviews,
                    defaultLaunchTab
            );
        }

        public Config(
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
                String defaultLaunchTab
        ) {
            this(
                    autoSkipIntro,
                    autoSkipRecap,
                    autoContinueWatching,
                    postPlayMode,
                    rememberPlayerBrightness,
                    hideContentAdvisory,
                    hidePlayerThumbs,
                    false,
                    false,
                    subtitleOverrideEnabled,
                    subtitleScale,
                    subtitleBottomOffsetDp,
                    subtitleHighContrast,
                    disableAutoplayPreviews,
                    defaultLaunchTab
            );
        }

        public Config(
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
                String defaultLaunchTab
        ) {
            this(
                    autoSkipIntro,
                    autoSkipRecap,
                    autoContinueWatching,
                    postPlayMode,
                    rememberPlayerBrightness,
                    hideContentAdvisory,
                    hidePlayerThumbs,
                    forceHighestBitrate,
                    false,
                    statsForNerds,
                    subtitleOverrideEnabled,
                    subtitleScale,
                    subtitleBottomOffsetDp,
                    subtitleHighContrast,
                    disableAutoplayPreviews,
                    defaultLaunchTab
            );
        }

        public Config(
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
                String defaultLaunchTab
        ) {
            this(
                    autoSkipIntro,
                    autoSkipRecap,
                    autoContinueWatching,
                    postPlayMode,
                    rememberPlayerBrightness,
                    hideContentAdvisory,
                    hidePlayerThumbs,
                    forceHighestBitrate,
                    playerQualityPicker,
                    statsForNerds,
                    false,
                    subtitleOverrideEnabled,
                    subtitleScale,
                    subtitleBottomOffsetDp,
                    subtitleHighContrast,
                    disableAutoplayPreviews,
                    defaultLaunchTab
            );
        }

        public Config(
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
                String defaultLaunchTab
        ) {
            this.autoSkipIntro = autoSkipIntro;
            this.autoSkipRecap = autoSkipRecap;
            this.autoContinueWatching = autoContinueWatching;
            this.postPlayMode = normalizePostPlayMode(postPlayMode);
            this.rememberPlayerBrightness = rememberPlayerBrightness;
            this.hideContentAdvisory = hideContentAdvisory;
            this.hidePlayerThumbs = hidePlayerThumbs;
            this.forceHighestBitrate = forceHighestBitrate;
            this.playerQualityPicker = playerQualityPicker;
            this.statsForNerds = statsForNerds;
            this.disableForcedSubtitles = disableForcedSubtitles;
            this.subtitleOverrideEnabled = subtitleOverrideEnabled;
            this.subtitleScale = clampSubtitleScale(subtitleScale);
            this.subtitleBottomOffsetDp = clampSubtitleOffsetDp(subtitleBottomOffsetDp);
            this.subtitleHighContrast = subtitleHighContrast;
            this.disableAutoplayPreviews = disableAutoplayPreviews;
            this.defaultLaunchTab = normalizeDefaultLaunchTab(defaultLaunchTab);
        }

        public boolean anyPlayerAutomationEnabled() {
            return autoSkipIntro
                    || autoSkipRecap
                    || autoContinueWatching
                    || !ScarletConfig.POST_PLAY_DEFAULT.equals(postPlayMode);
        }

        public boolean anyPlayerOverlayEnabled() {
            return statsForNerds || playerQualityPicker;
        }

        public boolean needsPlayerScanLoop() {
            return anyPlayerAutomationEnabled()
                    || rememberPlayerBrightness
                    || hideContentAdvisory
                    || subtitleOverrideEnabled;
        }

        public boolean anyEnabled() {
            return anyPlayerAutomationEnabled()
                    || rememberPlayerBrightness
                    || hideContentAdvisory
                    || hidePlayerThumbs
                    || forceHighestBitrate
                    || playerQualityPicker
                    || statsForNerds
                    || disableForcedSubtitles
                    || subtitleOverrideEnabled
                    || disableAutoplayPreviews
                    || isCustomLaunchTabEnabled();
        }

        public boolean isCustomLaunchTabEnabled() {
            return ScarletConfig.LAUNCH_TAB_SEARCH.equals(defaultLaunchTab)
                    || ScarletConfig.LAUNCH_TAB_MY_NETFLIX.equals(defaultLaunchTab);
        }

        public int activeFeatureCount() {
            int count = 0;
            if (autoSkipIntro) count++;
            if (autoSkipRecap) count++;
            if (autoContinueWatching) count++;
            if (!ScarletConfig.POST_PLAY_DEFAULT.equals(postPlayMode)) count++;
            if (rememberPlayerBrightness) count++;
            if (hideContentAdvisory) count++;
            if (hidePlayerThumbs) count++;
            if (forceHighestBitrate) count++;
            if (playerQualityPicker) count++;
            if (statsForNerds) count++;
            if (disableForcedSubtitles) count++;
            if (subtitleOverrideEnabled) count++;
            if (disableAutoplayPreviews) count++;
            if (isCustomLaunchTabEnabled()) count++;
            return count;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Config)) {
                return false;
            }
            Config that = (Config) other;
            return autoSkipIntro == that.autoSkipIntro
                    && autoSkipRecap == that.autoSkipRecap
                    && autoContinueWatching == that.autoContinueWatching
                    && Objects.equals(postPlayMode, that.postPlayMode)
                    && rememberPlayerBrightness == that.rememberPlayerBrightness
                    && hideContentAdvisory == that.hideContentAdvisory
                    && hidePlayerThumbs == that.hidePlayerThumbs
                    && forceHighestBitrate == that.forceHighestBitrate
                    && playerQualityPicker == that.playerQualityPicker
                    && statsForNerds == that.statsForNerds
                    && disableForcedSubtitles == that.disableForcedSubtitles
                    && subtitleOverrideEnabled == that.subtitleOverrideEnabled
                    && Float.compare(subtitleScale, that.subtitleScale) == 0
                    && subtitleBottomOffsetDp == that.subtitleBottomOffsetDp
                    && subtitleHighContrast == that.subtitleHighContrast
                    && disableAutoplayPreviews == that.disableAutoplayPreviews
                    && Objects.equals(defaultLaunchTab, that.defaultLaunchTab);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    autoSkipIntro,
                    autoSkipRecap,
                    autoContinueWatching,
                    postPlayMode,
                    rememberPlayerBrightness,
                    hideContentAdvisory,
                    hidePlayerThumbs,
                    forceHighestBitrate,
                    playerQualityPicker,
                    statsForNerds,
                    disableForcedSubtitles,
                    subtitleOverrideEnabled,
                    subtitleScale,
                    subtitleBottomOffsetDp,
                    subtitleHighContrast,
                    disableAutoplayPreviews,
                    defaultLaunchTab
            );
        }
    }

    // -------------------------------------------------------------------------
    // Pure-Java policy helpers (directly callable from JVM JUnit 4 tests)
    // -------------------------------------------------------------------------

    public static String normalizePostPlayMode(String raw) {
        if (ScarletConfig.POST_PLAY_AUTO_NEXT.equals(raw)) {
            return ScarletConfig.POST_PLAY_AUTO_NEXT;
        }
        if (ScarletConfig.POST_PLAY_WATCH_CREDITS.equals(raw)) {
            return ScarletConfig.POST_PLAY_WATCH_CREDITS;
        }
        return ScarletConfig.POST_PLAY_DEFAULT;
    }

    public static String normalizeDefaultLaunchTab(String raw) {
        if (ScarletConfig.LAUNCH_TAB_HOME.equals(raw)) {
            return ScarletConfig.LAUNCH_TAB_HOME;
        }
        if (ScarletConfig.LAUNCH_TAB_SEARCH.equals(raw)) {
            return ScarletConfig.LAUNCH_TAB_SEARCH;
        }
        if (ScarletConfig.LAUNCH_TAB_MY_NETFLIX.equals(raw)) {
            return ScarletConfig.LAUNCH_TAB_MY_NETFLIX;
        }
        return ScarletConfig.LAUNCH_TAB_DEFAULT;
    }

    public static float clampSubtitleScale(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return DEFAULT_SUBTITLE_SCALE;
        }
        return Math.max(MIN_SUBTITLE_SCALE, Math.min(MAX_SUBTITLE_SCALE, value));
    }

    public static int clampSubtitleOffsetDp(int value) {
        return Math.max(MIN_SUBTITLE_OFFSET_DP, Math.min(MAX_SUBTITLE_OFFSET_DP, value));
    }

    public static boolean isValidSavedBrightness(float brightness) {
        return !Float.isNaN(brightness)
                && !Float.isInfinite(brightness)
                && brightness >= 0.01f
                && brightness <= 1.0f;
    }

    public static PlayerActionKind classifySkipCreditsType(String skipCreditsTypeString) {
        String norm = normalizeLabel(skipCreditsTypeString);
        if (norm.isEmpty()) {
            return null;
        }
        if ("intro".equals(norm) || norm.contains("skip_intro") || norm.contains("intro")) {
            return PlayerActionKind.SKIP_INTRO;
        }
        if ("recap".equals(norm) || norm.contains("skip_recap") || norm.contains("recap")) {
            return PlayerActionKind.SKIP_RECAP;
        }
        return null;
    }

    public static PlayerActionKind classifyPlayerActionView(
            String text,
            String contentDescription,
            String resEntryName
    ) {
        String normText = normalizeLabel(text);
        String normDesc = normalizeLabel(contentDescription);
        String normRes = normalizeLabel(resEntryName);

        if (matchesSkipIntro(normText)
                || matchesSkipIntro(normDesc)
                || (normRes.contains("skip_intro") && !normRes.contains("recap"))) {
            return PlayerActionKind.SKIP_INTRO;
        }
        if (matchesSkipRecap(normText)
                || matchesSkipRecap(normDesc)
                || normRes.contains("skip_recap")) {
            return PlayerActionKind.SKIP_RECAP;
        }
        if (matchesContinueWatchingPromptButton(normText)
                || matchesContinueWatchingPromptButton(normDesc)
                || normRes.contains("interrupter_continue")
                || normRes.contains("still_watching_continue")) {
            return PlayerActionKind.CONTINUE_WATCHING;
        }
        if (matchesPostPlayNextButton(normText)
                || matchesPostPlayNextButton(normDesc)
                || normRes.contains("postplay_next")
                || normRes.contains("post_play_next")
                || normRes.equals("next_episode_button")) {
            return PlayerActionKind.NEXT_EPISODE;
        }
        if (matchesWatchCreditsButton(normText)
                || matchesWatchCreditsButton(normDesc)
                || normRes.contains("watch_credits")
                || normRes.contains("postplay_watch_credits")) {
            return PlayerActionKind.WATCH_CREDITS;
        }
        return null;
    }

    public static boolean shouldTriggerPlayerAction(PlayerActionKind action, Config config) {
        if (action == null || config == null) {
            return false;
        }
        switch (action) {
            case SKIP_INTRO:
                return config.autoSkipIntro;
            case SKIP_RECAP:
                return config.autoSkipRecap;
            case CONTINUE_WATCHING:
                return config.autoContinueWatching;
            case NEXT_EPISODE:
                return ScarletConfig.POST_PLAY_AUTO_NEXT.equals(config.postPlayMode);
            case WATCH_CREDITS:
                return ScarletConfig.POST_PLAY_WATCH_CREDITS.equals(config.postPlayMode);
            default:
                return false;
        }
    }

    public static boolean isContentAdvisoryView(String resEntryName, String simpleClassName) {
        String res = normalizeLabel(resEntryName);
        String cls = normalizeLabel(simpleClassName);
        if (res.contains("subtitle")
                || res.contains("caption")
                || res.contains("video")
                || res.contains("player_root")
                || cls.contains("subtitle")
                || cls.contains("caption")) {
            return false;
        }
        return res.contains("content_advisory")
                || res.contains("advisory_view")
                || res.contains("advisory_container")
                || res.contains("maturity_rating")
                || res.equals("advisory")
                || cls.contains("contentadvisory")
                || cls.contains("advisoryview");
    }

    public static boolean isSubtitleContainerView(String resEntryName, String simpleClassName) {
        String res = normalizeLabel(resEntryName);
        String cls = normalizeLabel(simpleClassName);
        if (res.contains("button")
                || res.contains("picker")
                || res.contains("dialog")
                || res.contains("menu")
                || res.contains("setting")) {
            return false;
        }
        return res.contains("subtitle")
                || res.contains("timed_text")
                || res.contains("timedtext")
                || res.contains("caption_overlay")
                || cls.contains("subtitleview")
                || cls.contains("subtitlelayout")
                || cls.contains("timedtext");
    }

    public static boolean matchesLaunchTabTarget(
            String targetTab,
            String text,
            String contentDescription,
            String resEntryName
    ) {
        String normalizedTarget = normalizeDefaultLaunchTab(targetTab);
        String t = normalizeLabel(text);
        String d = normalizeLabel(contentDescription);
        String r = normalizeLabel(resEntryName);

        if (ScarletConfig.LAUNCH_TAB_SEARCH.equals(normalizedTarget)) {
            return "search".equals(t)
                    || "suche".equals(t)
                    || "buscar".equals(t)
                    || "rechercher".equals(t)
                    || "search".equals(d)
                    || "suche".equals(d)
                    || r.contains("tab_search")
                    || r.contains("search_tab");
        }
        if (ScarletConfig.LAUNCH_TAB_MY_NETFLIX.equals(normalizedTarget)) {
            return "my netflix".equals(t)
                    || "mein netflix".equals(t)
                    || "mi netflix".equals(t)
                    || "mon netflix".equals(t)
                    || "my netflix".equals(d)
                    || "mein netflix".equals(d)
                    || r.contains("my_netflix")
                    || r.contains("tab_profile");
        }
        return false;
    }

    public static boolean shouldSuppressBrowsePreview(
            Config config,
            boolean hasResumedActivity,
            boolean isVideoPlayerActivity,
            boolean isInPictureInPicture
    ) {
        return config != null
                && config.disableAutoplayPreviews
                && hasResumedActivity
                && !isVideoPlayerActivity
                && !isInPictureInPicture;
    }

    private static boolean matchesSkipIntro(String label) {
        return "skip intro".equals(label)
                || "intro überspringen".equals(label)
                || "ignorer l'intro".equals(label)
                || "omitir intro".equals(label)
                || "saltar intro".equals(label)
                || "salta intro".equals(label);
    }

    private static boolean matchesSkipRecap(String label) {
        return "skip recap".equals(label)
                || "rückblick überspringen".equals(label)
                || "ignorer le résumé".equals(label)
                || "omitir resumen".equals(label)
                || "saltar resumen".equals(label)
                || "salta riassunto".equals(label);
    }

    private static boolean matchesContinueWatchingPromptButton(String label) {
        return "continue watching".equals(label)
                || "play without asking".equals(label)
                || "weiterschauen".equals(label)
                || "ohne nachfragen abspielen".equals(label)
                || "continuer à regarder".equals(label)
                || "seguir viendo".equals(label);
    }

    private static boolean matchesPostPlayNextButton(String label) {
        return "next episode".equals(label)
                || "watch next episode".equals(label)
                || "nächste folge".equals(label)
                || "épisode suivant".equals(label)
                || "siguiente episodio".equals(label)
                || "prossimo episodio".equals(label);
    }

    private static boolean matchesWatchCreditsButton(String label) {
        return "watch credits".equals(label)
                || "abspann ansehen".equals(label)
                || "regarder le générique".equals(label)
                || "ver créditos".equals(label)
                || "guarda i titoli di coda".equals(label);
    }

    private static String normalizeLabel(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    static NetflixPlaybackStatsHud.StatsData toStatsData(
            NetflixPlaybackAbrController.PlaybackTelemetrySnapshot snap
    ) {
        if (snap == null) {
            return NetflixPlaybackStatsHud.StatsData.EMPTY;
        }
        NetflixPlaybackAbrController.ParsedFormat video = snap.videoFormat;
        NetflixPlaybackAbrController.ParsedFormat audio = snap.audioFormat;
        boolean effectiveForced = snap.selectionMode != null
                ? (snap.selectionMode == NetflixPlaybackAbrController.SelectionMode.HIGHEST
                        || snap.selectionMode == NetflixPlaybackAbrController.SelectionMode.MANUAL)
                : snap.forcedMaxEnabled;
        return new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(snap.hasActiveSession)
                .videoBitrateBps(snap.videoBitrateBps)
                .maxVideoBitrateBps(snap.maxAvailableBitrateBps)
                .aseChosenBitrateBps(snap.aseChosenBitrateBps)
                .videoWidth(video != null ? video.width : 0)
                .videoHeight(video != null ? video.height : 0)
                .maxVideoWidth(snap.maxAvailableWidth)
                .maxVideoHeight(snap.maxAvailableHeight)
                .videoFps(video != null ? video.fps : 0f)
                .videoTrackCount(snap.videoTrackCount)
                .videoMimeType(video != null ? video.mimeType : "")
                .videoCodecs(video != null ? video.codecs : "")
                .audioBitrateBps(audio != null ? audio.bitrate : 0)
                .audioMimeType(audio != null ? audio.mimeType : "")
                .audioCodecs(audio != null ? audio.codecs : "")
                .audioChannels(audio != null ? audio.channels : 0)
                .audioSampleRate(audio != null ? audio.sampleRate : 0)
                .audioLanguage(audio != null ? audio.language : "")
                .bandwidthEstimateBps(snap.bandwidthEstimateBps)
                .bufferedDurationMs(snap.getBufferedDurationMs())
                .isLive(snap.isLive)
                .forcedMaxEnabled(effectiveForced)
                .activelyOverrodeAse(snap.activelyOverrodeAse)
                .bypassedCapKbps(snap.bypassedCapKbps)
                .build();
    }

    static int extractTopBarActionsCount(List<Object> args) {
        if (args == null || args.isEmpty()) {
            return 0;
        }
        if (args.size() > 3 && args.get(3) instanceof Collection) {
            return ((Collection<?>) args.get(3)).size();
        }
        for (Object arg : args) {
            if (arg instanceof Collection) {
                return ((Collection<?>) arg).size();
            }
        }
        return 0;
    }

    static boolean computeStatsControlsVisible(
            List<Object> uiStateArgs,
            boolean hasTopBarSnapshot,
            boolean topBarVisible
    ) {
        if (uiStateArgs == null) {
            return hasTopBarSnapshot && topBarVisible;
        }
        boolean controlsDisplaying = (uiStateArgs.size() > 1 && uiStateArgs.get(1) instanceof Boolean)
                ? (Boolean) uiStateArgs.get(1)
                : topBarVisible;
        boolean controlsLocked = uiStateArgs.size() > 2
                && uiStateArgs.get(2) instanceof Boolean
                && (Boolean) uiStateArgs.get(2);
        boolean isPlayerLoading = uiStateArgs.size() > 20
                && uiStateArgs.get(20) instanceof Boolean
                && (Boolean) uiStateArgs.get(20);
        if (controlsLocked || isPlayerLoading) {
            return false;
        }
        return hasTopBarSnapshot ? (controlsDisplaying && topBarVisible) : controlsDisplaying;
    }

    // -------------------------------------------------------------------------
    // Runtime hook instance state (per-feature lazy hooks; zero hot View hooks)
    // -------------------------------------------------------------------------

    private static final class TopBarStateInfo {
        final boolean visible;
        final int actionsCount;

        TopBarStateInfo(boolean visible, int actionsCount) {
            this.visible = visible;
            this.actionsCount = actionsCount;
        }
    }

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final String apkPath;
    private final NetflixPlaybackAbrController abrController;
    private final NetflixForcedSubtitlesController forcedSubtitlesController;
    private final NetflixPlaybackStatsHud statsHud;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> lifecycleHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> playerUiAutomationHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> topBarStateHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> thumbsHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> advisoryHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> brightnessHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> captioningHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> browsePreviewHandles = new ArrayList<>();
    private final Map<PlayerActionKind, Long> lastActionTriggerMs = new ConcurrentHashMap<>();
    private final Map<View, String> appliedSubtitleStyleStamp = new WeakHashMap<>();
    private final Map<Object, TopBarStateInfo> topBarStateCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicBoolean coldLaunchTabApplied = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean enabled;
    private volatile boolean debugLogging;
    private volatile Config config = Config.EMPTY;
    private volatile NetflixRuntimeTargets runtimeTargets;
    private volatile boolean runtimeTargetsExplicitlySet;
    private volatile WeakReference<Activity> resumedActivityRef = new WeakReference<>(null);
    private volatile boolean playerScanActive;
    private volatile long playerResumeUptimeMs;
    private volatile float lastObservedPlayerBrightness = -1.0f;
    private volatile boolean hasLatestTopBarState;
    private volatile boolean latestTopBarVisible;
    private volatile int latestTopBarActionsCount;

    private final Runnable playerScanTick = new Runnable() {
        @Override
        public void run() {
            if (!enabled || !playerScanActive) {
                return;
            }
            Activity activity = resumedActivityRef.get();
            Config current = config;
            if (activity == null
                    || activity.isFinishing()
                    || activity.isDestroyed()
                    || !isVideoPlayerActivity(activity)
                    || current == null
                    || !current.needsPlayerScanLoop()) {
                playerScanActive = false;
                return;
            }
            try {
                scanPlayerActivity(activity, current);
            } catch (Throwable ignored) {
                // Never disrupt player rendering.
            }
            if (enabled && playerScanActive) {
                mainHandler.postDelayed(this, PLAYER_SCAN_INTERVAL_MS);
            }
        }
    };

    NetflixQolEngine(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    NetflixQolEngine(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixRuntimeTargets profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private NetflixQolEngine(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixRuntimeTargets profile,
            boolean runtimeTargetsExplicitlySet
    ) {
        this.module = module;
        this.classLoader = classLoader;
        this.apkPath = apkPath;
        this.abrController = new NetflixPlaybackAbrController(module);
        this.forcedSubtitlesController = new NetflixForcedSubtitlesController(module);
        this.statsHud = new NetflixPlaybackStatsHud(
                () -> toStatsData(abrController.captureSnapshot()));
        this.statsHud.setQualityController(buildQualityController());
        this.runtimeTargets = profile;
        this.runtimeTargetsExplicitlySet = runtimeTargetsExplicitlySet;
        if (profile != null) {
            this.abrController.setRuntimeTargets(profile);
            this.forcedSubtitlesController.setRuntimeTargets(profile);
        }
    }

    private NetflixPlaybackStatsHud.QualityController buildQualityController() {
        return new NetflixPlaybackStatsHud.QualityController() {
            @Override
            public List<NetflixPlaybackStatsHud.QualityOption> getAvailableTracks() {
                List<NetflixPlaybackAbrController.QualityTrack> raw =
                        abrController.getAvailableVideoTracks();
                if (raw.isEmpty()) {
                    return Collections.emptyList();
                }
                List<NetflixPlaybackStatsHud.QualityOption> out = new ArrayList<>(raw.size());
                for (NetflixPlaybackAbrController.QualityTrack track : raw) {
                    out.add(new NetflixPlaybackStatsHud.QualityOption(
                            track.index,
                            track.width,
                            track.height,
                            track.bitrateBps,
                            track.fps,
                            NetflixPlaybackStatsHud.formatShortCodecFamily(
                                    track.mimeType, track.codecs),
                            track.excluded
                    ));
                }
                return Collections.unmodifiableList(out);
            }

            @Override
            public String getCurrentMode() {
                return abrController.getEffectiveSelectionMode().name();
            }

            @Override
            public int getManualTrackIndex() {
                return abrController.getManualTrackIndex();
            }

            @Override
            public void selectAuto() {
                abrController.setSessionSelection(
                        NetflixPlaybackAbrController.SelectionMode.AUTO, -1);
            }

            @Override
            public void selectHighest() {
                abrController.setSessionSelection(
                        NetflixPlaybackAbrController.SelectionMode.HIGHEST, -1);
            }

            @Override
            public void selectTrack(int index) {
                abrController.setSessionSelection(
                        NetflixPlaybackAbrController.SelectionMode.MANUAL, index);
            }
        };
    }

    synchronized void setDebugLogging(boolean debugLogging) {
        this.debugLogging = debugLogging;
        Config current = config;
        if (enabled && current != null
                && (current.forceHighestBitrate
                        || current.statsForNerds
                        || current.playerQualityPicker)) {
            abrController.reconfigure(
                    current.forceHighestBitrate,
                    current.statsForNerds,
                    current.playerQualityPicker,
                    debugLogging
            );
        }
        if (enabled && current != null && current.disableForcedSubtitles) {
            forcedSubtitlesController.reconfigure(true, debugLogging);
        }
    }

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        this.runtimeTargets = targets;
        this.runtimeTargetsExplicitlySet = true;
        abrController.setRuntimeTargets(targets);
        forcedSubtitlesController.setRuntimeTargets(targets);
        if (enabled) {
            reconcileHooks();
        }
    }

    synchronized void updateConfig(Config nextConfig) {
        Config safe = nextConfig != null ? nextConfig : Config.EMPTY;
        this.config = safe;
        if (safe.anyEnabled()) {
            enabled = true;
            reconcileHooks();
        } else {
            disable();
        }
    }

    synchronized void reconfigure(Config nextConfig, boolean debugLogging) {
        this.debugLogging = debugLogging;
        updateConfig(nextConfig);
    }

    synchronized void enable() {
        enabled = true;
        reconcileHooks();
    }

    synchronized void disable() {
        enabled = false;
        stopPlayerScanLoop();
        unhookAll(lifecycleHandles);
        unhookAll(playerUiAutomationHandles);
        unhookAll(topBarStateHandles);
        unhookAll(thumbsHandles);
        unhookAll(advisoryHandles);
        unhookAll(brightnessHandles);
        unhookAll(captioningHandles);
        unhookAll(browsePreviewHandles);
        abrController.disable();
        forcedSubtitlesController.disable();
        statsHud.setEnabled(false);
        statsHud.setQualityPickerEnabled(false);
        topBarStateCache.clear();
        hasLatestTopBarState = false;
        latestTopBarVisible = false;
        latestTopBarActionsCount = 0;
    }

    private NetflixRuntimeTargets resolveRuntimeTargets() {
        NetflixRuntimeTargets current = runtimeTargets;
        if (current != null) {
            return current;
        }
        if (runtimeTargetsExplicitlySet) {
            return null;
        }
        return null;
    }

    private NetflixRuntimeTargets currentRuntimeTargetsOrNull() {
        NetflixRuntimeTargets current = runtimeTargets;
        return current;
    }

    // -------------------------------------------------------------------------
    // Per-feature lazy hook reconciliation (fail-closed, zero hot View hooks)
    // -------------------------------------------------------------------------

    private synchronized void reconcileHooks() {
        NetflixRuntimeTargets profile = resolveRuntimeTargets();
        Config current = config;
        if (profile == null || current == null || !current.anyEnabled()) {
            if (profile == null && current != null && current.anyEnabled()) {
                debugLog(Log.WARN,
                        "QoL engine refused: Netflix build has no validated runtime targets.");
            }
            disable();
            return;
        }

        // 1. Lightweight Activity lifecycle hooks (ONLY 2 hooks: onResume & onPause)
        if (lifecycleHandles.isEmpty()) {
            List<XposedInterface.HookHandle> pending = new ArrayList<>();
            try {
                installActivityLifecycleHooks(pending);
                lifecycleHandles.addAll(pending);
                debugLog(Log.INFO, "Netflix QoL lifecycle hooks installed ("
                        + lifecycleHandles.size() + " hooks, Netflix " + "runtime-discovered" + ").");
            } catch (Throwable error) {
                unhookAll(pending);
                safeLog(Log.ERROR, "QoL lifecycle installation failed closed: "
                        + error.getClass().getSimpleName());
                return;
            }
        }

        // 2. Native Compose PlayerUiState hooks (Skip Intro/Recap, Interrupter, Post-Play, Advisory, Stats/Quality controls sync)
        if (current.anyPlayerAutomationEnabled()
                || current.hideContentAdvisory
                || current.anyPlayerOverlayEnabled()) {
            if (playerUiAutomationHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installPlayerUiStateHooks(pending, profile);
                    playerUiAutomationHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional PlayerUiState hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!playerUiAutomationHandles.isEmpty()) {
            unhookAll(playerUiAutomationHandles);
        }

        // 3a. Shared PlayerTopBarState hook (coexists cleanly between hidePlayerThumbs, statsForNerds & playerQualityPicker)
        if (current.hidePlayerThumbs || current.anyPlayerOverlayEnabled()) {
            if (topBarStateHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installPlayerTopBarStateHooks(pending, profile);
                    topBarStateHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional PlayerTopBarState hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!topBarStateHandles.isEmpty()) {
            unhookAll(topBarStateHandles);
        }

        // 3b. Native Hide Player Thumbs / Rating hook on NextEpisodeSeamless
        if (current.hidePlayerThumbs) {
            if (thumbsHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installHidePlayerThumbsHooks(pending, profile);
                    thumbsHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional hidePlayerThumbs hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!thumbsHandles.isEmpty()) {
            unhookAll(thumbsHandles);
        }

        // 4. Native Content Advisory hooks (PlayerExtras.isAdvisoryDisabled + ContentAdvisoryState)
        if (current.hideContentAdvisory) {
            if (advisoryHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installPlayerExtrasAdvisoryHooks(pending, profile);
                    advisoryHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional PlayerExtras/ContentAdvisory hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!advisoryHandles.isEmpty()) {
            unhookAll(advisoryHandles);
        }

        // 5. Native Player Brightness hooks (PlayerBrightnessChangedEvent + PlayerStarted + SliderState)
        if (current.rememberPlayerBrightness) {
            if (brightnessHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installPlayerBrightnessHooks(pending, profile);
                    brightnessHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional player brightness hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!brightnessHandles.isEmpty()) {
            unhookAll(brightnessHandles);
        }

        // 6. CaptioningManager hooks ONLY when subtitleOverrideEnabled is ON
        if (current.subtitleOverrideEnabled) {
            if (captioningHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installCaptioningHooks(pending);
                    captioningHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional CaptioningManager hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!captioningHandles.isEmpty()) {
            unhookAll(captioningHandles);
        }

        // 7. Browse preview hooks ONLY when disableAutoplayPreviews is ON
        if (current.disableAutoplayPreviews) {
            if (browsePreviewHandles.isEmpty()) {
                List<XposedInterface.HookHandle> pending = new ArrayList<>();
                try {
                    installBrowsePreviewHooks(pending, profile);
                    browsePreviewHandles.addAll(pending);
                } catch (Throwable error) {
                    unhookAll(pending);
                    debugLog(Log.WARN, "Optional browse preview hooks skipped: "
                            + error.getClass().getSimpleName());
                }
            }
        } else if (!browsePreviewHandles.isEmpty()) {
            unhookAll(browsePreviewHandles);
        }

        // 8. Playback ABR controller (Force Highest Bitrate, Stats telemetry & Quality Picker)
        abrController.reconfigure(
                current.forceHighestBitrate,
                current.statsForNerds,
                current.playerQualityPicker,
                debugLogging
        );

        // 8b. Forced-narrative subtitle suppressor (ExoPlayer TrackSelector boundary)
        forcedSubtitlesController.reconfigure(current.disableForcedSubtitles, debugLogging);

        // 9. Stats for Nerds HUD & Quality Picker overlays
        statsHud.setEnabled(current.statsForNerds);
        statsHud.setQualityPickerEnabled(current.playerQualityPicker);
        if (current.anyPlayerOverlayEnabled()) {
            Activity resumed = resumedActivityRef.get();
            if (resumed != null && isVideoPlayerActivity(resumed)) {
                statsHud.onPlayerActivityResumed(resumed);
            }
        } else {
            topBarStateCache.clear();
            hasLatestTopBarState = false;
            latestTopBarVisible = false;
            latestTopBarActionsCount = 0;
        }
    }

    private void installActivityLifecycleHooks(List<XposedInterface.HookHandle> pending)
            throws NoSuchMethodException {
        Method onResume = Activity.class.getDeclaredMethod("onResume");
        pending.add(module.hook(onResume).intercept(chain -> {
            Object result = chain.proceed();
            Object target = chain.getThisObject();
            if (target instanceof Activity) {
                Activity activity = (Activity) target;
                resumedActivityRef = new WeakReference<>(activity);
                onActivityResumed(activity);
            }
            return result;
        }));

        Method onPause = Activity.class.getDeclaredMethod("onPause");
        pending.add(module.hook(onPause).intercept(chain -> {
            Object target = chain.getThisObject();
            if (target instanceof Activity) {
                Activity activity = (Activity) target;
                Activity current = resumedActivityRef.get();
                if (current == activity) {
                    resumedActivityRef = new WeakReference<>(null);
                    stopPlayerScanLoop();
                }
                if (isVideoPlayerActivity(activity)) {
                    statsHud.onPlayerActivityPaused(activity);
                }
            }
            return chain.proceed();
        }));

        Method onDestroy = Activity.class.getDeclaredMethod("onDestroy");
        pending.add(module.hook(onDestroy).intercept(chain -> {
            Object target = chain.getThisObject();
            if (target instanceof Activity) {
                Activity activity = (Activity) target;
                Activity current = resumedActivityRef.get();
                if (current == activity) {
                    resumedActivityRef = new WeakReference<>(null);
                    stopPlayerScanLoop();
                }
                if (isVideoPlayerActivity(activity)) {
                    statsHud.onPlayerActivityDestroyed(activity);
                }
            }
            return chain.proceed();
        }));
    }

    private void onActivityResumed(Activity activity) {
        Config current = config;
        if (!enabled || current == null || !current.anyEnabled()) {
            return;
        }
        if (isVideoPlayerActivity(activity)) {
            playerResumeUptimeMs = SystemClock.uptimeMillis();
            if (current.anyPlayerOverlayEnabled()) {
                statsHud.onPlayerActivityResumed(activity);
            }
            if (current.rememberPlayerBrightness) {
                restoreSavedPlayerBrightness(activity);
                // Netflix's Compose brightness controller often applies its initial level
                // asynchronously after onResume(); re-apply during the grace window so
                // the user's saved brightness wins cleanly.
                mainHandler.postDelayed(() -> {
                    if (resumedActivityRef.get() == activity && config.rememberPlayerBrightness) {
                        restoreSavedPlayerBrightness(activity);
                    }
                }, 350L);
                mainHandler.postDelayed(() -> {
                    if (resumedActivityRef.get() == activity && config.rememberPlayerBrightness) {
                        restoreSavedPlayerBrightness(activity);
                    }
                }, 900L);
            }
            if (current.needsPlayerScanLoop()) {
                startPlayerScanLoop();
            }
            return;
        }
        stopPlayerScanLoop();
        if (current.isCustomLaunchTabEnabled()
                && !isLaunchSplashContext(activity)
                && !coldLaunchTabApplied.get()) {
            scheduleLaunchTabSelection(activity, current.defaultLaunchTab);
        }
    }

    private void startPlayerScanLoop() {
        playerScanActive = true;
        mainHandler.removeCallbacks(playerScanTick);
        mainHandler.postDelayed(playerScanTick, PLAYER_SCAN_INTERVAL_MS);
    }

    private void stopPlayerScanLoop() {
        playerScanActive = false;
        mainHandler.removeCallbacks(playerScanTick);
    }

    // -------------------------------------------------------------------------
    // Lightweight Player-Only Periodic Scan (Android Views + Jetpack Compose)
    // -------------------------------------------------------------------------

    private void scanPlayerActivity(Activity activity, Config current) {
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }

        // Phase 2: Observe manual brightness changes cleanly AFTER the initial restore grace window
        if (current.rememberPlayerBrightness
                && (SystemClock.uptimeMillis() - playerResumeUptimeMs) >= BRIGHTNESS_RESTORE_GRACE_MS) {
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp != null && isValidSavedBrightness(lp.screenBrightness)) {
                if (Math.abs(lp.screenBrightness - lastObservedPlayerBrightness) >= 0.01f) {
                    lastObservedPlayerBrightness = lp.screenBrightness;
                    savePlayerBrightness(activity, lp.screenBrightness);
                }
            }
        }

        View decor = window.getDecorView();
        if (decor == null) {
            return;
        }
        int[] visited = {0};
        scanPlayerViewTree(decor, current, 0, visited);
    }

    private void scanPlayerViewTree(View node, Config current, int depth, int[] visited) {
        if (node == null
                || depth > MAX_VIEW_SCAN_DEPTH
                || visited[0] >= MAX_VIEW_SCAN_NODES
                || node.getVisibility() != View.VISIBLE) {
            return;
        }
        Object viewTag = node.getTag();
        if (NetflixPlaybackStatsHud.TAG_TOGGLE_BUTTON.equals(viewTag)
                || NetflixPlaybackStatsHud.TAG_STATS_HUD.equals(viewTag)
                || NetflixPlaybackStatsHud.TAG_QUALITY_BUTTON.equals(viewTag)
                || NetflixPlaybackStatsHud.TAG_QUALITY_MENU.equals(viewTag)) {
            return;
        }
        visited[0]++;

        String resName = safeResEntryName(node);
        String simpleClass = node.getClass().getSimpleName();

        // Phase 2: Hide legacy View-based content advisory banner (fallback alongside PlayerExtras hook)
        if (current.hideContentAdvisory && isContentAdvisoryView(resName, simpleClass)) {
            node.setVisibility(View.GONE);
            logBounded("hide_advisory=" + (resName.isEmpty() ? simpleClass : resName));
            return;
        }

        // Phase 2: Subtitle upward bottom offset (legacy ID + structural Netflix 9.94.0 detection)
        if (current.subtitleOverrideEnabled) {
            if (current.subtitleBottomOffsetDp > 0
                    && isSubtitleContainerView(resName, simpleClass)) {
                applySubtitleVerticalOffset(node, current.subtitleBottomOffsetDp);
            }
            if (node instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) node;
                // Structural Netflix 9.94.0 detection: inside PlaylistVideoView (o.jZd),
                // child 0 wraps SurfaceView (o.jZC) and its sibling ViewGroup (o.jZw) holds SubtitleView (o.ktZ).
                if (group.getChildCount() >= 2 && group.getChildCount() <= 4) {
                    boolean hasSurfaceChild = false;
                    for (int i = 0; i < group.getChildCount(); i++) {
                        if (containsDirectSurfaceView(group.getChildAt(i))) {
                            hasSurfaceChild = true;
                            break;
                        }
                    }
                    if (hasSurfaceChild) {
                        for (int i = 0; i < group.getChildCount(); i++) {
                            View sibling = group.getChildAt(i);
                            if (sibling instanceof ViewGroup && !containsDirectSurfaceView(sibling)) {
                                applySubtitleVerticalOffset(sibling, current.subtitleBottomOffsetDp);
                            }
                        }
                    }
                }
                applySubtitleStyleToView(group, current);
            }
        }

        // Phase 1: Skip Intro / Skip Recap / Still Watching / Post-Play Next or Watch Credits
        if (current.anyPlayerAutomationEnabled()) {
            // 1a. Classic Android View / TextView matching
            String text = (node instanceof TextView)
                    ? String.valueOf(((TextView) node).getText())
                    : "";
            CharSequence descSeq = node.getContentDescription();
            String desc = descSeq != null ? descSeq.toString() : "";
            PlayerActionKind kind = classifyPlayerActionView(text, desc, resName);
            if (kind != null && shouldTriggerPlayerAction(kind, current)) {
                triggerPlayerActionOnce(node, kind);
            }

            // 1b. Jetpack Compose virtual semantics tree (Netflix 9.94.0 PlayerRootScreen!)
            AccessibilityNodeProvider provider = node.getAccessibilityNodeProvider();
            if (provider != null) {
                scanComposePlayerActions(node, provider, current);
            }
        }

        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            int count = group.getChildCount();
            for (int i = 0; i < count && visited[0] < MAX_VIEW_SCAN_NODES; i++) {
                scanPlayerViewTree(group.getChildAt(i), current, depth + 1, visited);
            }
        }
    }

    private static boolean containsDirectSurfaceView(View view) {
        if (view instanceof SurfaceView) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = Math.min(group.getChildCount(), 4);
            for (int i = 0; i < count; i++) {
                if (group.getChildAt(i) instanceof SurfaceView) {
                    return true;
                }
            }
        }
        return false;
    }

    private void applySubtitleVerticalOffset(View subtitleContainer, int offsetDp) {
        float density = subtitleContainer.getResources().getDisplayMetrics().density;
        float targetY = offsetDp > 0 ? -(offsetDp * density) : 0.0f;
        if (Math.abs(subtitleContainer.getTranslationY() - targetY) > 0.5f) {
            subtitleContainer.setTranslationY(targetY);
            logBounded("subtitle_offset_dp=" + offsetDp);
        }
    }

    private void applySubtitleStyleToView(ViewGroup candidate, Config current) {
        Method setFractional = findDeclaredOrSuperMethod(
                candidate.getClass(), "setFractionalTextSize", float.class);
        if (setFractional == null) {
            return;
        }
        String stamp = String.format(Locale.US, "%.2f:%b",
                current.subtitleScale, current.subtitleHighContrast);
        if (stamp.equals(appliedSubtitleStyleStamp.get(candidate))) {
            return;
        }
        try {
            Class<?> subtitleBaseClass = setFractional.getDeclaringClass();
            // Disable applyEmbeddedStyles / applyEmbeddedFontSizes booleans on ExoPlayer
            // SubtitleView so Netflix TTML cues actually respect our scale & contrast override.
            for (Field field : subtitleBaseClass.getDeclaredFields()) {
                if (field.getType() == boolean.class) {
                    field.setAccessible(true);
                    field.setBoolean(candidate, false);
                }
            }
            if (current.subtitleHighContrast) {
                applyHighContrastCaptionStyleCompat(candidate, subtitleBaseClass);
            }
            float targetFraction = EXO_DEFAULT_FRACTIONAL_TEXT_SIZE * current.subtitleScale;
            setFractional.setAccessible(true);
            setFractional.invoke(candidate, targetFraction);
            appliedSubtitleStyleStamp.put(candidate, stamp);
            logBounded("subtitle_style_applied=" + stamp);
        } catch (Throwable error) {
            debugLog(Log.WARN, "SubtitleView style override skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private static void applyHighContrastCaptionStyleCompat(
            View subtitleView,
            Class<?> subtitleBaseClass
    ) {
        for (Field field : subtitleBaseClass.getDeclaredFields()) {
            Class<?> fieldType = field.getType();
            if (fieldType.isPrimitive() || fieldType.getName().startsWith("java.")
                    || fieldType.getName().startsWith("android.")) {
                continue;
            }
            try {
                Constructor<?> styleCtor = fieldType.getDeclaredConstructor(
                        int.class, int.class, int.class, int.class, int.class, Typeface.class);
                styleCtor.setAccessible(true);
                Object highContrastStyle = styleCtor.newInstance(
                        Color.WHITE,
                        0xB3000000,
                        Color.TRANSPARENT,
                        1, // EDGE_TYPE_OUTLINE
                        Color.BLACK,
                        null
                );
                field.setAccessible(true);
                field.set(subtitleView, highContrastStyle);
                return;
            } catch (Throwable ignored) {
                // Not the CaptionStyleCompat field; keep scanning.
            }
        }
    }

    private void scanComposePlayerActions(
            View hostView,
            AccessibilityNodeProvider provider,
            Config current
    ) {
        int[] visited = {0};
        scanComposePlayerNode(
                hostView,
                provider,
                AccessibilityNodeProvider.HOST_VIEW_ID,
                AccessibilityNodeProvider.HOST_VIEW_ID,
                current,
                0,
                visited
        );
    }

    private void scanComposePlayerNode(
            View hostView,
            AccessibilityNodeProvider provider,
            int virtualId,
            int clickableAncestorId,
            Config current,
            int depth,
            int[] visited
    ) {
        if (depth > MAX_VIEW_SCAN_DEPTH || visited[0] >= MAX_COMPOSE_SCAN_NODES) {
            return;
        }
        AccessibilityNodeInfo info;
        try {
            info = provider.createAccessibilityNodeInfo(virtualId);
        } catch (Throwable ignored) {
            return;
        }
        if (info == null) {
            return;
        }
        visited[0]++;
        try {
            int effectiveClickableId = info.isClickable() ? virtualId : clickableAncestorId;
            if (info.isVisibleToUser() && info.isEnabled()) {
                String text = info.getText() != null ? info.getText().toString() : "";
                String desc = info.getContentDescription() != null
                        ? info.getContentDescription().toString() : "";
                String resName = info.getViewIdResourceName() != null
                        ? info.getViewIdResourceName() : "";
                PlayerActionKind kind = classifyPlayerActionView(text, desc, resName);
                if (kind != null && shouldTriggerPlayerAction(kind, current)) {
                    int clickTargetId = effectiveClickableId != AccessibilityNodeProvider.HOST_VIEW_ID
                            ? effectiveClickableId : virtualId;
                    Rect bounds = new Rect();
                    info.getBoundsInScreen(bounds);
                    triggerComposePlayerActionOnce(hostView, provider, clickTargetId, bounds, kind);
                    return;
                }
            }
            int[] childVirtualIds = extractChildVirtualIds(info);
            for (int childId : childVirtualIds) {
                if (visited[0] >= MAX_COMPOSE_SCAN_NODES) {
                    break;
                }
                scanComposePlayerNode(
                        hostView, provider, childId, effectiveClickableId, current, depth + 1, visited);
            }
        } finally {
            try {
                info.recycle();
            } catch (Throwable ignored) {
                // Recycle best-effort.
            }
        }
    }

    private void triggerComposePlayerActionOnce(
            View hostView,
            AccessibilityNodeProvider provider,
            int virtualId,
            Rect screenBounds,
            PlayerActionKind kind
    ) {
        long now = SystemClock.uptimeMillis();
        Long prev = lastActionTriggerMs.get(kind);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS) {
            return;
        }
        lastActionTriggerMs.put(kind, now);
        hostView.postDelayed(() -> {
            try {
                Config latest = config;
                if (!enabled || latest == null || !shouldTriggerPlayerAction(kind, latest)
                        || !hostView.isAttachedToWindow() || !hostView.isShown()) {
                    return;
                }
                boolean clicked = false;
                if (virtualId != AccessibilityNodeProvider.HOST_VIEW_ID) {
                    clicked = provider.performAction(
                            virtualId, AccessibilityNodeInfo.ACTION_CLICK, null);
                }
                if (!clicked && !screenBounds.isEmpty()) {
                    clicked = dispatchSyntheticTap(hostView, screenBounds);
                }
                if (clicked) {
                    logBounded("auto_action_compose=" + kind.name());
                }
            } catch (Throwable ignored) {
                // Never disrupt player UI.
            }
        }, ACTION_CLICK_DELAY_MS);
    }

    private static boolean dispatchSyntheticTap(View hostView, Rect screenBounds) {
        int[] loc = new int[2];
        hostView.getLocationOnScreen(loc);
        float x = screenBounds.exactCenterX() - loc[0];
        float y = screenBounds.exactCenterY() - loc[1];
        if (x < 0 || y < 0 || x > hostView.getWidth() || y > hostView.getHeight()) {
            return false;
        }
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 25L, MotionEvent.ACTION_UP, x, y, 0);
        try {
            hostView.dispatchTouchEvent(down);
            return hostView.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    private static int[] extractChildVirtualIds(AccessibilityNodeInfo info) {
        int count = info.getChildCount();
        if (count <= 0) {
            return new int[0];
        }
        int capped = Math.min(count, 64);
        try {
            Method getChildId = AccessibilityNodeInfo.class.getDeclaredMethod("getChildId", int.class);
            getChildId.setAccessible(true);
            int[] out = new int[capped];
            int written = 0;
            for (int i = 0; i < capped; i++) {
                Object val = getChildId.invoke(info, i);
                if (val instanceof Long) {
                    int vid = (int) (((Long) val) >>> 32);
                    if (vid != AccessibilityNodeProvider.HOST_VIEW_ID) {
                        out[written++] = vid;
                    }
                }
            }
            if (written == capped) {
                return out;
            }
            int[] trimmed = new int[written];
            System.arraycopy(out, 0, trimmed, 0, written);
            return trimmed;
        } catch (Throwable ignored) {
            return new int[0];
        }
    }

    private void triggerPlayerActionOnce(View view, PlayerActionKind kind) {
        View clickable = findClickableTarget(view);
        if (clickable == null || !clickable.isShown()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        Long prev = lastActionTriggerMs.get(kind);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS) {
            return;
        }
        lastActionTriggerMs.put(kind, now);
        clickable.postDelayed(() -> {
            try {
                Config latest = config;
                if (!enabled || latest == null || !shouldTriggerPlayerAction(kind, latest)) {
                    return;
                }
                if (clickable.isAttachedToWindow()
                        && clickable.isShown()
                        && clickable.isEnabled()) {
                    logBounded("auto_action=" + kind.name());
                    clickable.performClick();
                }
            } catch (Throwable ignored) {
                // Never disrupt player UI.
            }
        }, ACTION_CLICK_DELAY_MS);
    }

    private static View findClickableTarget(View start) {
        View cur = start;
        for (int hops = 0; cur != null && hops <= MAX_CLICKABLE_ANCESTOR_HOPS; hops++) {
            if (cur.isClickable() && cur.isEnabled()) {
                return cur;
            }
            ViewParent parent = cur.getParent();
            cur = (parent instanceof View) ? (View) parent : null;
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Phase 2: Brightness Persistence (Read/Restore Only, Zero Window Hooks)
    // -------------------------------------------------------------------------

    private void savePlayerBrightness(Context context, float brightness) {
        try {
            SharedPreferences local = context.getApplicationContext()
                    .getSharedPreferences(LOCAL_STATE_PREFS, Context.MODE_PRIVATE);
            float existing = local.getFloat(KEY_SAVED_BRIGHTNESS, -1.0f);
            if (Math.abs(existing - brightness) >= 0.01f) {
                local.edit().putFloat(KEY_SAVED_BRIGHTNESS, brightness).apply();
                logBounded("brightness_saved=" + String.format(Locale.US, "%.2f", brightness));
            }
        } catch (Throwable ignored) {
            // Never disrupt player state.
        }
    }

    private void restoreSavedPlayerBrightness(Activity activity) {
        try {
            SharedPreferences local = activity.getApplicationContext()
                    .getSharedPreferences(LOCAL_STATE_PREFS, Context.MODE_PRIVATE);
            float saved = local.getFloat(KEY_SAVED_BRIGHTNESS, -1.0f);
            if (!isValidSavedBrightness(saved)) {
                return;
            }
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp == null) {
                return;
            }
            lastObservedPlayerBrightness = saved;
            if (Math.abs(lp.screenBrightness - saved) < 0.01f) {
                return;
            }
            lp.screenBrightness = saved;
            window.setAttributes(lp);
            logBounded("brightness_restored=" + String.format(Locale.US, "%.2f", saved));
        } catch (Throwable ignored) {
            // Never disrupt player resume.
        }
    }

    // -------------------------------------------------------------------------
    // Phase 2: Subtitle Style Overrides (Installed ONLY When Enabled)
    // -------------------------------------------------------------------------

    private void installCaptioningHooks(List<XposedInterface.HookHandle> pending)
            throws NoSuchMethodException {
        Method isEnabled = CaptioningManager.class.getDeclaredMethod("isEnabled");
        pending.add(module.hook(isEnabled).intercept(chain -> {
            Config current = config;
            if (enabled && current != null && current.subtitleOverrideEnabled) {
                return Boolean.TRUE;
            }
            return chain.proceed();
        }));

        Method getFontScale = CaptioningManager.class.getDeclaredMethod("getFontScale");
        pending.add(module.hook(getFontScale).intercept(chain -> {
            Config current = config;
            if (enabled && current != null && current.subtitleOverrideEnabled) {
                return current.subtitleScale;
            }
            return chain.proceed();
        }));

        Method getUserStyle = CaptioningManager.class.getDeclaredMethod("getUserStyle");
        pending.add(module.hook(getUserStyle).intercept(chain -> {
            Config current = config;
            if (enabled
                    && current != null
                    && current.subtitleOverrideEnabled
                    && current.subtitleHighContrast) {
                CaptioningManager.CaptionStyle highContrast = buildHighContrastCaptionStyle();
                if (highContrast != null) {
                    return highContrast;
                }
            }
            return chain.proceed();
        }));
    }

    private static CaptioningManager.CaptionStyle buildHighContrastCaptionStyle() {
        try {
            Constructor<CaptioningManager.CaptionStyle> ctor =
                    CaptioningManager.CaptionStyle.class.getDeclaredConstructor(
                            int.class, int.class, int.class, int.class, int.class, String.class);
            ctor.setAccessible(true);
            return ctor.newInstance(
                    Color.WHITE,
                    0xB3000000,
                    CaptioningManager.CaptionStyle.EDGE_TYPE_OUTLINE,
                    Color.BLACK,
                    Color.TRANSPARENT,
                    null
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Phase 1 & 2: Native Compose PlayerUiState, Thumbs, Advisory & Brightness Hooks
    // -------------------------------------------------------------------------

    private void installPlayerUiStateHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixRuntimeTargets profile
    ) {
        Class<?> uiStateClass = profile.getClassTarget(
                NetflixRuntimeSymbols.SYM_PLAYER_UI_STATE_CLASS);
        if (uiStateClass == null) return;
        try {
            final Class<?> svodClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_SVOD_EXPERIENCE_CLASS);
            final Class<?> interrupterClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS);
            final Class<?> nextEpSeamlessClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS);
            final Class<?> skipClickEventClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS);
            final Class<?> continueClickEventClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS);
            final Class<?> nextEpClickEventClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS);
            final Class<?> watchCreditsClickEventClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS);
            final Class<?> advisoryStateClass = loadOptionalClass(
                    profile, NetflixRuntimeSymbols.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS);
            final Class<?> advisoryModelClass = resolveAdvisoryModelType(advisoryStateClass);

            final String postPlayPrefix = (nextEpSeamlessClass != null
                    && nextEpSeamlessClass.getName().contains("$"))
                    ? nextEpSeamlessClass.getName().substring(
                            0, nextEpSeamlessClass.getName().lastIndexOf('$') + 1)
                    : null;

            int hookedCtors = 0;
            for (Constructor<?> ctor : selectPrimaryConstructors(uiStateClass)) {
                final Class<?>[] ptypes = ctor.getParameterTypes();
                if (ptypes.length < 10) {
                    continue;
                }
                final int advisoryParamIdx = findParamIndexByType(ptypes, advisoryModelClass);
                final int sinkParamIdx = resolveEventSinkParamIndex(ptypes);
                hookedCtors++;
                pending.add(module.hook(ctor).intercept(chain -> {
                    Config current = config;
                    List<Object> argList = chain.getArgs();
                    Object[] mutatedArgs = null;
                    if (enabled && current != null && argList != null) {
                        if (current.hideContentAdvisory
                                && advisoryParamIdx >= 0
                                && advisoryParamIdx < argList.size()
                                && argList.get(advisoryParamIdx) != null) {
                            mutatedArgs = argList.toArray();
                            mutatedArgs[advisoryParamIdx] = null;
                            logBounded("advisory_cleared_in_player_ui_state");
                        }
                        if (current.anyPlayerAutomationEnabled()
                                && sinkParamIdx >= 0
                                && sinkParamIdx < argList.size()
                                && argList.get(sinkParamIdx) != null) {
                            Object eventSink = argList.get(sinkParamIdx);
                            for (Object arg : argList) {
                                if (arg == null) {
                                    continue;
                                }
                                if (svodClass != null && svodClass.isInstance(arg)) {
                                    handleSvodExperience(
                                            arg, eventSink, current, skipClickEventClass);
                                } else if (interrupterClass != null
                                        && interrupterClass.isInstance(arg)) {
                                    if (current.autoContinueWatching) {
                                        dispatchSingletonEventOnce(
                                                eventSink,
                                                continueClickEventClass,
                                                PlayerActionKind.CONTINUE_WATCHING
                                        );
                                    }
                                } else if ((nextEpSeamlessClass != null
                                        && nextEpSeamlessClass.isInstance(arg))
                                        || (postPlayPrefix != null
                                        && arg.getClass().getName().startsWith(postPlayPrefix))) {
                                    if (ScarletConfig.POST_PLAY_AUTO_NEXT.equals(
                                            current.postPlayMode)) {
                                        dispatchSingletonEventOnce(
                                                eventSink,
                                                nextEpClickEventClass,
                                                PlayerActionKind.NEXT_EPISODE
                                        );
                                    } else if (ScarletConfig.POST_PLAY_WATCH_CREDITS.equals(
                                            current.postPlayMode)) {
                                        dispatchSingletonEventOnce(
                                                eventSink,
                                                watchCreditsClickEventClass,
                                                PlayerActionKind.WATCH_CREDITS
                                        );
                                    }
                                }
                            }
                        }
                        if (current.anyPlayerOverlayEnabled()) {
                            Object topBarObj = !argList.isEmpty() ? argList.get(0) : null;
                            TopBarStateInfo topBarInfo =
                                    topBarObj != null ? topBarStateCache.get(topBarObj) : null;
                            boolean hasTopBar = topBarInfo != null || hasLatestTopBarState;
                            boolean topBarVisible = topBarInfo != null
                                    ? topBarInfo.visible : latestTopBarVisible;
                            int actionsCount = topBarInfo != null
                                    ? topBarInfo.actionsCount : latestTopBarActionsCount;
                            boolean controlsVisible = computeStatsControlsVisible(
                                    argList, hasTopBar, topBarVisible);
                            statsHud.onPlayerControlsState(controlsVisible, actionsCount);
                        }
                    }
                    return mutatedArgs != null ? chain.proceed(mutatedArgs) : chain.proceed();
                }));
            }
            if (hookedCtors == 0) {
                debugLog(Log.WARN, "PlayerUiState matched 0 primary constructors on " + uiStateClass.getName());
            }
        } catch (Throwable error) {
            debugLog(Log.WARN, "PlayerUiState automation hook skipped for " + uiStateClass.getName() + ": "
                    + error.getClass().getSimpleName());
        }
    }

    private void handleSvodExperience(
            Object svodState,
            Object eventSink,
            Config current,
            Class<?> skipClickEventClass
    ) {
        if (svodState == null || eventSink == null || skipClickEventClass == null) {
            return;
        }
        String desc = String.valueOf(svodState);
        if (!desc.contains("isSkipCreditsVisible=true")) {
            return;
        }
        Object skipCreditsType = null;
        for (Field f : svodState.getClass().getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                try {
                    f.setAccessible(true);
                    Object val = f.get(svodState);
                    if (val != null) {
                        skipCreditsType = val;
                        break;
                    }
                } catch (Throwable ignored) {
                    // Ignore inaccessible field.
                }
            }
        }
        if (skipCreditsType == null) {
            return;
        }
        PlayerActionKind kind = classifySkipCreditsType(String.valueOf(skipCreditsType));
        if (kind == null || !shouldTriggerPlayerAction(kind, current)) {
            return;
        }
        final Object finalSkipType = skipCreditsType;
        long now = SystemClock.uptimeMillis();
        Long prev = lastActionTriggerMs.get(kind);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS) {
            return;
        }
        lastActionTriggerMs.put(kind, now);
        mainHandler.postDelayed(() -> {
            try {
                Config latest = config;
                if (!enabled || latest == null || !shouldTriggerPlayerAction(kind, latest)) {
                    return;
                }
                Object event = null;
                for (Constructor<?> c : skipClickEventClass.getDeclaredConstructors()) {
                    if (c.getParameterCount() == 1
                            && c.getParameterTypes()[0].isInstance(finalSkipType)) {
                        c.setAccessible(true);
                        event = c.newInstance(finalSkipType);
                        break;
                    }
                }
                if (event != null && invokeEventSink(eventSink, event)) {
                    logBounded("native_skip_dispatched=" + kind.name()
                            + " type=" + finalSkipType);
                }
            } catch (Throwable ignored) {
                // Never disrupt player Compose recomposition.
            }
        }, ACTION_CLICK_DELAY_MS);
    }

    private void dispatchSingletonEventOnce(
            Object eventSink,
            Class<?> eventClass,
            PlayerActionKind kind
    ) {
        if (eventSink == null || eventClass == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        Long prev = lastActionTriggerMs.get(kind);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS) {
            return;
        }
        lastActionTriggerMs.put(kind, now);
        mainHandler.postDelayed(() -> {
            try {
                Config latest = config;
                if (!enabled || latest == null || !shouldTriggerPlayerAction(kind, latest)) {
                    return;
                }
                Object singleton = resolveKotlinObjectSingleton(eventClass);
                if (singleton != null && invokeEventSink(eventSink, singleton)) {
                    logBounded("native_event_dispatched=" + kind.name());
                }
            } catch (Throwable ignored) {
                // Never disrupt player Compose recomposition.
            }
        }, ACTION_CLICK_DELAY_MS);
    }

    private static Object resolveKotlinObjectSingleton(Class<?> clazz) {
        for (Field field : clazz.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())
                    && clazz.isAssignableFrom(field.getType())) {
                try {
                    field.setAccessible(true);
                    Object instance = field.get(null);
                    if (instance != null) {
                        return instance;
                    }
                } catch (Throwable ignored) {
                    // Try next static field.
                }
            }
        }
        try {
            Constructor<?> noArg = clazz.getDeclaredConstructor();
            noArg.setAccessible(true);
            return noArg.newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean invokeEventSink(Object eventSink, Object event) {
        if (eventSink == null || event == null) {
            return false;
        }
        // Kotlin Function1<T, R> has either invoke(Object) or obfuscated 1-arg (Object)->Object method
        for (Method m : eventSink.getClass().getMethods()) {
            if (m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == Object.class
                    && !"equals".equals(m.getName())) {
                try {
                    m.setAccessible(true);
                    m.invoke(eventSink, event);
                    return true;
                } catch (Throwable ignored) {
                    // Try next candidate.
                }
            }
        }
        return false;
    }

    private void installPlayerTopBarStateHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixRuntimeTargets profile
    ) {
        Class<?> topBarStateClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_TOP_BAR_STATE_CLASS);
        if (topBarStateClass == null) {
            return;
        }
        Class<?> thumbsInputClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_THUMBS_INPUT_CLASS);
        int hooked = 0;
        for (Constructor<?> ctor : selectPrimaryConstructors(topBarStateClass)) {
            final int thumbsParamIdx = findParamIndexByType(
                    ctor.getParameterTypes(), thumbsInputClass);
            hooked++;
            pending.add(module.hook(ctor).intercept(chain -> {
                Config current = config;
                List<Object> argList = chain.getArgs();
                boolean shouldMutateThumbs = enabled
                        && current != null
                        && current.hidePlayerThumbs
                        && thumbsParamIdx >= 0
                        && argList != null
                        && thumbsParamIdx < argList.size()
                        && argList.get(thumbsParamIdx) != null;

                boolean trackStats = enabled
                        && current != null
                        && current.anyPlayerOverlayEnabled()
                        && argList != null;
                boolean topBarVisible = false;
                int actionsCount = 0;
                if (trackStats) {
                    topBarVisible = !argList.isEmpty()
                            && argList.get(0) instanceof Boolean
                            && (Boolean) argList.get(0);
                    actionsCount = extractTopBarActionsCount(argList);
                    latestTopBarVisible = topBarVisible;
                    latestTopBarActionsCount = actionsCount;
                    hasLatestTopBarState = true;
                }

                Object result;
                if (shouldMutateThumbs) {
                    Object[] copy = argList.toArray();
                    copy[thumbsParamIdx] = null;
                    logBounded("player_thumbs_hidden=" + topBarStateClass.getSimpleName());
                    result = chain.proceed(copy);
                } else {
                    result = chain.proceed();
                }

                if (trackStats) {
                    Object instance = chain.getThisObject();
                    if (instance != null) {
                        topBarStateCache.put(
                                instance, new TopBarStateInfo(topBarVisible, actionsCount));
                    }
                    if (playerUiAutomationHandles.isEmpty()) {
                        statsHud.onPlayerControlsState(topBarVisible, actionsCount);
                    }
                }
                return result;
            }));
        }
        if (hooked == 0) {
            debugLog(Log.WARN, "PlayerTopBarState matched 0 primary constructors on "
                    + topBarStateClass.getName());
        }
    }

    private void installHidePlayerThumbsHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixRuntimeTargets profile
    ) {
        Class<?> thumbsInputClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_THUMBS_INPUT_CLASS);
        if (thumbsInputClass == null) {
            debugLog(Log.WARN, "hidePlayerThumbs skipped: runtime targets omit "
                    + NetflixRuntimeSymbols.SYM_PLAYER_THUMBS_INPUT_CLASS);
            return;
        }
        Class<?> targetClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS);
        if (targetClass == null) {
            return;
        }
        int hookedForTarget = 0;
        for (Constructor<?> ctor : selectPrimaryConstructors(targetClass)) {
            final int thumbsParamIdx = findParamIndexByType(
                    ctor.getParameterTypes(), thumbsInputClass);
            if (thumbsParamIdx < 0) {
                continue;
            }
            hookedForTarget++;
            pending.add(module.hook(ctor).intercept(chain -> {
                Config current = config;
                List<Object> argList = chain.getArgs();
                if (enabled
                        && current != null
                        && current.hidePlayerThumbs
                        && argList != null
                        && thumbsParamIdx < argList.size()
                        && argList.get(thumbsParamIdx) != null) {
                    Object[] copy = argList.toArray();
                    copy[thumbsParamIdx] = null;
                    logBounded("player_thumbs_hidden=" + targetClass.getSimpleName());
                    return chain.proceed(copy);
                }
                return chain.proceed();
            }));
        }
        if (hookedForTarget == 0) {
            debugLog(Log.WARN, "hidePlayerThumbs found 0 constructors taking "
                    + thumbsInputClass.getName() + " on "
                    + NetflixRuntimeSymbols.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS);
        }
    }

    private void installPlayerExtrasAdvisoryHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixRuntimeTargets profile
    ) {
        // 1. PlayerExtras.isAdvisoryDisabled = true (unobfuscated)
        try {
            Class<?> playerExtrasClass = Class.forName(PLAYER_EXTRAS_CLASS, false, classLoader);
            final Field advisoryField = playerExtrasClass.getDeclaredField("isAdvisoryDisabled");
            advisoryField.setAccessible(true);

            for (Constructor<?> ctor : playerExtrasClass.getDeclaredConstructors()) {
                pending.add(module.hook(ctor).intercept(chain -> {
                    Object result = chain.proceed();
                    Config current = config;
                    Object instance = chain.getThisObject();
                    if (enabled && current != null && current.hideContentAdvisory
                            && instance != null) {
                        try {
                            advisoryField.setBoolean(instance, true);
                            logBounded("advisory_disabled_via_player_extras=true");
                        } catch (Throwable ignored) {
                            // Never disrupt player extras creation.
                        }
                    }
                    return result;
                }));
            }
        } catch (Throwable error) {
            debugLog(Log.WARN, "PlayerExtras advisory hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 2. Compose ContentAdvisoryState(videoId, unifiedEntityId, advisories, isAdvisoryDisabled, advisoryToDisplay)
        Class<?> advisoryStateClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS);
        if (advisoryStateClass != null) {
            int hookedAdvisory = 0;
            for (Constructor<?> ctor : selectPrimaryConstructors(advisoryStateClass)) {
                final Class<?>[] ptypes = ctor.getParameterTypes();
                if (ptypes.length < 4) {
                    continue;
                }
                hookedAdvisory++;
                pending.add(module.hook(ctor).intercept(chain -> {
                    Config current = config;
                    List<Object> argList = chain.getArgs();
                    if (enabled && current != null && current.hideContentAdvisory && argList != null) {
                        Object[] copy = argList.toArray();
                        for (int i = 0; i < ptypes.length && i < copy.length; i++) {
                            if (Map.class.isAssignableFrom(ptypes[i])) {
                                copy[i] = Collections.emptyMap();
                            } else if (ptypes[i] == boolean.class) {
                                copy[i] = Boolean.TRUE;
                            } else if (ptypes[i] != String.class && !ptypes[i].isPrimitive()) {
                                copy[i] = null;
                            }
                        }
                        logBounded("advisory_suppressed_in_compose_state=true");
                        return chain.proceed(copy);
                    }
                    return chain.proceed();
                }));
            }
            if (hookedAdvisory == 0) {
                debugLog(Log.WARN, "ContentAdvisoryState matched 0 constructors on " + advisoryStateClass.getName());
            }
        }
    }

    private void installPlayerBrightnessHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixRuntimeTargets profile
    ) {
        // 1. Capture manual slider changes immediately from PlayerBrightnessChangedEvent(float)
        Class<?> changedEventClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS);
        if (changedEventClass != null) {
            int hookedChanged = 0;
            for (Constructor<?> ctor : selectPrimaryConstructors(changedEventClass)) {
                if (ctor.getParameterCount() == 1 && ctor.getParameterTypes()[0] == float.class) {
                    hookedChanged++;
                    pending.add(module.hook(ctor).intercept(chain -> {
                        Config current = config;
                        List<Object> argList = chain.getArgs();
                        if (enabled && current != null && current.rememberPlayerBrightness
                                && argList != null && argList.size() == 1
                                && argList.get(0) instanceof Float) {
                            float val = (Float) argList.get(0);
                            if (isValidSavedBrightness(val)) {
                                lastObservedPlayerBrightness = val;
                                Activity act = resumedActivityRef.get();
                                if (act != null) {
                                    savePlayerBrightness(act, val);
                                }
                            }
                        }
                        return chain.proceed();
                    }));
                }
            }
            if (hookedChanged == 0) {
                debugLog(Log.WARN, "PlayerBrightnessChangedEvent matched 0 (float) constructors on "
                        + changedEventClass.getName());
            }
        }

        // 2. Inject remembered brightness into PlayerStarted(..., brightnessValue, playbackSpeed, ...)
        Class<?> playerStartedClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_STARTED_EVENT_CLASS);
        if (playerStartedClass != null) {
            int hookedStarted = 0;
            for (Constructor<?> ctor : selectPrimaryConstructors(playerStartedClass)) {
                final Class<?>[] ptypes = ctor.getParameterTypes();
                int firstFloatIdx = -1;
                for (int i = 0; i < ptypes.length; i++) {
                    if (ptypes[i] == float.class) {
                        firstFloatIdx = i;
                        break;
                    }
                }
                if (firstFloatIdx < 0) {
                    continue;
                }
                hookedStarted++;
                final int brightnessIdx = firstFloatIdx;
                pending.add(module.hook(ctor).intercept(chain -> {
                    Config current = config;
                    List<Object> argList = chain.getArgs();
                    if (enabled && current != null && current.rememberPlayerBrightness
                            && argList != null && brightnessIdx < argList.size()) {
                        Activity act = resumedActivityRef.get();
                        float saved = act != null ? readSavedPlayerBrightness(act) : -1.0f;
                        if (isValidSavedBrightness(saved)) {
                            Object[] copy = argList.toArray();
                            copy[brightnessIdx] = saved;
                            lastObservedPlayerBrightness = saved;
                            if (act != null) {
                                mainHandler.post(() -> restoreSavedPlayerBrightness(act));
                            }
                            logBounded("brightness_injected_player_started="
                                    + String.format(Locale.US, "%.2f", saved));
                            return chain.proceed(copy);
                        }
                    }
                    return chain.proceed();
                }));
            }
            if (hookedStarted == 0) {
                debugLog(Log.WARN, "PlayerStarted matched 0 float constructors on " + playerStartedClass.getName());
            }
        }

        // 3. Keep Compose PlayerBrightnessSliderState(value, visible, enabled) synced during restore window
        Class<?> sliderStateClass = loadOptionalClass(
                profile, NetflixRuntimeSymbols.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS);
        if (sliderStateClass != null) {
            int hookedSlider = 0;
            for (Constructor<?> ctor : selectPrimaryConstructors(sliderStateClass)) {
                final Class<?>[] ptypes = ctor.getParameterTypes();
                if (ptypes.length >= 1 && ptypes[0] == float.class) {
                    hookedSlider++;
                    pending.add(module.hook(ctor).intercept(chain -> {
                        Config current = config;
                        List<Object> argList = chain.getArgs();
                        if (enabled
                                && current != null
                                && current.rememberPlayerBrightness
                                && (SystemClock.uptimeMillis() - playerResumeUptimeMs)
                                        < BRIGHTNESS_RESTORE_GRACE_MS
                                && argList != null
                                && !argList.isEmpty()) {
                            Activity act = resumedActivityRef.get();
                            float saved = act != null ? readSavedPlayerBrightness(act) : -1.0f;
                            if (isValidSavedBrightness(saved)) {
                                Object[] copy = argList.toArray();
                                copy[0] = saved;
                                return chain.proceed(copy);
                            }
                        }
                        return chain.proceed();
                    }));
                }
            }
            if (hookedSlider == 0) {
                debugLog(Log.WARN, "PlayerBrightnessSliderState matched 0 constructors on "
                        + sliderStateClass.getName());
            }
        }
    }

    private float readSavedPlayerBrightness(Context context) {
        try {
            SharedPreferences local = context.getApplicationContext()
                    .getSharedPreferences(LOCAL_STATE_PREFS, Context.MODE_PRIVATE);
            return local.getFloat(KEY_SAVED_BRIGHTNESS, -1.0f);
        } catch (Throwable ignored) {
            return -1.0f;
        }
    }

    private Class<?> loadOptionalClass(NetflixRuntimeTargets targets, String symbolKey) {
        if (targets == null) return null;
        Class<?> target = targets.getClassTarget(symbolKey);
        if (target == null) {
            debugLog(Log.WARN, "QoL runtime targets omit " + symbolKey);
        }
        return target;
    }

    static boolean isKotlinDefaultSyntheticConstructor(Constructor<?> ctor) {
        if (ctor == null || ctor.isSynthetic()) {
            return true;
        }
        Class<?>[] ptypes = ctor.getParameterTypes();
        if (ptypes.length > 0) {
            String lastName = ptypes[ptypes.length - 1].getName();
            if (lastName.endsWith("DefaultConstructorMarker")) {
                return true;
            }
        }
        return false;
    }

    static List<Constructor<?>> selectPrimaryConstructors(Class<?> targetClass) {
        if (targetClass == null) {
            return Collections.emptyList();
        }
        Constructor<?>[] declared = targetClass.getDeclaredConstructors();
        List<Constructor<?>> primary = new ArrayList<>();
        List<Constructor<?>> nonMarker = new ArrayList<>();
        for (Constructor<?> ctor : declared) {
            Class<?>[] ptypes = ctor.getParameterTypes();
            boolean hasDefaultMarker = ptypes.length > 0
                    && ptypes[ptypes.length - 1].getName().endsWith("DefaultConstructorMarker");
            if (!hasDefaultMarker) {
                nonMarker.add(ctor);
                if (!ctor.isSynthetic()) {
                    primary.add(ctor);
                }
            }
        }
        return !primary.isEmpty() ? primary : nonMarker;
    }

    static int resolveEventSinkParamIndex(Class<?>[] ptypes) {
        if (ptypes == null || ptypes.length == 0) {
            return -1;
        }
        int end = ptypes.length - 1;
        if (ptypes[end].getName().endsWith("DefaultConstructorMarker")) {
            end--;
            while (end >= 0 && ptypes[end] == int.class) {
                end--;
            }
        }
        // Prefer the last Kotlin Function1-like parameter (1-arg (Object) method)
        for (int i = end; i >= 0; i--) {
            Class<?> pt = ptypes[i];
            if (pt.isPrimitive() || pt == Object.class || pt == String.class
                    || Map.class.isAssignableFrom(pt) || List.class.isAssignableFrom(pt)) {
                continue;
            }
            for (Method m : pt.getMethods()) {
                if (m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Object.class
                        && !"equals".equals(m.getName())) {
                    return i;
                }
            }
        }
        for (int i = end; i >= 0; i--) {
            if (!ptypes[i].isPrimitive()) {
                return i;
            }
        }
        return end;
    }

    static int findParamIndexByType(Class<?>[] ptypes, Class<?> targetType) {
        if (ptypes == null || targetType == null) {
            return -1;
        }
        for (int i = 0; i < ptypes.length; i++) {
            if (ptypes[i] == targetType) {
                return i;
            }
        }
        for (int i = 0; i < ptypes.length; i++) {
            if (ptypes[i] != Object.class
                    && !ptypes[i].isPrimitive()
                    && ptypes[i].isAssignableFrom(targetType)) {
                return i;
            }
        }
        return -1;
    }

    private static Class<?> resolveAdvisoryModelType(Class<?> advisoryStateClass) {
        if (advisoryStateClass == null) {
            return null;
        }
        for (Field f : advisoryStateClass.getDeclaredFields()) {
            Class<?> t = f.getType();
            if (!Modifier.isStatic(f.getModifiers())
                    && !t.isPrimitive()
                    && t != String.class
                    && !Map.class.isAssignableFrom(t)) {
                return t;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Phase 3: Browse Preview Suppression (Installed ONLY When Enabled)
    // -------------------------------------------------------------------------

    private void installBrowsePreviewHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixRuntimeTargets profile
    ) {
        for (String symKey : new String[]{
                NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_SURFACE_CLASS,
                NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_CANVAS_CLASS
        }) {
            Class<?> videoClass = profile.getClassTarget(symKey);
            if (videoClass == null) continue;
            try {
                final Class<?> resolvedVideoClass = videoClass;
                // CRITICAL: ONLY hook methods declared directly on videoClass (NEVER walk up
                // to android.view.View.*, which would affect every View in Netflix!).
                for (Method method : videoClass.getDeclaredMethods()) {
                    if (method.getDeclaringClass() != resolvedVideoClass) {
                        continue;
                    }
                    String name = method.getName();
                    if ("attachPlaybackSession".equals(name)
                            || "attachCreatedPlaybackSession".equals(name)) {
                        pending.add(module.hook(method).intercept(chain -> {
                            if (shouldSuppressPreviewTarget(chain.getThisObject(), resolvedVideoClass)) {
                                View view = (View) chain.getThisObject();
                                view.setAlpha(0.0f);
                                view.setVisibility(View.INVISIBLE);
                                logBounded("preview_session_blocked=" + resolvedVideoClass.getSimpleName());
                                return null;
                            }
                            return chain.proceed();
                        }));
                    } else if ("setVisibility".equals(name)
                            && method.getParameterCount() == 1
                            && method.getParameterTypes()[0] == int.class) {
                        pending.add(module.hook(method).intercept(chain -> {
                            if (shouldSuppressPreviewTarget(chain.getThisObject(), videoClass)) {
                                ((View) chain.getThisObject()).setAlpha(0.0f);
                                return chain.proceed(new Object[]{View.INVISIBLE});
                            }
                            return chain.proceed();
                        }));
                    } else if ("onAttachedToWindow".equals(name)
                            && method.getParameterCount() == 0) {
                        pending.add(module.hook(method).intercept(chain -> {
                            Object result = chain.proceed();
                            maybeSuppressPreviewSurface(chain.getThisObject(), videoClass);
                            return result;
                        }));
                    }
                }
            } catch (Throwable error) {
                debugLog(Log.WARN, "Optional browse preview surface hook skipped for "
                        + symKey + ": " + error.getClass().getSimpleName());
            }
        }

        // Only intercept setVolume(float) safely (never recurse inside AudioTrack.play())
        try {
            Method setVolume = AudioTrack.class.getDeclaredMethod("setVolume", float.class);
            pending.add(module.hook(setVolume).intercept(chain -> {
                if (isBrowsePreviewSuppressionActive()) {
                    return chain.proceed(new Object[]{0.0f});
                }
                return chain.proceed();
            }));
        } catch (Throwable error) {
            debugLog(Log.WARN, "Optional browse preview audio hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private boolean shouldSuppressPreviewTarget(Object target, Class<?> expectedVideoClass) {
        Config current = config;
        if (!enabled
                || current == null
                || !current.disableAutoplayPreviews
                || target == null
                || !expectedVideoClass.isInstance(target)
                || !(target instanceof View)) {
            return false;
        }
        Context ctx = ((View) target).getContext();
        return !isVideoPlayerContext(ctx) && !isLaunchSplashContext(ctx);
    }

    private void maybeSuppressPreviewSurface(Object target, Class<?> expectedVideoClass) {
        if (shouldSuppressPreviewTarget(target, expectedVideoClass)) {
            View view = (View) target;
            view.setAlpha(0.0f);
            view.setVisibility(View.INVISIBLE);
            logBounded("preview_surface_hidden=" + expectedVideoClass.getSimpleName());
        }
    }

    private boolean isBrowsePreviewSuppressionActive() {
        Config current = config;
        if (!enabled || current == null || !current.disableAutoplayPreviews) {
            return false;
        }
        Activity activity = resumedActivityRef.get();
        if (activity == null) {
            return false;
        }
        boolean isPlayer = isVideoPlayerActivity(activity);
        boolean isPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                && activity.isInPictureInPictureMode();
        return shouldSuppressBrowsePreview(current, true, isPlayer, isPip);
    }

    // -------------------------------------------------------------------------
    // Phase 3: Cold-Start Default Launch Tab (Classic Views + Jetpack Compose)
    // -------------------------------------------------------------------------

    private void scheduleLaunchTabSelection(Activity activity, String targetTab) {
        long[] delays = new long[]{LAUNCH_TAB_DELAY_MS, 1200L, 2100L};
        for (long delayMs : delays) {
            mainHandler.postDelayed(() -> {
                if (coldLaunchTabApplied.get()
                        || !enabled
                        || resumedActivityRef.get() != activity
                        || activity.isFinishing()
                        || activity.isDestroyed()) {
                    return;
                }
                try {
                    Window window = activity.getWindow();
                    if (window == null) {
                        return;
                    }
                    View decor = window.getDecorView();
                    if (decor == null) {
                        return;
                    }
                    // 0. Native unobfuscated BottomTab bar launcher (Netflix 9.94.0 o.ldO.getBottomTabs())
                    if (tryLaunchNativeBottomTab(activity, decor, targetTab, 0)) {
                        coldLaunchTabApplied.set(true);
                        logBounded("launch_tab_selected_native=" + targetTab);
                        return;
                    }
                    // 1. Classic View-based tab bar fallback
                    View match = findLaunchTabView(decor, targetTab, 0);
                    if (match != null) {
                        View clickable = findClickableTarget(match);
                        if (clickable != null && clickable.isShown()) {
                            coldLaunchTabApplied.set(true);
                            logBounded("launch_tab_selected=" + targetTab);
                            clickable.performClick();
                            return;
                        }
                    }
                    // 2. Jetpack Compose bottom navigation bar fallback
                    if (tryClickComposeLaunchTab(decor, targetTab, 0)) {
                        coldLaunchTabApplied.set(true);
                        logBounded("launch_tab_selected_compose=" + targetTab);
                    }
                } catch (Throwable ignored) {
                    // Never disrupt Home startup.
                }
            }, delayMs);
        }
    }

    private boolean tryLaunchNativeBottomTab(
            Activity activity,
            View node,
            String targetTab,
            int depth
    ) {
        if (node == null || depth > 14 || node.getVisibility() != View.VISIBLE) {
            return false;
        }
        try {
            Method getBottomTabs = findDeclaredOrSuperMethod(node.getClass(), "getBottomTabs");
            if (getBottomTabs != null) {
                getBottomTabs.setAccessible(true);
                Object tabsObj = getBottomTabs.invoke(node);
                if (tabsObj instanceof Iterable) {
                    String expectedSuffix = ScarletConfig.LAUNCH_TAB_SEARCH.equals(targetTab)
                            ? "$Search"
                            : (ScarletConfig.LAUNCH_TAB_MY_NETFLIX.equals(targetTab)
                                    ? "$MyNetflix" : null);
                    if (expectedSuffix == null) {
                        return false;
                    }
                    Object activeTab = null;
                    Method getActive = findDeclaredOrSuperMethod(node.getClass(), "getActiveTab");
                    if (getActive != null) {
                        getActive.setAccessible(true);
                        activeTab = getActive.invoke(node);
                    }
                    for (Object tab : (Iterable<?>) tabsObj) {
                        if (tab == null) {
                            continue;
                        }
                        if (tab.equals(activeTab)) {
                            continue;
                        }
                        String tabNameClass = resolveBottomTabNameClass(tab);
                        if (tabNameClass != null && tabNameClass.endsWith(expectedSuffix)) {
                            Intent tabIntent = buildIntentForBottomTab(activity, tab);
                            if (tabIntent != null) {
                                activity.startActivity(tabIntent);
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to child traversal.
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            int childCount = Math.min(group.getChildCount(), 24);
            for (int i = 0; i < childCount; i++) {
                if (tryLaunchNativeBottomTab(activity, group.getChildAt(i), targetTab, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String resolveBottomTabNameClass(Object tab) {
        for (Method m : tab.getClass().getMethods()) {
            if (m.getParameterCount() == 0
                    && m.getReturnType().getName().endsWith("BottomTab$Name")) {
                try {
                    Object nameObj = m.invoke(tab);
                    if (nameObj != null) {
                        return nameObj.getClass().getName();
                    }
                } catch (Throwable ignored) {
                    // Ignore.
                }
            }
        }
        return null;
    }

    private static Intent buildIntentForBottomTab(Activity activity, Object tab) {
        // 1. Prefer Netflix's own BottomTab.e(AppView)->Intent using tab's own AppView getter
        for (Method intentMethod : tab.getClass().getMethods()) {
            if (intentMethod.getReturnType() == Intent.class
                    && intentMethod.getParameterCount() == 1) {
                Class<?> appViewType = intentMethod.getParameterTypes()[0];
                Object appViewArg = null;
                for (Method getter : tab.getClass().getMethods()) {
                    if (getter.getParameterCount() == 0
                            && appViewType.isAssignableFrom(getter.getReturnType())) {
                        try {
                            appViewArg = getter.invoke(tab);
                            if (appViewArg != null) {
                                break;
                            }
                        } catch (Throwable ignored) {
                            // Try next getter.
                        }
                    }
                }
                if (appViewArg != null) {
                    try {
                        Object intentObj = intentMethod.invoke(tab, appViewArg);
                        if (intentObj instanceof Intent) {
                            return (Intent) intentObj;
                        }
                    } catch (Throwable ignored) {
                        // Fall back to Activity class below.
                    }
                }
            }
        }
        // 2. Fallback: BottomTab.e()->Class<? extends Activity>
        for (Method clsMethod : tab.getClass().getMethods()) {
            if (clsMethod.getParameterCount() == 0 && clsMethod.getReturnType() == Class.class) {
                try {
                    Object clsObj = clsMethod.invoke(tab);
                    if (clsObj instanceof Class && Activity.class.isAssignableFrom((Class<?>) clsObj)) {
                        return new Intent(activity, (Class<?>) clsObj);
                    }
                } catch (Throwable ignored) {
                    // Ignore.
                }
            }
        }
        return null;
    }

    private boolean tryClickComposeLaunchTab(View node, String targetTab, int depth) {
        if (node == null || depth > 14 || node.getVisibility() != View.VISIBLE) {
            return false;
        }
        AccessibilityNodeProvider provider = node.getAccessibilityNodeProvider();
        if (provider != null) {
            int[] loc = new int[2];
            node.getLocationOnScreen(loc);
            int screenH = node.getResources().getDisplayMetrics().heightPixels;
            // Only inspect bottom navigation bar ComposeViews (bottom 30% of screen)
            if (screenH > 0 && loc[1] >= (int) (screenH * 0.68f)) {
                int[] visited = {0};
                if (scanComposeTabNode(
                        node,
                        provider,
                        AccessibilityNodeProvider.HOST_VIEW_ID,
                        AccessibilityNodeProvider.HOST_VIEW_ID,
                        targetTab,
                        0,
                        visited
                )) {
                    return true;
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            int childCount = Math.min(group.getChildCount(), 32);
            for (int i = 0; i < childCount; i++) {
                if (tryClickComposeLaunchTab(group.getChildAt(i), targetTab, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean scanComposeTabNode(
            View hostView,
            AccessibilityNodeProvider provider,
            int virtualId,
            int clickableAncestorId,
            String targetTab,
            int depth,
            int[] visited
    ) {
        if (depth > 12 || visited[0] >= 80) {
            return false;
        }
        AccessibilityNodeInfo info;
        try {
            info = provider.createAccessibilityNodeInfo(virtualId);
        } catch (Throwable ignored) {
            return false;
        }
        if (info == null) {
            return false;
        }
        visited[0]++;
        try {
            int effectiveClickableId = info.isClickable() ? virtualId : clickableAncestorId;
            String text = info.getText() != null ? info.getText().toString() : "";
            String desc = info.getContentDescription() != null
                    ? info.getContentDescription().toString() : "";
            String resName = info.getViewIdResourceName() != null
                    ? info.getViewIdResourceName() : "";
            if (matchesLaunchTabTarget(targetTab, text, desc, resName)) {
                int clickId = effectiveClickableId != AccessibilityNodeProvider.HOST_VIEW_ID
                        ? effectiveClickableId : virtualId;
                boolean clicked = false;
                if (clickId != AccessibilityNodeProvider.HOST_VIEW_ID) {
                    clicked = provider.performAction(
                            clickId, AccessibilityNodeInfo.ACTION_CLICK, null);
                }
                if (!clicked) {
                    Rect bounds = new Rect();
                    info.getBoundsInScreen(bounds);
                    if (!bounds.isEmpty()) {
                        clicked = dispatchSyntheticTap(hostView, bounds);
                    }
                }
                return clicked;
            }
            for (int childId : extractChildVirtualIds(info)) {
                if (scanComposeTabNode(
                        hostView, provider, childId, effectiveClickableId,
                        targetTab, depth + 1, visited)) {
                    return true;
                }
            }
            return false;
        } finally {
            try {
                info.recycle();
            } catch (Throwable ignored) {
                // Recycle best-effort.
            }
        }
    }

    private static Method findDeclaredOrSuperMethod(
            Class<?> clazz,
            String name,
            Class<?>... params
    ) {
        for (Class<?> cur = clazz;
             cur != null && cur != Object.class && !cur.getName().startsWith("android.");
             cur = cur.getSuperclass()) {
            try {
                return cur.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                // Keep walking Netflix/ExoPlayer class hierarchy (never android.*).
            }
        }
        return null;
    }

    private View findLaunchTabView(View node, String targetTab, int depth) {
        if (node == null || depth > 14 || node.getVisibility() != View.VISIBLE) {
            return null;
        }
        String text = (node instanceof TextView) ? String.valueOf(((TextView) node).getText()) : "";
        CharSequence descSeq = node.getContentDescription();
        String desc = descSeq != null ? descSeq.toString() : "";
        String resName = safeResEntryName(node);
        if (matchesLaunchTabTarget(targetTab, text, desc, resName)) {
            return node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            int childCount = Math.min(group.getChildCount(), 32);
            for (int i = 0; i < childCount; i++) {
                View found = findLaunchTabView(group.getChildAt(i), targetTab, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private void unhookAll(List<XposedInterface.HookHandle> list) {
        for (XposedInterface.HookHandle handle : list) {
            try {
                handle.unhook();
            } catch (Throwable error) {
                debugLog(Log.WARN, "Could not unhook QoL handle: "
                        + error.getClass().getSimpleName());
            }
        }
        list.clear();
    }

    private boolean isVideoPlayerActivity(Activity activity) {
        if (activity == null) return false;
        NetflixRuntimeTargets targets = runtimeTargets;
        return targets != null && NetflixThemeEngine.isVideoPlayerClassName(
                activity.getClass().getName(), targets);
    }
    private boolean isVideoPlayerContext(Context context) {
        Activity activity = unwrapActivity(context);
        if (activity != null) {
            return isVideoPlayerActivity(activity);
        }
        return isVideoPlayerActivity(resumedActivityRef.get());
    }

    private boolean isLaunchSplashContext(Context context) {
        Activity activity = unwrapActivity(context);
        if (activity == null) {
            activity = resumedActivityRef.get();
        }
        if (activity == null) {
            return false;
        }
        String name = activity.getClass().getName();
        return name.contains(".ui.launch.") || name.contains("Splash");
    }

    private static boolean isHomeActivity(Activity activity) {
        if (activity == null) {
            return false;
        }
        String name = activity.getClass().getName();
        return name.endsWith(".HomeActivity") || name.contains(".ui.home.");
    }

    private static Activity unwrapActivity(Context context) {
        Context cur = context;
        for (int hops = 0; cur != null && hops < 8; hops++) {
            if (cur instanceof Activity) {
                return (Activity) cur;
            }
            if (cur instanceof ContextWrapper) {
                cur = ((ContextWrapper) cur).getBaseContext();
            } else {
                break;
            }
        }
        return null;
    }

    private static String safeResEntryName(View view) {
        int id = view.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) {
            return "";
        }
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "qol#" + index + " " + details);
    }

    private void debugLog(int priority, String message) {
        if (debugLogging) {
            safeLog(priority, message);
        }
    }

    private void safeLog(int priority, String message) {
        try {
            module.log(priority, TAG, message);
        } catch (Throwable ignored) {
            // Diagnostics must never interfere with Netflix.
        }
    }
}
