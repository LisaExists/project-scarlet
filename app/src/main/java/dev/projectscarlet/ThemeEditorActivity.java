package dev.projectscarlet;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.divider.MaterialDivider;
import com.google.android.material.slider.Slider;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import dev.projectscarlet.theme.CustomThemeStore;
import dev.projectscarlet.theme.ScarletTheme;
import dev.projectscarlet.theme.ScarletThemeCss;
import io.github.libxposed.service.XposedService;

public final class ThemeEditorActivity extends AppCompatActivity
        implements ScarletApplication.ServiceStateListener {

    private static final int MIN_SUPPORTED_XPOSED_API = 102;
    private static final int LARGE_SCREEN_MIN_SW_DP = 600;
    public static final String EXTRA_INITIAL_CSS = "dev.projectscarlet.extra.INITIAL_CSS";

    private static final class TokenDescriptor {
        final String cssVar;
        final int labelRes;

        TokenDescriptor(String cssVar, int labelRes) {
            this.cssVar = cssVar;
            this.labelRes = labelRes;
        }
    }

    private static final class TokenGroup {
        final int headerRes;
        final TokenDescriptor[] tokens;

        TokenGroup(int headerRes, TokenDescriptor[] tokens) {
            this.headerRes = headerRes;
            this.tokens = tokens;
        }
    }

    private static final class TokenRowHolder {
        final TokenDescriptor descriptor;
        final View swatchView;
        final TextView hexText;
        final ImageButton resetButton;

        TokenRowHolder(TokenDescriptor descriptor, View swatchView, TextView hexText, ImageButton resetButton) {
            this.descriptor = descriptor;
            this.swatchView = swatchView;
            this.hexText = hexText;
            this.resetButton = resetButton;
        }
    }

    private static final TokenGroup[] COLOR_GROUPS = new TokenGroup[]{
            new TokenGroup(R.string.colour_group_brand_player, new TokenDescriptor[]{
                    new TokenDescriptor(ScarletThemeCss.TOKEN_ACCENT, R.string.token_accent),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_ACCENT_PRESSED, R.string.token_accent_pressed),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_ON_ACCENT, R.string.token_on_accent),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_SCRUBBER, R.string.token_scrubber),
            }),
            new TokenGroup(R.string.colour_group_surfaces_borders, new TokenDescriptor[]{
                    new TokenDescriptor(ScarletThemeCss.TOKEN_BACKGROUND, R.string.token_background),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_SURFACE_LOW, R.string.token_surface_low),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_SURFACE, R.string.token_surface),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_SURFACE_HIGH, R.string.token_surface_high),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_NAV_BAR, R.string.token_nav_bar),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_BORDER, R.string.token_border),
            }),
            new TokenGroup(R.string.colour_group_typography_icons, new TokenDescriptor[]{
                    new TokenDescriptor(ScarletThemeCss.TOKEN_TEXT_PRIMARY, R.string.token_text_primary),
                    new TokenDescriptor(ScarletThemeCss.TOKEN_TEXT_SECONDARY, R.string.token_text_secondary),
            }),
    };

    private View rootCoordinator;
    private View previewActiveBanner;
    private View livePreviewStatusBadge;
    private MaterialButton heroLaunchPreviewButton;
    private ThemeTokenSpecimenView tokenSpecimen;
    private ChipGroup presetChipGroup;
    private View savedThemesEmptyHint;
    private View savedThemesScroll;
    private ChipGroup savedThemesChipGroup;

    private View visualEditorContainer;
    private View appearanceEditorContainer;
    private View cssEditorContainer;
    private LinearLayout tokenRowsContainer;

    // Appearance controls
    private Slider sliderCornerRadius;
    private Slider sliderBorderWidth;
    private Slider sliderSurfaceOpacity;
    private Slider sliderSpacingScale;
    private Slider sliderFontScale;
    private Slider sliderFontWeightOffset;
    private Slider sliderLetterSpacing;

    private TextView valueCornerRadius;
    private TextView valueBorderWidth;
    private TextView valueSurfaceOpacity;
    private TextView valueSpacingScale;
    private TextView valueFontFamily;
    private TextView valueFontScale;
    private TextView valueFontWeightOffset;
    private TextView valueLetterSpacing;

    private ImageButton btnResetCornerRadius;
    private ImageButton btnResetBorderWidth;
    private ImageButton btnResetSurfaceOpacity;
    private ImageButton btnResetSpacingScale;
    private ImageButton btnResetFontFamily;
    private ImageButton btnResetFontScale;
    private ImageButton btnResetFontWeight;
    private ImageButton btnResetLetterSpacing;

    private ChipGroup spacingDensityChips;
    private ChipGroup fontFamilyChips;

    // CSS controls
    private TextInputLayout cssInputLayout;
    private TextInputEditText cssEditText;
    private TextView cssStatusText;

    // Bottom bar controls
    private TextView offlineHintText;
    private MaterialButton previewInNetflixButton;
    private MaterialButton applyButton;

    private CustomThemeStore customThemeStore;
    private final List<TokenRowHolder> tokenRows = new ArrayList<>();
    private final List<Chip> presetChips = new ArrayList<>();

    private String basePresetId = "scarlet";
    private String activeSavedThemeId;
    private ScarletTheme currentTheme = ScarletTheme.defaultTheme();
    private boolean lastCssValid = true;
    private boolean previewActive;
    private String activePreviewToken = "";
    private Intent pendingPreviewActionIntent;

    private boolean updatingCssField;
    private boolean updatingPresetChips;
    private boolean updatingAppearanceControls;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_theme_editor);

        customThemeStore = new CustomThemeStore(this);

        rootCoordinator = findViewById(R.id.theme_editor_coordinator);
        MaterialToolbar toolbar = findViewById(R.id.theme_toolbar);
        View contentContainer = findViewById(R.id.theme_content_container);
        View bottomActionBar = findViewById(R.id.bottom_action_bar);

        applyEdgeToEdgeInsets(toolbar, contentContainer, bottomActionBar);
        toolbar.setNavigationOnClickListener(view -> finish());

        previewActiveBanner = findViewById(R.id.studio_preview_active_banner);
        MaterialButton discardPreviewButton = findViewById(R.id.btn_studio_discard_preview);
        discardPreviewButton.setOnClickListener(view -> discardLivePreview(true, true));

        livePreviewStatusBadge = findViewById(R.id.live_preview_status_badge);
        heroLaunchPreviewButton = findViewById(R.id.btn_hero_launch_preview);
        heroLaunchPreviewButton.setOnClickListener(view -> startLivePreviewInNetflix());
        tokenSpecimen = findViewById(R.id.theme_token_specimen);

        presetChipGroup = findViewById(R.id.preset_chip_group);
        savedThemesEmptyHint = findViewById(R.id.saved_themes_empty_hint);
        savedThemesScroll = findViewById(R.id.saved_themes_scroll);
        savedThemesChipGroup = findViewById(R.id.saved_themes_chip_group);

        MaterialButton saveCustomButton = findViewById(R.id.btn_save_custom_theme);
        saveCustomButton.setOnClickListener(view -> openSaveCustomThemeDialog());

        MaterialButtonToggleGroup editorModeToggle = findViewById(R.id.editor_mode_toggle);
        visualEditorContainer = findViewById(R.id.visual_editor_container);
        appearanceEditorContainer = findViewById(R.id.appearance_editor_container);
        cssEditorContainer = findViewById(R.id.css_editor_container);
        tokenRowsContainer = findViewById(R.id.token_rows_container);

        cssInputLayout = findViewById(R.id.css_input_layout);
        cssEditText = findViewById(R.id.css_edit_text);
        cssStatusText = findViewById(R.id.css_status_text);
        offlineHintText = findViewById(R.id.offline_hint_text);
        previewInNetflixButton = findViewById(R.id.btn_preview_in_netflix);
        applyButton = findViewById(R.id.btn_apply_theme);

        bindAppearanceControls();
        buildPresetChips();
        buildVisualTokenRows();
        refreshSavedThemesStrip();

        editorModeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                return;
            }
            visualEditorContainer.setVisibility(checkedId == R.id.btn_mode_colours ? View.VISIBLE : View.GONE);
            appearanceEditorContainer.setVisibility(checkedId == R.id.btn_mode_appearance ? View.VISIBLE : View.GONE);
            cssEditorContainer.setVisibility(checkedId == R.id.btn_mode_css ? View.VISIBLE : View.GONE);
        });

        cssEditText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // No-op
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // No-op
            }

            @Override
            public void afterTextChanged(Editable editable) {
                if (updatingCssField) {
                    return;
                }
                handleCssTextChanged(editable != null ? editable.toString() : "");
            }
        });

        MaterialButton formatCssButton = findViewById(R.id.btn_format_css);
        MaterialButton copyCssButton = findViewById(R.id.btn_copy_css);
        MaterialButton resetButton = findViewById(R.id.btn_reset_theme);

        formatCssButton.setOnClickListener(view -> {
            String formatted = ScarletThemeCss.format(currentTheme);
            setCssFieldText(formatted);
            handleCssTextChanged(formatted);
            showSnackbar(getString(R.string.theme_css_formatted_snackbar));
        });

        copyCssButton.setOnClickListener(view -> copyCurrentCss());

        resetButton.setOnClickListener(view -> {
            ScarletTheme.Preset base = resolveBasePreset();
            activeSavedThemeId = null;
            applyThemeToEditor(base.theme, true, true);
            refreshSavedThemesStrip();
            showSnackbar(getString(R.string.theme_reset_snackbar, base.name));
        });

        previewInNetflixButton.setOnClickListener(view -> startLivePreviewInNetflix());
        applyButton.setOnClickListener(view -> saveAndApplyTheme());

        loadInitialTheme();
        refreshServiceState(ScarletApplication.getService());
        handlePreviewActionIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handlePreviewActionIntent(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        ScarletApplication.addServiceStateListener(this);
        drainPendingPreviewActionIntent();
    }

    @Override
    protected void onResume() {
        super.onResume();
        drainPendingPreviewActionIntent();
    }

    private void drainPendingPreviewActionIntent() {
        XposedService current = ScarletApplication.getService();
        if (pendingPreviewActionIntent != null && isServiceReadyForNetflix(current)) {
            Intent pending = pendingPreviewActionIntent;
            pendingPreviewActionIntent = null;
            handlePreviewActionIntent(pending);
        }
    }

    @Override
    protected void onStop() {
        ScarletApplication.removeServiceStateListener(this);
        super.onStop();
    }

    @Override
    public void onServiceStateChanged(XposedService current) {
        runOnUiThread(() -> {
            refreshServiceState(current);
            if (pendingPreviewActionIntent != null && isServiceReadyForNetflix(current)) {
                Intent pending = pendingPreviewActionIntent;
                pendingPreviewActionIntent = null;
                handlePreviewActionIntent(pending);
            }
        });
    }

    private void applyEdgeToEdgeInsets(View toolbar, View content, View bottomBar) {
        final int toolbarTop = toolbar.getPaddingTop();
        final int toolbarLeft = toolbar.getPaddingLeft();
        final int toolbarRight = toolbar.getPaddingRight();

        final int contentLeft = content.getPaddingLeft();
        final int contentRight = content.getPaddingRight();

        final int bottomLeft = bottomBar.getPaddingLeft();
        final int bottomRight = bottomBar.getPaddingRight();
        final int bottomPad = bottomBar.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(rootCoordinator, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());

            toolbar.setPadding(
                    toolbarLeft + bars.left,
                    toolbarTop + bars.top,
                    toolbarRight + bars.right,
                    toolbar.getPaddingBottom()
            );
            content.setPadding(
                    contentLeft + bars.left,
                    content.getPaddingTop(),
                    contentRight + bars.right,
                    content.getPaddingBottom()
            );
            bottomBar.setPadding(
                    bottomLeft + bars.left,
                    bottomBar.getPaddingTop(),
                    bottomRight + bars.right,
                    bottomPad + Math.max(bars.bottom, ime.bottom)
            );
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(rootCoordinator);
    }

    // -------------------------------------------------------------------------
    // Initial Theme Loading & Authenticated Live Preview Intent Handling
    // -------------------------------------------------------------------------

    private void loadInitialTheme() {
        String initialCss = null;
        XposedService service = ScarletApplication.getService();
        if (service != null) {
            try {
                SharedPreferences prefs = service.getRemotePreferences(
                        ScarletConfig.REMOTE_PREFS_GROUP);
                previewActive = prefs.getBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false);
                activePreviewToken = prefs.getString(ScarletConfig.PREF_PREVIEW_TOKEN, "");
                if (previewActive) {
                    initialCss = prefs.getString(ScarletConfig.PREF_PREVIEW_THEME_CSS, "");
                }
                if (initialCss == null || initialCss.trim().isEmpty()) {
                    initialCss = prefs.getString(ScarletConfig.PREF_CUSTOM_THEME_CSS, "");
                }
            } catch (Throwable ignored) {
                initialCss = null;
            }
        }
        if ((initialCss == null || initialCss.trim().isEmpty()) && getIntent() != null) {
            initialCss = getIntent().getStringExtra(EXTRA_INITIAL_CSS);
        }

        if (initialCss != null && !initialCss.trim().isEmpty()) {
            ScarletThemeCss.ParseResult parsed = ScarletThemeCss.parse(initialCss);
            currentTheme = parsed.theme;
            lastCssValid = parsed.isValid();
            ScarletTheme.Preset matched = ScarletTheme.matchPreset(currentTheme);
            if (matched != null) {
                basePresetId = matched.id;
            }
            tokenSpecimen.setTheme(currentTheme);
            refreshVisualTokenRows();
            refreshAppearanceControls();
            syncPresetSelection();
            setCssFieldText(initialCss);
            updateCssStatus(parsed);
        } else {
            applyThemeToEditor(ScarletTheme.defaultTheme(), true, false);
        }
        updatePreviewBannerVisibility();
    }

    private static boolean isPreviewAction(String action) {
        return ScarletConfig.ACTION_PREVIEW_APPLY.equals(action)
                || ScarletConfig.ACTION_PREVIEW_DISCARD.equals(action)
                || ScarletConfig.ACTION_PREVIEW_EDIT.equals(action);
    }

    private void clearConsumedPreviewIntent(Intent intent) {
        if (intent != null) {
            intent.setAction(null);
            intent.removeExtra(ScarletConfig.EXTRA_PREVIEW_ACTION);
        }
        setIntent(new Intent());
    }

    private void handlePreviewActionIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!isPreviewAction(action)) {
            action = intent.getStringExtra(ScarletConfig.EXTRA_PREVIEW_ACTION);
        }
        if (!isPreviewAction(action)) {
            return;
        }

        XposedService service = ScarletApplication.getService();
        if (service == null) {
            pendingPreviewActionIntent = new Intent(intent);
            return;
        }
        if (!isServiceReadyForNetflix(service)) {
            showSnackbar(getString(R.string.theme_apply_requires_lsposed));
            clearConsumedPreviewIntent(intent);
            return;
        }

        try {
            SharedPreferences prefs = service.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            String storedToken = prefs.getString(ScarletConfig.PREF_PREVIEW_TOKEN, "");
            String providedToken = intent.getStringExtra(ScarletConfig.EXTRA_PREVIEW_TOKEN);
            if (storedToken == null || storedToken.isEmpty() || !storedToken.equals(providedToken)) {
                showSnackbar(getString(R.string.theme_preview_invalid_token_snackbar));
                return;
            }

            String returnedDraftCss = intent.getStringExtra(ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS);

            if (ScarletConfig.ACTION_PREVIEW_APPLY.equals(action)) {
                ScarletTheme resolvedTheme = resolvePreviewDraftTheme(returnedDraftCss, prefs);
                String formatted = ScarletThemeCss.format(resolvedTheme);
                prefs.edit()
                        .putString(ScarletConfig.PREF_CUSTOM_THEME_CSS, formatted)
                        .putBoolean(ScarletConfig.PREF_ENABLE_CUSTOM_THEME, true)
                        .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false)
                        .putString(ScarletConfig.PREF_PREVIEW_TOKEN, "")
                        .putString(ScarletConfig.PREF_PREVIEW_THEME_CSS, "")
                        .commit();
                previewActive = false;
                activePreviewToken = "";
                activeSavedThemeId = null;
                syncBasePresetFromTheme(resolvedTheme);
                updatePreviewBannerVisibility();
                applyThemeToEditor(resolvedTheme, true, false);
                refreshSavedThemesStrip();
                showSnackbar(getString(R.string.theme_applied_snackbar));
            } else if (ScarletConfig.ACTION_PREVIEW_DISCARD.equals(action)) {
                discardLivePreview(true, true);
            } else if (ScarletConfig.ACTION_PREVIEW_EDIT.equals(action)) {
                previewActive = prefs.getBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, true);
                activePreviewToken = storedToken;
                ScarletTheme resolvedTheme = resolvePreviewDraftTheme(returnedDraftCss, prefs);
                if (returnedDraftCss != null && !returnedDraftCss.trim().isEmpty() && previewActive) {
                    prefs.edit()
                            .putString(
                                    ScarletConfig.PREF_PREVIEW_THEME_CSS,
                                    ScarletThemeCss.format(resolvedTheme)
                            )
                            .putLong(ScarletConfig.PREF_PREVIEW_NONCE, System.currentTimeMillis())
                            .apply();
                }
                activeSavedThemeId = null;
                syncBasePresetFromTheme(resolvedTheme);
                applyThemeToEditor(resolvedTheme, true, false);
                refreshSavedThemesStrip();
                updatePreviewBannerVisibility();
                showSnackbar(getString(R.string.theme_preview_edit_snackbar));
            }
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        } finally {
            // Prevent duplicate execution if activity is recreated
            clearConsumedPreviewIntent(intent);
        }
    }

    private void startLivePreviewInNetflix() {
        if (!lastCssValid) {
            showSnackbar(getString(R.string.theme_css_fix_errors_snackbar));
            return;
        }
        XposedService service = ScarletApplication.getService();
        if (!isServiceReadyForNetflix(service)) {
            showSnackbar(getString(R.string.theme_apply_requires_lsposed));
            return;
        }
        Intent launchIntent = getPackageManager()
                .getLaunchIntentForPackage(ScarletConfig.TARGET_PACKAGE);
        if (launchIntent == null) {
            showSnackbar(getString(R.string.theme_preview_netflix_missing_snackbar));
            return;
        }

        try {
            String token = UUID.randomUUID().toString();
            String formattedCss = ScarletThemeCss.format(currentTheme);
            SharedPreferences prefs = service.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            prefs.edit()
                    .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, true)
                    .putString(ScarletConfig.PREF_PREVIEW_THEME_CSS, formattedCss)
                    .putLong(ScarletConfig.PREF_PREVIEW_NONCE, System.currentTimeMillis())
                    .putString(ScarletConfig.PREF_PREVIEW_TOKEN, token)
                    .apply();

            previewActive = true;
            activePreviewToken = token;
            updatePreviewBannerVisibility();

            // Adaptive split-screen ONLY when already in multi-window or large-screen tablet/foldable
            boolean largeScreen = getResources().getConfiguration().smallestScreenWidthDp
                    >= LARGE_SCREEN_MIN_SW_DP;
            if (isInMultiWindowMode() || largeScreen) {
                launchIntent.addFlags(
                        Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK);
            } else {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }

            showSnackbar(getString(R.string.theme_preview_started_snackbar));
            startActivity(launchIntent);
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        }
    }

    private void syncDraftToLivePreviewIfActive() {
        if (!previewActive || !lastCssValid) {
            return;
        }
        XposedService service = ScarletApplication.getService();
        if (!isServiceReadyForNetflix(service)) {
            return;
        }
        try {
            SharedPreferences prefs = service.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            SharedPreferences.Editor editor = prefs.edit()
                    .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, true)
                    .putString(ScarletConfig.PREF_PREVIEW_THEME_CSS, ScarletThemeCss.format(currentTheme))
                    .putLong(ScarletConfig.PREF_PREVIEW_NONCE, System.currentTimeMillis());
            if (activePreviewToken != null && !activePreviewToken.isEmpty()) {
                editor.putString(ScarletConfig.PREF_PREVIEW_TOKEN, activePreviewToken);
            }
            editor.apply();
        } catch (Throwable ignored) {
            // Best-effort live draft sync during active preview.
        }
    }

    private ScarletTheme resolvePreviewDraftTheme(String returnedDraftCss, SharedPreferences prefs) {
        if (returnedDraftCss != null && !returnedDraftCss.trim().isEmpty()) {
            ScarletThemeCss.ParseResult parsed = ScarletThemeCss.parse(returnedDraftCss);
            if (parsed.isValid()) {
                return parsed.theme;
            }
        }
        if (prefs != null) {
            String storedPreviewCss = prefs.getString(ScarletConfig.PREF_PREVIEW_THEME_CSS, "");
            if (storedPreviewCss != null && !storedPreviewCss.trim().isEmpty()) {
                return ScarletThemeCss.parse(storedPreviewCss).theme;
            }
        }
        return currentTheme != null ? currentTheme : ScarletTheme.defaultTheme();
    }

    private void syncBasePresetFromTheme(ScarletTheme theme) {
        ScarletTheme.Preset matched = ScarletTheme.matchPreset(theme);
        if (matched != null) {
            basePresetId = matched.id;
        }
    }

    private void discardLivePreview(boolean notify, boolean restoreSavedTheme) {
        XposedService service = ScarletApplication.getService();
        String savedCss = null;
        if (service != null) {
            try {
                SharedPreferences prefs = service.getRemotePreferences(
                        ScarletConfig.REMOTE_PREFS_GROUP);
                prefs.edit()
                        .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false)
                        .putString(ScarletConfig.PREF_PREVIEW_TOKEN, "")
                        .putString(ScarletConfig.PREF_PREVIEW_THEME_CSS, "")
                        .commit();
                activePreviewToken = "";
                if (restoreSavedTheme) {
                    savedCss = prefs.getString(ScarletConfig.PREF_CUSTOM_THEME_CSS, "");
                }
            } catch (Throwable error) {
                if (notify) {
                    showSnackbar(getString(
                            R.string.snackbar_pref_error,
                            error.getClass().getSimpleName()
                    ));
                }
                return;
            }
        }
        previewActive = false;
        updatePreviewBannerVisibility();
        if (restoreSavedTheme) {
            ScarletTheme restored = (savedCss != null && !savedCss.trim().isEmpty())
                    ? ScarletThemeCss.parse(savedCss).theme
                    : ScarletTheme.defaultTheme();
            activeSavedThemeId = null;
            syncBasePresetFromTheme(restored);
            applyThemeToEditor(restored, true, false);
            refreshSavedThemesStrip();
        }
        if (notify) {
            showSnackbar(getString(R.string.theme_preview_discarded_snackbar));
        }
    }

    private void updatePreviewBannerVisibility() {
        int visibility = previewActive ? View.VISIBLE : View.GONE;
        previewActiveBanner.setVisibility(visibility);
        livePreviewStatusBadge.setVisibility(visibility);
    }

    // -------------------------------------------------------------------------
    // Presets & Saved Custom Themes
    // -------------------------------------------------------------------------

    private ScarletTheme.Preset resolveBasePreset() {
        ScarletTheme.Preset found = ScarletTheme.findPresetById(basePresetId);
        return found != null ? found : ScarletTheme.presets().get(0);
    }

    private void buildPresetChips() {
        List<ScarletTheme.Preset> presets = ScarletTheme.presets();
        float density = getResources().getDisplayMetrics().density;
        int dotSize = Math.round(14f * density);
        int outlineColor = MaterialColors.getColor(
                presetChipGroup, com.google.android.material.R.attr.colorOutlineVariant);

        presetChipGroup.removeAllViews();
        presetChips.clear();

        for (int i = 0; i < presets.size(); i++) {
            final ScarletTheme.Preset preset = presets.get(i);
            Chip chip = new Chip(this);
            chip.setId(View.generateViewId());
            chip.setText(preset.name);
            chip.setCheckable(true);
            chip.setCheckedIconVisible(false);
            chip.setClickable(true);
            chip.setChipIcon(createSwatchDrawable(preset.theme.colors.accent, outlineColor, dotSize));
            chip.setChipIconVisible(true);
            chip.setChipIconTint(null);
            chip.setTag(preset.id);
            chip.setOnClickListener(view -> {
                if (updatingPresetChips) {
                    return;
                }
                basePresetId = preset.id;
                activeSavedThemeId = null;
                applyThemeToEditor(preset.theme, true, true);
                refreshSavedThemesStrip();
            });
            presetChipGroup.addView(chip);
            presetChips.add(chip);
        }
    }

    private void refreshSavedThemesStrip() {
        List<CustomThemeStore.SavedTheme> savedThemes = customThemeStore.listAll();
        savedThemesChipGroup.removeAllViews();

        if (savedThemes.isEmpty()) {
            savedThemesEmptyHint.setVisibility(View.VISIBLE);
            savedThemesScroll.setVisibility(View.GONE);
            return;
        }

        savedThemesEmptyHint.setVisibility(View.GONE);
        savedThemesScroll.setVisibility(View.VISIBLE);

        float density = getResources().getDisplayMetrics().density;
        int dotSize = Math.round(14f * density);
        int outlineColor = MaterialColors.getColor(
                savedThemesChipGroup, com.google.android.material.R.attr.colorOutlineVariant);

        for (final CustomThemeStore.SavedTheme saved : savedThemes) {
            ScarletTheme parsedTheme = ScarletThemeCss.parse(saved.css).theme;
            Chip chip = new Chip(this);
            chip.setId(View.generateViewId());
            chip.setText(saved.name);
            chip.setCheckable(true);
            chip.setCheckedIconVisible(false);
            chip.setChecked(saved.id.equals(activeSavedThemeId));
            chip.setChipIcon(createSwatchDrawable(parsedTheme.colors.accent, outlineColor, dotSize));
            chip.setChipIconVisible(true);
            chip.setChipIconTint(null);
            chip.setCloseIconVisible(true);

            chip.setOnClickListener(view -> {
                activeSavedThemeId = saved.id;
                if (saved.basePresetId != null && !saved.basePresetId.isEmpty()) {
                    basePresetId = saved.basePresetId;
                }
                ScarletThemeCss.ParseResult parsed = ScarletThemeCss.parse(saved.css);
                applyThemeToEditor(parsed.theme, true, true);
                refreshSavedThemesStrip();
            });

            chip.setOnCloseIconClickListener(view -> confirmDeleteSavedTheme(saved));
            savedThemesChipGroup.addView(chip);
        }
    }

    private void openSaveCustomThemeDialog() {
        if (!lastCssValid) {
            showSnackbar(getString(R.string.theme_css_fix_errors_snackbar));
            return;
        }

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_save_theme, null, false);
        TextInputLayout nameLayout = dialogView.findViewById(R.id.save_theme_name_layout);
        TextInputEditText nameInput = dialogView.findViewById(R.id.save_theme_name_input);

        CustomThemeStore.SavedTheme activeSaved = customThemeStore.findById(activeSavedThemeId);
        if (activeSaved != null) {
            nameInput.setText(activeSaved.name);
        } else {
            nameInput.setText(resolveBasePreset().name + " Custom");
        }

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_save_theme_title)
                .setView(dialogView)
                .setPositiveButton(R.string.dialog_save_theme_new, (dialog, which) -> {
                    String entered = nameInput.getText() != null
                            ? nameInput.getText().toString().trim() : "";
                    if (entered.isEmpty()) {
                        nameLayout.setError(getString(R.string.dialog_save_theme_error_empty));
                        showSnackbar(getString(R.string.dialog_save_theme_error_empty));
                        return;
                    }
                    CustomThemeStore.SavedTheme created = customThemeStore.createNew(
                            entered,
                            basePresetId,
                            ScarletThemeCss.format(currentTheme)
                    );
                    activeSavedThemeId = created.id;
                    refreshSavedThemesStrip();
                    showSnackbar(getString(R.string.theme_saved_snackbar, created.name));
                })
                .setNegativeButton(R.string.color_picker_cancel, null);

        if (activeSaved != null) {
            final CustomThemeStore.SavedTheme target = activeSaved;
            builder.setNeutralButton(
                    getString(R.string.dialog_save_theme_overwrite, target.name),
                    (dialog, which) -> {
                        String entered = nameInput.getText() != null
                                ? nameInput.getText().toString().trim() : target.name;
                        String finalName = entered.isEmpty() ? target.name : entered;
                        CustomThemeStore.SavedTheme updated = new CustomThemeStore.SavedTheme(
                                target.id,
                                finalName,
                                basePresetId,
                                ScarletThemeCss.format(currentTheme),
                                System.currentTimeMillis()
                        );
                        customThemeStore.save(updated);
                        activeSavedThemeId = updated.id;
                        refreshSavedThemesStrip();
                        showSnackbar(getString(R.string.theme_saved_snackbar, updated.name));
                    }
            );
        }

        builder.show();
    }

    private void confirmDeleteSavedTheme(CustomThemeStore.SavedTheme saved) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_delete_theme_title)
                .setMessage(getString(R.string.dialog_delete_theme_message, saved.name))
                .setPositiveButton(R.string.dialog_delete_theme_confirm, (dialog, which) -> {
                    customThemeStore.delete(saved.id);
                    if (saved.id.equals(activeSavedThemeId)) {
                        activeSavedThemeId = null;
                    }
                    refreshSavedThemesStrip();
                    showSnackbar(getString(R.string.theme_deleted_snackbar, saved.name));
                })
                .setNegativeButton(R.string.color_picker_cancel, null)
                .show();
    }

    // -------------------------------------------------------------------------
    // Colours Tab (Grouped into Brand & Player, Surfaces & Borders, Typography & Icons)
    // -------------------------------------------------------------------------

    private void buildVisualTokenRows() {
        LayoutInflater inflater = LayoutInflater.from(this);
        tokenRowsContainer.removeAllViews();
        tokenRows.clear();

        float density = getResources().getDisplayMetrics().density;
        int dividerColor = MaterialColors.getColor(
                tokenRowsContainer, com.google.android.material.R.attr.colorOutlineVariant);
        int surfaceLowColor = MaterialColors.getColor(
                tokenRowsContainer, com.google.android.material.R.attr.colorSurfaceContainerLow);
        int primaryColor = MaterialColors.getColor(
                tokenRowsContainer, com.google.android.material.R.attr.colorPrimary);
        int insetStart = Math.round(62f * density);
        int insetEnd = Math.round(16f * density);

        for (int g = 0; g < COLOR_GROUPS.length; g++) {
            TokenGroup group = COLOR_GROUPS[g];

            TextView groupHeader = new TextView(this);
            groupHeader.setText(group.headerRes);
            groupHeader.setTextColor(primaryColor);
            groupHeader.setTextSize(13f);
            groupHeader.setPadding(
                    Math.round(6f * density),
                    g == 0 ? 0 : Math.round(16f * density),
                    Math.round(6f * density),
                    Math.round(8f * density)
            );
            tokenRowsContainer.addView(groupHeader);

            MaterialCardView card = new MaterialCardView(this);
            card.setCardBackgroundColor(surfaceLowColor);
            card.setRadius(24f * density);
            card.setCardElevation(1f * density);
            card.setStrokeWidth(0);

            LinearLayout cardList = new LinearLayout(this);
            cardList.setOrientation(LinearLayout.VERTICAL);

            for (int i = 0; i < group.tokens.length; i++) {
                final TokenDescriptor desc = group.tokens[i];
                View row = inflater.inflate(R.layout.item_theme_token_row, cardList, false);

                View swatchView = row.findViewById(R.id.token_swatch);
                TextView labelView = row.findViewById(R.id.token_label);
                TextView cssVarView = row.findViewById(R.id.token_css_var);
                TextView hexView = row.findViewById(R.id.token_hex_value);
                ImageButton resetBtn = row.findViewById(R.id.btn_reset_token);

                labelView.setText(desc.labelRes);
                cssVarView.setText(desc.cssVar);
                row.setOnClickListener(view -> openColorPickerDialog(desc));
                resetBtn.setOnClickListener(view -> {
                    Integer baseColor = resolveBasePreset().theme.getTokenColor(desc.cssVar);
                    if (baseColor != null) {
                        applyThemeToEditor(currentTheme.withTokenColor(desc.cssVar, baseColor), true, true);
                    }
                });

                cardList.addView(row);
                tokenRows.add(new TokenRowHolder(desc, swatchView, hexView, resetBtn));

                if (i < group.tokens.length - 1) {
                    MaterialDivider divider = new MaterialDivider(this);
                    divider.setDividerColor(dividerColor);
                    divider.setDividerInsetStart(insetStart);
                    divider.setDividerInsetEnd(insetEnd);
                    cardList.addView(divider);
                }
            }

            card.addView(cardList);
            tokenRowsContainer.addView(card);
        }
    }

    // -------------------------------------------------------------------------
    // Appearance Tab (Shapes, Layout, Typography + individual Reset buttons)
    // -------------------------------------------------------------------------

    private void bindAppearanceControls() {
        sliderCornerRadius = findViewById(R.id.slider_corner_radius);
        sliderBorderWidth = findViewById(R.id.slider_border_width);
        sliderSurfaceOpacity = findViewById(R.id.slider_surface_opacity);
        sliderSpacingScale = findViewById(R.id.slider_spacing_scale);
        sliderFontScale = findViewById(R.id.slider_font_scale);
        sliderFontWeightOffset = findViewById(R.id.slider_font_weight_offset);
        sliderLetterSpacing = findViewById(R.id.slider_letter_spacing);

        valueCornerRadius = findViewById(R.id.value_corner_radius);
        valueBorderWidth = findViewById(R.id.value_border_width);
        valueSurfaceOpacity = findViewById(R.id.value_surface_opacity);
        valueSpacingScale = findViewById(R.id.value_spacing_scale);
        valueFontFamily = findViewById(R.id.value_font_family);
        valueFontScale = findViewById(R.id.value_font_scale);
        valueFontWeightOffset = findViewById(R.id.value_font_weight_offset);
        valueLetterSpacing = findViewById(R.id.value_letter_spacing);

        btnResetCornerRadius = findViewById(R.id.btn_reset_corner_radius);
        btnResetBorderWidth = findViewById(R.id.btn_reset_border_width);
        btnResetSurfaceOpacity = findViewById(R.id.btn_reset_surface_opacity);
        btnResetSpacingScale = findViewById(R.id.btn_reset_spacing_scale);
        btnResetFontFamily = findViewById(R.id.btn_reset_font_family);
        btnResetFontScale = findViewById(R.id.btn_reset_font_scale);
        btnResetFontWeight = findViewById(R.id.btn_reset_font_weight);
        btnResetLetterSpacing = findViewById(R.id.btn_reset_letter_spacing);

        spacingDensityChips = findViewById(R.id.spacing_density_chips);
        fontFamilyChips = findViewById(R.id.font_family_chips);

        configureSliderBounds(
                sliderCornerRadius,
                Math.round(ScarletTheme.Shapes.MIN_CORNER_RADIUS_SCALE * 100f),
                Math.round(ScarletTheme.Shapes.MAX_CORNER_RADIUS_SCALE * 100f),
                5,
                Math.round(ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE * 100f)
        );
        configureSliderBounds(
                sliderBorderWidth,
                Math.round(ScarletTheme.Shapes.MIN_BORDER_WIDTH_SCALE * 100f),
                Math.round(ScarletTheme.Shapes.MAX_BORDER_WIDTH_SCALE * 100f),
                5,
                Math.round(ScarletTheme.Shapes.DEFAULT_BORDER_WIDTH_SCALE * 100f)
        );
        configureSliderBounds(
                sliderSurfaceOpacity,
                Math.round(ScarletTheme.Shapes.MIN_SURFACE_OPACITY * 100f),
                Math.round(ScarletTheme.Shapes.MAX_SURFACE_OPACITY * 100f),
                1,
                Math.round(ScarletTheme.Shapes.DEFAULT_SURFACE_OPACITY * 100f)
        );
        configureSliderBounds(
                sliderSpacingScale,
                Math.round(ScarletTheme.Layout.MIN_SPACING_SCALE * 100f),
                Math.round(ScarletTheme.Layout.MAX_SPACING_SCALE * 100f),
                1,
                Math.round(ScarletTheme.Layout.DEFAULT_SPACING_SCALE * 100f)
        );
        configureSliderBounds(
                sliderFontScale,
                Math.round(ScarletTheme.Typography.MIN_FONT_SCALE * 100f),
                Math.round(ScarletTheme.Typography.MAX_FONT_SCALE * 100f),
                1,
                Math.round(ScarletTheme.Typography.DEFAULT_FONT_SCALE * 100f)
        );
        configureSliderBounds(
                sliderFontWeightOffset,
                ScarletTheme.Typography.MIN_FONT_WEIGHT_OFFSET,
                ScarletTheme.Typography.MAX_FONT_WEIGHT_OFFSET,
                100,
                ScarletTheme.Typography.DEFAULT_FONT_WEIGHT_OFFSET
        );
        configureSliderBounds(
                sliderLetterSpacing,
                Math.round(ScarletTheme.Typography.MIN_LETTER_SPACING_SP * 10f),
                Math.round(ScarletTheme.Typography.MAX_LETTER_SPACING_SP * 10f),
                1,
                Math.round(ScarletTheme.Typography.DEFAULT_LETTER_SPACING_SP * 10f)
        );

        sliderCornerRadius.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withCornerRadiusScale(value / 100f), true, true);
            }
        });
        sliderBorderWidth.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withBorderWidthScale(value / 100f), true, true);
            }
        });
        sliderSurfaceOpacity.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withSurfaceOpacity(value / 100f), true, true);
            }
        });
        sliderSpacingScale.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withSpacingScale(value / 100f), true, true);
            }
        });
        sliderFontScale.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withFontScale(value / 100f), true, true);
            }
        });
        sliderFontWeightOffset.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withFontWeightOffset(Math.round(value)), true, true);
            }
        });
        sliderLetterSpacing.addOnChangeListener((slider, value, fromUser) -> {
            if (!updatingAppearanceControls && fromUser) {
                applyThemeToEditor(currentTheme.withLetterSpacingSp(value / 10f), true, true);
            }
        });

        findViewById(R.id.chip_density_compact).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withSpacingScale(0.85f), true, true));
        findViewById(R.id.chip_density_default).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withSpacingScale(1.00f), true, true));
        findViewById(R.id.chip_density_comfortable).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withSpacingScale(1.15f), true, true));

        findViewById(R.id.chip_font_default).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontFamily(ScarletTheme.Typography.FontFamily.DEFAULT), true, true));
        findViewById(R.id.chip_font_sans).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontFamily(ScarletTheme.Typography.FontFamily.SANS_SERIF), true, true));
        findViewById(R.id.chip_font_serif).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontFamily(ScarletTheme.Typography.FontFamily.SERIF), true, true));
        findViewById(R.id.chip_font_mono).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontFamily(ScarletTheme.Typography.FontFamily.MONOSPACE), true, true));
        findViewById(R.id.chip_font_cursive).setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontFamily(ScarletTheme.Typography.FontFamily.CURSIVE), true, true));

        btnResetCornerRadius.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withCornerRadiusScale(
                        resolveBasePreset().theme.shapes.cornerRadiusScale), true, true));
        btnResetBorderWidth.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withBorderWidthScale(
                        resolveBasePreset().theme.shapes.borderWidthScale), true, true));
        btnResetSurfaceOpacity.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withSurfaceOpacity(
                        resolveBasePreset().theme.shapes.surfaceOpacity), true, true));
        btnResetSpacingScale.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withSpacingScale(
                        resolveBasePreset().theme.layout.spacingScale), true, true));
        btnResetFontFamily.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontFamily(
                        resolveBasePreset().theme.typography.fontFamily), true, true));
        btnResetFontScale.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontScale(
                        resolveBasePreset().theme.typography.fontScale), true, true));
        btnResetFontWeight.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withFontWeightOffset(
                        resolveBasePreset().theme.typography.fontWeightOffset), true, true));
        btnResetLetterSpacing.setOnClickListener(view ->
                applyThemeToEditor(currentTheme.withLetterSpacingSp(
                        resolveBasePreset().theme.typography.letterSpacingSp), true, true));
    }

    private void refreshAppearanceControls() {
        ScarletTheme base = resolveBasePreset().theme;
        updatingAppearanceControls = true;
        try {
            // Corner radius (dynamic from ScarletTheme.Shapes)
            int minRadius = Math.round(ScarletTheme.Shapes.MIN_CORNER_RADIUS_SCALE * 100f);
            int maxRadius = Math.round(ScarletTheme.Shapes.MAX_CORNER_RADIUS_SCALE * 100f);
            int radiusStep = snapToStep(
                    Math.round(currentTheme.shapes.cornerRadiusScale * 100f), minRadius, maxRadius, 5);
            sliderCornerRadius.setValue(radiusStep);
            valueCornerRadius.setText(String.format(Locale.US, "%.2fx", currentTheme.shapes.cornerRadiusScale));
            btnResetCornerRadius.setVisibility(
                    Math.abs(currentTheme.shapes.cornerRadiusScale - base.shapes.cornerRadiusScale) > 0.005f
                            ? View.VISIBLE : View.GONE);

            // Border width (dynamic from ScarletTheme.Shapes)
            int minBorder = Math.round(ScarletTheme.Shapes.MIN_BORDER_WIDTH_SCALE * 100f);
            int maxBorder = Math.round(ScarletTheme.Shapes.MAX_BORDER_WIDTH_SCALE * 100f);
            int borderStep = snapToStep(
                    Math.round(currentTheme.shapes.borderWidthScale * 100f), minBorder, maxBorder, 5);
            sliderBorderWidth.setValue(borderStep);
            valueBorderWidth.setText(String.format(Locale.US, "%.2fx", currentTheme.shapes.borderWidthScale));
            btnResetBorderWidth.setVisibility(
                    Math.abs(currentTheme.shapes.borderWidthScale - base.shapes.borderWidthScale) > 0.005f
                            ? View.VISIBLE : View.GONE);

            // Surface opacity (dynamic from ScarletTheme.Shapes.MIN_SURFACE_OPACITY..MAX_SURFACE_OPACITY)
            int minOpacityPct = Math.round(ScarletTheme.Shapes.MIN_SURFACE_OPACITY * 100f);
            int maxOpacityPct = Math.round(ScarletTheme.Shapes.MAX_SURFACE_OPACITY * 100f);
            int opacityPct = snapToStep(
                    Math.round(currentTheme.shapes.surfaceOpacity * 100f), minOpacityPct, maxOpacityPct, 1);
            sliderSurfaceOpacity.setValue(opacityPct);
            valueSurfaceOpacity.setText(String.format(Locale.US, "%d%%", opacityPct));
            btnResetSurfaceOpacity.setVisibility(
                    Math.abs(currentTheme.shapes.surfaceOpacity - base.shapes.surfaceOpacity) > 0.005f
                            ? View.VISIBLE : View.GONE);

            // Spacing scale (dynamic from ScarletTheme.Layout)
            int minSpacingPct = Math.round(ScarletTheme.Layout.MIN_SPACING_SCALE * 100f);
            int maxSpacingPct = Math.round(ScarletTheme.Layout.MAX_SPACING_SCALE * 100f);
            int spacingPct = snapToStep(
                    Math.round(currentTheme.layout.spacingScale * 100f), minSpacingPct, maxSpacingPct, 1);
            sliderSpacingScale.setValue(spacingPct);
            valueSpacingScale.setText(String.format(Locale.US, "%.2fx", currentTheme.layout.spacingScale));
            btnResetSpacingScale.setVisibility(
                    Math.abs(currentTheme.layout.spacingScale - base.layout.spacingScale) > 0.005f
                            ? View.VISIBLE : View.GONE);
            if (spacingPct == 85) {
                spacingDensityChips.check(R.id.chip_density_compact);
            } else if (spacingPct == 100) {
                spacingDensityChips.check(R.id.chip_density_default);
            } else if (spacingPct == 115) {
                spacingDensityChips.check(R.id.chip_density_comfortable);
            } else {
                spacingDensityChips.clearCheck();
            }

            // Font family
            ScarletTheme.Typography.FontFamily family = currentTheme.typography.fontFamily;
            valueFontFamily.setText(family.displayName);
            btnResetFontFamily.setVisibility(family != base.typography.fontFamily ? View.VISIBLE : View.GONE);
            switch (family) {
                case SANS_SERIF:
                    fontFamilyChips.check(R.id.chip_font_sans);
                    break;
                case SERIF:
                    fontFamilyChips.check(R.id.chip_font_serif);
                    break;
                case MONOSPACE:
                    fontFamilyChips.check(R.id.chip_font_mono);
                    break;
                case CURSIVE:
                    fontFamilyChips.check(R.id.chip_font_cursive);
                    break;
                case DEFAULT:
                default:
                    fontFamilyChips.check(R.id.chip_font_default);
                    break;
            }

            // Font scale (dynamic from ScarletTheme.Typography)
            int minFontScalePct = Math.round(ScarletTheme.Typography.MIN_FONT_SCALE * 100f);
            int maxFontScalePct = Math.round(ScarletTheme.Typography.MAX_FONT_SCALE * 100f);
            int fontScalePct = snapToStep(
                    Math.round(currentTheme.typography.fontScale * 100f), minFontScalePct, maxFontScalePct, 1);
            sliderFontScale.setValue(fontScalePct);
            valueFontScale.setText(String.format(Locale.US, "%d%%", fontScalePct));
            btnResetFontScale.setVisibility(
                    Math.abs(currentTheme.typography.fontScale - base.typography.fontScale) > 0.005f
                            ? View.VISIBLE : View.GONE);

            // Font weight offset (dynamic from ScarletTheme.Typography)
            int weightStep = snapToStep(
                    currentTheme.typography.fontWeightOffset,
                    ScarletTheme.Typography.MIN_FONT_WEIGHT_OFFSET,
                    ScarletTheme.Typography.MAX_FONT_WEIGHT_OFFSET,
                    100
            );
            sliderFontWeightOffset.setValue(weightStep);
            valueFontWeightOffset.setText(weightStep > 0 ? ("+" + weightStep) : String.valueOf(weightStep));
            btnResetFontWeight.setVisibility(
                    currentTheme.typography.fontWeightOffset != base.typography.fontWeightOffset
                            ? View.VISIBLE : View.GONE);

            // Letter spacing (dynamic from ScarletTheme.Typography)
            int minLetterStep = Math.round(ScarletTheme.Typography.MIN_LETTER_SPACING_SP * 10f);
            int maxLetterStep = Math.round(ScarletTheme.Typography.MAX_LETTER_SPACING_SP * 10f);
            int letterStep = snapToStep(
                    Math.round(currentTheme.typography.letterSpacingSp * 10f), minLetterStep, maxLetterStep, 1);
            sliderLetterSpacing.setValue(letterStep);
            valueLetterSpacing.setText(String.format(Locale.US, "%.1f sp", currentTheme.typography.letterSpacingSp));
            btnResetLetterSpacing.setVisibility(
                    Math.abs(currentTheme.typography.letterSpacingSp - base.typography.letterSpacingSp) > 0.04f
                            ? View.VISIBLE : View.GONE);
        } finally {
            updatingAppearanceControls = false;
        }
    }

    private static void configureSliderBounds(Slider slider, int min, int max, int step, int initialValue) {
        slider.setStepSize(0f);
        slider.setValueFrom(min);
        slider.setValueTo(max);
        slider.setValue(snapToStep(initialValue, min, max, step));
        slider.setStepSize(step);
    }

    private static int snapToStep(int value, int min, int max, int step) {
        int clamped = Math.max(min, Math.min(max, value));
        int offset = clamped - min;
        int snapped = min + Math.round(offset / (float) step) * step;
        return Math.max(min, Math.min(max, snapped));
    }

    // -------------------------------------------------------------------------
    // Two-way Editor Sync & Color Picker Dialog
    // -------------------------------------------------------------------------

    private void applyThemeToEditor(ScarletTheme theme, boolean updateCssText, boolean syncLivePreview) {
        currentTheme = theme != null ? theme : ScarletTheme.defaultTheme();
        tokenSpecimen.setTheme(currentTheme);
        refreshVisualTokenRows();
        refreshAppearanceControls();
        syncPresetSelection();

        if (updateCssText) {
            String formatted = ScarletThemeCss.format(currentTheme);
            setCssFieldText(formatted);
            ScarletThemeCss.ParseResult parsed = ScarletThemeCss.parse(formatted);
            lastCssValid = parsed.isValid();
            updateCssStatus(parsed);
        }
        if (syncLivePreview) {
            syncDraftToLivePreviewIfActive();
        }
    }

    private void refreshVisualTokenRows() {
        ScarletTheme base = resolveBasePreset().theme;
        int outlineColor = MaterialColors.getColor(
                tokenRowsContainer, com.google.android.material.R.attr.colorOutlineVariant);
        for (TokenRowHolder holder : tokenRows) {
            Integer color = currentTheme.getTokenColor(holder.descriptor.cssVar);
            Integer baseColor = base.getTokenColor(holder.descriptor.cssVar);
            int resolved = color != null ? color : 0xFF000000;
            holder.swatchView.setBackground(createSwatchDrawable(resolved, outlineColor, 0));
            holder.hexText.setText(ScarletTheme.toHexRgb(resolved));
            boolean modified = baseColor != null && resolved != baseColor;
            holder.resetButton.setVisibility(modified ? View.VISIBLE : View.GONE);
        }
    }

    private void syncPresetSelection() {
        ScarletTheme.Preset matched = ScarletTheme.matchPreset(currentTheme);
        updatingPresetChips = true;
        try {
            if (matched == null) {
                presetChipGroup.clearCheck();
            } else {
                for (Chip chip : presetChips) {
                    if (matched.id.equals(chip.getTag())) {
                        chip.setChecked(true);
                        break;
                    }
                }
            }
        } finally {
            updatingPresetChips = false;
        }
    }

    private void setCssFieldText(String text) {
        updatingCssField = true;
        try {
            cssEditText.setText(text);
        } finally {
            updatingCssField = false;
        }
    }

    private void handleCssTextChanged(String rawCss) {
        ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(rawCss);
        lastCssValid = result.isValid();
        currentTheme = result.theme;
        tokenSpecimen.setTheme(currentTheme);
        refreshVisualTokenRows();
        refreshAppearanceControls();
        syncPresetSelection();
        updateCssStatus(result);
        syncDraftToLivePreviewIfActive();
    }

    private void updateCssStatus(ScarletThemeCss.ParseResult result) {
        if (!result.isValid()) {
            String firstError = result.errors.get(0);
            cssInputLayout.setError(firstError);
            cssStatusText.setText(getString(R.string.theme_css_invalid, firstError));
            cssStatusText.setTextColor(MaterialColors.getColor(
                    cssStatusText, com.google.android.material.R.attr.colorError));
            return;
        }

        cssInputLayout.setError(null);
        if (!result.warnings.isEmpty()) {
            cssStatusText.setText(getString(
                    R.string.theme_css_valid_with_warnings,
                    result.matchedTokens,
                    result.warnings.get(0)
            ));
            cssStatusText.setTextColor(MaterialColors.getColor(
                    cssStatusText, com.google.android.material.R.attr.colorTertiary));
        } else {
            cssStatusText.setText(getString(R.string.theme_css_valid, result.matchedTokens));
            cssStatusText.setTextColor(MaterialColors.getColor(
                    cssStatusText, com.google.android.material.R.attr.colorPrimary));
        }
    }

    private void openColorPickerDialog(TokenDescriptor descriptor) {
        final ScarletTheme originalTheme = currentTheme;
        Integer currentVal = currentTheme.getTokenColor(descriptor.cssVar);
        final int[] activeColor = new int[]{currentVal != null ? currentVal : 0xFFFF2A4B};
        final boolean[] syncing = new boolean[]{false};

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_color_picker, null, false);
        MaterialCardView previewCard = dialogView.findViewById(R.id.picker_preview_card);
        TextView previewHex = dialogView.findViewById(R.id.picker_preview_hex);
        TextView previewVar = dialogView.findViewById(R.id.picker_preview_var);
        TextInputLayout hexLayout = dialogView.findViewById(R.id.picker_hex_layout);
        TextInputEditText hexInput = dialogView.findViewById(R.id.picker_hex_input);

        Slider sliderRed = dialogView.findViewById(R.id.slider_red);
        Slider sliderGreen = dialogView.findViewById(R.id.slider_green);
        Slider sliderBlue = dialogView.findViewById(R.id.slider_blue);
        TextView valueRed = dialogView.findViewById(R.id.value_red);
        TextView valueGreen = dialogView.findViewById(R.id.value_green);
        TextView valueBlue = dialogView.findViewById(R.id.value_blue);

        previewVar.setText(descriptor.cssVar);

        Runnable applyColorToDialog = () -> {
            int color = 0xFF000000 | (activeColor[0] & 0x00FFFFFF);
            int r = Color.red(color);
            int g = Color.green(color);
            int b = Color.blue(color);
            int onColor = ScarletTheme.bestOnColor(color);
            String hex = ScarletTheme.toHexRgb(color);

            previewCard.setCardBackgroundColor(color);
            previewHex.setText(hex);
            previewHex.setTextColor(onColor);
            previewVar.setTextColor(onColor);

            valueRed.setText(String.valueOf(r));
            valueGreen.setText(String.valueOf(g));
            valueBlue.setText(String.valueOf(b));

            tokenSpecimen.setTheme(originalTheme.withTokenColor(descriptor.cssVar, color));
        };

        syncing[0] = true;
        sliderRed.setValue(Color.red(activeColor[0]));
        sliderGreen.setValue(Color.green(activeColor[0]));
        sliderBlue.setValue(Color.blue(activeColor[0]));
        hexInput.setText(ScarletTheme.toHexRgb(activeColor[0]));
        applyColorToDialog.run();
        syncing[0] = false;

        Slider.OnChangeListener sliderListener = (slider, value, fromUser) -> {
            if (syncing[0]) {
                return;
            }
            syncing[0] = true;
            try {
                int r = Math.round(sliderRed.getValue());
                int g = Math.round(sliderGreen.getValue());
                int b = Math.round(sliderBlue.getValue());
                activeColor[0] = Color.rgb(r, g, b);
                hexLayout.setError(null);
                hexInput.setText(ScarletTheme.toHexRgb(activeColor[0]));
                applyColorToDialog.run();
            } finally {
                syncing[0] = false;
            }
        };

        sliderRed.addOnChangeListener(sliderListener);
        sliderGreen.addOnChangeListener(sliderListener);
        sliderBlue.addOnChangeListener(sliderListener);

        hexInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // No-op
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // No-op
            }

            @Override
            public void afterTextChanged(Editable editable) {
                if (syncing[0]) {
                    return;
                }
                String raw = editable != null ? editable.toString().trim() : "";
                String normalized = raw.startsWith("#") ? raw : ("#" + raw);
                if (normalized.length() != 7) {
                    hexLayout.setError(getString(R.string.color_picker_hex_error));
                    return;
                }
                Integer parsed = ScarletThemeCss.parseColor(normalized);
                if (parsed == null) {
                    hexLayout.setError(getString(R.string.color_picker_hex_error));
                    return;
                }
                syncing[0] = true;
                try {
                    hexLayout.setError(null);
                    activeColor[0] = 0xFF000000 | (parsed & 0x00FFFFFF);
                    sliderRed.setValue(Color.red(activeColor[0]));
                    sliderGreen.setValue(Color.green(activeColor[0]));
                    sliderBlue.setValue(Color.blue(activeColor[0]));
                    applyColorToDialog.run();
                } finally {
                    syncing[0] = false;
                }
            }
        });

        new MaterialAlertDialogBuilder(this)
                .setTitle(descriptor.labelRes)
                .setView(dialogView)
                .setPositiveButton(R.string.color_picker_apply, (dialog, which) -> {
                    ScarletTheme updated = originalTheme.withTokenColor(
                            descriptor.cssVar, activeColor[0]);
                    applyThemeToEditor(updated, true, true);
                })
                .setNegativeButton(R.string.color_picker_cancel, (dialog, which) ->
                        tokenSpecimen.setTheme(originalTheme))
                .setOnCancelListener(dialog -> tokenSpecimen.setTheme(originalTheme))
                .show();
    }

    private void copyCurrentCss() {
        String text = cssEditText.getText() != null ? cssEditText.getText().toString().trim() : "";
        if (text.isEmpty()) {
            text = ScarletThemeCss.format(currentTheme);
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Scarlet Theme CSS", text));
            showSnackbar(getString(R.string.theme_css_copied_snackbar));
        }
    }

    private void refreshServiceState(XposedService service) {
        boolean canApply = isServiceReadyForNetflix(service);
        boolean netflixInstalled = getPackageManager()
                .getLaunchIntentForPackage(ScarletConfig.TARGET_PACKAGE) != null;
        offlineHintText.setVisibility(canApply ? View.GONE : View.VISIBLE);
        applyButton.setAlpha(canApply ? 1.0f : 0.72f);
        float previewAlpha = (canApply && netflixInstalled) ? 1.0f : 0.72f;
        previewInNetflixButton.setAlpha(previewAlpha);
        heroLaunchPreviewButton.setAlpha(previewAlpha);

        if (service != null) {
            try {
                SharedPreferences prefs = service.getRemotePreferences(
                        ScarletConfig.REMOTE_PREFS_GROUP);
                previewActive = prefs.getBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false);
                activePreviewToken = prefs.getString(ScarletConfig.PREF_PREVIEW_TOKEN, "");
            } catch (Throwable ignored) {
                previewActive = false;
            }
        } else {
            previewActive = false;
        }
        updatePreviewBannerVisibility();
    }

    private void saveAndApplyTheme() {
        if (!lastCssValid) {
            showSnackbar(getString(R.string.theme_css_fix_errors_snackbar));
            return;
        }
        XposedService service = ScarletApplication.getService();
        if (!isServiceReadyForNetflix(service)) {
            showSnackbar(getString(R.string.theme_apply_requires_lsposed));
            return;
        }
        try {
            SharedPreferences prefs = service.getRemotePreferences(
                    ScarletConfig.REMOTE_PREFS_GROUP);
            String formattedCss = ScarletThemeCss.format(currentTheme);
            prefs.edit()
                    .putString(ScarletConfig.PREF_CUSTOM_THEME_CSS, formattedCss)
                    .putBoolean(ScarletConfig.PREF_ENABLE_CUSTOM_THEME, true)
                    .putBoolean(ScarletConfig.PREF_PREVIEW_ACTIVE, false)
                    .putString(ScarletConfig.PREF_PREVIEW_TOKEN, "")
                    .putString(ScarletConfig.PREF_PREVIEW_THEME_CSS, "")
                    .commit();
            previewActive = false;
            activePreviewToken = "";
            updatePreviewBannerVisibility();
            showSnackbar(getString(R.string.theme_applied_snackbar));
        } catch (Throwable error) {
            showSnackbar(getString(
                    R.string.snackbar_pref_error,
                    error.getClass().getSimpleName()
            ));
        }
    }

    private static boolean isServiceReadyForNetflix(XposedService service) {
        if (service == null) {
            return false;
        }
        try {
            if (service.getApiVersion() < MIN_SUPPORTED_XPOSED_API) {
                return false;
            }
            List<String> scope = service.getScope();
            return scope != null && scope.contains(ScarletConfig.TARGET_PACKAGE);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private GradientDrawable createSwatchDrawable(int fillColor, int strokeColor, int sizePx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(0xFF000000 | (fillColor & 0x00FFFFFF));
        int strokePx = Math.max(1, Math.round(getResources().getDisplayMetrics().density));
        drawable.setStroke(strokePx, strokeColor);
        if (sizePx > 0) {
            drawable.setSize(sizePx, sizePx);
        }
        return drawable;
    }

    private void showSnackbar(String message) {
        Snackbar.make(rootCoordinator, message, Snackbar.LENGTH_SHORT).show();
    }
}
