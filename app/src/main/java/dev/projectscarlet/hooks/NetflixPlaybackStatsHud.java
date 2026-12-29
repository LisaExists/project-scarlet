package dev.projectscarlet.hooks;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight, pure-Android-View "Stats for Nerds" overlay and player-controls toggle button
 * for Netflix's {@code PlayerActivity}.
 *
 * <p>Design invariants:
 * <ul>
 *   <li>Zero Compose or external library dependencies (runs directly inside Netflix's process).</li>
 *   <li>Toggle button ({@link #TAG_TOGGLE_BUTTON}) stays {@link View#GONE} and non-clickable
 *       whenever Netflix's player controls are hidden, locked, or loading, fading smoothly in
 *       exact sync with Netflix's top bar.</li>
 *   <li>HUD card ({@link #TAG_STATS_HUD}) root and text rows are non-clickable and non-focusable
 *       so taps, double-taps, and gestures pass cleanly through to Netflix's player; only its
 *       compact {@code ×} close button intercepts clicks.</li>
 *   <li>The 1-second telemetry refresh ticker runs exclusively while {@code enabled && hudOpen &&
 *       activityResumed} and stops immediately on pause, destroy, close, or disable.</li>
 * </ul>
 */
public final class NetflixPlaybackStatsHud {
    public static final String TAG_TOGGLE_BUTTON = "scarlet_stats_toggle_v1";
    public static final String TAG_STATS_HUD = "scarlet_stats_hud_v1";
    public static final String TAG_QUALITY_BUTTON = "scarlet_quality_btn_v1";
    public static final String TAG_QUALITY_MENU = "scarlet_quality_menu_v1";

    static final float LANDSCAPE_MIN_WIDTH_DP = 560.0f;
    static final int MAX_TOP_BAR_ACTIONS = 3;
    static final int LANDSCAPE_HUD_MAX_WIDTH_DP = 265;
    static final int PORTRAIT_HUD_MAX_WIDTH_DP = 240;
    static final int QUALITY_MENU_MAX_WIDTH_DP = 300;
    static final float QUALITY_MENU_MAX_HEIGHT_FRACTION = 0.70f;

    private static final long REFRESH_INTERVAL_MS = 1000L;
    private static final long TOGGLE_ANIM_DURATION_MS = 150L;

    private static final int COLOR_HUD_BG = 0xCC0D0D12;
    private static final int COLOR_HUD_BORDER = 0x2EFFFFFF;
    private static final int COLOR_HEADER_TITLE = 0xB3FFFFFF;
    private static final int COLOR_LABEL_TEXT = 0x99FFFFFF;
    private static final int COLOR_VALUE_TEXT = 0xF2FFFFFF;
    private static final int COLOR_CRIMSON = 0xFFE50914;
    private static final int COLOR_LIVE_BADGE_BG = 0x33FFFFFF;
    private static final int COLOR_TOGGLE_IDLE_BG = 0x24000000;
    private static final int COLOR_TOGGLE_IDLE_GLYPH = 0xD9FFFFFF;
    private static final int COLOR_TOGGLE_ACTIVE_BG = 0x33FFFFFF;
    private static final int COLOR_TOGGLE_ACTIVE_STROKE = 0x80FFFFFF;
    private static final int COLOR_TOGGLE_ACTIVE_GLYPH = 0xF2FFFFFF;
    private static final int COLOR_CLOSE_GLYPH = 0xB3FFFFFF;
    private static final int COLOR_QUALITY_PILL_BG = 0x38000000;
    private static final int COLOR_QUALITY_PILL_BORDER = 0x4DFFFFFF;
    private static final int COLOR_QUALITY_PILL_LOCKED_BG = 0x52240608;
    private static final int COLOR_QUALITY_PILL_LOCKED_BORDER = 0xB3E50914;
    private static final int COLOR_HUD_QUALITY_CHIP_BG = 0x26FFFFFF;
    private static final int COLOR_HUD_QUALITY_CHIP_BORDER = 0x4DFFFFFF;
    private static final int COLOR_MENU_SCRIM = 0x80000000;
    private static final int COLOR_MENU_BG = 0xE60D0D12;
    private static final int COLOR_MENU_BORDER = 0x33FFFFFF;
    private static final int COLOR_MENU_DIVIDER = 0x26FFFFFF;
    private static final int COLOR_MENU_ROW_SELECTED_BG = 0x2EE50914;
    private static final int COLOR_MENU_ROW_SELECTED_BORDER = 0x80E50914;
    private static final int COLOR_MENU_ROW_IDLE_BG = 0x12FFFFFF;

    /** Immutable playback telemetry snapshot rendered by the Stats for Nerds HUD. */
    public static final class StatsData {
        public static final StatsData EMPTY = new Builder().build();

        public final boolean hasSession;
        public final long videoBitrateBps;
        public final long maxVideoBitrateBps;
        public final long aseChosenBitrateBps;
        public final int videoWidth;
        public final int videoHeight;
        public final int maxVideoWidth;
        public final int maxVideoHeight;
        public final float videoFps;
        public final int videoTrackCount;
        public final String videoMimeType;
        public final String videoCodecs;
        public final long audioBitrateBps;
        public final String audioMimeType;
        public final String audioCodecs;
        public final int audioChannels;
        public final int audioSampleRate;
        public final String audioLanguage;
        public final long bandwidthEstimateBps;
        public final long bufferedDurationMs;
        public final boolean isLive;
        public final boolean forcedMaxEnabled;
        public final boolean activelyOverrodeAse;
        public final int bypassedCapKbps;

        public StatsData(
                boolean hasSession,
                long videoBitrateBps,
                long maxVideoBitrateBps,
                long aseChosenBitrateBps,
                int videoWidth,
                int videoHeight,
                int maxVideoWidth,
                int maxVideoHeight,
                float videoFps,
                int videoTrackCount,
                String videoMimeType,
                String videoCodecs,
                long audioBitrateBps,
                String audioMimeType,
                String audioCodecs,
                int audioChannels,
                int audioSampleRate,
                String audioLanguage,
                long bandwidthEstimateBps,
                long bufferedDurationMs,
                boolean isLive,
                boolean forcedMaxEnabled,
                boolean activelyOverrodeAse,
                int bypassedCapKbps
        ) {
            this.hasSession = hasSession;
            this.videoBitrateBps = videoBitrateBps;
            this.maxVideoBitrateBps = maxVideoBitrateBps;
            this.aseChosenBitrateBps = aseChosenBitrateBps;
            this.videoWidth = videoWidth;
            this.videoHeight = videoHeight;
            this.maxVideoWidth = maxVideoWidth;
            this.maxVideoHeight = maxVideoHeight;
            this.videoFps = videoFps;
            this.videoTrackCount = videoTrackCount;
            this.videoMimeType = nonNull(videoMimeType);
            this.videoCodecs = nonNull(videoCodecs);
            this.audioBitrateBps = audioBitrateBps;
            this.audioMimeType = nonNull(audioMimeType);
            this.audioCodecs = nonNull(audioCodecs);
            this.audioChannels = audioChannels;
            this.audioSampleRate = audioSampleRate;
            this.audioLanguage = nonNull(audioLanguage);
            this.bandwidthEstimateBps = bandwidthEstimateBps;
            this.bufferedDurationMs = bufferedDurationMs;
            this.isLive = isLive;
            this.forcedMaxEnabled = forcedMaxEnabled;
            this.activelyOverrodeAse = activelyOverrodeAse;
            this.bypassedCapKbps = bypassedCapKbps;
        }

        /** Fluent builder for constructing immutable {@link StatsData} instances. */
        public static final class Builder {
            private boolean hasSession;
            private long videoBitrateBps;
            private long maxVideoBitrateBps;
            private long aseChosenBitrateBps;
            private int videoWidth;
            private int videoHeight;
            private int maxVideoWidth;
            private int maxVideoHeight;
            private float videoFps;
            private int videoTrackCount;
            private String videoMimeType = "";
            private String videoCodecs = "";
            private long audioBitrateBps;
            private String audioMimeType = "";
            private String audioCodecs = "";
            private int audioChannels;
            private int audioSampleRate;
            private String audioLanguage = "";
            private long bandwidthEstimateBps;
            private long bufferedDurationMs = -1L;
            private boolean isLive;
            private boolean forcedMaxEnabled;
            private boolean activelyOverrodeAse;
            private int bypassedCapKbps;

            public Builder hasSession(boolean hasSession) {
                this.hasSession = hasSession;
                return this;
            }

            public Builder videoBitrateBps(long videoBitrateBps) {
                this.videoBitrateBps = videoBitrateBps;
                return this;
            }

            public Builder maxVideoBitrateBps(long maxVideoBitrateBps) {
                this.maxVideoBitrateBps = maxVideoBitrateBps;
                return this;
            }

            public Builder aseChosenBitrateBps(long aseChosenBitrateBps) {
                this.aseChosenBitrateBps = aseChosenBitrateBps;
                return this;
            }

            public Builder videoWidth(int videoWidth) {
                this.videoWidth = videoWidth;
                return this;
            }

            public Builder videoHeight(int videoHeight) {
                this.videoHeight = videoHeight;
                return this;
            }

            public Builder maxVideoWidth(int maxVideoWidth) {
                this.maxVideoWidth = maxVideoWidth;
                return this;
            }

            public Builder maxVideoHeight(int maxVideoHeight) {
                this.maxVideoHeight = maxVideoHeight;
                return this;
            }

            public Builder videoFps(float videoFps) {
                this.videoFps = videoFps;
                return this;
            }

            public Builder videoTrackCount(int videoTrackCount) {
                this.videoTrackCount = videoTrackCount;
                return this;
            }

            public Builder videoMimeType(String videoMimeType) {
                this.videoMimeType = nonNull(videoMimeType);
                return this;
            }

            public Builder videoCodecs(String videoCodecs) {
                this.videoCodecs = nonNull(videoCodecs);
                return this;
            }

            public Builder audioBitrateBps(long audioBitrateBps) {
                this.audioBitrateBps = audioBitrateBps;
                return this;
            }

            public Builder audioMimeType(String audioMimeType) {
                this.audioMimeType = nonNull(audioMimeType);
                return this;
            }

            public Builder audioCodecs(String audioCodecs) {
                this.audioCodecs = nonNull(audioCodecs);
                return this;
            }

            public Builder audioChannels(int audioChannels) {
                this.audioChannels = audioChannels;
                return this;
            }

            public Builder audioSampleRate(int audioSampleRate) {
                this.audioSampleRate = audioSampleRate;
                return this;
            }

            public Builder audioLanguage(String audioLanguage) {
                this.audioLanguage = nonNull(audioLanguage);
                return this;
            }

            public Builder bandwidthEstimateBps(long bandwidthEstimateBps) {
                this.bandwidthEstimateBps = bandwidthEstimateBps;
                return this;
            }

            public Builder bufferedDurationMs(long bufferedDurationMs) {
                this.bufferedDurationMs = bufferedDurationMs;
                return this;
            }

            public Builder isLive(boolean isLive) {
                this.isLive = isLive;
                return this;
            }

            public Builder forcedMaxEnabled(boolean forcedMaxEnabled) {
                this.forcedMaxEnabled = forcedMaxEnabled;
                return this;
            }

            public Builder activelyOverrodeAse(boolean activelyOverrodeAse) {
                this.activelyOverrodeAse = activelyOverrodeAse;
                return this;
            }

            public Builder bypassedCapKbps(int bypassedCapKbps) {
                this.bypassedCapKbps = bypassedCapKbps;
                return this;
            }

            public StatsData build() {
                return new StatsData(
                        hasSession,
                        videoBitrateBps,
                        maxVideoBitrateBps,
                        aseChosenBitrateBps,
                        videoWidth,
                        videoHeight,
                        maxVideoWidth,
                        maxVideoHeight,
                        videoFps,
                        videoTrackCount,
                        videoMimeType,
                        videoCodecs,
                        audioBitrateBps,
                        audioMimeType,
                        audioCodecs,
                        audioChannels,
                        audioSampleRate,
                        audioLanguage,
                        bandwidthEstimateBps,
                        bufferedDurationMs,
                        isLive,
                        forcedMaxEnabled,
                        activelyOverrodeAse,
                        bypassedCapKbps
                );
            }
        }
    }

    /** Supplies live playback telemetry on demand (polled on the main thread every 1s when open). */
    public interface TelemetrySource {
        StatsData capture();
    }

    /** Immutable representation of a server-delivered video stream shown in the quality picker. */
    public static final class QualityOption {
        public final int index;
        public final int width;
        public final int height;
        public final int bitrateBps;
        public final float fps;
        public final String codecLabel;
        public final boolean excluded;

        public QualityOption(
                int index,
                int width,
                int height,
                int bitrateBps,
                float fps,
                String codecLabel,
                boolean excluded
        ) {
            this.index = Math.max(0, index);
            this.width = Math.max(0, width);
            this.height = Math.max(0, height);
            this.bitrateBps = Math.max(0, bitrateBps);
            this.fps = (Float.isNaN(fps) || Float.isInfinite(fps) || fps < 0f) ? 0f : fps;
            this.codecLabel = nonNull(codecLabel);
            this.excluded = excluded;
        }
    }

    /** Decoupled controller bridging the Quality Picker UI to {@link NetflixPlaybackAbrController}. */
    public interface QualityController {
        List<QualityOption> getAvailableTracks();
        String getCurrentMode();
        int getManualTrackIndex();
        void selectAuto();
        void selectHighest();
        void selectTrack(int index);
    }

    /** Pure-Java layout output for positioning the Stats toggle button. */
    public static final class ToggleLayout {
        public final int topMarginPx;
        public final int endMarginPx;
        public final boolean landscape;
        public final int clampedActionsCount;

        public ToggleLayout(
                int topMarginPx,
                int endMarginPx,
                boolean landscape,
                int clampedActionsCount
        ) {
            this.topMarginPx = topMarginPx;
            this.endMarginPx = endMarginPx;
            this.landscape = landscape;
            this.clampedActionsCount = clampedActionsCount;
        }
    }

    private static final class HudViewHolder {
        final MaxWidthLinearLayout root;
        final TextView forcedMaxBadge;
        final TextView liveBadge;
        final TextView qualityChip;
        final TextView waitingRow;
        final View detailsContainer;
        final TextView videoValue;
        final TextView resValue;
        final TextView codecValue;
        final TextView audioValue;
        final TextView netValue;
        final TextView bufValue;

        HudViewHolder(
                MaxWidthLinearLayout root,
                TextView forcedMaxBadge,
                TextView liveBadge,
                TextView qualityChip,
                TextView waitingRow,
                View detailsContainer,
                TextView videoValue,
                TextView resValue,
                TextView codecValue,
                TextView audioValue,
                TextView netValue,
                TextView bufValue
        ) {
            this.root = root;
            this.forcedMaxBadge = forcedMaxBadge;
            this.liveBadge = liveBadge;
            this.qualityChip = qualityChip;
            this.waitingRow = waitingRow;
            this.detailsContainer = detailsContainer;
            this.videoValue = videoValue;
            this.resValue = resValue;
            this.codecValue = codecValue;
            this.audioValue = audioValue;
            this.netValue = netValue;
            this.bufValue = bufValue;
        }
    }

    private final TelemetrySource telemetrySource;
    private final Handler mainHandler;

    // All mutable UI/lifecycle state is touched strictly on the main thread.
    private boolean enabled;
    private boolean qualityPickerEnabled;
    private QualityController qualityController;
    private boolean activityResumed;
    private boolean hudOpen;
    private boolean qualityMenuOpen;
    private boolean controlsVisible;
    private int topBarActionsCount;
    private boolean tickerRunning;

    private int safeLeftPx;
    private int safeTopPx;
    private int safeRightPx;

    private WeakReference<Activity> currentActivityRef = new WeakReference<>(null);
    private WeakReference<View> decorWithListenerRef = new WeakReference<>(null);
    private View.OnLayoutChangeListener decorLayoutListener;
    private StatsToggleButtonView toggleButton;
    private QualityPillButtonView qualityButton;
    private FrameLayout qualityMenuOverlay;
    private MaxHeightScrollView qualityMenuScroll;
    private HudViewHolder hudHolder;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!tickerRunning || !enabled || !activityResumed || !hudOpen) {
                stopRefreshTicker();
                return;
            }
            Activity activity = getActivePlayerActivity();
            if (activity == null) {
                stopRefreshTicker();
                return;
            }
            renderHudData();
            updateQualityButtonState();
            mainHandler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };

    public NetflixPlaybackStatsHud(TelemetrySource telemetrySource) {
        this.telemetrySource = telemetrySource;
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    /** Enables or disables the Stats for Nerds toggle & HUD overlay (safe from any thread). */
    public void setEnabled(boolean enabled) {
        runOnMain(() -> applyEnabledState(enabled));
    }

    /** Enables or disables the player-controls Quality Picker pill (safe from any thread). */
    public void setQualityPickerEnabled(boolean enabled) {
        runOnMain(() -> applyQualityPickerEnabledState(enabled));
    }

    /** Sets the decoupled quality controller used by the Quality Picker and HUD chip. */
    public void setQualityController(QualityController controller) {
        runOnMain(() -> {
            this.qualityController = controller;
            if (hudHolder != null) {
                hudHolder.qualityChip.setVisibility(controller != null ? View.VISIBLE : View.GONE);
            }
            updateQualityButtonState();
        });
    }

    private boolean isAnyOverlayEnabled() {
        return enabled || qualityPickerEnabled;
    }

    /** Called when Netflix's {@code PlayerActivity} resumes (safe from any thread). */
    public void onPlayerActivityResumed(Activity activity) {
        if (activity == null) {
            return;
        }
        runOnMain(() -> handleActivityResumed(activity));
    }

    /** Called when Netflix's {@code PlayerActivity} pauses (safe from any thread). */
    public void onPlayerActivityPaused(Activity activity) {
        runOnMain(() -> handleActivityPaused(activity));
    }

    /** Called when Netflix's {@code PlayerActivity} is destroyed (safe from any thread). */
    public void onPlayerActivityDestroyed(Activity activity) {
        runOnMain(() -> handleActivityDestroyed(activity));
    }

    /**
     * Synchronizes toggle button visibility and Top Bar offset with Netflix's Compose
     * {@code PlayerUiState} / {@code PlayerTopBarState} (safe from any thread).
     */
    public void onPlayerControlsState(boolean controlsVisible, int topBarActionsCount) {
        final int clamped = clampTopBarActions(topBarActionsCount);
        runOnMain(() -> handleControlsState(controlsVisible, clamped));
    }

    // -------------------------------------------------------------------------
    // Main-thread lifecycle & overlay state machine
    // -------------------------------------------------------------------------

    private void applyEnabledState(boolean newEnabled) {
        this.enabled = newEnabled;
        Activity activity = getActivePlayerActivity();
        if (!newEnabled) {
            this.hudOpen = false;
            stopRefreshTicker();
            detachStatsOverlays(currentActivityRef.get());
            if (!qualityPickerEnabled) {
                closeQualityMenu(currentActivityRef.get());
                detachAllOverlays(currentActivityRef.get());
            } else if (activity != null && activityResumed) {
                updateQualityButtonLayoutParams(activity);
            }
            return;
        }
        if (activity != null && activityResumed) {
            readInitialInsets(activity);
            attachDecorLayoutListener(activity);
            ensureToggleAttached(activity);
            syncToggleVisibility(false);
            if (qualityPickerEnabled) {
                updateQualityButtonLayoutParams(activity);
            }
            if (hudOpen) {
                ensureHudAttached(activity);
                renderHudData();
                startRefreshTicker();
            }
        }
    }

    private void applyQualityPickerEnabledState(boolean newQualityEnabled) {
        this.qualityPickerEnabled = newQualityEnabled;
        Activity activity = getActivePlayerActivity();
        if (!newQualityEnabled) {
            detachQualityButton(currentActivityRef.get());
            if (!enabled) {
                closeQualityMenu(currentActivityRef.get());
                detachAllOverlays(currentActivityRef.get());
            }
            return;
        }
        if (activity != null && activityResumed) {
            readInitialInsets(activity);
            attachDecorLayoutListener(activity);
            ensureQualityButtonAttached(activity);
            updateQualityButtonState();
            syncQualityButtonVisibility(false);
        }
    }

    private void handleActivityResumed(Activity activity) {
        Activity previous = currentActivityRef.get();
        if (previous != activity) {
            detachAllOverlays(previous);
            this.hudOpen = false;
            this.qualityMenuOpen = false;
            this.safeLeftPx = 0;
            this.safeTopPx = 0;
            this.safeRightPx = 0;
            this.currentActivityRef = new WeakReference<>(activity);
        }
        this.activityResumed = true;

        if (!isAnyOverlayEnabled() || activity.isFinishing() || activity.isDestroyed()) {
            stopRefreshTicker();
            detachAllOverlays(activity);
            return;
        }

        readInitialInsets(activity);
        attachDecorLayoutListener(activity);

        if (enabled) {
            ensureToggleAttached(activity);
            syncToggleVisibility(false);
            if (hudOpen) {
                ensureHudAttached(activity);
                renderHudData();
                startRefreshTicker();
            }
        } else {
            stopRefreshTicker();
            detachStatsOverlays(activity);
        }

        if (qualityPickerEnabled) {
            ensureQualityButtonAttached(activity);
            updateQualityButtonState();
            syncQualityButtonVisibility(false);
        } else {
            detachQualityButton(activity);
        }
    }

    private void handleActivityPaused(Activity activity) {
        Activity current = currentActivityRef.get();
        if (activity != null && activity != current) {
            // Stale activity pausing after a newer PlayerActivity already resumed.
            removeTaggedViewsFromActivity(activity);
            return;
        }
        this.activityResumed = false;
        this.controlsVisible = false;
        this.qualityMenuOpen = false;
        stopRefreshTicker();
        detachAllOverlays(activity != null ? activity : current);
    }

    private void handleActivityDestroyed(Activity activity) {
        Activity current = currentActivityRef.get();
        if (activity != null && activity != current) {
            removeTaggedViewsFromActivity(activity);
            return;
        }
        this.activityResumed = false;
        this.hudOpen = false;
        this.qualityMenuOpen = false;
        this.controlsVisible = false;
        this.topBarActionsCount = 0;
        stopRefreshTicker();
        detachAllOverlays(activity != null ? activity : current);
        this.currentActivityRef = new WeakReference<>(null);
    }

    private void handleControlsState(boolean visible, int clampedActions) {
        boolean actionsChanged = this.topBarActionsCount != clampedActions;
        this.controlsVisible = visible;
        this.topBarActionsCount = clampedActions;

        if (!isAnyOverlayEnabled() || !activityResumed) {
            return;
        }
        Activity activity = getActivePlayerActivity();
        if (activity == null) {
            return;
        }
        if (enabled) {
            ensureToggleAttached(activity);
            if (actionsChanged) {
                updateToggleLayoutParams(activity);
            }
            syncToggleVisibility(true);
        }
        if (qualityPickerEnabled) {
            ensureQualityButtonAttached(activity);
            if (actionsChanged) {
                updateQualityButtonLayoutParams(activity);
            }
            updateQualityButtonState();
            syncQualityButtonVisibility(true);
        }
    }

    private void onToggleClicked() {
        if (!enabled || !activityResumed) {
            return;
        }
        Activity activity = getActivePlayerActivity();
        if (activity == null) {
            return;
        }
        this.hudOpen = !this.hudOpen;
        if (toggleButton != null) {
            toggleButton.setActive(this.hudOpen);
        }
        if (this.hudOpen) {
            ensureHudAttached(activity);
            renderHudData();
            startRefreshTicker();
        } else {
            stopRefreshTicker();
            detachHudCard(activity);
        }
    }

    private void onHudCloseClicked() {
        this.hudOpen = false;
        stopRefreshTicker();
        if (toggleButton != null) {
            toggleButton.setActive(false);
        }
        detachHudCard(currentActivityRef.get());
    }

    private void onQualityPillClicked() {
        if (!isAnyOverlayEnabled() || !activityResumed || qualityController == null) {
            return;
        }
        Activity activity = getActivePlayerActivity();
        if (activity == null) {
            return;
        }
        if (qualityMenuOpen) {
            closeQualityMenu(activity);
        } else {
            openQualityMenu(activity);
        }
    }

    private void onHudQualityChipClicked() {
        if (!activityResumed || qualityController == null) {
            return;
        }
        Activity activity = getActivePlayerActivity();
        if (activity == null) {
            return;
        }
        openQualityMenu(activity);
    }

    private void openQualityMenu(Activity activity) {
        if (activity == null || qualityController == null) {
            return;
        }
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            closeQualityMenu(activity);

            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int screenH = root.getHeight() > 0 ? root.getHeight() : dm.heightPixels;
            int maxScrollH = Math.max(dpToPx(activity, 140),
                    Math.round(screenH * QUALITY_MENU_MAX_HEIGHT_FRACTION) - dpToPx(activity, 64));

            FrameLayout scrim = new FrameLayout(activity);
            scrim.setTag(TAG_QUALITY_MENU);
            scrim.setBackgroundColor(COLOR_MENU_SCRIM);
            scrim.setClickable(true);
            scrim.setFocusable(true);
            scrim.setElevation(dpToPx(activity, 14));
            scrim.setOnClickListener(v -> closeQualityMenu(getActivePlayerActivity()));

            MaxWidthLinearLayout card = new MaxWidthLinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setMaxWidthPx(dpToPx(activity, QUALITY_MENU_MAX_WIDTH_DP));
            card.setClickable(true);
            card.setFocusable(true);
            int padH = dpToPx(activity, 14);
            int padV = dpToPx(activity, 12);
            card.setPadding(padH, padV, padH, padV);

            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setShape(GradientDrawable.RECTANGLE);
            cardBg.setColor(COLOR_MENU_BG);
            cardBg.setCornerRadius(dpToPx(activity, 12));
            cardBg.setStroke(Math.max(1, dpToPx(activity, 1)), COLOR_MENU_BORDER);
            card.setBackground(cardBg);

            // Header: "VIDEO QUALITY" + subtitle "Server-provided streams" + close (×)
            LinearLayout header = new LinearLayout(activity);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            headerLp.bottomMargin = dpToPx(activity, 10);
            card.addView(header, headerLp);

            LinearLayout titleCol = new LinearLayout(activity);
            titleCol.setOrientation(LinearLayout.VERTICAL);
            header.addView(titleCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

            TextView titleView = new TextView(activity);
            titleView.setText("VIDEO QUALITY");
            titleView.setTextColor(0xE6FFFFFF);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.0f);
            titleView.setTypeface(Typeface.DEFAULT_BOLD);
            titleView.setLetterSpacing(0.06f);
            titleView.setSingleLine(true);
            titleCol.addView(titleView);

            TextView subtitleView = new TextView(activity);
            subtitleView.setText("Server-provided streams");
            subtitleView.setTextColor(0x8CFFFFFF);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.0f);
            subtitleView.setSingleLine(true);
            titleCol.addView(subtitleView);

            HudCloseButtonView closeBtn = new HudCloseButtonView(activity);
            closeBtn.setContentDescription("Close Video Quality");
            closeBtn.setClickable(true);
            closeBtn.setFocusable(true);
            closeBtn.setOnClickListener(v -> closeQualityMenu(getActivePlayerActivity()));
            int closeSize = dpToPx(activity, 28);
            LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(closeSize, closeSize);
            closeLp.setMarginStart(dpToPx(activity, 8));
            header.addView(closeBtn, closeLp);

            MaxHeightScrollView scroll = new MaxHeightScrollView(activity);
            scroll.setMaxHeightPx(maxScrollH);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.setFillViewport(false);

            LinearLayout listContainer = new LinearLayout(activity);
            listContainer.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(listContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            List<QualityOption> tracks = qualityController.getAvailableTracks();
            if (tracks == null) {
                tracks = Collections.emptyList();
            }
            String rawMode = qualityController.getCurrentMode();
            String currentMode = rawMode == null ? "AUTO" : rawMode.trim().toUpperCase(Locale.US);
            int manualIdx = qualityController.getManualTrackIndex();

            // Row 1: Auto (Netflix ABR)
            addQualityMenuRow(
                    activity,
                    listContainer,
                    "Auto (Netflix ABR)",
                    "Adaptive stream quality",
                    "AUTO".equals(currentMode),
                    false,
                    () -> {
                        if (qualityController != null) {
                            qualityController.selectAuto();
                        }
                        onQualitySelectionCommitted();
                    }
            );

            // Row 2: Highest Available
            String highestDetail = null;
            if (!tracks.isEmpty()) {
                QualityOption top = tracks.get(0);
                StringBuilder topSb = new StringBuilder();
                if (top.height > 0) {
                    topSb.append(top.height).append('p');
                }
                if (top.bitrateBps > 0) {
                    appendDotSeparator(topSb);
                    topSb.append(formatBitrateMbps(top.bitrateBps));
                }
                if (topSb.length() > 0) {
                    highestDetail = topSb.toString();
                }
            }
            addQualityMenuRow(
                    activity,
                    listContainer,
                    "Highest Available",
                    highestDetail,
                    "HIGHEST".equals(currentMode),
                    false,
                    () -> {
                        if (qualityController != null) {
                            qualityController.selectHighest();
                        }
                        onQualitySelectionCommitted();
                    }
            );

            // Subtle divider
            View divider = new View(activity);
            divider.setBackgroundColor(COLOR_MENU_DIVIDER);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.max(1, dpToPx(activity, 1))
            );
            divLp.topMargin = dpToPx(activity, 6);
            divLp.bottomMargin = dpToPx(activity, 6);
            listContainer.addView(divider, divLp);

            // Server-delivered track rows
            if (tracks.isEmpty()) {
                TextView emptyRow = new TextView(activity);
                emptyRow.setText("Waiting for server video streams\u2026");
                emptyRow.setTextColor(COLOR_LABEL_TEXT);
                emptyRow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                int ePad = dpToPx(activity, 8);
                emptyRow.setPadding(ePad, ePad, ePad, ePad);
                listContainer.addView(emptyRow);
            } else {
                for (QualityOption option : tracks) {
                    boolean selected = "MANUAL".equals(currentMode) && option.index == manualIdx;
                    String label = formatQualityOptionLabel(option);
                    String sub = option.excluded ? "Temporarily unavailable on CDN" : null;
                    final int targetIdx = option.index;
                    addQualityMenuRow(
                            activity,
                            listContainer,
                            label,
                            sub,
                            selected,
                            option.excluded,
                            () -> {
                                if (qualityController != null) {
                                    qualityController.selectTrack(targetIdx);
                                }
                                onQualitySelectionCommitted();
                            }
                    );
                }
            }

            card.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                    dpToPx(activity, QUALITY_MENU_MAX_WIDTH_DP),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
            );
            int margin = dpToPx(activity, 16);
            cardLp.setMargins(margin, margin, margin, margin);
            scrim.addView(card, cardLp);

            root.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
            this.qualityMenuOverlay = scrim;
            this.qualityMenuScroll = scroll;
            this.qualityMenuOpen = true;
        } catch (Throwable ignored) {
            // Quality picker overlay must never disrupt Netflix playback.
        }
    }

    private void addQualityMenuRow(
            Activity activity,
            LinearLayout parent,
            String title,
            String subtitle,
            boolean selected,
            boolean dimmed,
            Runnable onClick
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setAlpha(dimmed ? 0.45f : 1.0f);
        int padH = dpToPx(activity, 10);
        int padV = dpToPx(activity, 8);
        row.setPadding(padH, padV, padH, padV);

        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setShape(GradientDrawable.RECTANGLE);
        rowBg.setCornerRadius(dpToPx(activity, 8));
        if (selected) {
            rowBg.setColor(COLOR_MENU_ROW_SELECTED_BG);
            rowBg.setStroke(Math.max(1, dpToPx(activity, 1)), COLOR_MENU_ROW_SELECTED_BORDER);
        } else {
            rowBg.setColor(COLOR_MENU_ROW_IDLE_BG);
        }
        row.setBackground(rowBg);

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        row.addView(textCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView titleView = new TextView(activity);
        titleView.setText(title);
        titleView.setTextColor(selected ? 0xFFFFFFFF : COLOR_VALUE_TEXT);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.0f);
        titleView.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleView);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subView = new TextView(activity);
            subView.setText(subtitle);
            subView.setTextColor(COLOR_LABEL_TEXT);
            subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.0f);
            subView.setSingleLine(true);
            subView.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subView);
        }

        if (selected) {
            TextView check = new TextView(activity);
            check.setText("\u2713");
            check.setTextColor(COLOR_CRIMSON);
            check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.0f);
            check.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            checkLp.setMarginStart(dpToPx(activity, 8));
            row.addView(check, checkLp);
        }

        row.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rowLp.bottomMargin = dpToPx(activity, 5);
        parent.addView(row, rowLp);
    }

    private void onQualitySelectionCommitted() {
        closeQualityMenu(getActivePlayerActivity());
        updateQualityButtonState();
        if (hudOpen) {
            renderHudData();
        }
    }

    private void closeQualityMenu(Activity activity) {
        this.qualityMenuOpen = false;
        try {
            if (qualityMenuOverlay != null) {
                detachFromParent(qualityMenuOverlay);
                qualityMenuOverlay = null;
            }
            qualityMenuScroll = null;
            if (activity != null) {
                FrameLayout root = getDecorFrame(activity);
                if (root != null) {
                    removeViewByTag(root, TAG_QUALITY_MENU);
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void startRefreshTicker() {
        mainHandler.removeCallbacks(refreshRunnable);
        tickerRunning = true;
        mainHandler.postDelayed(refreshRunnable, REFRESH_INTERVAL_MS);
    }

    private void stopRefreshTicker() {
        tickerRunning = false;
        mainHandler.removeCallbacks(refreshRunnable);
    }

    // -------------------------------------------------------------------------
    // DecorView attachment, insets, layout & animation
    // -------------------------------------------------------------------------

    private void ensureToggleAttached(Activity activity) {
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            if (toggleButton == null || toggleButton.getContext() != activity) {
                removeViewByTag(root, TAG_TOGGLE_BUTTON);
                StatsToggleButtonView btn = new StatsToggleButtonView(activity);
                btn.setTag(TAG_TOGGLE_BUTTON);
                btn.setContentDescription("Toggle Stats for Nerds");
                btn.setElevation(dpToPx(activity, 11));
                btn.setActive(hudOpen);
                btn.setVisibility(View.GONE);
                btn.setAlpha(0f);
                btn.setClickable(false);
                btn.setFocusable(false);
                btn.setOnClickListener(v -> onToggleClicked());
                btn.setOnApplyWindowInsetsListener((v, insets) -> {
                    if (updateSafeInsets(insets)) {
                        Activity act = getActivePlayerActivity();
                        if (act != null) {
                            updateToggleLayoutParams(act);
                            updateQualityButtonLayoutParams(act);
                            updateHudLayoutParams(act);
                        }
                    }
                    return insets;
                });
                toggleButton = btn;
            }
            if (toggleButton.getParent() != root) {
                detachFromParent(toggleButton);
                root.addView(toggleButton, buildToggleLayoutParams(activity, root));
                toggleButton.requestApplyInsets();
            } else {
                updateToggleLayoutParams(activity);
            }
            toggleButton.setActive(hudOpen);
        } catch (Throwable ignored) {
            // Overlay must never disrupt Netflix playback.
        }
    }

    private void ensureHudAttached(Activity activity) {
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            if (hudHolder == null || hudHolder.root.getContext() != activity) {
                removeViewByTag(root, TAG_STATS_HUD);
                hudHolder = buildHudView(activity);
                hudHolder.root.setOnApplyWindowInsetsListener((v, insets) -> {
                    if (updateSafeInsets(insets)) {
                        Activity act = getActivePlayerActivity();
                        if (act != null) {
                            updateToggleLayoutParams(act);
                            updateQualityButtonLayoutParams(act);
                            updateHudLayoutParams(act);
                        }
                    }
                    return insets;
                });
            }
            if (hudHolder.root.getParent() != root) {
                detachFromParent(hudHolder.root);
                root.addView(hudHolder.root, buildHudLayoutParams(activity, root));
                hudHolder.root.requestApplyInsets();
                // Keep toggle button, quality pill, and quality menu above HUD card in Z-order.
                if (toggleButton != null && toggleButton.getParent() == root) {
                    toggleButton.bringToFront();
                }
                if (qualityButton != null && qualityButton.getParent() == root) {
                    qualityButton.bringToFront();
                }
                if (qualityMenuOverlay != null && qualityMenuOverlay.getParent() == root) {
                    qualityMenuOverlay.bringToFront();
                }
            } else {
                updateHudLayoutParams(activity);
            }
            hudHolder.qualityChip.setVisibility(
                    qualityController != null ? View.VISIBLE : View.GONE);
        } catch (Throwable ignored) {
            // Overlay must never disrupt Netflix playback.
        }
    }

    private void ensureQualityButtonAttached(Activity activity) {
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            if (qualityButton == null || qualityButton.getContext() != activity) {
                removeViewByTag(root, TAG_QUALITY_BUTTON);
                QualityPillButtonView pill = new QualityPillButtonView(activity);
                pill.setTag(TAG_QUALITY_BUTTON);
                pill.setContentDescription("Video Quality");
                pill.setElevation(dpToPx(activity, 11));
                pill.setVisibility(View.GONE);
                pill.setAlpha(0f);
                pill.setClickable(false);
                pill.setFocusable(false);
                pill.setOnClickListener(v -> onQualityPillClicked());
                pill.setOnApplyWindowInsetsListener((v, insets) -> {
                    if (updateSafeInsets(insets)) {
                        Activity act = getActivePlayerActivity();
                        if (act != null) {
                            updateToggleLayoutParams(act);
                            updateQualityButtonLayoutParams(act);
                            updateHudLayoutParams(act);
                        }
                    }
                    return insets;
                });
                qualityButton = pill;
            }
            if (qualityButton.getParent() != root) {
                detachFromParent(qualityButton);
                root.addView(qualityButton, buildQualityPillLayoutParams(activity, root));
                qualityButton.requestApplyInsets();
            } else {
                updateQualityButtonLayoutParams(activity);
            }
            updateQualityButtonState();
        } catch (Throwable ignored) {
            // Overlay must never disrupt Netflix playback.
        }
    }

    private void updateQualityButtonState() {
        if (qualityButton == null) {
            return;
        }
        try {
            String mode = qualityController != null ? qualityController.getCurrentMode() : "AUTO";
            int activeHeight = 0;
            if (telemetrySource != null) {
                StatsData data = telemetrySource.capture();
                if (data != null && data.hasSession && data.videoHeight > 0) {
                    activeHeight = data.videoHeight;
                }
            }
            if (activeHeight <= 0 && qualityController != null) {
                String normMode = mode == null ? "" : mode.trim().toUpperCase(Locale.US);
                List<QualityOption> tracks = qualityController.getAvailableTracks();
                if (tracks != null && !tracks.isEmpty()) {
                    if ("MANUAL".equals(normMode)) {
                        int manualIdx = qualityController.getManualTrackIndex();
                        for (QualityOption opt : tracks) {
                            if (opt.index == manualIdx && opt.height > 0) {
                                activeHeight = opt.height;
                                break;
                            }
                        }
                    } else if ("HIGHEST".equals(normMode)) {
                        activeHeight = tracks.get(0).height;
                    }
                }
            }
            String label = formatQualityPillLabel(mode, activeHeight);
            String normMode = mode == null ? "" : mode.trim().toUpperCase(Locale.US);
            boolean locked = "HIGHEST".equals(normMode) || "MANUAL".equals(normMode);
            qualityButton.updateState(label, locked);
        } catch (Throwable ignored) {
            // Never disrupt playback.
        }
    }

    private void syncQualityButtonVisibility(boolean animate) {
        if (qualityButton == null) {
            return;
        }
        try {
            final boolean shouldShow = qualityPickerEnabled && activityResumed && controlsVisible;
            qualityButton.animate().cancel();
            if (shouldShow) {
                qualityButton.setClickable(true);
                qualityButton.setFocusable(true);
                if (qualityButton.getVisibility() != View.VISIBLE) {
                    qualityButton.setAlpha(animate ? 0f : 1f);
                    qualityButton.setVisibility(View.VISIBLE);
                }
                if (animate) {
                    qualityButton.animate()
                            .alpha(1f)
                            .setDuration(TOGGLE_ANIM_DURATION_MS)
                            .withEndAction(null)
                            .start();
                } else {
                    qualityButton.setAlpha(1f);
                }
            } else {
                // Immediately disable clicks so taps never get stolen while fading out.
                qualityButton.setClickable(false);
                qualityButton.setFocusable(false);
                if (animate && qualityButton.getVisibility() == View.VISIBLE) {
                    final QualityPillButtonView target = qualityButton;
                    target.animate()
                            .alpha(0f)
                            .setDuration(TOGGLE_ANIM_DURATION_MS)
                            .withEndAction(() -> {
                                if (!qualityPickerEnabled || !activityResumed || !controlsVisible) {
                                    target.setVisibility(View.GONE);
                                }
                            })
                            .start();
                } else {
                    qualityButton.setAlpha(0f);
                    qualityButton.setVisibility(View.GONE);
                }
            }
        } catch (Throwable ignored) {
            // Overlay must never disrupt Netflix playback.
        }
    }

    private void syncToggleVisibility(boolean animate) {
        if (toggleButton == null) {
            return;
        }
        try {
            final boolean shouldShow = enabled && activityResumed && controlsVisible;
            toggleButton.animate().cancel();
            if (shouldShow) {
                toggleButton.setClickable(true);
                toggleButton.setFocusable(true);
                if (toggleButton.getVisibility() != View.VISIBLE) {
                    toggleButton.setAlpha(animate ? 0f : 1f);
                    toggleButton.setVisibility(View.VISIBLE);
                }
                if (animate) {
                    toggleButton.animate()
                            .alpha(1f)
                            .setDuration(TOGGLE_ANIM_DURATION_MS)
                            .withEndAction(null)
                            .start();
                } else {
                    toggleButton.setAlpha(1f);
                }
            } else {
                // Immediately disable clicks so taps never get stolen while fading out.
                toggleButton.setClickable(false);
                toggleButton.setFocusable(false);
                if (animate && toggleButton.getVisibility() == View.VISIBLE) {
                    final StatsToggleButtonView target = toggleButton;
                    target.animate()
                            .alpha(0f)
                            .setDuration(TOGGLE_ANIM_DURATION_MS)
                            .withEndAction(() -> {
                                if (!enabled || !activityResumed || !controlsVisible) {
                                    target.setVisibility(View.GONE);
                                }
                            })
                            .start();
                } else {
                    toggleButton.setAlpha(0f);
                    toggleButton.setVisibility(View.GONE);
                }
            }
        } catch (Throwable ignored) {
            // Overlay must never disrupt Netflix playback.
        }
    }

    private void detachHudCard(Activity activity) {
        try {
            if (hudHolder != null) {
                detachFromParent(hudHolder.root);
            }
            if (activity != null) {
                FrameLayout root = getDecorFrame(activity);
                if (root != null) {
                    removeViewByTag(root, TAG_STATS_HUD);
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void detachStatsOverlays(Activity activity) {
        try {
            if (toggleButton != null) {
                toggleButton.animate().cancel();
                toggleButton.setClickable(false);
                toggleButton.setFocusable(false);
                toggleButton.setVisibility(View.GONE);
                detachFromParent(toggleButton);
                toggleButton = null;
            }
            if (hudHolder != null) {
                detachFromParent(hudHolder.root);
                hudHolder = null;
            }
            if (activity != null) {
                FrameLayout root = getDecorFrame(activity);
                if (root != null) {
                    removeViewByTag(root, TAG_TOGGLE_BUTTON);
                    removeViewByTag(root, TAG_STATS_HUD);
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void detachQualityButton(Activity activity) {
        try {
            if (qualityButton != null) {
                qualityButton.animate().cancel();
                qualityButton.setClickable(false);
                qualityButton.setFocusable(false);
                qualityButton.setVisibility(View.GONE);
                detachFromParent(qualityButton);
                qualityButton = null;
            }
            if (activity != null) {
                FrameLayout root = getDecorFrame(activity);
                if (root != null) {
                    removeViewByTag(root, TAG_QUALITY_BUTTON);
                }
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void detachAllOverlays(Activity activity) {
        try {
            detachDecorLayoutListener();
            detachStatsOverlays(activity);
            detachQualityButton(activity);
            closeQualityMenu(activity);
            if (activity != null) {
                removeTaggedViewsFromActivity(activity);
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void removeTaggedViewsFromActivity(Activity activity) {
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root != null) {
                removeViewByTag(root, TAG_TOGGLE_BUTTON);
                removeViewByTag(root, TAG_STATS_HUD);
                removeViewByTag(root, TAG_QUALITY_BUTTON);
                removeViewByTag(root, TAG_QUALITY_MENU);
            }
        } catch (Throwable ignored) {
            // Best-effort cleanup.
        }
    }

    private void attachDecorLayoutListener(Activity activity) {
        FrameLayout root = getDecorFrame(activity);
        if (root == null) {
            return;
        }
        View existingDecor = decorWithListenerRef.get();
        if (existingDecor == root && decorLayoutListener != null) {
            return;
        }
        detachDecorLayoutListener();
        decorLayoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int newW = right - left;
            int newH = bottom - top;
            int oldW = oldRight - oldLeft;
            int oldH = oldBottom - oldTop;
            if (newW != oldW || newH != oldH) {
                Activity act = getActivePlayerActivity();
                if (act != null && isAnyOverlayEnabled() && activityResumed) {
                    readInitialInsets(act);
                    updateToggleLayoutParams(act);
                    updateQualityButtonLayoutParams(act);
                    updateHudLayoutParams(act);
                    if (qualityMenuOpen && qualityMenuScroll != null) {
                        int maxScrollH = Math.max(dpToPx(act, 140),
                                Math.round(newH * QUALITY_MENU_MAX_HEIGHT_FRACTION)
                                        - dpToPx(act, 64));
                        qualityMenuScroll.setMaxHeightPx(maxScrollH);
                    }
                }
            }
        };
        root.addOnLayoutChangeListener(decorLayoutListener);
        decorWithListenerRef = new WeakReference<>(root);
    }

    private void detachDecorLayoutListener() {
        View decor = decorWithListenerRef.get();
        if (decor != null && decorLayoutListener != null) {
            try {
                decor.removeOnLayoutChangeListener(decorLayoutListener);
            } catch (Throwable ignored) {
                // Best-effort cleanup.
            }
        }
        decorWithListenerRef = new WeakReference<>(null);
        decorLayoutListener = null;
    }

    private void readInitialInsets(Activity activity) {
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            WindowInsets rootInsets = root.getRootWindowInsets();
            if (rootInsets != null) {
                updateSafeInsets(rootInsets);
            }
        } catch (Throwable ignored) {
            // Safe fallback to 0 insets.
        }
    }

    @SuppressWarnings("deprecation")
    private boolean updateSafeInsets(WindowInsets insets) {
        if (insets == null) {
            return false;
        }
        int newLeft;
        int newTop;
        int newRight;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Insets combined = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
            );
            newLeft = Math.max(0, combined.left);
            newTop = Math.max(0, combined.top);
            newRight = Math.max(0, combined.right);
        } else {
            newLeft = Math.max(0, insets.getSystemWindowInsetLeft());
            newTop = Math.max(0, insets.getSystemWindowInsetTop());
            newRight = Math.max(0, insets.getSystemWindowInsetRight());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    newLeft = Math.max(newLeft, cutout.getSafeInsetLeft());
                    newTop = Math.max(newTop, cutout.getSafeInsetTop());
                    newRight = Math.max(newRight, cutout.getSafeInsetRight());
                }
            }
        }
        boolean changed = newLeft != safeLeftPx || newTop != safeTopPx || newRight != safeRightPx;
        safeLeftPx = newLeft;
        safeTopPx = newTop;
        safeRightPx = newRight;
        return changed;
    }

    private FrameLayout.LayoutParams buildToggleLayoutParams(Activity activity, FrameLayout root) {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int screenW = root.getWidth() > 0 ? root.getWidth() : dm.widthPixels;
        int screenH = root.getHeight() > 0 ? root.getHeight() : dm.heightPixels;
        boolean isRtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int safeEnd = isRtl ? safeLeftPx : safeRightPx;

        ToggleLayout layout = computeToggleLayout(
                screenW, screenH, dm.density, safeTopPx, safeEnd, topBarActionsCount
        );
        int sizePx = dpToPx(activity, 36);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                sizePx, sizePx, Gravity.TOP | Gravity.END
        );
        lp.topMargin = layout.topMarginPx;
        lp.setMarginEnd(layout.endMarginPx);
        return lp;
    }

    private void updateToggleLayoutParams(Activity activity) {
        if (toggleButton == null) {
            return;
        }
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            toggleButton.setLayoutParams(buildToggleLayoutParams(activity, root));
        } catch (Throwable ignored) {
            // Best-effort layout update.
        }
    }

    private FrameLayout.LayoutParams buildQualityPillLayoutParams(
            Activity activity,
            FrameLayout root
    ) {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int screenW = root.getWidth() > 0 ? root.getWidth() : dm.widthPixels;
        int screenH = root.getHeight() > 0 ? root.getHeight() : dm.heightPixels;
        boolean isRtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int safeEnd = isRtl ? safeLeftPx : safeRightPx;

        ToggleLayout layout = computeQualityPillLayout(
                screenW, screenH, dm.density, safeTopPx, safeEnd, topBarActionsCount, enabled
        );
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dpToPx(activity, 30),
                Gravity.TOP | Gravity.END
        );
        lp.topMargin = layout.topMarginPx;
        lp.setMarginEnd(layout.endMarginPx);
        return lp;
    }

    private void updateQualityButtonLayoutParams(Activity activity) {
        if (qualityButton == null) {
            return;
        }
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            qualityButton.setLayoutParams(buildQualityPillLayoutParams(activity, root));
        } catch (Throwable ignored) {
            // Best-effort layout update.
        }
    }

    private FrameLayout.LayoutParams buildHudLayoutParams(Activity activity, FrameLayout root) {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int screenW = root.getWidth() > 0 ? root.getWidth() : dm.widthPixels;
        int screenH = root.getHeight() > 0 ? root.getHeight() : dm.heightPixels;
        boolean landscape = isLandscapeLayout(screenW, screenH, dm.density);
        boolean isRtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int safeStart = isRtl ? safeRightPx : safeLeftPx;

        if (hudHolder != null) {
            int maxWidthDp = landscape ? LANDSCAPE_HUD_MAX_WIDTH_DP : PORTRAIT_HUD_MAX_WIDTH_DP;
            hudHolder.root.setMaxWidthPx(dpToPx(activity, maxWidthDp));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START
        );
        lp.topMargin = safeTopPx + dpToPx(activity, 58);
        lp.setMarginStart(safeStart + dpToPx(activity, 16));
        return lp;
    }

    private void updateHudLayoutParams(Activity activity) {
        if (hudHolder == null) {
            return;
        }
        try {
            FrameLayout root = getDecorFrame(activity);
            if (root == null) {
                return;
            }
            hudHolder.root.setLayoutParams(buildHudLayoutParams(activity, root));
        } catch (Throwable ignored) {
            // Best-effort layout update.
        }
    }

    // -------------------------------------------------------------------------
    // HUD View construction & data binding
    // -------------------------------------------------------------------------

    private HudViewHolder buildHudView(Activity activity) {
        MaxWidthLinearLayout card = new MaxWidthLinearLayout(activity);
        card.setTag(TAG_STATS_HUD);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(false);
        card.setFocusable(false);
        card.setLongClickable(false);
        card.setElevation(dpToPx(activity, 10));

        int padH = dpToPx(activity, 10);
        int padV = dpToPx(activity, 8);
        card.setPadding(padH, padV, padH, padV);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setColor(COLOR_HUD_BG);
        cardBg.setCornerRadius(dpToPx(activity, 10));
        cardBg.setStroke(Math.max(1, dpToPx(activity, 1)), COLOR_HUD_BORDER);
        card.setBackground(cardBg);

        // Header row: "STATS FOR NERDS" + optional FORCED MAX + optional LIVE + spacer + close button
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClickable(false);
        header.setFocusable(false);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        headerLp.bottomMargin = dpToPx(activity, 4);
        card.addView(header, headerLp);

        TextView titleView = new TextView(activity);
        titleView.setText("STATS FOR NERDS");
        titleView.setTextColor(COLOR_HEADER_TITLE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.0f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setLetterSpacing(0.05f);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setClickable(false);
        titleView.setFocusable(false);
        header.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView forcedMaxBadge = buildPillBadge(activity, "FORCED MAX", COLOR_CRIMSON);
        forcedMaxBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams forcedLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        forcedLp.setMarginStart(dpToPx(activity, 6));
        header.addView(forcedMaxBadge, forcedLp);

        TextView liveBadge = buildPillBadge(activity, "LIVE", COLOR_LIVE_BADGE_BG);
        liveBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        liveLp.setMarginStart(dpToPx(activity, 4));
        header.addView(liveBadge, liveLp);

        View spacer = new View(activity);
        spacer.setClickable(false);
        spacer.setFocusable(false);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1.0f));

        // Subtle clickable Quality chip right next to × when QualityController is wired
        TextView qualityChip = new TextView(activity);
        qualityChip.setText("Quality");
        qualityChip.setTextColor(0xE6FFFFFF);
        qualityChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        qualityChip.setTypeface(Typeface.DEFAULT_BOLD);
        qualityChip.setSingleLine(true);
        qualityChip.setClickable(true);
        qualityChip.setFocusable(true);
        int qPadH = dpToPx(activity, 7);
        int qPadV = dpToPx(activity, 3);
        qualityChip.setPadding(qPadH, qPadV, qPadH, qPadV);
        GradientDrawable qChipBg = new GradientDrawable();
        qChipBg.setShape(GradientDrawable.RECTANGLE);
        qChipBg.setColor(COLOR_HUD_QUALITY_CHIP_BG);
        qChipBg.setCornerRadius(dpToPx(activity, 10));
        qChipBg.setStroke(Math.max(1, dpToPx(activity, 1)), COLOR_HUD_QUALITY_CHIP_BORDER);
        qualityChip.setBackground(qChipBg);
        qualityChip.setVisibility(qualityController != null ? View.VISIBLE : View.GONE);
        qualityChip.setOnClickListener(v -> onHudQualityChipClicked());
        LinearLayout.LayoutParams qChipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        qChipLp.setMarginStart(dpToPx(activity, 4));
        header.addView(qualityChip, qChipLp);

        // Compact 28dp × 28dp close button
        HudCloseButtonView closeButton = new HudCloseButtonView(activity);
        closeButton.setContentDescription("Close Stats for Nerds");
        closeButton.setClickable(true);
        closeButton.setFocusable(true);
        closeButton.setOnClickListener(v -> onHudCloseClicked());
        int closeSize = dpToPx(activity, 28);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(closeSize, closeSize);
        closeLp.setMarginStart(dpToPx(activity, 4));
        header.addView(closeButton, closeLp);

        // Waiting placeholder (shown when !hasSession)
        TextView waitingRow = new TextView(activity);
        waitingRow.setText("Waiting for playback\u2026");
        waitingRow.setTextColor(COLOR_LABEL_TEXT);
        waitingRow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        waitingRow.setTypeface(Typeface.MONOSPACE);
        waitingRow.setClickable(false);
        waitingRow.setFocusable(false);
        card.addView(waitingRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // 6 telemetry rows
        LinearLayout details = new LinearLayout(activity);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setClickable(false);
        details.setFocusable(false);
        details.setVisibility(View.GONE);
        card.addView(details, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView videoValue = addMetricRow(activity, details, "Video", false);
        TextView resValue = addMetricRow(activity, details, "Res", true);
        TextView codecValue = addMetricRow(activity, details, "Codec", true);
        TextView audioValue = addMetricRow(activity, details, "Audio", true);
        TextView netValue = addMetricRow(activity, details, "Net", true);
        TextView bufValue = addMetricRow(activity, details, "Buf", true);

        return new HudViewHolder(
                card,
                forcedMaxBadge,
                liveBadge,
                qualityChip,
                waitingRow,
                details,
                videoValue,
                resValue,
                codecValue,
                audioValue,
                netValue,
                bufValue
        );
    }

    private TextView buildPillBadge(Activity activity, String text, int bgColor) {
        TextView badge = new TextView(activity);
        badge.setText(text);
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.0f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setSingleLine(true);
        badge.setClickable(false);
        badge.setFocusable(false);
        int padH = dpToPx(activity, 5);
        int padV = Math.max(1, dpToPx(activity, 1.5f));
        badge.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(bgColor);
        bg.setCornerRadius(dpToPx(activity, 4));
        badge.setBackground(bg);
        return badge;
    }

    private TextView addMetricRow(
            Activity activity,
            LinearLayout parent,
            String labelText,
            boolean addTopMargin
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setClickable(false);
        row.setFocusable(false);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        if (addTopMargin) {
            rowLp.topMargin = dpToPx(activity, 2);
        }
        parent.addView(row, rowLp);

        TextView label = new TextView(activity);
        label.setText(labelText);
        label.setTextColor(COLOR_LABEL_TEXT);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        label.setTypeface(Typeface.MONOSPACE);
        label.setSingleLine(true);
        label.setClickable(false);
        label.setFocusable(false);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                dpToPx(activity, 42),
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        labelLp.setMarginEnd(dpToPx(activity, 4));
        row.addView(label, labelLp);

        TextView value = new TextView(activity);
        value.setTextColor(COLOR_VALUE_TEXT);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        value.setTypeface(Typeface.MONOSPACE);
        value.setMaxLines(2);
        value.setEllipsize(TextUtils.TruncateAt.END);
        value.setClickable(false);
        value.setFocusable(false);
        row.addView(value, new LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1.0f
        ));
        return value;
    }

    private void renderHudData() {
        if (hudHolder == null) {
            return;
        }
        try {
            StatsData data = null;
            if (telemetrySource != null) {
                data = telemetrySource.capture();
            }
            if (data == null) {
                data = StatsData.EMPTY;
            }

            hudHolder.forcedMaxBadge.setVisibility(
                    data.forcedMaxEnabled ? View.VISIBLE : View.GONE
            );
            hudHolder.liveBadge.setVisibility(
                    (data.hasSession && data.isLive) ? View.VISIBLE : View.GONE
            );

            if (!data.hasSession) {
                hudHolder.waitingRow.setVisibility(View.VISIBLE);
                hudHolder.detailsContainer.setVisibility(View.GONE);
                return;
            }

            hudHolder.waitingRow.setVisibility(View.GONE);
            hudHolder.detailsContainer.setVisibility(View.VISIBLE);
            hudHolder.videoValue.setText(formatVideoLine(data));
            hudHolder.resValue.setText(formatResolutionLine(data));
            hudHolder.codecValue.setText(formatCodecLabel(data.videoMimeType, data.videoCodecs));
            hudHolder.audioValue.setText(formatAudioLine(data));
            hudHolder.netValue.setText(formatBandwidthLine(data.bandwidthEstimateBps));
            hudHolder.bufValue.setText(formatBufferLine(data.bufferedDurationMs, data.isLive));
        } catch (Throwable ignored) {
            // Telemetry render error must never disrupt playback.
        }
    }

    // -------------------------------------------------------------------------
    // Pure-Java testable positioning & formatting helpers
    // -------------------------------------------------------------------------

    /**
     * Computes exact top/end margins for the Stats toggle button based on screen dimensions,
     * display density, cutout/system-bar safe insets, and Netflix's Top Bar action count.
     */
    public static ToggleLayout computeToggleLayout(
            int screenWidthPx,
            int screenHeightPx,
            float density,
            int safeTopPx,
            int safeRightPx,
            int topBarActionsCount
    ) {
        float safeDensity = (Float.isFinite(density) && density > 0f) ? density : 1.0f;
        int safeTop = Math.max(0, safeTopPx);
        int safeRight = Math.max(0, safeRightPx);
        int clampedActions = clampTopBarActions(topBarActionsCount);
        boolean landscape = isLandscapeLayout(screenWidthPx, screenHeightPx, safeDensity);

        int topMarginPx;
        int endMarginPx;
        if (landscape) {
            topMarginPx = safeTop + dpToPx(safeDensity, 10.0f);
            endMarginPx = safeRight
                    + (clampedActions * dpToPx(safeDensity, 56.0f))
                    + dpToPx(safeDensity, 4.0f);
        } else {
            topMarginPx = safeTop + dpToPx(safeDensity, 56.0f);
            endMarginPx = safeRight + dpToPx(safeDensity, 12.0f);
        }
        return new ToggleLayout(topMarginPx, endMarginPx, landscape, clampedActions);
    }

    /**
     * Computes exact top/end margins for the Quality Picker pill so it sits cleanly inline
     * in the landscape top bar (left of Netflix's action cluster, and left of the Stats icon
     * plus an 8dp gap when {@code statsButtonVisible} is true) or cleanly below the top-right
     * bar in portrait/compact mode with zero overlap.
     */
    public static ToggleLayout computeQualityPillLayout(
            int screenWidthPx,
            int screenHeightPx,
            float density,
            int safeTopPx,
            int safeRightPx,
            int topBarActionsCount,
            boolean statsButtonVisible
    ) {
        float safeDensity = (Float.isFinite(density) && density > 0f) ? density : 1.0f;
        int safeTop = Math.max(0, safeTopPx);
        int safeRight = Math.max(0, safeRightPx);
        int clampedActions = clampTopBarActions(topBarActionsCount);
        boolean landscape = isLandscapeLayout(screenWidthPx, screenHeightPx, safeDensity);
        int statsOffsetPx = statsButtonVisible ? dpToPx(safeDensity, 44.0f) : 0; // 36dp icon + 8dp gap

        int topMarginPx;
        int endMarginPx;
        if (landscape) {
            // Vertically centered alongside the 36dp stats icon (10dp + (36-30)/2 = 13dp)
            topMarginPx = safeTop + dpToPx(safeDensity, 13.0f);
            endMarginPx = safeRight
                    + (clampedActions * dpToPx(safeDensity, 56.0f))
                    + dpToPx(safeDensity, 4.0f)
                    + statsOffsetPx;
        } else {
            // Vertically centered alongside the 36dp stats icon (56dp + (36-30)/2 = 59dp)
            topMarginPx = safeTop + dpToPx(safeDensity, 59.0f);
            endMarginPx = safeRight + dpToPx(safeDensity, 12.0f) + statsOffsetPx;
        }
        return new ToggleLayout(topMarginPx, endMarginPx, landscape, clampedActions);
    }

    /**
     * Formats the concise live label shown on the Quality Picker pill
     * (e.g., {@code "1080p"}, {@code "720p"}, {@code "MAX"}, {@code "AUTO"}).
     */
    public static String formatQualityPillLabel(String mode, int activeHeight) {
        if (activeHeight > 0) {
            return activeHeight + "p";
        }
        String norm = mode == null ? "" : mode.trim().toUpperCase(Locale.US);
        if ("HIGHEST".equals(norm)) {
            return "MAX";
        }
        if ("MANUAL".equals(norm)) {
            return "MANUAL";
        }
        return "AUTO";
    }

    /**
     * Formats a server-delivered video track row for the Quality Picker menu
     * (e.g., {@code "1080p · 6.42 Mbps · HEVC · 24 fps"}).
     */
    public static String formatQualityOptionLabel(QualityOption option) {
        if (option == null) {
            return "--";
        }
        StringBuilder sb = new StringBuilder();
        if (option.height > 0) {
            sb.append(option.height).append('p');
        } else if (option.width > 0) {
            sb.append(option.width).append('w');
        }
        if (option.bitrateBps > 0) {
            appendDotSeparator(sb);
            sb.append(formatBitrateMbps(option.bitrateBps));
        }
        if (!option.codecLabel.isEmpty()) {
            appendDotSeparator(sb);
            sb.append(option.codecLabel);
        }
        if (Float.isFinite(option.fps) && option.fps > 0f) {
            appendDotSeparator(sb);
            sb.append(formatFps(option.fps)).append(" fps");
        }
        return sb.length() > 0 ? sb.toString() : ("Track " + (option.index + 1));
    }

    /** Returns the short codec family name (e.g., {@code "HEVC"}, {@code "AV1"}, {@code "AVC"}). */
    public static String formatShortCodecFamily(String mimeType, String codecs) {
        String mime = mimeType == null ? "" : mimeType.trim();
        String codec = codecs == null ? "" : codecs.trim();
        return detectCodecFamily(mime, codec);
    }

    /** Formats a bitrate in bits-per-second as {@code "X.XX Mbps"} (or {@code "--"} if <= 0). */
    public static String formatBitrateMbps(long bitrateBps) {
        if (bitrateBps <= 0L) {
            return "--";
        }
        return formatMbpsValue(bitrateBps) + " Mbps";
    }

    /** Formats the Video bitrate row including optional ASE override and cap-bypass annotations. */
    public static String formatVideoLine(StatsData data) {
        if (data == null || !data.hasSession) {
            return "Waiting for playback\u2026";
        }
        StringBuilder sb = new StringBuilder();
        if (data.videoBitrateBps > 0L && data.maxVideoBitrateBps > 0L) {
            sb.append(formatMbpsValue(data.videoBitrateBps))
                    .append(" / ")
                    .append(formatMbpsValue(data.maxVideoBitrateBps))
                    .append(" Mbps");
        } else if (data.videoBitrateBps > 0L) {
            sb.append(formatBitrateMbps(data.videoBitrateBps));
        } else if (data.maxVideoBitrateBps > 0L) {
            sb.append("-- / ").append(formatBitrateMbps(data.maxVideoBitrateBps));
        } else {
            sb.append("--");
        }

        if (data.activelyOverrodeAse && data.aseChosenBitrateBps > 0L) {
            sb.append(" (ASE: ").append(formatMbpsValue(data.aseChosenBitrateBps)).append(')');
        }
        if (data.bypassedCapKbps > 0) {
            sb.append(" (cap off)");
        }
        return sb.toString();
    }

    /** Formats the Resolution / FPS / Track Count row. */
    public static String formatResolutionLine(StatsData data) {
        if (data == null || !data.hasSession) {
            return "--";
        }
        StringBuilder sb = new StringBuilder();
        if (data.videoWidth > 0 && data.videoHeight > 0) {
            sb.append(data.videoWidth).append('x').append(data.videoHeight);
        } else {
            sb.append("--");
        }
        if (Float.isFinite(data.videoFps) && data.videoFps > 0f) {
            sb.append(" @ ").append(formatFps(data.videoFps)).append(" fps");
        }
        if (data.videoTrackCount > 0) {
            sb.append(" (")
                    .append(data.videoTrackCount)
                    .append(data.videoTrackCount == 1 ? " track)" : " tracks)");
        }
        if (data.maxVideoWidth > 0 && data.maxVideoHeight > 0
                && data.videoWidth > 0 && data.videoHeight > 0) {
            long currentPixels = (long) data.videoWidth * (long) data.videoHeight;
            long maxPixels = (long) data.maxVideoWidth * (long) data.maxVideoHeight;
            if (currentPixels < maxPixels) {
                sb.append(" (max ")
                        .append(data.maxVideoWidth)
                        .append('x')
                        .append(data.maxVideoHeight)
                        .append(')');
            }
        }
        return sb.toString();
    }

    /** Formats a human-readable codec label (e.g., {@code "HEVC (hvc1.1.6.L120)"}, {@code "AV1"}). */
    public static String formatCodecLabel(String mimeType, String codecs) {
        String mime = mimeType == null ? "" : mimeType.trim();
        String codec = codecs == null ? "" : codecs.trim();
        String family = detectCodecFamily(mime, codec);

        if (family.isEmpty()) {
            return codec.isEmpty() ? "--" : codec;
        }
        if (!codec.isEmpty() && !codec.equalsIgnoreCase(family)) {
            return family + " (" + codec + ")";
        }
        return family;
    }

    /** Formats the Audio telemetry row (e.g., {@code "192 kbps · EAC3 5.1 · 48kHz (en)"}). */
    public static String formatAudioLine(StatsData data) {
        if (data == null || !data.hasSession) {
            return "--";
        }
        return formatAudioLine(
                data.audioBitrateBps,
                data.audioMimeType,
                data.audioCodecs,
                data.audioChannels,
                data.audioSampleRate,
                data.audioLanguage
        );
    }

    /** Formats the Audio telemetry row from raw audio fields. */
    public static String formatAudioLine(
            long audioBitrateBps,
            String audioMimeType,
            String audioCodecs,
            int audioChannels,
            int audioSampleRate,
            String audioLanguage
    ) {
        StringBuilder sb = new StringBuilder();
        if (audioBitrateBps > 0L) {
            long kbps = Math.round(audioBitrateBps / 1000.0);
            sb.append(kbps).append(" kbps");
        }

        String codecName = detectCodecFamily(
                audioMimeType == null ? "" : audioMimeType.trim(),
                audioCodecs == null ? "" : audioCodecs.trim()
        );
        String channelLabel = formatChannelLayout(audioChannels);
        if (!codecName.isEmpty() || !channelLabel.isEmpty()) {
            appendDotSeparator(sb);
            if (!codecName.isEmpty()) {
                sb.append(codecName);
                if (!channelLabel.isEmpty()) {
                    sb.append(' ').append(channelLabel);
                }
            } else {
                sb.append(channelLabel);
            }
        }

        if (audioSampleRate > 0) {
            appendDotSeparator(sb);
            if (audioSampleRate % 1000 == 0) {
                sb.append(audioSampleRate / 1000).append("kHz");
            } else {
                sb.append(String.format(Locale.US, "%.1fkHz", audioSampleRate / 1000.0));
            }
        }

        String lang = audioLanguage == null ? "" : audioLanguage.trim();
        if (!lang.isEmpty() && !"und".equalsIgnoreCase(lang)) {
            if (sb.length() > 0) {
                sb.append(" (").append(lang).append(')');
            } else {
                sb.append(lang);
            }
        }

        return sb.length() == 0 ? "--" : sb.toString();
    }

    /** Formats the Bandwidth estimate row (e.g., {@code "48.2 Mbps est"}). */
    public static String formatBandwidthLine(long bandwidthEstimateBps) {
        if (bandwidthEstimateBps <= 0L) {
            return "--";
        }
        double mbps = bandwidthEstimateBps / 1_000_000.0;
        if (mbps >= 10.0) {
            return String.format(Locale.US, "%.1f Mbps est", mbps);
        }
        return String.format(Locale.US, "%.2f Mbps est", mbps);
    }

    /** Formats the Buffer row (e.g., {@code "24.6 s · VOD"} or {@code "8.2 s · LIVE"}). */
    public static String formatBufferLine(long bufferedDurationMs, boolean isLive) {
        String mode = isLive ? "LIVE" : "VOD";
        if (bufferedDurationMs < 0L) {
            return "-- \u00b7 " + mode;
        }
        double seconds = bufferedDurationMs / 1000.0;
        return String.format(Locale.US, "%.1f s \u00b7 %s", seconds, mode);
    }

    // -------------------------------------------------------------------------
    // Internal formatting & utility helpers
    // -------------------------------------------------------------------------

    private static int clampTopBarActions(int count) {
        return Math.max(0, Math.min(MAX_TOP_BAR_ACTIONS, count));
    }

    private static boolean isLandscapeLayout(int screenWidthPx, int screenHeightPx, float density) {
        float safeDensity = (Float.isFinite(density) && density > 0f) ? density : 1.0f;
        float widthDp = screenWidthPx / safeDensity;
        return screenWidthPx >= screenHeightPx && widthDp >= LANDSCAPE_MIN_WIDTH_DP;
    }

    private static String formatMbpsValue(long bitrateBps) {
        return String.format(Locale.US, "%.2f", bitrateBps / 1_000_000.0);
    }

    private static String formatFps(float fps) {
        int rounded = Math.round(fps);
        if (Math.abs(fps - rounded) < 0.01f) {
            return Integer.toString(rounded);
        }
        return String.format(Locale.US, "%.2f", fps);
    }

    private static String detectCodecFamily(String mime, String codec) {
        String lowerMime = mime.toLowerCase(Locale.US);
        String lowerCodec = codec.toLowerCase(Locale.US);

        // Video codecs
        if (lowerMime.contains("dolby-vision")) {
            return "Dolby Vision";
        }
        if (lowerMime.contains("hevc") || lowerMime.contains("h265")
                || lowerCodec.startsWith("hvc1") || lowerCodec.startsWith("hev1")
                || lowerCodec.startsWith("dvh1") || lowerCodec.startsWith("dvhe")) {
            return "HEVC";
        }
        if (lowerMime.contains("av01") || lowerMime.endsWith("/av1")
                || lowerCodec.startsWith("av01")) {
            return "AV1";
        }
        if (lowerMime.contains("avc") || lowerMime.contains("h264")
                || lowerCodec.startsWith("avc1") || lowerCodec.startsWith("avc3")) {
            return "AVC";
        }
        if (lowerMime.contains("vp9")
                || lowerCodec.startsWith("vp09") || lowerCodec.startsWith("vp9")) {
            return "VP9";
        }
        if (lowerMime.contains("vp8")
                || lowerCodec.startsWith("vp08") || lowerCodec.startsWith("vp8")) {
            return "VP8";
        }

        // Audio codecs
        if (lowerMime.contains("eac3-joc") || lowerCodec.contains("ec+3")) {
            return "EAC3 Atmos";
        }
        if (lowerMime.contains("eac3") || lowerCodec.startsWith("ec-3")) {
            return "EAC3";
        }
        if (lowerMime.contains("ac3") || lowerCodec.startsWith("ac-3")) {
            return "AC3";
        }
        if (lowerMime.contains("mp4a") || lowerMime.contains("aac")
                || lowerCodec.startsWith("mp4a")) {
            return "AAC";
        }
        if (lowerMime.contains("opus") || lowerCodec.startsWith("opus")) {
            return "Opus";
        }
        if (lowerMime.contains("flac") || lowerCodec.startsWith("flac")) {
            return "FLAC";
        }

        int slash = mime.indexOf('/');
        if (slash >= 0 && slash + 1 < mime.length()) {
            return mime.substring(slash + 1).toUpperCase(Locale.US);
        }
        return "";
    }

    private static String formatChannelLayout(int channels) {
        if (channels <= 0) {
            return "";
        }
        switch (channels) {
            case 1:
                return "1.0";
            case 2:
                return "2.0";
            case 6:
                return "5.1";
            case 8:
                return "7.1";
            default:
                return channels + "ch";
        }
    }

    private static void appendDotSeparator(StringBuilder sb) {
        if (sb.length() > 0) {
            sb.append(" \u00b7 ");
        }
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private Activity getActivePlayerActivity() {
        Activity activity = currentActivityRef.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        return activity;
    }

    private void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(action);
        }
    }

    private static FrameLayout getDecorFrame(Activity activity) {
        if (activity == null) {
            return null;
        }
        Window window = activity.getWindow();
        if (window == null) {
            return null;
        }
        View decor = window.getDecorView();
        return decor instanceof FrameLayout ? (FrameLayout) decor : null;
    }

    private static void removeViewByTag(FrameLayout root, String tag) {
        View existing = root.findViewWithTag(tag);
        if (existing != null) {
            detachFromParent(existing);
        }
    }

    private static void detachFromParent(View view) {
        if (view != null && view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
    }

    private static int dpToPx(Context context, float dp) {
        return dpToPx(context.getResources().getDisplayMetrics().density, dp);
    }

    private static int dpToPx(float density, float dp) {
        return Math.round(dp * density);
    }

    // -------------------------------------------------------------------------
    // Custom crisp vector-drawn Views (zero resource ID lookups in Netflix)
    // -------------------------------------------------------------------------

    private static final class MaxWidthLinearLayout extends LinearLayout {
        private int maxWidthPx;

        MaxWidthLinearLayout(Context context) {
            super(context);
        }

        void setMaxWidthPx(int maxWidthPx) {
            if (this.maxWidthPx != maxWidthPx) {
                this.maxWidthPx = maxWidthPx;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (maxWidthPx > 0) {
                int mode = MeasureSpec.getMode(widthMeasureSpec);
                int size = MeasureSpec.getSize(widthMeasureSpec);
                if (mode == MeasureSpec.UNSPECIFIED || size > maxWidthPx) {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(maxWidthPx, MeasureSpec.AT_MOST);
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    private static final class MaxHeightScrollView extends ScrollView {
        private int maxHeightPx;

        MaxHeightScrollView(Context context) {
            super(context);
        }

        void setMaxHeightPx(int maxHeightPx) {
            if (this.maxHeightPx != maxHeightPx) {
                this.maxHeightPx = maxHeightPx;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (maxHeightPx > 0) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                if (mode == MeasureSpec.UNSPECIFIED || size > maxHeightPx) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST);
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    /**
     * Compact translucent quality pill ({@code 30dp} tall, {@code minWidth=52dp}, {@code 10dp} H
     * padding, {@code 15dp} corner radius) with a subtle crimson dot &amp; border tint when locked
     * to {@code HIGHEST} or a manual server track.
     */
    private static final class QualityPillButtonView extends LinearLayout {
        private final View accentDot;
        private final TextView labelView;
        private final GradientDrawable bgDrawable;
        private final int strokePx;

        QualityPillButtonView(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER);
            setMinimumWidth(dpToPx(context, 52));
            int padH = dpToPx(context, 10);
            setPadding(padH, 0, padH, 0);

            this.strokePx = Math.max(1, dpToPx(context, 1));
            this.bgDrawable = new GradientDrawable();
            bgDrawable.setShape(GradientDrawable.RECTANGLE);
            bgDrawable.setCornerRadius(dpToPx(context, 15));
            bgDrawable.setColor(COLOR_QUALITY_PILL_BG);
            bgDrawable.setStroke(strokePx, COLOR_QUALITY_PILL_BORDER);
            setBackground(bgDrawable);

            this.accentDot = new View(context);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(COLOR_CRIMSON);
            accentDot.setBackground(dotBg);
            int dotSize = dpToPx(context, 6);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
            dotLp.setMarginEnd(dpToPx(context, 5));
            accentDot.setVisibility(View.GONE);
            addView(accentDot, dotLp);

            this.labelView = new TextView(context);
            labelView.setText("AUTO");
            labelView.setTextColor(COLOR_VALUE_TEXT);
            labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            labelView.setTypeface(Typeface.DEFAULT_BOLD);
            labelView.setSingleLine(true);
            labelView.setIncludeFontPadding(false);
            addView(labelView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
        }

        void updateState(String label, boolean locked) {
            labelView.setText(label != null ? label : "AUTO");
            accentDot.setVisibility(locked ? View.VISIBLE : View.GONE);
            bgDrawable.setColor(locked ? COLOR_QUALITY_PILL_LOCKED_BG : COLOR_QUALITY_PILL_BG);
            bgDrawable.setStroke(
                    strokePx,
                    locked ? COLOR_QUALITY_PILL_LOCKED_BORDER : COLOR_QUALITY_PILL_BORDER
            );
        }
    }

    /**
     * Minimalist 36dp × 36dp circular toggle button drawing a crisp 3-bar equalizer/stats glyph
     * via {@link Canvas}. Displays a subtle translucent ring + crimson dot when the HUD is open.
     */
    private static final class StatsToggleButtonView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private final float density;
        private boolean active;

        StatsToggleButtonView(Context context) {
            super(context);
            this.density = context.getResources().getDisplayMetrics().density;

            bgPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(Math.max(1f, density));
            strokePaint.setColor(COLOR_TOGGLE_ACTIVE_STROKE);
            glyphPaint.setStyle(Paint.Style.FILL);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(COLOR_CRIMSON);
        }

        void setActive(boolean active) {
            if (this.active != active) {
                this.active = active;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) {
                return;
            }
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float strokeHalf = strokePaint.getStrokeWidth() * 0.5f;
            float radius = Math.min(cx, cy) - strokeHalf;

            bgPaint.setColor(active ? COLOR_TOGGLE_ACTIVE_BG : COLOR_TOGGLE_IDLE_BG);
            canvas.drawCircle(cx, cy, radius, bgPaint);

            if (active) {
                canvas.drawCircle(cx, cy, radius, strokePaint);
            }

            // Three crisp vertical bars (equalizer / telemetry icon)
            glyphPaint.setColor(active ? COLOR_TOGGLE_ACTIVE_GLYPH : COLOR_TOGGLE_IDLE_GLYPH);
            float barW = 2.6f * density;
            float gap = 2.4f * density;
            float totalW = (barW * 3f) + (gap * 2f);
            float startX = cx - (totalW * 0.5f);
            float bottomY = cy + (6.5f * density);
            float cornerR = barW * 0.45f;

            float[] heights = new float[]{
                    7.5f * density,
                    13.0f * density,
                    10.0f * density
            };
            for (int i = 0; i < 3; i++) {
                float left = startX + i * (barW + gap);
                barRect.set(left, bottomY - heights[i], left + barW, bottomY);
                canvas.drawRoundRect(barRect, cornerR, cornerR, glyphPaint);
            }

            // Tiny crimson active dot in upper-right quadrant when HUD is open
            if (active) {
                float dotRadius = 2.75f * density;
                canvas.drawCircle(cx + (8.5f * density), cy - (8.5f * density), dotRadius, dotPaint);
            }
        }
    }

    /** Compact 28dp × 28dp close ({@code ×}) icon button for the Stats HUD header. */
    private static final class HudCloseButtonView extends View {
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;

        HudCloseButtonView(Context context) {
            super(context);
            this.density = context.getResources().getDisplayMetrics().density;
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeWidth(Math.max(1.5f, 1.5f * density));
            linePaint.setColor(COLOR_CLOSE_GLYPH);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float half = 4.5f * density;
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, linePaint);
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, linePaint);
        }
    }
}
