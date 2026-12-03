package dev.projectscarlet;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.pm.PackageInfoCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import dev.projectscarlet.hooks.NetflixBuildRegistry;
import dev.projectscarlet.hooks.NetflixMappingProfile;
import dev.projectscarlet.hooks.NetflixQolEngine;
import dev.projectscarlet.theme.CustomThemeStore;
import dev.projectscarlet.theme.ScarletTheme;
import dev.projectscarlet.theme.ScarletThemeCss;
import io.github.libxposed.service.XposedService;

public final class MainActivity extends AppCompatActivity
        implements ScarletApplication.ServiceStateListener {

    private static final int MIN_SUPPORTED_XPOSED_API = 102;
    private static final String UI_PREFS_NAME = "scarlet_ui";
    private static final String KEY_DEBUG_UNLOCKED = "debug_settings_unlocked";
    private static final String STATE_SELECTED_TAB = "selected_tab_id";
    private static final int DEBUG_UNLOCK_TAPS_REQUIRED = 7;
    private static final int DEBUG_HINT_START_TAP = 4;
    private static final long DEBUG_TAP_TIMEOUT_MS = 3000L;
    private static final int MAX_MAPPING_FILE_BYTES = 512 * 1024;

    private enum HeroTone {
        HEALTHY,
        ATTENTION,
        ERROR
    }

    private static final class ServiceSnapshot {
        final boolean connected;
        final String serviceErrorName;
        final String frameworkName;
        final int apiVersion;
        final boolean apiSupported;
        final boolean hasNetflixScope;
        final boolean hasExtraScope;

        ServiceSnapshot(
                boolean connected,
                String serviceErrorName,
                String frameworkName,
                int apiVersion,
                boolean apiSupported,
                boolean hasNetflixScope,
                boolean hasExtraScope
        ) {
            this.connected = connected;
            this.serviceErrorName = serviceErrorName;
            this.frameworkName = frameworkName;
            this.apiVersion = apiVersion;
            this.apiSupported = apiSupported;
            this.hasNetflixScope = hasNetflixScope;
            this.hasExtraScope = hasExtraScope;
        }

        static ServiceSnapshot disconnected() {
            return new ServiceSnapshot(false, null, null, 0, false, false, false);
        }

        static ServiceSnapshot error(String errorName) {
            return new ServiceSnapshot(false, errorName, null, 0, false, false, false);
        }

        boolean isStrictNetflixScope() {
            return hasNetflixScope && !hasExtraScope;
        }
    }

    private static final class InstalledNetflixInfo {
        final boolean installed;
        final String versionName;
        final long versionCode;
        final String sourceDir;
        final long lastUpdateTime;
        final String classes4Sha256;
        final boolean hashingInProgress;

        InstalledNetflixInfo(
                boolean installed,
                String versionName,
                long versionCode,
                String sourceDir,
                long lastUpdateTime,
                String classes4Sha256,
                boolean hashingInProgress
        ) {
            this.installed = installed;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.sourceDir = sourceDir;
            this.lastUpdateTime = lastUpdateTime;
            this.classes4Sha256 = classes4Sha256;
            this.hashingInProgress = hashingInProgress;
        }

        static InstalledNetflixInfo notInstalled() {
            return new InstalledNetflixInfo(false, null, 0L, null, 0L, null, false);
        }

        static InstalledNetflixInfo checking(
                String versionName,
                long versionCode,
                String sourceDir,
                long lastUpdateTime
        ) {
            return new InstalledNetflixInfo(
                    true, versionName, versionCode, sourceDir, lastUpdateTime, null, true);
        }

        static InstalledNetflixInfo resolved(
                String versionName,
                long versionCode,
                String sourceDir,
                long lastUpdateTime,
                String classes4Sha256
        ) {
            return new InstalledNetflixInfo(
                    true, versionName, versionCode, sourceDir, lastUpdateTime, classes4Sha256, false);
        }

        String displayVersionName() {
            return (versionName != null && !versionName.isEmpty()) ? versionName : "?";
        }
    }

    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger buildCheckGeneration = new AtomicInteger(0);

    private final ActivityResultLauncher<String[]> openMappingDocumentLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.OpenDocument(),
                    this::handlePickedMappingDocument
            );

    private final ActivityResultLauncher<String> createBackupDocumentLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.CreateDocument("application/json"),
                    this::handleCreateBackupDocument
            );

    private final ActivityResultLauncher<String[]> openBackupDocumentLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.OpenDocument(),
                    this::handleImportBackupDocument
            );

    private View rootCoordinator;
    private MaterialToolbar mainToolbar;
    private BottomNavigationView bottomNavigation;
    private NestedScrollView pageHome;
    private NestedScrollView pageAdblock;
    private NestedScrollView pagePlayback;
    private NestedScrollView pageDeclutter;
    private NestedScrollView pageThemes;
    private ChipGroup themesQuickPresetsGroup;
    private int selectedTabId = R.id.nav_home;

    private MaterialCardView statusCard;
    private ImageView statusIcon;
    private TextView statusTitle;
    private TextView statusPrimaryDetail;
    private TextView statusSecondaryDetail;
    private View statusFeatureChipsScroll;
    private TextView statusChipAdblock;
    private TextView statusChipTheme;
    private TextView statusChipDeclutter;
    private TextView statusChipQol;

    private View blockVideoAdsRow;
    private View blockPauseAdsRow;
    private View customThemeRow;
    private View hideGamesRow;
    private View hideClipsRow;
    private View hideBillboardRow;
    private View hideNewAndHotRow;
    private View hidePromoRowsRow;
    private View hideTopTenRowsRow;
    private View autoSkipIntroRow;
    private View autoSkipRecapRow;
    private View autoContinueWatchingRow;
    private View postPlayModeRow;
    private View rememberBrightnessRow;
    private View hideContentAdvisoryRow;
    private View hidePlayerThumbsRow;
    private View subtitleOverrideRow;
    private View subtitleControlsContainer;
    private View subtitleContrastRow;
    private View disablePreviewsRow;
    private View defaultLaunchTabRow;
    private View debugLoggingRow;
    private View callbackObserverRow;
    private View playgraphObserverRow;

    private MaterialSwitch blockVideoAdsSwitch;
    private MaterialSwitch blockPauseAdsSwitch;
    private MaterialSwitch customThemeSwitch;
    private MaterialSwitch hideGamesSwitch;
    private MaterialSwitch hideClipsSwitch;
    private MaterialSwitch hideBillboardSwitch;
    private MaterialSwitch hideNewAndHotSwitch;
    private MaterialSwitch hidePromoRowsSwitch;
    private MaterialSwitch hideTopTenRowsSwitch;
    private MaterialSwitch autoSkipIntroSwitch;
    private MaterialSwitch autoSkipRecapSwitch;
    private MaterialSwitch autoContinueWatchingSwitch;
    private MaterialSwitch rememberBrightnessSwitch;
    private MaterialSwitch hideContentAdvisorySwitch;
    private MaterialSwitch hidePlayerThumbsSwitch;
    private MaterialSwitch subtitleOverrideSwitch;
    private MaterialSwitch subtitleContrastSwitch;
    private MaterialSwitch disablePreviewsSwitch;
    private MaterialSwitch debugLoggingSwitch;
    private MaterialSwitch callbackObserverSwitch;
    private MaterialSwitch playgraphObserverSwitch;

    private TextView postPlayModeValue;
    private TextView subtitleScaleLabel;
    private Slider subtitleScaleSlider;
    private TextView subtitleOffsetLabel;
    private Slider subtitleOffsetSlider;
    private TextView defaultLaunchTabValue;
    private MaterialButton checkMappingUpdatesButton;
    private String activePostPlayMode = ScarletConfig.POST_PLAY_DEFAULT;
    private String activeDefaultLaunchTab = ScarletConfig.LAUNCH_TAB_DEFAULT;

    private TextView declutterHiddenPill;
    private MaterialButton resetDeclutterButton;

    private View mainPreviewActiveBanner;
    private TextView themeActiveLabel;
    private TextView themeStatusPill;
    private TextView themeActiveHint;
    private View swatchAccent;
    private View swatchScrubber;
    private View swatchBackground;
    private View swatchSurface;
    private View swatchBorder;
    private View swatchTextPrimary;

    private TextView mappingCompatBadge;
    private TextView mappingInstalledVersion;
    private TextView mappingInstalledHash;
    private TextView mappingActiveProfile;
    private TextView mappingErrorDetail;
    private MaterialButton resetMappingButton;

    private View debugSectionContainer;
    private CustomThemeStore customThemeStore;

    private boolean updatingUi;
    private boolean canToggleFeatures;
    private int latestHeroOnContainerColor;
    private int versionTapCount;
    private long lastVersionTapMs;
    private String lastSavedThemeCss = "";
    private String lastCustomMappingJson = "";

    private String cachedApkKey;
    private String cachedClasses4Sha256;

    private ServiceSnapshot latestServiceSnapshot = ServiceSnapshot.disconnected();
    private InstalledNetflixInfo installedNetflixInfo = InstalledNetflixInfo.notInstalled();
    private NetflixBuildRegistry.Resolution latestResolution;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        customThemeStore = new CustomThemeStore(this);

        rootCoordinator = findViewById(R.id.root_coordinator);
        View topAppBarLayout = findViewById(R.id.top_app_bar_layout);
        mainToolbar = findViewById(R.id.main_toolbar);
        bottomNavigation = findViewById(R.id.bottom_navigation);
        pageHome = findViewById(R.id.page_home);
        pageAdblock = findViewById(R.id.page_adblock);
        pagePlayback = findViewById(R.id.page_playback);
        pageDeclutter = findViewById(R.id.page_declutter);
        pageThemes = findViewById(R.id.page_themes);
        themesQuickPresetsGroup = findViewById(R.id.themes_quick_presets_group);

        applyTopEdgeInsets(topAppBarLayout);
        applyBottomEdgeInsets(bottomNavigation);

        mainToolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_search_features) {
                showFeatureSearchDialog();
                return true;
            }
            if (id == R.id.action_open_netflix) {
                openNetflixApp();
                return true;
            }
            return false;
        });

        bottomNavigation.setOnItemSelectedListener(item -> {
            switchToTab(item.getItemId(), true);
            return true;
        });

        TextView versionPill = findViewById(R.id.version_pill);
        versionPill.setText(resolveVersionLabel());
        versionPill.setOnClickListener(view -> handleVersionPillTap());

        statusCard = findViewById(R.id.status_card);
        statusIcon = findViewById(R.id.status_icon);
        statusTitle = findViewById(R.id.status_title);
        statusPrimaryDetail = findViewById(R.id.status_primary_detail);
        statusSecondaryDetail = findViewById(R.id.status_secondary_detail);
        statusFeatureChipsScroll = findViewById(R.id.status_feature_chips_scroll);
        statusChipAdblock = findViewById(R.id.status_chip_adblock);
        statusChipTheme = findViewById(R.id.status_chip_theme);
        statusChipDeclutter = findViewById(R.id.status_chip_declutter);
        statusChipQol = findViewById(R.id.status_chip_qol);

        statusChipAdblock.setOnClickListener(view -> bottomNavigation.setSelectedItemId(R.id.nav_adblock));
        statusChipTheme.setOnClickListener(view -> bottomNavigation.setSelectedItemId(R.id.nav_themes));
        statusChipDeclutter.setOnClickListener(view -> bottomNavigation.setSelectedItemId(R.id.nav_declutter));
        statusChipQol.setOnClickListener(view -> bottomNavigation.setSelectedItemId(R.id.nav_playback));

        MaterialButton quickOpenNetflixButton = findViewById(R.id.btn_quick_open_netflix);
        quickOpenNetflixButton.setOnClickListener(view -> openNetflixApp());
        MaterialButton quickThemeStudioButton = findViewById(R.id.btn_quick_theme_studio);
        quickThemeStudioButton.setOnClickListener(view -> openThemeStudio());
        MaterialButton quickAppInfoButton = findViewById(R.id.btn_quick_app_info);
        quickAppInfoButton.setOnClickListener(view -> openNetflixAppInfo());

        blockVideoAdsRow = findViewById(R.id.row_block_video_ads);
        blockPauseAdsRow = findViewById(R.id.row_block_pause_ads);
        customThemeRow = findViewById(R.id.row_enable_custom_theme);
        hideGamesRow = findViewById(R.id.row_hide_games);
        hideClipsRow = findViewById(R.id.row_hide_clips);
        hideBillboardRow = findViewById(R.id.row_hide_billboard);
        hideNewAndHotRow = findViewById(R.id.row_hide_new_hot);
        hidePromoRowsRow = findViewById(R.id.row_hide_promo_rows);
        hideTopTenRowsRow = findViewById(R.id.row_hide_top_ten);
        autoSkipIntroRow = findViewById(R.id.row_auto_skip_intro);
        autoSkipRecapRow = findViewById(R.id.row_auto_skip_recap);
        autoContinueWatchingRow = findViewById(R.id.row_auto_continue_watching);
        postPlayModeRow = findViewById(R.id.row_post_play_mode);
        rememberBrightnessRow = findViewById(R.id.row_remember_brightness);
        hideContentAdvisoryRow = findViewById(R.id.row_hide_content_advisory);
        hidePlayerThumbsRow = findViewById(R.id.row_hide_player_thumbs);
        subtitleOverrideRow = findViewById(R.id.row_subtitle_override);
        subtitleControlsContainer = findViewById(R.id.subtitle_controls_container);
        subtitleContrastRow = findViewById(R.id.row_subtitle_contrast);
        disablePreviewsRow = findViewById(R.id.row_disable_previews);
        defaultLaunchTabRow = findViewById(R.id.row_default_launch_tab);
        debugLoggingRow = findViewById(R.id.row_debug_logging);
        callbackObserverRow = findViewById(R.id.row_observe_callbacks);
        playgraphObserverRow = findViewById(R.id.row_observe_playgraph);

        blockVideoAdsSwitch = findViewById(R.id.switch_block_video_ads);
        blockPauseAdsSwitch = findViewById(R.id.switch_block_pause_ads);
        customThemeSwitch = findViewById(R.id.switch_enable_custom_theme);
        hideGamesSwitch = findViewById(R.id.switch_hide_games);
        hideClipsSwitch = findViewById(R.id.switch_hide_clips);
        hideBillboardSwitch = findViewById(R.id.switch_hide_billboard);
        hideNewAndHotSwitch = findViewById(R.id.switch_hide_new_hot);
        hidePromoRowsSwitch = findViewById(R.id.switch_hide_promo_rows);
        hideTopTenRowsSwitch = findViewById(R.id.switch_hide_top_ten);
        autoSkipIntroSwitch = findViewById(R.id.switch_auto_skip_intro);
        autoSkipRecapSwitch = findViewById(R.id.switch_auto_skip_recap);
        autoContinueWatchingSwitch = findViewById(R.id.switch_auto_continue_watching);
        rememberBrightnessSwitch = findViewById(R.id.switch_remember_brightness);
        hideContentAdvisorySwitch = findViewById(R.id.switch_hide_content_advisory);
        hidePlayerThumbsSwitch = findViewById(R.id.switch_hide_player_thumbs);
        subtitleOverrideSwitch = findViewById(R.id.switch_subtitle_override);
        subtitleContrastSwitch = findViewById(R.id.switch_subtitle_contrast);
        disablePreviewsSwitch = findViewById(R.id.switch_disable_previews);
        debugLoggingSwitch = findViewById(R.id.switch_debug_logging);
        callbackObserverSwitch = findViewById(R.id.switch_observe_callbacks);
        playgraphObserverSwitch = findViewById(R.id.switch_observe_playgraph);

        postPlayModeValue = findViewById(R.id.post_play_mode_value);
        subtitleScaleLabel = findViewById(R.id.subtitle_scale_label);
        subtitleScaleSlider = findViewById(R.id.slider_subtitle_scale);
        subtitleOffsetLabel = findViewById(R.id.subtitle_offset_label);
        subtitleOffsetSlider = findViewById(R.id.slider_subtitle_offset);
        defaultLaunchTabValue = findViewById(R.id.default_launch_tab_value);

        MaterialButton exportBackupButton = findViewById(R.id.btn_export_backup);
        exportBackupButton.setOnClickListener(view ->
                createBackupDocumentLauncher.launch("project-scarlet-backup.scarlet.json"));
        MaterialButton importBackupButton = findViewById(R.id.btn_import_backup);
        importBackupButton.setOnClickListener(view ->
                openBackupDocumentLauncher.launch(new String[]{"application/json", "text/plain", "*/*"}));
        MaterialButton resetAllSettingsButton = findViewById(R.id.btn_reset_all_settings);
        resetAllSettingsButton.setOnClickListener(view -> confirmResetAllSettings());

        declutterHiddenPill = findViewById(R.id.declutter_hidden_pill);
        resetDeclutterButton = findViewById(R.id.btn_reset_declutter);
        resetDeclutterButton.setOnClickListener(view -> resetAllDeclutterOptions());

        mainPreviewActiveBanner = findViewById(R.id.main_preview_active_banner);
        MaterialButton discardPreviewButton = findViewById(R.id.btn_main_discard_preview);
        discardPreviewButton.setOnClickListener(view -> discardLivePreview());

        themeActiveLabel = findViewById(R.id.theme_active_label);
        themeStatusPill = findViewById(R.id.theme_status_pill);
        themeActiveHint = findViewById(R.id.theme_active_hint);
        swatchAccent = findViewById(R.id.swatch_accent);
        swatchScrubber = findViewById(R.id.swatch_scrubber);
        swatchBackground = findViewById(R.id.swatch_background);
        swatchSurface = findViewById(R.id.swatch_surface);
        swatchBorder = findViewById(R.id.swatch_border);
        swatchTextPrimary = findViewById(R.id.swatch_text_primary);

        MaterialButton openThemeStudioButton = findViewById(R.id.btn_open_theme_studio);
        openThemeStudioButton.setOnClickListener(view -> openThemeStudio());

        mappingCompatBadge = findViewById(R.id.mapping_compat_badge);
        mappingInstalledVersion = findViewById(R.id.mapping_installed_version);
        mappingInstalledHash = findViewById(R.id.mapping_installed_hash);
        mappingActiveProfile = findViewById(R.id.mapping_active_profile);
        mappingErrorDetail = findViewById(R.id.mapping_error_detail);

        MaterialButton importMappingButton = findViewById(R.id.btn_import_mapping);
        importMappingButton.setOnClickListener(view -> showImportMappingChooser());
        MaterialButton copyBuildInfoButton = findViewById(R.id.btn_copy_build_info);
        copyBuildInfoButton.setOnClickListener(view -> copyNetflixBuildInfo());
        checkMappingUpdatesButton = findViewById(R.id.btn_check_mapping_updates);
        checkMappingUpdatesButton.setOnClickListener(view -> checkRemoteMappingUpdates());
        resetMappingButton = findViewById(R.id.btn_reset_mapping);
        resetMappingButton.setOnClickListener(view -> resetCustomMapping());

        debugSectionContainer = findViewById(R.id.section_debug_container);
        MaterialButton hideDebugButton = findViewById(R.id.btn_hide_debug);
        hideDebugButton.setOnClickListener(view -> {
            setDebugSettingsUnlocked(false);
            versionTapCount = 0;
            showSnackbar(getString(R.string.debug_hidden_snackbar));
        });

        applyDebugSectionVisibility(isDebugSettingsUnlocked());

        bindPreferenceRow(
                blockVideoAdsRow,
                blockVideoAdsSwitch,
                ScarletConfig.PREF_BLOCK_VIDEO_ADS,
                getString(R.string.toggle_video_ads_title)
        );
        bindPreferenceRow(
                blockPauseAdsRow,
                blockPauseAdsSwitch,
                ScarletConfig.PREF_BLOCK_PAUSE_ADS,
                getString(R.string.toggle_pause_ads_title)
        );
        bindPreferenceRow(
                customThemeRow,
                customThemeSwitch,
                ScarletConfig.PREF_ENABLE_CUSTOM_THEME,
                getString(R.string.toggle_custom_theme_title)
        );
        bindPreferenceRow(
                hideGamesRow,
                hideGamesSwitch,
                ScarletConfig.PREF_HIDE_GAMES,
                getString(R.string.toggle_hide_games_title)
        );
        bindPreferenceRow(
                hideClipsRow,
                hideClipsSwitch,
                ScarletConfig.PREF_HIDE_CLIPS,
                getString(R.string.toggle_hide_clips_title)
        );
        bindPreferenceRow(
                hideBillboardRow,
                hideBillboardSwitch,
                ScarletConfig.PREF_HIDE_BILLBOARD,
                getString(R.string.toggle_hide_billboard_title)
        );
        bindPreferenceRow(
                hideNewAndHotRow,
                hideNewAndHotSwitch,
                ScarletConfig.PREF_HIDE_NEW_AND_HOT,
                getString(R.string.toggle_hide_new_hot_title)
        );
        bindPreferenceRow(
                hidePromoRowsRow,
                hidePromoRowsSwitch,
                ScarletConfig.PREF_HIDE_PROMO_ROWS,
                getString(R.string.toggle_hide_promo_rows_title)
        );
        bindPreferenceRow(
                hideTopTenRowsRow,
                hideTopTenRowsSwitch,
                ScarletConfig.PREF_HIDE_TOP_TEN_ROWS,
                getString(R.string.toggle_hide_top_ten_title)
        );
        bindPreferenceRow(
                autoSkipIntroRow,
                autoSkipIntroSwitch,
                ScarletConfig.PREF_AUTO_SKIP_INTRO,
                getString(R.string.toggle_auto_skip_intro_title)
        );
        bindPreferenceRow(
                autoSkipRecapRow,
                autoSkipRecapSwitch,
                ScarletConfig.PREF_AUTO_SKIP_RECAP,
                getString(R.string.toggle_auto_skip_recap_title)
        );
        bindPreferenceRow(
                autoContinueWatchingRow,
                autoContinueWatchingSwitch,
                ScarletConfig.PREF_AUTO_CONTINUE_WATCHING,
                getString(R.string.toggle_auto_continue_title)
        );
        bindPreferenceRow(
                rememberBrightnessRow,
                rememberBrightnessSwitch,
                ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS,
                getString(R.string.toggle_remember_brightness_title)
        );
        bindPreferenceRow(
                hideContentAdvisoryRow,
                hideContentAdvisorySwitch,
                ScarletConfig.PREF_HIDE_CONTENT_ADVISORY,
                getString(R.string.toggle_hide_advisory_title)
        );
        bindPreferenceRow(
                hidePlayerThumbsRow,
                hidePlayerThumbsSwitch,
                ScarletConfig.PREF_HIDE_PLAYER_THUMBS,
                getString(R.string.toggle_hide_player_thumbs_title)
        );
        bindPreferenceRow(
                subtitleOverrideRow,
                subtitleOverrideSwitch,
                ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED,
                getString(R.string.toggle_subtitle_override_title)
        );
        bindPreferenceRow(
                subtitleContrastRow,
                subtitleContrastSwitch,
                ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST,
                getString(R.string.toggle_subtitle_contrast_title)
        );
        bindPreferenceRow(
                disablePreviewsRow,
                disablePreviewsSwitch,
                ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS,
                getString(R.string.toggle_disable_previews_title)
        );
        postPlayModeRow.setOnClickListener(view -> {
            if (canToggleFeatures) {
                showPostPlayModeDialog();
            }
        });
        defaultLaunchTabRow.setOnClickListener(view -> {
            if (canToggleFeatures) {
                showDefaultLaunchTabDialog();
            }
        });
        subtitleScaleSlider.addOnChangeListener((slider, value, fromUser) -> {
            int pct = Math.round(value);
            subtitleScaleLabel.setText(getString(R.string.subtitle_scale_label, pct));
            if (fromUser && !updatingUi) {
                saveFloatPreference(ScarletConfig.PREF_SUBTITLE_SCALE, pct / 100.0f);
            }
        });
        subtitleOffsetSlider.addOnChangeListener((slider, value, fromUser) -> {
            int dp = Math.round(value);
            subtitleOffsetLabel.setText(getString(R.string.subtitle_offset_label, dp));
            if (fromUser && !updatingUi) {
                saveIntPreference(ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP, dp);
            }
        });
        bindPreferenceRow(
                debugLoggingRow,
                debugLoggingSwitch,
                ScarletConfig.PREF_DEBUG_LOGGING,
                getString(R.string.toggle_debug_logging_title)
        );
        bindPreferenceRow(
                callbackObserverRow,
                callbackObserverSwitch,
                ScarletConfig.PREF_OBSERVE_AD_BREAK_CALLBACKS,
                getString(R.string.toggle_callback_observer_title)
        );
        bindPreferenceRow(
                playgraphObserverRow,
                playgraphObserverSwitch,
                ScarletConfig.PREF_OBSERVE_AD_PLAYGRAPH,
                getString(R.string.toggle_playgraph_observer_title)
        );

        if (savedInstanceState != null) {
            selectedTabId = savedInstanceState.getInt(STATE_SELECTED_TAB, R.id.nav_home);
        }
        bottomNavigation.setSelectedItemId(selectedTabId);
        switchToTab(selectedTabId, false);

        refreshUi(ScarletApplication.getService());
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_SELECTED_TAB, selectedTabId);
    }

    @Override
    protected void onStart() {
        super.onStart();
        ScarletApplication.addServiceStateListener(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi(ScarletApplication.getService());
    }

    @Override
    protected void onStop() {
        ScarletApplication.removeServiceStateListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        backgroundExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onServiceStateChanged(XposedService current) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                refreshUi(current);
            }
        });
    }

    private void openThemeStudio() {
        Intent intent = new Intent(this, ThemeEditorActivity.class);
        if (lastSavedThemeCss != null && !lastSavedThemeCss.isEmpty()) {
            intent.putExtra(ThemeEditorActivity.EXTRA_INITIAL_CSS, lastSavedThemeCss);
        }
        startActivity(intent);
    }

    private void openNetflixApp() {
        Intent launchIntent = getPackageManager()
                .getLaunchIntentForPackage(ScarletConfig.TARGET_PACKAGE);
        if (launchIntent == null) {
            showSnackbar(getString(R.string.theme_preview_netflix_missing_snackbar));
            return;
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(launchIntent);
        } catch (ActivityNotFoundException error) {
            showSnackbar(getString(R.string.theme_preview_netflix_missing_snackbar));
        }
    }

    private void openNetflixAppInfo() {
        if (!installedNetflixInfo.installed && queryPackageInfo(ScarletConfig.TARGET_PACKAGE) == null) {
            showSnackbar(getString(R.string.theme_preview_netflix_missing_snackbar));
            return;
        }
        Intent intent = new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", ScarletConfig.TARGET_PACKAGE, null)
        );
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            showSnackbar(getString(R.string.snackbar_app_info_unavailable));
        }
    }

    private void discardLivePreview() {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            mainPreviewActiveBanner.setVisibility(View.GONE);
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit()
                    .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false)
                    .putString(ScarletConfig.PREF_PREVIEW_TOKEN, "")
                    .putString(ScarletConfig.PREF_PREVIEW_THEME_CSS, "")
                    .commit();
            mainPreviewActiveBanner.setVisibility(View.GONE);
            showSnackbar(getString(R.string.theme_preview_discarded_snackbar));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        }
    }

    private void handleVersionPillTap() {
        if (isDebugSettingsUnlocked()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastVersionTapMs > DEBUG_TAP_TIMEOUT_MS) {
            versionTapCount = 0;
        }
        lastVersionTapMs = now;
        versionTapCount++;

        int remaining = DEBUG_UNLOCK_TAPS_REQUIRED - versionTapCount;
        if (remaining <= 0) {
            versionTapCount = 0;
            setDebugSettingsUnlocked(true);
            bottomNavigation.setSelectedItemId(R.id.nav_home);
            pageHome.post(() -> pageHome.smoothScrollTo(0, debugSectionContainer.getTop()));
            showSnackbar(getString(R.string.debug_unlocked_snackbar));
        } else if (versionTapCount >= DEBUG_HINT_START_TAP) {
            String message = (remaining == 1)
                    ? getString(R.string.debug_unlock_countdown_one)
                    : getString(R.string.debug_unlock_countdown_many, remaining);
            showSnackbar(message);
        }
    }

    private boolean isDebugSettingsUnlocked() {
        SharedPreferences uiPrefs = getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE);
        return uiPrefs.getBoolean(KEY_DEBUG_UNLOCKED, false);
    }

    private void setDebugSettingsUnlocked(boolean unlocked) {
        SharedPreferences uiPrefs = getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE);
        uiPrefs.edit().putBoolean(KEY_DEBUG_UNLOCKED, unlocked).apply();
        applyDebugSectionVisibility(unlocked);
    }

    private void applyDebugSectionVisibility(boolean unlocked) {
        debugSectionContainer.setVisibility(unlocked ? View.VISIBLE : View.GONE);
    }

    private void applyTopEdgeInsets(View target) {
        final int initialLeft = target.getPaddingLeft();
        final int initialTop = target.getPaddingTop();
        final int initialRight = target.getPaddingRight();
        final int initialBottom = target.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(target, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(
                    initialLeft + bars.left,
                    initialTop + bars.top,
                    initialRight + bars.right,
                    initialBottom
            );
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(target);
    }

    private void applyBottomEdgeInsets(View target) {
        final int initialLeft = target.getPaddingLeft();
        final int initialTop = target.getPaddingTop();
        final int initialRight = target.getPaddingRight();
        final int initialBottom = target.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(target, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(
                    initialLeft + bars.left,
                    initialTop,
                    initialRight + bars.right,
                    initialBottom + bars.bottom
            );
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(target);
    }

    private String resolveVersionLabel() {
        PackageInfo info = queryPackageInfo(getPackageName());
        if (info != null && info.versionName != null && !info.versionName.isEmpty()) {
            return getString(R.string.version_format, info.versionName);
        }
        return getString(R.string.version_fallback);
    }

    private PackageInfo queryPackageInfo(String packageName) {
        try {
            PackageManager pm = getPackageManager();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0));
            }
            return getPackageInfoLegacy(pm, packageName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private PackageInfo getPackageInfoLegacy(PackageManager pm, String packageName)
            throws PackageManager.NameNotFoundException {
        return pm.getPackageInfo(packageName, 0);
    }

    private void bindPreferenceRow(
            View row,
            MaterialSwitch toggle,
            String prefKey,
            String featureTitle
    ) {
        row.setOnClickListener(view -> {
            if (toggle.isEnabled()) {
                toggle.toggle();
            }
        });

        toggle.setOnCheckedChangeListener((button, enabled) -> {
            if (updatingUi) {
                return;
            }
            XposedService current = ScarletApplication.getService();
            if (current == null) {
                showSnackbar(getString(R.string.snackbar_service_unavailable));
                refreshUi(null);
                return;
            }
            try {
                SharedPreferences prefs = current.getRemotePreferences(
                        ScarletConfig.REMOTE_PREFS_GROUP);
                prefs.edit().putBoolean(prefKey, enabled).apply();
                if (ScarletConfig.PREF_ENABLE_CUSTOM_THEME.equals(prefKey)) {
                    updateThemeStatusPill(enabled && toggle.isEnabled());
                }
                if (ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED.equals(prefKey)) {
                    subtitleControlsContainer.setVisibility(
                            enabled && canToggleFeatures ? View.VISIBLE : View.GONE);
                }
                updateDeclutterHeaderSummary(canToggleFeatures);
                updateStatusFeatureSummaryChips();
                showSnackbar(getString(
                        enabled ? R.string.snackbar_feature_enabled : R.string.snackbar_feature_disabled,
                        featureTitle
                ));
            } catch (Throwable error) {
                showSnackbar(getString(
                        R.string.snackbar_pref_error,
                        error.getClass().getSimpleName()
                ));
                refreshUi(current);
            }
        });
    }

    private void refreshUi(XposedService current) {
        updatingUi = true;
        try {
            if (current == null) {
                latestServiceSnapshot = ServiceSnapshot.disconnected();
                canToggleFeatures = false;
                lastCustomMappingJson = "";
                mainPreviewActiveBanner.setVisibility(View.GONE);
                setAllSwitches(
                        false,
                        false, false, false,
                        false, false, false, false, false, false,
                        false, false, false
                );
                setQolControls(
                        false,
                        false, false, false, ScarletConfig.POST_PLAY_DEFAULT,
                        false, false, false, false,
                        NetflixQolEngine.DEFAULT_SUBTITLE_SCALE,
                        NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP,
                        false,
                        false, ScarletConfig.LAUNCH_TAB_DEFAULT
                );
                updateThemePreviewStrip("", false, false);
                updateDeclutterHeaderSummary(false);
            } else {
                List<String> scope = current.getScope();
                boolean hasNetflix = scope != null && scope.contains(ScarletConfig.TARGET_PACKAGE);
                boolean hasExtraApps = hasExtraneousScopeEntries(scope);
                int apiVersion = current.getApiVersion();
                boolean apiSupported = apiVersion >= MIN_SUPPORTED_XPOSED_API;

                latestServiceSnapshot = new ServiceSnapshot(
                        true,
                        null,
                        current.getFrameworkName(),
                        apiVersion,
                        apiSupported,
                        hasNetflix,
                        hasExtraApps
                );

                SharedPreferences prefs = current.getRemotePreferences(
                        ScarletConfig.REMOTE_PREFS_GROUP);
                boolean canToggle = hasNetflix && apiSupported;
                canToggleFeatures = canToggle;
                boolean customThemeEnabled = prefs.getBoolean(
                        ScarletConfig.PREF_ENABLE_CUSTOM_THEME, false);
                setAllSwitches(
                        canToggle,
                        prefs.getBoolean(ScarletConfig.PREF_BLOCK_VIDEO_ADS, false),
                        prefs.getBoolean(ScarletConfig.PREF_BLOCK_PAUSE_ADS, false),
                        customThemeEnabled,
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_GAMES, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_CLIPS, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_BILLBOARD, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_NEW_AND_HOT, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_PROMO_ROWS, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_TOP_TEN_ROWS, false),
                        prefs.getBoolean(ScarletConfig.PREF_DEBUG_LOGGING, false),
                        prefs.getBoolean(ScarletConfig.PREF_OBSERVE_AD_BREAK_CALLBACKS, false),
                        prefs.getBoolean(ScarletConfig.PREF_OBSERVE_AD_PLAYGRAPH, false)
                );
                setQolControls(
                        canToggle,
                        prefs.getBoolean(ScarletConfig.PREF_AUTO_SKIP_INTRO, false),
                        prefs.getBoolean(ScarletConfig.PREF_AUTO_SKIP_RECAP, false),
                        prefs.getBoolean(ScarletConfig.PREF_AUTO_CONTINUE_WATCHING, false),
                        prefs.getString(
                                ScarletConfig.PREF_POST_PLAY_MODE,
                                ScarletConfig.POST_PLAY_DEFAULT),
                        prefs.getBoolean(ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_CONTENT_ADVISORY, false),
                        prefs.getBoolean(ScarletConfig.PREF_HIDE_PLAYER_THUMBS, false),
                        prefs.getBoolean(ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED, false),
                        prefs.getFloat(
                                ScarletConfig.PREF_SUBTITLE_SCALE,
                                NetflixQolEngine.DEFAULT_SUBTITLE_SCALE),
                        prefs.getInt(
                                ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP,
                                NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP),
                        prefs.getBoolean(ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST, false),
                        prefs.getBoolean(ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS, false),
                        prefs.getString(
                                ScarletConfig.PREF_DEFAULT_LAUNCH_TAB,
                                ScarletConfig.LAUNCH_TAB_DEFAULT)
                );
                boolean previewActive = prefs.getBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false);
                mainPreviewActiveBanner.setVisibility(previewActive ? View.VISIBLE : View.GONE);

                String savedCss = prefs.getString(ScarletConfig.PREF_CUSTOM_THEME_CSS, "");
                updateThemePreviewStrip(savedCss, canToggle, canToggle && customThemeEnabled);
                updateDeclutterHeaderSummary(canToggle);

                String customMapping = prefs.getString(
                        ScarletConfig.PREF_CUSTOM_MAPPING_JSON, "");
                lastCustomMappingJson = customMapping != null ? customMapping : "";
            }
        } catch (Throwable error) {
            latestServiceSnapshot = ServiceSnapshot.error(error.getClass().getSimpleName());
            canToggleFeatures = false;
            lastCustomMappingJson = "";
            mainPreviewActiveBanner.setVisibility(View.GONE);
            setAllSwitches(
                    false,
                    false, false, false,
                    false, false, false, false, false, false,
                    false, false, false
            );
            setQolControls(
                    false,
                    false, false, false, ScarletConfig.POST_PLAY_DEFAULT,
                    false, false, false, false,
                    NetflixQolEngine.DEFAULT_SUBTITLE_SCALE,
                    NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP,
                    false,
                    false, ScarletConfig.LAUNCH_TAB_DEFAULT
            );
            updateThemePreviewStrip("", false, false);
            updateDeclutterHeaderSummary(false);
        } finally {
            updatingUi = false;
        }

        updateStatusFeatureSummaryChips();
        refreshInstalledNetflixBuild();
    }

    private void refreshInstalledNetflixBuild() {
        PackageInfo netflixInfo = queryPackageInfo(ScarletConfig.TARGET_PACKAGE);
        if (netflixInfo == null || netflixInfo.applicationInfo == null) {
            buildCheckGeneration.incrementAndGet();
            cachedApkKey = null;
            cachedClasses4Sha256 = null;
            installedNetflixInfo = InstalledNetflixInfo.notInstalled();
            latestResolution = null;
            renderStatusHero();
            renderNetflixMappingCard();
            return;
        }

        final String versionName = netflixInfo.versionName != null ? netflixInfo.versionName : "";
        final long versionCode = PackageInfoCompat.getLongVersionCode(netflixInfo);
        final String sourceDir = netflixInfo.applicationInfo.sourceDir;
        final long lastUpdateTime = netflixInfo.lastUpdateTime;
        final String apkKey = (sourceDir != null ? sourceDir : "") + ":" + lastUpdateTime;

        if (apkKey.equals(cachedApkKey)) {
            installedNetflixInfo = InstalledNetflixInfo.resolved(
                    versionName, versionCode, sourceDir, lastUpdateTime, cachedClasses4Sha256);
            latestResolution = NetflixBuildRegistry.resolveForHash(
                    cachedClasses4Sha256, lastCustomMappingJson);
            renderStatusHero();
            renderNetflixMappingCard();
            return;
        }

        installedNetflixInfo = InstalledNetflixInfo.checking(
                versionName, versionCode, sourceDir, lastUpdateTime);
        latestResolution = null;
        renderStatusHero();
        renderNetflixMappingCard();

        final int generation = buildCheckGeneration.incrementAndGet();
        backgroundExecutor.execute(() -> {
            String computedHash = NetflixBuildRegistry.computeClasses4Sha256(sourceDir);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != buildCheckGeneration.get()) {
                    return;
                }
                cachedApkKey = apkKey;
                cachedClasses4Sha256 = computedHash;
                installedNetflixInfo = InstalledNetflixInfo.resolved(
                        versionName, versionCode, sourceDir, lastUpdateTime, computedHash);
                latestResolution = NetflixBuildRegistry.resolveForHash(
                        computedHash, lastCustomMappingJson);
                renderStatusHero();
                renderNetflixMappingCard();
            });
        });
    }

    private void renderStatusHero() {
        ServiceSnapshot service = latestServiceSnapshot;
        if (!service.connected) {
            String body = (service.serviceErrorName != null)
                    ? getString(R.string.status_service_error_body, service.serviceErrorName)
                    : getString(R.string.status_disconnected_body);
            applyStatusHero(
                    HeroTone.ERROR,
                    R.drawable.ic_warning,
                    getString(R.string.status_disconnected_title),
                    body,
                    null
            );
            return;
        }

        String frameworkLine = getString(
                R.string.status_framework_line,
                service.frameworkName,
                service.apiVersion
        );

        if (!service.apiSupported) {
            applyStatusHero(
                    HeroTone.ERROR,
                    R.drawable.ic_warning,
                    getString(R.string.status_attention_title),
                    frameworkLine,
                    getString(R.string.status_api_unsupported, service.apiVersion)
            );
            return;
        }

        if (!service.hasNetflixScope) {
            applyStatusHero(
                    HeroTone.ERROR,
                    R.drawable.ic_warning,
                    getString(R.string.status_attention_title),
                    frameworkLine,
                    getString(R.string.status_scope_missing)
            );
            return;
        }

        if (service.hasExtraScope) {
            applyStatusHero(
                    HeroTone.ATTENTION,
                    R.drawable.ic_warning,
                    getString(R.string.status_attention_title),
                    frameworkLine,
                    getString(R.string.status_scope_extra)
            );
            return;
        }

        // Xposed API >= 102 and strict Netflix scope verified; now integrate live Netflix build status.
        if (!installedNetflixInfo.installed) {
            applyStatusHero(
                    HeroTone.ATTENTION,
                    R.drawable.ic_warning,
                    getString(R.string.status_netflix_missing_title),
                    frameworkLine,
                    getString(R.string.status_netflix_missing_detail)
            );
            return;
        }

        if (installedNetflixInfo.hashingInProgress || latestResolution == null) {
            applyStatusHero(
                    HeroTone.ATTENTION,
                    R.drawable.ic_info,
                    getString(R.string.status_checking_title),
                    frameworkLine,
                    getString(R.string.status_checking_detail)
            );
            return;
        }

        if (latestResolution.isMatched()) {
            NetflixMappingProfile matched = latestResolution.profile;
            int detailRes = (latestResolution.status == NetflixBuildRegistry.Status.MATCHED_CUSTOM)
                    ? R.string.status_verified_custom_detail
                    : R.string.status_verified_builtin_detail;
            applyStatusHero(
                    HeroTone.HEALTHY,
                    R.drawable.ic_check_circle,
                    getString(R.string.status_active_title),
                    frameworkLine,
                    getString(detailRes, installedNetflixInfo.displayVersionName(), matched.symbolCount())
            );
            return;
        }

        String detail = (installedNetflixInfo.classes4Sha256 == null)
                ? getString(
                        R.string.status_mapping_unreadable_detail,
                        installedNetflixInfo.displayVersionName())
                : getString(
                        R.string.status_mapping_needed_detail,
                        installedNetflixInfo.displayVersionName());
        applyStatusHero(
                HeroTone.ATTENTION,
                R.drawable.ic_warning,
                getString(R.string.status_mapping_needed_title),
                frameworkLine,
                detail
        );
    }

    private void renderNetflixMappingCard() {
        boolean hasCustomStored = hasStoredCustomMapping();
        resetMappingButton.setVisibility(
                (latestServiceSnapshot.connected && hasCustomStored) ? View.VISIBLE : View.GONE);

        if (!installedNetflixInfo.installed) {
            applyPillColors(
                    mappingCompatBadge,
                    com.google.android.material.R.attr.colorErrorContainer,
                    com.google.android.material.R.attr.colorOnErrorContainer
            );
            mappingCompatBadge.setText(R.string.mapping_badge_not_installed);
            mappingInstalledVersion.setText(R.string.mapping_installed_not_found);
            mappingInstalledHash.setVisibility(View.GONE);
            mappingActiveProfile.setText(R.string.mapping_active_none);
            mappingErrorDetail.setVisibility(View.GONE);
            return;
        }

        mappingInstalledVersion.setText(getString(
                R.string.mapping_installed_value_format,
                installedNetflixInfo.displayVersionName(),
                installedNetflixInfo.versionCode
        ));
        mappingInstalledHash.setVisibility(View.VISIBLE);

        if (installedNetflixInfo.hashingInProgress || latestResolution == null) {
            applyPillColors(
                    mappingCompatBadge,
                    com.google.android.material.R.attr.colorSecondaryContainer,
                    com.google.android.material.R.attr.colorOnSecondaryContainer
            );
            mappingCompatBadge.setText(R.string.mapping_badge_checking);
            mappingInstalledHash.setText(R.string.mapping_hash_checking);
            mappingActiveProfile.setText(R.string.mapping_active_checking);
            mappingErrorDetail.setVisibility(View.GONE);
            return;
        }

        String shortHash = latestResolution.shortDetectedSha256();
        if (!shortHash.isEmpty()) {
            mappingInstalledHash.setText(getString(R.string.mapping_hash_format, shortHash));
        } else {
            mappingInstalledHash.setText(R.string.mapping_hash_unavailable);
        }

        if (latestResolution.status == NetflixBuildRegistry.Status.MATCHED_CUSTOM
                && latestResolution.profile != null) {
            NetflixMappingProfile profile = latestResolution.profile;
            applyPillColors(
                    mappingCompatBadge,
                    com.google.android.material.R.attr.colorPrimaryContainer,
                    com.google.android.material.R.attr.colorOnPrimaryContainer
            );
            mappingCompatBadge.setText(R.string.mapping_badge_custom);
            mappingActiveProfile.setText(getString(
                    R.string.mapping_active_custom_format,
                    profile.versionName,
                    profile.versionCode,
                    profile.symbolCount()
            ));
            mappingErrorDetail.setVisibility(View.GONE);
        } else if (latestResolution.status == NetflixBuildRegistry.Status.MATCHED_BUILTIN
                && latestResolution.profile != null) {
            NetflixMappingProfile profile = latestResolution.profile;
            applyPillColors(
                    mappingCompatBadge,
                    com.google.android.material.R.attr.colorPrimaryContainer,
                    com.google.android.material.R.attr.colorOnPrimaryContainer
            );
            mappingCompatBadge.setText(R.string.mapping_badge_builtin);
            mappingActiveProfile.setText(getString(
                    R.string.mapping_active_builtin_format,
                    profile.versionName,
                    profile.versionCode,
                    profile.symbolCount()
            ));
            mappingErrorDetail.setVisibility(View.GONE);
        } else {
            applyPillColors(
                    mappingCompatBadge,
                    com.google.android.material.R.attr.colorTertiaryContainer,
                    com.google.android.material.R.attr.colorOnTertiaryContainer
            );
            mappingCompatBadge.setText(R.string.mapping_badge_update_needed);
            mappingActiveProfile.setText(R.string.mapping_active_none);
            if (latestResolution.customMappingError != null
                    && !latestResolution.customMappingError.isEmpty()) {
                mappingErrorDetail.setText(latestResolution.customMappingError);
                mappingErrorDetail.setVisibility(View.VISIBLE);
            } else {
                mappingErrorDetail.setVisibility(View.GONE);
            }
        }
    }

    private boolean hasStoredCustomMapping() {
        return lastCustomMappingJson != null && !lastCustomMappingJson.trim().isEmpty();
    }

    private void showImportMappingChooser() {
        if (ScarletApplication.getService() == null) {
            showSnackbar(getString(R.string.mapping_import_requires_lsposed));
            return;
        }
        CharSequence[] options = new CharSequence[]{
                getString(R.string.mapping_import_option_file),
                getString(R.string.mapping_import_option_paste)
        };
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.mapping_import_dialog_title)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        openMappingDocumentLauncher.launch(
                                new String[]{"application/json", "text/plain", "*/*"});
                    } else if (which == 1) {
                        showPasteMappingDialog();
                    }
                })
                .setNegativeButton(R.string.color_picker_cancel, null)
                .show();
    }

    private void showPasteMappingDialog() {
        int horizontalMargin = dpToPx(24);
        int topMargin = dpToPx(8);

        FrameLayout container = new FrameLayout(this);
        TextInputLayout inputLayout = new TextInputLayout(this);
        inputLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        inputLayout.setHint(getString(R.string.mapping_paste_hint));
        FrameLayout.LayoutParams layoutParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
        );
        layoutParams.setMargins(horizontalMargin, topMargin, horizontalMargin, 0);
        inputLayout.setLayoutParams(layoutParams);

        TextInputEditText editText = new TextInputEditText(inputLayout.getContext());
        editText.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        );
        editText.setMinLines(6);
        editText.setMaxLines(12);
        editText.setGravity(Gravity.TOP | Gravity.START);
        editText.setTypeface(Typeface.MONOSPACE);
        editText.setTextSize(12f);
        inputLayout.addView(editText);
        container.addView(inputLayout);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.mapping_paste_dialog_title)
                .setView(container)
                .setPositiveButton(R.string.mapping_paste_apply, null)
                .setNegativeButton(R.string.color_picker_cancel, null)
                .create();

        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    CharSequence raw = editText.getText();
                    String json = raw != null ? raw.toString() : "";
                    NetflixMappingProfile.ParseResult result =
                            NetflixBuildRegistry.validateCustomMappingJson(json);
                    if (!result.isValid()) {
                        inputLayout.setError(result.error);
                        return;
                    }
                    inputLayout.setError(null);
                    if (saveValidatedMappingProfile(result.profile)) {
                        dialog.dismiss();
                    }
                }));
        dialog.show();
    }

    private void handlePickedMappingDocument(Uri uri) {
        if (uri == null) {
            return;
        }
        backgroundExecutor.execute(() -> {
            String json = null;
            String readError = null;
            try {
                json = readUtf8WithLimit(uri, MAX_MAPPING_FILE_BYTES);
            } catch (MappingTooLargeException tooLarge) {
                readError = getString(R.string.mapping_file_too_large);
            } catch (Throwable error) {
                readError = getString(
                        R.string.mapping_file_read_error,
                        error.getClass().getSimpleName()
                );
            }

            final String finalJson = json;
            final String finalError = readError;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (finalError != null) {
                    showInvalidMappingDialog(finalError);
                    return;
                }
                NetflixMappingProfile.ParseResult result =
                        NetflixBuildRegistry.validateCustomMappingJson(finalJson);
                if (!result.isValid()) {
                    showInvalidMappingDialog(result.error);
                    return;
                }
                saveValidatedMappingProfile(result.profile);
            });
        });
    }

    private String readUtf8WithLimit(Uri uri, int maxBytes)
            throws IOException, MappingTooLargeException {
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("Null stream");
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new MappingTooLargeException();
                }
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static final class MappingTooLargeException extends Exception {
        private static final long serialVersionUID = 1L;
    }

    private boolean saveValidatedMappingProfile(NetflixMappingProfile profile) {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.mapping_import_requires_lsposed));
            return false;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            String canonicalJson = profile.toJson();
            prefs.edit().putString(ScarletConfig.PREF_CUSTOM_MAPPING_JSON, canonicalJson).apply();
            lastCustomMappingJson = canonicalJson;
            refreshUi(current);

            boolean matchesInstalled = installedNetflixInfo.installed
                    && installedNetflixInfo.classes4Sha256 != null
                    && profile.classes4Sha256.equals(installedNetflixInfo.classes4Sha256);
            int msgRes = matchesInstalled
                    ? R.string.mapping_imported_matched_snackbar
                    : R.string.mapping_imported_mismatch_snackbar;
            showSnackbar(getString(msgRes, profile.versionName, profile.symbolCount()));
            return true;
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
            return false;
        }
    }

    private void resetCustomMapping() {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit().putString(ScarletConfig.PREF_CUSTOM_MAPPING_JSON, "").apply();
            lastCustomMappingJson = "";
            refreshUi(current);
            showSnackbar(getString(R.string.mapping_reset_snackbar));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        }
    }

    private void copyNetflixBuildInfo() {
        if (!installedNetflixInfo.installed) {
            showSnackbar(getString(R.string.theme_preview_netflix_missing_snackbar));
            return;
        }
        if (installedNetflixInfo.hashingInProgress) {
            showSnackbar(getString(R.string.mapping_copy_checking_snackbar));
            return;
        }
        String hashDisplay = (installedNetflixInfo.classes4Sha256 != null
                && !installedNetflixInfo.classes4Sha256.isEmpty())
                ? installedNetflixInfo.classes4Sha256
                : getString(R.string.mapping_copy_hash_unavailable);
        String payload = getString(
                R.string.mapping_copy_payload_format,
                installedNetflixInfo.displayVersionName(),
                installedNetflixInfo.versionCode,
                hashDisplay
        );
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Scarlet Netflix Build Info", payload));
            showSnackbar(getString(R.string.mapping_copy_success_snackbar));
        }
    }

    private void showInvalidMappingDialog(String errorDetail) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.mapping_invalid_dialog_title)
                .setMessage(errorDetail)
                .setPositiveButton(R.string.mapping_dialog_ok, null)
                .show();
    }

    private void updateThemePreviewStrip(String savedCss, boolean canApply, boolean themeActive) {
        lastSavedThemeCss = savedCss != null ? savedCss : "";
        ScarletTheme theme = ScarletThemeCss.parse(lastSavedThemeCss).theme;
        String resolvedName = resolveActiveThemeName(theme);
        if (resolvedName != null) {
            themeActiveLabel.setText(resolvedName);
        } else {
            themeActiveLabel.setText(R.string.theme_summary_custom_css);
        }
        updateThemeStatusPill(themeActive);
        themeActiveHint.setText(canApply
                ? R.string.theme_summary_default_hint
                : R.string.theme_summary_offline_hint);

        int outlineColor = MaterialColors.getColor(
                swatchAccent, com.google.android.material.R.attr.colorOutlineVariant);
        applySwatchColor(swatchAccent, theme.colors.accent, outlineColor);
        applySwatchColor(swatchScrubber, theme.colors.scrubber, outlineColor);
        applySwatchColor(swatchBackground, theme.colors.background, outlineColor);
        applySwatchColor(swatchSurface, theme.colors.surface, outlineColor);
        applySwatchColor(swatchBorder, theme.colors.border, outlineColor);
        applySwatchColor(swatchTextPrimary, theme.colors.textPrimary, outlineColor);
        populateThemeQuickPresets(theme, canApply);
    }

    private void updateThemeStatusPill(boolean active) {
        themeStatusPill.setText(active ? R.string.theme_status_active : R.string.theme_status_off);
        if (active) {
            applyPillColors(
                    themeStatusPill,
                    com.google.android.material.R.attr.colorPrimaryContainer,
                    com.google.android.material.R.attr.colorOnPrimaryContainer
            );
        } else {
            applyPillColors(
                    themeStatusPill,
                    com.google.android.material.R.attr.colorSurfaceContainerHighest,
                    com.google.android.material.R.attr.colorOnSurfaceVariant
            );
        }
    }

    private void applyPillColors(TextView pill, int bgAttr, int textAttr) {
        int bgColor = MaterialColors.getColor(pill, bgAttr);
        int textColor = MaterialColors.getColor(pill, textAttr);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dpToPx(100));
        background.setColor(bgColor);
        pill.setBackground(background);
        pill.setTextColor(textColor);
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private String resolveActiveThemeName(ScarletTheme theme) {
        ScarletTheme.Preset matchedPreset = ScarletTheme.matchPreset(theme);
        if (matchedPreset != null) {
            return matchedPreset.name;
        }
        for (CustomThemeStore.SavedTheme saved : customThemeStore.listAll()) {
            ScarletTheme parsed = ScarletThemeCss.parse(saved.css).theme;
            if (parsed.equals(theme)) {
                return saved.name;
            }
        }
        return null;
    }

    private void applySwatchColor(View target, int fillColor, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(0xFF000000 | (fillColor & 0x00FFFFFF));
        int strokePx = Math.max(1, Math.round(getResources().getDisplayMetrics().density));
        drawable.setStroke(strokePx, strokeColor);
        target.setBackground(drawable);
    }

    private static boolean hasExtraneousScopeEntries(List<String> scope) {
        if (scope == null) {
            return false;
        }
        for (String pkg : scope) {
            if (pkg != null && !ScarletConfig.TARGET_PACKAGE.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    private void applyStatusHero(
            HeroTone tone,
            int iconRes,
            String title,
            String primaryDetail,
            String secondaryDetail
    ) {
        int containerAttr;
        int onContainerAttr;
        switch (tone) {
            case HEALTHY:
                containerAttr = com.google.android.material.R.attr.colorPrimaryContainer;
                onContainerAttr = com.google.android.material.R.attr.colorOnPrimaryContainer;
                break;
            case ATTENTION:
                containerAttr = com.google.android.material.R.attr.colorTertiaryContainer;
                onContainerAttr = com.google.android.material.R.attr.colorOnTertiaryContainer;
                break;
            case ERROR:
            default:
                containerAttr = com.google.android.material.R.attr.colorErrorContainer;
                onContainerAttr = com.google.android.material.R.attr.colorOnErrorContainer;
                break;
        }

        int containerColor = MaterialColors.getColor(statusCard, containerAttr);
        int onContainerColor = MaterialColors.getColor(statusCard, onContainerAttr);
        latestHeroOnContainerColor = onContainerColor;

        statusCard.setCardBackgroundColor(containerColor);
        statusIcon.setImageResource(iconRes);
        ImageViewCompat.setImageTintList(statusIcon, ColorStateList.valueOf(onContainerColor));

        statusTitle.setText(title);
        statusTitle.setTextColor(onContainerColor);

        statusPrimaryDetail.setText(primaryDetail);
        statusPrimaryDetail.setTextColor(onContainerColor);

        if (secondaryDetail == null || secondaryDetail.isEmpty()) {
            statusSecondaryDetail.setVisibility(View.GONE);
        } else {
            statusSecondaryDetail.setVisibility(View.VISIBLE);
            statusSecondaryDetail.setText(secondaryDetail);
            statusSecondaryDetail.setTextColor(onContainerColor);
        }

        updateStatusFeatureSummaryChips();
    }

    private int countActiveDeclutterToggles() {
        int count = 0;
        if (hideGamesSwitch.isChecked()) count++;
        if (hideClipsSwitch.isChecked()) count++;
        if (hideBillboardSwitch.isChecked()) count++;
        if (hideNewAndHotSwitch.isChecked()) count++;
        if (hidePromoRowsSwitch.isChecked()) count++;
        if (hideTopTenRowsSwitch.isChecked()) count++;
        return count;
    }

    private void updateDeclutterHeaderSummary(boolean canToggle) {
        int hiddenCount = countActiveDeclutterToggles();
        if (canToggle && hiddenCount > 0) {
            declutterHiddenPill.setText(
                    getString(R.string.declutter_hidden_count_format, hiddenCount));
            applyPillColors(
                    declutterHiddenPill,
                    com.google.android.material.R.attr.colorPrimaryContainer,
                    com.google.android.material.R.attr.colorOnPrimaryContainer
            );
            declutterHiddenPill.setVisibility(View.VISIBLE);
            resetDeclutterButton.setVisibility(View.VISIBLE);
            resetDeclutterButton.setEnabled(true);
        } else {
            declutterHiddenPill.setVisibility(View.GONE);
            resetDeclutterButton.setVisibility(View.GONE);
            resetDeclutterButton.setEnabled(false);
        }
    }

    private void updateStatusFeatureSummaryChips() {
        if (!latestServiceSnapshot.connected) {
            statusFeatureChipsScroll.setVisibility(View.GONE);
            return;
        }
        statusFeatureChipsScroll.setVisibility(View.VISIBLE);

        int adBlockCount = (blockVideoAdsSwitch.isChecked() ? 1 : 0)
                + (blockPauseAdsSwitch.isChecked() ? 1 : 0);
        boolean themeActive = customThemeSwitch.isChecked();
        int declutterCount = countActiveDeclutterToggles();
        int qolCount = countActiveQolFeatures();

        statusChipAdblock.setText(getString(R.string.status_chip_adblock, adBlockCount));
        statusChipTheme.setText(getString(
                themeActive ? R.string.status_chip_theme_on : R.string.status_chip_theme_off));
        statusChipDeclutter.setText(getString(R.string.status_chip_declutter, declutterCount));
        statusChipQol.setText(getString(R.string.status_chip_qol, qolCount));

        int textColor = latestHeroOnContainerColor != 0
                ? latestHeroOnContainerColor
                : MaterialColors.getColor(
                        statusCard, com.google.android.material.R.attr.colorOnPrimaryContainer);
        styleHeroSummaryChip(statusChipAdblock, textColor, adBlockCount > 0);
        styleHeroSummaryChip(statusChipTheme, textColor, themeActive);
        styleHeroSummaryChip(statusChipDeclutter, textColor, declutterCount > 0);
        styleHeroSummaryChip(statusChipQol, textColor, qolCount > 0);
    }

    private void styleHeroSummaryChip(TextView chip, int onContainerColor, boolean active) {
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dpToPx(100));
        background.setColor(ColorUtils.setAlphaComponent(onContainerColor, active ? 46 : 20));
        int strokePx = Math.max(1, dpToPx(1));
        background.setStroke(
                strokePx,
                ColorUtils.setAlphaComponent(onContainerColor, active ? 92 : 38)
        );
        chip.setBackground(background);
        chip.setTextColor(ColorUtils.setAlphaComponent(onContainerColor, active ? 255 : 204));
    }

    private void resetAllDeclutterOptions() {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            refreshUi(null);
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit()
                    .putBoolean(ScarletConfig.PREF_HIDE_GAMES, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_CLIPS, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_BILLBOARD, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_NEW_AND_HOT, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_PROMO_ROWS, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_TOP_TEN_ROWS, false)
                    .apply();

            updatingUi = true;
            try {
                hideGamesSwitch.setChecked(false);
                hideClipsSwitch.setChecked(false);
                hideBillboardSwitch.setChecked(false);
                hideNewAndHotSwitch.setChecked(false);
                hidePromoRowsSwitch.setChecked(false);
                hideTopTenRowsSwitch.setChecked(false);
            } finally {
                updatingUi = false;
            }

            updateDeclutterHeaderSummary(canToggleFeatures);
            updateStatusFeatureSummaryChips();
            showSnackbar(getString(R.string.snackbar_declutter_reset));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
            refreshUi(current);
        }
    }

    private void setAllSwitches(
            boolean enabled,
            boolean blockVideoAds,
            boolean blockPauseAds,
            boolean enableCustomTheme,
            boolean hideGames,
            boolean hideClips,
            boolean hideBillboard,
            boolean hideNewAndHot,
            boolean hidePromoRows,
            boolean hideTopTenRows,
            boolean debugLogging,
            boolean observeCallbacks,
            boolean observePlaygraph
    ) {
        setSwitchAndRowState(blockVideoAdsRow, blockVideoAdsSwitch, enabled, blockVideoAds);
        setSwitchAndRowState(blockPauseAdsRow, blockPauseAdsSwitch, enabled, blockPauseAds);
        setSwitchAndRowState(customThemeRow, customThemeSwitch, enabled, enableCustomTheme);
        setSwitchAndRowState(hideGamesRow, hideGamesSwitch, enabled, hideGames);
        setSwitchAndRowState(hideClipsRow, hideClipsSwitch, enabled, hideClips);
        setSwitchAndRowState(hideBillboardRow, hideBillboardSwitch, enabled, hideBillboard);
        setSwitchAndRowState(hideNewAndHotRow, hideNewAndHotSwitch, enabled, hideNewAndHot);
        setSwitchAndRowState(hidePromoRowsRow, hidePromoRowsSwitch, enabled, hidePromoRows);
        setSwitchAndRowState(hideTopTenRowsRow, hideTopTenRowsSwitch, enabled, hideTopTenRows);
        setSwitchAndRowState(debugLoggingRow, debugLoggingSwitch, enabled, debugLogging);
        setSwitchAndRowState(callbackObserverRow, callbackObserverSwitch, enabled, observeCallbacks);
        setSwitchAndRowState(playgraphObserverRow, playgraphObserverSwitch, enabled, observePlaygraph);
    }

    private static void setSwitchAndRowState(
            View row,
            MaterialSwitch toggle,
            boolean enabled,
            boolean checked
    ) {
        toggle.setChecked(checked);
        toggle.setEnabled(enabled);
        setRowEnabledState(row, enabled);
    }

    private static void setRowEnabledState(View row, boolean enabled) {
        row.setEnabled(enabled);
        row.setClickable(enabled);
        row.setAlpha(enabled ? 1.0f : 0.62f);
    }

    private void showSnackbar(String message) {
        Snackbar snackbar = Snackbar.make(rootCoordinator, message, Snackbar.LENGTH_SHORT);
        if (bottomNavigation != null) {
            snackbar.setAnchorView(bottomNavigation);
        }
        snackbar.show();
    }

    // -------------------------------------------------------------------------
    // Phase 1-3 QoL Controls, .scarlet.json Backup/Restore & Mapping Updates
    // -------------------------------------------------------------------------

    private void setQolControls(
            boolean enabled,
            boolean autoSkipIntro,
            boolean autoSkipRecap,
            boolean autoContinueWatching,
            String postPlayMode,
            boolean rememberBrightness,
            boolean hideAdvisory,
            boolean hidePlayerThumbs,
            boolean subtitleOverride,
            float subtitleScale,
            int subtitleOffsetDp,
            boolean subtitleHighContrast,
            boolean disablePreviews,
            String defaultLaunchTab
    ) {
        setSwitchAndRowState(autoSkipIntroRow, autoSkipIntroSwitch, enabled, autoSkipIntro);
        setSwitchAndRowState(autoSkipRecapRow, autoSkipRecapSwitch, enabled, autoSkipRecap);
        setSwitchAndRowState(
                autoContinueWatchingRow, autoContinueWatchingSwitch, enabled, autoContinueWatching);
        setSwitchAndRowState(
                rememberBrightnessRow, rememberBrightnessSwitch, enabled, rememberBrightness);
        setSwitchAndRowState(
                hideContentAdvisoryRow, hideContentAdvisorySwitch, enabled, hideAdvisory);
        setSwitchAndRowState(
                hidePlayerThumbsRow, hidePlayerThumbsSwitch, enabled, hidePlayerThumbs);
        setSwitchAndRowState(
                subtitleOverrideRow, subtitleOverrideSwitch, enabled, subtitleOverride);
        setSwitchAndRowState(
                subtitleContrastRow, subtitleContrastSwitch, enabled, subtitleHighContrast);
        setSwitchAndRowState(disablePreviewsRow, disablePreviewsSwitch, enabled, disablePreviews);

        activePostPlayMode = NetflixQolEngine.normalizePostPlayMode(postPlayMode);
        postPlayModeValue.setText(labelForPostPlayMode(activePostPlayMode));
        setRowEnabledState(postPlayModeRow, enabled);

        activeDefaultLaunchTab = NetflixQolEngine.normalizeDefaultLaunchTab(defaultLaunchTab);
        defaultLaunchTabValue.setText(labelForLaunchTab(activeDefaultLaunchTab));
        setRowEnabledState(defaultLaunchTabRow, enabled);

        float clampedScale = NetflixQolEngine.clampSubtitleScale(subtitleScale);
        int scalePct = Math.round(clampedScale * 100.0f);
        scalePct = Math.max(75, Math.min(175, (scalePct / 5) * 5));
        subtitleScaleSlider.setValue(scalePct);
        subtitleScaleSlider.setEnabled(enabled);
        subtitleScaleLabel.setText(getString(R.string.subtitle_scale_label, scalePct));

        int clampedOffset = NetflixQolEngine.clampSubtitleOffsetDp(subtitleOffsetDp);
        clampedOffset = Math.max(0, Math.min(96, (clampedOffset / 4) * 4));
        subtitleOffsetSlider.setValue(clampedOffset);
        subtitleOffsetSlider.setEnabled(enabled);
        subtitleOffsetLabel.setText(getString(R.string.subtitle_offset_label, clampedOffset));

        subtitleControlsContainer.setVisibility(
                enabled && subtitleOverride ? View.VISIBLE : View.GONE);
    }

    private int countActiveQolFeatures() {
        int count = 0;
        if (autoSkipIntroSwitch.isChecked()) count++;
        if (autoSkipRecapSwitch.isChecked()) count++;
        if (autoContinueWatchingSwitch.isChecked()) count++;
        if (!ScarletConfig.POST_PLAY_DEFAULT.equals(activePostPlayMode)) count++;
        if (rememberBrightnessSwitch.isChecked()) count++;
        if (hideContentAdvisorySwitch.isChecked()) count++;
        if (hidePlayerThumbsSwitch.isChecked()) count++;
        if (subtitleOverrideSwitch.isChecked()) count++;
        if (disablePreviewsSwitch.isChecked()) count++;
        if (ScarletConfig.LAUNCH_TAB_SEARCH.equals(activeDefaultLaunchTab)
                || ScarletConfig.LAUNCH_TAB_MY_NETFLIX.equals(activeDefaultLaunchTab)) {
            count++;
        }
        return count;
    }

    private String labelForPostPlayMode(String mode) {
        if (ScarletConfig.POST_PLAY_AUTO_NEXT.equals(mode)) {
            return getString(R.string.post_play_mode_auto_next);
        }
        if (ScarletConfig.POST_PLAY_WATCH_CREDITS.equals(mode)) {
            return getString(R.string.post_play_mode_watch_credits);
        }
        return getString(R.string.post_play_mode_default);
    }

    private String labelForLaunchTab(String tab) {
        if (ScarletConfig.LAUNCH_TAB_HOME.equals(tab)) {
            return getString(R.string.launch_tab_home);
        }
        if (ScarletConfig.LAUNCH_TAB_SEARCH.equals(tab)) {
            return getString(R.string.launch_tab_search);
        }
        if (ScarletConfig.LAUNCH_TAB_MY_NETFLIX.equals(tab)) {
            return getString(R.string.launch_tab_my_netflix);
        }
        return getString(R.string.launch_tab_default);
    }

    private void showPostPlayModeDialog() {
        final String[] values = {
                ScarletConfig.POST_PLAY_DEFAULT,
                ScarletConfig.POST_PLAY_AUTO_NEXT,
                ScarletConfig.POST_PLAY_WATCH_CREDITS
        };
        final CharSequence[] labels = {
                getString(R.string.post_play_mode_default),
                getString(R.string.post_play_mode_auto_next),
                getString(R.string.post_play_mode_watch_credits)
        };
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(activePostPlayMode)) {
                selected = i;
                break;
            }
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.post_play_mode_dialog_title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    activePostPlayMode = values[which];
                    postPlayModeValue.setText(labels[which]);
                    saveStringPreference(ScarletConfig.PREF_POST_PLAY_MODE, activePostPlayMode);
                    updateStatusFeatureSummaryChips();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.color_picker_cancel, null)
                .show();
    }

    private void showDefaultLaunchTabDialog() {
        final String[] values = {
                ScarletConfig.LAUNCH_TAB_DEFAULT,
                ScarletConfig.LAUNCH_TAB_HOME,
                ScarletConfig.LAUNCH_TAB_SEARCH,
                ScarletConfig.LAUNCH_TAB_MY_NETFLIX
        };
        final CharSequence[] labels = {
                getString(R.string.launch_tab_default),
                getString(R.string.launch_tab_home),
                getString(R.string.launch_tab_search),
                getString(R.string.launch_tab_my_netflix)
        };
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(activeDefaultLaunchTab)) {
                selected = i;
                break;
            }
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.default_launch_tab_dialog_title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    activeDefaultLaunchTab = values[which];
                    defaultLaunchTabValue.setText(labels[which]);
                    saveStringPreference(
                            ScarletConfig.PREF_DEFAULT_LAUNCH_TAB, activeDefaultLaunchTab);
                    updateStatusFeatureSummaryChips();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.color_picker_cancel, null)
                .show();
    }

    private void saveStringPreference(String key, String value) {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit().putString(key, value).apply();
        } catch (Throwable error) {
            showSnackbar(getString(R.string.snackbar_pref_error, error.getClass().getSimpleName()));
        }
    }

    private void saveFloatPreference(String key, float value) {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit().putFloat(key, value).apply();
        } catch (Throwable error) {
            showSnackbar(getString(R.string.snackbar_pref_error, error.getClass().getSimpleName()));
        }
    }

    private void saveIntPreference(String key, int value) {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit().putInt(key, value).apply();
        } catch (Throwable error) {
            showSnackbar(getString(R.string.snackbar_pref_error, error.getClass().getSimpleName()));
        }
    }

    private void handleCreateBackupDocument(Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            XposedService current = ScarletApplication.getService();
            SharedPreferences remotePrefs = current != null
                    ? current.getRemotePreferences(ScarletConfig.REMOTE_PREFS_GROUP)
                    : null;
            List<CustomThemeStore.SavedTheme> themes = customThemeStore.listAll();
            ScarletBackup.Snapshot snapshot = ScarletBackup.captureFrom(remotePrefs, themes);
            String json = snapshot.toJson();
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("Could not open destination file");
                }
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            showSnackbar(getString(R.string.backup_exported_snackbar, themes.size()));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.backup_error_snackbar,
                    error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName()
            ));
        }
    }

    private void handleImportBackupDocument(Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            String raw = readUtf8UriBounded(uri, MAX_MAPPING_FILE_BYTES);
            ScarletBackup.ParseResult parsed = ScarletBackup.parseJson(raw);
            if (!parsed.isValid()) {
                showSnackbar(getString(R.string.backup_error_snackbar, parsed.error));
                return;
            }
            XposedService current = ScarletApplication.getService();
            SharedPreferences remotePrefs = current != null
                    ? current.getRemotePreferences(ScarletConfig.REMOTE_PREFS_GROUP)
                    : null;
            ScarletBackup.applyTo(parsed.snapshot, remotePrefs, this);
            refreshUi(current);
            showSnackbar(getString(
                    R.string.backup_imported_snackbar, parsed.snapshot.savedThemes.size()));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.backup_error_snackbar,
                    error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName()
            ));
        }
    }

    private String readUtf8UriBounded(Uri uri, int maxBytes) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) {
                throw new IOException("Could not open document");
            }
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("File exceeds size limit");
                }
                out.write(buf, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void checkRemoteMappingUpdates() {
        checkMappingUpdatesButton.setEnabled(false);
        showSnackbar(getString(R.string.mapping_checking_updates_snackbar));
        final String installedSha = installedNetflixInfo.classes4Sha256;
        final String customJson = lastCustomMappingJson;
        backgroundExecutor.execute(() -> {
            MappingUpdateChecker.CheckResult result =
                    MappingUpdateChecker.checkNow(installedSha, customJson);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                checkMappingUpdatesButton.setEnabled(true);
                switch (result.status) {
                    case UPDATE_AVAILABLE:
                        NetflixMappingProfile profile = result.downloadedProfile;
                        new MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.mapping_update_dialog_title)
                                .setMessage(getString(
                                        R.string.mapping_update_dialog_message,
                                        profile.versionName,
                                        profile.versionCode,
                                        profile.symbolCount(),
                                        profile.colorCount()
                                ))
                                .setPositiveButton(R.string.mapping_update_install_action, (d, w) ->
                                        saveValidatedMappingProfile(profile))
                                .setNegativeButton(R.string.color_picker_cancel, null)
                                .show();
                        break;
                    case ALREADY_UP_TO_DATE:
                        showSnackbar(getString(
                                R.string.mapping_update_up_to_date_snackbar,
                                result.latestRemoteVersion));
                        break;
                    case NO_MATCH_FOR_INSTALLED_BUILD:
                        showSnackbar(getString(
                                R.string.mapping_update_no_match_snackbar,
                                result.latestRemoteVersion));
                        break;
                    case ERROR:
                    default:
                        showSnackbar(getString(
                                R.string.mapping_update_error_snackbar,
                                result.error != null ? result.error : "Unknown error"));
                        break;
                }
            });
        });
    }

    // -------------------------------------------------------------------------
    // WaEnhancer-style Tabbed Navigation, Quick Presets, Reset All & Search
    // -------------------------------------------------------------------------

    private void switchToTab(int tabId, boolean animate) {
        selectedTabId = tabId;
        NestedScrollView targetPage = pageForTabId(tabId);
        NestedScrollView[] allPages = new NestedScrollView[]{
                pageHome, pageAdblock, pagePlayback, pageDeclutter, pageThemes
        };
        for (NestedScrollView page : allPages) {
            if (page == targetPage) {
                page.setVisibility(View.VISIBLE);
                if (animate) {
                    page.setAlpha(0.0f);
                    page.animate().alpha(1.0f).setDuration(140L).start();
                } else {
                    page.setAlpha(1.0f);
                }
            } else {
                page.setVisibility(View.GONE);
            }
        }
        mainToolbar.setTitle(titleForTabId(tabId));
    }

    private NestedScrollView pageForTabId(int tabId) {
        if (tabId == R.id.nav_adblock) {
            return pageAdblock;
        }
        if (tabId == R.id.nav_playback) {
            return pagePlayback;
        }
        if (tabId == R.id.nav_declutter) {
            return pageDeclutter;
        }
        if (tabId == R.id.nav_themes) {
            return pageThemes;
        }
        return pageHome;
    }

    private String titleForTabId(int tabId) {
        if (tabId == R.id.nav_adblock) {
            return getString(R.string.nav_tab_adblock);
        }
        if (tabId == R.id.nav_playback) {
            return getString(R.string.nav_tab_playback);
        }
        if (tabId == R.id.nav_declutter) {
            return getString(R.string.nav_tab_declutter);
        }
        if (tabId == R.id.nav_themes) {
            return getString(R.string.nav_tab_themes);
        }
        return getString(R.string.app_name);
    }

    private void populateThemeQuickPresets(ScarletTheme activeTheme, boolean canApply) {
        if (themesQuickPresetsGroup == null) {
            return;
        }
        ScarletTheme.Preset matchedPreset = ScarletTheme.matchPreset(activeTheme);
        themesQuickPresetsGroup.removeAllViews();
        int outlineColor = MaterialColors.getColor(
                themesQuickPresetsGroup, com.google.android.material.R.attr.colorOutlineVariant);
        int dotSizePx = dpToPx(14);
        int strokePx = Math.max(1, dpToPx(1));

        for (ScarletTheme.Preset preset : ScarletTheme.presets()) {
            Chip chip = new Chip(this);
            chip.setText(preset.name);
            chip.setCheckable(true);
            chip.setChecked(matchedPreset != null && matchedPreset.id.equals(preset.id));
            chip.setEnabled(canApply);
            chip.setAlpha(canApply ? 1.0f : 0.62f);

            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setSize(dotSizePx, dotSizePx);
            dot.setColor(0xFF000000 | (preset.theme.colors.accent & 0x00FFFFFF));
            dot.setStroke(strokePx, outlineColor);
            chip.setChipIcon(dot);
            chip.setChipIconVisible(true);
            chip.setChipIconSize(dotSizePx);
            chip.setChipIconTint(null);

            chip.setOnClickListener(view -> applyQuickThemePreset(preset));
            themesQuickPresetsGroup.addView(chip);
        }
    }

    private void applyQuickThemePreset(ScarletTheme.Preset preset) {
        XposedService current = ScarletApplication.getService();
        if (current == null || !canToggleFeatures) {
            showSnackbar(getString(R.string.theme_apply_requires_lsposed));
            return;
        }
        try {
            String css = ScarletThemeCss.format(preset.theme);
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit()
                    .putString(ScarletConfig.PREF_CUSTOM_THEME_CSS, css)
                    .putBoolean(ScarletConfig.PREF_ENABLE_CUSTOM_THEME, true)
                    .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false)
                    .apply();
            refreshUi(current);
            showSnackbar(getString(R.string.themes_quick_preset_applied_snackbar, preset.name));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        }
    }

    private void confirmResetAllSettings() {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.reset_all_dialog_title)
                .setMessage(R.string.reset_all_dialog_message)
                .setPositiveButton(R.string.reset_all_confirm, (dialog, which) ->
                        performResetAllSettings())
                .setNegativeButton(R.string.color_picker_cancel, null)
                .show();
    }

    private void performResetAllSettings() {
        XposedService current = ScarletApplication.getService();
        if (current == null) {
            showSnackbar(getString(R.string.snackbar_service_unavailable));
            return;
        }
        try {
            SharedPreferences prefs = current.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit()
                    .putBoolean(ScarletConfig.PREF_BLOCK_VIDEO_ADS, false)
                    .putBoolean(ScarletConfig.PREF_BLOCK_PAUSE_ADS, false)
                    .putBoolean(ScarletConfig.PREF_ENABLE_CUSTOM_THEME, false)
                    .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_GAMES, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_CLIPS, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_BILLBOARD, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_NEW_AND_HOT, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_PROMO_ROWS, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_TOP_TEN_ROWS, false)
                    .putBoolean(ScarletConfig.PREF_AUTO_SKIP_INTRO, false)
                    .putBoolean(ScarletConfig.PREF_AUTO_SKIP_RECAP, false)
                    .putBoolean(ScarletConfig.PREF_AUTO_CONTINUE_WATCHING, false)
                    .putString(ScarletConfig.PREF_POST_PLAY_MODE, ScarletConfig.POST_PLAY_DEFAULT)
                    .putBoolean(ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_CONTENT_ADVISORY, false)
                    .putBoolean(ScarletConfig.PREF_HIDE_PLAYER_THUMBS, false)
                    .putBoolean(ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED, false)
                    .putFloat(ScarletConfig.PREF_SUBTITLE_SCALE,
                            NetflixQolEngine.DEFAULT_SUBTITLE_SCALE)
                    .putInt(ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP,
                            NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP)
                    .putBoolean(ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST, false)
                    .putBoolean(ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS, false)
                    .putString(ScarletConfig.PREF_DEFAULT_LAUNCH_TAB,
                            ScarletConfig.LAUNCH_TAB_DEFAULT)
                    .putBoolean(ScarletConfig.PREF_DEBUG_LOGGING, false)
                    .putBoolean(ScarletConfig.PREF_OBSERVE_AD_BREAK_CALLBACKS, false)
                    .putBoolean(ScarletConfig.PREF_OBSERVE_AD_PLAYGRAPH, false)
                    .apply();
            refreshUi(current);
            showSnackbar(getString(R.string.reset_all_done_snackbar));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        }
    }

    private static final class SearchEntry {
        final String title;
        final String category;
        final String keywords;
        final int tabId;
        final int targetViewId;

        SearchEntry(String title, String category, String keywords, int tabId, int targetViewId) {
            this.title = title;
            this.category = category;
            this.keywords = keywords.toLowerCase(Locale.ROOT);
            this.tabId = tabId;
            this.targetViewId = targetViewId;
        }

        boolean matches(String normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                return true;
            }
            return title.toLowerCase(Locale.ROOT).contains(normalizedQuery)
                    || category.toLowerCase(Locale.ROOT).contains(normalizedQuery)
                    || keywords.contains(normalizedQuery);
        }

        @Override
        public String toString() {
            return title + "  •  " + category;
        }
    }

    private List<SearchEntry> buildSearchEntries() {
        List<SearchEntry> entries = new ArrayList<>();
        String home = getString(R.string.nav_tab_home);
        String adblock = getString(R.string.nav_tab_adblock);
        String playback = getString(R.string.nav_tab_playback);
        String declutter = getString(R.string.nav_tab_declutter);
        String themes = getString(R.string.nav_tab_themes);

        // AdBlock
        entries.add(new SearchEntry(
                getString(R.string.toggle_video_ads_title), adblock,
                "ads vod preroll midroll postroll block", R.id.nav_adblock, R.id.row_block_video_ads));
        entries.add(new SearchEntry(
                getString(R.string.toggle_pause_ads_title), adblock,
                "pause ads overlay display block", R.id.nav_adblock, R.id.row_block_pause_ads));

        // Playback Automation & Comfort
        entries.add(new SearchEntry(
                getString(R.string.toggle_auto_skip_intro_title), playback,
                "skip intro opening automation", R.id.nav_playback, R.id.row_auto_skip_intro));
        entries.add(new SearchEntry(
                getString(R.string.toggle_auto_skip_recap_title), playback,
                "skip recap previously automation", R.id.nav_playback, R.id.row_auto_skip_recap));
        entries.add(new SearchEntry(
                getString(R.string.toggle_auto_continue_title), playback,
                "still watching idle continue prompt", R.id.nav_playback, R.id.row_auto_continue_watching));
        entries.add(new SearchEntry(
                getString(R.string.post_play_mode_title), playback,
                "post play next episode credits countdown", R.id.nav_playback, R.id.row_post_play_mode));
        entries.add(new SearchEntry(
                getString(R.string.toggle_remember_brightness_title), playback,
                "brightness slider screen remember", R.id.nav_playback, R.id.row_remember_brightness));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_advisory_title), playback,
                "maturity rating content advisory banner", R.id.nav_playback, R.id.row_hide_content_advisory));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_player_thumbs_title), playback,
                "thumbs rating like dislike episode title line break player", R.id.nav_playback, R.id.row_hide_player_thumbs));
        entries.add(new SearchEntry(
                getString(R.string.toggle_subtitle_override_title), playback,
                "subtitle caption font scale offset contrast", R.id.nav_playback, R.id.row_subtitle_override));

        // Declutter & Browsing
        entries.add(new SearchEntry(
                getString(R.string.toggle_disable_previews_title), declutter,
                "autoplay trailer preview mute browse", R.id.nav_declutter, R.id.row_disable_previews));
        entries.add(new SearchEntry(
                getString(R.string.default_launch_tab_title), declutter,
                "startup default tab search my netflix", R.id.nav_declutter, R.id.row_default_launch_tab));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_games_title), declutter,
                "hide games tab shelf rows", R.id.nav_declutter, R.id.row_hide_games));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_clips_title), declutter,
                "hide clips moments fast laughs", R.id.nav_declutter, R.id.row_hide_clips));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_billboard_title), declutter,
                "hide billboard hero banner", R.id.nav_declutter, R.id.row_hide_billboard));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_new_hot_title), declutter,
                "hide new hot coming soon tab", R.id.nav_declutter, R.id.row_hide_new_hot));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_promo_rows_title), declutter,
                "hide promo tudum upsell banner rows", R.id.nav_declutter, R.id.row_hide_promo_rows));
        entries.add(new SearchEntry(
                getString(R.string.toggle_hide_top_ten_title), declutter,
                "hide top 10 ranked carousel", R.id.nav_declutter, R.id.row_hide_top_ten));

        // Themes
        entries.add(new SearchEntry(
                getString(R.string.toggle_custom_theme_title), themes,
                "theme colors css catppuccin mocha amoled studio", R.id.nav_themes, R.id.row_enable_custom_theme));
        entries.add(new SearchEntry(
                getString(R.string.themes_quick_presets_title), themes,
                "presets catppuccin mocha latte nord dracula amoled", R.id.nav_themes, R.id.themes_quick_presets_group));

        // Home: Mapping & Backup
        entries.add(new SearchEntry(
                getString(R.string.mapping_action_check_updates), home,
                "mapping update check github compatibility", R.id.nav_home, R.id.btn_check_mapping_updates));
        entries.add(new SearchEntry(
                getString(R.string.backup_section_title), home,
                "backup export import restore json reset", R.id.nav_home, R.id.btn_export_backup));
        entries.add(new SearchEntry(
                getString(R.string.backup_action_reset_all), home,
                "reset all defaults restore", R.id.nav_home, R.id.btn_reset_all_settings));

        if (isDebugSettingsUnlocked()) {
            entries.add(new SearchEntry(
                    getString(R.string.toggle_debug_logging_title), home,
                    "debug logcat diagnostics", R.id.nav_home, R.id.row_debug_logging));
        }
        return entries;
    }

    private void showFeatureSearchDialog() {
        List<SearchEntry> allEntries = buildSearchEntries();
        List<SearchEntry> filtered = new ArrayList<>(allEntries);

        int padH = dpToPx(20);
        int padTop = dpToPx(12);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(padH, padTop, padH, dpToPx(8));

        TextInputLayout inputLayout = new TextInputLayout(this);
        inputLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        inputLayout.setHint(getString(R.string.search_dialog_hint));
        TextInputEditText searchEdit = new TextInputEditText(inputLayout.getContext());
        searchEdit.setSingleLine(true);
        searchEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        inputLayout.addView(searchEdit);
        container.addView(inputLayout, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        ListView listView = new ListView(this);
        ArrayAdapter<SearchEntry> adapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_list_item_1,
                filtered
        );
        listView.setAdapter(adapter);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpToPx(320)
        );
        listParams.topMargin = dpToPx(10);
        container.addView(listView, listParams);

        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String query = s != null ? s.toString().trim().toLowerCase(Locale.ROOT) : "";
                filtered.clear();
                for (SearchEntry entry : allEntries) {
                    if (entry.matches(query)) {
                        filtered.add(entry);
                    }
                }
                adapter.notifyDataSetChanged();
            }
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.search_dialog_title)
                .setView(container)
                .setNegativeButton(R.string.color_picker_cancel, null)
                .create();

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < filtered.size()) {
                SearchEntry entry = filtered.get(position);
                dialog.dismiss();
                jumpToSearchEntry(entry);
            }
        });

        dialog.show();
    }

    private void jumpToSearchEntry(SearchEntry entry) {
        bottomNavigation.setSelectedItemId(entry.tabId);
        NestedScrollView scroll = pageForTabId(entry.tabId);
        View target = findViewById(entry.targetViewId);
        if (scroll == null || target == null) {
            return;
        }
        scroll.post(() -> {
            int offsetY = computeOffsetTopInsideScroll(scroll, target);
            scroll.smoothScrollTo(0, Math.max(0, offsetY - dpToPx(16)));
            target.animate().alpha(0.45f).setDuration(140L).withEndAction(
                    () -> target.animate().alpha(target.isEnabled() ? 1.0f : 0.62f).setDuration(220L).start()
            ).start();
        });
    }

    private static int computeOffsetTopInsideScroll(NestedScrollView scroll, View target) {
        int y = 0;
        View current = target;
        while (current != null && current != scroll) {
            y += current.getTop();
            if (current.getParent() instanceof View) {
                current = (View) current.getParent();
            } else {
                break;
            }
        }
        return y;
    }
}
