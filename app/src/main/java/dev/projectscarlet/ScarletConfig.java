package dev.projectscarlet;

public final class ScarletConfig {
    public static final String TARGET_PACKAGE = "com.netflix.mediaclient";
    public static final String REMOTE_PREFS_GROUP = "project-scarlet";
    public static final String PREF_OBSERVE_AD_BREAK_CALLBACKS = "observeAdBreakCallbacks";
    /** Passive observer of o.jHP (AdsPlaygraphBroker); disabled by default. */
    public static final String PREF_OBSERVE_AD_PLAYGRAPH = "observeAdPlaygraph";
    /** VOD in-stream ad blocker (pre-roll, mid-roll, post-roll) via o.jHW.a; disabled by default. */
    public static final String PREF_BLOCK_VIDEO_ADS = "blockVideoAds";
    /** On-pause display ad blocker via o.nkh$V.<init>; disabled by default. */
    public static final String PREF_BLOCK_PAUSE_ADS = "blockPauseAds";
    /** Verbose diagnostic logging across Scarlet hooks; disabled by default. */
    public static final String PREF_DEBUG_LOGGING = "debugLogging";
    /** Custom Netflix Hawkins Compose & Android View theme override; disabled by default. */
    public static final String PREF_ENABLE_CUSTOM_THEME = "enableCustomTheme";
    /** Custom Netflix theme CSS token string; empty by default. */
    public static final String PREF_CUSTOM_THEME_CSS = "customThemeCss";
    /** Whether In-Netflix Live Preview mode is currently active; disabled by default. */
    public static final String PREF_PREVIEW_ACTIVE = "previewThemeActive";
    /** Draft theme CSS active during In-Netflix Live Preview mode; empty by default. */
    public static final String PREF_PREVIEW_THEME_CSS = "previewThemeCss";
    /** Monotonic nonce bumped on every draft preview edit to trigger live recomposition. */
    public static final String PREF_PREVIEW_NONCE = "previewThemeNonce";
    /** Per-session random token authenticating preview HUD intents back to ThemeEditorActivity. */
    public static final String PREF_PREVIEW_TOKEN = "previewThemeToken";
    /** Runtime-discovered symbol cache; keyed by the complete installed APK fingerprint. */
    public static final String PREF_RUNTIME_DISCOVERY_CACHE = "runtimeDiscoveryCache";
    public static final String PREF_RUNTIME_DISCOVERY_FINGERPRINT = "runtimeDiscoveryFingerprint";
    /** Hide Games bottom tab, top chip, and game shelves/carousels; disabled by default. */
    public static final String PREF_HIDE_GAMES = "hideGames";
    /** Hide Clips/Moments bottom tab, vertical clip/moments rows, and player Moments button; disabled by default. */
    public static final String PREF_HIDE_CLIPS = "hideClips";
    /** Hide Home hero Billboard section and its tinted backdrop; disabled by default. */
    public static final String PREF_HIDE_BILLBOARD = "hideBillboard";
    /** Hide New & Hot (Up Next) bottom tab and top filter chip; disabled by default. */
    public static final String PREF_HIDE_NEW_AND_HOT = "hideNewAndHot";
    /** Hide in-feed promo banners, trailer rows, Tudum promos, and upsell shelves; disabled by default. */
    public static final String PREF_HIDE_PROMO_ROWS = "hidePromoRows";
    /** Hide ranked Top 10 carousels across Home and Browse; disabled by default. */
    public static final String PREF_HIDE_TOP_TEN_ROWS = "hideTopTenRows";

    // Phase 1: Playback Automation (all default-disabled)
    /** Automatically trigger Netflix's native "Skip Intro" button in PlayerActivity; disabled by default. */
    public static final String PREF_AUTO_SKIP_INTRO = "autoSkipIntro";
    /** Automatically trigger Netflix's native "Skip Recap" button in PlayerActivity; disabled by default. */
    public static final String PREF_AUTO_SKIP_RECAP = "autoSkipRecap";
    /** Automatically dismiss the "Are you still watching?" idle prompt; disabled by default. */
    public static final String PREF_AUTO_CONTINUE_WATCHING = "autoContinueWatching";
    /** Post-play behavior: "default" (off), "auto_next", or "watch_credits". */
    public static final String PREF_POST_PLAY_MODE = "postPlayMode";
    public static final String POST_PLAY_DEFAULT = "default";
    public static final String POST_PLAY_AUTO_NEXT = "auto_next";
    public static final String POST_PLAY_WATCH_CREDITS = "watch_credits";

