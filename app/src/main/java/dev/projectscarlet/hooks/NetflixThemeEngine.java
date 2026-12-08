package dev.projectscarlet.hooks;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RoundRectShape;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import dev.projectscarlet.ScarletConfig;
import dev.projectscarlet.theme.ScarletTheme;
import dev.projectscarlet.theme.ScarletThemeCss;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import org.xmlpull.v1.XmlPullParser;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runtime custom theme engine for Netflix 9.93.0 across Jetpack Compose (Hawkins &amp; Pinot)
 * and Android Views/Epoxy/Resources.
 *
 * <p>Covers:
 * <ul>
 *   <li>Hawkins Compose &amp; View color resolvers ({@code o.fDg.e} with {@code o.fDf.c}
 *       anti-double-modulation guard, {@code o.fRG.a/e}) and Android View color loading
 *       ({@code Resources.getColor}, {@code Resources.getColorStateList},
 *       {@code TypedArray.getColor}, {@code TypedArray.getColorStateList},
 *       {@code Resources.Theme.resolveAttribute}).</li>
 *   <li>Real Compose &amp; View shape/border/spacing primitives: {@code o.Wr.e} / {@code o.Wx},
 *       {@code o.Gl.<init>} / {@code o.Ge} / {@code o.Gj}, {@code o.NA$i.<init>},
 *       {@code o.OT.<init>}, {@code o.Pa.<init>}, {@code o.dSM.getOutline},
 *       {@code o.gTY.getOutline}, {@code o.gUO.getOutline}, {@code o.gUi.c},
 *       {@code GradientDrawable} corners/strokes/inflate, {@code o.gTJ.<init>} ripple mask,
 *       and Epoxy {@code o.bXm.getItemOffsets}.</li>
 *   <li>Compose &amp; View typography ({@code o.fDL.a}, {@code o.fRJ.e}, {@code o.gTW.<init>})
 *       with idempotent baseline tracking so live preview updates never compound.</li>
 *   <li>Strict pure-black ({@code #FF000000}) video letterboxing protection on
 *       {@code PlayerActivity}, {@code o.ngu}, {@code o.mao}, {@code o.jfT}, {@code o.jfX},
 *       and player root {@code 0x7f0b00a8}.</li>
 *   <li>In-Netflix Live Preview Mode driven by Compose Snapshot MutableState recomposition
 *       ({@code o.ayz.d}/{@code o.ayw.a}), active View tree invalidation, and a collapsible
 *       interactive Floating Preview Panel guarded against self-hooking.</li>
 * </ul>
 *
 * <p>Never touches DRM, Widevine, playback pipelines, or anti-tamper code. Fails closed
 * on unknown Netflix builds or core reflection signature mismatches.
 */
public final class NetflixThemeEngine {
    private static final String TAG = "ProjectScarlet";
    private static final String PREVIEW_HUD_TAG = "scarlet_preview_hud_v2";
    private static final String MANAGER_PACKAGE = "dev.projectscarlet";
    private static final String THEME_EDITOR_ACTIVITY = "dev.projectscarlet.ThemeEditorActivity";
    private static final long TEXT_UNIT_TYPE_MASK = 0xFF00000000L;
    private static final long TEXT_UNIT_TYPE_SP = 0x100000000L;
    private static final int TEXT_STYLE_KEEP_ALL_MASK = 0xFFFFFF;
    private static final int TEXT_STYLE_MASK_FONT_SIZE = 2;
    private static final int TEXT_STYLE_MASK_FONT_WEIGHT = 4;
    private static final int TEXT_STYLE_MASK_FONT_FAMILY = 32;
    private static final int TEXT_STYLE_MASK_LETTER_SPACING = 128;
    private static final int TEXT_STYLE_MASK_LINE_HEIGHT = 131072;
    private static final int APP_COLOR_RES_MASK = 0xFFFF0000;
    private static final int APP_COLOR_RES_PREFIX = 0x7F060000;
    private static final int APP_ATTR_RES_PREFIX = 0x7F040000;
    private static final float GRADIENT_PILL_GUARD_PX = 999.0f;
    private static final float COMPOSE_CIRCLE_GUARD_DP = 9999.0f;

    // Core Hawkins classes (classes2.dex)
    static final String TOKEN_CLASS = "com.netflix.hawkins.consumer.tokens.Token";
    static final String TOKEN_COLOR_CLASS = "com.netflix.hawkins.consumer.tokens.Token$a";
    static final String TOKEN_DIMEN_CLASS = "com.netflix.hawkins.consumer.tokens.Token$c";
    static final String TOKEN_TYPOGRAPHY_CLASS = "com.netflix.hawkins.consumer.tokens.Token$d";
    static final String APPEARANCE_CLASS = "com.netflix.hawkins.consumer.tokens.Appearance";
    static final String COMPOSE_RESOLVER_CLASS = "o.fDg";
    static final String COMPOSE_COLOR_MAP_BUILDER_CLASS = "o.fDf";
    static final String COMPOSE_FUNCTION3_CLASS = "o.pcc";
    static final String COMPOSE_COMPOSER_CLASS = "o.avO";
    static final String VIEW_RESOLVER_CLASS = "o.fRG";
    static final String TOKEN_NAME_METHOD = "d";
    static final String COMPOSE_RESOLVE_METHOD = "e";
    static final String VIEW_RESOLVE_DARK_METHOD = "a";
    static final String VIEW_RESOLVE_APPEARANCE_METHOD = "e";

    // Letterboxing protection targets (classes3.dex / classes4.dex / classes6.dex)
    static final String PLAYER_ACTIVITY_CLASS = "com.netflix.mediaclient.ui.player.PlayerActivity";
    static final String NON_MEMBER_PLAYER_ACTIVITY_CLASS = "o.ngu";
    static final String LIGHTBOX_ACTIVITY_CLASS = "o.mao";
    static final String NETFLIX_ACTIVITY_CLASS =
            "com.netflix.mediaclient.android.activity.NetflixActivity";
    static final String PLAYLIST_VIDEO_VIEW_CLASS = "o.jfT";
    static final String SIMPLE_VIDEO_VIEW_CLASS = "o.jfX";
    static final int PLAYER_FRAGMENT_ROOT_ID = 0x7f0b00a8;
    static final int PLAYLIST_VIDEO_VIEW_ID = 0x7f0b05f3;
    static final int LETTERBOX_COLOR = 0xFF000000;

    // Verified Compose primitive & Hawkins targets (classes.dex / classes2.dex / classes5.dex)
    static final String COMPOSE_DIMEN_RESOLVER_CLASS = "o.fDl";
    static final String COMPOSE_DP_CORNER_SIZE_CLASS = "o.Wr";
    static final String COMPOSE_DENSITY_CLASS = "o.bbi";
    static final String COMPOSE_ROUNDED_SHAPE_FACTORY_CLASS = "o.Wx";
    static final String COMPOSE_BORDER_ELEMENT_CLASS = "o.Gl";
    static final String COMPOSE_BORDER_FACTORY_CLASS = "o.Ge";
    static final String COMPOSE_BORDER_STROKE_FACTORY_CLASS = "o.Gj";
    static final String COMPOSE_MODIFIER_CLASS = "o.aDv";
    static final String COMPOSE_BRUSH_CLASS = "o.aGX";
    static final String COMPOSE_SHAPE_CLASS = "o.aHO";
    static final String COMPOSE_ARRANGEMENT_SPACED_CLASS = "o.NA$i";
    static final String COMPOSE_ARRANGEMENT_ALIGN_CLASS = "o.NA$f";
    static final String COMPOSE_PADDING_ELEMENT_CLASS = "o.OT";
    static final String COMPOSE_FUNCTION1_CLASS = "o.pbN";
    static final String COMPOSE_PADDING_VALUES_CLASS = "o.Pa";

    // Verified Android View & Epoxy targets (classes.dex / classes2.dex / classes3.dex)
    static final String VIEW_OUTLINE_PROVIDER_DSM_CLASS = "o.dSM";
    static final String VIEW_OUTLINE_PROVIDER_GTY_CLASS = "o.gTY";
    static final String VIEW_OUTLINE_PROVIDER_GUO_CLASS = "o.gUO";
    static final String VIEW_IMAGE_BORDER_DRAWABLE_CLASS = "o.gUi";
    static final String BUTTON_DRAWABLE_CLASS = "o.gTJ";
    static final String BUTTON_ATTRIBUTES_CLASS = "o.gTG";
    static final String BUTTON_VIEW_CLASS = "o.gTZ";
    static final String EPOXY_SPACING_DECORATOR_CLASS = "o.bXm";
    static final String RECYCLER_VIEW_CLASS = "androidx.recyclerview.widget.RecyclerView";
    static final String NETFLIX_TEXT_VIEW_CLASS = "o.gTW";

    // Typography & Snapshot targets
    static final String COMPOSE_TYPOGRAPHY_RESOLVER_CLASS = "o.fDL";
    static final String COMPOSE_TEXT_STYLE_CLASS = "o.aXn";
    static final String COMPOSE_FONT_WEIGHT_CLASS = "o.aYK";
    static final String COMPOSE_FONT_FAMILY_CLASS = "o.aYy";
    static final String VIEW_TYPOGRAPHY_RESOLVER_CLASS = "o.fRJ";
    static final String SNAPSHOT_STATE_FACTORY_CLASS = "o.ayz";
    static final String SNAPSHOT_STATE_CLASS = "o.ayw";

    private static final int MAX_LOG_EVENTS = 200;

    // Thread-local re-entrancy & self-exclusion guards
    private static final ThreadLocal<Integer> HUD_BUILD_DEPTH =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> HAWKINS_COLOR_MAP_BUILD_DEPTH =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> COLOR_RESOLVE_DEPTH =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> GRADIENT_INFLATE_DEPTH =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<boolean[]> GRADIENT_INFLATE_FLAGS =
            new ThreadLocal<>();

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final String apkPath;
    private final AtomicLong eventCounter = new AtomicLong();
    private final AtomicInteger snapshotVersion = new AtomicInteger();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    // Weak baseline maps for idempotent live View updates (never leak Views/Drawables)
    private final Map<Object, GuiBaseline> gUiBaselines =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<TextView, Float> baseTextSizesPx =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<TextView, Typeface> baseTypefaces =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final String PREVIEW_LOCAL_PREFS = "scarlet_preview_state";
    private static final String KEY_DISMISSED_PREVIEW_NONCE = "dismissed_preview_nonce";

    private volatile boolean enabled;
    private volatile boolean debugLogging;
    private volatile NetflixMappingProfile mappingProfile;
    private volatile boolean profileExplicitlySet;
    private volatile ScarletTheme savedTheme = ScarletTheme.defaultTheme();
    private volatile boolean previewActive;
    private volatile ScarletTheme previewTheme;
    private volatile long previewNonce;
    private volatile long dismissedPreviewNonce = -1L;
    private volatile boolean dismissedNonceLoaded;
    private volatile String previewToken = "";
    private volatile boolean previewPanelExpanded;
    private volatile boolean hudSliderDragging;
    private volatile WeakReference<Activity> currentActivityRef = new WeakReference<>(null);

    private boolean installed;
    private TokenNameAccessor tokenColorNameAccessor;
    private TokenNameAccessor tokenDimenNameAccessor;
    private Object lightAppearance;

    // Player activity reflection handles
    private Class<?> playerActivityClass;
    private Class<?> nonMemberPlayerActivityClass;
    private Class<?> lightboxActivityClass;
    private Class<?> netflixActivityClass;
    private Method isPlayerActivityMethod;

    // Compose snapshot state handles for live recomposition
    private Object composeRevisionState;
    private Method snapshotGetMethod;
    private Method snapshotSetMethod;

    // Compose corner size (o.Wr) reflection handle
    private Field dpCornerSizeField;

    // View outline & border reflection handles
    private Class<?> dsmOutlineClass;
    private Field dsmRadiusField;
    private Field dsmClipBottomField;
    private Field dsmRectField;

    private Class<?> gtyOutlineClass;
    private Field gtyButtonField;
    private Field gtyRectField;
    private Field gtzAttrsField;

    private Class<?> guoOutlineClass;
    private Field guoRadiusField;

    private Class<?> gUiDrawableClass;
    private Field gUiRadiiField;
    private Field gUiStrokeWidthField;
    private Field gUiStrokeColorField;
    private Method gUiUpdatePathsMethod;

    // Legacy button (o.gTG) reflection handles
    private Field buttonCornerRadiusField;
    private Field buttonBorderlessField;

    // Epoxy RecyclerView & NetflixTextView live invalidation handles
    private Class<?> recyclerViewClass;
    private Method recyclerViewInvalidateDecorationsMethod;
    private Class<?> netflixTextViewClass;

    // Compose TextStyle (o.aXn) reflection handles
    private Field textStyleSpanField;
    private Field textStyleParagraphField;
    private Field spanFontSizeField;
    private Field spanFontWeightField;
    private Field fontWeightValueField;
    private Field paragraphLineHeightField;
    private Constructor<?> fontWeightConstructor;
    private Method textStyleCopyMethod;
    private Object composeFontDefault;
    private Object composeFontSansSerif;
    private Object composeFontSerif;
    private Object composeFontMonospace;
    private Object composeFontCursive;

    NetflixThemeEngine(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    NetflixThemeEngine(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private NetflixThemeEngine(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile,
            boolean profileExplicitlySet
    ) {
        this.module = module;
        this.classLoader = classLoader;
        this.apkPath = apkPath;
        this.mappingProfile = profile;
        this.profileExplicitlySet = profileExplicitlySet;
    }

    void setDebugLogging(boolean debugLogging) {
        this.debugLogging = debugLogging;
    }

    synchronized void setMappingProfile(NetflixMappingProfile profile) {
        this.mappingProfile = profile;
        this.profileExplicitlySet = true;
        if (enabled && !installed && profile != null) {
            install();
            if (installed) {
                notifyThemeChanged(true);
            }
        } else if (installed && profile != null) {
            notifyThemeChanged(false);
        }
    }

    private NetflixMappingProfile resolveActiveProfile() {
        NetflixMappingProfile current = mappingProfile;
        if (current != null) {
            return current;
        }
        if (profileExplicitlySet) {
            return null;
        }
        return NetflixBuildRegistry.resolveForApk(apkPath, null).profile;
    }

    private NetflixMappingProfile currentProfileOrDefault() {
        NetflixMappingProfile current = mappingProfile;
        return current != null ? current : NetflixBuildRegistry.getDefaultBuiltInProfile();
    }

    void setThemeCss(String css) {
        ScarletTheme parsed = parseCssSafely(css);
        boolean changed = !parsed.equals(savedTheme);
        savedTheme = parsed;
        if (changed && enabled && !previewActive) {
            notifyThemeChanged(true);
        }
    }

    void setPreviewState(boolean active, String css, long nonce, String token) {
        if (active && nonce > 0L && nonce == dismissedPreviewNonce) {
            active = false;
        }
        boolean wasActive = previewActive;
        long previousNonce = previewNonce;
        ScarletTheme nextPreview = active ? parseCssSafely(css) : null;
        boolean themeChanged = active && !nextPreview.equals(previewTheme);

        previewToken = token != null ? token : "";
        previewTheme = nextPreview;
        previewNonce = nonce;
        previewActive = active;
        if (!active) {
            previewPanelExpanded = false;
            hudSliderDragging = false;
        }

        if (wasActive != active || themeChanged || (active && nonce != previousNonce)) {
            notifyThemeChanged(true);
        }
    }

    private void ensureDismissedPreviewNonceLoaded(Context context) {
        if (dismissedNonceLoaded || context == null) {
            return;
        }
        try {
            SharedPreferences local = context.getApplicationContext()
                    .getSharedPreferences(PREVIEW_LOCAL_PREFS, Context.MODE_PRIVATE);
            dismissedPreviewNonce = local.getLong(KEY_DISMISSED_PREVIEW_NONCE, -1L);
            dismissedNonceLoaded = true;
        } catch (Throwable ignored) {
            // Never disrupt Netflix activity lifecycle.
        }
    }

    private void recordDismissedPreviewNonce(Context context, long nonce) {
        if (nonce <= 0L) {
            return;
        }
        dismissedPreviewNonce = nonce;
        dismissedNonceLoaded = true;
        if (context == null) {
            return;
        }
        try {
            context.getApplicationContext()
                    .getSharedPreferences(PREVIEW_LOCAL_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_DISMISSED_PREVIEW_NONCE, nonce)
                    .commit();
        } catch (Throwable ignored) {
            // Best-effort local persistence.
        }
    }

    ScarletTheme effectiveTheme() {
        if (previewActive) {
            ScarletTheme draft = previewTheme;
            return draft != null ? draft : ScarletTheme.defaultTheme();
        }
        if (!enabled) {
            return null;
        }
        ScarletTheme theme = savedTheme;
        return theme != null ? theme : ScarletTheme.defaultTheme();
    }

    synchronized void enable() {
        boolean wasEnabled = enabled;
        enabled = true;
        if (!installed) {
            install();
        }
        if (!wasEnabled || installed) {
            notifyThemeChanged(true);
        }
    }

    synchronized void disable() {
        enabled = false;
        previewActive = false;
        previewTheme = null;
        previewToken = "";
        previewPanelExpanded = false;
        hudSliderDragging = false;
        notifyThemeChanged(true);
        for (XposedInterface.HookHandle handle : handles) {
            try {
                handle.unhook();
            } catch (Throwable error) {
                logDebug(Log.WARN, "Could not unhook theme engine handle: "
                        + error.getClass().getSimpleName());
            }
        }
        handles.clear();
        installed = false;
    }

    // -------------------------------------------------------------------------
    // Pure-Java policy helpers (safe for JVM unit tests without Android runtime)
    // -------------------------------------------------------------------------

    /**
     * Pure-Java classifier identifying Netflix fullscreen video/media player activity classes
     * whose window and letterboxing bars must remain locked to pure black ({@code #FF000000}).
     */
    public static boolean isVideoPlayerClassName(String className) {
        return isVideoPlayerClassName(className, NetflixBuildRegistry.getDefaultBuiltInProfile());
    }

    /**
     * Profile-aware pure-Java classifier identifying Netflix fullscreen video/media player
     * activity classes using the supplied {@link NetflixMappingProfile}.
     */
    public static boolean isVideoPlayerClassName(
            String className,
            NetflixMappingProfile profile
    ) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        NetflixMappingProfile effective = profile != null
                ? profile
                : NetflixBuildRegistry.getDefaultBuiltInProfile();
        String playerAct = effective.symbolOrDefault(
                NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, PLAYER_ACTIVITY_CLASS);
        String overlayHost = effective.symbolOrDefault(
                NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS,
                NON_MEMBER_PLAYER_ACTIVITY_CLASS);
        String auxHost = effective.symbolOrDefault(
                NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, LIGHTBOX_ACTIVITY_CLASS);
        return playerAct.equals(className)
                || overlayHost.equals(className)
                || auxHost.equals(className)
                || className.endsWith(".PlayerActivity")
                || className.endsWith(".NonMemberPlayerActivity")
                || className.endsWith(".LightBoxActivity");
    }

    /**
     * Resolves the window background color for an activity class. Fullscreen video players
     * always return {@link #LETTERBOX_COLOR} ({@code #FF000000}) regardless of theme palette.
     */
    public static int resolveWindowBackgroundColor(String activityClassName, ScarletTheme theme) {
        return resolveWindowBackgroundColor(
                activityClassName, theme, NetflixBuildRegistry.getDefaultBuiltInProfile());
    }

    /** Profile-aware overload of {@link #resolveWindowBackgroundColor(String, ScarletTheme)}. */
    public static int resolveWindowBackgroundColor(
            String activityClassName,
            ScarletTheme theme,
            NetflixMappingProfile profile
    ) {
        if (isVideoPlayerClassName(activityClassName, profile) || theme == null) {
            return LETTERBOX_COLOR;
        }
        return theme.colors.background;
    }

    /**
     * Guards {@code PlayerFragment} root ({@code 0x7f0b00a8}) against themed {@code setBackgroundColor}
     * calls, locking it to {@code #FF000000}.
     */
    public static int resolvePlayerRootBackgroundColor(
            int viewId,
            String activityClassName,
            int requestedColor
    ) {
        return resolvePlayerRootBackgroundColor(
                viewId,
                activityClassName,
                requestedColor,
                NetflixBuildRegistry.getDefaultBuiltInProfile()
        );
    }

    /** Profile-aware overload of {@link #resolvePlayerRootBackgroundColor(int, String, int)}. */
    public static int resolvePlayerRootBackgroundColor(
            int viewId,
            String activityClassName,
            int requestedColor,
            NetflixMappingProfile profile
    ) {
        NetflixMappingProfile effective = profile != null
                ? profile
                : NetflixBuildRegistry.getDefaultBuiltInProfile();
        if (viewId == effective.playerRootViewId
                && isVideoPlayerClassName(activityClassName, effective)) {
            return LETTERBOX_COLOR;
        }
        return requestedColor;
    }

    /**
     * Returns {@code true} when a {@link ColorStateList} resource can be safely remapped
     * without breaking multi-state XML selectors (must be single-state {@code 0x7f06xxxx}).
     */
    public static boolean shouldRemapColorStateList(int resId, boolean isStateful) {
        return !isStateful && (resId & APP_COLOR_RES_MASK) == APP_COLOR_RES_PREFIX;
    }

    /**
     * Scales a Compose {@code DpCornerSize.toPx} pixel result proportionally using
     * {@link ScarletTheme#resolveCornerRadiusDp(float)}, preserving zero and circular radii.
     */
    public static float resolveComposeCornerPx(
            float originalPx,
            float originalDp,
            ScarletTheme theme
    ) {
        if (theme == null
                || Float.isNaN(originalPx) || Float.isInfinite(originalPx)
                || Float.isNaN(originalDp) || Float.isInfinite(originalDp)
                || originalDp <= 0.0f
                || originalDp >= COMPOSE_CIRCLE_GUARD_DP
                || theme.shapes.cornerRadiusScale
                        == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
            return originalPx;
        }
        float scaledDp = theme.resolveCornerRadiusDp(originalDp);
        if (Float.compare(scaledDp, originalDp) == 0) {
            return originalPx;
        }
        return originalPx * (scaledDp / originalDp);
    }

    /**
     * Returns {@code true} when a {@link GradientDrawable} corner pixel radius should be scaled
     * (positive finite radii below the pill/circle guard {@code 999px}).
     */
    public static boolean shouldScaleGradientCornerPx(float radiusPx) {
        return !Float.isNaN(radiusPx)
                && !Float.isInfinite(radiusPx)
                && radiusPx > 0.0f
                && radiusPx < GRADIENT_PILL_GUARD_PX;
    }

    // -------------------------------------------------------------------------
    // Hook installation
    // -------------------------------------------------------------------------

    private ScarletTheme parseCssSafely(String css) {
        try {
            ScarletThemeCss.ParseResult result = ScarletThemeCss.parse(css);
            if (!result.isValid()) {
                logDebug(Log.WARN, "Theme CSS had parse errors (" + result.errors.size()
                        + "); applying parsed fallback.");
            }
            return result.theme;
        } catch (Throwable error) {
            logDebug(Log.WARN, "Theme CSS parse failed: " + error.getClass().getSimpleName());
            return ScarletTheme.defaultTheme();
        }
    }

    private void install() {
        NetflixMappingProfile profile = resolveActiveProfile();
        if (profile == null) {
            logDebug(Log.WARN,
                    "Theme engine refused: Netflix build has no verified mapping profile.");
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            // Core Hawkins color verification (fail closed if any mapped symbol mismatches).
            // Types (Token$Color, Appearance, Composer) are derived dynamically from the
            // profile's mapped resolver signatures so R8 full-mode obfuscation (Netflix 9.94.0+)
            // works identically to unobfuscated builds (Netflix 9.93.0).
            String composeResolverName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS);
            String composeResolveMethodName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD);
            String viewResolverName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS);
            String viewResolveSingleName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE);
            String viewResolveMultiName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI);

            Class<?> composeResolverClass = Class.forName(composeResolverName, false, classLoader);
            Class<?> viewResolverClass = Class.forName(viewResolverName, false, classLoader);

            Method viewResolveDark = findViewColorDarkResolver(
                    viewResolverClass, viewResolveSingleName);
            Class<?> tokenColorClass = viewResolveDark.getParameterTypes()[0];

            Method viewResolveAppearance = findViewColorAppearanceResolver(
                    viewResolverClass, viewResolveMultiName, tokenColorClass);
            Class<?> appearanceClass = viewResolveAppearance.getParameterTypes()[1];

            TokenNameAccessor colorAccessor = resolveTokenNameAccessor(tokenColorClass);
            if (colorAccessor == null) {
                throw new NoSuchMethodException(
                        "Missing token name accessor on " + tokenColorClass.getName());
            }
            tokenColorNameAccessor = colorAccessor;
            lightAppearance = resolveLightAppearance(appearanceClass);

            Method composeResolve = findComposeColorResolver(
                    composeResolverClass, composeResolveMethodName, tokenColorClass);
            if (composeResolve.getReturnType() != long.class) {
                throw new NoSuchMethodException(
                        "Unexpected return type for " + composeResolverName + "."
                                + composeResolveMethodName);
            }
            Class<?> composerClass = composeResolve.getParameterTypes()[1];

            initPlayerActivityReflection(profile);
            initComposeSnapshotState(profile);

            // 0. Guard Hawkins color map builder so cached maps receive raw colors (prevents alpha squaring)
            installHawkinsColorMapGuard(pending, profile, composerClass);

            // 1. Hawkins Compose central color resolver: o.fDg.e(Token$a, o.avO) : long
            pending.add(module.hook(composeResolve).intercept(chain -> {
                if (HAWKINS_COLOR_MAP_BUILD_DEPTH.get() > 0 || isInsideScarletHud()) {
                    return chain.proceed();
                }
                touchSnapshotState();
                int depth = COLOR_RESOLVE_DEPTH.get();
                COLOR_RESOLVE_DEPTH.set(depth + 1);
                try {
                    Object result = chain.proceed();
                    if (depth > 0) {
                        return result;
                    }
                    ScarletTheme theme = effectiveTheme();
                    if (theme == null || !(result instanceof Long)) {
                        return result;
                    }
                    long colorLong = (Long) result;
                    if ((colorLong & 63L) != 0L) {
                        return result;
                    }
                    String tokenName = readTokenName(chain.getArgs().get(0));
                    if (tokenName == null) {
                        return result;
                    }
                    int originalArgb = (int) (colorLong >>> 32);
                    Integer mapped = theme.resolveHawkinsToken(
                            tokenName, originalArgb, !isVideoPlayerResumed());
                    if (mapped == null || mapped == originalArgb) {
                        return result;
                    }
                    logBounded("compose token=" + tokenName);
                    return ((long) mapped) << 32;
                } finally {
                    COLOR_RESOLVE_DEPTH.set(depth);
                }
            }));

            // 2a. Hawkins View/ColorInt dark resolver: o.fRG.a(Token$a) : int
            pending.add(module.hook(viewResolveDark).intercept(chain -> {
                Object result = chain.proceed();
                if (isInsideScarletHud()) {
                    return result;
                }
                ScarletTheme theme = effectiveTheme();
                if (theme == null || !(result instanceof Integer)) {
                    return result;
                }
                String tokenName = readTokenName(chain.getArgs().get(0));
                if (tokenName == null) {
                    return result;
                }
                int originalArgb = (Integer) result;
                Integer mapped = theme.resolveHawkinsToken(
                        tokenName, originalArgb, !isVideoPlayerResumed());
                if (mapped == null || mapped == originalArgb) {
                    return result;
                }
                logBounded("view_dark token=" + tokenName);
                return mapped;
            }));

            // 2b. Hawkins View/ColorInt appearance resolver: o.fRG.e(Token$a, Appearance, int) : int
            pending.add(module.hook(viewResolveAppearance).intercept(chain -> {
                Object result = chain.proceed();
                if (isInsideScarletHud()) {
                    return result;
                }
                ScarletTheme theme = effectiveTheme();
                if (theme == null || !(result instanceof Integer)) {
                    return result;
                }
                Object appearance = chain.getArgs().get(1);
                Object flagsObj = chain.getArgs().get(2);
                int flags = (flagsObj instanceof Integer) ? (Integer) flagsObj : 0;
                if ((flags & 1) == 0 && lightAppearance != null && appearance == lightAppearance) {
                    return result;
                }
                String tokenName = readTokenName(chain.getArgs().get(0));
                if (tokenName == null) {
                    return result;
                }
                int originalArgb = (Integer) result;
                Integer mapped = theme.resolveHawkinsToken(
                        tokenName, originalArgb, !isVideoPlayerResumed());
                if (mapped == null || mapped == originalArgb) {
                    return result;
                }
                logBounded("view_appearance token=" + tokenName);
                return mapped;
            }));

            // 3. Android View/Resources/TypedArray/Theme attribute color hooks
            installAndroidViewColorHooks(pending);

            // 4. Activity window background, player letterbox lock, and Floating Preview Panel
            Method activityOnResume = Activity.class.getDeclaredMethod("onResume");
            pending.add(module.hook(activityOnResume).intercept(chain -> {
                Object result = chain.proceed();
                Object target = chain.getThisObject();
                if (target instanceof Activity) {
                    Activity activity = (Activity) target;
                    currentActivityRef = new WeakReference<>(activity);
                    ScarletTheme theme = effectiveTheme();
                    if (theme != null) {
                        applyActivityWindowTheme(activity, theme);
                    }
                    syncPreviewHud(activity, false);
                }
                return result;
            }));

            Method activityOnWindowFocusChanged = Activity.class.getDeclaredMethod(
                    "onWindowFocusChanged",
                    boolean.class
            );
            pending.add(module.hook(activityOnWindowFocusChanged).intercept(chain -> {
                Object result = chain.proceed();
                Object target = chain.getThisObject();
                Object hasFocus = chain.getArgs().get(0);
                if (target instanceof Activity && Boolean.TRUE.equals(hasFocus)) {
                    Activity activity = (Activity) target;
                    ScarletTheme theme = effectiveTheme();
                    if (theme != null && isVideoPlayerActivity(activity)) {
                        applyActivityWindowTheme(activity, theme);
                    }
                    syncPreviewHud(activity, false);
                }
                return result;
            }));

            // 5. Safeguard on PlayerFragment root (profile.playerRootViewId)
            Method setBackgroundColor = View.class.getDeclaredMethod("setBackgroundColor", int.class);
            pending.add(module.hook(setBackgroundColor).intercept(chain -> {
                Object target = chain.getThisObject();
                if (!(target instanceof View)) {
                    return chain.proceed();
                }
                View view = (View) target;
                int expectedRootId = currentProfileOrDefault().playerRootViewId;
                if (view.getId() != expectedRootId) {
                    return chain.proceed();
                }
                if (effectiveTheme() != null && isVideoPlayerContext(view.getContext())) {
                    logBounded("letterbox_guard root=0x" + Integer.toHexString(expectedRootId));
                    return chain.proceed(new Object[]{LETTERBOX_COLOR});
                }
                return chain.proceed();
            }));

            // Secondary fail-safe hooks (letterbox containers, Compose & View shapes/borders/spacing/typography)
            installLetterboxVideoContainerHooks(pending, profile);
            installDimensionHooks(pending, profile, composerClass);
            installComposeShapeAndBorderHooks(pending, profile);
            installComposeSpacingHooks(pending, profile);
            installViewShapeAndBorderHooks(pending, profile);
            installEpoxySpacingHooks(pending, profile);
            installTypographyHooks(pending, profile, composerClass);

            handles.addAll(pending);
            installed = true;
            logDebug(Log.INFO, "Netflix theme engine installed (" + handles.size()
                    + " hooks, Netflix " + profile.versionName + ").");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed; never leave partial hooks installed.
                }
            }
            safeLog(Log.ERROR, "Theme engine installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installHawkinsColorMapGuard(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile,
            Class<?> composerClass
    ) {
        try {
            String mapBuilderName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS);
            String mapMethodName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD);
            Class<?> mapBuilderClass = Class.forName(mapBuilderName, false, classLoader);
            Method buildMap = findMethodByNameAndSuffix(
                    mapBuilderClass, mapMethodName, 3, composerClass, int.class);
            pending.add(module.hook(buildMap).intercept(chain -> {
                int depth = HAWKINS_COLOR_MAP_BUILD_DEPTH.get();
                HAWKINS_COLOR_MAP_BUILD_DEPTH.set(depth + 1);
                try {
                    return chain.proceed();
                } finally {
                    HAWKINS_COLOR_MAP_BUILD_DEPTH.set(depth);
                }
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Hawkins color map guard skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installAndroidViewColorHooks(List<XposedInterface.HookHandle> pending)
            throws NoSuchMethodException {
        Method getColorWithTheme = Resources.class.getDeclaredMethod(
                "getColor",
                int.class,
                Resources.Theme.class
        );
        pending.add(module.hook(getColorWithTheme).intercept(chain -> {
            Object result = chain.proceed();
            return interceptResourceColor(chain.getArgs().get(0), result);
        }));

        Method getColorLegacy = Resources.class.getDeclaredMethod("getColor", int.class);
        pending.add(module.hook(getColorLegacy).intercept(chain -> {
            Object result = chain.proceed();
            return interceptResourceColor(chain.getArgs().get(0), result);
        }));

        try {
            Method getCslWithTheme = Resources.class.getDeclaredMethod(
                    "getColorStateList", int.class, Resources.Theme.class);
            pending.add(module.hook(getCslWithTheme).intercept(chain -> {
                Object result = chain.proceed();
                return interceptResourceColorStateList(chain.getArgs().get(0), result);
            }));

            Method getCslLegacy = Resources.class.getDeclaredMethod(
                    "getColorStateList", int.class);
            pending.add(module.hook(getCslLegacy).intercept(chain -> {
                Object result = chain.proceed();
                return interceptResourceColorStateList(chain.getArgs().get(0), result);
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Resources.getColorStateList hooks skipped: "
                    + error.getClass().getSimpleName());
        }

        try {
            Method taGetColor = TypedArray.class.getDeclaredMethod(
                    "getColor", int.class, int.class);
            pending.add(module.hook(taGetColor).intercept(chain -> {
                Object result = chain.proceed();
                if (isInsideScarletHud() || COLOR_RESOLVE_DEPTH.get() > 0) {
                    return result;
                }
                ScarletTheme theme = effectiveTheme();
                Object target = chain.getThisObject();
                Object indexObj = chain.getArgs().get(0);
                if (theme == null
                        || !(target instanceof TypedArray)
                        || !(indexObj instanceof Integer)
                        || !(result instanceof Integer)) {
                    return result;
                }
                int depth = COLOR_RESOLVE_DEPTH.get();
                COLOR_RESOLVE_DEPTH.set(depth + 1);
                try {
                    TypedArray ta = (TypedArray) target;
                    int resId = ta.getResourceId((Integer) indexObj, 0);
                    if ((resId & APP_COLOR_RES_MASK) != APP_COLOR_RES_PREFIX) {
                        return result;
                    }
                    int originalArgb = (Integer) result;
                    Integer mapped = theme.resolveResourceColor(
                            resId,
                            originalArgb,
                            !isVideoPlayerResumed(),
                            currentProfileOrDefault().colorRoles
                    );
                    if (mapped == null || mapped == originalArgb) {
                        return result;
                    }
                    logBounded("ta_color id=0x" + Integer.toHexString(resId));
                    return mapped;
                } catch (Throwable ignored) {
                    return result;
                } finally {
                    COLOR_RESOLVE_DEPTH.set(depth);
                }
            }));

            Method taGetCsl = TypedArray.class.getDeclaredMethod("getColorStateList", int.class);
            pending.add(module.hook(taGetCsl).intercept(chain -> {
                Object result = chain.proceed();
                if (isInsideScarletHud() || COLOR_RESOLVE_DEPTH.get() > 0) {
                    return result;
                }
                ScarletTheme theme = effectiveTheme();
                Object target = chain.getThisObject();
                Object indexObj = chain.getArgs().get(0);
                if (theme == null
                        || !(target instanceof TypedArray)
                        || !(indexObj instanceof Integer)
                        || !(result instanceof ColorStateList)) {
                    return result;
                }
                ColorStateList csl = (ColorStateList) result;
                if (csl.isStateful()) {
                    return result;
                }
                int depth = COLOR_RESOLVE_DEPTH.get();
                COLOR_RESOLVE_DEPTH.set(depth + 1);
                try {
                    TypedArray ta = (TypedArray) target;
                    int resId = ta.getResourceId((Integer) indexObj, 0);
                    if (!shouldRemapColorStateList(resId, false)) {
                        return result;
                    }
                    int defaultColor = csl.getDefaultColor();
                    Integer mapped = theme.resolveResourceColor(
                            resId,
                            defaultColor,
                            !isVideoPlayerResumed(),
                            currentProfileOrDefault().colorRoles
                    );
                    if (mapped == null || mapped == defaultColor) {
                        return result;
                    }
                    logBounded("ta_csl id=0x" + Integer.toHexString(resId));
                    return ColorStateList.valueOf(mapped);
                } catch (Throwable ignored) {
                    return result;
                } finally {
                    COLOR_RESOLVE_DEPTH.set(depth);
                }
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional TypedArray color hooks skipped: "
                    + error.getClass().getSimpleName());
        }

        try {
            Method resolveAttr = Resources.Theme.class.getDeclaredMethod(
                    "resolveAttribute", int.class, TypedValue.class, boolean.class);
            pending.add(module.hook(resolveAttr).intercept(chain -> {
                Object result = chain.proceed();
                if (!Boolean.TRUE.equals(result)
                        || isInsideScarletHud()
                        || COLOR_RESOLVE_DEPTH.get() > 0) {
                    return result;
                }
                ScarletTheme theme = effectiveTheme();
                Object outObj = chain.getArgs().get(1);
                Object attrIdObj = chain.getArgs().get(0);
                if (theme == null || !(outObj instanceof TypedValue)) {
                    return result;
                }
                TypedValue outValue = (TypedValue) outObj;
                if (outValue.type < TypedValue.TYPE_FIRST_COLOR_INT
                        || outValue.type > TypedValue.TYPE_LAST_COLOR_INT) {
                    return result;
                }
                int depth = COLOR_RESOLVE_DEPTH.get();
                COLOR_RESOLVE_DEPTH.set(depth + 1);
                try {
                    int originalArgb = outValue.data;
                    Integer mapped = null;
                    if (outValue.resourceId != 0) {
                        mapped = theme.resolveResourceColor(
                                outValue.resourceId,
                                originalArgb,
                                !isVideoPlayerResumed(),
                                currentProfileOrDefault().colorRoles
                        );
                    } else if (attrIdObj instanceof Integer
                            && (((Integer) attrIdObj) & APP_COLOR_RES_MASK) == APP_ATTR_RES_PREFIX
                            && ScarletTheme.isNetflixBrandRedRgb(originalArgb)) {
                        mapped = ScarletTheme.preserveAlpha(originalArgb, theme.colors.accent);
                    }
                    if (mapped != null && mapped != originalArgb) {
                        outValue.data = mapped;
                        logBounded("theme_attr res=0x" + Integer.toHexString(outValue.resourceId));
                    }
                } finally {
                    COLOR_RESOLVE_DEPTH.set(depth);
                }
                return result;
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Resources.Theme.resolveAttribute hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installLetterboxVideoContainerHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile
    ) {
        // PlaylistVideoView.onAttachedToWindow() -> enforce Color.BLACK
        try {
            Class<?> playlistVideoViewClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS),
                    false,
                    classLoader
            );
            Method onAttached = playlistVideoViewClass.getDeclaredMethod("onAttachedToWindow");
            pending.add(module.hook(onAttached).intercept(chain -> {
                Object result = chain.proceed();
                if (effectiveTheme() != null && chain.getThisObject() instanceof View) {
                    ((View) chain.getThisObject()).setBackgroundColor(LETTERBOX_COLOR);
                }
                return result;
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional hook playerVideoSurfaceClass.onAttachedToWindow skipped: "
                    + error.getClass().getSimpleName());
        }

        // SimpleVideoView(Context) -> enforce Color.BLACK
        try {
            Class<?> simpleVideoViewClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS),
                    false,
                    classLoader
            );
            Constructor<?> ctor = simpleVideoViewClass.getDeclaredConstructor(Context.class);
            pending.add(module.hook(ctor).intercept(chain -> {
                Object result = chain.proceed();
                if (effectiveTheme() != null && chain.getThisObject() instanceof View) {
                    ((View) chain.getThisObject()).setBackgroundColor(LETTERBOX_COLOR);
                }
                return result;
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional hook playerVideoCanvasClass.<init> skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installDimensionHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile,
            Class<?> composerClass
    ) {
        try {
            Class<?> dimenResolver = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS),
                    false,
                    classLoader
            );
            Method resolveStatic = findSingleArgMethod(
                    dimenResolver,
                    requireSymbol(profile, NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD),
                    float.class
            );
            Class<?> tokenDimenClass = resolveStatic.getParameterTypes()[0];
            Method resolveCompose = findMethodByNameReturnAndSecondParam(
                    dimenResolver,
                    requireSymbol(profile, NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD),
                    float.class,
                    tokenDimenClass,
                    composerClass
            );
            tokenDimenNameAccessor = resolveTokenNameAccessor(tokenDimenClass);

            // Compose Hawkins dimen: ONLY touch snapshot state for live recomposition; real Compose
            // corner/border/spacing scaling happens at corner/border/spacing primitives to guarantee
            // ZERO double-scaling (scale^2)!
            pending.add(module.hook(resolveCompose).intercept(chain -> {
                touchSnapshotState();
                return chain.proceed();
            }));

            // Non-Compose static Hawkins dimen keeps direct dimension scaling for Views.
            pending.add(module.hook(resolveStatic).intercept(chain -> {
                Object result = chain.proceed();
                if (isInsideScarletHud() || isVideoPlayerResumed()) {
                    return result;
                }
                return interceptHawkinsDimension(chain.getArgs().get(0), result);
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Hawkins dimen hooks skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installComposeShapeAndBorderHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile
    ) {
        // 1. Compose DpCornerSize.toPx(long, Density) : float
        try {
            Class<?> dpCornerClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS),
                    false,
                    classLoader
            );
            Field dpField = dpCornerClass.getDeclaredField(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD));
            if (dpField.getType() == float.class) {
                dpField.setAccessible(true);
                dpCornerSizeField = dpField;
                Method toPx = findMethodByNameAndPrefix(
                        dpCornerClass,
                        requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD),
                        float.class,
                        2,
                        long.class
                );
                pending.add(module.hook(toPx).intercept(chain -> {
                    touchSnapshotState();
                    Object result = chain.proceed();
                    ScarletTheme theme = effectiveTheme();
                    if (theme == null
                            || !(result instanceof Float)
                            || isVideoPlayerResumed()
                            || theme.shapes.cornerRadiusScale
                                    == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                        return result;
                    }
                    try {
                        float originalDp = dpCornerSizeField.getFloat(chain.getThisObject());
                        float originalPx = (Float) result;
                        float scaledPx = resolveComposeCornerPx(originalPx, originalDp, theme);
                        if (Float.compare(scaledPx, originalPx) != 0) {
                            return scaledPx;
                        }
                    } catch (Throwable ignored) {
                        // Never disrupt Compose outline rendering.
                    }
                    return result;
                }));
            }
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose corner hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // Touch snapshot state in RoundedCornerShape factory (1-float and 4-float overloads)
        try {
            Class<?> shapeFactory = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS),
                    false,
                    classLoader
            );
            Method roundedAll = findStaticMethodByParams(shapeFactory, "b", float.class);
            Method roundedEach = findStaticMethodByParams(
                    shapeFactory, "d", float.class, float.class, float.class, float.class);
            pending.add(module.hook(roundedAll).intercept(chain -> {
                touchSnapshotState();
                return chain.proceed();
            }));
            pending.add(module.hook(roundedEach).intercept(chain -> {
                touchSnapshotState();
                return chain.proceed();
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose shape factory hooks skipped: "
                    + error.getClass().getSimpleName());
        }

        // 2. Compose BorderModifierNodeElement.<init>(float, Brush, Shape)
        Class<?> discoveredBrushClass = null;
        Class<?> discoveredShapeClass = null;
        try {
            Class<?> borderElemClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS),
                    false,
                    classLoader
            );
            Constructor<?> borderCtor = findConstructorByLeadingParam(
                    borderElemClass, 3, float.class);
            discoveredBrushClass = borderCtor.getParameterTypes()[1];
            discoveredShapeClass = borderCtor.getParameterTypes()[2];
            pending.add(module.hook(borderCtor).intercept(chain -> {
                touchSnapshotState();
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isVideoPlayerResumed()
                        || theme.shapes.borderWidthScale
                                == ScarletTheme.Shapes.DEFAULT_BORDER_WIDTH_SCALE) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                Object widthObj = args.get(0);
                if (!(widthObj instanceof Float)) {
                    return chain.proceed();
                }
                float origDp = (Float) widthObj;
                if (origDp <= 0.0f) {
                    return chain.proceed();
                }
                float scaledDp = theme.resolveBorderWidthDp(origDp);
                if (Float.compare(scaledDp, origDp) == 0) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{scaledDp, args.get(1), args.get(2)});
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose border node hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // Touch snapshot state in Border modifier & BorderStroke factories for live recomposition
        try {
            Class<?> borderFactory = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS),
                    false,
                    classLoader
            );
            if (discoveredBrushClass != null && discoveredShapeClass != null) {
                Method borderBrush = findBorderModifierBrushMethod(
                        borderFactory, discoveredBrushClass, discoveredShapeClass);
                Method borderColor = findBorderModifierColorMethod(
                        borderFactory, discoveredShapeClass);
                if (borderBrush != null) {
                    pending.add(module.hook(borderBrush).intercept(chain -> {
                        touchSnapshotState();
                        return chain.proceed();
                    }));
                }
                if (borderColor != null) {
                    pending.add(module.hook(borderColor).intercept(chain -> {
                        touchSnapshotState();
                        return chain.proceed();
                    }));
                }
            }
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose border modifier hooks skipped: "
                    + error.getClass().getSimpleName());
        }

        try {
            Class<?> strokeFactory = Class.forName(
                    requireSymbol(
                            profile,
                            NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS),
                    false,
                    classLoader
            );
            Method createStroke = findStaticMethodByParams(
                    strokeFactory, "a", long.class, float.class);
            pending.add(module.hook(createStroke).intercept(chain -> {
                touchSnapshotState();
                return chain.proceed();
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose border stroke hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installComposeSpacingHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile
    ) {
        // 1. Arrangement.spacedBy: <init>(float, boolean, Alignment)
        try {
            Class<?> spacedClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS),
                    false,
                    classLoader
            );
            Constructor<?> spacedCtor = findConstructorByLeadingParams(
                    spacedClass, 3, float.class, boolean.class);
            pending.add(module.hook(spacedCtor).intercept(chain -> {
                touchSnapshotState();
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isVideoPlayerResumed()
                        || theme.layout.spacingScale == ScarletTheme.Layout.DEFAULT_SPACING_SCALE) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                Object spaceObj = args.get(0);
                if (!(spaceObj instanceof Float)) {
                    return chain.proceed();
                }
                float origDp = (Float) spaceObj;
                float scaledDp = theme.resolveSpacingDp(origDp);
                if (Float.compare(scaledDp, origDp) == 0) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{scaledDp, args.get(1), args.get(2)});
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose spacedBy hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 2. Modifier.padding: <init>(float, float, float, float, boolean, Function1)
        try {
            Class<?> paddingElemClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS),
                    false,
                    classLoader
            );
            Constructor<?> paddingCtor = findConstructorByLeadingParams(
                    paddingElemClass,
                    6,
                    float.class,
                    float.class,
                    float.class,
                    float.class,
                    boolean.class
            );
            pending.add(module.hook(paddingCtor).intercept(chain -> {
                touchSnapshotState();
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isVideoPlayerResumed()
                        || theme.layout.spacingScale == ScarletTheme.Layout.DEFAULT_SPACING_SCALE) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                float s0 = (Float) args.get(0);
                float s1 = (Float) args.get(1);
                float s2 = (Float) args.get(2);
                float s3 = (Float) args.get(3);
                float n0 = theme.resolveSpacingDp(s0);
                float n1 = theme.resolveSpacingDp(s1);
                float n2 = theme.resolveSpacingDp(s2);
                float n3 = theme.resolveSpacingDp(s3);
                if (Float.compare(n0, s0) == 0
                        && Float.compare(n1, s1) == 0
                        && Float.compare(n2, s2) == 0
                        && Float.compare(n3, s3) == 0) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{n0, n1, n2, n3, args.get(4), args.get(5)});
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose padding element hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 3. PaddingValuesImpl: <init>(float, float, float, float)
        try {
            Class<?> paddingValuesClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS),
                    false,
                    classLoader
            );
            Constructor<?> pvCtor = paddingValuesClass.getDeclaredConstructor(
                    float.class, float.class, float.class, float.class);
            pending.add(module.hook(pvCtor).intercept(chain -> {
                touchSnapshotState();
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isVideoPlayerResumed()
                        || theme.layout.spacingScale == ScarletTheme.Layout.DEFAULT_SPACING_SCALE) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                float s0 = (Float) args.get(0);
                float s1 = (Float) args.get(1);
                float s2 = (Float) args.get(2);
                float s3 = (Float) args.get(3);
                float n0 = theme.resolveSpacingDp(s0);
                float n1 = theme.resolveSpacingDp(s1);
                float n2 = theme.resolveSpacingDp(s2);
                float n3 = theme.resolveSpacingDp(s3);
                if (Float.compare(n0, s0) == 0
                        && Float.compare(n1, s1) == 0
                        && Float.compare(n2, s2) == 0
                        && Float.compare(n3, s3) == 0) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{n0, n1, n2, n3});
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose padding values hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installViewShapeAndBorderHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile
    ) {
        // 1. ViewOutlineProvider.getOutline(View, Outline) -> dynamic live corner radius scaling
        try {
            Class<?> dsmClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS),
                    false,
                    classLoader
            );
            Field radiusF = dsmClass.getDeclaredField(
                    requireSymbol(profile, NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD));
            Field clipBottomF = dsmClass.getDeclaredField(
                    requireSymbol(profile, NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD));
            Field rectF = dsmClass.getDeclaredField(
                    requireSymbol(profile, NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD));
            radiusF.setAccessible(true);
            clipBottomF.setAccessible(true);
            rectF.setAccessible(true);
            dsmOutlineClass = dsmClass;
            dsmRadiusField = radiusF;
            dsmClipBottomField = clipBottomF;
            dsmRectField = rectF;

            Method getOutline = dsmClass.getDeclaredMethod("getOutline", View.class, Outline.class);
            pending.add(module.hook(getOutline).intercept(chain -> {
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isInsideScarletHud()
                        || theme.shapes.cornerRadiusScale
                                == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                    return chain.proceed();
                }
                Object viewObj = chain.getArgs().get(0);
                Object outlineObj = chain.getArgs().get(1);
                if (!(viewObj instanceof View) || !(outlineObj instanceof Outline)) {
                    return chain.proceed();
                }
                View view = (View) viewObj;
                if (isVideoPlayerContext(view.getContext())) {
                    return chain.proceed();
                }
                try {
                    int origRadius = dsmRadiusField.getInt(chain.getThisObject());
                    boolean clipBottom = dsmClipBottomField.getBoolean(chain.getThisObject());
                    Rect rect = (Rect) dsmRectField.get(chain.getThisObject());
                    if (rect == null) {
                        rect = new Rect();
                    }
                    int scaled = theme.resolveViewCornerRadiusPx(origRadius);
                    int bottom = view.getMeasuredHeight() - view.getPaddingBottom();
                    if (clipBottom && scaled > 0) {
                        bottom += scaled;
                    }
                    rect.set(
                            view.getPaddingLeft(),
                            view.getPaddingTop(),
                            view.getMeasuredWidth() - view.getPaddingRight(),
                            bottom
                    );
                    Outline outline = (Outline) outlineObj;
                    if (scaled <= 0) {
                        outline.setRect(rect);
                    } else {
                        outline.setRoundRect(rect, scaled);
                    }
                    return null;
                } catch (Throwable ignored) {
                    return chain.proceed();
                }
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional ViewOutlineProvider hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 2. NetflixTextButton outline live scaling
        try {
            Class<?> gtyClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS),
                    false,
                    classLoader
            );
            Class<?> gtzClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS),
                    false,
                    classLoader
            );
            Class<?> gtgClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS),
                    false,
                    classLoader
            );

            Field btnField = findFieldByType(gtyClass, gtzClass, "e");
            Field rectField = findFieldByType(gtyClass, Rect.class, "a");
            Field attrsField = findFieldByType(gtzClass, gtgClass, "b");
            Field radiusField = findIntFieldPreferName(gtgClass, "b");
            btnField.setAccessible(true);
            rectField.setAccessible(true);
            attrsField.setAccessible(true);
            radiusField.setAccessible(true);

            gtyOutlineClass = gtyClass;
            gtyButtonField = btnField;
            gtyRectField = rectField;
            gtzAttrsField = attrsField;
            buttonCornerRadiusField = radiusField;

            Method getOutline = gtyClass.getDeclaredMethod("getOutline", View.class, Outline.class);
            pending.add(module.hook(getOutline).intercept(chain -> {
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isInsideScarletHud()
                        || theme.shapes.cornerRadiusScale
                                == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                    return chain.proceed();
                }
                Object outlineObj = chain.getArgs().get(1);
                try {
                    Object gtz = gtyButtonField.get(chain.getThisObject());
                    if (!(gtz instanceof View) || isVideoPlayerContext(((View) gtz).getContext())) {
                        return chain.proceed();
                    }
                    View btnView = (View) gtz;
                    Object attrs = gtzAttrsField.get(gtz);
                    if (attrs == null) {
                        return chain.proceed();
                    }
                    int origRadius = buttonCornerRadiusField.getInt(attrs);
                    int scaled = theme.resolveViewCornerRadiusPx(origRadius);
                    Rect rect = (Rect) gtyRectField.get(chain.getThisObject());
                    if (rect == null) {
                        rect = new Rect();
                    }
                    rect.set(0, 0, btnView.getMeasuredWidth(), btnView.getMeasuredHeight());
                    if (outlineObj instanceof Outline) {
                        Outline outline = (Outline) outlineObj;
                        if (scaled <= 0) {
                            outline.setRect(rect);
                        } else {
                            outline.setRoundRect(rect, scaled);
                        }
                    }
                    btnView.setClipToOutline(true);
                    return null;
                } catch (Throwable ignored) {
                    return chain.proceed();
                }
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional NetflixTextButton outline hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 3. Top-rounded card outline live scaling
        try {
            Class<?> guoClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS),
                    false,
                    classLoader
            );
            Field radiusF = findFieldByType(guoClass, int.class, "b");
            radiusF.setAccessible(true);
            guoOutlineClass = guoClass;
            guoRadiusField = radiusF;

            Method getOutline = guoClass.getDeclaredMethod("getOutline", View.class, Outline.class);
            pending.add(module.hook(getOutline).intercept(chain -> {
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isInsideScarletHud()
                        || theme.shapes.cornerRadiusScale
                                == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                    return chain.proceed();
                }
                Object viewObj = chain.getArgs().get(0);
                Object outlineObj = chain.getArgs().get(1);
                if (!(viewObj instanceof View) || !(outlineObj instanceof Outline)) {
                    return chain.proceed();
                }
                View view = (View) viewObj;
                if (isVideoPlayerContext(view.getContext())) {
                    return chain.proceed();
                }
                try {
                    int origRadius = guoRadiusField.getInt(chain.getThisObject());
                    int scaled = theme.resolveViewCornerRadiusPx(origRadius);
                    int w = view.getMeasuredWidth();
                    int h = view.getMeasuredHeight();
                    Outline outline = (Outline) outlineObj;
                    if (scaled <= 0) {
                        outline.setRect(0, 0, w, h);
                    } else {
                        outline.setRoundRect(0, 0, w, h + scaled, scaled);
                    }
                    return null;
                } catch (Throwable ignored) {
                    return chain.proceed();
                }
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional card outline hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 4. NetflixImageView rounded corner & stroke border overlay (idempotent)
        try {
            Class<?> gUiClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS),
                    false,
                    classLoader
            );
            Field radiiF = findFieldByType(gUiClass, float[].class, "a");
            Field strokeWidthF = findFieldByType(gUiClass, float.class, "d");
            Field strokeColorF = findFieldByType(gUiClass, int.class, "b");
            Method updatePaths = findNoArgVoidMethod(gUiClass, "c");
            radiiF.setAccessible(true);
            strokeWidthF.setAccessible(true);
            strokeColorF.setAccessible(true);
            updatePaths.setAccessible(true);

            gUiDrawableClass = gUiClass;
            gUiRadiiField = radiiF;
            gUiStrokeWidthField = strokeWidthF;
            gUiStrokeColorField = strokeColorF;
            gUiUpdatePathsMethod = updatePaths;

            pending.add(module.hook(updatePaths).intercept(chain -> {
                ScarletTheme theme = effectiveTheme();
                Object target = chain.getThisObject();
                if (theme != null
                        && target != null
                        && !isInsideScarletHud()
                        && !isVideoPlayerResumed()) {
                    applyGuiBaselineTransform(target, theme);
                }
                return chain.proceed();
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional NetflixImageView border hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 5. GradientDrawable corners, strokes, and XML inflate (covers all XML <shape> drawables)
        installGradientDrawableHooks(pending);

        // 6. Legacy button drawable ripple mask scaling
        try {
            Class<?> buttonDrawableClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS),
                    false,
                    classLoader
            );
            Class<?> buttonAttrsClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS),
                    false,
                    classLoader
            );
            Constructor<?> ctor = buttonDrawableClass.getDeclaredConstructor(buttonAttrsClass);

            if (buttonCornerRadiusField == null) {
                Field radiusField = findIntFieldPreferName(buttonAttrsClass, "b");
                radiusField.setAccessible(true);
                buttonCornerRadiusField = radiusField;
            }
            Field borderlessField = findFieldByType(buttonAttrsClass, boolean.class, "d");
            borderlessField.setAccessible(true);
            buttonBorderlessField = borderlessField;

            pending.add(module.hook(ctor).intercept(chain -> {
                Object result = chain.proceed();
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || isInsideScarletHud()
                        || isVideoPlayerResumed()
                        || theme.shapes.cornerRadiusScale
                                == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                    return result;
                }
                Object target = chain.getThisObject();
                Object attrs = chain.getArgs().get(0);
                if (target instanceof RippleDrawable && attrs != null) {
                    applyLegacyButtonMaskShape((RippleDrawable) target, attrs, theme);
                }
                return result;
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional legacy button drawable hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installGradientDrawableHooks(List<XposedInterface.HookHandle> pending) {
        try {
            Method setCornerRadius = GradientDrawable.class.getDeclaredMethod(
                    "setCornerRadius", float.class);
            pending.add(module.hook(setCornerRadius).intercept(chain -> {
                if (isInsideScarletHud()
                        || GRADIENT_INFLATE_DEPTH.get() > 0
                        || isVideoPlayerResumed()) {
                    return chain.proceed();
                }
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || theme.shapes.cornerRadiusScale
                                == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                    return chain.proceed();
                }
                Object radiusObj = chain.getArgs().get(0);
                if (!(radiusObj instanceof Float)) {
                    return chain.proceed();
                }
                float origPx = (Float) radiusObj;
                if (!shouldScaleGradientCornerPx(origPx)) {
                    return chain.proceed();
                }
                boolean[] flags = GRADIENT_INFLATE_FLAGS.get();
                if (flags != null) {
                    flags[0] = true;
                }
                float scaledPx = Math.max(0.0f,
                        Math.min(origPx * theme.shapes.cornerRadiusScale,
                                Math.max(origPx * 3.0f, 96.0f)));
                return chain.proceed(new Object[]{scaledPx});
            }));

            Method setCornerRadii = GradientDrawable.class.getDeclaredMethod(
                    "setCornerRadii", float[].class);
            pending.add(module.hook(setCornerRadii).intercept(chain -> {
                if (isInsideScarletHud()
                        || GRADIENT_INFLATE_DEPTH.get() > 0
                        || isVideoPlayerResumed()) {
                    return chain.proceed();
                }
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || theme.shapes.cornerRadiusScale
                                == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                    return chain.proceed();
                }
                Object radiiObj = chain.getArgs().get(0);
                if (!(radiiObj instanceof float[])) {
                    return chain.proceed();
                }
                float[] orig = (float[]) radiiObj;
                float[] scaled = new float[orig.length];
                boolean anyChanged = false;
                for (int i = 0; i < orig.length; i++) {
                    float r = orig[i];
                    if (shouldScaleGradientCornerPx(r)) {
                        float sr = Math.max(0.0f,
                                Math.min(r * theme.shapes.cornerRadiusScale,
                                        Math.max(r * 3.0f, 96.0f)));
                        scaled[i] = sr;
                        if (Float.compare(sr, r) != 0) {
                            anyChanged = true;
                        }
                    } else {
                        scaled[i] = r;
                    }
                }
                boolean[] flags = GRADIENT_INFLATE_FLAGS.get();
                if (flags != null) {
                    flags[0] = true;
                }
                if (!anyChanged) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{scaled});
            }));

            // Hooking the 4-arg setStroke overloads covers both 2-arg and 4-arg callers once!
            Method setStrokeInt = GradientDrawable.class.getDeclaredMethod(
                    "setStroke", int.class, int.class, float.class, float.class);
            pending.add(module.hook(setStrokeInt).intercept(chain -> {
                if (isInsideScarletHud()
                        || GRADIENT_INFLATE_DEPTH.get() > 0
                        || isVideoPlayerResumed()) {
                    return chain.proceed();
                }
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || theme.shapes.borderWidthScale
                                == ScarletTheme.Shapes.DEFAULT_BORDER_WIDTH_SCALE) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                int width = (Integer) args.get(0);
                if (width <= 0) {
                    return chain.proceed();
                }
                boolean[] flags = GRADIENT_INFLATE_FLAGS.get();
                if (flags != null) {
                    flags[1] = true;
                }
                int scaled = theme.resolveBorderWidthPx(width);
                if (scaled == width) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{scaled, args.get(1), args.get(2), args.get(3)});
            }));

            Method setStrokeCsl = GradientDrawable.class.getDeclaredMethod(
                    "setStroke", int.class, ColorStateList.class, float.class, float.class);
            pending.add(module.hook(setStrokeCsl).intercept(chain -> {
                if (isInsideScarletHud()
                        || GRADIENT_INFLATE_DEPTH.get() > 0
                        || isVideoPlayerResumed()) {
                    return chain.proceed();
                }
                ScarletTheme theme = effectiveTheme();
                if (theme == null
                        || theme.shapes.borderWidthScale
                                == ScarletTheme.Shapes.DEFAULT_BORDER_WIDTH_SCALE) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                int width = (Integer) args.get(0);
                if (width <= 0) {
                    return chain.proceed();
                }
                boolean[] flags = GRADIENT_INFLATE_FLAGS.get();
                if (flags != null) {
                    flags[1] = true;
                }
                int scaled = theme.resolveBorderWidthPx(width);
                if (scaled == width) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{scaled, args.get(1), args.get(2), args.get(3)});
            }));

            // XML <shape> inflate fallback when Android mutates mGradientState directly
            Method inflateMethod = GradientDrawable.class.getDeclaredMethod(
                    "inflate",
                    Resources.class,
                    XmlPullParser.class,
                    AttributeSet.class,
                    Resources.Theme.class
            );
            pending.add(module.hook(inflateMethod).intercept(chain -> {
                if (isInsideScarletHud() || isVideoPlayerResumed()) {
                    return chain.proceed();
                }
                boolean[] prevFlags = GRADIENT_INFLATE_FLAGS.get();
                boolean[] localFlags = new boolean[2];
                GRADIENT_INFLATE_FLAGS.set(localFlags);
                try {
                    Object result = chain.proceed();
                    ScarletTheme theme = effectiveTheme();
                    Object target = chain.getThisObject();
                    if (theme == null
                            || !(target instanceof GradientDrawable)
                            || localFlags[0]
                            || theme.shapes.cornerRadiusScale
                                    == ScarletTheme.Shapes.DEFAULT_CORNER_RADIUS_SCALE) {
                        return result;
                    }
                    GradientDrawable gd = (GradientDrawable) target;
                    int depth = GRADIENT_INFLATE_DEPTH.get();
                    GRADIENT_INFLATE_DEPTH.set(depth + 1);
                    try {
                        float[] radii = gd.getCornerRadii();
                        if (radii != null) {
                            float[] scaled = new float[radii.length];
                            boolean changed = false;
                            for (int i = 0; i < radii.length; i++) {
                                float r = radii[i];
                                if (shouldScaleGradientCornerPx(r)) {
                                    scaled[i] = Math.max(0.0f,
                                            Math.min(r * theme.shapes.cornerRadiusScale,
                                                    Math.max(r * 3.0f, 96.0f)));
                                    changed = true;
                                } else {
                                    scaled[i] = r;
                                }
                            }
                            if (changed) {
                                gd.setCornerRadii(scaled);
                            }
                        } else {
                            float radius = gd.getCornerRadius();
                            if (shouldScaleGradientCornerPx(radius)) {
                                gd.setCornerRadius(Math.max(0.0f,
                                        Math.min(radius * theme.shapes.cornerRadiusScale,
                                                Math.max(radius * 3.0f, 96.0f))));
                            }
                        }
                    } catch (Throwable ignored) {
                        // Never disrupt XML drawable inflation.
                    } finally {
                        GRADIENT_INFLATE_DEPTH.set(depth);
                    }
                    return result;
                } finally {
                    GRADIENT_INFLATE_FLAGS.set(prevFlags);
                }
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional GradientDrawable hooks skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installEpoxySpacingHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile
    ) {
        try {
            Class<?> rvClass = Class.forName(RECYCLER_VIEW_CLASS, false, classLoader);
            recyclerViewClass = rvClass;
            try {
                Method invDec = rvClass.getMethod("invalidateItemDecorations");
                invDec.setAccessible(true);
                recyclerViewInvalidateDecorationsMethod = invDec;
            } catch (Throwable ignored) {
                recyclerViewInvalidateDecorationsMethod = null;
            }

            Class<?> epoxyDecoratorClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS),
                    false,
                    classLoader
            );
            Method getItemOffsets = null;
            Method fallback4Arg = null;
            int fallbackCount = 0;
            for (Method m : epoxyDecoratorClass.getDeclaredMethods()) {
                if (m.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 4
                        && params[0] == Rect.class
                        && params[1] == View.class
                        && params[2] == rvClass) {
                    if ("getItemOffsets".equals(m.getName())) {
                        getItemOffsets = m;
                        break;
                    }
                    fallback4Arg = m;
                    fallbackCount++;
                }
            }
            if (getItemOffsets == null && fallbackCount == 1) {
                getItemOffsets = fallback4Arg;
            }
            if (getItemOffsets != null) {
                pending.add(module.hook(getItemOffsets).intercept(chain -> {
                    Object result = chain.proceed();
                    ScarletTheme theme = effectiveTheme();
                    if (theme == null
                            || isInsideScarletHud()
                            || theme.layout.spacingScale
                                    == ScarletTheme.Layout.DEFAULT_SPACING_SCALE) {
                        return result;
                    }
                    Object rectObj = chain.getArgs().get(0);
                    Object viewObj = chain.getArgs().get(1);
                    if (!(rectObj instanceof Rect)) {
                        return result;
                    }
                    if (viewObj instanceof View
                            && isVideoPlayerContext(((View) viewObj).getContext())) {
                        return result;
                    }
                    Rect rect = (Rect) rectObj;
                    rect.left = theme.resolveSpacingPx(rect.left);
                    rect.top = theme.resolveSpacingPx(rect.top);
                    rect.right = theme.resolveSpacingPx(rect.right);
                    rect.bottom = theme.resolveSpacingPx(rect.bottom);
                    return result;
                }));
            }
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Epoxy spacing hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installTypographyHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile,
            Class<?> composerClass
    ) {
        // 1. Compose Hawkins typography resolver (Token$Typography derived from method signature)
        try {
            Class<?> typoResolver = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS),
                    false,
                    classLoader
            );
            Class<?> textStyleClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS),
                    false,
                    classLoader
            );
            Class<?> fontWeightClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS),
                    false,
                    classLoader
            );
            Class<?> fontFamilyClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS),
                    false,
                    classLoader
            );

            Method resolveTypo = findMethodByNameReturnAndSecondParam(
                    typoResolver,
                    requireSymbol(profile, NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD),
                    textStyleClass,
                    null,
                    composerClass
            );
            if (initComposeTextStyleReflection(
                    profile, textStyleClass, fontWeightClass, fontFamilyClass)) {
                pending.add(module.hook(resolveTypo).intercept(chain -> {
                    touchSnapshotState();
                    Object result = chain.proceed();
                    ScarletTheme theme = effectiveTheme();
                    if (theme == null
                            || result == null
                            || isVideoPlayerResumed()
                            || theme.typography.isDefault()) {
                        return result;
                    }
                    return transformComposeTextStyle(result, theme);
                }));
            }
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional Compose typography hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 2. Hawkins View typography resolver (Token$Typography derived from (View, <TokenTypo>))
        try {
            Class<?> viewTypoResolver = Class.forName(
                    requireSymbol(
                            profile, NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS),
                    false,
                    classLoader
            );
            Method applyViewTypo = findMethodByNameAndPrefix(
                    viewTypoResolver,
                    requireSymbol(
                            profile, NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD),
                    void.class,
                    2,
                    View.class
            );
            pending.add(module.hook(applyViewTypo).intercept(chain -> {
                Object result = chain.proceed();
                ScarletTheme theme = effectiveTheme();
                if (theme == null || isInsideScarletHud() || theme.typography.isDefault()) {
                    return result;
                }
                Object viewObj = chain.getArgs().get(0);
                if (viewObj instanceof TextView
                        && !isVideoPlayerContext(((TextView) viewObj).getContext())) {
                    applyViewTypography((TextView) viewObj, theme);
                }
                return result;
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional View typography hook skipped: "
                    + error.getClass().getSimpleName());
        }

        // 3. NetflixTextView constructor
        try {
            Class<?> gtwClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS),
                    false,
                    classLoader
            );
            netflixTextViewClass = gtwClass;
            Constructor<?> gtwCtor = gtwClass.getDeclaredConstructor(
                    Context.class, AttributeSet.class, int.class);
            pending.add(module.hook(gtwCtor).intercept(chain -> {
                Object result = chain.proceed();
                ScarletTheme theme = effectiveTheme();
                if (theme == null || isInsideScarletHud()) {
                    return result;
                }
                Object target = chain.getThisObject();
                Object ctxObj = chain.getArgs().get(0);
                if (target instanceof TextView
                        && (!(ctxObj instanceof Context)
                                || !isVideoPlayerContext((Context) ctxObj))) {
                    TextView tv = (TextView) target;
                    // Always record baseline so later live slider drags rescale cleanly
                    recordTextViewBaseline(tv);
                    if (!theme.typography.isDefault()) {
                        applyViewTypography(tv, theme);
                    }
                }
                return result;
            }));
        } catch (Throwable error) {
            logDebug(Log.WARN, "Optional NetflixTextView hook skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    // -------------------------------------------------------------------------
    // Reflection & transformation helpers
    // -------------------------------------------------------------------------

    private void applyGuiBaselineTransform(Object gUi, ScarletTheme theme) {
        try {
            float[] radii = (float[]) gUiRadiiField.get(gUi);
            if (radii == null || radii.length == 0) {
                return;
            }
            float currentStroke = gUiStrokeWidthField.getFloat(gUi);
            int currentColor = gUiStrokeColorField.getInt(gUi);

            GuiBaseline baseline = gUiBaselines.get(gUi);
            if (baseline == null) {
                baseline = new GuiBaseline(radii, currentStroke, currentColor);
                gUiBaselines.put(gUi, baseline);
            } else {
                // Detect any post-init updates made by Netflix itself
                for (int i = 0; i < radii.length && i < baseline.baseRadii.length; i++) {
                    if (Float.compare(radii[i], baseline.lastAppliedRadii[i]) != 0) {
                        baseline.baseRadii[i] = radii[i];
                    }
                }
                if (Float.compare(currentStroke, baseline.lastAppliedStroke) != 0) {
                    baseline.baseStroke = currentStroke;
                }
                if (currentColor != baseline.lastAppliedColor) {
                    baseline.baseColor = currentColor;
                }
            }

            float radiusScale = theme.shapes.cornerRadiusScale;
            for (int i = 0; i < radii.length && i < baseline.baseRadii.length; i++) {
                float baseR = baseline.baseRadii[i];
                float nextR = shouldScaleGradientCornerPx(baseR)
                        ? Math.max(0.0f, Math.min(baseR * radiusScale, Math.max(baseR * 3.0f, 96.0f)))
                        : baseR;
                radii[i] = nextR;
                baseline.lastAppliedRadii[i] = nextR;
            }

            float nextStroke = baseline.baseStroke > 0.0f
                    ? Math.max(0.0f, Math.min(
                            baseline.baseStroke * theme.shapes.borderWidthScale,
                            Math.max(baseline.baseStroke * 3.0f, 24.0f)))
                    : baseline.baseStroke;
            gUiStrokeWidthField.setFloat(gUi, nextStroke);
            baseline.lastAppliedStroke = nextStroke;

            int nextColor = baseline.baseColor;
            if ((baseline.baseColor >>> 24) != 0 && isNeutralGrayOrWhite(baseline.baseColor)) {
                nextColor = ScarletTheme.preserveAlpha(baseline.baseColor, theme.colors.border);
                gUiStrokeColorField.setInt(gUi, nextColor);
            }
            baseline.lastAppliedColor = nextColor;
        } catch (Throwable ignored) {
            // Never disrupt NetflixImageView border drawing.
        }
    }

    private static boolean isNeutralGrayOrWhite(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        int maxDiff = Math.max(Math.abs(r - g), Math.max(Math.abs(g - b), Math.abs(r - b)));
        return maxDiff <= 12 && r >= 0x20;
    }

    private void applyLegacyButtonMaskShape(
            RippleDrawable drawable,
            Object attrs,
            ScarletTheme theme
    ) {
        try {
            if (buttonBorderlessField.getBoolean(attrs)) {
                return;
            }
            int origRadius = buttonCornerRadiusField.getInt(attrs);
            int scaledRadius = theme.resolveViewCornerRadiusPx(origRadius);
            if (origRadius <= 0 || scaledRadius == origRadius) {
                return;
            }
            int layerCount = drawable.getNumberOfLayers();
            for (int i = 0; i < layerCount; i++) {
                Drawable layer = drawable.getDrawable(i);
                if (layer instanceof ShapeDrawable) {
                    float r = scaledRadius;
                    ((ShapeDrawable) layer).setShape(
                            new RoundRectShape(new float[]{r, r, r, r, r, r, r, r}, null, null));
                }
            }
        } catch (Throwable ignored) {
            // Never disrupt legacy button rendering.
        }
    }

    private boolean initComposeTextStyleReflection(
            NetflixMappingProfile profile,
            Class<?> textStyleClass,
            Class<?> fontWeightClass,
            Class<?> fontFamilyClass
    ) {
        try {
            Field spanField = textStyleClass.getDeclaredField(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD));
            Field paragraphField = textStyleClass.getDeclaredField(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD));
            spanField.setAccessible(true);
            paragraphField.setAccessible(true);

            Class<?> spanClass = spanField.getType();
            Class<?> paragraphClass = paragraphField.getType();

            Field fSize = findLongFieldIfPresent(spanClass, "g");
            Field fWeight = findFieldByType(spanClass, fontWeightClass, "j");
            Field fWeightVal = fontWeightClass.getDeclaredField(
                    requireSymbol(
                            profile, NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD));
            Field pLineHeight = findFieldByType(paragraphClass, long.class, "a");
            if (fSize != null) {
                fSize.setAccessible(true);
            }
            fWeight.setAccessible(true);
            fWeightVal.setAccessible(true);
            pLineHeight.setAccessible(true);

            Constructor<?> weightCtor = fontWeightClass.getDeclaredConstructor(int.class);
            weightCtor.setAccessible(true);

            String copyMethodName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD);
            Method copyMethod = findTextStyleCopyMethod(
                    textStyleClass, copyMethodName, fontWeightClass, fontFamilyClass);
            if (copyMethod == null) {
                return false;
            }
            copyMethod.setAccessible(true);

            Object[] resolvedFonts = resolveComposeFontFamilies(fontFamilyClass);
            composeFontDefault = resolvedFonts[0];
            composeFontSansSerif = resolvedFonts[1];
            composeFontSerif = resolvedFonts[2];
            composeFontMonospace = resolvedFonts[3];
            composeFontCursive = resolvedFonts[4];

            textStyleSpanField = spanField;
            textStyleParagraphField = paragraphField;
            spanFontSizeField = fSize;
            spanFontWeightField = fWeight;
            fontWeightValueField = fWeightVal;
            paragraphLineHeightField = pLineHeight;
            fontWeightConstructor = weightCtor;
            textStyleCopyMethod = copyMethod;
            return true;
        } catch (Throwable error) {
            logDebug(Log.WARN, "Compose TextStyle reflection skipped: "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    private static Method findTextStyleCopyMethod(
            Class<?> textStyleClass,
            String copyMethodName,
            Class<?> fontWeightClass,
            Class<?> fontFamilyClass
    ) {
        for (Method m : textStyleClass.getDeclaredMethods()) {
            if (!copyMethodName.equals(m.getName()) || m.getReturnType() != textStyleClass) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 13
                    && params[0] == textStyleClass
                    && params[1] == long.class
                    && params[2] == long.class
                    && params[3] == fontWeightClass
                    && params[4] == fontFamilyClass
                    && params[5] == long.class
                    && params[8] == long.class
                    && params[11] == int.class
                    && params[12] == int.class) {
                return m;
            }
        }
        return null;
    }

    private Object transformComposeTextStyle(Object originalStyle, ScarletTheme theme) {
        try {
            ScarletTheme.Typography typo = theme.typography;
            int mask = TEXT_STYLE_KEEP_ALL_MASK;
            long newFontSize = 0L;
            long newLineHeight = 0L;
            Object newFontWeight = null;
            Object newFontFamily = null;
            long newLetterSpacing = 0L;

            Object span = textStyleSpanField.get(originalStyle);
            Object paragraph = textStyleParagraphField.get(originalStyle);

            if (typo.fontScale != ScarletTheme.Typography.DEFAULT_FONT_SCALE) {
                if (span != null) {
                    Field fSize = spanFontSizeField;
                    if (fSize == null) {
                        fSize = resolveSpanFontSizeField(span);
                        if (fSize != null) {
                            spanFontSizeField = fSize;
                        }
                    }
                    if (fSize != null) {
                        long origFontSize = fSize.getLong(span);
                        if (isSpTextUnit(origFontSize)) {
                            float sp = unpackTextUnitValue(origFontSize);
                            newFontSize = packSpTextUnit(theme.resolveFontSizeSp(sp));
                            mask &= ~TEXT_STYLE_MASK_FONT_SIZE;
                        }
                    }
                }
                if (paragraph != null) {
                    long origLineHeight = paragraphLineHeightField.getLong(paragraph);
                    if (isSpTextUnit(origLineHeight)) {
                        float lhSp = unpackTextUnitValue(origLineHeight);
                        newLineHeight = packSpTextUnit(theme.resolveFontSizeSp(lhSp));
                        mask &= ~TEXT_STYLE_MASK_LINE_HEIGHT;
                    }
                }
            }

            if (typo.fontWeightOffset != ScarletTheme.Typography.DEFAULT_FONT_WEIGHT_OFFSET
                    && span != null) {
                Object origWeightObj = spanFontWeightField.get(span);
                int origWeight = origWeightObj != null ? fontWeightValueField.getInt(origWeightObj) : 400;
                int resolvedWeight = theme.resolveFontWeight(origWeight);
                newFontWeight = fontWeightConstructor.newInstance(resolvedWeight);
                mask &= ~TEXT_STYLE_MASK_FONT_WEIGHT;
            }

            if (typo.fontFamily != ScarletTheme.Typography.FontFamily.DEFAULT) {
                Object mappedFamily = resolveComposeFontFamily(typo.fontFamily);
                if (mappedFamily != null) {
                    newFontFamily = mappedFamily;
                    mask &= ~TEXT_STYLE_MASK_FONT_FAMILY;
                }
            }

            if (typo.letterSpacingSp != ScarletTheme.Typography.DEFAULT_LETTER_SPACING_SP) {
                newLetterSpacing = packSpTextUnit(typo.letterSpacingSp);
                mask &= ~TEXT_STYLE_MASK_LETTER_SPACING;
            }

            if (mask == TEXT_STYLE_KEEP_ALL_MASK) {
                return originalStyle;
            }

            Object updated = textStyleCopyMethod.invoke(
                    null,
                    originalStyle,
                    0L,
                    newFontSize,
                    newFontWeight,
                    newFontFamily,
                    newLetterSpacing,
                    null,
                    null,
                    newLineHeight,
                    null,
                    null,
                    0,
                    mask
            );
            return updated != null ? updated : originalStyle;
        } catch (Throwable error) {
            return originalStyle;
        }
    }

    private Object resolveComposeFontFamily(ScarletTheme.Typography.FontFamily family) {
        switch (family) {
            case SANS_SERIF:
                return composeFontSansSerif;
            case SERIF:
                return composeFontSerif;
            case MONOSPACE:
                return composeFontMonospace;
            case CURSIVE:
                return composeFontCursive;
            case DEFAULT:
            default:
                return composeFontDefault;
        }
    }

    private void recordTextViewBaseline(TextView textView) {
        if (!baseTextSizesPx.containsKey(textView)) {
            float px = textView.getTextSize();
            if (px > 0.0f) {
                baseTextSizesPx.put(textView, px);
            }
        }
        if (!baseTypefaces.containsKey(textView)) {
            Typeface tf = textView.getTypeface();
            baseTypefaces.put(textView, tf != null ? tf : Typeface.DEFAULT);
        }
    }

    private void applyViewTypography(TextView textView, ScarletTheme theme) {
        try {
            recordTextViewBaseline(textView);
            ScarletTheme.Typography typo = theme.typography;
            Float basePxObj = baseTextSizesPx.get(textView);
            float basePx = basePxObj != null ? basePxObj : textView.getTextSize();
            float targetPx = basePx * typo.fontScale;
            if (targetPx > 0.0f && Math.abs(textView.getTextSize() - targetPx) > 0.1f) {
                textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetPx);
            }

            Typeface baseTf = baseTypefaces.get(textView);
            if (baseTf == null) {
                baseTf = Typeface.DEFAULT;
            }
            if (typo.fontFamily == ScarletTheme.Typography.FontFamily.DEFAULT
                    && typo.fontWeightOffset == ScarletTheme.Typography.DEFAULT_FONT_WEIGHT_OFFSET) {
                textView.setTypeface(baseTf);
            } else {
                Typeface resolvedBase = resolveViewTypeface(typo.fontFamily, baseTf);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    int origWeight = baseTf.getWeight();
                    boolean italic = baseTf.isItalic();
                    int targetWeight = theme.resolveFontWeight(origWeight);
                    textView.setTypeface(Typeface.create(resolvedBase, targetWeight, italic));
                } else {
                    textView.setTypeface(resolvedBase);
                }
            }

            if (typo.letterSpacingSp != ScarletTheme.Typography.DEFAULT_LETTER_SPACING_SP) {
                if (targetPx > 0.0f) {
                    float letterPx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP,
                            typo.letterSpacingSp,
                            textView.getResources().getDisplayMetrics()
                    );
                    textView.setLetterSpacing(letterPx / targetPx);
                }
            } else if (textView.getLetterSpacing() != 0.0f) {
                textView.setLetterSpacing(0.0f);
            }
        } catch (Throwable ignored) {
            // Never disrupt View inflation or live invalidation.
        }
    }

    private static Typeface resolveViewTypeface(
            ScarletTheme.Typography.FontFamily family,
            Typeface current
    ) {
        switch (family) {
            case SANS_SERIF:
                return Typeface.SANS_SERIF;
            case SERIF:
                return Typeface.SERIF;
            case MONOSPACE:
                return Typeface.MONOSPACE;
            case CURSIVE:
                return Typeface.create("cursive", Typeface.NORMAL);
            case DEFAULT:
            default:
                return current != null ? current : Typeface.DEFAULT;
        }
    }

    private Object interceptHawkinsDimension(Object tokenArg, Object result) {
        ScarletTheme theme = effectiveTheme();
        if (theme == null || !(result instanceof Float)) {
            return result;
        }
        String tokenName = readDimenTokenName(tokenArg);
        if (tokenName == null) {
            return result;
        }
        float originalDp = (Float) result;
        Float mapped = theme.resolveHawkinsDimensionDp(tokenName, originalDp);
        if (mapped == null || Float.compare(mapped, originalDp) == 0) {
            return result;
        }
        logBounded("dimen token=" + tokenName + " " + originalDp + "->" + mapped);
        return mapped;
    }

    private Object interceptResourceColor(Object resIdArg, Object result) {
        if (isInsideScarletHud()) {
            return result;
        }
        ScarletTheme theme = effectiveTheme();
        if (theme == null || !(resIdArg instanceof Integer) || !(result instanceof Integer)) {
            return result;
        }
        int resId = (Integer) resIdArg;
        int originalArgb = (Integer) result;
        Integer mapped = theme.resolveResourceColor(
                resId,
                originalArgb,
                !isVideoPlayerResumed(),
                currentProfileOrDefault().colorRoles
        );
        if (mapped == null || mapped == originalArgb) {
            return result;
        }
        logBounded("res_color id=0x" + Integer.toHexString(resId));
        return mapped;
    }

    private Object interceptResourceColorStateList(Object resIdArg, Object result) {
        if (isInsideScarletHud()) {
            return result;
        }
        ScarletTheme theme = effectiveTheme();
        if (theme == null
                || !(resIdArg instanceof Integer)
                || !(result instanceof ColorStateList)) {
            return result;
        }
        int resId = (Integer) resIdArg;
        ColorStateList csl = (ColorStateList) result;
        if (!shouldRemapColorStateList(resId, csl.isStateful())) {
            return result;
        }
        int defaultColor = csl.getDefaultColor();
        Integer mapped = theme.resolveResourceColor(
                resId,
                defaultColor,
                !isVideoPlayerResumed(),
                currentProfileOrDefault().colorRoles
        );
        if (mapped == null || mapped == defaultColor) {
            return result;
        }
        logBounded("res_csl id=0x" + Integer.toHexString(resId));
        return ColorStateList.valueOf(mapped);
    }

    @SuppressWarnings("deprecation")
    private void applyActivityWindowTheme(Activity activity, ScarletTheme theme) {
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            if (isVideoPlayerActivity(activity)) {
                // Strictly lock fullscreen video player window & letterboxing to pure black.
                window.setBackgroundDrawable(new ColorDrawable(LETTERBOX_COLOR));
                window.setStatusBarColor(LETTERBOX_COLOR);
                window.setNavigationBarColor(LETTERBOX_COLOR);

                View playerRoot = activity.findViewById(
                        currentProfileOrDefault().playerRootViewId);
                if (playerRoot != null) {
                    Drawable rootBg = playerRoot.getBackground();
                    if (rootBg instanceof ColorDrawable) {
                        int rootColor = ((ColorDrawable) rootBg).getColor();
                        if (rootColor != LETTERBOX_COLOR && rootColor != Color.TRANSPARENT) {
                            playerRoot.setBackgroundColor(LETTERBOX_COLOR);
                        }
                    }
                }
                View videoView = activity.findViewById(PLAYLIST_VIDEO_VIEW_ID);
                if (videoView != null) {
                    videoView.setBackgroundColor(LETTERBOX_COLOR);
                }
                return;
            }

            int currentStatus = window.getStatusBarColor();
            if ((currentStatus >>> 24) == 0xFF) {
                window.setStatusBarColor(theme.colors.background);
            }
            int currentNav = window.getNavigationBarColor();
            if ((currentNav >>> 24) == 0xFF) {
                window.setNavigationBarColor(theme.colors.navBar);
            }
            View decor = window.getDecorView();
            if (decor != null) {
                Drawable bg = decor.getBackground();
                if (bg instanceof ColorDrawable) {
                    int color = ((ColorDrawable) bg).getColor();
                    if ((color >>> 24) == 0xFF) {
                        window.setBackgroundDrawable(new ColorDrawable(theme.colors.background));
                    }
                }
            }
        } catch (Throwable ignored) {
            // Never disrupt Activity lifecycle.
        }
    }

    // -------------------------------------------------------------------------
    // Live Recomposition + Active View Tree Invalidation
    // -------------------------------------------------------------------------

    private void notifyThemeChanged(boolean rebuildHud) {
        try {
            Handler mainHandler = new Handler(Looper.getMainLooper());
            mainHandler.post(() -> {
                bumpSnapshotStateOnMain();
                Activity activity = currentActivityRef.get();
                if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                    ScarletTheme theme = effectiveTheme();
                    if (theme != null) {
                        applyActivityWindowTheme(activity, theme);
                        if (!isVideoPlayerActivity(activity)) {
                            invalidateActiveViewTree(activity, theme);
                        }
                    }
                    if (rebuildHud && !hudSliderDragging) {
                        syncPreviewHud(activity, true);
                    }
                }
            });
        } catch (Throwable ignored) {
            // Looper unavailable in non-Android JVM tests.
        }
    }

    private void invalidateActiveViewTree(Activity activity, ScarletTheme theme) {
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            View decor = window.getDecorView();
            if (decor == null) {
                return;
            }
            traverseAndInvalidateView(decor, theme);
        } catch (Throwable ignored) {
            // Never disrupt Netflix UI thread.
        }
    }

    private void traverseAndInvalidateView(View view, ScarletTheme theme) {
        if (view == null || PREVIEW_HUD_TAG.equals(view.getTag())) {
            return;
        }
        try {
            ViewOutlineProvider provider = view.getOutlineProvider();
            if (provider != null && isThemeOutlineProvider(provider)) {
                view.invalidateOutline();
                view.invalidate();
            }

            if (recyclerViewClass != null
                    && recyclerViewInvalidateDecorationsMethod != null
                    && recyclerViewClass.isInstance(view)) {
                recyclerViewInvalidateDecorationsMethod.invoke(view);
            }

            if (netflixTextViewClass != null
                    && netflixTextViewClass.isInstance(view)
                    && view instanceof TextView) {
                applyViewTypography((TextView) view, theme);
            }

            if (gUiDrawableClass != null && gUiUpdatePathsMethod != null) {
                refreshGuiDrawableIfPresent(view.getBackground());
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    refreshGuiDrawableIfPresent(view.getForeground());
                }
                if (view instanceof ImageView) {
                    refreshGuiDrawableIfPresent(((ImageView) view).getDrawable());
                }
            }
        } catch (Throwable ignored) {
            // Continue traversing siblings even if one view throws.
        }

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                traverseAndInvalidateView(vg.getChildAt(i), theme);
            }
        }
    }

    private boolean isThemeOutlineProvider(ViewOutlineProvider provider) {
        return (dsmOutlineClass != null && dsmOutlineClass.isInstance(provider))
                || (gtyOutlineClass != null && gtyOutlineClass.isInstance(provider))
                || (guoOutlineClass != null && guoOutlineClass.isInstance(provider));
    }

    private void refreshGuiDrawableIfPresent(Drawable drawable) {
        if (drawable != null && gUiDrawableClass.isInstance(drawable)) {
            try {
                gUiUpdatePathsMethod.invoke(drawable);
                drawable.invalidateSelf();
            } catch (Throwable ignored) {
                // Ignore individual drawable refresh errors.
            }
        }
    }

    private void initComposeSnapshotState(NetflixMappingProfile profile) {
        try {
            Class<?> factoryClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS),
                    false,
                    classLoader
            );
            Class<?> stateClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS),
                    false,
                    classLoader
            );
            String createName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD);
            String getMethodName = requireSymbol(
                    profile, NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD);
            String setMethodName = profile.symbol(
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD);
            Method createMethod = factoryClass.getDeclaredMethod(createName, Object.class);
            Method getMethod = stateClass.getDeclaredMethod(getMethodName);
            Method setMethod = resolveSnapshotStateSetter(stateClass, setMethodName, getMethodName);
            createMethod.setAccessible(true);
            getMethod.setAccessible(true);
            setMethod.setAccessible(true);

            Object state = createMethod.invoke(null, Integer.valueOf(0));
            if (state != null) {
                composeRevisionState = state;
                snapshotGetMethod = getMethod;
                snapshotSetMethod = setMethod;
            }
        } catch (Throwable error) {
            logDebug(Log.WARN, "Compose snapshot state init skipped: "
                    + error.getClass().getSimpleName());
        }
    }

    /**
     * Resolves {@code SnapshotMutableStateImpl.setValue(Object)}:
     * <ol>
     *   <li>Explicit {@code setMethodName} from profile (when R8 splits getter/setter names).</li>
     *   <li>Legacy {@code getMethodName} (same-name builds where getter and setter share a name).</li>
     *   <li>Safe structural fallback: unique declared {@code public void <m>(Object)} on
     *       {@code stateClass}, excluding {@code equals}, bridge, synthetic, and static methods.</li>
     * </ol>
     */
    static Method resolveSnapshotStateSetter(
            Class<?> stateClass,
            String setMethodName,
            String getMethodName
    ) throws NoSuchMethodException {
        String trimmedSet = setMethodName != null ? setMethodName.trim() : null;
        if (trimmedSet != null && !trimmedSet.isEmpty()) {
            Method explicit = findDeclaredSnapshotSetter(stateClass, trimmedSet);
            if (explicit != null) {
                return explicit;
            }
        }
        String trimmedGet = getMethodName != null ? getMethodName.trim() : null;
        if (trimmedGet != null && !trimmedGet.isEmpty() && !trimmedGet.equals(trimmedSet)) {
            Method legacy = findDeclaredSnapshotSetter(stateClass, trimmedGet);
            if (legacy != null) {
                return legacy;
            }
        }
        Method candidate = null;
        for (Method method : stateClass.getDeclaredMethods()) {
            if (method.isBridge() || method.isSynthetic()) {
                continue;
            }
            int mods = method.getModifiers();
            if (!Modifier.isPublic(mods) || Modifier.isStatic(mods)) {
                continue;
            }
            if ("equals".equals(method.getName())) {
                continue;
            }
            if (method.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 1 || params[0] != Object.class) {
                continue;
            }
            if (candidate != null) {
                throw new NoSuchMethodException(
                        "Ambiguous SnapshotState setter on " + stateClass.getName()
                                + ": " + candidate.getName() + " vs " + method.getName());
            }
            candidate = method;
        }
        if (candidate != null) {
            return candidate;
        }
        throw new NoSuchMethodException(
                "No SnapshotState setter(Object) found on " + stateClass.getName()
                        + " (tried set=" + trimmedSet + ", get=" + trimmedGet + ")");
    }

    private static Method findDeclaredSnapshotSetter(Class<?> stateClass, String methodName) {
        try {
            Method method = stateClass.getDeclaredMethod(methodName, Object.class);
            if (!method.isBridge()
                    && !method.isSynthetic()
                    && !Modifier.isStatic(method.getModifiers())
                    && method.getReturnType() == void.class) {
                return method;
            }
        } catch (NoSuchMethodException ignored) {
            // Fall through to next lookup strategy.
        }
        return null;
    }

    private void touchSnapshotState() {
        Object state = composeRevisionState;
        Method getter = snapshotGetMethod;
        if (state == null || getter == null) {
            return;
        }
        try {
            getter.invoke(state);
        } catch (Throwable ignored) {
            // Never disrupt composition.
        }
    }

    private void bumpSnapshotStateOnMain() {
        Object state = composeRevisionState;
        Method setter = snapshotSetMethod;
        if (state == null || setter == null) {
            return;
        }
        try {
            setter.invoke(state, Integer.valueOf(snapshotVersion.incrementAndGet()));
        } catch (Throwable ignored) {
            // Never disrupt UI thread.
        }
    }

    // -------------------------------------------------------------------------
    // Collapsible Interactive In-Netflix Floating Preview Panel
    // -------------------------------------------------------------------------

    private void syncPreviewHud(Activity activity, boolean forceRebuild) {
        enterHud();
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            View decor = window.getDecorView();
            if (!(decor instanceof FrameLayout)) {
                return;
            }
            FrameLayout root = (FrameLayout) decor;
            View existing = root.findViewWithTag(PREVIEW_HUD_TAG);

            ensureDismissedPreviewNonceLoaded(activity);
            if (previewActive && previewNonce > 0L && previewNonce == dismissedPreviewNonce) {
                previewActive = false;
                previewTheme = null;
                previewPanelExpanded = false;
                hudSliderDragging = false;
            }

            if (!previewActive || isVideoPlayerActivity(activity)) {
                if (existing != null) {
                    root.removeView(existing);
                }
                return;
            }

            if (existing != null && !forceRebuild) {
                return;
            }
            if (existing != null) {
                root.removeView(existing);
            }

            ScarletTheme theme = effectiveTheme();
            ScarletTheme activeTheme = theme != null ? theme : ScarletTheme.defaultTheme();
            View hud = previewPanelExpanded
                    ? buildExpandedPreviewDrawer(activity, activeTheme)
                    : buildCollapsedPreviewPill(activity, activeTheme);

            FrameLayout.LayoutParams params;
            if (previewPanelExpanded) {
                params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
                );
                int marginH = dpToPx(activity, 12);
                params.leftMargin = marginH;
                params.rightMargin = marginH;
                params.bottomMargin = dpToPx(activity, 24);
            } else {
                params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
                );
                params.bottomMargin = dpToPx(activity, 84);
            }
            root.addView(hud, params);
        } catch (Throwable ignored) {
            // Preview HUD must never disrupt Netflix UI.
        } finally {
            exitHud();
        }
    }

    private View buildCollapsedPreviewPill(Activity activity, ScarletTheme theme) {
        LinearLayout container = new LinearLayout(activity);
        container.setTag(PREVIEW_HUD_TAG);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dpToPx(activity, 12);
        int padV = dpToPx(activity, 8);
        container.setPadding(padH, padV, padH, padV);
        container.setElevation(dpToPx(activity, 12));

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(dpToPx(activity, 24));
        pillBg.setColor(0xEE16161C);
        pillBg.setStroke(dpToPx(activity, 1), theme.colors.accent);
        container.setBackground(pillBg);

        TextView label = new TextView(activity);
        label.setText("Scarlet Preview");
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.0f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        labelLp.rightMargin = dpToPx(activity, 8);
        container.addView(label, labelLp);

        container.addView(buildHudClickButton(
                activity,
                "Tune",
                0xFF2B2B36,
                0xFFFFFFFF,
                v -> {
                    previewPanelExpanded = true;
                    syncPreviewHud(activity, true);
                }
        ));
        container.addView(buildHudClickButton(
                activity,
                "Apply",
                theme.colors.accent,
                theme.colors.onAccent,
                v -> dispatchPreviewAction(activity, ScarletConfig.ACTION_PREVIEW_APPLY, true)
        ));
        container.addView(buildHudClickButton(
                activity,
                "Discard",
                0xFF3A1F24,
                0xFFFFB4BE,
                v -> dispatchPreviewAction(activity, ScarletConfig.ACTION_PREVIEW_DISCARD, false)
        ));
        return container;
    }

    private View buildExpandedPreviewDrawer(Activity activity, ScarletTheme theme) {
        LinearLayout card = new LinearLayout(activity);
        card.setTag(PREVIEW_HUD_TAG);
        card.setOrientation(LinearLayout.VERTICAL);
        int padH = dpToPx(activity, 14);
        int padV = dpToPx(activity, 12);
        card.setPadding(padH, padV, padH, padV);
        card.setElevation(dpToPx(activity, 14));
        card.setClickable(true);

        GradientDrawable drawerBg = new GradientDrawable();
        drawerBg.setShape(GradientDrawable.RECTANGLE);
        drawerBg.setCornerRadius(dpToPx(activity, 20));
        drawerBg.setColor(0xF014141A);
        drawerBg.setStroke(dpToPx(activity, 1), theme.colors.accent);
        card.setBackground(drawerBg);

        // Header row: title + Reset + Hide
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("Scarlet Live Preview");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.0f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        header.addView(title, titleLp);

        header.addView(buildHudClickButton(
                activity,
                "Reset",
                0xFF282832,
                0xFFD4D4DE,
                v -> {
                    ScarletTheme cur = effectiveTheme();
                    if (cur != null) {
                        previewTheme = cur
                                .withShapes(ScarletTheme.Shapes.DEFAULT)
                                .withLayout(ScarletTheme.Layout.DEFAULT)
                                .withTypography(ScarletTheme.Typography.DEFAULT);
                        hudSliderDragging = false;
                        notifyThemeChanged(true);
                    }
                }
        ));
        header.addView(buildHudClickButton(
                activity,
                "Hide",
                0xFF282832,
                0xFFFFFFFF,
                v -> {
                    previewPanelExpanded = false;
                    syncPreviewHud(activity, true);
                }
        ));
        card.addView(header);

        // Scrollable body capped to ~38% screen height so real Netflix stays visible above
        ScrollView scrollView = new ScrollView(activity);
        scrollView.setVerticalScrollBarEnabled(false);
        int maxBodyHeight = Math.round(
                activity.getResources().getDisplayMetrics().heightPixels * 0.36f);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(maxBodyHeight, dpToPx(activity, 280))
        );
        scrollLp.topMargin = dpToPx(activity, 8);
        scrollLp.bottomMargin = dpToPx(activity, 10);

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        // Horizontal preset chips
        HorizontalScrollView presetStrip = new HorizontalScrollView(activity);
        presetStrip.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);

        for (ScarletTheme.Preset preset : ScarletTheme.presets()) {
            boolean selected = preset.theme.colors.equals(theme.colors);
            chipRow.addView(buildPresetChip(activity, preset, selected));
        }
        presetStrip.addView(chipRow);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        stripLp.bottomMargin = dpToPx(activity, 10);
        body.addView(presetStrip, stripLp);

        // Live sliders: Corner Radius, Border Width, Surface Opacity, Spacing / Density, Font Scale
        body.addView(buildFloatSliderRow(
                activity,
                "Corner Radius",
                ScarletTheme.Shapes.MIN_CORNER_RADIUS_SCALE,
                ScarletTheme.Shapes.MAX_CORNER_RADIUS_SCALE,
                0.05f,
                theme.shapes.cornerRadiusScale,
                val -> String.format(Locale.US, "%.2fx", val),
                val -> applyLiveHudUpdate(cur -> cur.withCornerRadiusScale(val))
        ));
        body.addView(buildFloatSliderRow(
                activity,
                "Border Width",
                ScarletTheme.Shapes.MIN_BORDER_WIDTH_SCALE,
                ScarletTheme.Shapes.MAX_BORDER_WIDTH_SCALE,
                0.05f,
                theme.shapes.borderWidthScale,
                val -> String.format(Locale.US, "%.2fx", val),
                val -> applyLiveHudUpdate(cur -> cur.withBorderWidthScale(val))
        ));
        body.addView(buildFloatSliderRow(
                activity,
                "Surface Opacity",
                ScarletTheme.Shapes.MIN_SURFACE_OPACITY,
                ScarletTheme.Shapes.MAX_SURFACE_OPACITY,
                0.01f,
                theme.shapes.surfaceOpacity,
                val -> String.format(Locale.US, "%d%%", Math.round(val * 100.0f)),
                val -> applyLiveHudUpdate(cur -> cur.withSurfaceOpacity(val))
        ));
        body.addView(buildFloatSliderRow(
                activity,
                "Spacing / Density",
                ScarletTheme.Layout.MIN_SPACING_SCALE,
                ScarletTheme.Layout.MAX_SPACING_SCALE,
                0.01f,
                theme.layout.spacingScale,
                val -> String.format(Locale.US, "%.2fx", val),
                val -> applyLiveHudUpdate(cur -> cur.withSpacingScale(val))
        ));
        body.addView(buildFloatSliderRow(
                activity,
                "Font Scale",
                ScarletTheme.Typography.MIN_FONT_SCALE,
                ScarletTheme.Typography.MAX_FONT_SCALE,
                0.01f,
                theme.typography.fontScale,
                val -> String.format(Locale.US, "%.2fx", val),
                val -> applyLiveHudUpdate(cur -> cur.withFontScale(val))
        ));

        scrollView.addView(body);
        card.addView(scrollView, scrollLp);

        // Bottom action row: Apply | Edit in Studio | Discard
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

        actions.addView(buildHudClickButton(
                activity,
                "Discard",
                0xFF3A1F24,
                0xFFFFB4BE,
                v -> dispatchPreviewAction(activity, ScarletConfig.ACTION_PREVIEW_DISCARD, false)
        ));
        actions.addView(buildHudClickButton(
                activity,
                "Edit in Studio",
                0xFF2D2D38,
                0xFFFFFFFF,
                v -> dispatchPreviewAction(activity, ScarletConfig.ACTION_PREVIEW_EDIT, true)
        ));
        actions.addView(buildHudClickButton(
                activity,
                "Apply",
                theme.colors.accent,
                theme.colors.onAccent,
                v -> dispatchPreviewAction(activity, ScarletConfig.ACTION_PREVIEW_APPLY, true)
        ));
        card.addView(actions);

        return card;
    }

    private View buildPresetChip(Activity activity, ScarletTheme.Preset preset, boolean selected) {
        LinearLayout chip = new LinearLayout(activity);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dpToPx(activity, 10);
        int padV = dpToPx(activity, 6);
        chip.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpToPx(activity, 16));
        bg.setColor(selected ? 0xFF2D2D3D : 0xFF1F1F28);
        bg.setStroke(dpToPx(activity, selected ? 2 : 1),
                selected ? preset.theme.colors.accent : 0xFF3A3A48);
        chip.setBackground(bg);

        View dot = new View(activity);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(preset.theme.colors.accent);
        dot.setBackground(dotBg);
        int dotSize = dpToPx(activity, 10);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.rightMargin = dpToPx(activity, 6);
        chip.addView(dot, dotLp);

        TextView name = new TextView(activity);
        name.setText(preset.name);
        name.setTextColor(selected ? 0xFFFFFFFF : 0xFFD0D0DC);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        name.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        chip.addView(name);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.rightMargin = dpToPx(activity, 6);
        chip.setLayoutParams(lp);

        chip.setOnClickListener(v -> {
            ScarletTheme cur = effectiveTheme();
            ScarletTheme next = (cur != null)
                    ? preset.theme
                            .withShapes(cur.shapes)
                            .withLayout(cur.layout)
                            .withTypography(cur.typography)
                    : preset.theme;
            previewTheme = next;
            hudSliderDragging = false;
            notifyThemeChanged(true);
        });
        return chip;
    }

    private interface FloatLabelFormatter {
        String format(float value);
    }

    private interface FloatValueConsumer {
        void accept(float value);
    }

    private interface ThemeMutator {
        ScarletTheme mutate(ScarletTheme current);
    }

    private View buildFloatSliderRow(
            Activity activity,
            String labelText,
            float min,
            float max,
            float step,
            float currentValue,
            FloatLabelFormatter formatter,
            FloatValueConsumer consumer
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rowLp.bottomMargin = dpToPx(activity, 6);
        row.setLayoutParams(rowLp);

        LinearLayout labelRow = new LinearLayout(activity);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(activity);
        label.setText(labelText);
        label.setTextColor(0xFFE4E4EE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.0f);
        labelRow.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView valueView = new TextView(activity);
        valueView.setText(formatter.format(currentValue));
        valueView.setTextColor(0xFFA8A8B8);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        valueView.setTypeface(Typeface.MONOSPACE);
        labelRow.addView(valueView);
        row.addView(labelRow);

        int steps = Math.max(1, Math.round((max - min) / step));
        int initialProgress = Math.max(0, Math.min(steps, Math.round((currentValue - min) / step)));

        SeekBar seekBar = new SeekBar(activity);
        seekBar.setMax(steps);
        seekBar.setProgress(initialProgress);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                float value = Math.max(min, Math.min(max, min + (progress * step)));
                valueView.setText(formatter.format(value));
                consumer.accept(value);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                hudSliderDragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                hudSliderDragging = false;
            }
        });
        row.addView(seekBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return row;
    }

    private void applyLiveHudUpdate(ThemeMutator mutator) {
        ScarletTheme cur = effectiveTheme();
        if (cur == null) {
            return;
        }
        ScarletTheme next = mutator.mutate(cur);
        if (!next.equals(previewTheme)) {
            previewTheme = next;
            notifyThemeChanged(false);
        }
    }

    private View buildHudClickButton(
            Activity activity,
            String label,
            int bgColor,
            int textColor,
            View.OnClickListener clickListener
    ) {
        TextView btn = new TextView(activity);
        btn.setText(label);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.0f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(dpToPx(activity, 34));
        int padH = dpToPx(activity, 10);
        int padV = dpToPx(activity, 6);
        btn.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpToPx(activity, 16));
        bg.setColor(bgColor);
        btn.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.leftMargin = dpToPx(activity, 6);
        btn.setLayoutParams(lp);

        btn.setOnClickListener(clickListener);
        return btn;
    }

    private void dispatchPreviewAction(Activity activity, String action, boolean includeDraftCss) {
        // Capture current draft theme, nonce & token BEFORE clearing local preview state
        ScarletTheme draft = effectiveTheme();
        String token = previewToken;
        long currentNonce = previewNonce;

        // Immediate local & persistent kill-switch so Apply/Discard permanently ends this
        // Live Preview session and it NEVER restarts when Netflix is relaunched.
        if (ScarletConfig.ACTION_PREVIEW_DISCARD.equals(action)) {
            recordDismissedPreviewNonce(activity, currentNonce);
            previewActive = false;
            previewTheme = null;
            previewPanelExpanded = false;
            hudSliderDragging = false;
            syncPreviewHud(activity, true);
            notifyThemeChanged(true);
        } else if (ScarletConfig.ACTION_PREVIEW_APPLY.equals(action)) {
            recordDismissedPreviewNonce(activity, currentNonce);
            if (draft != null) {
                savedTheme = draft;
            }
            previewActive = false;
            previewTheme = null;
            previewPanelExpanded = false;
            hudSliderDragging = false;
            syncPreviewHud(activity, true);
            notifyThemeChanged(true);
        }

        int flags = Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT;
        String formattedDraftCss = (includeDraftCss && draft != null)
                ? ScarletThemeCss.format(draft)
                : null;

        try {
            Intent intent = new Intent(action);
            intent.setClassName(MANAGER_PACKAGE, THEME_EDITOR_ACTIVITY);
            intent.addFlags(flags);
            intent.putExtra(ScarletConfig.EXTRA_PREVIEW_ACTION, action);
            intent.putExtra(ScarletConfig.EXTRA_PREVIEW_TOKEN, token);
            if (formattedDraftCss != null) {
                intent.putExtra(ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS, formattedDraftCss);
            }
            activity.startActivity(intent);
        } catch (Throwable primaryError) {
            logDebug(Log.WARN, "Primary preview HUD intent failed for " + action + ": "
                    + primaryError.getClass().getSimpleName());
            try {
                Intent fallback = new Intent();
                fallback.setClassName(MANAGER_PACKAGE, THEME_EDITOR_ACTIVITY);
                fallback.addFlags(flags);
                fallback.putExtra(ScarletConfig.EXTRA_PREVIEW_ACTION, action);
                fallback.putExtra(ScarletConfig.EXTRA_PREVIEW_TOKEN, token);
                if (formattedDraftCss != null) {
                    fallback.putExtra(ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS, formattedDraftCss);
                }
                activity.startActivity(fallback);
            } catch (Throwable fallbackError) {
                logDebug(Log.WARN, "Fallback preview HUD intent failed for " + action + ": "
                        + fallbackError.getClass().getSimpleName());
                showHudToast(activity, "Scarlet: could not open Theme Studio ("
                        + fallbackError.getClass().getSimpleName() + ")");
            }
        }
    }

    private static void showHudToast(Activity activity, String message) {
        if (activity == null || message == null) {
            return;
        }
        try {
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                    // Toast feedback must never interfere with Netflix.
                }
            });
        } catch (Throwable ignored) {
            // Toast feedback must never interfere with Netflix.
        }
    }

    // -------------------------------------------------------------------------
    // Activity / Context & Misc Helpers
    // -------------------------------------------------------------------------

    private void initPlayerActivityReflection(NetflixMappingProfile profile) {
        try {
            playerActivityClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS),
                    false,
                    classLoader
            );
        } catch (Throwable ignored) {
            playerActivityClass = null;
        }
        try {
            nonMemberPlayerActivityClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS),
                    false,
                    classLoader
            );
        } catch (Throwable ignored) {
            nonMemberPlayerActivityClass = null;
        }
        try {
            lightboxActivityClass = Class.forName(
                    requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS),
                    false,
                    classLoader
            );
        } catch (Throwable ignored) {
            lightboxActivityClass = null;
        }
        try {
            netflixActivityClass = Class.forName(NETFLIX_ACTIVITY_CLASS, false, classLoader);
            Method method = netflixActivityClass.getMethod("isPlayerActivity");
            if (method.getReturnType() == boolean.class) {
                isPlayerActivityMethod = method;
            }
        } catch (Throwable ignored) {
            netflixActivityClass = null;
            isPlayerActivityMethod = null;
        }
    }

    private boolean isVideoPlayerResumed() {
        return isVideoPlayerActivity(currentActivityRef.get());
    }

    private boolean isVideoPlayerActivity(Activity activity) {
        if (activity == null) {
            return false;
        }
        if (isVideoPlayerClassName(activity.getClass().getName(), currentProfileOrDefault())) {
            return true;
        }
        if (playerActivityClass != null && playerActivityClass.isInstance(activity)) {
            return true;
        }
        if (nonMemberPlayerActivityClass != null
                && nonMemberPlayerActivityClass.isInstance(activity)) {
            return true;
        }
        if (lightboxActivityClass != null && lightboxActivityClass.isInstance(activity)) {
            return true;
        }
        if (netflixActivityClass != null
                && isPlayerActivityMethod != null
                && netflixActivityClass.isInstance(activity)) {
            try {
                return Boolean.TRUE.equals(isPlayerActivityMethod.invoke(activity));
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private boolean isVideoPlayerContext(Context context) {
        Context current = context;
        int depth = 0;
        while (current != null && depth < 8) {
            if (current instanceof Activity) {
                return isVideoPlayerActivity((Activity) current);
            }
            if (current instanceof ContextWrapper) {
                current = ((ContextWrapper) current).getBaseContext();
                depth++;
            } else {
                break;
            }
        }
        return false;
    }

    private static void enterHud() {
        HUD_BUILD_DEPTH.set(HUD_BUILD_DEPTH.get() + 1);
    }

    private static void exitHud() {
        int next = HUD_BUILD_DEPTH.get() - 1;
        HUD_BUILD_DEPTH.set(Math.max(0, next));
    }

    private static boolean isInsideScarletHud() {
        return HUD_BUILD_DEPTH.get() > 0;
    }

    private static boolean isSpTextUnit(long packed) {
        return (packed & TEXT_UNIT_TYPE_MASK) == TEXT_UNIT_TYPE_SP;
    }

    private static float unpackTextUnitValue(long packed) {
        return Float.intBitsToFloat((int) (packed & 0xFFFFFFFFL));
    }

    private static long packSpTextUnit(float sp) {
        return TEXT_UNIT_TYPE_SP | (Float.floatToRawIntBits(sp) & 0xFFFFFFFFL);
    }

    private static int dpToPx(Context context, int dp) {
        float density = context.getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    private static String requireSymbol(NetflixMappingProfile profile, String key)
            throws NoSuchFieldException {
        String value = profile != null ? profile.symbol(key) : null;
        if (value == null || value.isEmpty()) {
            throw new NoSuchFieldException("Missing required mapping symbol: " + key);
        }
        return value;
    }

    public static Method findViewColorDarkResolver(
            Class<?> viewResolverClass,
            String methodName
    ) throws NoSuchMethodException {
        return findSingleArgMethod(viewResolverClass, methodName, int.class);
    }

    public static Method findViewColorAppearanceResolver(
            Class<?> viewResolverClass,
            String methodName,
            Class<?> tokenColorClass
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method m : viewResolverClass.getDeclaredMethods()) {
            if (!methodName.equals(m.getName()) || m.getReturnType() != int.class) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 3
                    && (params[0] == tokenColorClass || params[0].isAssignableFrom(tokenColorClass))
                    && !params[1].isPrimitive()
                    && params[2] == int.class) {
                if (match != null) {
                    throw new NoSuchMethodException(
                            "Ambiguous view appearance color resolver "
                                    + viewResolverClass.getName() + "." + methodName);
                }
                match = m;
            }
        }
        if (match == null) {
            throw new NoSuchMethodException(
                    "Missing view appearance color resolver "
                            + viewResolverClass.getName() + "." + methodName);
        }
        return match;
    }

    public static Method findComposeColorResolver(
            Class<?> resolverClass,
            String methodName,
            Class<?> tokenColorClass
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method m : resolverClass.getDeclaredMethods()) {
            if (!methodName.equals(m.getName()) || m.getReturnType() != long.class) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 2
                    && (params[0] == tokenColorClass || params[0].isAssignableFrom(tokenColorClass))
                    && !params[1].isPrimitive()) {
                if (match != null) {
                    throw new NoSuchMethodException(
                            "Ambiguous compose color resolver " + resolverClass.getName()
                                    + "." + methodName);
                }
                match = m;
            }
        }
        if (match == null) {
            throw new NoSuchMethodException(
                    "Missing compose color resolver " + resolverClass.getName()
                            + "." + methodName);
        }
        return match;
    }

    private static Method findSingleArgMethod(
            Class<?> owner,
            String methodName,
            Class<?> returnType
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (!methodName.equals(m.getName()) || m.getReturnType() != returnType) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1 && !params[0].isPrimitive()) {
                if (match != null) {
                    throw new NoSuchMethodException(
                            "Ambiguous 1-arg method " + owner.getName() + "." + methodName);
                }
                match = m;
            }
        }
        if (match == null) {
            throw new NoSuchMethodException(
                    "Missing 1-arg method " + owner.getName() + "." + methodName);
        }
        return match;
    }

    private static Method findMethodByNameReturnAndSecondParam(
            Class<?> owner,
            String methodName,
            Class<?> returnType,
            Class<?> firstParamOrNull,
            Class<?> secondParam
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (!methodName.equals(m.getName()) || m.getReturnType() != returnType) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length != 2 || params[1] != secondParam || params[0].isPrimitive()) {
                continue;
            }
            if (firstParamOrNull != null
                    && params[0] != firstParamOrNull
                    && !params[0].isAssignableFrom(firstParamOrNull)) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException(
                        "Ambiguous 2-arg method " + owner.getName() + "." + methodName);
            }
            match = m;
        }
        if (match == null) {
            throw new NoSuchMethodException(
                    "Missing 2-arg method " + owner.getName() + "." + methodName);
        }
        return match;
    }

    private static Method findNoArgVoidMethod(Class<?> owner, String preferredName)
            throws NoSuchMethodException {
        try {
            Method exact = owner.getDeclaredMethod(preferredName);
            if (exact.getReturnType() == void.class) {
                return exact;
            }
        } catch (NoSuchMethodException ignored) {
            // Fall through to unique 0-arg void lookup for renamed builds.
        }
        Method match = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getParameterTypes().length != 0 || m.getReturnType() != void.class) {
                continue;
            }
            String name = m.getName();
            if ("invalidateSelf".equals(name) || "clearColorFilter".equals(name)) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException(
                        "Ambiguous 0-arg void method on " + owner.getName());
            }
            match = m;
        }
        if (match == null) {
            throw new NoSuchMethodException("Missing 0-arg void method on " + owner.getName());
        }
        return match;
    }

    private static Field findIntFieldPreferName(Class<?> owner, String preferredName)
            throws NoSuchFieldException {
        Field exact = owner.getDeclaredField(preferredName);
        if (exact.getType() != int.class) {
            throw new NoSuchFieldException(
                    "Field " + owner.getName() + "." + preferredName + " is not int");
        }
        return exact;
    }

    private static Field findLongFieldIfPresent(Class<?> owner, String preferredName) {
        try {
            Field exact = owner.getDeclaredField(preferredName);
            if (!Modifier.isStatic(exact.getModifiers()) && exact.getType() == long.class) {
                return exact;
            }
        } catch (NoSuchFieldException ignored) {
            // Resolved lazily from first SpanStyle instance if renamed by R8.
        }
        return null;
    }

    private static Field resolveSpanFontSizeField(Object span) {
        if (span == null) {
            return null;
        }
        try {
            for (Field f : span.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != long.class) {
                    continue;
                }
                f.setAccessible(true);
                long raw = f.getLong(span);
                if (isSpTextUnit(raw)) {
                    float sp = unpackTextUnitValue(raw);
                    if (sp >= 6.0f && sp <= 120.0f) {
                        return f;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through safely.
        }
        return null;
    }

    /**
     * Resolves Compose {@code FontFamily} static singletons ({@code [Default, SansSerif, Serif,
     * Monospace, Cursive]}) by matching {@code toString()} first so R8 field renames cannot break
     * font selection, falling back to Netflix 9.93.0 canonical field names.
     */
    public static Object[] resolveComposeFontFamilies(Class<?> fontFamilyClass) {
        Object[] out = new Object[5];
        if (fontFamilyClass == null) {
            return out;
        }
        try {
            for (Field f : fontFamilyClass.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (!fontFamilyClass.isAssignableFrom(f.getType())) {
                    continue;
                }
                f.setAccessible(true);
                Object val = f.get(null);
                if (val == null) {
                    continue;
                }
                String repr = String.valueOf(val);
                if (repr.contains("FontFamily.Default")) {
                    out[0] = val;
                } else if (repr.contains("FontFamily.SansSerif")) {
                    out[1] = val;
                } else if (repr.contains("FontFamily.Serif")) {
                    out[2] = val;
                } else if (repr.contains("FontFamily.Monospace")) {
                    out[3] = val;
                } else if (repr.contains("FontFamily.Cursive")) {
                    out[4] = val;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to legacy canonical names below.
        }
        if (out[0] == null) {
            out[0] = getStaticFieldValue(fontFamilyClass, "c");
        }
        if (out[1] == null) {
            out[1] = getStaticFieldValue(fontFamilyClass, "e");
        }
        if (out[2] == null) {
            out[2] = getStaticFieldValue(fontFamilyClass, "d");
        }
        if (out[3] == null) {
            out[3] = getStaticFieldValue(fontFamilyClass, "b");
        }
        if (out[4] == null) {
            out[4] = getStaticFieldValue(fontFamilyClass, "a");
        }
        return out;
    }

    private static Method findMethodByNameAndSuffix(
            Class<?> owner,
            String methodName,
            int paramCount,
            Class<?> secondLast,
            Class<?> last
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (!methodName.equals(m.getName())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == paramCount
                    && params[paramCount - 2] == secondLast
                    && params[paramCount - 1] == last) {
                if (match != null) {
                    throw new NoSuchMethodException("Ambiguous method " + owner.getName()
                            + "." + methodName);
                }
                match = m;
            }
        }
        if (match == null) {
            throw new NoSuchMethodException("Missing method " + owner.getName() + "." + methodName);
        }
        return match;
    }

    private static Method findMethodByNameAndPrefix(
            Class<?> owner,
            String methodName,
            Class<?> returnType,
            int paramCount,
            Class<?> firstParam
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (!methodName.equals(m.getName()) || m.getReturnType() != returnType) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == paramCount && params[0] == firstParam) {
                if (match != null) {
                    throw new NoSuchMethodException("Ambiguous method " + owner.getName()
                            + "." + methodName);
                }
                match = m;
            }
        }
        if (match == null) {
            throw new NoSuchMethodException("Missing method " + owner.getName() + "." + methodName);
        }
        return match;
    }

    private static Method findStaticMethodByParams(
            Class<?> owner,
            String preferredName,
            Class<?>... expectedParams
    ) throws NoSuchMethodException {
        try {
            Method exact = owner.getDeclaredMethod(preferredName, expectedParams);
            if (exact.getReturnType() != void.class) {
                return exact;
            }
        } catch (NoSuchMethodException ignored) {
            // Fall through to signature-only lookup for renamed builds.
        }
        Method match = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (m.getReturnType() == void.class) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length != expectedParams.length) {
                continue;
            }
            boolean same = true;
            for (int i = 0; i < params.length; i++) {
                if (params[i] != expectedParams[i]) {
                    same = false;
                    break;
                }
            }
            if (!same) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException("Ambiguous static method on " + owner.getName());
            }
            match = m;
        }
        if (match == null) {
            throw new NoSuchMethodException("Missing static method on " + owner.getName());
        }
        return match;
    }

    private static Constructor<?> findConstructorByLeadingParam(
            Class<?> owner,
            int paramCount,
            Class<?> firstParam
    ) throws NoSuchMethodException {
        return findConstructorByLeadingParams(owner, paramCount, firstParam);
    }

    private static Constructor<?> findConstructorByLeadingParams(
            Class<?> owner,
            int paramCount,
            Class<?>... leadingParams
    ) throws NoSuchMethodException {
        Constructor<?> match = null;
        for (Constructor<?> ctor : owner.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length != paramCount) {
                continue;
            }
            boolean same = true;
            for (int i = 0; i < leadingParams.length; i++) {
                if (params[i] != leadingParams[i]) {
                    same = false;
                    break;
                }
            }
            if (!same) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException("Ambiguous constructor on " + owner.getName());
            }
            match = ctor;
        }
        if (match == null) {
            throw new NoSuchMethodException("Missing constructor on " + owner.getName());
        }
        return match;
    }

    private static Method findBorderModifierBrushMethod(
            Class<?> borderFactory,
            Class<?> brushClass,
            Class<?> shapeClass
    ) {
        for (Method m : borderFactory.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 4
                    && params[0] == float.class
                    && params[2] == brushClass
                    && params[3] == shapeClass) {
                return m;
            }
        }
        return null;
    }

    private static Method findBorderModifierColorMethod(
            Class<?> borderFactory,
            Class<?> shapeClass
    ) {
        for (Method m : borderFactory.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 4
                    && params[0] == float.class
                    && params[1] == long.class
                    && params[3] == shapeClass) {
                return m;
            }
        }
        return null;
    }

    private static Field findFieldByType(
            Class<?> owner,
            Class<?> expectedType,
            String preferredName
    ) throws NoSuchFieldException {
        try {
            Field exact = owner.getDeclaredField(preferredName);
            if (exact.getType() == expectedType) {
                return exact;
            }
        } catch (NoSuchFieldException ignored) {
            // Fall through to type-only lookup for renamed builds.
        }
        Field match = null;
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType() == expectedType) {
                if (match != null) {
                    throw new NoSuchFieldException(
                            "Ambiguous field of type " + expectedType.getName()
                                    + " on " + owner.getName());
                }
                match = f;
            }
        }
        if (match == null) {
            throw new NoSuchFieldException(
                    "Missing field of type " + expectedType.getName()
                            + " on " + owner.getName());
        }
        return match;
    }

    private static Object getStaticFieldValue(Class<?> owner, String fieldName) {
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String readTokenName(Object token) {
        TokenNameAccessor accessor = tokenColorNameAccessor;
        return accessor != null ? accessor.read(token) : null;
    }

    private String readDimenTokenName(Object token) {
        TokenNameAccessor accessor = tokenDimenNameAccessor;
        if (accessor != null) {
            String value = accessor.read(token);
            if (value != null) {
                return value;
            }
        }
        TokenNameAccessor fallback = tokenColorNameAccessor;
        return fallback != null ? fallback.read(token) : null;
    }

    /**
     * R8-resilient accessor for reading a Hawkins token's canonical slug name (e.g.
     * {@code "background"}, {@code "progress--surface-track"}). Supports kept {@code Token.d()},
     * R8-renamed 0-arg {@code String} getters, R8-inlined direct {@code String} fields, and
     * runtime disambiguation when multiple {@code String} members exist.
     */
    public static final class TokenNameAccessor {
        private final List<Method> candidateMethods;
        private final List<Field> candidateFields;
        private volatile Method resolvedMethod;
        private volatile Field resolvedField;

        TokenNameAccessor(List<Method> candidateMethods, List<Field> candidateFields) {
            this.candidateMethods = candidateMethods;
            this.candidateFields = candidateFields;
            if (candidateMethods.size() == 1 && candidateFields.isEmpty()) {
                this.resolvedMethod = candidateMethods.get(0);
            } else if (candidateMethods.isEmpty() && candidateFields.size() == 1) {
                this.resolvedField = candidateFields.get(0);
            }
        }

        public String read(Object token) {
            if (token == null) {
                return null;
            }
            Method fastMethod = resolvedMethod;
            if (fastMethod != null) {
                return invokeStringMethod(fastMethod, token);
            }
            Field fastField = resolvedField;
            if (fastField != null) {
                return readStringField(fastField, token);
            }

            String fallback = null;
            for (Method method : candidateMethods) {
                String value = invokeStringMethod(method, token);
                if (value == null || value.isEmpty()) {
                    continue;
                }
                if (isLikelyHawkinsTokenName(value)) {
                    resolvedMethod = method;
                    return value;
                }
                if (fallback == null) {
                    fallback = value;
                }
            }
            for (Field field : candidateFields) {
                String value = readStringField(field, token);
                if (value == null || value.isEmpty()) {
                    continue;
                }
                if (isLikelyHawkinsTokenName(value)) {
                    resolvedField = field;
                    return value;
                }
                if (fallback == null) {
                    fallback = value;
                }
            }
            return fallback;
        }

        private static String invokeStringMethod(Method method, Object target) {
            try {
                Object value = method.invoke(target);
                return (value instanceof String) ? (String) value : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static String readStringField(Field field, Object target) {
            try {
                Object value = field.get(target);
                return (value instanceof String) ? (String) value : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /**
     * Resolves a {@link TokenNameAccessor} for any Hawkins {@code Token} subclass (obfuscated or
     * unobfuscated) by inspecting superclasses and interfaces for 0-arg {@code String} getters
     * and {@code String} fields.
     */
    public static TokenNameAccessor resolveTokenNameAccessor(Class<?> tokenSubClass) {
        if (tokenSubClass == null) {
            return null;
        }
        List<Class<?>> hierarchy = new ArrayList<>();
        Set<Class<?>> visited = new LinkedHashSet<>();
        for (Class<?> cur = tokenSubClass; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (visited.add(cur)) {
                hierarchy.add(cur);
            }
        }
        // Prefer superclass (Token) declarations over subclass members
        Collections.reverse(hierarchy);
        for (Class<?> cur : new ArrayList<>(hierarchy)) {
            for (Class<?> iface : cur.getInterfaces()) {
                if (visited.add(iface)) {
                    hierarchy.add(iface);
                }
            }
        }

        List<Method> preferredMethods = new ArrayList<>();
        List<Method> otherMethods = new ArrayList<>();
        Set<String> seenMethodNames = new LinkedHashSet<>();
        for (Class<?> owner : hierarchy) {
            for (Method m : owner.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getParameterTypes().length != 0 || m.getReturnType() != String.class) {
                    continue;
                }
                String name = m.getName();
                if ("toString".equals(name) || "getClass".equals(name)) {
                    continue;
                }
                if (!seenMethodNames.add(name)) {
                    continue;
                }
                m.setAccessible(true);
                if (TOKEN_NAME_METHOD.equals(name)
                        || "getName".equals(name)
                        || "name".equals(name)) {
                    preferredMethods.add(m);
                } else {
                    otherMethods.add(m);
                }
            }
        }
        List<Method> allMethods = new ArrayList<>(preferredMethods.size() + otherMethods.size());
        allMethods.addAll(preferredMethods);
        allMethods.addAll(otherMethods);

        List<Field> allFields = new ArrayList<>();
        for (Class<?> owner : hierarchy) {
            if (owner.isInterface()) {
                continue;
            }
            for (Field f : owner.getDeclaredFields()) {
                if (f.isSynthetic() || Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (f.getType() != String.class) {
                    continue;
                }
                f.setAccessible(true);
                allFields.add(f);
            }
        }

        if (allMethods.isEmpty() && allFields.isEmpty()) {
            return null;
        }
        return new TokenNameAccessor(allMethods, allFields);
    }

    /**
     * Returns {@code true} when {@code value} looks like a canonical Hawkins token slug such as
     * {@code "background"}, {@code "foreground-subtle"}, or {@code "progress--surface-track"}.
     */
    public static boolean isLikelyHawkinsTokenName(String value) {
        if (value == null || value.length() < 2 || value.length() > 96) {
            return false;
        }
        char first = value.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z'))) {
            return false;
        }
        for (int i = 1; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-'
                    || c == '_';
            if (!valid) {
                return false;
            }
        }
        return true;
    }

    public static Object resolveLightAppearance(Class<?> appearanceClass) {
        if (appearanceClass == null) {
            return null;
        }
        try {
            Field lightField = appearanceClass.getDeclaredField("Light");
            lightField.setAccessible(true);
            return lightField.get(null);
        } catch (Throwable ignored) {
            // Fall through to enum-constant inspection for renamed builds.
        }
        try {
            Object[] constants = appearanceClass.getEnumConstants();
            if (constants != null) {
                for (Object constant : constants) {
                    if (constant instanceof Enum<?>
                            && "light".equalsIgnoreCase(((Enum<?>) constant).name())) {
                        return constant;
                    }
                    if ("light".equalsIgnoreCase(String.valueOf(constant))) {
                        return constant;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Safe fallback: null treats all appearance calls as themeable.
        }
        return null;
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "theme_engine#" + index + " " + details);
    }

    private void logDebug(int priority, String message) {
        if (!debugLogging) {
            return;
        }
        safeLog(priority, message);
    }

    private void safeLog(int priority, String message) {
        try {
            module.log(priority, TAG, message);
        } catch (Throwable ignored) {
            // Theme diagnostics must never interfere with Netflix.
        }
    }

    private static final class GuiBaseline {
        final float[] baseRadii;
        final float[] lastAppliedRadii;
        float baseStroke;
        float lastAppliedStroke;
        int baseColor;
        int lastAppliedColor;

        GuiBaseline(float[] initialRadii, float initialStroke, int initialColor) {
            this.baseRadii = initialRadii.clone();
            this.lastAppliedRadii = initialRadii.clone();
            this.baseStroke = initialStroke;
            this.lastAppliedStroke = initialStroke;
            this.baseColor = initialColor;
            this.lastAppliedColor = initialColor;
        }
    }
}
