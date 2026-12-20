package dev.projectscarlet.hooks;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runtime UI declutter hook engine for Netflix browsing and player chrome.
 *
 * <p>Hides user-selected UI clutter surfaces via five fail-closed funnels resolved from
 * the active {@link NetflixMappingProfile}:
 * <ul>
 *   <li>Funnel A: Starcourt/DEPP section and entity skip predicate ({@code o.kzT.a(o.ksO)}).</li>
 *   <li>Funnel B: Home Billboard backdrop controller ({@code o.lOG}, {@code o.lRb}).</li>
 *   <li>Funnel C: Compose bottom navigation tab visibility ({@code o.loo}, {@code o.ocv}, {@code o.oaU}).</li>
 *   <li>Funnel D: Top Home category filter chips ({@code o.lRY.e}).</li>
 *   <li>Funnel E: Player &amp; Details Moments ("Clip") button ({@code o.joN.b}, {@code o.ntF.b} / {@code o.ntD}).</li>
 * </ul>
 *
 * <p>Strictly UI-only: never touches DRM, Widevine, media streams, authentication,
 * entitlements, or isolated processes. All policy helpers ({@link Config}, {@link TabKind},
 * {@link #shouldHideDeppElement}, {@link #shouldHideBottomTab}, {@link #shouldHideTopChip})
 * are pure Java with zero Android or {@code libxposed} dependencies in static initialization.
 */
public final class NetflixUiDeclutter {
    private static final String TAG = "ProjectScarlet";
    private static final String BOTTOM_TAB_INTERFACE =
            "com.netflix.android.widgetry.widget.tabs.BottomTab";
    private static final String GENRE_ITEM_INTERFACE =
            "com.netflix.mediaclient.servicemgr.interface_.genre.GenreItem";
    private static final String PAGE_TYPE_PREFIX = "Page:";
    private static final String BILLBOARD_SECTION_TYPE =
            "PinotSingleItemSection:PinotBillboardSectionTreatment";
    private static final String BILLBOARD_ENTITY_TOKEN = "BillboardEntityTreatment";
    private static final String MOST_WATCHED_FEATURE = "mostWatched";
    private static final String GENRE_ID_GAMES = "games";
    private static final String GENRE_ID_NEW_AND_HOT = "new&Hot";
    private static final int MAX_CHILDREN_TO_INSPECT = 64;
    private static final int MAX_LOG_EVENTS = 200;

    private static final Set<String> GAMES_FEATURES = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(
                    "popularGames",
                    "topTenGames",
                    "gamesGenre",
                    "gamesBillboard",
                    "gamesTrailer",
                    "readyToPlay",
                    "gameIdentity",
                    "recentlyReleasedGames",
                    "graphQLDefaultGamesUI",
                    "configbased_gamesplaylist",
                    "configbased_ipBasedGames",
                    "gameContentUpdate",
                    "games"
            )
    ));

    private static final String[] GAMES_TYPE_TOKENS = {
            "AppIconEntityTreatment",
            "AppIconBillboardEntityTreatment",
            "GameUpdate",
            "ContinueGameplay",
            "TrailerWithAppIcon",
            "InlineGame",
            "AppIconCrossContent"
    };

    private static final Set<String> CLIPS_FEATURES = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(
                    "verticalClipSingleModule",
                    "configbased_memberbookmarks"
            )
    ));

    private static final String[] CLIPS_TYPE_TOKENS = {
            "VerticalClip",
            "PinotMomentsEntityTreatment",
            "SportClipEntityTreatment"
    };

    private static final Set<String> PROMO_EXACT_SECTION_TYPES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "PinotSingleItemSection:PinotBannerSectionTreatment",
                    "PinotCarouselSection:PinotEmphasizedEntrypointSectionTreatment",
                    "PinotCarouselSection:PinotUnentitledAggregationStandardSectionTreatment",
                    "PinotCarouselSection:PinotUnentitledEntrypointInHeaderSectionTreatment"
            ))
    );

    private static final String[] PROMO_TYPE_TOKENS = {
            "PinotBannerWithTrailer",
            "PinotTudum",
            "PinotUnentitled",
            "PinotCompactReminder",
            "EducationEntityTreatment"
    };

    private static final Set<String> PROMO_FEATURES = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(
                    "comingSoon",
                    "reminders",
                    "trailers"
            )
    ));

    private static final String[] TOP_TEN_TYPE_TOKENS = {
            "PinotRankedBoxshotEntityTreatment",
            "PinotRankedAppIconEntityTreatment"
    };

    /** Immutable snapshot of the six user-facing UI declutter toggles (all default {@code false}). */
    public static final class Config {
        public static final Config EMPTY = new Config(false, false, false, false, false, false);

        public final boolean hideGames;
        public final boolean hideClips;
        public final boolean hideBillboard;
        public final boolean hideNewAndHot;
        public final boolean hidePromoRows;
        public final boolean hideTopTenRows;

        public Config(
                boolean hideGames,
                boolean hideClips,
                boolean hideBillboard,
                boolean hideNewAndHot,
                boolean hidePromoRows,
                boolean hideTopTenRows
        ) {
            this.hideGames = hideGames;
            this.hideClips = hideClips;
            this.hideBillboard = hideBillboard;
            this.hideNewAndHot = hideNewAndHot;
            this.hidePromoRows = hidePromoRows;
            this.hideTopTenRows = hideTopTenRows;
        }

        public boolean anyEnabled() {
            return hideGames
                    || hideClips
                    || hideBillboard
                    || hideNewAndHot
                    || hidePromoRows
                    || hideTopTenRows;
        }

        public int enabledCount() {
            int count = 0;
            if (hideGames) {
                count++;
            }
            if (hideClips) {
                count++;
            }
            if (hideBillboard) {
                count++;
            }
            if (hideNewAndHot) {
                count++;
            }
            if (hidePromoRows) {
                count++;
            }
            if (hideTopTenRows) {
                count++;
            }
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
            return hideGames == that.hideGames
                    && hideClips == that.hideClips
                    && hideBillboard == that.hideBillboard
                    && hideNewAndHot == that.hideNewAndHot
                    && hidePromoRows == that.hidePromoRows
                    && hideTopTenRows == that.hideTopTenRows;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    hideGames,
                    hideClips,
                    hideBillboard,
                    hideNewAndHot,
                    hidePromoRows,
                    hideTopTenRows
            );
        }

        @Override
        public String toString() {
            return "Config{hideGames=" + hideGames
                    + ", hideClips=" + hideClips
                    + ", hideBillboard=" + hideBillboard
                    + ", hideNewAndHot=" + hideNewAndHot
                    + ", hidePromoRows=" + hidePromoRows
                    + ", hideTopTenRows=" + hideTopTenRows + "}";
        }
    }

    /** Bottom navigation tabs that Scarlet can selectively hide. */
    public enum TabKind {
        GAMES,
        CLIPS,
        NEW_AND_HOT
    }

    // -------------------------------------------------------------------------
    // Pure-Java policy helpers (directly callable from JVM JUnit 4 tests)
    // -------------------------------------------------------------------------

    /**
     * Evaluates whether a Starcourt/DEPP section or entity should be skipped before rendering.
     *
     * <p>Never hides root {@code Page:*} elements so page scaffolding and pagination remain intact.
     */
    public static boolean shouldHideDeppElement(
            String elementType,
            String feature,
            List<String> childTypes,
            Config config
    ) {
        if (config == null || !config.anyEnabled()) {
            return false;
        }
        if (elementType != null && elementType.startsWith(PAGE_TYPE_PREFIX)) {
            return false;
        }

        if (config.hideGames) {
            if ((feature != null && GAMES_FEATURES.contains(feature))
                    || matchesAnyToken(elementType, childTypes, GAMES_TYPE_TOKENS)) {
                return true;
            }
        }

        if (config.hideClips) {
            if ((feature != null && CLIPS_FEATURES.contains(feature))
                    || matchesAnyToken(elementType, childTypes, CLIPS_TYPE_TOKENS)) {
                return true;
            }
        }

        if (config.hideBillboard) {
            if (BILLBOARD_SECTION_TYPE.equals(elementType)
                    || containsToken(elementType, BILLBOARD_ENTITY_TOKEN)
                    || anyChildContainsToken(childTypes, BILLBOARD_ENTITY_TOKEN)) {
                return true;
            }
        }

        if (config.hidePromoRows) {
            if ((elementType != null && PROMO_EXACT_SECTION_TYPES.contains(elementType))
                    || (feature != null && PROMO_FEATURES.contains(feature))
                    || matchesAnyToken(elementType, childTypes, PROMO_TYPE_TOKENS)) {
                return true;
            }
        }

        if (config.hideTopTenRows) {
            if (MOST_WATCHED_FEATURE.equals(feature)
                    || matchesAnyToken(elementType, childTypes, TOP_TEN_TYPE_TOKENS)) {
                return true;
            }
        }

        return false;
    }

    /** Evaluates whether the given bottom navigation tab should be hidden. */
    public static boolean shouldHideBottomTab(TabKind tab, Config config) {
        if (tab == null || config == null) {
            return false;
        }
        switch (tab) {
            case GAMES:
                return config.hideGames;
            case CLIPS:
                return config.hideClips;
            case NEW_AND_HOT:
                return config.hideNewAndHot;
            default:
                return false;
        }
    }

    /**
     * Pure-Java guard identifying protected system bottom tabs ({@code Home}, {@code My Netflix},
     * {@code Search}) from class names, {@code AppView}/{@code CommandValue} enum names, or
     * {@code BottomTab.Name} labels so a mis-mapped profile can never hide the Home tab.
     */
    public static boolean isProtectedBottomTabSignal(String signal) {
        if (signal == null || signal.isEmpty()) {
            return false;
        }
        String normalized = signal.trim().toLowerCase(java.util.Locale.US);
        if (normalized.isEmpty()) {
            return false;
        }
        return "home".equals(normalized)
                || "hometab".equals(normalized)
                || "homecommand".equals(normalized)
                || "browsetitles".equals(normalized)
                || normalized.endsWith(".home")
                || normalized.endsWith("$home")
                || normalized.endsWith(".hometab")
                || normalized.endsWith("$hometab")
                || "mynetflix".equals(normalized)
                || "my netflix".equals(normalized)
                || "mynetflixtab".equals(normalized)
                || "mynetflixcommand".equals(normalized)
                || normalized.endsWith(".mynetflix")
                || normalized.endsWith("$mynetflix")
                || "search".equals(normalized)
                || "searchtab".equals(normalized)
                || "searchcommand".equals(normalized)
                || normalized.endsWith(".search")
                || normalized.endsWith("$search");
    }

    /**
     * Pure-Java runtime inspection of a {@code BottomTab} instance using only side-effect-free
     * fields, {@code Enum}-returning getters ({@code AppView}, {@code CommandValue}), and
     * {@code BottomTab.Name} getters to verify it is not a protected system tab (Home / My Netflix
     * / Search).
     */
    public static boolean isProtectedBottomTabObject(Object tabInstance) {
        if (tabInstance == null) {
            return false;
        }
        Class<?> tabClass = tabInstance.getClass();
        if (isProtectedBottomTabSignal(tabClass.getName())
                || isProtectedBottomTabSignal(tabClass.getSimpleName())) {
            return true;
        }
        // 1. Side-effect-free fields (Enum, BottomTab$Name, or String)
        for (Class<?> cur = tabClass; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field field : cur.getDeclaredFields()) {
                if (field.isSynthetic() || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Class<?> ftype = field.getType();
                if (!ftype.isEnum()
                        && ftype != String.class
                        && !isBottomTabNameType(ftype)) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    if (matchesProtectedTabValue(field.get(tabInstance))) {
                        return true;
                    }
                } catch (Throwable ignored) {
                    // Ignore inaccessible field.
                }
            }
        }
        // 2. Zero-arg getters returning Enum (AppView / CommandValue) or BottomTab$Name
        for (Method method : tabClass.getMethods()) {
            if (method.isSynthetic()
                    || method.isBridge()
                    || Modifier.isStatic(method.getModifiers())
                    || method.getParameterTypes().length != 0) {
                continue;
            }
            Class<?> rtype = method.getReturnType();
            if (!rtype.isEnum() && !isBottomTabNameType(rtype)) {
                continue;
            }
            try {
                method.setAccessible(true);
                if (matchesProtectedTabValue(method.invoke(tabInstance))) {
                    return true;
                }
            } catch (Throwable ignored) {
                // Ignore getter exceptions cleanly.
            }
        }
        return false;
    }

    private static boolean isBottomTabNameType(Class<?> type) {
        if (type == null) {
            return false;
        }
        String name = type.getName();
        return name.endsWith("BottomTab$Name")
                || name.endsWith("$Name")
                || (type.getSuperclass() != null
                        && type.getSuperclass().getName().endsWith("BottomTab$Name"));
    }

    private static boolean matchesProtectedTabValue(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Enum<?>) {
            return isProtectedBottomTabSignal(((Enum<?>) value).name());
        }
        if (value instanceof String) {
            return isProtectedBottomTabSignal((String) value);
        }
        Class<?> vClass = value.getClass();
        if (isProtectedBottomTabSignal(vClass.getName())
                || isProtectedBottomTabSignal(vClass.getSimpleName())) {
            return true;
        }
        if (isBottomTabNameType(vClass)) {
            return isProtectedBottomTabSignal(String.valueOf(value));
        }
        return false;
    }

    /** Evaluates whether a Home top category filter chip with {@code genreId} should be hidden. */
    public static boolean shouldHideTopChip(String genreId, Config config) {
        if (genreId == null || config == null) {
            return false;
        }
        if (GENRE_ID_GAMES.equals(genreId)) {
            return config.hideGames;
        }
        if (GENRE_ID_NEW_AND_HOT.equals(genreId)) {
            return config.hideNewAndHot;
        }
        return false;
    }

    private static boolean matchesAnyToken(
            String elementType,
            List<String> childTypes,
            String[] tokens
    ) {
        for (String token : tokens) {
            if (containsToken(elementType, token)) {
                return true;
            }
        }
        if (childTypes != null && !childTypes.isEmpty()) {
            for (String childType : childTypes) {
                if (childType == null) {
                    continue;
                }
                for (String token : tokens) {
                    if (childType.contains(token)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean containsToken(String value, String token) {
        return value != null && value.contains(token);
    }

    private static boolean anyChildContainsToken(List<String> childTypes, String token) {
        if (childTypes == null || childTypes.isEmpty()) {
            return false;
        }
        for (String childType : childTypes) {
            if (childType != null && childType.contains(token)) {
                return true;
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Runtime hook instance state
    // -------------------------------------------------------------------------

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final String apkPath;
    private final AtomicLong eventCounter = new AtomicLong();
    private final AtomicInteger snapshotVersion = new AtomicInteger();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();
    private final Map<Class<?>, Field> chipGenreFieldCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Boolean> protectedTabClassCache = new ConcurrentHashMap<>();

    private volatile boolean enabled;
    private volatile boolean debugLogging;
    private volatile Config config = Config.EMPTY;
    private volatile NetflixRuntimeTargets runtimeTargets;
    private volatile NetflixMappingProfile mappingProfile;
    private volatile boolean profileExplicitlySet;
    private NetflixRuntimeTargets installedTargets;
    private NetflixMappingProfile installedProfile;
    private boolean installed;

    // Compose snapshot state handles for live recomposition
    private volatile Object composeRevisionState;
    private volatile Method snapshotGetMethod;
    private volatile Method snapshotSetMethod;

    // Funnel A cached reflection handles
    private volatile Class<?> deppElementBaseClass;
    private volatile Method deppElementTypeMethod;
    private volatile Method deppElementDataMethod;
    private volatile Class<?> deppContainerInterface;
    private volatile Method deppContainerChildrenMethod;
    private volatile Class<?> pinotSectionDataClass;
    private volatile Field pinotSectionLoggingField;
    private volatile Field pinotLoggingFeatureField;

    // Funnel D cached reflection handles
    private volatile Class<?> genreItemClass;
    private volatile Method genreItemGetIdMethod;

    NetflixUiDeclutter(XposedModule module) {
        this(module, null, null, null, false);
    }

    NetflixUiDeclutter(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    NetflixUiDeclutter(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private NetflixUiDeclutter(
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

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        this.runtimeTargets = targets;
        if (installed && targets != installedTargets) {
            unhookAll(true);
        }
        if (enabled && !installed && targets != null) {
            install();
            if (installed) {
                notifyConfigChanged();
            }
        }
    }

    synchronized void setMappingProfile(NetflixMappingProfile profile) {
        this.mappingProfile = profile;
        this.profileExplicitlySet = true;
        if (installed && runtimeTargets == null
                && (profile == null || !profile.equals(installedProfile))) {
            unhookAll(true);
        }
        if (enabled && !installed && (runtimeTargets != null || profile != null)) {
            install();
            if (installed) {
                notifyConfigChanged();
            }
        }
    }

    synchronized void setConfig(Config newConfig) {
        Config effective = newConfig != null ? newConfig : Config.EMPTY;
        if (effective.equals(this.config)) {
            return;
        }
        this.config = effective;
        if (installed) {
            notifyConfigChanged();
        }
    }

    synchronized void enable() {
        boolean wasEnabled = enabled;
        enabled = true;
        boolean newlyInstalled = false;
        if (!installed) {
            install();
            newlyInstalled = installed;
        }
        if (installed && (!wasEnabled || newlyInstalled)) {
            notifyConfigChanged();
        }
    }

    synchronized void disable() {
        boolean wasActive = enabled || installed;
        enabled = false;
        config = Config.EMPTY;
        if (wasActive) {
            unhookAll(true);
        }
    }

    private void unhookAll(boolean triggerRecompose) {
        final Object state = composeRevisionState;
        final Method setter = snapshotSetMethod;
        for (XposedInterface.HookHandle handle : handles) {
            try {
                handle.unhook();
            } catch (Throwable error) {
                debugLog(Log.WARN, "Could not unhook UI declutter handle: "
                        + error.getClass().getSimpleName());
            }
        }
        handles.clear();
        installed = false;
        installedTargets = null;
        installedProfile = null;
        clearReflectionCaches();
        if (triggerRecompose && state != null && setter != null) {
            postSnapshotBump(state, setter);
        }
    }

    private void clearReflectionCaches() {
        composeRevisionState = null;
        snapshotGetMethod = null;
        snapshotSetMethod = null;
        deppElementBaseClass = null;
        deppElementTypeMethod = null;
        deppElementDataMethod = null;
        deppContainerInterface = null;
        deppContainerChildrenMethod = null;
        pinotSectionDataClass = null;
        pinotSectionLoggingField = null;
        pinotLoggingFeatureField = null;
        genreItemClass = null;
        genreItemGetIdMethod = null;
        chipGenreFieldCache.clear();
    }

    private NetflixMappingProfile resolveActiveProfile() {
        NetflixMappingProfile current = mappingProfile;
        if (current != null) {
            return current;
        }
        if (profileExplicitlySet) {
            return null;
        }
        return null;
    }

    private void install() {
        NetflixRuntimeTargets targets = runtimeTargets;
        NetflixMappingProfile profile = resolveActiveProfile();
        if (targets == null && profile == null) {
            debugLog(Log.WARN,
                    "UI declutter refused: DexKit runtime targets are unavailable.");
            return;
        }

        if (targets != null) {
            initComposeSnapshotState(targets);
        } else {
            initComposeSnapshotState(profile);
        }

        List<XposedInterface.HookHandle> installedHandles = new ArrayList<>();
        int activeFunnels = 0;

        if (installDeppFilterFunnel(installedHandles, targets, profile)) {
            activeFunnels++;
        }
        if (installBillboardBackdropFunnel(installedHandles, targets, profile)) {
            activeFunnels++;
        }
        if (installBottomTabsFunnel(installedHandles, targets, profile)) {
            activeFunnels++;
        }
        if (installTopChipsFunnel(installedHandles, targets, profile)) {
            activeFunnels++;
        }
        if (installMomentsFunnel(installedHandles, targets, profile)) {
            activeFunnels++;
        }

        if (installedHandles.isEmpty()) {
            debugLog(Log.WARN, "UI declutter installed 0 hooks ("
                    + (targets != null ? "DexKit runtime targets" : "profile " + profile.versionName)
                    + ").");
            clearReflectionCaches();
            return;
        }

        handles.addAll(installedHandles);
        installedTargets = targets;
        installedProfile = profile;
        installed = true;
        debugLog(Log.INFO, "UI declutter installed (" + handles.size() + " hooks across "
                + activeFunnels + " funnels, "
                + (targets != null ? "DexKit runtime targets" : "Netflix " + profile.versionName)
                + ").");
    }

    // -------------------------------------------------------------------------
    // Funnel A: Starcourt / DEPP Element Skip (o.kzT.a(o.ksO) -> boolean)
    // -------------------------------------------------------------------------

    private boolean installDeppFilterFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets targets,
            NetflixMappingProfile profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> elemBase;
            Method typeMethod;
            Method dataMethod;
            Class<?> containerIface;
            Method childrenMethod;
            Class<?> sectionData;
            Field loggingField;
            Field featureField;
            Method skipMethod;

            if (targets != null) {
                elemBase = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS);
                typeMethod = requireTargetMethod(
                        targets, NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD);
                dataMethod = requireTargetMethod(
                        targets, NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD);
                containerIface = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE);
                childrenMethod = requireTargetMethod(
                        targets, NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD);
                sectionData = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS);
                loggingField = requireTargetField(
                        targets, NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD);
                featureField = requireTargetField(
                        targets, NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD);
                skipMethod = requireTargetMethod(
                        targets, NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD);
            } else {
                elemBase = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS),
                        false,
                        classLoader
                );
                typeMethod = elemBase.getDeclaredMethod(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD));
                dataMethod = elemBase.getDeclaredMethod(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD));
                containerIface = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE),
                        false,
                        classLoader
                );
                childrenMethod = containerIface.getDeclaredMethod(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD));
                sectionData = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS),
                        false,
                        classLoader
                );
                loggingField = sectionData.getDeclaredField(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD));
                featureField = loggingField.getType().getDeclaredField(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD));
                Class<?> registryClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS),
                        false,
                        classLoader
                );
                skipMethod = registryClass.getDeclaredMethod(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD),
                        elemBase
                );
            }

            if (typeMethod.getReturnType() != String.class
                    || typeMethod.getParameterTypes().length != 0) {
                throw new NoSuchMethodException("DEPP element type method does not return String");
            }
            typeMethod.setAccessible(true);

            if (dataMethod.getReturnType() == void.class
                    || dataMethod.getParameterTypes().length != 0) {
                throw new NoSuchMethodException("DEPP element data method returns void");
            }
            dataMethod.setAccessible(true);

            if (!containerIface.isInterface()) {
                throw new ClassCastException("DEPP container symbol is not an interface");
            }
            if (!List.class.isAssignableFrom(childrenMethod.getReturnType())
                    || childrenMethod.getParameterTypes().length != 0) {
                throw new NoSuchMethodException("DEPP container children method does not return List");
            }
            childrenMethod.setAccessible(true);

            if (loggingField.getDeclaringClass() != sectionData) {
                throw new NoSuchFieldException("Pinot logging field owner mismatch");
            }
            loggingField.setAccessible(true);

            if (featureField.getType() != String.class
                    || featureField.getDeclaringClass() != loggingField.getType()) {
                throw new NoSuchFieldException("Pinot logging feature field is not String");
            }
            featureField.setAccessible(true);

            Class<?>[] skipParams = skipMethod.getParameterTypes();
            if (skipMethod.getReturnType() != boolean.class
                    || skipParams.length != 1
                    || skipParams[0] != elemBase) {
                throw new NoSuchMethodException("DEPP filter skip method signature mismatch");
            }

            deppElementBaseClass = elemBase;
            deppElementTypeMethod = typeMethod;
            deppElementDataMethod = dataMethod;
            deppContainerInterface = containerIface;
            deppContainerChildrenMethod = childrenMethod;
            pinotSectionDataClass = sectionData;
            pinotSectionLoggingField = loggingField;
            pinotLoggingFeatureField = featureField;

            funnelPending.add(module.hook(skipMethod).intercept(chain -> {
                touchSnapshotState();
                Config current = config;
                if (!enabled || current == null || !current.anyEnabled()) {
                    return chain.proceed();
                }
                Object element = chain.getArgs().get(0);
                if (element != null && evaluateDeppElement(element, current)) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            }));

            target.addAll(funnelPending);
            return true;
        } catch (Throwable error) {
            unhookPending(funnelPending);
            debugLog(Log.WARN, "Declutter Funnel A (DEPP filter) failed closed: "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    private boolean evaluateDeppElement(Object element, Config current) {
        try {
            Method typeMethod = deppElementTypeMethod;
            Method dataMethod = deppElementDataMethod;
            Class<?> elemBase = deppElementBaseClass;
            Class<?> containerIface = deppContainerInterface;
            Method childrenMethod = deppContainerChildrenMethod;
            Class<?> sectionData = pinotSectionDataClass;
            Field loggingField = pinotSectionLoggingField;
            Field featureField = pinotLoggingFeatureField;
            if (typeMethod == null || dataMethod == null || elemBase == null) {
                return false;
            }

            Object rawType = typeMethod.invoke(element);
            String elementType = rawType instanceof String ? (String) rawType : null;
            if (elementType != null && elementType.startsWith(PAGE_TYPE_PREFIX)) {
                return false;
            }

            String feature = null;
            if (sectionData != null && loggingField != null && featureField != null) {
                Object data = dataMethod.invoke(element);
                if (data != null && sectionData.isInstance(data)) {
                    Object logging = loggingField.get(data);
                    if (logging != null) {
                        Object rawFeature = featureField.get(logging);
                        if (rawFeature instanceof String) {
                            feature = (String) rawFeature;
                        }
                    }
                }
            }

            List<String> childTypes = null;
            if (containerIface != null
                    && childrenMethod != null
                    && containerIface.isInstance(element)) {
                Object rawChildren = childrenMethod.invoke(element);
                if (rawChildren instanceof List<?>) {
                    List<?> children = (List<?>) rawChildren;
                    int size = children.size();
                    if (size > 0) {
                        int limit = Math.min(size, MAX_CHILDREN_TO_INSPECT);
                        List<String> collected = new ArrayList<>(limit);
                        for (int i = 0; i < limit; i++) {
                            Object child = children.get(i);
                            if (child != null && elemBase.isInstance(child)) {
                                Object rawChildType = typeMethod.invoke(child);
                                if (rawChildType instanceof String) {
                                    collected.add((String) rawChildType);
                                }
                            }
                        }
                        childTypes = collected;
                    }
                }
            }

            boolean hidden = shouldHideDeppElement(elementType, feature, childTypes, current);
            if (hidden) {
                logBounded("depp_skip type=" + elementType + " feature=" + feature);
            }
            return hidden;
        } catch (Throwable ignored) {
            // Never disrupt Compose Lolomo rendering.
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Funnel B: Billboard Backdrop Controller (o.lOG & o.lRb)
    // -------------------------------------------------------------------------

    private boolean installBillboardBackdropFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets targets,
            NetflixMappingProfile profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> elemBase;
            Class<?> controllerClass;
            Class<?> uiBgClass;
            if (targets != null) {
                elemBase = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS);
                controllerClass = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS);
                uiBgClass = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS);
            } else {
                elemBase = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS),
                        false,
                        classLoader
                );
                controllerClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS),
                        false,
                        classLoader
                );
                uiBgClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS),
                        false,
                        classLoader
                );
            }

            List<Method> controllerMethods = new ArrayList<>();
            for (Method method : controllerClass.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                int mods = method.getModifiers();
                if (!Modifier.isPublic(mods) || Modifier.isStatic(mods)) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if ((params.length == 1 || params.length == 2) && params[0] == elemBase) {
                    controllerMethods.add(method);
                }
            }
            if (controllerMethods.isEmpty()) {
                throw new NoSuchMethodException("No billboard controller methods matching o.ksO");
            }

            Method uiBgMethod = null;
            for (Method method : uiBgClass.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                if (!Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 1
                        && params[0] == elemBase
                        && method.getReturnType() == Integer.class) {
                    if (uiBgMethod != null) {
                        throw new NoSuchMethodException("Ambiguous billboard UI background method");
                    }
                    uiBgMethod = method;
                }
            }
            if (uiBgMethod == null) {
                throw new NoSuchMethodException("Missing static Integer(o.ksO) method on "
                        + uiBgClass.getName());
            }

            for (Method method : controllerMethods) {
                funnelPending.add(module.hook(method).intercept(chain -> {
                    if (enabled && config.hideBillboard) {
                        logBounded("billboard_bg_suppressed=" + method.getName());
                        return null;
                    }
                    return chain.proceed();
                }));
            }

            funnelPending.add(module.hook(uiBgMethod).intercept(chain -> {
                if (enabled && config.hideBillboard) {
                    logBounded("billboard_ui_bg_suppressed");
                    return null;
                }
                return chain.proceed();
            }));

            target.addAll(funnelPending);
            return true;
        } catch (Throwable error) {
            unhookPending(funnelPending);
            debugLog(Log.WARN, "Declutter Funnel B (billboard backdrop) failed closed: "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Funnel C: Bottom Navigation Tabs (Games, Clips, New & Hot)
    // -------------------------------------------------------------------------

    private boolean installBottomTabsFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets targets,
            NetflixMappingProfile profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> bottomTabInterface = targets != null
                    ? targets.getClassTarget("bottomTabInterface")
                    : null;
            if (bottomTabInterface == null && classLoader != null) {
                try {
                    bottomTabInterface = Class.forName(BOTTOM_TAB_INTERFACE, false, classLoader);
                } catch (ClassNotFoundException ignored) {
                    // R8 full-mode (Netflix 9.94.0+) may obfuscate BottomTab; verify via shared interface below.
                }
            }
            String visibleMethodName;
            if (targets != null) {
                Method ifaceVisible = targets.getMethodTarget(
                        NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD);
                if (ifaceVisible == null) {
                    throw new NoSuchMethodException("Missing runtime target bottomTabVisibleMethod");
                }
                visibleMethodName = ifaceVisible.getName();
            } else {
                visibleMethodName = requireSymbol(
                        profile, NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD);
            }

            // Some Netflix releases (e.g. 9.94.0+) removed the dedicated Games bottom tab.
            // Resolve each mapped tab class independently and hook whichever tabs exist in this build.
            List<Class<?>> resolvedClasses = new ArrayList<>(3);
            List<TabKind> resolvedKinds = new ArrayList<>(3);
            String[][] tabSpecs = {
                    {NetflixMappingProfile.SYM_BOTTOM_TAB_GAMES_CLASS, TabKind.GAMES.name()},
                    {NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, TabKind.CLIPS.name()},
                    {NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, TabKind.NEW_AND_HOT.name()}
            };
            for (String[] spec : tabSpecs) {
                Class<?> tabClass;
                if (targets != null) {
                    tabClass = targets.getClassTarget(spec[0]);
                } else {
                    String className = profile.symbol(spec[0]);
                    tabClass = (className == null || className.isEmpty())
                            ? null
                            : Class.forName(className, false, classLoader);
                }
                if (tabClass == null) {
                    continue;
                }
                resolvedClasses.add(tabClass);
                resolvedKinds.add(TabKind.valueOf(spec[1]));
            }
            if (resolvedClasses.isEmpty()) {
                throw new NoSuchFieldException("No bottom tab classes resolved");
            }

            if (bottomTabInterface == null && resolvedClasses.size() >= 2) {
                Set<Class<?>> shared = new HashSet<>(Arrays.asList(resolvedClasses.get(0).getInterfaces()));
                for (int i = 1; i < resolvedClasses.size(); i++) {
                    shared.retainAll(Arrays.asList(resolvedClasses.get(i).getInterfaces()));
                }
                if (shared.isEmpty()) {
                    throw new ClassCastException(
                            "Mapped bottom tab classes share no common BottomTab interface");
                }
            }

            for (int i = 0; i < resolvedClasses.size(); i++) {
                hookBottomTab(
                        funnelPending,
                        bottomTabInterface,
                        resolvedClasses.get(i),
                        visibleMethodName,
                        resolvedKinds.get(i)
                );
            }

            target.addAll(funnelPending);
            return true;
        } catch (Throwable error) {
            unhookPending(funnelPending);
            debugLog(Log.WARN, "Declutter Funnel C (bottom tabs) failed closed: "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    private void hookBottomTab(
            List<XposedInterface.HookHandle> funnelPending,
            Class<?> bottomTabInterface,
            Class<?> tabClass,
            String visibleMethodName,
            TabKind tabKind
    ) throws Exception {
        if (bottomTabInterface != null && !bottomTabInterface.isAssignableFrom(tabClass)) {
            throw new ClassCastException(tabClass.getName() + " does not implement BottomTab");
        }
        Method visibleMethod = tabClass.getDeclaredMethod(visibleMethodName);
        if (visibleMethod.getReturnType() != boolean.class) {
            throw new NoSuchMethodException(tabClass.getName() + "." + visibleMethodName
                    + " does not return boolean");
        }
        funnelPending.add(module.hook(visibleMethod).intercept(chain -> {
            touchSnapshotState();
            if (enabled && shouldHideBottomTab(tabKind, config)) {
                Object tabInstance = chain.getThisObject();
                if (tabInstance != null && isProtectedBottomTabCached(tabInstance)) {
                    logBounded("bottom_tab_protected_skip=" + tabInstance.getClass().getName());
                    return chain.proceed();
                }
                logBounded("bottom_tab_hidden=" + tabKind.name());
                return Boolean.FALSE;
            }
            return chain.proceed();
        }));
    }

    private boolean isProtectedBottomTabCached(Object tabInstance) {
        Class<?> clazz = tabInstance.getClass();
        Boolean cached = protectedTabClassCache.get(clazz);
        if (cached != null) {
            return cached;
        }
        boolean isProtected = isProtectedBottomTabObject(tabInstance);
        protectedTabClassCache.put(clazz, isProtected);
        return isProtected;
    }

    // -------------------------------------------------------------------------
    // Funnel D: Top Home Category Filter Chips (o.lRY.e)
    // -------------------------------------------------------------------------

    private boolean installTopChipsFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets targets,
            NetflixMappingProfile profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Method builderMethod = null;
            Class<?> builderClass;
            if (targets != null) {
                builderMethod = targets.getMethodTarget(
                        NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD);
                builderClass = builderMethod != null
                        ? builderMethod.getDeclaringClass()
                        : requireTargetClass(
                                targets, NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS);
            } else {
                builderClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS),
                        false,
                        classLoader
                );
                String builderMethodName = requireSymbol(
                        profile, NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD);
                for (Method method : builderClass.getDeclaredMethods()) {
                    if (method.isSynthetic() || method.isBridge()) {
                        continue;
                    }
                    if (!Modifier.isStatic(method.getModifiers())) {
                        continue;
                    }
                    if (builderMethodName.equals(method.getName())
                            && method.getParameterTypes().length == 2
                            && method.getReturnType() != void.class) {
                        if (builderMethod != null) {
                            throw new NoSuchMethodException("Ambiguous content bar builder method");
                        }
                        builderMethod = method;
                    }
                }
            }
            if (builderMethod == null
                    || !Modifier.isStatic(builderMethod.getModifiers())
                    || builderMethod.getParameterTypes().length != 2
                    || builderMethod.getReturnType() == void.class) {
                throw new NoSuchMethodException("Missing 2-arg static content bar builder method on "
                        + builderClass.getName());
            }

            ClassLoader activeLoader = classLoader != null
                    ? classLoader
                    : builderClass.getClassLoader();
            Class<?> genreIface = Class.forName(GENRE_ITEM_INTERFACE, false, activeLoader);
            Method getIdMethod = genreIface.getMethod("getId");
            if (getIdMethod.getReturnType() != String.class) {
                throw new NoSuchMethodException("GenreItem.getId does not return String");
            }
            getIdMethod.setAccessible(true);

            genreItemClass = genreIface;
            genreItemGetIdMethod = getIdMethod;

            funnelPending.add(module.hook(builderMethod).intercept(chain -> {
                Object result = chain.proceed();
                Config current = config;
                if (!enabled
                        || result == null
                        || current == null
                        || (!current.hideGames && !current.hideNewAndHot)) {
                    return result;
                }
                filterContentBarResult(result, current);
                return result;
            }));

            target.addAll(funnelPending);
            return true;
        } catch (Throwable error) {
            unhookPending(funnelPending);
            debugLog(Log.WARN, "Declutter Funnel D (top filter chips) failed closed: "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    private void filterContentBarResult(Object loadedState, Config current) {
        try {
            for (Field field : loadedState.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (!List.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                Object rawList = field.get(loadedState);
                if (!(rawList instanceof List<?>)) {
                    continue;
                }
                List<?> original = (List<?>) rawList;
                if (original.isEmpty()) {
                    continue;
                }
                List<Object> filtered = new ArrayList<>(original.size());
                boolean removedAny = false;
                for (Object item : original) {
                    String genreId = extractChipGenreId(item);
                    if (genreId != null && shouldHideTopChip(genreId, current)) {
                        removedAny = true;
                        logBounded("top_chip_hidden=" + genreId);
                    } else {
                        filtered.add(item);
                    }
                }
                if (!removedAny) {
                    continue;
                }
                try {
                    field.set(loadedState, filtered);
                } catch (Throwable setError) {
                    // Fallback to in-place removal on the freshly allocated ArrayList.
                    Iterator<?> iterator = original.iterator();
                    while (iterator.hasNext()) {
                        String genreId = extractChipGenreId(iterator.next());
                        if (genreId != null && shouldHideTopChip(genreId, current)) {
                            iterator.remove();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Never disrupt Home header rendering.
        }
    }

    private String extractChipGenreId(Object item) {
        Class<?> genreIface = genreItemClass;
        Method getId = genreItemGetIdMethod;
        if (item == null || genreIface == null || getId == null) {
            return null;
        }
        try {
            Object genreObj;
            if (genreIface.isInstance(item)) {
                genreObj = item;
            } else {
                Field genreField = findGenreField(item.getClass(), genreIface);
                if (genreField == null) {
                    return null;
                }
                genreObj = genreField.get(item);
            }
            if (genreObj == null) {
                return null;
            }
            Object id = getId.invoke(genreObj);
            return id instanceof String ? (String) id : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Field findGenreField(Class<?> chipClass, Class<?> genreIface) {
        Field cached = chipGenreFieldCache.get(chipClass);
        if (cached != null) {
            return cached;
        }
        for (Field field : chipClass.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())
                    && genreIface.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                chipGenreFieldCache.put(chipClass, field);
                return field;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Funnel E: Player & Details Moments ("Clip") Button (o.joN & o.ntF/o.ntD)
    // -------------------------------------------------------------------------

    private boolean installMomentsFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets targets,
            NetflixMappingProfile profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Method momentsEnabledMethod;
            Class<?> flagsClass;
            Field momentsField;
            Field adsMomentsField;
            Method flagsBuildMethod;

            if (targets != null) {
                momentsEnabledMethod = requireTargetMethod(
                        targets, NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD);
                flagsClass = requireTargetClass(
                        targets, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS);
                momentsField = requireTargetField(
                        targets, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD);
                adsMomentsField = requireTargetField(
                        targets, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD);
                flagsBuildMethod = requireTargetMethod(
                        targets, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD);
            } else {
                Class<?> momentsClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS),
                        false,
                        classLoader
                );
                momentsEnabledMethod = momentsClass.getDeclaredMethod(
                        requireSymbol(profile, NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD));
                flagsClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS),
                        false,
                        classLoader
                );
                momentsField = flagsClass.getDeclaredField(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD));
                adsMomentsField = flagsClass.getDeclaredField(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD));
                Class<?> flagsBuilderClass = Class.forName(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS),
                        false,
                        classLoader
                );
                flagsBuildMethod = flagsBuilderClass.getDeclaredMethod(
                        requireSymbol(profile, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD));
            }

            if (momentsEnabledMethod.getReturnType() != boolean.class
                    || momentsEnabledMethod.getParameterTypes().length != 0) {
                throw new NoSuchMethodException("MomentsFeatures enabled method does not return boolean");
            }
            if (momentsField.getType() != boolean.class
                    || momentsField.getDeclaringClass() != flagsClass) {
                throw new NoSuchFieldException("PlayerFeatureFlags momentsEnabled field is not boolean");
            }
            momentsField.setAccessible(true);

            if (adsMomentsField.getType() != boolean.class
                    || adsMomentsField.getDeclaringClass() != flagsClass) {
                throw new NoSuchFieldException(
                        "PlayerFeatureFlags isMomentsForAdsPlanEnabled field is not boolean");
            }
            adsMomentsField.setAccessible(true);

            if (flagsBuildMethod.getReturnType() != flagsClass
                    || flagsBuildMethod.getParameterTypes().length != 0) {
                throw new NoSuchMethodException("PlayerFeatureFlags builder does not return "
                        + flagsClass.getName());
            }

            funnelPending.add(module.hook(momentsEnabledMethod).intercept(chain -> {
                if (enabled && config.hideClips) {
                    logBounded("moments_feature_hidden");
                    return Boolean.FALSE;
                }
                return chain.proceed();
            }));

            funnelPending.add(module.hook(flagsBuildMethod).intercept(chain -> {
                Object flags = chain.proceed();
                if (enabled && flags != null && config.hideClips) {
                    try {
                        momentsField.setBoolean(flags, false);
                        adsMomentsField.setBoolean(flags, false);
                        logBounded("player_moments_flags_cleared");
                    } catch (Throwable ignored) {
                        // Never disrupt player startup.
                    }
                }
                return flags;
            }));

            target.addAll(funnelPending);
            return true;
        } catch (Throwable error) {
            unhookPending(funnelPending);
            debugLog(Log.WARN, "Declutter Funnel E (player Moments) failed closed: "
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Compose Snapshot MutableState for live recomposition
    // -------------------------------------------------------------------------

    private void initComposeSnapshotState(NetflixRuntimeTargets targets) {
        try {
            Method createMethod = targets.getMethodTarget(
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD);
            Method getMethod = targets.getMethodTarget(
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD);
            Method setMethod = targets.getMethodTarget(
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD);
            if (createMethod == null || getMethod == null
                    || !Modifier.isStatic(createMethod.getModifiers())
                    || createMethod.getParameterTypes().length != 1
                    || createMethod.getParameterTypes()[0] != Object.class
                    || getMethod.getParameterTypes().length != 0
                    || getMethod.getReturnType() != Object.class) {
                throw new NoSuchMethodException("Runtime Compose snapshot methods are incomplete");
            }
            createMethod.setAccessible(true);
            getMethod.setAccessible(true);

            Object state = createMethod.invoke(null, Integer.valueOf(0));
            if (state == null || !getMethod.getDeclaringClass().isInstance(state)) {
                throw new NoSuchMethodException("Runtime Compose snapshot state mismatch");
            }
            if (setMethod == null) {
                Class<?> stateClass = targets.getClassTarget(
                        NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS);
                if (stateClass == null) {
                    stateClass = state.getClass();
                }
                setMethod = resolveSnapshotStateSetter(stateClass, null, getMethod.getName());
            }
            if (setMethod == null
                    || setMethod.getReturnType() != void.class
                    || !Arrays.equals(setMethod.getParameterTypes(), new Class<?>[]{Object.class})
                    || !setMethod.getDeclaringClass().isInstance(state)) {
                throw new NoSuchMethodException("Runtime Compose snapshot setter mismatch");
            }
            setMethod.setAccessible(true);
            composeRevisionState = state;
            snapshotGetMethod = getMethod;
            snapshotSetMethod = setMethod;
        } catch (Throwable error) {
            debugLog(Log.WARN, "Declutter Compose snapshot state init skipped: "
                    + error.getClass().getSimpleName());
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
            debugLog(Log.WARN, "Declutter Compose snapshot state init skipped: "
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

    private void notifyConfigChanged() {
        Object state = composeRevisionState;
        Method setter = snapshotSetMethod;
        if (state == null || setter == null) {
            return;
        }
        postSnapshotBump(state, setter);
    }

    private void postSnapshotBump(Object state, Method setter) {
        try {
            Handler mainHandler = new Handler(Looper.getMainLooper());
            mainHandler.post(() -> {
                try {
                    setter.invoke(state, Integer.valueOf(snapshotVersion.incrementAndGet()));
                } catch (Throwable ignored) {
                    // Never disrupt UI thread.
                }
            });
        } catch (Throwable ignored) {
            // Main looper unavailable during early init.
        }
    }

    // -------------------------------------------------------------------------
    // Helpers & diagnostics
    // -------------------------------------------------------------------------

    private static Class<?> requireTargetClass(NetflixRuntimeTargets targets, String key) {
        Class<?> resolved = targets.getClassTarget(key);
        if (resolved == null) {
            throw new IllegalStateException("Missing required runtime target class '" + key + "'");
        }
        return resolved;
    }

    private static Method requireTargetMethod(NetflixRuntimeTargets targets, String key) {
        Method resolved = targets.getMethodTarget(key);
        if (resolved == null) {
            throw new IllegalStateException("Missing required runtime target method '" + key + "'");
        }
        return resolved;
    }

    private static Field requireTargetField(NetflixRuntimeTargets targets, String key) {
        Field resolved = targets.getFieldTarget(key);
        if (resolved == null) {
            throw new IllegalStateException("Missing required runtime target field '" + key + "'");
        }
        return resolved;
    }

    private static String requireSymbol(NetflixMappingProfile profile, String key) {
        String value = profile.symbol(key);
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("Missing required symbol '" + key + "' in profile");
        }
        return value;
    }

    private static void unhookPending(List<XposedInterface.HookHandle> pending) {
        for (XposedInterface.HookHandle handle : pending) {
            try {
                handle.unhook();
            } catch (Throwable ignored) {
                // Fail closed; do not leave partial hooks installed.
            }
        }
        pending.clear();
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "ui_declutter#" + index + " " + details);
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
            // Diagnostics must never interfere with Netflix UI or playback.
        }
    }
}