    // Phase 2: Player Comfort & Subtitles (all default-disabled)
    /** Remember and restore the user's last manual player brightness across episodes; disabled by default. */
    public static final String PREF_REMEMBER_PLAYER_BRIGHTNESS = "rememberPlayerBrightness";
    /** Hide the top-left maturity/content advisory banner on episode start; disabled by default. */
    public static final String PREF_HIDE_CONTENT_ADVISORY = "hideContentAdvisory";
    /** Hide the in-player Thumbs Up/Down rating buttons next to the episode title; disabled by default. */
    public static final String PREF_HIDE_PLAYER_THUMBS = "hidePlayerThumbs";
    /** Lock video playback to the highest resolution and bitrate track available in the stream manifest; disabled by default. */
    public static final String PREF_FORCE_HIGHEST_BITRATE = "forceHighestBitrate";
    /** Show a non-disruptive quality selector pill in player controls for server-delivered tracks; disabled by default. */
    public static final String PREF_PLAYER_QUALITY_PICKER = "playerQualityPicker";
    /** Show a Stats for Nerds toggle & live telemetry HUD in PlayerActivity; disabled by default. */
    public static final String PREF_STATS_FOR_NERDS = "statsForNerds";
    /** Suppress automatic forced-narrative subtitle tracks at ExoPlayer TrackSelector level while keeping manual subtitles working; disabled by default. */
    public static final String PREF_DISABLE_FORCED_SUBTITLES = "disableForcedSubtitles";
    /** Override Android CaptioningManager scale/contrast & subtitle bottom offset inside Netflix; disabled by default. */
    public static final String PREF_SUBTITLE_OVERRIDE_ENABLED = "subtitleOverrideEnabled";
    /** Subtitle font scale multiplier (0.75f..1.75f; default 1.0f). */
    public static final String PREF_SUBTITLE_SCALE = "subtitleScale";
    /** Upward vertical offset for player subtitles in dp (0..96; default 0). */
    public static final String PREF_SUBTITLE_BOTTOM_OFFSET_DP = "subtitleBottomOffsetDp";
    /** Apply crisp white text + outline + translucent dark background pill to subtitles; disabled by default. */
    public static final String PREF_SUBTITLE_HIGH_CONTRAST = "subtitleHighContrast";

    // Phase 3: Browsing & Startup QoL (all default-disabled)
    /** Suppress inline autoplay preview trailers (visual + audio) on Home & Details; disabled by default. */
    public static final String PREF_DISABLE_AUTOPLAY_PREVIEWS = "disableAutoplayPreviews";
    /** Default launch tab on cold start: "default", "home", "search", or "my_netflix". */
    public static final String PREF_DEFAULT_LAUNCH_TAB = "defaultLaunchTab";
    public static final String LAUNCH_TAB_DEFAULT = "default";
    public static final String LAUNCH_TAB_HOME = "home";
    public static final String LAUNCH_TAB_SEARCH = "search";
    public static final String LAUNCH_TAB_MY_NETFLIX = "my_netflix";


    public static final String ACTION_PREVIEW_APPLY = "dev.projectscarlet.action.PREVIEW_APPLY";
    public static final String ACTION_PREVIEW_DISCARD = "dev.projectscarlet.action.PREVIEW_DISCARD";
    public static final String ACTION_PREVIEW_EDIT = "dev.projectscarlet.action.PREVIEW_EDIT";
    public static final String EXTRA_PREVIEW_ACTION = "dev.projectscarlet.extra.PREVIEW_ACTION";
    public static final String EXTRA_PREVIEW_TOKEN = "dev.projectscarlet.extra.PREVIEW_TOKEN";
    public static final String EXTRA_PREVIEW_DRAFT_CSS = "dev.projectscarlet.extra.PREVIEW_DRAFT_CSS";

    private ScarletConfig() {
        throw new AssertionError("No instances");
    }
}
