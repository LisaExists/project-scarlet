package dev.projectscarlet.hooks;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Constructor;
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
 * the active {@link NetflixRuntimeTargets}:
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
    private volatile boolean runtimeTargetsExplicitlySet;
    private NetflixRuntimeTargets installedTargets;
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

    NetflixUiDeclutter(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    NetflixUiDeclutter(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixRuntimeTargets profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private NetflixUiDeclutter(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixRuntimeTargets profile,
            boolean runtimeTargetsExplicitlySet
    ) {
        this.module = module;
        this.classLoader = classLoader;
        this.apkPath = apkPath;
        this.runtimeTargets = profile;
        this.runtimeTargetsExplicitlySet = runtimeTargetsExplicitlySet;
    }

    void setDebugLogging(boolean debugLogging) {
        this.debugLogging = debugLogging;
    }

    synchronized void setRuntimeTargets(NetflixRuntimeTargets profile) {
        this.runtimeTargets = profile;
        this.runtimeTargetsExplicitlySet = true;
        if (installed && (profile == null || profile != installedTargets)) {
            unhookAll(true);
        }
        if (enabled && !installed && profile != null) {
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

    private void install() {
        NetflixRuntimeTargets profile = resolveRuntimeTargets();
        if (profile == null) {
            debugLog(Log.WARN,
                    "UI declutter refused: Netflix build has no validated runtime targets.");
            return;
        }

        initComposeSnapshotState(profile);

        List<XposedInterface.HookHandle> installedHandles = new ArrayList<>();
        int activeFunnels = 0;

        if (installDeppFilterFunnel(installedHandles, profile)) {
            activeFunnels++;
        }
        if (installBillboardBackdropFunnel(installedHandles, profile)) {
            activeFunnels++;
        }
        if (installBottomTabsFunnel(installedHandles, profile)) {
            activeFunnels++;
        }
        if (installTopChipsFunnel(installedHandles, profile)) {
            activeFunnels++;
        }
        if (installMomentsFunnel(installedHandles, profile)) {
            activeFunnels++;
        }

        if (installedHandles.isEmpty()) {
            debugLog(Log.WARN, "UI declutter installed 0 hooks for Netflix "
                    + "runtime-discovered" + " (hasDeclutterSymbols="
                    + profile.hasDeclutterSymbols() + ").");
            clearReflectionCaches();
            return;
        }

        handles.addAll(installedHandles);
        installedTargets = profile;
        installed = true;
        debugLog(Log.INFO, "UI declutter installed (" + handles.size() + " hooks across "
                + activeFunnels + " funnels, Netflix " + "runtime-discovered" + ").");
    }

    // -------------------------------------------------------------------------
    // Funnel A: Starcourt / DEPP Element Skip (o.kzT.a(o.ksO) -> boolean)
    // -------------------------------------------------------------------------

    private boolean installDeppFilterFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> elemBase = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_BASE_CLASS);
            Method typeMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_TYPE_METHOD);
            if (typeMethod.getReturnType() != String.class
                    || typeMethod.getParameterTypes().length != 0
                    || !elemBase.isAssignableFrom(typeMethod.getDeclaringClass())) {
                throw new NoSuchMethodException("Invalid discovered DEPP element type accessor");
            }

            Method dataMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_DATA_METHOD);
            if (dataMethod.getReturnType() == void.class
                    || dataMethod.getParameterTypes().length != 0
                    || !elemBase.isAssignableFrom(dataMethod.getDeclaringClass())) {
                throw new NoSuchMethodException("Invalid discovered DEPP element data accessor");
            }

            Class<?> containerIface = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_INTERFACE);
            if (!containerIface.isInterface()) {
                throw new ClassCastException("Discovered DEPP container target is not an interface");
            }
            Method childrenMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_CHILDREN_METHOD);
            if (!List.class.isAssignableFrom(childrenMethod.getReturnType())
                    || childrenMethod.getParameterTypes().length != 0
                    || !containerIface.isAssignableFrom(childrenMethod.getDeclaringClass())) {
                throw new NoSuchMethodException("Invalid discovered DEPP children accessor");
            }

            Class<?> sectionData = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_PINOT_SECTION_DATA_CLASS);
            Field loggingField = requireFieldTarget(
                    profile, NetflixRuntimeSymbols.SYM_PINOT_SECTION_LOGGING_FIELD);
            if (!sectionData.isAssignableFrom(loggingField.getDeclaringClass())) {
                throw new NoSuchFieldException("Discovered section logging field has wrong owner");
            }

            Field featureField = requireFieldTarget(
                    profile, NetflixRuntimeSymbols.SYM_PINOT_LOGGING_FEATURE_FIELD);
            if (featureField.getType() != String.class
                    || !loggingField.getType().isAssignableFrom(featureField.getDeclaringClass())) {
                throw new NoSuchFieldException("Invalid discovered Pinot logging feature field");
            }

            Class<?> registryClass = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_FILTER_REGISTRY_CLASS);
            Method skipMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_FILTER_SKIP_METHOD);
            if (skipMethod.getReturnType() != boolean.class
                    || !java.util.Arrays.equals(skipMethod.getParameterTypes(),
                            new Class<?>[]{elemBase})
                    || !registryClass.isAssignableFrom(skipMethod.getDeclaringClass())) {
                throw new NoSuchMethodException("Invalid discovered DEPP filter predicate");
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
            NetflixRuntimeTargets profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> elemBase = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_BASE_CLASS);
            Class<?> controllerClass = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_BILLBOARD_BG_CONTROLLER_CLASS);
            Class<?> uiBgClass = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_BILLBOARD_UI_BG_CLASS);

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
            NetflixRuntimeTargets profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> bottomTabInterface = profile.getClassTarget(
                    NetflixRuntimeSymbols.SYM_BOTTOM_TAB_INTERFACE_CLASS);
            Method interfaceVisibilityMethod = profile.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_BOTTOM_TAB_VISIBLE_METHOD);
            if (bottomTabInterface == null || interfaceVisibilityMethod == null
                    || interfaceVisibilityMethod.getReturnType() != boolean.class
                    || interfaceVisibilityMethod.getParameterTypes().length != 0) {
                throw new NoSuchMethodException("Runtime BottomTab visibility contract unavailable");
            }

            int discoveredTabs = 0;
            for (Map.Entry<String, Class<?>> entry : profile.getClasses().entrySet()) {
                if (!entry.getKey().startsWith(
                        NetflixRuntimeSymbols.SYM_BOTTOM_TAB_IMPLEMENTATION_CLASS_PREFIX)
                        || !entry.getKey().endsWith("Class")) {
                    continue;
                }
                hookBottomTab(funnelPending, bottomTabInterface,
                        entry.getValue(), interfaceVisibilityMethod);
                discoveredTabs++;
            }
            if (discoveredTabs == 0) {
                throw new NoSuchFieldException("No BottomTab implementations were discovered");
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
            Method interfaceVisibilityMethod
    ) throws Exception {
        if (bottomTabInterface == null || !bottomTabInterface.isAssignableFrom(tabClass)) {
            throw new ClassCastException(tabClass.getName() + " does not implement BottomTab");
        }
        Method visibleMethod = resolveDeclaredOrSuperMethod(
                tabClass, interfaceVisibilityMethod.getName(),
                interfaceVisibilityMethod.getParameterTypes());
        if (visibleMethod == null || visibleMethod.getReturnType() != boolean.class
                || visibleMethod.getParameterTypes().length != 0) {
            throw new NoSuchMethodException("Missing concrete BottomTab visibility method on "
                    + tabClass.getName());
        }
        funnelPending.add(module.hook(visibleMethod).intercept(chain -> {
            touchSnapshotState();
            if (!enabled) return chain.proceed();
            Object tabInstance = chain.getThisObject();
            if (tabInstance != null && isProtectedBottomTabCached(tabInstance)) {
                return chain.proceed();
            }
            TabKind tabKind = classifyBottomTab(tabInstance, bottomTabInterface);
            if (shouldHideBottomTab(tabKind, config)) {
                logBounded("bottom_tab_hidden=" + tabKind.name());
                return Boolean.FALSE;
            }
            return chain.proceed();
        }));
    }

    private TabKind classifyBottomTab(Object tabInstance, Class<?> bottomTabInterface) {
        if (tabInstance == null || bottomTabInterface == null) return null;
        TabKind match = null;
        for (Method method : bottomTabInterface.getMethods()) {
            if (method.getParameterTypes().length != 0
                    || !method.getReturnType().isEnum()) {
                continue;
            }
            try {
                Object value = method.invoke(tabInstance);
                TabKind candidate = tabKindFromSignal(value);
                if (candidate == null) continue;
                if (match != null && match != candidate) return null;
                match = candidate;
            } catch (Throwable ignored) {
                // Optional enum-valued identity accessors are evaluated independently.
            }
        }
        return match;
    }

    private static TabKind tabKindFromSignal(Object value) {
        if (value == null) return null;
        String signal = value instanceof Enum
                ? ((Enum<?>) value).name()
                : String.valueOf(value);
        String normalized = signal.toLowerCase(java.util.Locale.US)
                .replace("_", "").replace("-", "").replace(" ", "");
        if (normalized.contains("game")) return TabKind.GAMES;
        if (normalized.contains("clip")) return TabKind.CLIPS;
        if (normalized.contains("newandhot") || normalized.contains("upnext")) {
            return TabKind.NEW_AND_HOT;
        }
        return null;
    }

    private boolean isProtectedBottomTabCached(Object tabInstance) {
        // The same implementation class may represent different enum-backed tabs. Do not
        // cache this by class: always inspect the instance to avoid hiding Home/Search.
        return isProtectedBottomTabObject(tabInstance);
    }

    // -------------------------------------------------------------------------
    // Funnel D: Top Home Category Filter Chips (o.lRY.e)
    // -------------------------------------------------------------------------

    private boolean installTopChipsFunnel(
            List<XposedInterface.HookHandle> target,
            NetflixRuntimeTargets profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> genreIface = Class.forName(GENRE_ITEM_INTERFACE, false, classLoader);
            Method getIdMethod = profile.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_GENRE_ITEM_IDENTIFIER_METHOD);
            if (getIdMethod == null
                    || getIdMethod.isSynthetic()
                    || getIdMethod.isBridge()
                    || Modifier.isStatic(getIdMethod.getModifiers())
                    || getIdMethod.getParameterTypes().length != 0
                    || getIdMethod.getReturnType() != String.class
                    || (!genreIface.isAssignableFrom(getIdMethod.getDeclaringClass())
                    && !getIdMethod.getDeclaringClass().isAssignableFrom(genreIface))) {
                throw new NoSuchMethodException(
                        "Runtime GenreItem identifier method is missing or invalid");
            }
            getIdMethod.setAccessible(true);

            Class<?> builderClass = profile.getClassTarget(
                    NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_CLASS);
            Method builderMethod = profile.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_METHOD);
            Class<?> serverElementClass = profile.getClassTarget(
                    NetflixRuntimeSymbols.SYM_PINOT_SERVER_ELEMENT_CLASS);
            if (builderClass == null || serverElementClass == null || builderMethod == null) {
                throw new NoSuchMethodException("Home category builder targets are unavailable");
            }
            Class<?>[] builderParams = builderMethod.getParameterTypes();
            if (builderMethod.getDeclaringClass() != builderClass
                    || Modifier.isStatic(builderMethod.getModifiers())
                    || builderParams.length != 2
                    || builderParams[0] != serverElementClass
                    || builderMethod.getReturnType() == void.class) {
                throw new NoSuchMethodException("Discovered Home category builder signature changed");
            }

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
            NetflixRuntimeTargets profile
    ) {
        List<XposedInterface.HookHandle> funnelPending = new ArrayList<>();
        try {
            Class<?> flagsClass = profile.getClassTarget(
                    NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CLASS);
            Constructor<?> flagsConstructor = profile.getConstructorTarget(
                    NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CONSTRUCTOR);
            if (flagsClass == null || flagsConstructor == null
                    || flagsConstructor.getDeclaringClass() != flagsClass) {
                throw new NoSuchMethodException(
                        "Validated PlayerFeatureFlags constructor target unavailable");
            }
            Class<?>[] parameters = flagsConstructor.getParameterTypes();
            if (parameters.length != 21
                    || parameters[2] != boolean.class
                    || parameters[3] != boolean.class
                    || parameters[12].isPrimitive()
                    || parameters[13] != parameters[12]) {
                throw new NoSuchMethodException(
                        "PlayerFeatureFlags constructor signature does not match discovered model");
            }

            funnelPending.add(module.hook(flagsConstructor).intercept(chain -> {
                if (!enabled || !config.hideClips) {
                    return chain.proceed();
                }
                Object[] arguments = new Object[parameters.length];
                for (int i = 0; i < arguments.length; i++) {
                    arguments[i] = chain.getArgs().get(i);
                }
                // Constructor order is confirmed by PlayerFeatureFlags.toString(): moments
                // flags are arguments 2 and 3 (momentsEnabled/isMomentsForAdsPlanEnabled).
                arguments[2] = Boolean.FALSE;
                arguments[3] = Boolean.FALSE;
                logBounded("player_moments_flags_cleared");
                return chain.proceed(arguments);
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

    private void initComposeSnapshotState(NetflixRuntimeTargets profile) {
        try {
            Class<?> factoryClass = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS);
            Class<?> stateClass = requireClassTarget(
                    profile, NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_CLASS);
            Method createMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD);
            Method getMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_METHOD);
            Method setMethod = requireMethodTarget(
                    profile, NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD);
            if (!Modifier.isStatic(createMethod.getModifiers())
                    || createMethod.getParameterTypes().length != 1
                    || createMethod.getParameterTypes()[0] != Object.class
                    || !stateClass.isAssignableFrom(createMethod.getReturnType())
                    || getMethod.getParameterTypes().length != 0
                    || setMethod.getParameterTypes().length != 1) {
                throw new NoSuchMethodException("Invalid Compose snapshot runtime targets");
            }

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

    private static Method resolveDeclaredOrSuperMethod(
            Class<?> clazz, String name, Class<?>... parameterTypes
    ) {
        for (Class<?> current = clazz;
             current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameterTypes);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // Search the next superclass.
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Class<?> requireClassTarget(
            NetflixRuntimeTargets targets, String key
    ) {
        Class<?> value = targets == null ? null : targets.getClassTarget(key);
        if (value == null) throw new IllegalStateException("Missing runtime class target: " + key);
        return value;
    }

    private static Method requireMethodTarget(
            NetflixRuntimeTargets targets, String key
    ) {
        Method value = targets == null ? null : targets.getMethodTarget(key);
        if (value == null) throw new IllegalStateException("Missing runtime method target: " + key);
        return value;
    }

    private static Field requireFieldTarget(
            NetflixRuntimeTargets targets, String key
    ) {
        Field value = targets == null ? null : targets.getFieldTarget(key);
        if (value == null) throw new IllegalStateException("Missing runtime field target: " + key);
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
