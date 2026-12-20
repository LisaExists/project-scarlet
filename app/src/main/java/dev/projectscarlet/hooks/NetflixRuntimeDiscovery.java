package dev.projectscarlet.hooks;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.FieldsMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.query.matchers.ParameterMatcher;
import org.luckypray.dexkit.query.matchers.ParametersMatcher;
import org.luckypray.dexkit.query.matchers.base.OpCodesMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;
import org.luckypray.dexkit.result.UsingFieldData;
import org.luckypray.dexkit.result.UsingNumberData;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Discovers Netflix implementation symbols and AAPT2 resource targets from the installed APK
 * at runtime using DexKit semantic queries and pure-Java APK/DEX inspection.
 *
 * <p>Unlike a version-specific build registry, this resolver never compares an installed DEX
 * hash against a release allow-list. Stable semantic evidence (string constants, method/field
 * structure, cross-class type graphs, and resource table palette values) is used to locate
 * candidates, and ambiguous matches are rejected fail-closed.
 */
public final class NetflixRuntimeDiscovery {
    static final int CACHE_VERSION = 2;

    private static final String VOD_INGEST_ANCHOR =
            "HydrationRequestObservation(locationMs=";
    private static final String PAUSE_EVENT_ANCHOR =
            "PlayerPaused(pauseAdsPlayerData=";
    private static final String PLAYGRAPH_BROKER_ANCHOR = "AdsPlaygraphBroker";
    private static final String SEGMENT_TIMESTAMP_ANCHOR = "PlaylistTimestamp";
    private static final String PLAYER_ACTIVITY_NAME =
            "com.netflix.mediaclient.ui.player.PlayerActivity";
    private static final String NETFLIX_ACTIVITY_NAME =
            "com.netflix.mediaclient.android.activity.NetflixActivity";
    private static final String BOTTOM_TAB_INTERFACE =
            "com.netflix.android.widgetry.widget.tabs.BottomTab";
    private static final String BOTTOM_TAB_NAME_CLASS =
            "com.netflix.android.widgetry.widget.tabs.BottomTab$Name";
    private static final String USER_MARKS_CONTROLLER_NAME =
            "com.netflix.mediaclient.ui.moments.impl.UserMarksEpoxyController";
    private static final String PAUSE_ADS_PLAYER_DATA_NAME =
            "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData";
    private static final String PARCELABLE_MUTABLE_STATE_NAME =
            "androidx.compose.runtime.ParcelableSnapshotMutableState";
    private static final String NETFLIX_ACTIVITY_RNL_ANCHOR =
            "EndRenderNavigationLevelSession: Attempting to end a non-matching RNL session. view=";
    private static final String LIGHTBOX_EXTRA_ITEM_ANCHOR =
            "com.netflix.mediaclient.ui.games.impl.lightbox.LightBoxActivity.EXTRA_ITEM";

    /** Dark-theme palette ARGB ints mapped to Scarlet theme color roles. */
    private static final Map<Integer, String> PALETTE_ARGB_TO_ROLE = buildPaletteRoleMap();

    private static volatile boolean nativeLoaded;

    public static final class Result {
        public final NetflixMappingProfile profile;
        /** Exact reflected executable returned by DexKit, ready for Xposed hooking. */
        public final Method vodIngestMethod;
        /** Runtime classes resolved by DexKit and rebound from cache on each process start. */
        public final Map<String, Class<?>> resolvedClasses;
        /** Runtime executable and resource targets, never persisted across processes. */
        public final NetflixRuntimeTargets targets;
        public final String apkFingerprint;
        public final String error;
        public final boolean fromCache;
        public final String cacheJson;

        private Result(NetflixMappingProfile profile, Method vodIngestMethod,
                       Map<String, Class<?>> resolvedClasses, NetflixRuntimeTargets targets,
                       String apkFingerprint, String error, boolean fromCache, String cacheJson) {
            this.profile = profile;
            this.vodIngestMethod = vodIngestMethod;
            this.resolvedClasses = resolvedClasses == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(resolvedClasses));
            this.targets = targets;
            this.apkFingerprint = apkFingerprint;
            this.error = error;
            this.fromCache = fromCache;
            this.cacheJson = cacheJson;
        }

        public boolean isUsable() {
            return profile != null && targets != null;
        }
    }

    static final class CachePayload {
        final int cacheVersion;
        final Map<String, String> symbols;
        final int playerRootViewId;
        final Map<Integer, String> resourceColorRoles;

        CachePayload(int cacheVersion, Map<String, String> symbols,
                     int playerRootViewId, Map<Integer, String> resourceColorRoles) {
            this.cacheVersion = cacheVersion;
            this.symbols = symbols == null ? Collections.emptyMap() : symbols;
            this.playerRootViewId = playerRootViewId;
            this.resourceColorRoles = resourceColorRoles == null
                    ? Collections.emptyMap() : resourceColorRoles;
        }
    }

    private NetflixRuntimeDiscovery() {
        throw new AssertionError("No instances");
    }

    public static Result resolve(String apkPath, ClassLoader classLoader,
                                 String classes4Sha256, String cachedFingerprint,
                                 String cachedProfileJson) {
        return resolve(apkPath, classLoader, classes4Sha256,
                cachedFingerprint, cachedProfileJson, null);
    }

    public static Result resolve(String apkPath, ClassLoader classLoader,
                                 String classes4Sha256, String cachedFingerprint,
                                 String cachedProfileJson, String moduleNativeLibDir) {
        String fingerprint = computeDexFingerprint(apkPath);
        if (fingerprint == null) {
            return new Result(null, null, null, null, null,
                    "Could not fingerprint installed Netflix APK.", false, null);
        }

        String effectiveClasses4Sha = NetflixMappingProfile.isValidSha256Hex(
                NetflixMappingProfile.normalizeSha256(classes4Sha256))
                ? NetflixMappingProfile.normalizeSha256(classes4Sha256)
                : fingerprint;

        if (fingerprint.equalsIgnoreCase(cachedFingerprint)
                && cachedProfileJson != null && !cachedProfileJson.isEmpty()) {
            CachePayload cached = parseCache(cachedProfileJson);
            if (cached != null && cached.cacheVersion == CACHE_VERSION
                    && !cached.symbols.isEmpty()) {
                Map<String, String> cachedSymbols = new LinkedHashMap<>(cached.symbols);
                Map<String, Class<?>> cachedClasses =
                        resolveCachedClasses(cachedSymbols, classLoader);
                if (cachedClasses != null) {
                    Method cachedVodMethod = resolveCachedVodMethod(cachedSymbols, classLoader);
                    if (cachedSymbols.containsKey(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD)
                            && cachedVodMethod == null) {
                        // Stale or incomplete cache is never trusted for executable targets.
                    } else {
                        Map<String, Method> cachedMethods = new LinkedHashMap<>();
                        Map<String, Field> cachedFields = new LinkedHashMap<>();
                        Map<String, Constructor<?>> cachedConstructors = new LinkedHashMap<>();
                        discoverExecutableTargets(cachedSymbols, cachedClasses, cachedVodMethod,
                                cachedMethods, cachedFields, cachedConstructors,
                                classLoader, null, null);
                        NetflixRuntimeTargets targets = new NetflixRuntimeTargets(
                                cachedClasses, cachedMethods, cachedFields, cachedConstructors,
                                cached.resourceColorRoles, cached.playerRootViewId);
                        NetflixMappingProfile cachedProfile = createProfile(
                                cachedSymbols, effectiveClasses4Sha,
                                cached.playerRootViewId, cached.resourceColorRoles);
                        return new Result(cachedProfile, cachedVodMethod, cachedClasses, targets,
                                fingerprint, null, true, cachedProfileJson);
                    }
                }
            }
        }

        try {
            ensureNativeLoaded(moduleNativeLibDir);
            ApkResourceIndex resourceIndex = ApkResourceIndex.load(apkPath);
            DexToStringInspector dexInspector = new DexToStringInspector(apkPath);
            Map<String, String> symbols;
            Map<String, Class<?>> resolvedClasses = new LinkedHashMap<>();
            Method[] resolvedMethods = new Method[1];
            int[] resolvedPlayerRootId = new int[1];
            try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
                symbols = discoverSymbols(bridge, classLoader, resolvedMethods, resolvedClasses,
                        resourceIndex, dexInspector, resolvedPlayerRootId);
                Map<String, Method> runtimeMethods = new LinkedHashMap<>();
                Map<String, Field> runtimeFields = new LinkedHashMap<>();
                Map<String, Constructor<?>> runtimeConstructors = new LinkedHashMap<>();
                discoverExecutableTargets(symbols, resolvedClasses, resolvedMethods[0],
                        runtimeMethods, runtimeFields, runtimeConstructors,
                        classLoader, bridge, dexInspector);

                if (!symbols.containsKey(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS)
                        && !symbols.containsKey(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS)) {
                    return new Result(null, null, resolvedClasses, null, fingerprint,
                            "No unique supported runtime targets were found in the installed DEX.",
                            false, null);
                }

                Map<Integer, String> colorRoles = resourceIndex != null
                        ? resourceIndex.resolveColorRoles()
                        : Collections.emptyMap();
                int playerRootId = resolvedPlayerRootId[0];
                NetflixRuntimeTargets targets = new NetflixRuntimeTargets(
                        resolvedClasses, runtimeMethods, runtimeFields, runtimeConstructors,
                        colorRoles, playerRootId);
                NetflixMappingProfile profile = createProfile(
                        symbols, effectiveClasses4Sha, playerRootId, colorRoles);
                String cacheJson = toCacheJson(symbols, playerRootId, colorRoles);
                return new Result(profile, resolvedMethods[0], resolvedClasses, targets,
                        fingerprint, null, false, cacheJson);
            }
        } catch (Throwable error) {
            String detail = error.getMessage();
            return new Result(null, null, null, null, fingerprint,
                    "Runtime DEX discovery failed: " + (detail == null
                            ? error.getClass().getSimpleName() : detail), false, null);
        }
    }

    static synchronized void ensureNativeLoaded(String moduleNativeLibDir) {
        if (nativeLoaded) {
            return;
        }
        UnsatisfiedLinkError firstError;
        try {
            System.loadLibrary("dexkit");
            nativeLoaded = true;
            return;
        } catch (UnsatisfiedLinkError error) {
            firstError = error;
        }

        if (moduleNativeLibDir != null && !moduleNativeLibDir.isEmpty()) {
            File candidate = new File(moduleNativeLibDir, "libdexkit.so");
            if (candidate.isFile()) {
                System.load(candidate.getAbsolutePath());
                nativeLoaded = true;
                return;
            }
        }

        try {
            ClassLoader cl = NetflixRuntimeDiscovery.class.getClassLoader();
            if (cl != null) {
                Method findLib = findMethodInHierarchy(cl.getClass(), "findLibrary", String.class);
                if (findLib != null) {
                    findLib.setAccessible(true);
                    Object found = findLib.invoke(cl, "dexkit");
                    if (found instanceof String && !((String) found).isEmpty()) {
                        System.load((String) found);
                        nativeLoaded = true;
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through and rethrow original UnsatisfiedLinkError.
        }
        throw firstError;
    }

    private static Method findMethodInHierarchy(Class<?> type, String name, Class<?>... params) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            try {
                return current.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Phase 1: DexKit semantic & structural class/member discovery
    // -------------------------------------------------------------------------

    private static Map<String, String> discoverSymbols(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Method[] resolvedMethods,
            Map<String, Class<?>> resolvedClasses,
            ApkResourceIndex resourceIndex,
            DexToStringInspector dexInspector,
            int[] resolvedPlayerRootId
    ) {
        Map<String, String> symbols = new LinkedHashMap<>();

        // ---- Group 1: Adblock & passive probes ----
        runGuarded(() -> discoverVodIngestTarget(bridge, classLoader, symbols, resolvedMethods, resolvedClasses));
        runGuarded(() -> discoverAdPlaygraphBrokerAndHelpers(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverPauseAdTargets(bridge, classLoader, symbols, resolvedClasses));

        // ---- Group 2: Hawkins token resolvers ----
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, symbols, resolvedClasses,
                "Could not find base color values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS, symbols, resolvedClasses,
                "Could not find dark color values for base theme");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS, symbols, resolvedClasses,
                "Could not find base dimension values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, symbols, resolvedClasses,
                "Typography token must have a value for the base theme");

        // ---- Group 3: Compose typography & snapshot models ----
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS, symbols, resolvedClasses,
                "TextStyle(color=", ", fontWeight=", ", lineHeight=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS, symbols, resolvedClasses,
                "Font weight can be in range [1, 1000]. Current value: ",
                "FontWeight(weight=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS, symbols, resolvedClasses,
                "FontFamily.SansSerif", "FontFamily.Serif",
                "FontFamily.Monospace", "FontFamily.Cursive");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS, symbols, resolvedClasses,
                "Cannot perform operation for Unspecified type.");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, symbols, resolvedClasses,
                "MutableState(value=", ")@");

        // Hawkins Compose typography resolver (narrowed by Compose TextStyle return type).
        runGuarded(() -> discoverHawkinsTypographyClass(bridge, classLoader, symbols, resolvedClasses));

        // Hawkins color map builder (heavy caller of hawkinsColorClass.hawkinsColorMethod).
        runGuarded(() -> discoverHawkinsColorMapTarget(bridge, classLoader, symbols, resolvedClasses));

        // Compose SpanStyle / ParagraphStyle helper classes for R8-proof TextStyle field binding.
        putUniqueClassByStrings(bridge, classLoader,
                "composeSpanStyleClass", symbols, resolvedClasses,
                "SpanStyle(color=", ", fontSize=");
        putUniqueClassByStrings(bridge, classLoader,
                "composeParagraphStyleClass", symbols, resolvedClasses,
                "ParagraphStyle(textAlign=", ", lineHeight=");

        // Compose mutableStateOf(Object) factory invoking ParcelableSnapshotMutableState.<init>.
        runGuarded(() -> discoverComposeSnapshotFactory(bridge, classLoader, symbols, resolvedClasses));

        // ---- Group 4: Compose shapes, borders, spacing ----
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, symbols, resolvedClasses,
                "CornerSize(size = ", ".dp)");
        runGuarded(() -> discoverComposeShapeFactory(bridge, classLoader, symbols, resolvedClasses));

        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, symbols, resolvedClasses,
                "BorderModifierNodeElement(width=");
        runGuarded(() -> discoverComposeBorderModClass(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverComposeBorderStrokeFactory(bridge, classLoader, symbols, resolvedClasses));

        // Inner Arrangement.spacedAligned class (only the inner class carries this string in DEX).
        runGuarded(() -> discoverComposeSpacedByClass(bridge, classLoader, symbols, resolvedClasses));

        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, symbols, resolvedClasses,
                "Padding must be non-negative");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, symbols, resolvedClasses,
                "PaddingValues(start=", ", top=", ", end=", ", bottom=");

        // ---- Group 5: Android Views & Epoxy ----
        runGuarded(() -> discoverEpoxySpacingDecorator(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverViewOutlineTargets(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverNetflixButtonAndCardTargets(bridge, classLoader, symbols, resolvedClasses));

        putUniqueClassByMatcher(bridge, classLoader,
                NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass("android.graphics.drawable.Drawable")
                        .usingStrings("radius should be non negative"));
        runGuarded(() -> discoverNetflixTextViewClass(bridge, classLoader, symbols, resolvedClasses));

        // ---- Group 6: Player & letterboxing ----
        putKnownClass(classLoader, PLAYER_ACTIVITY_NAME,
                NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, symbols, resolvedClasses);
        runGuarded(() -> discoverNetflixActivityTarget(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByMatcher(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass(PLAYER_ACTIVITY_NAME)
                        .usingStrings("NonMemberPlayerActivity"));
        runGuarded(() -> discoverPlayerAuxHostClass(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, symbols, resolvedClasses,
                "PlaylistVideoView", "onStarted not in correct state to load video");
        runGuarded(() -> discoverPlayerVideoCanvasClass(bridge, classLoader, symbols, resolvedClasses));

        if (resolvedPlayerRootId != null && resolvedPlayerRootId.length > 0) {
            runGuarded(() -> resolvedPlayerRootId[0] = discoverPlayerRootViewId(
                    bridge, classLoader, resourceIndex,
                    symbols.get(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS)));
        }

        // ---- Group 7: UI Declutter (all 25 SYM_* keys) ----
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, symbols, resolvedClasses,
                "ComposeLolomoBackgroundControllerImpl",
                "billboard dominantBackgroundColor was invalid");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, symbols, resolvedClasses,
                "LolomoUiBackground", "server dominantBackgroundColor was invalid");
        runGuarded(() -> discoverDeppTargets(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverPinotSectionTargets(bridge, classLoader, symbols, resolvedClasses, dexInspector));

        putKnownClass(classLoader, BOTTOM_TAB_INTERFACE,
                "bottomTabInterface", symbols, resolvedClasses);
        runGuarded(() -> discoverBottomTabTargets(bridge, classLoader, symbols, resolvedClasses, resourceIndex));

        runGuarded(() -> discoverContentBarTargets(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverMomentsFeaturesTargets(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverPlayerFeatureFlagsTargets(bridge, classLoader, symbols, resolvedClasses, dexInspector));

        // ---- Group 8: Player QoL state & event classes (all 14 SYM_* keys) ----
        runGuarded(() -> discoverQolTargets(bridge, classLoader, symbols, resolvedClasses));

        return symbols;
    }

    // -------------------------------------------------------------------------
    // Group 1 discovery helpers
    // -------------------------------------------------------------------------

    private static void discoverVodIngestTarget(DexKitBridge bridge,
                                                ClassLoader classLoader,
                                                Map<String, String> symbols,
                                                Method[] resolvedMethods,
                                                Map<String, Class<?>> resolvedClasses) {
        MethodData vodIngest = uniqueMethod(bridge, VOD_INGEST_ANCHOR);
        Method executable = vodIngest != null ? validateMethod(vodIngest, classLoader) : null;
        if (executable == null) {
            try {
                ClassDataList classMatches = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create().usingStrings(VOD_INGEST_ANCHOR)));
                if (classMatches != null && !classMatches.isEmpty()) {
                    Method matched = null;
                    for (ClassData cd : classMatches) {
                        Class<?> candidate = loadClassQuiet(cd.getName(), classLoader);
                        if (candidate == null) continue;
                        Method found = findUniqueIngestMethodAnyName(candidate);
                        if (found != null) {
                            if (matched != null) {
                                matched = null;
                                break;
                            }
                            matched = found;
                        }
                    }
                    executable = matched;
                }
            } catch (Throwable ignored) {
                // Fail closed.
            }
        }
        if (executable != null) {
            resolvedMethods[0] = executable;
            symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS,
                    executable.getDeclaringClass().getName());
            resolvedClasses.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS,
                    executable.getDeclaringClass());
            symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD,
                    executable.getName());
        }
    }

    private static void discoverAdPlaygraphBrokerAndHelpers(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Map<String, String> symbols,
            Map<String, Class<?>> resolvedClasses
    ) {
        Class<?> broker = null;
        ClassData brokerData = null;
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(PLAYGRAPH_BROKER_ANCHOR)));
            if (matches != null && !matches.isEmpty()) {
                List<ClassData> narrowed = new ArrayList<>();
                for (ClassData cd : matches) {
                    Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                    if (cls == null) continue;
                    if (findUniqueDeclaredMethod(cls, m -> isVoidSignature(m, long.class, List.class)) != null
                            && findUniqueDeclaredMethod(cls, m -> isVoidSignature(m, long.class, ArrayList.class)) != null
                            && findUniqueDeclaredMethod(cls, m -> isVoidSignature(m, int.class, long.class, long.class)) != null
                            && findUniqueDeclaredMethod(cls, m -> isVoidSignature(m, long.class, long.class)) != null) {
                        narrowed.add(cd);
                    }
                }
                if (narrowed.size() == 1) {
                    brokerData = narrowed.get(0);
                    broker = loadClassQuiet(brokerData.getName(), classLoader);
                } else if (matches.size() == 1) {
                    brokerData = matches.get(0);
                    broker = loadClassQuiet(brokerData.getName(), classLoader);
                }
            }
        } catch (Throwable ignored) {
            // Fail closed.
        }
        if (broker == null) {
            return;
        }
        symbols.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, broker.getName());
        resolvedClasses.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, broker);

        // Discover adBreakCallbackClass, vodAdSegmentClass, vodAdPlaygraphClass via broker Runnable helpers.
        String brokerName = broker.getName();
        List<ClassData> brokerRunnables = new ArrayList<>();
        Set<String> seenRunnables = new LinkedHashSet<>();
        try {
            ClassDataList allBrokerRunnables = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addInterface("java.lang.Runnable")
                            .addFieldForType(brokerName)));
            if (allBrokerRunnables != null) {
                for (ClassData cd : allBrokerRunnables) {
                    if (hasBrokerLeadingCtor(cd, brokerName) && seenRunnables.add(cd.getName())) {
                        brokerRunnables.add(cd);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Continue with broker-invoked discovery below.
        }

        Set<String> brokerConstructed = new HashSet<>();
        if (brokerData != null) {
            try {
                for (MethodData md : brokerData.getMethods()) {
                    for (MethodData inv : md.getInvokes()) {
                        if (inv.isConstructor()) {
                            brokerConstructed.add(inv.getDeclaredClassName());
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Optional narrowing signal.
            }
        }

        // 1. adBreakCallbackClass: Runnable(broker, long, List[, byte])
        List<ClassData> cbCandidates = new ArrayList<>();
        for (ClassData cd : brokerRunnables) {
            if (matchesCallbackCtor(cd, brokerName)) {
                cbCandidates.add(cd);
            }
        }
        if (cbCandidates.size() > 1 && !brokerConstructed.isEmpty()) {
            List<ClassData> direct = filterByNames(cbCandidates, brokerConstructed);
            if (!direct.isEmpty()) cbCandidates = direct;
        }
        ClassData cbMatch = cbCandidates.size() == 1 ? cbCandidates.get(0) : null;
        if (cbMatch != null) {
            putLoadedClass(cbMatch.getName(), classLoader,
                    NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, symbols, resolvedClasses);
        }

        // 2. vodAdSegmentClass: Runnable(broker, Object[, byte]) / PlaylistTimestamp
        List<ClassData> segCandidates = new ArrayList<>();
        for (ClassData cd : brokerRunnables) {
            if (cbMatch != null && cd.getName().equals(cbMatch.getName())) continue;
            if (matchesSegmentObjCtor(cd, brokerName) && classUsesTypeOrString(cd, SEGMENT_TIMESTAMP_ANCHOR)) {
                segCandidates.add(cd);
            }
        }
        if (segCandidates.isEmpty()) {
            for (ClassData cd : brokerRunnables) {
                if (cbMatch != null && cd.getName().equals(cbMatch.getName())) continue;
                if (matchesSegmentObjCtor(cd, brokerName)) {
                    segCandidates.add(cd);
                }
            }
        }
        if (segCandidates.isEmpty()) {
            for (ClassData cd : brokerRunnables) {
                if (cbMatch != null && cd.getName().equals(cbMatch.getName())) continue;
                if (matchesSegmentSingleRefCtor(cd, brokerName)) {
                    segCandidates.add(cd);
                }
            }
        }
        if (segCandidates.size() > 1 && !brokerConstructed.isEmpty()) {
            List<ClassData> direct = filterByNames(segCandidates, brokerConstructed);
            if (!direct.isEmpty()) segCandidates = direct;
        }
        ClassData segMatch = segCandidates.size() == 1 ? segCandidates.get(0) : null;
        if (segMatch != null) {
            putLoadedClass(segMatch.getName(), classLoader,
                    NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, symbols, resolvedClasses);
        } else {
            putUniqueClass(bridge, classLoader, SEGMENT_TIMESTAMP_ANCHOR,
                    NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, symbols, resolvedClasses);
        }

        // 3. vodAdPlaygraphClass: Runnable(broker, ...) referencing AdInterstitialType / remaining Runnable
        List<ClassData> pgCandidates = new ArrayList<>();
        for (ClassData cd : brokerRunnables) {
            if (cbMatch != null && cd.getName().equals(cbMatch.getName())) continue;
            if (segMatch != null && cd.getName().equals(segMatch.getName())) continue;
            if (classUsesTypeOrString(cd, "AdInterstitialType")) {
                pgCandidates.add(cd);
            }
        }
        if (pgCandidates.isEmpty()) {
            for (ClassData cd : brokerRunnables) {
                if (cbMatch != null && cd.getName().equals(cbMatch.getName())) continue;
                if (segMatch != null && cd.getName().equals(segMatch.getName())) continue;
                if (brokerConstructed.isEmpty() || brokerConstructed.contains(cd.getName())) {
                    pgCandidates.add(cd);
                }
            }
        }
        if (pgCandidates.size() == 1) {
            putLoadedClass(pgCandidates.get(0).getName(), classLoader,
                    NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS, symbols, resolvedClasses);
        }

        // 4. adPlaygraphBreakClass: cross-checked directly against broker's addBreaks / removeBreaks!
        discoverAdPlaygraphBreakClass(bridge, classLoader, broker, brokerData, symbols, resolvedClasses);
    }

    private static void discoverAdPlaygraphBreakClass(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Class<?> broker,
            ClassData brokerData,
            Map<String, String> symbols,
            Map<String, Class<?>> resolvedClasses
    ) {
        // Primary: inspect generic List<BreakClass> parameter of addBreaks / removeBreaks.
        Method addBreaks = findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, List.class));
        Method removeBreaks = findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, ArrayList.class));
        for (Method m : new Method[]{addBreaks, removeBreaks}) {
            if (m == null) continue;
            Class<?> elem = extractFirstTypeArg(safeGenericParamType(m, 1));
            if (elem != null && isPlaygraphBreakCandidate(elem)) {
                symbols.put("adPlaygraphBreakClass", elem.getName());
                resolvedClasses.put("adPlaygraphBreakClass", elem);
                return;
            }
        }

        // Secondary: inspect DexKit field accesses & invokes inside broker's addBreaks/removeBreaks methods.
        if (brokerData != null) {
            Set<String> candidateNames = new LinkedHashSet<>();
            try {
                for (MethodData md : brokerData.getMethods()) {
                    List<String> params = md.getParamTypeNames();
                    boolean isAddOrRemove = "void".equals(md.getReturnTypeName())
                            && params.size() == 2
                            && "long".equals(params.get(0))
                            && ("java.util.List".equals(params.get(1))
                            || "java.util.ArrayList".equals(params.get(1)));
                    if (!isAddOrRemove) continue;
                    for (UsingFieldData ufd : md.getUsingFields()) {
                        String owner = ufd.getField().getDeclaredClassName();
                        if (!owner.equals(broker.getName()) && !isJdkOrAndroidClass(owner)) {
                            candidateNames.add(owner);
                        }
                    }
                    for (MethodData inv : md.getInvokes()) {
                        String owner = inv.getDeclaredClassName();
                        if (!owner.equals(broker.getName()) && !isJdkOrAndroidClass(owner)) {
                            candidateNames.add(owner);
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Continue to narrowing.
            }
            List<Class<?>> matching = new ArrayList<>();
            for (String candName : candidateNames) {
                Class<?> cls = loadClassQuiet(candName, classLoader);
                if (cls != null && isPlaygraphBreakCandidate(cls)) {
                    matching.add(cls);
                }
            }
            if (matching.size() == 1) {
                Class<?> resolved = matching.get(0);
                symbols.put("adPlaygraphBreakClass", resolved.getName());
                resolvedClasses.put("adPlaygraphBreakClass", resolved);
                return;
            }
        }

        // Tertiary fallback: structural matcher requiring long + List + boolean + AdBreakPresentationType enum field.
        putUniqueClassByMatcher(bridge, classLoader, "adPlaygraphBreakClass", symbols,
                resolvedClasses, ClassMatcher.create().fields(FieldsMatcher.create()
                        .add(FieldMatcher.create().type("long"))
                        .add(FieldMatcher.create().type("java.util.List"))
                        .add(FieldMatcher.create().type("boolean"))
                        .add(FieldMatcher.create().type(
                                ClassMatcher.create().className("AdBreakPresentationType",
                                        org.luckypray.dexkit.query.enums.StringMatchType.Contains)))));
    }

    private static boolean isPlaygraphBreakCandidate(Class<?> cls) {
        if (cls == null || cls.isInterface() || cls.isPrimitive() || cls.isEnum()) return false;
        boolean hasLong = false;
        boolean hasList = false;
        boolean hasBoolean = false;
        for (Field f : safeDeclaredFields(cls)) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> t = f.getType();
            if (t == long.class) hasLong = true;
            else if (List.class.isAssignableFrom(t)) hasList = true;
            else if (t == boolean.class) hasBoolean = true;
        }
        return hasLong && hasList && hasBoolean;
    }

    private static void discoverPauseAdTargets(DexKitBridge bridge,
                                               ClassLoader classLoader,
                                               Map<String, String> symbols,
                                               Map<String, Class<?>> resolvedClasses) {
        Class<?> pauseEvent = null;
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(PAUSE_EVENT_ANCHOR)));
            if (matches != null && !matches.isEmpty()) {
                List<ClassData> narrowed = new ArrayList<>();
                for (ClassData cd : matches) {
                    if (cd.getName().contains("$")) {
                        Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                        if (cls != null && findUniquePayloadConstructor(cls) != null) {
                            narrowed.add(cd);
                        }
                    }
                }
                ClassData hit = narrowed.size() == 1 ? narrowed.get(0)
                        : (matches.size() == 1 ? matches.get(0) : null);
                if (hit != null) {
                    pauseEvent = loadClassQuiet(hit.getName(), classLoader);
                    if (pauseEvent != null) {
                        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS,
                                pauseEvent.getName());
                        resolvedClasses.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS,
                                pauseEvent);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fail closed.
        }

        // pauseAdMetadataClass: SuspendLambda referencing PauseAdsPlayerData (9.93-9.94)
        // OR PlayerPaused / PauseAdsPlayerData emitter class (9.95+, e.g. PlayerFragmentV2).
        String pauseEventOuter = null;
        if (pauseEvent != null) {
            String n = pauseEvent.getName();
            int dollar = n.indexOf('$');
            pauseEventOuter = dollar > 0 ? n.substring(0, dollar) : n;
        }
        try {
            Set<String> emitterClasses = new LinkedHashSet<>();
            // 1. Check SuspendLambda subclasses referencing PauseAdsPlayerData.
            ClassDataList coroutines = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .superClass("kotlin.coroutines.jvm.internal.SuspendLambda")
                            .addMethod(MethodMatcher.create()
                                    .name("invokeSuspend")
                                    .addInvoke(MethodMatcher.create()
                                            .declaredClass(PAUSE_ADS_PLAYER_DATA_NAME)))));
            if (coroutines != null && coroutines.size() == 1) {
                putLoadedClass(coroutines.get(0).getName(), classLoader,
                        NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, symbols, resolvedClasses);
                return;
            }

            // 2. Callers constructing pauseAdEventClass.<init> or PauseAdsPlayerData.<init>.
            if (pauseEvent != null) {
                Constructor<?> pauseCtor = findUniquePayloadConstructor(pauseEvent);
                if (pauseCtor != null) {
                    MethodData ctorData = bridge.getMethodData(pauseCtor);
                    if (ctorData != null) {
                        for (MethodData caller : ctorData.getCallers()) {
                            String owner = caller.getDeclaredClassName();
                            if (!owner.equals(pauseEvent.getName())
                                    && (pauseEventOuter == null || !owner.equals(pauseEventOuter))) {
                                emitterClasses.add(owner);
                            }
                        }
                    }
                }
            }
            if (emitterClasses.isEmpty()) {
                MethodDataList pdCallers = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .addInvoke(MethodMatcher.create()
                                        .declaredClass(PAUSE_ADS_PLAYER_DATA_NAME)
                                        .name("<init>"))));
                if (pdCallers != null) {
                    for (MethodData caller : pdCallers) {
                        String owner = caller.getDeclaredClassName();
                        if (pauseEvent == null || !owner.equals(pauseEvent.getName())) {
                            emitterClasses.add(owner);
                        }
                    }
                }
            }
            if (emitterClasses.size() > 1) {
                // Narrow to the class that also constructs PauseAdsPlayerData.
                Set<String> both = new LinkedHashSet<>();
                for (String clsName : emitterClasses) {
                    ClassData cd = bridge.getClassData(clsName);
                    if (cd != null && classUsesTypeOrString(cd, PAUSE_ADS_PLAYER_DATA_NAME)) {
                        both.add(clsName);
                    }
                }
                if (both.size() == 1) {
                    emitterClasses = both;
                }
            }
            if (emitterClasses.size() == 1) {
                putLoadedClass(emitterClasses.iterator().next(), classLoader,
                        NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional diagnostic symbol.
        }
    }

    // -------------------------------------------------------------------------
    // Group 2 discovery helpers (Hawkins)
    // -------------------------------------------------------------------------

    private static void discoverHawkinsTypographyClass(DexKitBridge bridge,
                                                       ClassLoader classLoader,
                                                       Map<String, String> symbols,
                                                       Map<String, Class<?>> resolvedClasses) {
        Class<?> viewTypo = resolvedClasses.get(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS);
        Class<?> textStyle = resolvedClasses.get(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS);
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(" typography values")));
            if (matches == null || matches.isEmpty()) return;
            List<Class<?>> candidates = new ArrayList<>();
            for (ClassData cd : matches) {
                if (viewTypo != null && cd.getName().equals(viewTypo.getName())) continue;
                Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                if (cls == null) continue;
                if (textStyle != null) {
                    Method m = findUniqueDeclaredMethod(cls, cand -> {
                        Class<?>[] p = cand.getParameterTypes();
                        return Modifier.isStatic(cand.getModifiers())
                                && cand.getReturnType() == textStyle
                                && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
                    });
                    if (m == null) continue;
                }
                candidates.add(cls);
            }
            if (candidates.size() == 1) {
                Class<?> resolved = candidates.get(0);
                symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, resolved.getName());
                resolvedClasses.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Fail closed.
        }
    }

    private static void discoverHawkinsColorMapTarget(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> hawkinsColor = resolvedClasses.get(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS);
        if (hawkinsColor == null) return;
        Method composeColor = findUniqueDeclaredMethod(hawkinsColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == long.class
                    && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
        });
        if (composeColor == null) return;
        Class<?> composerClass = composeColor.getParameterTypes()[1];

        try {
            // Run the full signature + invoke + opcode-size filter in native C++ DexKit so we
            // never pull thousands of small Composable callers across JNI on the main thread.
            MethodMatcher heavyBuilderMatcher = MethodMatcher.create()
                    .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                    .params(ParametersMatcher.create()
                            .count(3)
                            .add(ParameterMatcher.create())
                            .add(composerClass.getName())
                            .add("int"))
                    .opCodes(OpCodesMatcher.createForOpNames("invoke-static").sizeMin(250))
                    .addInvoke(MethodMatcher.create()
                            .declaredClass(hawkinsColor.getName())
                            .name(composeColor.getName())
                            .returnType("long")
                            .paramCount(2));

            MethodDataList callers = bridge.findMethod(FindMethod.create()
                    .matcher(heavyBuilderMatcher));
            if (callers == null || callers.isEmpty()) return;

            List<MethodData> candidates = new ArrayList<>();
            for (MethodData caller : callers) {
                if (caller.getDeclaredClassName().equals(hawkinsColor.getName())) continue;
                String retType = caller.getReturnTypeName();
                if (retType == null || isPrimitiveName(retType) || "void".equals(retType)) continue;
                if (isJdkOrAndroidClass(retType)) continue;
                // Color map builder constructs and returns its ColorMap type.
                boolean constructsRet = false;
                for (MethodData inv : caller.getInvokes()) {
                    if (inv.isConstructor() && retType.equals(inv.getDeclaredClassName())) {
                        constructsRet = true;
                        break;
                    }
                }
                if (constructsRet) {
                    candidates.add(caller);
                }
            }
            if (candidates.size() == 1) {
                MethodData hit = candidates.get(0);
                Class<?> mapClass = loadClassQuiet(hit.getDeclaredClassName(), classLoader);
                if (mapClass != null) {
                    symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, mapClass.getName());
                    resolvedClasses.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, mapClass);
                    symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, hit.getName());
                }
            }
        } catch (Throwable ignored) {
            // Optional guard.
        }
    }

    // -------------------------------------------------------------------------
    // Group 3 & 4 discovery helpers (Compose)
    // -------------------------------------------------------------------------

    private static void discoverComposeSnapshotFactory(DexKitBridge bridge,
                                                       ClassLoader classLoader,
                                                       Map<String, String> symbols,
                                                       Map<String, Class<?>> resolvedClasses) {
        try {
            MethodDataList matches = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                            .paramTypes("java.lang.Object")
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(PARCELABLE_MUTABLE_STATE_NAME)
                                    .name("<init>"))));
            if (matches == null || matches.isEmpty()) return;
            List<MethodData> narrowed = new ArrayList<>();
            for (MethodData md : matches) {
                String ret = md.getReturnTypeName();
                if (ret == null || "void".equals(ret) || isPrimitiveName(ret)) continue;
                narrowed.add(md);
            }
            if (narrowed.size() == 1) {
                MethodData hit = narrowed.get(0);
                Class<?> factory = loadClassQuiet(hit.getDeclaredClassName(), classLoader);
                if (factory != null) {
                    symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS,
                            factory.getName());
                    resolvedClasses.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS,
                            factory);
                    symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD,
                            hit.getName());
                }
            }
        } catch (Throwable ignored) {
            // Fallback to direct returnType matcher for older unobfuscated builds.
            putUniqueClassByMatcher(bridge, classLoader,
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, symbols, resolvedClasses,
                    ClassMatcher.create().methods(MethodsMatcher.create().add(
                            MethodMatcher.create()
                                    .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                                    .returnType(PARCELABLE_MUTABLE_STATE_NAME)
                                    .paramTypes("java.lang.Object"))));
        }
    }

    private static void discoverComposeShapeFactory(DexKitBridge bridge,
                                                    ClassLoader classLoader,
                                                    Map<String, String> symbols,
                                                    Map<String, Class<?>> resolvedClasses) {
        Class<?> cornerClass = resolvedClasses.get(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS);
        if (cornerClass == null) return;
        try {
            MethodDataList singleFloatCallers = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                            .paramTypes("float")
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(cornerClass.getName())
                                    .name("<init>"))));
            if (singleFloatCallers == null || singleFloatCallers.isEmpty()) return;
            List<Class<?>> candidates = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (MethodData md : singleFloatCallers) {
                String ownerName = md.getDeclaredClassName();
                if (ownerName.equals(cornerClass.getName()) || !seen.add(ownerName)) continue;
                String ret = md.getReturnTypeName();
                if (ret == null || "void".equals(ret) || isPrimitiveName(ret)) continue;
                Class<?> cls = loadClassQuiet(ownerName, classLoader);
                if (cls == null) continue;
                // Must also declare a 4-float static factory returning the same shape type.
                Method fourFloat = findUniqueDeclaredMethod(cls, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return Modifier.isStatic(m.getModifiers())
                            && p.length == 4
                            && p[0] == float.class && p[1] == float.class
                            && p[2] == float.class && p[3] == float.class
                            && m.getReturnType().getName().equals(ret);
                });
                if (fourFloat != null) {
                    candidates.add(cls);
                }
            }
            if (candidates.size() == 1) {
                Class<?> resolved = candidates.get(0);
                symbols.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, resolved.getName());
                resolvedClasses.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Optional Compose shape hook.
        }
    }

    private static void discoverComposeBorderModClass(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> borderNode = resolvedClasses.get(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS);
        if (borderNode == null) return;
        try {
            MethodDataList callers = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                            .paramCount(4)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(borderNode.getName())
                                    .name("<init>"))));
            if (callers == null || callers.isEmpty()) return;
            Set<String> ownerNames = new LinkedHashSet<>();
            for (MethodData md : callers) {
                String owner = md.getDeclaredClassName();
                if (!owner.equals(borderNode.getName())) {
                    ownerNames.add(owner);
                }
            }
            if (ownerNames.size() == 1) {
                putLoadedClass(ownerNames.iterator().next(), classLoader,
                        NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional Compose border hook.
        }
    }

    private static void discoverComposeBorderStrokeFactory(DexKitBridge bridge,
                                                           ClassLoader classLoader,
                                                           Map<String, String> symbols,
                                                           Map<String, Class<?>> resolvedClasses) {
        try {
            ClassDataList strokeMatches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings("BorderStroke(width=")));
            if (strokeMatches == null || strokeMatches.size() != 1) return;
            String strokeClassName = strokeMatches.get(0).getName();

            MethodDataList factoryMatches = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                            .returnType(strokeClassName)
                            .paramCount(2)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(strokeClassName)
                                    .name("<init>"))));
            if (factoryMatches == null || factoryMatches.isEmpty()) return;
            Set<String> factoryClasses = new LinkedHashSet<>();
            for (MethodData md : factoryMatches) {
                if (md.getDeclaredClassName().equals(strokeClassName)) continue;
                List<String> p = md.getParamTypeNames();
                boolean validParams = ("long".equals(p.get(0)) && "float".equals(p.get(1)))
                        || ("float".equals(p.get(0)) && "long".equals(p.get(1)));
                if (validParams) {
                    factoryClasses.add(md.getDeclaredClassName());
                }
            }
            if (factoryClasses.size() == 1) {
                putLoadedClass(factoryClasses.iterator().next(), classLoader,
                        NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS,
                        symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional Compose border stroke hook.
        }
    }

    private static void discoverComposeSpacedByClass(DexKitBridge bridge,
                                                     ClassLoader classLoader,
                                                     Map<String, String> symbols,
                                                     Map<String, Class<?>> resolvedClasses) {
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings("Arrangement#spacedAligned(")));
            if (matches == null || matches.isEmpty()) return;
            List<Class<?>> candidates = new ArrayList<>();
            for (ClassData cd : matches) {
                Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                if (cls == null) continue;
                Constructor<?> ctor = findUniqueConstructor(cls, p -> p.length == 3
                        && p[0] == float.class && p[1] == boolean.class && !p[2].isPrimitive());
                if (ctor != null) {
                    candidates.add(cls);
                }
            }
            if (candidates.size() == 1) {
                Class<?> resolved = candidates.get(0);
                symbols.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, resolved.getName());
                resolvedClasses.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Optional Compose spacing hook.
        }
    }

    // -------------------------------------------------------------------------
    // Group 5 discovery helpers (Epoxy & Android Views)
    // -------------------------------------------------------------------------

    private static void discoverEpoxySpacingDecorator(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        // Direct check if unobfuscated class is present.
        Class<?> unobf = loadClassQuiet("com.airbnb.epoxy.EpoxyItemSpacingDecorator", classLoader);
        if (unobf != null) {
            symbols.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, unobf.getName());
            resolvedClasses.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, unobf);
            return;
        }
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .superClass("androidx.recyclerview.widget.RecyclerView$ItemDecoration")
                            .methods(MethodsMatcher.create().add(
                                    MethodMatcher.create()
                                            .returnType("void")
                                            .paramTypes("android.graphics.Rect",
                                                    "android.view.View",
                                                    "androidx.recyclerview.widget.RecyclerView",
                                                    "androidx.recyclerview.widget.RecyclerView$State")))));
            if (matches == null || matches.isEmpty()) return;

            List<ClassData> candidates = new ArrayList<>(matches);
            candidates = narrowClassData(candidates, cd ->
                    classInvokesMethod(cd, "android.graphics.Rect", "setEmpty"));
            candidates = narrowClassData(candidates, cd ->
                    classWritesAllRectEdges(cd));
            candidates = narrowClassData(candidates, cd ->
                    classUsesTypeOrString(cd, "androidx.recyclerview.widget.GridLayoutManager")
                            && classUsesTypeOrString(cd, "androidx.recyclerview.widget.LinearLayoutManager"));
            candidates = narrowClassData(candidates, cd ->
                    classInvokesMethod(cd, null, "canScrollHorizontally")
                            && classInvokesMethod(cd, null, "canScrollVertically"));
            candidates = narrowClassData(candidates, cd ->
                    classHasIntAndMultipleBooleans(cd));

            if (candidates.size() == 1) {
                putLoadedClass(candidates.get(0).getName(), classLoader,
                        NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS,
                        symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional Epoxy spacing hook.
        }
    }

    private static void discoverViewOutlineTargets(DexKitBridge bridge,
                                                   ClassLoader classLoader,
                                                   Map<String, String> symbols,
                                                   Map<String, Class<?>> resolvedClasses) {
        ClassData helperData = null;
        try {
            ClassDataList helpers = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .usingStrings("|false|")
                            .addMethod(MethodMatcher.create()
                                    .addInvoke(MethodMatcher.create()
                                            .declaredClass("android.view.View")
                                            .name("setClipToOutline")))));
            if (helpers != null && helpers.size() == 1) {
                helperData = helpers.get(0);
                putLoadedClass(helperData.getName(), classLoader,
                        NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS,
                        symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional.
        }

        try {
            ClassDataList providers = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .superClass("android.view.ViewOutlineProvider")
                            .methods(MethodsMatcher.create().add(
                                    MethodMatcher.create()
                                            .returnType("void")
                                            .paramTypes("android.view.View", "android.graphics.Outline")))
                            .fields(FieldsMatcher.create()
                                    .add(FieldMatcher.create().type("int"))
                                    .add(FieldMatcher.create().type("boolean"))
                                    .add(FieldMatcher.create().type("android.graphics.Rect")))));
            if (providers == null || providers.isEmpty()) return;
            List<ClassData> candidates = new ArrayList<>(providers);
            if (helperData != null && candidates.size() > 1) {
                Set<String> constructedByHelper = collectConstructedClasses(helperData);
                candidates = narrowClassData(candidates, cd -> constructedByHelper.contains(cd.getName()));
            }
            candidates = narrowClassData(candidates, cd ->
                    classInvokesMethod(cd, "android.view.View", "getPaddingBottom")
                            && classInvokesMethod(cd, "android.graphics.Outline", "setRoundRect"));
            if (candidates.size() == 1) {
                putLoadedClass(candidates.get(0).getName(), classLoader,
                        NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS,
                        symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional.
        }
    }

    private static void discoverNetflixButtonAndCardTargets(DexKitBridge bridge,
                                                            ClassLoader classLoader,
                                                            Map<String, String> symbols,
                                                            Map<String, Class<?>> resolvedClasses) {
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, symbols, resolvedClasses,
                "NetflixButtonAttributes(strokeColor=");
        Class<?> buttonAttrs = resolvedClasses.get(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS);

        ClassData buttonViewData = null;
        if (buttonAttrs != null) {
            try {
                ClassDataList matches = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .addFieldForType(buttonAttrs.getName())
                                .addMethod(MethodMatcher.create()
                                        .addInvoke(MethodMatcher.create().name("setOutlineProvider")))
                                .addMethod(MethodMatcher.create()
                                        .addInvoke(MethodMatcher.create().name("setBackground")))));
                if (matches != null && !matches.isEmpty()) {
                    List<ClassData> cands = new ArrayList<>(matches);
                    cands = narrowClassData(cands, cd -> hasMethodNamed(cd, "setAttributes$lib_widgetry"));
                    cands = narrowClassData(cands, cd -> {
                        Class<?> c = loadClassQuiet(cd.getName(), classLoader);
                        return c != null && android.view.View.class.isAssignableFrom(c);
                    });
                    if (cands.size() == 1) {
                        buttonViewData = cands.get(0);
                        putLoadedClass(buttonViewData.getName(), classLoader,
                                NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS,
                                symbols, resolvedClasses);
                    }
                }
            } catch (Throwable ignored) {
                // Optional.
            }
        }

        Class<?> buttonView = resolvedClasses.get(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS);
        if (buttonView != null) {
            Set<String> constructedByBtn = buttonViewData != null
                    ? collectConstructedClasses(buttonViewData) : Collections.emptySet();
            try {
                ClassDataList outlines = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .superClass("android.view.ViewOutlineProvider")
                                .addFieldForType(buttonView.getName())
                                .addMethod(MethodMatcher.create()
                                        .name("<init>")
                                        .paramTypes(buttonView.getName()))));
                if (outlines != null && !outlines.isEmpty()) {
                    List<ClassData> cands = new ArrayList<>(outlines);
                    if (!constructedByBtn.isEmpty()) {
                        cands = narrowClassData(cands, cd -> constructedByBtn.contains(cd.getName()));
                    }
                    if (cands.size() == 1) {
                        putLoadedClass(cands.get(0).getName(), classLoader,
                                NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS,
                                symbols, resolvedClasses);
                    }
                }
            } catch (Throwable ignored) {
                // Optional.
            }

            if (buttonAttrs != null) {
                try {
                    ClassDataList drawables = bridge.findClass(FindClass.create()
                            .matcher(ClassMatcher.create()
                                    .superClass("android.graphics.drawable.RippleDrawable")
                                    .addMethod(MethodMatcher.create()
                                            .name("<init>")
                                            .paramTypes(buttonAttrs.getName()))));
                    if (drawables != null && !drawables.isEmpty()) {
                        List<ClassData> cands = new ArrayList<>(drawables);
                        if (!constructedByBtn.isEmpty()) {
                            cands = narrowClassData(cands, cd -> constructedByBtn.contains(cd.getName()));
                        }
                        if (cands.size() == 1) {
                            putLoadedClass(cands.get(0).getName(), classLoader,
                                    NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS,
                                    symbols, resolvedClasses);
                        }
                    }
                } catch (Throwable ignored) {
                    // Optional.
                }
            }
        }

        // netflixCardOutlineClass: ViewOutlineProvider with single int radius field,
        // invoking getMeasuredWidth(), getMeasuredHeight(), setRoundRect(int,int,int,int,float),
        // and NOT getPaddingBottom().
        try {
            ClassDataList cardOutlines = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .superClass("android.view.ViewOutlineProvider")
                            .fieldCount(1)
                            .addField(FieldMatcher.create().type("int"))
                            .addMethod(MethodMatcher.create()
                                    .returnType("void")
                                    .paramTypes("android.view.View", "android.graphics.Outline")
                                    .addInvoke(MethodMatcher.create()
                                            .declaredClass("android.view.View")
                                            .name("getMeasuredWidth"))
                                    .addInvoke(MethodMatcher.create()
                                            .declaredClass("android.view.View")
                                            .name("getMeasuredHeight"))
                                    .addInvoke(MethodMatcher.create()
                                            .declaredClass("android.graphics.Outline")
                                            .name("setRoundRect")
                                            .paramTypes("int", "int", "int", "int", "float")))));
            if (cardOutlines != null && !cardOutlines.isEmpty()) {
                List<ClassData> cands = new ArrayList<>(cardOutlines);
                cands = narrowClassData(cands, cd ->
                        !classInvokesMethod(cd, "android.view.View", "getPaddingBottom"));
                if (cands.size() == 1) {
                    putLoadedClass(cands.get(0).getName(), classLoader,
                            NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS,
                            symbols, resolvedClasses);
                }
            }
        } catch (Throwable ignored) {
            // Optional.
        }
    }

    private static void discoverNetflixTextViewClass(DexKitBridge bridge,
                                                     ClassLoader classLoader,
                                                     Map<String, String> symbols,
                                                     Map<String, Class<?>> resolvedClasses) {
        putUniqueClassByMatcher(bridge, classLoader,
                NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS, symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass("androidx.appcompat.widget.AppCompatTextView")
                        .addMethod(MethodMatcher.create().name("setTextOrGone")));
    }

    // -------------------------------------------------------------------------
    // Group 6 discovery helpers (Player & letterboxing + playerRootViewId)
    // -------------------------------------------------------------------------

    private static void discoverNetflixActivityTarget(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> netflixAct = loadClassQuiet(NETFLIX_ACTIVITY_NAME, classLoader);
        if (netflixAct == null) {
            // Under R8 full mode, NetflixActivity is obfuscated on PlayerActivity's superclass chain.
            Class<?> playerAct = resolvedClasses.get(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS);
            if (playerAct != null) {
                Class<?> cur = playerAct.getSuperclass();
                while (cur != null && cur != Object.class
                        && !cur.getName().startsWith("android.")
                        && !cur.getName().startsWith("androidx.")) {
                    try {
                        ClassData cd = bridge.getClassData(cur.getName());
                        if (cd != null && classUsesString(cd, NETFLIX_ACTIVITY_RNL_ANCHOR)) {
                            netflixAct = cur;
                            break;
                        }
                    } catch (Throwable ignored) {
                        // Keep walking superclass chain.
                    }
                    cur = cur.getSuperclass();
                }
            }
        }
        if (netflixAct == null) {
            putUniqueClassByStrings(bridge, classLoader, "netflixActivityClass",
                    symbols, resolvedClasses, NETFLIX_ACTIVITY_RNL_ANCHOR);
            netflixAct = resolvedClasses.get("netflixActivityClass");
        } else {
            symbols.put("netflixActivityClass", netflixAct.getName());
            resolvedClasses.put("netflixActivityClass", netflixAct);
        }
        if (netflixAct == null) return;

        // Discover isPlayerActivity() method (either unobfuscated or R8-renamed, e.g. az()).
        Method named = safeGetDeclaredMethod(netflixAct, "isPlayerActivity");
        if (named != null && named.getReturnType() == boolean.class) {
            symbols.put("netflixActivityIsPlayerActivityMethod", named.getName());
            return;
        }

        Class<?> playerAct = resolvedClasses.get(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS);
        if (playerAct == null) return;
        try {
            ClassData baseData = bridge.getClassData(netflixAct.getName());
            ClassData playerData = bridge.getClassData(playerAct.getName());
            if (baseData == null || playerData == null) return;

            Set<String> baseFalseMethods = new HashSet<>();
            for (MethodData md : baseData.getMethods()) {
                if (isConstantBooleanZeroArgMethod(md, false)) {
                    baseFalseMethods.add(md.getName());
                }
            }
            List<String> playerTrueOverrides = new ArrayList<>();
            for (MethodData md : playerData.getMethods()) {
                if (baseFalseMethods.contains(md.getName())
                        && isConstantBooleanZeroArgMethod(md, true)) {
                    playerTrueOverrides.add(md.getName());
                }
            }
            if (playerTrueOverrides.size() == 1) {
                symbols.put("netflixActivityIsPlayerActivityMethod", playerTrueOverrides.get(0));
            }
        } catch (Throwable ignored) {
            // Optional player guard.
        }
    }

    private static boolean isConstantBooleanZeroArgMethod(MethodData md, boolean expectedValue) {
        if (md == null || md.isConstructor() || md.isStaticInitializer()) return false;
        if (Modifier.isStatic(md.getModifiers()) || !Modifier.isPublic(md.getModifiers())) return false;
        if (!"boolean".equals(md.getReturnTypeName()) || md.getParamCount() != 0) return false;
        List<String> ops = md.getOpNames();
        if (ops == null || ops.size() != 2) return false;
        if (!"const/4".equals(ops.get(0)) || !"return".equals(ops.get(1))) return false;
        List<UsingNumberData> nums = md.getUsingNumbers();
        if (nums == null || nums.size() != 1) return false;
        int expected = expectedValue ? 1 : 0;
        return nums.get(0).intValue() == expected;
    }

    private static void discoverPlayerAuxHostClass(DexKitBridge bridge,
                                                   ClassLoader classLoader,
                                                   Map<String, String> symbols,
                                                   Map<String, Class<?>> resolvedClasses) {
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(LIGHTBOX_EXTRA_ITEM_ANCHOR)));
            if (matches == null || matches.isEmpty()) return;
            List<Class<?>> activityCandidates = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (ClassData cd : matches) {
                Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                if (cls != null && android.app.Activity.class.isAssignableFrom(cls)
                        && seen.add(cls.getName())) {
                    activityCandidates.add(cls);
                    continue;
                }
                // Check enclosing class if this is a Companion/inner class.
                int dollar = cd.getName().indexOf('$');
                if (dollar > 0) {
                    Class<?> outer = loadClassQuiet(cd.getName().substring(0, dollar), classLoader);
                    if (outer != null && android.app.Activity.class.isAssignableFrom(outer)
                            && seen.add(outer.getName())) {
                        activityCandidates.add(outer);
                        continue;
                    }
                }
                // Check Activity classes referenced via methods/fields of this launcher class.
                for (MethodData md : cd.getMethods()) {
                    for (MethodData inv : md.getInvokes()) {
                        String owner = inv.getDeclaredClassName();
                        if (isJdkOrAndroidClass(owner) || !seen.add(owner)) continue;
                        Class<?> target = loadClassQuiet(owner, classLoader);
                        if (target != null && android.app.Activity.class.isAssignableFrom(target)) {
                            activityCandidates.add(target);
                        }
                    }
                }
            }
            if (activityCandidates.size() == 1) {
                Class<?> resolved = activityCandidates.get(0);
                symbols.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, resolved.getName());
                resolvedClasses.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Optional player aux host.
        }
    }

    private static void discoverPlayerVideoCanvasClass(DexKitBridge bridge,
                                                       ClassLoader classLoader,
                                                       Map<String, String> symbols,
                                                       Map<String, Class<?>> resolvedClasses) {
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .usingStrings("SimpleVideoView", "%s detachPlaybackSession %s")));
            if (matches == null || matches.isEmpty()) return;
            List<ClassData> cands = new ArrayList<>(matches);
            cands = narrowClassData(cands, cd -> hasMethodNamed(cd, "setSubtitleTrackById"));
            if (cands.size() == 1) {
                putLoadedClass(cands.get(0).getName(), classLoader,
                        NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS,
                        symbols, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional.
        }
    }

    private static int discoverPlayerRootViewId(DexKitBridge bridge,
                                                ClassLoader classLoader,
                                                ApkResourceIndex resourceIndex,
                                                String playerVideoSurfaceClassName) {
        if (resourceIndex == null) return 0;
        try {
            // Step 1: PlayerActivity method referencing "player_fragment" -> player fragment class.
            ClassData playerActData = bridge.getClassData(PLAYER_ACTIVITY_NAME);
            String playerFragmentClassName = null;
            if (playerActData != null) {
                Set<String> fragTypes = new LinkedHashSet<>();
                for (MethodData md : playerActData.getMethods()) {
                    if (!methodUsesString(md, "player_fragment")) continue;
                    for (UsingFieldData ufd : md.getUsingFields()) {
                        FieldData fd = ufd.getField();
                        if (!PLAYER_ACTIVITY_NAME.equals(fd.getDeclaredClassName())) continue;
                        String ftype = fd.getTypeName();
                        Class<?> cls = loadClassQuiet(ftype, classLoader);
                        if (cls != null && isFragmentClass(cls)) {
                            fragTypes.add(ftype);
                        }
                    }
                }
                if (fragTypes.size() == 1) {
                    playerFragmentClassName = fragTypes.iterator().next();
                }
            }

            // Step 2: Fragment's View (LayoutInflater, ViewGroup, Bundle) method -> layout resId.
            if (playerFragmentClassName != null) {
                ClassData fragData = bridge.getClassData(playerFragmentClassName);
                if (fragData != null) {
                    List<Integer> layoutIds = new ArrayList<>();
                    for (MethodData md : fragData.getMethods()) {
                        if ("android.view.View".equals(md.getReturnTypeName())
                                && Arrays.asList("android.view.LayoutInflater",
                                        "android.view.ViewGroup", "android.os.Bundle")
                                .equals(md.getParamTypeNames())) {
                            collectLayoutIdsFromMethod(md, resourceIndex, layoutIds);
                            if (layoutIds.isEmpty()) {
                                // 1-hop ViewBinding / inflate helper called from onCreateView.
                                for (MethodData inv : md.getInvokes()) {
                                    if (!isJdkOrAndroidClass(inv.getDeclaredClassName())) {
                                        collectLayoutIdsFromMethod(inv, resourceIndex, layoutIds);
                                    }
                                }
                            }
                        }
                    }
                    for (int layoutId : layoutIds) {
                        int rootId = resourceIndex.resolveLayoutRootViewId(layoutId);
                        if (rootId != 0) {
                            return rootId;
                        }
                    }
                }
            }

            // Step 3: Fallback scan over layout XML entries referencing PlaylistVideoView / video surface.
            return resourceIndex.findPlayerLayoutRootViewIdFallback(playerVideoSurfaceClassName);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void collectLayoutIdsFromMethod(MethodData md,
                                                   ApkResourceIndex resourceIndex,
                                                   List<Integer> out) {
        try {
            List<UsingNumberData> nums = md.getUsingNumbers();
            if (nums == null) return;
            for (UsingNumberData n : nums) {
                int id = n.intValue();
                if (resourceIndex.isLayoutResourceId(id) && !out.contains(id)) {
                    out.add(id);
                }
            }
        } catch (Throwable ignored) {
            // Skip unreadable numbers.
        }
    }

    private static boolean isFragmentClass(Class<?> cls) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            String n = cur.getName();
            if ("androidx.fragment.app.Fragment".equals(n)
                    || "android.app.Fragment".equals(n)) {
                return true;
            }
            cur = cur.getSuperclass();
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Group 7 discovery helpers (UI Declutter — all 25 SYM_* keys)
    // -------------------------------------------------------------------------

    private static void discoverDeppTargets(DexKitBridge bridge,
                                            ClassLoader classLoader,
                                            Map<String, String> symbols,
                                            Map<String, Class<?>> resolvedClasses) {
        Class<?> billboardUiBg = resolvedClasses.get(NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS);
        ClassData billboardUiBgData = billboardUiBg != null
                ? bridge.getClassData(billboardUiBg.getName()) : null;
        Set<String> bbReferencedTypes = billboardUiBgData != null
                ? collectReferencedTypes(billboardUiBgData) : Collections.emptySet();

        // 1. deppElementBaseClass: abstract class with equals(Object), System.identityHashCode,
        // abstract String (), and abstract inner-class ($) 0-arg data accessor.
        Class<?> deppElemClass = null;
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.ABSTRACT)
                            .addMethod(MethodMatcher.create()
                                    .name("equals")
                                    .returnType("boolean")
                                    .paramTypes("java.lang.Object"))
                            .addMethod(MethodMatcher.create()
                                    .addInvoke(MethodMatcher.create()
                                            .declaredClass("java.lang.System")
                                            .name("identityHashCode")))));
            if (matches != null && !matches.isEmpty()) {
                List<Class<?>> cands = new ArrayList<>();
                for (ClassData cd : matches) {
                    if (Modifier.isInterface(cd.getModifiers())) continue;
                    Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                    if (cls == null || cls.isInterface() || !Modifier.isAbstract(cls.getModifiers())) {
                        continue;
                    }
                    if (!hasAbstractStringMethod(cls) || !hasAbstractInnerDataMethod(cls)) {
                        continue;
                    }
                    if (!bbReferencedTypes.isEmpty() && !bbReferencedTypes.contains(cls.getName())) {
                        continue;
                    }
                    cands.add(cls);
                }
                if (cands.size() == 1) {
                    deppElemClass = cands.get(0);
                    symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS,
                            deppElemClass.getName());
                    resolvedClasses.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS,
                            deppElemClass);
                }
            }
        } catch (Throwable ignored) {
            // Optional declutter.
        }
        if (deppElemClass == null) return;

        // 2. deppElementDataMethod: abstract 0-arg inner-class ($) method on deppElementBaseClass.
        List<Method> dataMethods = new ArrayList<>();
        for (Method m : safeDeclaredMethods(deppElemClass)) {
            if (Modifier.isAbstract(m.getModifiers())
                    && m.getParameterTypes().length == 0
                    && m.getReturnType().getName().contains("$")) {
                dataMethods.add(m);
            }
        }
        if (dataMethods.size() > 1 && billboardUiBgData != null) {
            Set<String> bbInvoked = collectInvokedMethodNamesOnClass(
                    billboardUiBgData, deppElemClass.getName());
            List<Method> narrowed = new ArrayList<>();
            for (Method m : dataMethods) {
                if (bbInvoked.contains(m.getName())) narrowed.add(m);
            }
            if (!narrowed.isEmpty()) dataMethods = narrowed;
        }
        if (dataMethods.size() == 1) {
            symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD,
                    dataMethods.get(0).getName());
        }

        // 3. deppContainerInterface + deppContainerChildrenMethod:
        // Interface implemented by subclasses of deppElementBaseClass with 0-arg List<deppElem> method.
        try {
            ClassDataList subclasses = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().superClass(deppElemClass.getName())));
            Set<String> ifaceNames = new LinkedHashSet<>();
            if (subclasses != null) {
                for (ClassData sub : subclasses) {
                    for (ClassData iface : sub.getInterfaces()) {
                        if (!isJdkOrAndroidClass(iface.getName())) {
                            ifaceNames.add(iface.getName());
                        }
                    }
                }
            }
            List<Class<?>> containerCandidates = new ArrayList<>();
            for (String ifaceName : ifaceNames) {
                Class<?> iface = loadClassQuiet(ifaceName, classLoader);
                if (iface == null || !iface.isInterface()) continue;
                Method childrenM = findUniqueListChildrenMethod(iface, deppElemClass);
                if (childrenM != null) {
                    containerCandidates.add(iface);
                }
            }
            if (containerCandidates.size() > 1) {
                // Prefer interface declaring a default method or Orientation reference.
                List<Class<?>> withDefault = new ArrayList<>();
                for (Class<?> c : containerCandidates) {
                    for (Method m : safeDeclaredMethods(c)) {
                        if (m.isDefault()) {
                            withDefault.add(c);
                            break;
                        }
                    }
                }
                if (withDefault.size() == 1) containerCandidates = withDefault;
            }
            if (containerCandidates.size() == 1) {
                Class<?> container = containerCandidates.get(0);
                symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, container.getName());
                resolvedClasses.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, container);
                Method childrenM = findUniqueListChildrenMethod(container, deppElemClass);
                if (childrenM != null) {
                    symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD,
                            childrenM.getName());
                }
            }
        } catch (Throwable ignored) {
            // Optional declutter.
        }

        // 4. deppFilterRegistryClass + deppFilterSkipMethod + deppElementTypeMethod:
        // public final boolean skip(DeppElement) invoking Set.contains + DeppElement.<type>():String.
        try {
            MethodDataList skipMatches = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                            .returnType("boolean")
                            .paramTypes(deppElemClass.getName())
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass("java.util.Set")
                                    .name("contains"))
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(deppElemClass.getName())
                                    .returnType("java.lang.String")
                                    .paramCount(0))));
            if (skipMatches != null && skipMatches.size() == 1) {
                MethodData skip = skipMatches.get(0);
                Class<?> filterCls = loadClassQuiet(skip.getDeclaredClassName(), classLoader);
                if (filterCls != null) {
                    symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS,
                            filterCls.getName());
                    resolvedClasses.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS,
                            filterCls);
                    symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, skip.getName());

                    Set<String> abstractStringMethods = new HashSet<>();
                    for (Method m : safeDeclaredMethods(deppElemClass)) {
                        if (Modifier.isAbstract(m.getModifiers())
                                && m.getReturnType() == String.class
                                && m.getParameterTypes().length == 0) {
                            abstractStringMethods.add(m.getName());
                        }
                    }
                    Set<String> invokedTypeMethods = new LinkedHashSet<>();
                    for (MethodData inv : skip.getInvokes()) {
                        if (deppElemClass.getName().equals(inv.getDeclaredClassName())
                                && "java.lang.String".equals(inv.getReturnTypeName())
                                && inv.getParamCount() == 0
                                && abstractStringMethods.contains(inv.getName())) {
                            invokedTypeMethods.add(inv.getName());
                        }
                    }
                    if (invokedTypeMethods.size() == 1) {
                        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD,
                                invokedTypeMethods.iterator().next());
                    }
                }
            }
        } catch (Throwable ignored) {
            // Optional declutter.
        }
    }

    private static void discoverPinotSectionTargets(DexKitBridge bridge,
                                                    ClassLoader classLoader,
                                                    Map<String, String> symbols,
                                                    Map<String, Class<?>> resolvedClasses,
                                                    DexToStringInspector dexInspector) {
        // Outer class has "PinotSectionData(__typename=" + ", loggingData=";
        // inner LoggingData class has "LoggingData(__typename=" + ", feature=".
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, symbols, resolvedClasses,
                "PinotSectionData(__typename=", ", loggingData=");
        Class<?> pinotSection = resolvedClasses.get(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS);
        if (pinotSection == null) return;

        Class<?> loggingClass = null;
        try {
            ClassDataList loggingMatches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .usingStrings("LoggingData(__typename=", ", feature=")));
            if (loggingMatches != null && !loggingMatches.isEmpty()) {
                List<ClassData> cands = new ArrayList<>(loggingMatches);
                String prefix = pinotSection.getName() + "$";
                cands = narrowClassData(cands, cd -> cd.getName().startsWith(prefix));
                if (cands.size() == 1) {
                    loggingClass = loadClassQuiet(cands.get(0).getName(), classLoader);
                }
            }
        } catch (Throwable ignored) {
            // Continue.
        }
        if (loggingClass == null) return;

        symbols.put("pinotLoggingDataClass", loggingClass.getName());
        resolvedClasses.put("pinotLoggingDataClass", loggingClass);

        Field loggingField = findUniqueField(pinotSection, loggingClass);
        if (loggingField != null) {
            symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD,
                    loggingField.getName());
        }

        if (dexInspector != null) {
            Map<String, String> labelFields = dexInspector.inspectToStringLabelFields(
                    loggingClass.getName());
            String featureFieldName = labelFields.get("feature");
            if (featureFieldName != null) {
                Field f = findNamedField(loggingClass, featureFieldName, String.class);
                if (f != null) {
                    symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, f.getName());
                }
            }
        }
    }

    private static void discoverBottomTabTargets(DexKitBridge bridge,
                                                 ClassLoader classLoader,
                                                 Map<String, String> symbols,
                                                 Map<String, Class<?>> resolvedClasses,
                                                 ApkResourceIndex resourceIndex) {
        Class<?> bottomTab = resolvedClasses.get("bottomTabInterface");
        if (bottomTab == null) return;

        try {
            // Map BottomTab$Name subclasses to canonical tab kind via their string clues.
            Map<String, String> nameSubKind = new HashMap<>();
            ClassDataList nameSubclasses = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().superClass(BOTTOM_TAB_NAME_CLASS)));
            if (nameSubclasses != null) {
                for (ClassData sub : nameSubclasses) {
                    String kind = classifyTabNameSubclass(sub);
                    if (kind != null) {
                        nameSubKind.put(sub.getName(), kind);
                    }
                }
            }

            // Collect all concrete BottomTab implementations.
            ClassDataList impls = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().addInterface(BOTTOM_TAB_INTERFACE)));
            if (impls == null || impls.isEmpty()) return;

            List<ClassData> concreteImpls = new ArrayList<>();
            for (ClassData cd : impls) {
                if (Modifier.isAbstract(cd.getModifiers()) || Modifier.isInterface(cd.getModifiers())) {
                    continue;
                }
                if (loadClassQuiet(cd.getName(), classLoader) != null) {
                    concreteImpls.add(cd);
                }
            }

            // Classify protected system tabs (Home, MyNetflix, Search) so they are never hidden.
            List<ClassData> hideable = new ArrayList<>();
            for (ClassData cd : concreteImpls) {
                String prot = classifyProtectedBottomTab(cd, nameSubKind, resourceIndex);
                if (prot == null) {
                    hideable.add(cd);
                }
            }

            Map<String, List<ClassData>> resolved = new LinkedHashMap<>();
            Set<String> claimed = new HashSet<>();

            String[][] specs = {
                    {NetflixMappingProfile.SYM_BOTTOM_TAB_GAMES_CLASS, "games"},
                    {NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, "clips"},
                    {NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, "up_next"}
            };

            // Pass 1: BottomTab$Name subclass reference.
            for (String[] spec : specs) {
                String symKey = spec[0];
                String kind = spec[1];
                List<ClassData> hits = new ArrayList<>();
                for (ClassData cd : hideable) {
                    if (claimed.contains(cd.getName())) continue;
                    if (matchesBottomTabByNameSubclass(cd, kind, nameSubKind)) {
                        hits.add(cd);
                    }
                }
                if (hits.size() == 1) {
                    resolved.put(symKey, hits);
                    claimed.add(hits.get(0).getName());
                }
            }

            // Pass 2: AppView / CommandValue / string / resource label clues.
            for (String[] spec : specs) {
                String symKey = spec[0];
                String kind = spec[1];
                if (resolved.containsKey(symKey)) continue;
                List<ClassData> hits = new ArrayList<>();
                for (ClassData cd : hideable) {
                    if (claimed.contains(cd.getName())) continue;
                    if (matchesBottomTabByClues(cd, kind, resourceIndex)) {
                        hits.add(cd);
                    }
                }
                resolved.put(symKey, hits);
                if (hits.size() == 1) {
                    claimed.add(hits.get(0).getName());
                }
            }

            for (String[] spec : specs) {
                List<ClassData> hits = resolved.get(spec[0]);
                if (hits != null && hits.size() == 1) {
                    putLoadedClass(hits.get(0).getName(), classLoader,
                            spec[0], symbols, resolvedClasses);
                }
            }
        } catch (Throwable ignored) {
            // Optional declutter.
        }
    }

    private static String classifyTabNameSubclass(ClassData sub) {
        String name = sub.getName();
        if (name.endsWith("$Home")) return "home";
        if (name.endsWith("$MyNetflix")) return "my_netflix";
        if (name.endsWith("$Search")) return "search";
        if (name.endsWith("$Games")) return "games";
        if (name.endsWith("$VerticalVideoFeed") || name.endsWith("$Clips")
                || name.endsWith("$FastLaughs")) return "clips";
        if (name.endsWith("$UpNext") || name.endsWith("$NewAndHot")) return "up_next";

        Set<String> strings = collectAllStrings(sub);
        for (String s : strings) {
            if ("Home".equals(s) || "home".equals(s)) return "home";
            if ("MyNetflix".equals(s) || "My Netflix".equals(s)) return "my_netflix";
            if ("Search".equals(s) || "search".equals(s)) return "search";
            if ("Games".equals(s) || "games".equals(s)) return "games";
            if ("VerticalVideoFeed".equals(s) || "verticalVideoFeed".equals(s)
                    || "Clips".equals(s) || "FastLaughs".equals(s)) return "clips";
            if ("UpNext".equals(s) || "upNext".equals(s)
                    || "NewAndHot".equals(s) || "ComingSoon".equals(s)) return "up_next";
        }
        return null;
    }

    private static String classifyProtectedBottomTab(ClassData cd,
                                                     Map<String, String> nameSubKind,
                                                     ApkResourceIndex resourceIndex) {
        for (String kind : new String[]{"home", "my_netflix", "search"}) {
            if (matchesBottomTabByNameSubclass(cd, kind, nameSubKind)) {
                return kind;
            }
        }
        Set<String> fieldAndTypeTokens = collectReferencedTokens(cd);
        if (fieldAndTypeTokens.contains("browseTitles") || fieldAndTypeTokens.contains("HomeCommand")) {
            return "home";
        }
        if (fieldAndTypeTokens.contains("myNetflix") || fieldAndTypeTokens.contains("MyNetflixCommand")) {
            return "my_netflix";
        }
        if (fieldAndTypeTokens.contains("SearchCommand")
                || (fieldAndTypeTokens.contains("search") && !fieldAndTypeTokens.contains("newsFeed"))) {
            return "search";
        }
        if (resourceIndex != null) {
            Set<String> labels = collectReferencedResourceStrings(cd, resourceIndex);
            if (labels.contains("home")) return "home";
            if (labels.contains("my netflix")) return "my_netflix";
            if (labels.contains("search")) return "search";
        }
        return null;
    }

    private static boolean matchesBottomTabByNameSubclass(ClassData cd,
                                                          String kind,
                                                          Map<String, String> nameSubKind) {
        Set<String> refTypes = collectReferencedTypes(cd);
        for (Map.Entry<String, String> entry : nameSubKind.entrySet()) {
            if (kind.equals(entry.getValue()) && refTypes.contains(entry.getKey())) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesBottomTabByClues(ClassData cd,
                                                   String kind,
                                                   ApkResourceIndex resourceIndex) {
        Set<String> tokens = collectReferencedTokens(cd);
        Set<String> strings = collectAllStrings(cd);
        Set<String> labels = resourceIndex != null
                ? collectReferencedResourceStrings(cd, resourceIndex) : Collections.emptySet();
        if ("games".equals(kind)) {
            return containsAny(tokens, "gamesTab", "GamesTabCommand", "GamesTab", "GameTab")
                    || containsAny(strings, "Games", "games", "gamesTab")
                    || labels.contains("games");
        }
        if ("clips".equals(kind)) {
            return containsAny(tokens, "VerticalVideoFeed", "verticalVideoFeed", "FastLaughs",
                    "fastLaughs", "clips", "ClipsCommand", "FastLaughsCommand", "clipsTab")
                    || containsAny(strings, "VerticalVideoFeed", "verticalVideoFeed",
                    "FastLaughs", "Clips", "clips")
                    || containsAny(labels, "clips", "fast laughs", "my clips", "shorts", "feed");
        }
        if ("up_next".equals(kind)) {
            return containsAny(tokens, "UpNext", "upNext", "NewAndHot", "newAndHot",
                    "ComingSoon", "comingSoon", "newsFeed", "NewsFeedCommand")
                    || containsAny(strings, "UpNext", "upNext", "New & Hot", "new&Hot",
                    "NewAndHot", "ComingSoon")
                    || containsAny(labels, "new & hot", "new &amp; hot", "coming soon", "up next");
        }
        return false;
    }

    private static void discoverContentBarTargets(DexKitBridge bridge,
                                                  ClassLoader classLoader,
                                                  Map<String, String> symbols,
                                                  Map<String, Class<?>> resolvedClasses) {
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings("contentMenu", "games", "new&Hot")));
            if (matches == null || matches.isEmpty()) return;
            List<ClassData> cands = new ArrayList<>(matches);
            cands = narrowClassData(cands, cd -> classUsesTypeOrString(cd, "DefaultGenreItem"));
            if (cands.size() != 1) return;
            ClassData hit = cands.get(0);
            Class<?> cls = loadClassQuiet(hit.getName(), classLoader);
            if (cls == null) return;
            symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, cls.getName());
            resolvedClasses.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, cls);

            List<MethodData> methodHits = new ArrayList<>();
            for (MethodData md : hit.getMethods()) {
                if (md.isConstructor() || md.isStaticInitializer()) continue;
                List<String> us = md.getUsingStrings();
                if (us != null && us.contains("contentMenu")
                        && us.contains("games") && us.contains("new&Hot")) {
                    methodHits.add(md);
                }
            }
            if (methodHits.size() > 1) {
                List<MethodData> staticHits = new ArrayList<>();
                for (MethodData md : methodHits) {
                    if (Modifier.isStatic(md.getModifiers())) staticHits.add(md);
                }
                if (staticHits.size() == 1) methodHits = staticHits;
            }
            if (methodHits.size() == 1) {
                symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD,
                        methodHits.get(0).getName());
            }
        } catch (Throwable ignored) {
            // Optional declutter.
        }
    }

    private static void discoverMomentsFeaturesTargets(DexKitBridge bridge,
                                                       ClassLoader classLoader,
                                                       Map<String, String> symbols,
                                                       Map<String, Class<?>> resolvedClasses) {
        Class<?> userMarks = loadClassQuiet(USER_MARKS_CONTROLLER_NAME, classLoader);
        if (userMarks == null) return;
        Field mfField = findNamedField(userMarks, "momentsFeatures", null);
        if (mfField == null) return;
        Class<?> momentsCls = mfField.getType();
        if (momentsCls == null || momentsCls.isPrimitive()) return;

        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, momentsCls.getName());
        resolvedClasses.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, momentsCls);

        List<Method> boolMethods = new ArrayList<>();
        for (Method m : safeDeclaredMethods(momentsCls)) {
            if (!m.isBridge() && !m.isSynthetic()
                    && Modifier.isPublic(m.getModifiers())
                    && !Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == boolean.class
                    && m.getParameterTypes().length == 0) {
                boolMethods.add(m);
            }
        }
        if (boolMethods.size() > 1) {
            ClassData umData = bridge.getClassData(USER_MARKS_CONTROLLER_NAME);
            if (umData != null) {
                Set<String> called = collectInvokedMethodNamesOnClass(umData, momentsCls.getName());
                List<Method> narrowed = new ArrayList<>();
                for (Method m : boolMethods) {
                    if (called.contains(m.getName())) narrowed.add(m);
                }
                if (!narrowed.isEmpty()) boolMethods = narrowed;
            }
        }
        if (boolMethods.size() == 1) {
            symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD,
                    boolMethods.get(0).getName());
        }
    }

    private static void discoverPlayerFeatureFlagsTargets(DexKitBridge bridge,
                                                          ClassLoader classLoader,
                                                          Map<String, String> symbols,
                                                          Map<String, Class<?>> resolvedClasses,
                                                          DexToStringInspector dexInspector) {
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, symbols, resolvedClasses,
                "PlayerFeatureFlags(brightnessControlsSupported=", ", momentsEnabled=",
                ", isMomentsForAdsPlanEnabled=");
        Class<?> flagsClass = resolvedClasses.get(
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS);
        if (flagsClass == null) return;

        Class<?> momentsClass = resolvedClasses.get(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS);
        try {
            MethodDataList builders = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC)
                            .returnType(flagsClass.getName())
                            .paramCount(0)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(flagsClass.getName())
                                    .name("<init>"))));
            if (builders != null && !builders.isEmpty()) {
                List<MethodData> cands = new ArrayList<>();
                for (MethodData md : builders) {
                    if (!md.getDeclaredClassName().equals(flagsClass.getName())) {
                        cands.add(md);
                    }
                }
                if (cands.size() > 1 && momentsClass != null) {
                    List<MethodData> withMoments = new ArrayList<>();
                    for (MethodData md : cands) {
                        ClassData owner = md.getDeclaredClass();
                        if (owner != null && classUsesTypeOrString(owner, momentsClass.getName())) {
                            withMoments.add(md);
                        }
                    }
                    if (!withMoments.isEmpty()) cands = withMoments;
                }
                if (cands.size() > 1) {
                    List<MethodData> withAdSupported = new ArrayList<>();
                    for (MethodData md : cands) {
                        ClassData owner = md.getDeclaredClass();
                        if (owner != null && classUsesTypeOrString(owner, "AD_SUPPORTED")) {
                            withAdSupported.add(md);
                        }
                    }
                    if (!withAdSupported.isEmpty()) cands = withAdSupported;
                }
                if (cands.size() == 1) {
                    MethodData builderMethod = cands.get(0);
                    Class<?> builderCls = loadClassQuiet(
                            builderMethod.getDeclaredClassName(), classLoader);
                    if (builderCls != null) {
                        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS,
                                builderCls.getName());
                        resolvedClasses.put(
                                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS,
                                builderCls);
                        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD,
                                builderMethod.getName());
                    }
                }
            }
        } catch (Throwable ignored) {
            // Optional declutter.
        }

        if (dexInspector != null) {
            Map<String, String> labelFields = dexInspector.inspectToStringLabelFields(
                    flagsClass.getName());
            String momentsFieldName = labelFields.get("momentsEnabled");
            String adsMomentsFieldName = labelFields.get("isMomentsForAdsPlanEnabled");
            if (momentsFieldName != null && !momentsFieldName.equals(adsMomentsFieldName)) {
                Field f = findNamedField(flagsClass, momentsFieldName, boolean.class);
                if (f != null) {
                    symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD,
                            f.getName());
                }
            }
            if (adsMomentsFieldName != null && !adsMomentsFieldName.equals(momentsFieldName)) {
                Field f = findNamedField(flagsClass, adsMomentsFieldName, boolean.class);
                if (f != null) {
                    symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD,
                            f.getName());
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Group 8 discovery helpers (Player QoL — all 14 SYM_* keys)
    // -------------------------------------------------------------------------

    private static void discoverQolTargets(DexKitBridge bridge,
                                           ClassLoader classLoader,
                                           Map<String, String> symbols,
                                           Map<String, Class<?>> resolvedClasses) {
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS, symbols, resolvedClasses,
                "ThumbsButtonsInput(topLevelVideoId=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS, symbols, resolvedClasses,
                "PlayerTopBarState(isVisible=", ", thumbsButtonsInput=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS, symbols,
                resolvedClasses, "ContentAdvisoryState(videoId=", ", isAdvisoryDisabled=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS, symbols,
                resolvedClasses, "PlayerBrightnessSliderState(value=");

        String pauseEventOuter = outerClassPrefix(
                symbols.get(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS));
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS,
                symbols, resolvedClasses, pauseEventOuter,
                "PlayerBrightnessChangedEvent(newBrightnessValue=");
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_STARTED_EVENT_CLASS,
                symbols, resolvedClasses, pauseEventOuter,
                "PlayerStarted(playbackItem=", ", brightnessValue=");

        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS,
                symbols, resolvedClasses, null,
                "Svod(skipCreditsType=", ", isSkipCreditsVisible=");
        String expOuter = outerClassPrefix(
                symbols.get(NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS));
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS,
                symbols, resolvedClasses, expOuter,
                "Interrupter(isPlayFromBeginningButtonVisible=");
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS,
                symbols, resolvedClasses, expOuter,
                "NextEpisodeSeamless(backgroundImageUrl=", ", thumbsButtonsInput=");

        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS,
                symbols, resolvedClasses, null,
                "OnSkipCreditsButtonClick(skipCreditsType=");
        String clickOuter = outerClassPrefix(
                symbols.get(NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS));
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS,
                symbols, resolvedClasses, clickOuter, "OnContinueWatchingClick");
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS,
                symbols, resolvedClasses, clickOuter, "OnNextEpisodeButtonClick");
        putUniqueInnerToStringClass(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS,
                symbols, resolvedClasses, clickOuter, "OnWatchCreditsButtonClick");

        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_UI_STATE_CLASS, symbols, resolvedClasses,
                "PlayerUiState(topBarState=", ", eventSink=");
    }

    private static void putUniqueInnerToStringClass(DexKitBridge bridge,
                                                    ClassLoader classLoader,
                                                    String symbol,
                                                    Map<String, String> out,
                                                    Map<String, Class<?>> resolvedClasses,
                                                    String preferredOuterPrefix,
                                                    String... anchors) {
        try {
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addMethod(MethodMatcher.create()
                                    .name("toString")
                                    .returnType("java.lang.String")
                                    .paramCount(0)
                                    .usingStrings(anchors))));
            if (matches == null || matches.isEmpty()) {
                putUniqueClassByStrings(bridge, classLoader, symbol, out, resolvedClasses, anchors);
                return;
            }
            List<ClassData> cands = new ArrayList<>();
            for (ClassData cd : matches) {
                if (cd.getName().contains("$")) cands.add(cd);
            }
            if (cands.isEmpty()) cands.addAll(matches);
            if (cands.size() > 1 && preferredOuterPrefix != null) {
                cands = narrowClassData(cands, cd -> cd.getName().startsWith(preferredOuterPrefix));
            }
            if (cands.size() == 1) {
                putLoadedClass(cands.get(0).getName(), classLoader, symbol, out, resolvedClasses);
            }
        } catch (Throwable ignored) {
            // Optional QoL symbol.
        }
    }

    private static String outerClassPrefix(String className) {
        if (className == null) return null;
        int dollar = className.indexOf('$');
        return dollar > 0 ? className.substring(0, dollar + 1) : null;
    }

    // -------------------------------------------------------------------------
    // Phase 2: Executable target binding (used on BOTH cold launch and cache hit)
    // -------------------------------------------------------------------------

    static void discoverExecutableTargets(
            Map<String, String> symbols,
            Map<String, Class<?>> classes,
            Method vodIngestMethod,
            Map<String, Method> methods,
            Map<String, Field> fields,
            Map<String, Constructor<?>> constructors,
            ClassLoader classLoader,
            DexKitBridge bridge,
            DexToStringInspector dexInspector
    ) {
        // ---- Group 1: Adblock & Probes ----
        if (vodIngestMethod != null) {
            methods.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, vodIngestMethod);
        }

        Class<?> advertsClass = vodIngestMethod == null
                ? classes.get("vodAdvertsClass") : vodIngestMethod.getParameterTypes()[1];
        Field advertsList = advertsClass == null ? null : findAdBreaksListField(advertsClass);
        if (advertsClass != null) {
            symbols.put("vodAdvertsClass", advertsClass.getName());
            classes.put("vodAdvertsClass", advertsClass);
        }
        putField(symbols, fields, "vodAdBreaksField", advertsList);

        // Resolve manifest VOD AdBreak item class from Adverts.adBreaks generic List<T> type.
        Class<?> vodBreakClass = classes.get("vodAdBreakClass");
        if (vodBreakClass == null && advertsList != null) {
            vodBreakClass = extractFirstTypeArg(safeGenericType(advertsList));
            if (vodBreakClass != null && vodBreakClass != Object.class) {
                symbols.put("vodAdBreakClass", vodBreakClass.getName());
                classes.put("vodAdBreakClass", vodBreakClass);
            }
        }

        Class<?> playgraphBreakClass = classes.get("adPlaygraphBreakClass");
        if (playgraphBreakClass != null) {
            runGuarded(() -> bindAdPlaygraphBreakFields(playgraphBreakClass, symbols, fields, dexInspector));
        }
        Class<?> vodBreakTarget = vodBreakClass != null ? vodBreakClass : playgraphBreakClass;
        if (vodBreakTarget != null) {
            putField(symbols, fields, "vodAdBreakLocationField",
                    resolveNamedOrUniqueField(symbols, "vodAdBreakLocationField", vodBreakTarget,
                            "locationMs", f -> f.getType() == long.class));
            putField(symbols, fields, "vodAdBreakPrerollField",
                    resolveNamedOrUniqueField(symbols, "vodAdBreakPrerollField", vodBreakTarget,
                            "isPreroll", f -> f.getType() == boolean.class));
            putField(symbols, fields, "vodAdBreakAdsField",
                    resolveNamedOrUniqueField(symbols, "vodAdBreakAdsField", vodBreakTarget,
                            "ads", f -> List.class.isAssignableFrom(f.getType())));
        }

        // PauseAdBlocker constructor + pauseAdPayloadField!
        Class<?> pauseEvent = classes.get(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS);
        if (pauseEvent != null) {
            Constructor<?> pauseCtor = findUniquePayloadConstructor(pauseEvent);
            if (pauseCtor != null) {
                constructors.put("pauseAdEventConstructor", pauseCtor);
                pauseCtor.setAccessible(true);
                symbols.put("pauseAdEventConstructor", pauseCtor.getDeclaringClass().getName());
                Class<?> payloadType = pauseCtor.getParameterTypes()[0];
                Field payloadField = findUniqueField(pauseEvent, f -> f.getType() == payloadType);
                putField(symbols, fields, "pauseAdPayloadField", payloadField);
            }
        }

        // AdBreakCallbackProbe Runnable.run()
        Class<?> adBreakCallback = classes.get(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS);
        if (adBreakCallback != null) {
            putMethod(symbols, methods, "adBreakCallbackRunMethod",
                    findUniqueDeclaredMethod(adBreakCallback, m ->
                            "run".equals(m.getName())
                                    && m.getReturnType() == void.class
                                    && m.getParameterTypes().length == 0));
        }

        // AdPlaygraphProbe broker methods
        Class<?> broker = classes.get(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS);
        if (broker != null) {
            putMethod(symbols, methods, "adPlaygraphAddBreaksMethod",
                    findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, List.class)));
            putMethod(symbols, methods, "adPlaygraphRemoveBreaksMethod",
                    findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, ArrayList.class)));
            putMethod(symbols, methods, "adPlaygraphSkipToIndexMethod",
                    findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, int.class, long.class, long.class)));
            putMethod(symbols, methods, "adPlaygraphSkipBreakMethod",
                    findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, long.class)));
        }

        // ---- Group 2: Hawkins ----
        Class<?> hawkinsColor = classes.get(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS);
        Method composeColor = findUniqueDeclaredMethod(hawkinsColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == long.class
                    && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
        });
        putMethod(symbols, methods, NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD, composeColor);
        Class<?> composerClass = composeColor == null ? null : composeColor.getParameterTypes()[1];
        if (composerClass != null) {
            classes.put("composeComposerClass", composerClass);
        }

        Class<?> hawkinsColorMap = classes.get(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS);
        if (hawkinsColorMap != null && composerClass != null) {
            Method colorMapMethod = resolveNamedOrUniqueMethod(
                    symbols, NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, hawkinsColorMap,
                    m -> {
                        Class<?>[] p = m.getParameterTypes();
                        return Modifier.isStatic(m.getModifiers())
                                && !m.getReturnType().isPrimitive()
                                && m.getReturnType() != void.class
                                && p.length == 3
                                && !p[0].isPrimitive()
                                && p[1] == composerClass
                                && p[2] == int.class;
                    });
            putMethod(symbols, methods, NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD,
                    colorMapMethod);
        }

        Class<?> viewColor = classes.get(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS);
        Method singleColor = findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 1 && !p[0].isPrimitive();
        });
        putMethod(symbols, methods,
                NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, singleColor);
        Class<?> tokenColor = singleColor == null ? null : singleColor.getParameterTypes()[0];
        if (tokenColor != null) classes.put("hawkinsTokenColorClass", tokenColor);
        Method multiColor = findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 3 && p[0] == tokenColor && !p[1].isPrimitive()
                    && p[2] == int.class;
        });
        putMethod(symbols, methods,
                NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, multiColor);
        if (multiColor != null) {
            classes.put("hawkinsAppearanceClass", multiColor.getParameterTypes()[1]);
        }

        Class<?> dimenClass = classes.get(NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS);
        Method viewDimen = findUniqueDeclaredMethod(dimenClass, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == float.class
                    && p.length == 1 && !p[0].isPrimitive();
        });
        putMethod(symbols, methods, NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD, viewDimen);
        Class<?> dimenToken = viewDimen == null ? null : viewDimen.getParameterTypes()[0];
        if (dimenToken != null) classes.put("hawkinsTokenDimenClass", dimenToken);
        Method composeDimen = findUniqueDeclaredMethod(dimenClass, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == float.class
                    && p.length == 2 && p[0] == dimenToken && p[1].isInterface();
        });
        putMethod(symbols, methods,
                NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, composeDimen);

        Class<?> textStyle = classes.get(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS);
        Class<?> hawkinsTypo = classes.get(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS);
        Method composeTypo = findUniqueDeclaredMethod(hawkinsTypo, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == textStyle
                    && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
        });
        putMethod(symbols, methods,
                NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD, composeTypo);
        Class<?> viewTypo = classes.get(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS);
        Method applyViewTypo = findUniqueDeclaredMethod(viewTypo, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == void.class
                    && p.length == 2 && android.view.View.class.isAssignableFrom(p[0])
                    && !p[1].isPrimitive();
        });
        putMethod(symbols, methods,
                NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, applyViewTypo);

        // ---- Group 3: Compose Typography & Snapshot ----
        Class<?> fontWeight = classes.get(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS);
        Class<?> fontFamily = classes.get(NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS);
        if (textStyle != null) {
            runGuarded(() -> bindComposeTextStyleTargets(textStyle, fontWeight, fontFamily,
                    classes, symbols, methods, fields, dexInspector));
        }

        putField(symbols, fields, NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD,
                findUniqueField(fontWeight, int.class));
        putConstructor(symbols, constructors, "composeFontWeightConstructor",
                findUniqueConstructor(fontWeight,
                        p -> Arrays.equals(p, new Class<?>[]{int.class})));

        Class<?> snapshotFactory = classes.get(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS);
        if (snapshotFactory != null) {
            Method createState = resolveNamedOrUniqueMethod(
                    symbols, NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD,
                    snapshotFactory, m -> {
                        Class<?>[] p = m.getParameterTypes();
                        return Modifier.isStatic(m.getModifiers()) && p.length == 1
                                && p[0] == Object.class
                                && !m.getReturnType().isPrimitive()
                                && m.getReturnType() != void.class;
                    });
            putMethod(symbols, methods,
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, createState);
        }

        Class<?> snapshotState = classes.get(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS);
        if (snapshotState != null) {
            Method getter = resolveSnapshotStateGetter(
                    snapshotState,
                    symbols.get(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD));
            Method setter = resolveSnapshotStateSetter(
                    snapshotState,
                    symbols.get(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD),
                    getter,
                    bridge);
            putMethod(symbols, methods,
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, getter);
            putMethod(symbols, methods,
                    NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD, setter);
        }

        // ---- Group 4: Compose Shapes, Borders, Spacing ----
        Class<?> corner = classes.get(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS);
        if (corner != null) {
            Method toPx = findUniqueDeclaredMethod(corner, m -> {
                Class<?>[] p = m.getParameterTypes();
                return m.getReturnType() == float.class && p.length == 2
                        && p[0] == long.class && !p[1].isPrimitive();
            });
            putMethod(symbols, methods, NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD, toPx);
            putField(symbols, fields, NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD,
                    findUniqueField(corner, float.class));
        }

        Class<?> shapeFactory = classes.get(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS);
        if (shapeFactory != null) {
            Method roundedAll = findUniqueDeclaredMethod(shapeFactory, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && p.length == 1
                        && p[0] == float.class
                        && !m.getReturnType().isPrimitive() && m.getReturnType() != void.class;
            });
            Class<?> shapeRet = roundedAll == null ? null : roundedAll.getReturnType();
            Method roundedEach = findUniqueDeclaredMethod(shapeFactory, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && p.length == 4
                        && p[0] == float.class && p[1] == float.class
                        && p[2] == float.class && p[3] == float.class
                        && (shapeRet == null
                                ? (!m.getReturnType().isPrimitive() && m.getReturnType() != void.class)
                                : m.getReturnType() == shapeRet);
            });
            putMethod(symbols, methods, "composeShapeRoundedAllMethod", roundedAll);
            putMethod(symbols, methods, "composeShapeRoundedEachMethod", roundedEach);
        }

        Class<?> borderNode = classes.get(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS);
        if (borderNode != null) {
            Constructor<?> ctor = findUniqueConstructor(borderNode, p ->
                    p.length == 3 && p[0] == float.class
                            && !p[1].isPrimitive() && !p[2].isPrimitive());
            putConstructor(symbols, constructors, "composeBorderNodeConstructor", ctor);
            if (ctor != null) {
                Class<?> brush = ctor.getParameterTypes()[1];
                Class<?> shape = ctor.getParameterTypes()[2];
                Class<?> borderFactory = classes.get(NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS);
                Method borderBrush = findUniqueDeclaredMethod(borderFactory, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return Modifier.isStatic(m.getModifiers()) && p.length == 4
                            && ((p[0] == float.class && p[2] == brush && p[3] == shape)
                            || (p[1] == float.class && p[2] == brush && p[3] == shape));
                });
                Method borderColor = findUniqueDeclaredMethod(borderFactory, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return Modifier.isStatic(m.getModifiers()) && p.length == 4
                            && ((p[0] == float.class && p[1] == long.class && p[3] == shape)
                            || (p[1] == float.class && p[2] == long.class && p[3] == shape));
                });
                putMethod(symbols, methods, "composeBorderModifierBrushMethod", borderBrush);
                putMethod(symbols, methods, "composeBorderModifierColorMethod", borderColor);
            }
        }

        Class<?> strokeFactory = classes.get(
                NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS);
        Method strokeFactoryMethod = findUniqueDeclaredMethod(strokeFactory, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && p.length == 2
                    && ((p[0] == long.class && p[1] == float.class)
                    || (p[0] == float.class && p[1] == long.class));
        });
        putMethod(symbols, methods, "composeBorderStrokeFactoryMethod", strokeFactoryMethod);

        Class<?> spacedBy = classes.get(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS);
        putConstructor(symbols, constructors, "composeSpacedByConstructor",
                findUniqueConstructor(spacedBy, p -> p.length == 3
                        && p[0] == float.class && p[1] == boolean.class && !p[2].isPrimitive()));
        Class<?> paddingElement = classes.get(
                NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS);
        putConstructor(symbols, constructors, "composePaddingElementConstructor",
                findUniqueConstructor(paddingElement, p -> p.length == 6
                        && p[0] == float.class && p[1] == float.class
                        && p[2] == float.class && p[3] == float.class
                        && p[4] == boolean.class && !p[5].isPrimitive()));
        Class<?> paddingValues = classes.get(
                NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS);
        putConstructor(symbols, constructors, "composePaddingValuesConstructor",
                findUniqueConstructor(paddingValues, p -> p.length == 4
                        && p[0] == float.class && p[1] == float.class
                        && p[2] == float.class && p[3] == float.class));

        // ---- Group 5: Views & Epoxy ----
        Class<?> outlineProvider = classes.get(NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS);
        if (outlineProvider != null) {
            putField(symbols, fields, NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD,
                    findUniqueField(outlineProvider, int.class));
            putField(symbols, fields, NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD,
                    findUniqueField(outlineProvider, boolean.class));
            putField(symbols, fields, NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD,
                    findUniqueField(outlineProvider, android.graphics.Rect.class));
            putMethod(symbols, methods, "viewOutlineGetOutlineMethod",
                    findUniqueDeclaredMethod(outlineProvider, m -> m.getReturnType() == void.class
                            && Arrays.equals(m.getParameterTypes(),
                                    new Class<?>[]{android.view.View.class,
                                            android.graphics.Outline.class})));
        }

        Class<?> buttonView = classes.get(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS);
        Class<?> buttonAttrs = classes.get(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS);
        Class<?> buttonOutline = classes.get(NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS);
        Class<?> buttonDrawable = classes.get(NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS);
        if (buttonOutline != null && buttonView != null) {
            putField(symbols, fields, "netflixButtonOutlineViewField",
                    findUniqueField(buttonOutline, f -> f.getType() == buttonView));
            putField(symbols, fields, "netflixButtonOutlineRectField",
                    findUniqueField(buttonOutline, android.graphics.Rect.class));
            putMethod(symbols, methods, "netflixButtonOutlineGetOutlineMethod",
                    findUniqueDeclaredMethod(buttonOutline, m -> m.getReturnType() == void.class
                            && Arrays.equals(m.getParameterTypes(),
                                    new Class<?>[]{android.view.View.class,
                                            android.graphics.Outline.class})));
        }
        if (buttonView != null && buttonAttrs != null) {
            putField(symbols, fields, "netflixButtonAttributesField",
                    findUniqueField(buttonView, f -> f.getType() == buttonAttrs));
            putMethod(symbols, methods, "netflixButtonSetAttributesMethod",
                    findUniqueDeclaredMethod(buttonView, m -> m.getReturnType() == void.class
                            && containsType(m.getParameterTypes(), buttonAttrs)));
        }
        if (buttonAttrs != null) {
            runGuarded(() -> bindNetflixButtonAttrsFields(buttonAttrs, buttonOutline, buttonDrawable,
                    symbols, fields, bridge, dexInspector));
        }

        Class<?> cardOutline = classes.get(NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS);
        if (cardOutline != null) {
            putField(symbols, fields, "netflixCardOutlineRadiusField",
                    findUniqueField(cardOutline, int.class));
            putMethod(symbols, methods, "netflixCardOutlineGetOutlineMethod",
                    findUniqueDeclaredMethod(cardOutline, m -> m.getReturnType() == void.class
                            && Arrays.equals(m.getParameterTypes(),
                                    new Class<?>[]{android.view.View.class,
                                            android.graphics.Outline.class})));
        }

        if (buttonDrawable != null && buttonAttrs != null) {
            putConstructor(symbols, constructors, "netflixButtonDrawableConstructor",
                    findUniqueConstructor(buttonDrawable,
                            p -> Arrays.equals(p, new Class<?>[]{buttonAttrs})));
        }

        Class<?> imageBorder = classes.get(NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS);
        if (imageBorder != null) {
            putField(symbols, fields, "netflixImageBorderRadiiField",
                    findUniqueField(imageBorder, float[].class));
            putField(symbols, fields, "netflixImageBorderStrokeWidthField",
                    findUniqueField(imageBorder, float.class));
            putField(symbols, fields, "netflixImageBorderStrokeColorField",
                    findUniqueField(imageBorder, int.class));
            putMethod(symbols, methods, "netflixImageBorderUpdatePathsMethod",
                    findUniqueDeclaredMethod(imageBorder, m -> m.getReturnType() == void.class
                            && m.getParameterTypes().length == 0));
        }

        Class<?> epoxy = classes.get(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS);
        if (epoxy != null) {
            putMethod(symbols, methods, "epoxyGetItemOffsetsMethod",
                    findUniqueDeclaredMethod(epoxy, m -> {
                        if (m.getReturnType() != void.class) return false;
                        Class<?>[] p = m.getParameterTypes();
                        return p.length == 4
                                && p[0] == android.graphics.Rect.class
                                && p[1] == android.view.View.class
                                && "androidx.recyclerview.widget.RecyclerView".equals(p[2].getName())
                                && "androidx.recyclerview.widget.RecyclerView$State".equals(p[3].getName());
                    }));
        }

        Class<?> netflixTextView = classes.get(NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS);
        putConstructor(symbols, constructors, "netflixTextViewConstructor",
                findUniqueConstructor(netflixTextView, p -> Arrays.equals(p,
                        new Class<?>[]{android.content.Context.class,
                                android.util.AttributeSet.class, int.class})));

        // ---- Group 6: Player & Letterboxing ----
        Class<?> videoSurface = classes.get(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS);
        putMethod(symbols, methods, "playerVideoSurfaceOnAttachedMethod",
                findUniqueDeclaredMethod(videoSurface, m ->
                        "onAttachedToWindow".equals(m.getName())
                                && m.getReturnType() == void.class
                                && m.getParameterTypes().length == 0));
        Class<?> videoCanvas = classes.get(NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS);
        putConstructor(symbols, constructors, "playerVideoCanvasConstructor",
                findUniqueConstructor(videoCanvas, p -> Arrays.equals(
                        p, new Class<?>[]{android.content.Context.class})));

        Class<?> netflixActivity = classes.get("netflixActivityClass");
        if (netflixActivity != null) {
            Method isPlayerAct = null;
            String cachedName = symbols.get("netflixActivityIsPlayerActivityMethod");
            if (cachedName != null && !cachedName.isEmpty()) {
                Method direct = safeGetDeclaredMethod(netflixActivity, cachedName);
                if (direct != null && direct.getReturnType() == boolean.class) {
                    isPlayerAct = direct;
                }
            }
            if (isPlayerAct == null) {
                Method directNamed = safeGetDeclaredMethod(netflixActivity, "isPlayerActivity");
                if (directNamed != null && directNamed.getReturnType() == boolean.class) {
                    isPlayerAct = directNamed;
                }
            }
            putMethod(symbols, methods, "netflixActivityIsPlayerActivityMethod", isPlayerAct);
        }

        // ---- Group 7: UI Declutter executable targets ----
        Class<?> deppElem = classes.get(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS);
        if (deppElem != null) {
            putMethod(symbols, methods, NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD,
                    resolveNamedOrUniqueMethod(symbols,
                            NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD, deppElem,
                            m -> Modifier.isAbstract(m.getModifiers())
                                    && m.getReturnType() == String.class
                                    && m.getParameterTypes().length == 0));
            putMethod(symbols, methods, NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD,
                    resolveNamedOrUniqueMethod(symbols,
                            NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD, deppElem,
                            m -> Modifier.isAbstract(m.getModifiers())
                                    && m.getParameterTypes().length == 0
                                    && m.getReturnType().getName().contains("$")));
        }

        Class<?> deppContainer = classes.get(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE);
        if (deppContainer != null) {
            putMethod(symbols, methods, NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD,
                    resolveNamedOrUniqueMethod(symbols,
                            NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD, deppContainer,
                            m -> List.class.isAssignableFrom(m.getReturnType())
                                    && m.getParameterTypes().length == 0));
        }

        Class<?> deppFilter = classes.get(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS);
        if (deppFilter != null && deppElem != null) {
            putMethod(symbols, methods, NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD,
                    resolveNamedOrUniqueMethod(symbols,
                            NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, deppFilter,
                            m -> m.getReturnType() == boolean.class
                                    && Arrays.equals(m.getParameterTypes(),
                                            new Class<?>[]{deppElem})));
        }

        Class<?> pinotSection = classes.get(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS);
        if (pinotSection != null) {
            Class<?> pinotLogging = classes.get("pinotLoggingDataClass");
            Field sectionLogging = resolveNamedOrUniqueField(
                    symbols, NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD,
                    pinotSection, null,
                    f -> pinotLogging != null
                            ? f.getType() == pinotLogging
                            : f.getType().getName().startsWith(pinotSection.getName() + "$"));
            putField(symbols, fields, NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD,
                    sectionLogging);
            if (sectionLogging != null) {
                Class<?> loggingType = sectionLogging.getType();
                classes.put("pinotLoggingDataClass", loggingType);
                Field featureField = resolveNamedOrUniqueField(
                        symbols, NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD,
                        loggingType, "feature", f -> f.getType() == String.class);
                putField(symbols, fields, NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD,
                        featureField);
            }
        }

        Class<?> bottomTab = classes.get("bottomTabInterface");
        if (bottomTab != null) {
            Method visible = findUniqueDeclaredMethod(bottomTab, m ->
                    m.getReturnType() == boolean.class && m.getParameterTypes().length == 0);
            putMethod(symbols, methods, NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD,
                    visible);
        }

        Class<?> contentBar = classes.get(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS);
        if (contentBar != null) {
            String cachedCbMethod = symbols.get(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD);
            Method cbMethod = null;
            if (cachedCbMethod != null) {
                cbMethod = findUniqueDeclaredMethod(contentBar, m ->
                        cachedCbMethod.equals(m.getName())
                                && !m.isBridge() && !m.isSynthetic());
            }
            putMethod(symbols, methods, NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD,
                    cbMethod);
        }

        Class<?> momentsCls = classes.get(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS);
        if (momentsCls != null) {
            Method momentsEnabled = resolveNamedOrUniqueMethod(
                    symbols, NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD,
                    momentsCls, m -> Modifier.isPublic(m.getModifiers())
                            && !Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == boolean.class
                            && m.getParameterTypes().length == 0);
            putMethod(symbols, methods, NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD,
                    momentsEnabled);
        }

        Class<?> flags = classes.get(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS);
        Class<?> flagsBuilder = classes.get(
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS);
        if (flagsBuilder != null && flags != null) {
            Method buildFlags = resolveNamedOrUniqueMethod(
                    symbols, NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD,
                    flagsBuilder, m -> m.getReturnType() == flags
                            && m.getParameterTypes().length == 0);
            putMethod(symbols, methods,
                    NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD, buildFlags);
        }
        if (flags != null) {
            String momentsFieldName = symbols.get(
                    NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD);
            String adsMomentsFieldName = symbols.get(
                    NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD);
            if (momentsFieldName != null) {
                putField(symbols, fields,
                        NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD,
                        findNamedField(flags, momentsFieldName, boolean.class));
            }
            if (adsMomentsFieldName != null) {
                putField(symbols, fields,
                        NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD,
                        findNamedField(flags, adsMomentsFieldName, boolean.class));
            }
        }
    }

    private static void bindAdPlaygraphBreakFields(Class<?> breakClass,
                                                   Map<String, String> symbols,
                                                   Map<String, Field> fields,
                                                   DexToStringInspector dexInspector) {
        Map<String, String> labelMap = dexInspector != null
                ? dexInspector.inspectToStringLabelFields(breakClass.getName())
                : Collections.emptyMap();

        Field locField = resolveBreakField(symbols, "adPlaygraphBreakLocationField", breakClass,
                labelMap, new String[]{"locationMs", "location", "breakLocationMs"},
                f -> f.getType() == long.class);
        Field segField = resolveBreakField(symbols, "adPlaygraphBreakSegmentsField", breakClass,
                labelMap, new String[]{"ads", "segments", "adSegments"},
                f -> List.class.isAssignableFrom(f.getType()));
        Field typeField = resolveBreakField(symbols, "adPlaygraphBreakTypeField", breakClass,
                labelMap, new String[]{"type", "presentationType", "adBreakPresentationType"},
                f -> f.getType().isEnum()
                        || f.getType().getName().contains("AdBreakPresentationType"));
        if (typeField == null) {
            typeField = resolveNamedOrUniqueField(symbols, "adPlaygraphBreakTypeField",
                    breakClass, null, f -> !f.getType().isPrimitive() && !f.getType().isArray()
                            && !f.getType().getName().startsWith("java."));
        }
        Field hydratedField = resolveBreakField(symbols, "adPlaygraphBreakHydratedField", breakClass,
                labelMap, new String[]{"isHydrated", "hydrated"},
                f -> f.getType() == boolean.class);

        putField(symbols, fields, "adPlaygraphBreakLocationField", locField);
        putField(symbols, fields, "adPlaygraphBreakSegmentsField", segField);
        putField(symbols, fields, "adPlaygraphBreakTypeField", typeField);
        putField(symbols, fields, "adPlaygraphBreakHydratedField", hydratedField);
    }

    private static Field resolveBreakField(Map<String, String> symbols,
                                           String key,
                                           Class<?> owner,
                                           Map<String, String> labelMap,
                                           String[] labelHints,
                                           Predicate<Field> typePredicate) {
        String cached = symbols.get(key);
        if (cached != null) {
            Field f = findNamedFieldMatching(owner, cached, typePredicate);
            if (f != null) return f;
        }
        for (String hint : labelHints) {
            String mapped = labelMap.get(hint);
            if (mapped != null) {
                Field f = findNamedFieldMatching(owner, mapped, typePredicate);
                if (f != null) return f;
            }
            Field direct = findNamedFieldMatching(owner, hint, typePredicate);
            if (direct != null) return direct;
        }
        return findUniqueField(owner, typePredicate);
    }

    private static void bindComposeTextStyleTargets(Class<?> textStyle,
                                                    Class<?> fontWeight,
                                                    Class<?> fontFamily,
                                                    Map<String, Class<?>> classes,
                                                    Map<String, String> symbols,
                                                    Map<String, Method> methods,
                                                    Map<String, Field> fields,
                                                    DexToStringInspector dexInspector) {
        Class<?> spanStyleCls = classes.get("composeSpanStyleClass");
        Class<?> paraStyleCls = classes.get("composeParagraphStyleClass");
        Map<String, String> tsLabels = dexInspector != null
                ? dexInspector.inspectToStringLabelFields(textStyle.getName())
                : Collections.emptyMap();

        Field spanField = resolveNamedOrUniqueField(
                symbols, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD, textStyle,
                tsLabels.get("alpha"), f -> {
                    if (spanStyleCls != null) return f.getType() == spanStyleCls;
                    if (f.getType().getName().endsWith(".SpanStyle")) return true;
                    return fontWeight != null && fontFamily != null
                            && findUniqueField(f.getType(), fontWeight) != null
                            && findUniqueField(f.getType(), fontFamily) != null;
                });
        Field paragraphField = resolveNamedOrUniqueField(
                symbols, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD, textStyle,
                tsLabels.get("textAlign"), f -> {
                    if (paraStyleCls != null) return f.getType() == paraStyleCls;
                    return f.getType().getName().endsWith(".ParagraphStyle");
                });
        putField(symbols, fields, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD,
                spanField);
        putField(symbols, fields, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD,
                paragraphField);

        if (spanField != null) {
            Class<?> spanType = spanField.getType();
            Map<String, String> spanLabels = dexInspector != null
                    ? dexInspector.inspectToStringLabelFields(spanType.getName())
                    : Collections.emptyMap();
            Field fontSizeField = resolveNamedOrUniqueField(
                    symbols, "composeSpanFontSizeField", spanType,
                    spanLabels.get("fontSize"), f -> f.getType() == long.class);
            putField(symbols, fields, "composeSpanFontSizeField", fontSizeField);
            putField(symbols, fields, "composeSpanFontWeightField",
                    findUniqueField(spanType, f -> fontWeight != null && f.getType() == fontWeight));
        }
        if (paragraphField != null) {
            Class<?> paraType = paragraphField.getType();
            Map<String, String> paraLabels = dexInspector != null
                    ? dexInspector.inspectToStringLabelFields(paraType.getName())
                    : Collections.emptyMap();
            Field lineHeightField = resolveNamedOrUniqueField(
                    symbols, "composeParagraphLineHeightField", paraType,
                    paraLabels.get("lineHeight"), f -> f.getType() == long.class);
            putField(symbols, fields, "composeParagraphLineHeightField", lineHeightField);
        }

        Method copy = findUniqueDeclaredMethod(textStyle, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == textStyle
                    && p.length >= 5 && p[0] == textStyle && p[1] == long.class
                    && p[2] == long.class && containsType(p, fontWeight)
                    && containsType(p, fontFamily);
        });
        putMethod(symbols, methods, NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, copy);
    }

    private static void bindNetflixButtonAttrsFields(Class<?> buttonAttrs,
                                                     Class<?> buttonOutline,
                                                     Class<?> buttonDrawable,
                                                     Map<String, String> symbols,
                                                     Map<String, Field> fields,
                                                     DexKitBridge bridge,
                                                     DexToStringInspector dexInspector) {
        Map<String, String> attrLabels = dexInspector != null
                ? dexInspector.inspectToStringLabelFields(buttonAttrs.getName())
                : Collections.emptyMap();

        // Corner radius: check cache -> outline.getOutline() DexKit field read -> toString("cornerRadius") -> unique int.
        Field radiusField = null;
        String cachedRadius = symbols.get("netflixButtonCornerRadiusField");
        if (cachedRadius != null) {
            radiusField = findNamedField(buttonAttrs, cachedRadius, int.class);
        }
        if (radiusField == null && bridge != null && buttonOutline != null) {
            try {
                ClassData outlineData = bridge.getClassData(buttonOutline.getName());
                if (outlineData != null) {
                    Set<String> intFieldsRead = new LinkedHashSet<>();
                    for (MethodData md : outlineData.getMethods()) {
                        if (!"void".equals(md.getReturnTypeName())
                                || !Arrays.asList("android.view.View", "android.graphics.Outline")
                                .equals(md.getParamTypeNames())) {
                            continue;
                        }
                        for (UsingFieldData ufd : md.getUsingFields()) {
                            FieldData fd = ufd.getField();
                            if (buttonAttrs.getName().equals(fd.getDeclaredClassName())
                                    && "int".equals(fd.getTypeName())) {
                                intFieldsRead.add(fd.getName());
                            }
                        }
                    }
                    if (intFieldsRead.size() == 1) {
                        radiusField = findNamedField(
                                buttonAttrs, intFieldsRead.iterator().next(), int.class);
                    }
                }
            } catch (Throwable ignored) {
                // Fall through to label map.
            }
        }
        if (radiusField == null) {
            for (String hint : new String[]{"cornerRadius", "radius"}) {
                String mapped = attrLabels.get(hint);
                if (mapped != null) {
                    radiusField = findNamedField(buttonAttrs, mapped, int.class);
                    if (radiusField != null) break;
                }
            }
        }
        if (radiusField == null) {
            radiusField = findUniqueField(buttonAttrs, int.class);
        }
        putField(symbols, fields, "netflixButtonCornerRadiusField", radiusField);

        // Borderless: check cache -> drawable.<init> DexKit field read -> toString("borderless"/"hasIcon") -> unique boolean.
        Field borderlessField = null;
        String cachedBorderless = symbols.get("netflixButtonBorderlessField");
        if (cachedBorderless != null) {
            borderlessField = findNamedField(buttonAttrs, cachedBorderless, boolean.class);
        }
        if (borderlessField == null) {
            for (String hint : new String[]{"borderless", "isBorderless", "borderlessRipple"}) {
                String mapped = attrLabels.get(hint);
                if (mapped != null) {
                    borderlessField = findNamedField(buttonAttrs, mapped, boolean.class);
                    if (borderlessField != null) break;
                }
            }
        }
        if (borderlessField == null && bridge != null && buttonDrawable != null) {
            try {
                ClassData drawableData = bridge.getClassData(buttonDrawable.getName());
                if (drawableData != null) {
                    Set<String> boolFieldsRead = new LinkedHashSet<>();
                    for (MethodData md : drawableData.getMethods()) {
                        if (!md.isConstructor()) continue;
                        for (UsingFieldData ufd : md.getUsingFields()) {
                            FieldData fd = ufd.getField();
                            if (buttonAttrs.getName().equals(fd.getDeclaredClassName())
                                    && "boolean".equals(fd.getTypeName())) {
                                boolFieldsRead.add(fd.getName());
                            }
                        }
                    }
                    if (boolFieldsRead.size() == 1) {
                        borderlessField = findNamedField(
                                buttonAttrs, boolFieldsRead.iterator().next(), boolean.class);
                    }
                }
            } catch (Throwable ignored) {
                // Fall through.
            }
        }
        if (borderlessField == null) {
            borderlessField = findUniqueField(buttonAttrs, boolean.class);
        }
        putField(symbols, fields, "netflixButtonBorderlessField", borderlessField);
    }

    // -------------------------------------------------------------------------
    // Snapshot state getter/setter resolution (supports R8 split names & hierarchy)
    // -------------------------------------------------------------------------

    static Method resolveSnapshotStateGetter(Class<?> stateClass, String preferredName) {
        if (stateClass == null) return null;
        if (preferredName != null && !preferredName.isEmpty()) {
            Method named = findHierarchyMethodByName(stateClass, preferredName,
                    m -> m.getReturnType() == Object.class && m.getParameterTypes().length == 0);
            if (named != null) return named;
        }
        List<Method> getters = collectHierarchySnapshotMethods(stateClass, true);
        if (getters.size() == 1) {
            return makeAccessible(getters.get(0));
        }
        if (getters.size() > 1) {
            List<Method> setters = collectHierarchySnapshotMethods(stateClass, false);
            Set<String> setterNames = new HashSet<>();
            for (Method s : setters) setterNames.add(s.getName());
            List<Method> paired = new ArrayList<>();
            for (Method g : getters) {
                if (setterNames.contains(g.getName())) paired.add(g);
            }
            if (paired.size() == 1) return makeAccessible(paired.get(0));
        }
        return null;
    }

    static Method resolveSnapshotStateSetter(Class<?> stateClass,
                                             String preferredName,
                                             Method getter) {
        return resolveSnapshotStateSetter(stateClass, preferredName, getter, null);
    }

    static Method resolveSnapshotStateSetter(Class<?> stateClass,
                                             String preferredName,
                                             Method getter,
                                             DexKitBridge bridge) {
        if (stateClass == null) return null;
        Predicate<Method> isSetterSig = m -> m.getReturnType() == void.class
                && m.getParameterTypes().length == 1
                && m.getParameterTypes()[0] == Object.class
                && !"equals".equals(m.getName());

        if (preferredName != null && !preferredName.isEmpty()) {
            Method explicit = findHierarchyMethodByName(stateClass, preferredName, isSetterSig);
            if (explicit != null) return explicit;
        }
        if (getter != null && !getter.getName().equals(preferredName)) {
            Method overloaded = findHierarchyMethodByName(stateClass, getter.getName(), isSetterSig);
            if (overloaded != null) return overloaded;
        }

        List<Method> setters = collectHierarchySnapshotMethods(stateClass, false);
        if (setters.size() == 1) {
            return makeAccessible(setters.get(0));
        }
        if (setters.size() > 1 && bridge != null) {
            // Tie-breaker matching update_netflix_mappings.py: synchronized (monitor-enter) setter.
            List<Method> synced = new ArrayList<>();
            for (Method m : setters) {
                try {
                    MethodData md = bridge.getMethodData(m);
                    if (md != null && md.getOpNames() != null
                            && md.getOpNames().contains("monitor-enter")) {
                        synced.add(m);
                    }
                } catch (Throwable ignored) {
                    // Ignore DexKit lookup error.
                }
            }
            if (synced.size() == 1) return makeAccessible(synced.get(0));
        }
        return null;
    }

    private static List<Method> collectHierarchySnapshotMethods(Class<?> root, boolean getter) {
        List<Method> declared = new ArrayList<>();
        collectSnapshotMethodsOnClass(root, getter, declared, new HashSet<>());
        if (!declared.isEmpty()) {
            return declared;
        }
        List<Method> inherited = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        Class<?> cur = root.getSuperclass();
        while (cur != null && cur != Object.class) {
            collectSnapshotMethodsOnClass(cur, getter, inherited, seenNames);
            if (!inherited.isEmpty()) return inherited;
            cur = cur.getSuperclass();
        }
        Set<Class<?>> visitedIfaces = new LinkedHashSet<>();
        collectInterfacesRecursive(root, visitedIfaces);
        for (Class<?> iface : visitedIfaces) {
            collectSnapshotMethodsOnClass(iface, getter, inherited, seenNames);
        }
        return inherited;
    }

    private static void collectSnapshotMethodsOnClass(Class<?> cls,
                                                      boolean getter,
                                                      List<Method> out,
                                                      Set<String> seenNames) {
        for (Method m : safeDeclaredMethods(cls)) {
            if (m.isBridge() || m.isSynthetic()) continue;
            int mods = m.getModifiers();
            if (!Modifier.isPublic(mods) || Modifier.isStatic(mods)) continue;
            String name = m.getName();
            if (getter) {
                if ("clone".equals(name) || "toString".equals(name) || "getClass".equals(name)) {
                    continue;
                }
                if (m.getReturnType() != Object.class || m.getParameterTypes().length != 0) {
                    continue;
                }
            } else {
                if ("equals".equals(name)) continue;
                Class<?>[] p = m.getParameterTypes();
                if (m.getReturnType() != void.class || p.length != 1 || p[0] != Object.class) {
                    continue;
                }
            }
            if (seenNames.add(name)) {
                out.add(m);
            }
        }
    }

    private static Method findHierarchyMethodByName(Class<?> root,
                                                    String name,
                                                    Predicate<Method> predicate) {
        Class<?> cur = root;
        while (cur != null && cur != Object.class) {
            Method hit = findUniqueDeclaredMethod(cur, m ->
                    name.equals(m.getName())
                            && Modifier.isPublic(m.getModifiers())
                            && !Modifier.isStatic(m.getModifiers())
                            && predicate.test(m));
            if (hit != null) return hit;
            cur = cur.getSuperclass();
        }
        Set<Class<?>> ifaces = new LinkedHashSet<>();
        collectInterfacesRecursive(root, ifaces);
        for (Class<?> iface : ifaces) {
            Method hit = findUniqueDeclaredMethod(iface, m ->
                    name.equals(m.getName())
                            && Modifier.isPublic(m.getModifiers())
                            && !Modifier.isStatic(m.getModifiers())
                            && predicate.test(m));
            if (hit != null) return hit;
        }
        return null;
    }

    private static void collectInterfacesRecursive(Class<?> type, Set<Class<?>> out) {
        if (type == null || type == Object.class) return;
        for (Class<?> iface : type.getInterfaces()) {
            if (out.add(iface)) {
                collectInterfacesRecursive(iface, out);
            }
        }
        collectInterfacesRecursive(type.getSuperclass(), out);
    }

    private static Method makeAccessible(Method method) {
        if (method == null) return null;
        try {
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Generic DexKit & Reflection helpers
    // -------------------------------------------------------------------------

    private static void putUniqueClassByMatcher(DexKitBridge bridge, ClassLoader classLoader,
                                                String symbol, Map<String, String> out,
                                                Map<String, Class<?>> resolvedClasses,
                                                ClassMatcher matcher) {
        try {
            var matches = bridge.findClass(FindClass.create().matcher(matcher));
            if (matches == null || matches.size() != 1) return;
            String name = matches.get(0).getName();
            Class<?> resolved = Class.forName(name, false, classLoader);
            out.put(symbol, name);
            resolvedClasses.put(symbol, resolved);
        } catch (Throwable ignored) {
            // Structural candidates must be unique and loadable through Netflix's class loader.
        }
    }

    private static void putUniqueClassByStrings(DexKitBridge bridge, ClassLoader classLoader,
                                                String symbol, Map<String, String> out,
                                                Map<String, Class<?>> resolvedClasses,
                                                String... anchors) {
        if (anchors == null || anchors.length == 0) return;
        try {
            var matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(anchors)));
            if (matches == null || matches.size() != 1) return;
            String name = matches.get(0).getName();
            Class<?> resolved = Class.forName(name, false, classLoader);
            out.put(symbol, name);
            resolvedClasses.put(symbol, resolved);
        } catch (Throwable ignored) {
            // Missing or ambiguous feature targets remain unavailable.
        }
    }

    private static void putKnownClass(ClassLoader classLoader, String name, String symbol,
                                      Map<String, String> out,
                                      Map<String, Class<?>> resolvedClasses) {
        try {
            Class<?> resolved = Class.forName(name, false, classLoader);
            out.put(symbol, resolved.getName());
            resolvedClasses.put(symbol, resolved);
        } catch (Throwable ignored) {
            // Public class may be absent from a Netflix release; do not infer a replacement.
        }
    }

    private static void putLoadedClass(String name, ClassLoader classLoader, String symbol,
                                       Map<String, String> out,
                                       Map<String, Class<?>> resolvedClasses) {
        Class<?> resolved = loadClassQuiet(name, classLoader);
        if (resolved != null) {
            out.put(symbol, resolved.getName());
            resolvedClasses.put(symbol, resolved);
        }
    }

    private static Class<?> loadClassQuiet(String name, ClassLoader classLoader) {
        if (name == null || name.isEmpty()) return null;
        try {
            return Class.forName(name, false, classLoader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodData uniqueMethod(DexKitBridge bridge, String anchor) {
        try {
            var matches = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings(anchor)));
            return matches != null && matches.size() == 1 ? matches.get(0) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void putUniqueClass(DexKitBridge bridge, ClassLoader classLoader,
                                       String anchor, String symbol, Map<String, String> out,
                                       Map<String, Class<?>> resolvedClasses) {
        try {
            var matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(anchor)));
            if (matches == null || matches.size() != 1) {
                return;
            }
            String name = matches.get(0).getName();
            Class<?> resolved = Class.forName(name, false, classLoader);
            out.put(symbol, name);
            resolvedClasses.put(symbol, resolved);
        } catch (Throwable ignored) {
            // A DEX candidate that cannot be loaded by Netflix's classloader is not a target.
        }
    }

    private static Method validateMethod(MethodData data, ClassLoader classLoader) {
        try {
            Method method = data.getMethodInstance(classLoader);
            Class<?>[] parameters = method.getParameterTypes();
            if (method.isBridge() || method.isSynthetic() || method.getReturnType() == void.class
                    || parameters.length != 6 || parameters[0] != long.class
                    || parameters[2] != String.class || parameters[3] != String.class
                    || parameters[5] != List.class || parameters[1].isPrimitive()
                    || findAdBreaksListField(parameters[1]) == null) {
                return null;
            }
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method resolveCachedVodMethod(Map<String, String> symbols,
                                                 ClassLoader classLoader) {
        String className = symbols.get(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS);
        String methodName = symbols.get(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD);
        if (className == null || methodName == null) return null;
        try {
            Class<?> owner = Class.forName(className, false, classLoader);
            return findUniqueIngestMethod(owner, methodName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findUniqueIngestMethod(Class<?> owner, String methodName) {
        Method match = null;
        for (Method method : safeDeclaredMethods(owner)) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!methodName.equals(method.getName()) || method.isBridge() || method.isSynthetic()
                    || method.getReturnType() == void.class || parameters.length != 6
                    || parameters[0] != long.class || parameters[2] != String.class
                    || parameters[3] != String.class || parameters[5] != List.class
                    || parameters[1].isPrimitive() || findAdBreaksListField(parameters[1]) == null) {
                continue;
            }
            if (match != null) return null;
            match = method;
        }
        return match;
    }

    private static Method findUniqueIngestMethodAnyName(Class<?> owner) {
        Method match = null;
        for (Method method : safeDeclaredMethods(owner)) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.isBridge() || method.isSynthetic()
                    || method.getReturnType() == void.class || parameters.length != 6
                    || parameters[0] != long.class || parameters[2] != String.class
                    || parameters[3] != String.class || parameters[5] != List.class
                    || parameters[1].isPrimitive() || findAdBreaksListField(parameters[1]) == null) {
                continue;
            }
            if (match != null) return null;
            match = method;
        }
        return match;
    }

    private static Field findAdBreaksListField(Class<?> owner) {
        Field named = findNamedFieldMatching(owner, "adBreaks",
                f -> List.class.isAssignableFrom(f.getType()));
        if (named != null) return named;
        return findUniqueListField(owner);
    }

    private static Field findUniqueListField(Class<?> owner) {
        Field match = null;
        for (Field field : safeDeclaredFields(owner)) {
            if (!List.class.isAssignableFrom(field.getType())) continue;
            if (match != null) return null;
            match = field;
        }
        if (match != null) {
            try {
                match.setAccessible(true);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return match;
    }

    private static Constructor<?> findUniqueConstructor(Class<?> owner,
                                                        Predicate<Class<?>[]> predicate) {
        if (owner == null || predicate == null) return null;
        Constructor<?> match = null;
        for (Constructor<?> constructor : safeDeclaredConstructors(owner)) {
            try {
                if (!predicate.test(constructor.getParameterTypes())) continue;
            } catch (Throwable ignored) {
                continue;
            }
            if (match != null) return null;
            match = constructor;
        }
        if (match != null) {
            try {
                match.setAccessible(true);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return match;
    }

    private static void putConstructor(Map<String, String> symbols,
                                       Map<String, Constructor<?>> targets,
                                       String key, Constructor<?> constructor) {
        if (constructor == null) return;
        symbols.put(key, constructor.getDeclaringClass().getName());
        targets.put(key, constructor);
    }

    private static Method resolveNamedOrUniqueMethod(Map<String, String> symbols,
                                                     String key,
                                                     Class<?> owner,
                                                     Predicate<Method> predicate) {
        if (owner == null) return null;
        String cachedName = symbols.get(key);
        if (cachedName != null && !cachedName.isEmpty()) {
            Method named = findUniqueDeclaredMethod(owner, m ->
                    cachedName.equals(m.getName()) && predicate.test(m));
            if (named != null) return named;
        }
        return findUniqueDeclaredMethod(owner, predicate);
    }

    private static Field resolveNamedOrUniqueField(Map<String, String> symbols,
                                                   String key,
                                                   Class<?> owner,
                                                   String hintName,
                                                   Predicate<Field> predicate) {
        if (owner == null) return null;
        String cachedName = symbols.get(key);
        if (cachedName != null && !cachedName.isEmpty()) {
            Field named = findNamedFieldMatching(owner, cachedName, predicate);
            if (named != null) return named;
        }
        if (hintName != null && !hintName.isEmpty()) {
            Field hinted = findNamedFieldMatching(owner, hintName, predicate);
            if (hinted != null) return hinted;
        }
        return findUniqueField(owner, predicate);
    }

    private static Field findNamedField(Class<?> owner, String name, Class<?> expectedType) {
        if (owner == null || name == null || name.isEmpty()) return null;
        try {
            Field f = owner.getDeclaredField(name);
            if (expectedType != null && f.getType() != expectedType) return null;
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findNamedFieldMatching(Class<?> owner, String name,
                                                Predicate<Field> predicate) {
        if (owner == null || name == null || name.isEmpty()) return null;
        try {
            Field f = owner.getDeclaredField(name);
            if (predicate != null && !predicate.test(f)) return null;
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findUniqueDeclaredMethod(Class<?> owner, Predicate<Method> predicate) {
        if (owner == null || predicate == null) return null;
        Method match = null;
        for (Method method : safeDeclaredMethods(owner)) {
            if (method.isBridge() || method.isSynthetic()) continue;
            try {
                if (!predicate.test(method)) continue;
            } catch (Throwable ignored) {
                continue;
            }
            if (match != null) return null;
            match = method;
        }
        if (match != null) {
            try {
                match.setAccessible(true);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return match;
    }

    private static Field findUniqueField(Class<?> owner, Class<?> type) {
        return findUniqueField(owner, field -> field.getType() == type);
    }

    private static Field findUniqueField(Class<?> owner, Predicate<Field> predicate) {
        if (owner == null || predicate == null) return null;
        Field match = null;
        for (Field field : safeDeclaredFields(owner)) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            try {
                if (!predicate.test(field)) continue;
            } catch (Throwable ignored) {
                continue;
            }
            if (match != null) return null;
            match = field;
        }
        if (match != null) {
            try {
                match.setAccessible(true);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return match;
    }

    private static Method[] safeDeclaredMethods(Class<?> owner) {
        if (owner == null) return new Method[0];
        try {
            return owner.getDeclaredMethods();
        } catch (Throwable ignored) {
            return new Method[0];
        }
    }

    private static Field[] safeDeclaredFields(Class<?> owner) {
        if (owner == null) return new Field[0];
        try {
            return owner.getDeclaredFields();
        } catch (Throwable ignored) {
            return new Field[0];
        }
    }

    private static Constructor<?>[] safeDeclaredConstructors(Class<?> owner) {
        if (owner == null) return new Constructor<?>[0];
        try {
            return owner.getDeclaredConstructors();
        } catch (Throwable ignored) {
            return new Constructor<?>[0];
        }
    }

    private static Method safeGetDeclaredMethod(Class<?> owner, String name, Class<?>... params) {
        if (owner == null || name == null || name.isEmpty()) return null;
        try {
            Method m = owner.getDeclaredMethod(name, params);
            if (m.isBridge() || m.isSynthetic()) return null;
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Type safeGenericType(Field field) {
        if (field == null) return null;
        try {
            return field.getGenericType();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Type safeGenericReturnType(Method method) {
        if (method == null) return null;
        try {
            return method.getGenericReturnType();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void runGuarded(Runnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // One optional target failing on ART (e.g. NoClassDefFoundError) must never abort discovery.
        }
    }

    private static Type safeGenericParamType(Method method, int index) {
        if (method == null || index < 0) return null;
        try {
            Type[] params = method.getGenericParameterTypes();
            return index < params.length ? params[index] : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean containsType(Class<?>[] types, Class<?> target) {
        if (target == null) return false;
        for (Class<?> type : types) if (type == target) return true;
        return false;
    }

    private static boolean isVoidSignature(Method method, Class<?>... params) {
        return method.getReturnType() == void.class
                && Arrays.equals(method.getParameterTypes(), params);
    }

    private static void putMethod(Map<String, String> symbols, Map<String, Method> targets,
                                  String key, Method method) {
        if (method == null) return;
        symbols.put(key, method.getName());
        targets.put(key, method);
    }

    private static void putField(Map<String, String> symbols, Map<String, Field> targets,
                                 String key, Field field) {
        if (field == null) return;
        symbols.put(key, field.getName());
        targets.put(key, field);
    }

    private static Constructor<?> findUniquePayloadConstructor(Class<?> eventClass) {
        if (eventClass == null) return null;
        Constructor<?> match = null;
        for (Constructor<?> constructor : safeDeclaredConstructors(eventClass)) {
            Class<?>[] p = constructor.getParameterTypes();
            if (p.length != 1 || p[0].isPrimitive() || p[0] == String.class) continue;
            if (findUniqueField(eventClass, f -> f.getType() == p[0]) == null) continue;
            if (match != null) return null;
            match = constructor;
        }
        if (match != null) {
            try {
                match.setAccessible(true);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return match;
    }

    private static Class<?> extractFirstTypeArg(Type genericType) {
        if (!(genericType instanceof ParameterizedType)) return null;
        Type[] args = ((ParameterizedType) genericType).getActualTypeArguments();
        if (args == null || args.length == 0) return null;
        Type arg = args[0];
        if (arg instanceof Class<?>) return (Class<?>) arg;
        if (arg instanceof WildcardType) {
            Type[] upper = ((WildcardType) arg).getUpperBounds();
            if (upper != null && upper.length > 0 && upper[0] instanceof Class<?>) {
                return (Class<?>) upper[0];
            }
        }
        if (arg instanceof ParameterizedType && ((ParameterizedType) arg).getRawType() instanceof Class<?>) {
            return (Class<?>) ((ParameterizedType) arg).getRawType();
        }
        return null;
    }

    private static Method findUniqueListChildrenMethod(Class<?> iface, Class<?> deppElemClass) {
        Method match = null;
        for (Method m : safeDeclaredMethods(iface)) {
            if (m.isBridge() || m.isSynthetic()) continue;
            if (!List.class.isAssignableFrom(m.getReturnType()) || m.getParameterTypes().length != 0) {
                continue;
            }
            Class<?> elemArg = extractFirstTypeArg(safeGenericReturnType(m));
            if (elemArg != null && (elemArg == deppElemClass || deppElemClass.isAssignableFrom(elemArg))) {
                if (match != null) return null;
                match = m;
            }
        }
        return match;
    }

    private static boolean hasAbstractStringMethod(Class<?> cls) {
        for (Method m : safeDeclaredMethods(cls)) {
            if (Modifier.isAbstract(m.getModifiers())
                    && m.getReturnType() == String.class
                    && m.getParameterTypes().length == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAbstractInnerDataMethod(Class<?> cls) {
        for (Method m : safeDeclaredMethods(cls)) {
            if (Modifier.isAbstract(m.getModifiers())
                    && m.getParameterTypes().length == 0
                    && m.getReturnType().getName().contains("$")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasBrokerLeadingCtor(ClassData cd, String brokerName) {
        for (MethodData md : cd.getMethods()) {
            if (!md.isConstructor()) continue;
            List<String> p = md.getParamTypeNames();
            if (p != null && !p.isEmpty() && brokerName.equals(p.get(0))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesCallbackCtor(ClassData cd, String brokerName) {
        for (MethodData md : cd.getMethods()) {
            if (!md.isConstructor()) continue;
            List<String> p = md.getParamTypeNames();
            if (p != null && (p.size() == 3 || (p.size() == 4 && "byte".equals(p.get(3))))
                    && brokerName.equals(p.get(0))
                    && "long".equals(p.get(1))
                    && "java.util.List".equals(p.get(2))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesSegmentObjCtor(ClassData cd, String brokerName) {
        for (MethodData md : cd.getMethods()) {
            if (!md.isConstructor()) continue;
            List<String> p = md.getParamTypeNames();
            if (p != null && (p.size() == 2 || (p.size() == 3 && "byte".equals(p.get(2))))
                    && brokerName.equals(p.get(0))
                    && "java.lang.Object".equals(p.get(1))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesSegmentSingleRefCtor(ClassData cd, String brokerName) {
        for (MethodData md : cd.getMethods()) {
            if (!md.isConstructor()) continue;
            List<String> p = md.getParamTypeNames();
            if (p != null && (p.size() == 2 || (p.size() == 3 && "byte".equals(p.get(2))))
                    && brokerName.equals(p.get(0))
                    && !isPrimitiveName(p.get(1))
                    && !"java.util.List".equals(p.get(1))) {
                return true;
            }
        }
        return false;
    }

    private static List<ClassData> filterByNames(List<ClassData> items, Set<String> names) {
        List<ClassData> out = new ArrayList<>();
        for (ClassData cd : items) {
            if (names.contains(cd.getName())) out.add(cd);
        }
        return out;
    }

    private static List<ClassData> narrowClassData(List<ClassData> candidates,
                                                   Predicate<ClassData> predicate) {
        if (candidates.size() <= 1) return candidates;
        List<ClassData> filtered = new ArrayList<>();
        for (ClassData cd : candidates) {
            try {
                if (predicate.test(cd)) filtered.add(cd);
            } catch (Throwable ignored) {
                // Skip failing candidate.
            }
        }
        return filtered.isEmpty() ? candidates : filtered;
    }

    private static boolean hasMethodNamed(ClassData cd, String methodName) {
        for (MethodData md : cd.getMethods()) {
            if (methodName.equals(md.getName())) return true;
        }
        return false;
    }

    private static boolean classInvokesMethod(ClassData cd, String ownerClassOrNull, String methodName) {
        for (MethodData md : cd.getMethods()) {
            for (MethodData inv : md.getInvokes()) {
                if (!methodName.equals(inv.getName())) continue;
                if (ownerClassOrNull == null || ownerClassOrNull.equals(inv.getDeclaredClassName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean classWritesAllRectEdges(ClassData cd) {
        boolean left = false, right = false, top = false, bottom = false;
        for (MethodData md : cd.getMethods()) {
            for (UsingFieldData ufd : md.getUsingFields()) {
                FieldData fd = ufd.getField();
                if (!"android.graphics.Rect".equals(fd.getDeclaredClassName())) continue;
                String n = fd.getName();
                if ("left".equals(n)) left = true;
                else if ("right".equals(n)) right = true;
                else if ("top".equals(n)) top = true;
                else if ("bottom".equals(n)) bottom = true;
            }
        }
        return left && right && top && bottom;
    }

    private static boolean classHasIntAndMultipleBooleans(ClassData cd) {
        int ints = 0;
        int bools = 0;
        for (FieldData fd : cd.getFields()) {
            if (Modifier.isStatic(fd.getModifiers())) continue;
            if ("int".equals(fd.getTypeName())) ints++;
            else if ("boolean".equals(fd.getTypeName())) bools++;
        }
        return ints >= 1 && bools >= 2;
    }

    private static boolean classUsesString(ClassData cd, String needle) {
        for (MethodData md : cd.getMethods()) {
            if (methodUsesString(md, needle)) return true;
        }
        return false;
    }

    private static boolean methodUsesString(MethodData md, String needle) {
        List<String> strings = md.getUsingStrings();
        return strings != null && strings.contains(needle);
    }

    private static boolean classUsesTypeOrString(ClassData cd, String needle) {
        for (FieldData fd : cd.getFields()) {
            if (fd.getTypeName().contains(needle) || fd.getName().contains(needle)) return true;
        }
        for (MethodData md : cd.getMethods()) {
            if (md.getReturnTypeName().contains(needle)) return true;
            for (String p : md.getParamTypeNames()) {
                if (p.contains(needle)) return true;
            }
            for (UsingFieldData ufd : md.getUsingFields()) {
                FieldData fd = ufd.getField();
                if (fd.getDeclaredClassName().contains(needle)
                        || fd.getTypeName().contains(needle)
                        || fd.getName().contains(needle)) {
                    return true;
                }
            }
            for (MethodData inv : md.getInvokes()) {
                if (inv.getDeclaredClassName().contains(needle)
                        || inv.getReturnTypeName().contains(needle)) {
                    return true;
                }
            }
            List<String> strings = md.getUsingStrings();
            if (strings != null) {
                for (String s : strings) {
                    if (s.contains(needle)) return true;
                }
            }
        }
        return false;
    }

    private static Set<String> collectConstructedClasses(ClassData cd) {
        Set<String> out = new HashSet<>();
        for (MethodData md : cd.getMethods()) {
            for (MethodData inv : md.getInvokes()) {
                if (inv.isConstructor()) out.add(inv.getDeclaredClassName());
            }
        }
        return out;
    }

    private static Set<String> collectReferencedTypes(ClassData cd) {
        Set<String> out = new HashSet<>();
        for (FieldData fd : cd.getFields()) {
            out.add(fd.getTypeName());
        }
        for (MethodData md : cd.getMethods()) {
            out.add(md.getReturnTypeName());
            out.addAll(md.getParamTypeNames());
            for (UsingFieldData ufd : md.getUsingFields()) {
                out.add(ufd.getField().getDeclaredClassName());
                out.add(ufd.getField().getTypeName());
            }
            for (MethodData inv : md.getInvokes()) {
                out.add(inv.getDeclaredClassName());
                out.add(inv.getReturnTypeName());
            }
        }
        return out;
    }

    private static Set<String> collectInvokedMethodNamesOnClass(ClassData cd, String targetClass) {
        Set<String> out = new HashSet<>();
        for (MethodData md : cd.getMethods()) {
            for (MethodData inv : md.getInvokes()) {
                if (targetClass.equals(inv.getDeclaredClassName())) {
                    out.add(inv.getName());
                }
            }
        }
        return out;
    }

    private static Set<String> collectAllStrings(ClassData cd) {
        Set<String> out = new HashSet<>();
        for (MethodData md : cd.getMethods()) {
            List<String> us = md.getUsingStrings();
            if (us != null) out.addAll(us);
        }
        return out;
    }

    private static Set<String> collectReferencedTokens(ClassData cd) {
        Set<String> out = new HashSet<>();
        for (MethodData md : cd.getMethods()) {
            for (UsingFieldData ufd : md.getUsingFields()) {
                FieldData fd = ufd.getField();
                out.add(fd.getName());
                out.add(fd.getDeclaredClassName());
            }
            for (MethodData inv : md.getInvokes()) {
                out.add(inv.getName());
                out.add(inv.getDeclaredClassName());
            }
        }
        return out;
    }

    private static Set<String> collectReferencedResourceStrings(ClassData cd,
                                                              ApkResourceIndex resourceIndex) {
        Set<String> out = new HashSet<>();
        for (MethodData md : cd.getMethods()) {
            List<UsingNumberData> nums = md.getUsingNumbers();
            if (nums == null) continue;
            for (UsingNumberData num : nums) {
                String s = resourceIndex.getStringValue(num.intValue());
                if (s != null && !s.isEmpty()) {
                    out.add(s.trim().toLowerCase(Locale.US));
                }
            }
        }
        return out;
    }

    private static boolean containsAny(Set<String> haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static boolean isPrimitiveName(String typeName) {
        return "boolean".equals(typeName) || "byte".equals(typeName) || "char".equals(typeName)
                || "short".equals(typeName) || "int".equals(typeName) || "long".equals(typeName)
                || "float".equals(typeName) || "double".equals(typeName);
    }

    private static boolean isJdkOrAndroidClass(String name) {
        return name == null || name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("android.") || name.startsWith("androidx.")
                || name.startsWith("kotlin.") || name.startsWith("kotlinx.")
                || name.startsWith("dalvik.");
    }

    // -------------------------------------------------------------------------
    // Fast DEX fingerprinting (classes4.dex SHA-256, fallback classes.dex)
    // -------------------------------------------------------------------------

    static String computeDexFingerprint(String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) return null;
        File file = new File(apkPath);
        if (!file.isFile()) return null;
        try (ZipFile zipFile = new ZipFile(file)) {
            ZipEntry entry = zipFile.getEntry("classes4.dex");
            if (entry == null) {
                entry = zipFile.getEntry("classes.dex");
            }
            if (entry == null) {
                return null;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = zipFile.getInputStream(entry)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            StringBuilder out = new StringBuilder(64);
            for (byte value : digest.digest()) {
                out.append(String.format(Locale.US, "%02x", value & 0xff));
            }
            return out.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Profile adapter & Pure-Java Cache JSON (version 2: symbols + playerRootViewId + colors)
    // -------------------------------------------------------------------------

    private static NetflixMappingProfile createProfile(Map<String, String> symbols,
                                                       String classes4Sha256,
                                                       int playerRootViewId,
                                                       Map<Integer, String> colorRoles) {
        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "runtime-discovered",
                1L,
                classes4Sha256,
                symbols,
                playerRootViewId,
                colorRoles == null ? Collections.emptyMap() : colorRoles,
                false
        );
    }

    static String toCacheJson(Map<String, String> symbols,
                              int playerRootViewId,
                              Map<Integer, String> resourceColorRoles) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\"cacheVersion\":").append(CACHE_VERSION);
        sb.append(",\"playerRootViewId\":");
        appendJsonString(sb, NetflixMappingProfile.formatHexId(playerRootViewId));
        sb.append(",\"symbols\":{");
        boolean first = true;
        if (symbols != null) {
            for (Map.Entry<String, String> entry : symbols.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                    continue;
                }
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, entry.getKey());
                sb.append(':');
                appendJsonString(sb, entry.getValue());
            }
        }
        sb.append("},\"colors\":{");
        first = true;
        if (resourceColorRoles != null) {
            for (Map.Entry<Integer, String> entry : resourceColorRoles.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                    continue;
                }
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, NetflixMappingProfile.formatHexId(entry.getKey()));
                sb.append(':');
                appendJsonString(sb, entry.getValue());
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    static CachePayload parseCache(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            Object parsed = new SimpleJsonParser(json).parse();
            if (!(parsed instanceof Map)) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object verObj = root.get("cacheVersion");
            if (!(verObj instanceof Number)) return null;
            int version = ((Number) verObj).intValue();
            if (version != CACHE_VERSION) return null;

            int playerRootId = parseHexOrInt(root.get("playerRootViewId"));

            Map<String, String> symbols = new LinkedHashMap<>();
            Object symObj = root.get("symbols");
            if (symObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> rawSym = (Map<String, Object>) symObj;
                for (Map.Entry<String, Object> e : rawSym.entrySet()) {
                    if (e.getValue() instanceof String && !((String) e.getValue()).isEmpty()) {
                        symbols.put(e.getKey(), (String) e.getValue());
                    }
                }
            }
            if (symbols.isEmpty()) return null;

            Map<Integer, String> colors = new LinkedHashMap<>();
            Object colObj = root.get("colors");
            if (colObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> rawCol = (Map<String, Object>) colObj;
                for (Map.Entry<String, Object> e : rawCol.entrySet()) {
                    int id = parseHexOrInt(e.getKey());
                    if (id != 0 && e.getValue() instanceof String
                            && NetflixMappingProfile.VALID_COLOR_ROLES.contains(e.getValue())) {
                        colors.put(id, (String) e.getValue());
                    }
                }
            }
            return new CachePayload(version, symbols, playerRootId, colors);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int parseHexOrInt(Object value) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String) {
            String s = ((String) value).trim();
            if (s.isEmpty()) return 0;
            try {
                if (s.startsWith("0x") || s.startsWith("0X")) {
                    return Integer.parseUnsignedInt(s.substring(2), 16);
                }
                return (int) Long.parseLong(s, 10);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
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

    private static Map<String, Class<?>> resolveCachedClasses(Map<String, String> symbols,
                                                              ClassLoader classLoader) {
        Map<String, Class<?>> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : symbols.entrySet()) {
            if (!entry.getKey().endsWith("Class")
                    && !entry.getKey().endsWith("Interface")) {
                continue;
            }
            try {
                resolved.put(entry.getKey(),
                        Class.forName(entry.getValue(), false, classLoader));
            } catch (Throwable ignored) {
                return null;
            }
        }
        return resolved;
    }

    private static Map<Integer, String> buildPaletteRoleMap() {
        Map<Integer, String> m = new HashMap<>();
        // Brand / accent primary
        m.put(0xFFE50914, NetflixMappingProfile.ROLE_ACCENT);
        m.put(0xFFE52115, NetflixMappingProfile.ROLE_ACCENT);
        m.put(0xFFF6121D, NetflixMappingProfile.ROLE_ACCENT);
        m.put(0xFFD0021B, NetflixMappingProfile.ROLE_ACCENT);
        // Brand / accent pressed
        m.put(0xFFB20710, NetflixMappingProfile.ROLE_ACCENT_PRESSED);
        m.put(0xFFC11119, NetflixMappingProfile.ROLE_ACCENT_PRESSED);
        // Pure black canvas
        m.put(0xFF000000, NetflixMappingProfile.ROLE_BACKGROUND_BLACK);
        // Navigation bar
        m.put(0xFF121212, NetflixMappingProfile.ROLE_NAV_BAR);
        // Low surfaces
        m.put(0xFF0F0F0F, NetflixMappingProfile.ROLE_SURFACE_LOW);
        m.put(0xFF161616, NetflixMappingProfile.ROLE_SURFACE_LOW);
        m.put(0xFF1A1A1A, NetflixMappingProfile.ROLE_SURFACE_LOW);
        // Mid surfaces
        m.put(0xFF1F1F1F, NetflixMappingProfile.ROLE_SURFACE);
        m.put(0xFF212121, NetflixMappingProfile.ROLE_SURFACE);
        m.put(0xFF221F1F, NetflixMappingProfile.ROLE_SURFACE);
        m.put(0xFF232323, NetflixMappingProfile.ROLE_SURFACE);
        m.put(0xFF252525, NetflixMappingProfile.ROLE_SURFACE);
        m.put(0xFF262626, NetflixMappingProfile.ROLE_SURFACE);
        // High surfaces
        m.put(0xFF2B2B2B, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF2D2D2D, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF303030, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF323232, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF333333, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF414141, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF424242, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF444444, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF4D4D4D, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        m.put(0xFF4F4F4F, NetflixMappingProfile.ROLE_SURFACE_HIGH);
        // Primary text / icons
        m.put(0xFFFFFFFF, NetflixMappingProfile.ROLE_TEXT_PRIMARY);
        m.put(0xFFF5F5F1, NetflixMappingProfile.ROLE_TEXT_PRIMARY);
        m.put(0xFFEAEAEA, NetflixMappingProfile.ROLE_TEXT_PRIMARY);
        m.put(0xFFE6E6E6, NetflixMappingProfile.ROLE_TEXT_PRIMARY);
        m.put(0xFFE5E5E5, NetflixMappingProfile.ROLE_TEXT_PRIMARY);
        // Secondary / muted text / icons
        m.put(0xB2FFFFFF, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xB3FFFFFF, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFFCCCCCC, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFFC3C3C3, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFFB3B3B3, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFF999999, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFF8C8C8C, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFF8B8B8B, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFF7F7F7F, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFF737373, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        m.put(0xFF666666, NetflixMappingProfile.ROLE_TEXT_SECONDARY);
        return Collections.unmodifiableMap(m);
    }

    // -------------------------------------------------------------------------
    // Pure-Java resources.arsc + Binary AXML parser (no Android Context required)
    // -------------------------------------------------------------------------

    static Map<Integer, String> resolveColorRolesFromApk(String apkPath) {
        ApkResourceIndex index = ApkResourceIndex.load(apkPath);
        return index == null ? Collections.emptyMap() : index.resolveColorRoles();
    }

    static int resolveRootViewIdFromAxml(byte[] axmlBytes) {
        return ApkResourceIndex.parseRootViewIdFromAxml(axmlBytes);
    }

    static final class ApkResourceIndex {
        private static final int RES_STRING_POOL_TYPE = 0x0001;
        private static final int RES_TABLE_TYPE = 0x0002;
        private static final int RES_XML_TYPE = 0x0003;
        private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;
        private static final int RES_XML_RESOURCE_MAP_TYPE = 0x0180;
        private static final int RES_TABLE_PACKAGE_TYPE = 0x0200;
        private static final int RES_TABLE_TYPE_TYPE = 0x0201;

        private static final int TYPE_REFERENCE = 0x01;
        private static final int TYPE_STRING = 0x03;
        private static final int TYPE_INT_COLOR_ARGB8 = 0x1c;
        private static final int TYPE_INT_COLOR_RGB8 = 0x1d;
        private static final int TYPE_INT_COLOR_ARGB4 = 0x1e;
        private static final int TYPE_INT_COLOR_RGB4 = 0x1f;
        private static final int ANDROID_ATTR_ID = 0x010100d0;

        private final String apkPath;
        private final int layoutTypeId;
        private final Map<Integer, ResVal> dayColors = new TreeMap<>();
        private final Map<Integer, ResVal> nightColors = new TreeMap<>();
        private final Set<Integer> primaryAccentIds = new HashSet<>();
        private final Map<Integer, String> layoutPaths = new HashMap<>();
        private final Map<Integer, String> stringValues = new HashMap<>();

        private static final class ResVal {
            final int dataType;
            final int data;

            ResVal(int dataType, int data) {
                this.dataType = dataType;
                this.data = data;
            }
        }

        private ApkResourceIndex(String apkPath, int layoutTypeId) {
            this.apkPath = apkPath;
            this.layoutTypeId = layoutTypeId;
        }

        static ApkResourceIndex load(String apkPath) {
            if (apkPath == null || apkPath.isEmpty()) return null;
            File file = new File(apkPath);
            if (!file.isFile()) return null;
            try (ZipFile zf = new ZipFile(file)) {
                ZipEntry entry = zf.getEntry("resources.arsc");
                if (entry == null) return null;
                byte[] bytes = readEntryBytes(zf, entry);
                return parseArsc(apkPath, bytes);
            } catch (Throwable ignored) {
                return null;
            }
        }

        static ApkResourceIndex parseArsc(String apkPath, byte[] data) {
            if (data == null || data.length < 12) return null;
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int tableType = u16(buf, 0);
            int tableHeaderSize = u16(buf, 2);
            int tableSize = buf.getInt(4);
            if (tableType != RES_TABLE_TYPE || tableSize > data.length) return null;

            String[] globalStrings = null;
            int pkgStart = -1;
            int pkgHeaderSize = 0;
            int pkgSize = 0;
            int pkgId = 0x7f;

            int pos = tableHeaderSize;
            while (pos + 8 <= tableSize) {
                int chunkType = u16(buf, pos);
                int chunkHeader = u16(buf, pos + 2);
                int chunkSize = buf.getInt(pos + 4);
                if (chunkSize < 8 || pos + chunkSize > tableSize) break;
                if (chunkType == RES_STRING_POOL_TYPE && globalStrings == null) {
                    globalStrings = readStringPool(data, buf, pos, chunkSize);
                } else if (chunkType == RES_TABLE_PACKAGE_TYPE) {
                    int id = buf.getInt(pos + 8);
                    if (id == 0x7f) {
                        pkgStart = pos;
                        pkgHeaderSize = chunkHeader;
                        pkgSize = chunkSize;
                        pkgId = id;
                        break;
                    }
                }
                pos += chunkSize;
            }
            if (pkgStart < 0 || globalStrings == null) return null;

            int typeStringsOff = buf.getInt(pkgStart + 268);
            int keyStringsOff = buf.getInt(pkgStart + 276);
            String[] typeStrings = typeStringsOff > 0
                    ? readStringPool(data, buf, pkgStart + typeStringsOff,
                            buf.getInt(pkgStart + typeStringsOff + 4))
                    : new String[0];
            String[] keyStrings = keyStringsOff > 0
                    ? readStringPool(data, buf, pkgStart + keyStringsOff,
                            buf.getInt(pkgStart + keyStringsOff + 4))
                    : new String[0];

            int colorTypeId = findTypeId(typeStrings, "color");
            int layoutTypeId = findTypeId(typeStrings, "layout");
            int stringTypeId = findTypeId(typeStrings, "string");
            int styleTypeId = findTypeId(typeStrings, "style");
            int attrTypeId = findTypeId(typeStrings, "attr");

            Set<Integer> accentAttrIds = new HashSet<>();
            ApkResourceIndex index = new ApkResourceIndex(apkPath, layoutTypeId);

            // First pass: find colorAccent / nb_buttonColor attr IDs if present.
            int pkgEnd = pkgStart + pkgSize;
            int cpos = pkgStart + pkgHeaderSize;
            while (cpos + 8 <= pkgEnd) {
                int ctype = u16(buf, cpos);
                int cheader = u16(buf, cpos + 2);
                int csize = buf.getInt(cpos + 4);
                if (csize < 8 || cpos + csize > pkgEnd) break;
                if (ctype == RES_TABLE_TYPE_TYPE && csize >= 24) {
                    int tid = u8(buf, cpos + 8);
                    if (tid == attrTypeId) {
                        scanAttrNames(buf, cpos, cheader, csize, pkgId, tid,
                                keyStrings, accentAttrIds);
                    }
                }
                cpos += csize;
            }

            // Second pass: read color, layout, string, and style entries.
            cpos = pkgStart + pkgHeaderSize;
            while (cpos + 8 <= pkgEnd) {
                int ctype = u16(buf, cpos);
                int cheader = u16(buf, cpos + 2);
                int csize = buf.getInt(cpos + 4);
                if (csize < 8 || cpos + csize > pkgEnd) break;
                if (ctype == RES_TABLE_TYPE_TYPE && csize >= 24) {
                    int tid = u8(buf, cpos + 8);
                    int cfgKind = classifyConfig(buf, cpos + 20, cheader - 20);
                    if (tid == colorTypeId && (cfgKind == 0 || cfgKind == 1)) {
                        readSimpleEntries(buf, cpos, cheader, csize, pkgId, tid,
                                (resId, keyIdx, dataType, valData) -> {
                                    if (cfgKind == 1) {
                                        index.nightColors.put(resId, new ResVal(dataType, valData));
                                    } else {
                                        index.dayColors.put(resId, new ResVal(dataType, valData));
                                    }
                                });
                    } else if (tid == layoutTypeId && cfgKind != 2) {
                        final String[] gs = globalStrings;
                        readSimpleEntries(buf, cpos, cheader, csize, pkgId, tid,
                                (resId, keyIdx, dataType, valData) -> {
                                    if (dataType == TYPE_STRING && valData >= 0 && valData < gs.length) {
                                        if (cfgKind == 0 || !index.layoutPaths.containsKey(resId)) {
                                            index.layoutPaths.put(resId, gs[valData]);
                                        }
                                    }
                                });
                    } else if (tid == stringTypeId && cfgKind == 0) {
                        final String[] gs = globalStrings;
                        readSimpleEntries(buf, cpos, cheader, csize, pkgId, tid,
                                (resId, keyIdx, dataType, valData) -> {
                                    if (dataType == TYPE_STRING && valData >= 0 && valData < gs.length) {
                                        index.stringValues.put(resId, gs[valData]);
                                    }
                                });
                    } else if (tid == styleTypeId && cfgKind == 0 && !accentAttrIds.isEmpty()) {
                        scanStyleAccentRefs(buf, cpos, cheader, csize,
                                accentAttrIds, index.primaryAccentIds);
                    }
                }
                cpos += csize;
            }
            return index;
        }

        private interface EntryConsumer {
            void accept(int resId, int keyIdx, int dataType, int data);
        }

        private static void scanAttrNames(ByteBuffer buf, int cpos, int cheader, int csize,
                                          int pkgId, int tid, String[] keyStrings,
                                          Set<Integer> accentAttrIds) {
            iterateTypeEntries(buf, cpos, cheader, csize, (entryId, entryPos) -> {
                int sizeOrKey = u16(buf, entryPos);
                int entryFlags = u16(buf, entryPos + 2);
                int keyIdx = (entryFlags & 0x0008) != 0 ? sizeOrKey : buf.getInt(entryPos + 4);
                if (keyIdx >= 0 && keyIdx < keyStrings.length) {
                    String name = keyStrings[keyIdx];
                    if ("colorAccent".equals(name) || "nb_buttonColor".equals(name)) {
                        accentAttrIds.add((pkgId << 24) | (tid << 16) | entryId);
                    }
                }
            });
        }

        private static void scanStyleAccentRefs(ByteBuffer buf, int cpos, int cheader, int csize,
                                                Set<Integer> accentAttrIds,
                                                Set<Integer> primaryAccentIds) {
            int cend = cpos + csize;
            iterateTypeEntries(buf, cpos, cheader, csize, (entryId, entryPos) -> {
                int entrySize = u16(buf, entryPos);
                int entryFlags = u16(buf, entryPos + 2);
                if ((entryFlags & 0x0001) == 0 || (entryFlags & 0x0008) != 0) return;
                if (entryPos + 16 > cend) return;
                int count = buf.getInt(entryPos + 12);
                int mapPos = entryPos + entrySize;
                for (int i = 0; i < count && mapPos + 12 <= cend; i++, mapPos += 12) {
                    int attrId = buf.getInt(mapPos);
                    if (accentAttrIds.contains(attrId)) {
                        int dataType = u8(buf, mapPos + 7);
                        int valData = buf.getInt(mapPos + 8);
                        if (dataType == TYPE_REFERENCE && (valData & 0xFF000000) == 0x7F000000) {
                            primaryAccentIds.add(valData);
                        }
                    }
                }
            });
        }

        private static void readSimpleEntries(ByteBuffer buf, int cpos, int cheader, int csize,
                                              int pkgId, int tid, EntryConsumer consumer) {
            int cend = cpos + csize;
            iterateTypeEntries(buf, cpos, cheader, csize, (entryId, entryPos) -> {
                if (entryPos + 8 > cend) return;
                int sizeOrKey = u16(buf, entryPos);
                int entryFlags = u16(buf, entryPos + 2);
                int resId = (pkgId << 24) | (tid << 16) | entryId;
                if ((entryFlags & 0x0008) != 0) {
                    // FLAG_COMPACT: 8-byte entry (uint16 key, uint16 flags|type<<8, uint32 data).
                    int dataType = (entryFlags >>> 8) & 0xFF;
                    int valData = buf.getInt(entryPos + 4);
                    consumer.accept(resId, sizeOrKey, dataType, valData);
                } else if ((entryFlags & 0x0001) == 0) {
                    int keyIdx = buf.getInt(entryPos + 4);
                    int valPos = entryPos + sizeOrKey;
                    if (valPos + 8 <= cend) {
                        int dataType = u8(buf, valPos + 3);
                        int valData = buf.getInt(valPos + 4);
                        consumer.accept(resId, keyIdx, dataType, valData);
                    }
                }
            });
        }

        private interface RawEntryVisitor {
            void visit(int entryId, int entryPos);
        }

        private static void iterateTypeEntries(ByteBuffer buf, int cpos, int cheader, int csize,
                                               RawEntryVisitor visitor) {
            int flags = u8(buf, cpos + 9);
            int entryCount = buf.getInt(cpos + 12);
            int entriesStart = buf.getInt(cpos + 16);
            int offsetsBase = cpos + cheader;
            int dataBase = cpos + entriesStart;
            int cend = cpos + csize;
            if (entryCount <= 0 || dataBase > cend) return;

            boolean sparse = (flags & 0x01) != 0;
            boolean offset16 = (flags & 0x02) != 0;
            for (int i = 0; i < entryCount; i++) {
                int entryId;
                int relOff;
                if (sparse) {
                    int p = offsetsBase + i * 4;
                    if (p + 4 > dataBase) break;
                    entryId = u16(buf, p);
                    int offDiv4 = u16(buf, p + 2);
                    if (offDiv4 == 0xFFFF) continue;
                    relOff = offDiv4 * 4;
                } else if (offset16) {
                    int p = offsetsBase + i * 2;
                    if (p + 2 > dataBase) break;
                    int offDiv4 = u16(buf, p);
                    if (offDiv4 == 0xFFFF) continue;
                    entryId = i;
                    relOff = offDiv4 * 4;
                } else {
                    int p = offsetsBase + i * 4;
                    if (p + 4 > dataBase) break;
                    relOff = buf.getInt(p);
                    if (relOff == -1) continue;
                    entryId = i;
                }
                int entryPos = dataBase + relOff;
                if (entryPos >= dataBase && entryPos + 8 <= cend) {
                    visitor.visit(entryId, entryPos);
                }
            }
        }

        /**
         * Classifies a ResTable_config:
         * 0 = default config (all zero fields),
         * 1 = night-only config (uiMode == 0x20, all other fields zero),
         * 2 = other specialized config (locale/dpi/sw-dp/etc.).
         */
        private static int classifyConfig(ByteBuffer buf, int cfgStart, int maxLen) {
            if (maxLen < 4) return 2;
            int cfgSize = Math.min(buf.getInt(cfgStart), maxLen);
            if (cfgSize < 4) return 2;
            boolean isNightOnly = false;
            for (int i = 4; i < cfgSize; i++) {
                int b = u8(buf, cfgStart + i);
                if (b == 0) continue;
                if (i == 29 && b == 0x20) {
                    isNightOnly = true;
                } else {
                    return 2;
                }
            }
            return isNightOnly ? 1 : 0;
        }

        private static int findTypeId(String[] typeStrings, String target) {
            for (int i = 0; i < typeStrings.length; i++) {
                if (target.equals(typeStrings[i])) return i + 1;
            }
            return -1;
        }

        Map<Integer, String> resolveColorRoles() {
            Map<Integer, ResVal> merged = new TreeMap<>(dayColors);
            merged.putAll(nightColors);

            // Detect paired secondary #e50914 right after #f6121d in default colors (pressed red).
            Set<Integer> pairedPressedRedIds = new HashSet<>();
            Integer prevArgb = null;
            for (Map.Entry<Integer, ResVal> entry : dayColors.entrySet()) {
                Integer curArgb = directColorArgb(entry.getValue());
                if (prevArgb != null && prevArgb == 0xFFF6121D
                        && curArgb != null && curArgb == 0xFFE50914
                        && !primaryAccentIds.contains(entry.getKey())) {
                    pairedPressedRedIds.add(entry.getKey());
                }
                prevArgb = curArgb;
            }

            Map<Integer, String> roles = new LinkedHashMap<>();
            for (Map.Entry<Integer, ResVal> entry : merged.entrySet()) {
                int id = entry.getKey();
                Integer argb = resolveColorArgb(id, merged, 0);
                if (argb == null) continue;
                String role = PALETTE_ARGB_TO_ROLE.get(argb);
                if (role == null) continue;
                if (pairedPressedRedIds.contains(id) && directColorArgb(entry.getValue()) != null) {
                    role = NetflixMappingProfile.ROLE_ACCENT_PRESSED;
                }
                roles.put(id, role);
            }
            return roles;
        }

        private static Integer resolveColorArgb(int id, Map<Integer, ResVal> merged, int depth) {
            if (depth > 16) return null;
            ResVal v = merged.get(id);
            if (v == null) return null;
            Integer direct = directColorArgb(v);
            if (direct != null) return direct;
            if (v.dataType == TYPE_REFERENCE && v.data != id) {
                return resolveColorArgb(v.data, merged, depth + 1);
            }
            return null;
        }

        private static Integer directColorArgb(ResVal v) {
            if (v == null) return null;
            switch (v.dataType) {
                case TYPE_INT_COLOR_ARGB8:
                    return v.data;
                case TYPE_INT_COLOR_RGB8:
                    return 0xFF000000 | (v.data & 0x00FFFFFF);
                case TYPE_INT_COLOR_ARGB4: {
                    int a = ((v.data >>> 12) & 0xF) * 17;
                    int r = ((v.data >>> 8) & 0xF) * 17;
                    int g = ((v.data >>> 4) & 0xF) * 17;
                    int b = (v.data & 0xF) * 17;
                    return (a << 24) | (r << 16) | (g << 8) | b;
                }
                case TYPE_INT_COLOR_RGB4: {
                    int r = ((v.data >>> 8) & 0xF) * 17;
                    int g = ((v.data >>> 4) & 0xF) * 17;
                    int b = (v.data & 0xF) * 17;
                    return 0xFF000000 | (r << 16) | (g << 8) | b;
                }
                default:
                    return null;
            }
        }

        boolean isLayoutResourceId(int resId) {
            if (layoutTypeId <= 0) return false;
            return ((resId >>> 24) & 0xFF) == 0x7f
                    && ((resId >>> 16) & 0xFF) == layoutTypeId
                    && layoutPaths.containsKey(resId);
        }

        String getStringValue(int resId) {
            return stringValues.get(resId);
        }

        int resolveLayoutRootViewId(int layoutId) {
            String path = layoutPaths.get(layoutId);
            if (path == null || apkPath == null) return 0;
            try (ZipFile zf = new ZipFile(apkPath)) {
                ZipEntry entry = zf.getEntry(path);
                if (entry == null) return 0;
                return parseRootViewIdFromAxml(readEntryBytes(zf, entry));
            } catch (Throwable ignored) {
                return 0;
            }
        }

        int findPlayerLayoutRootViewIdFallback(String playerVideoSurfaceClassName) {
            if (apkPath == null || layoutPaths.isEmpty()) return 0;
            List<Integer> matches = new ArrayList<>();
            try (ZipFile zf = new ZipFile(apkPath)) {
                for (Map.Entry<Integer, String> e : layoutPaths.entrySet()) {
                    ZipEntry ze = zf.getEntry(e.getValue());
                    if (ze == null) continue;
                    byte[] raw = readEntryBytes(zf, ze);
                    if (axmlContainsString(raw, playerVideoSurfaceClassName, "PlaylistVideoView")) {
                        int rootId = parseRootViewIdFromAxml(raw);
                        if (rootId != 0) matches.add(rootId);
                    }
                }
            } catch (Throwable ignored) {
                return 0;
            }
            return matches.size() == 1 ? matches.get(0) : 0;
        }

        static int parseRootViewIdFromAxml(byte[] data) {
            if (data == null || data.length < 16) return 0;
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            if (u16(buf, 0) != RES_XML_TYPE) return 0;
            int headerSize = u16(buf, 2);
            int totalSize = Math.min(buf.getInt(4), data.length);

            String[] strings = null;
            int[] resMap = null;
            int pos = headerSize;
            while (pos + 8 <= totalSize) {
                int ctype = u16(buf, pos);
                int csize = buf.getInt(pos + 4);
                if (csize < 8 || pos + csize > totalSize) break;
                if (ctype == RES_STRING_POOL_TYPE && strings == null) {
                    strings = readStringPool(data, buf, pos, csize);
                } else if (ctype == RES_XML_RESOURCE_MAP_TYPE) {
                    int cheader = u16(buf, pos + 2);
                    int count = (csize - cheader) / 4;
                    resMap = new int[count];
                    for (int i = 0; i < count; i++) {
                        resMap[i] = buf.getInt(pos + cheader + i * 4);
                    }
                } else if (ctype == RES_XML_START_ELEMENT_TYPE && csize >= 36) {
                    // First START_ELEMENT is the root element of the layout XML.
                    int attrStart = u16(buf, pos + 24);
                    int attrSize = u16(buf, pos + 26);
                    int attrCount = u16(buf, pos + 28);
                    int attrsBase = pos + 16 + attrStart;
                    for (int a = 0; a < attrCount; a++) {
                        int aOff = attrsBase + a * attrSize;
                        if (aOff + 20 > pos + csize) break;
                        int nameIdx = buf.getInt(aOff + 4);
                        int valType = u8(buf, aOff + 15);
                        int valData = buf.getInt(aOff + 16);
                        boolean isIdAttr = (resMap != null && nameIdx >= 0 && nameIdx < resMap.length
                                && resMap[nameIdx] == ANDROID_ATTR_ID)
                                || (strings != null && nameIdx >= 0 && nameIdx < strings.length
                                && "id".equals(strings[nameIdx]));
                        if (isIdAttr && valType == TYPE_REFERENCE
                                && (valData & 0xFF000000) == 0x7F000000) {
                            return valData;
                        }
                    }
                    return 0;
                }
                pos += csize;
            }
            return 0;
        }

        private static boolean axmlContainsString(byte[] data, String s1, String s2) {
            if (data == null || data.length < 16) return false;
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            if (u16(buf, 0) != RES_XML_TYPE) return false;
            int pos = u16(buf, 2);
            int totalSize = Math.min(buf.getInt(4), data.length);
            while (pos + 8 <= totalSize) {
                int ctype = u16(buf, pos);
                int csize = buf.getInt(pos + 4);
                if (csize < 8 || pos + csize > totalSize) break;
                if (ctype == RES_STRING_POOL_TYPE) {
                    String[] pool = readStringPool(data, buf, pos, csize);
                    for (String s : pool) {
                        if (s == null) continue;
                        if ((s1 != null && s.contains(s1)) || (s2 != null && s.contains(s2))) {
                            return true;
                        }
                    }
                    return false;
                }
                pos += csize;
            }
            return false;
        }

        private static String[] readStringPool(byte[] raw, ByteBuffer buf, int start, int size) {
            if (start < 0 || start + 28 > raw.length) return new String[0];
            int headerSize = u16(buf, start + 2);
            int stringCount = buf.getInt(start + 8);
            int flags = buf.getInt(start + 16);
            int stringsStart = buf.getInt(start + 20);
            boolean isUtf8 = (flags & 0x0100) != 0;
            if (stringCount <= 0 || stringCount > 2_000_000) return new String[0];

            String[] result = new String[stringCount];
            int offsetsBase = start + headerSize;
            int dataBase = start + stringsStart;
            int end = Math.min(start + size, raw.length);
            for (int i = 0; i < stringCount; i++) {
                int offPos = offsetsBase + i * 4;
                if (offPos + 4 > end) break;
                int sPos = dataBase + buf.getInt(offPos);
                if (sPos < dataBase || sPos >= end) continue;
                if (isUtf8) {
                    // Skip UTF-16 char length (1 or 2 bytes)
                    int cLen = raw[sPos++] & 0xFF;
                    if ((cLen & 0x80) != 0 && sPos < end) sPos++;
                    // Read UTF-8 byte length (1 or 2 bytes)
                    if (sPos >= end) continue;
                    int bLen = raw[sPos++] & 0xFF;
                    if ((bLen & 0x80) != 0 && sPos < end) {
                        bLen = ((bLen & 0x7F) << 8) | (raw[sPos++] & 0xFF);
                    }
                    if (sPos + bLen <= end) {
                        result[i] = new String(raw, sPos, bLen, StandardCharsets.UTF_8);
                    }
                } else {
                    if (sPos + 2 > end) continue;
                    int cLen = u16(buf, sPos);
                    sPos += 2;
                    if ((cLen & 0x8000) != 0 && sPos + 2 <= end) {
                        cLen = ((cLen & 0x7FFF) << 16) | u16(buf, sPos);
                        sPos += 2;
                    }
                    int bLen = cLen * 2;
                    if (sPos + bLen <= end) {
                        result[i] = new String(raw, sPos, bLen, StandardCharsets.UTF_16LE);
                    }
                }
            }
            return result;
        }
    }

    // -------------------------------------------------------------------------
    // Pure-Java Dalvik code_item inspector for Kotlin data-class toString() fields
    // -------------------------------------------------------------------------

    static Map<String, String> inspectToStringLabelFields(byte[] dexBytes, String className) {
        return DexToStringInspector.inspectSingleDex(dexBytes, className);
    }

    static final class DexToStringInspector {
        private static final int[] OPCODE_WIDTHS = buildOpcodeWidthTable();
        private final String apkPath;
        private List<DexHeader> dexHeaders;

        DexToStringInspector(String apkPath) {
            this.apkPath = apkPath;
        }

        Map<String, String> inspectToStringLabelFields(String className) {
            if (apkPath == null || className == null) return Collections.emptyMap();
            ensureDexLoaded();
            if (dexHeaders == null || dexHeaders.isEmpty()) return Collections.emptyMap();
            String targetDesc = "L" + className.replace('.', '/') + ";";
            for (DexHeader hdr : dexHeaders) {
                int classDefOff = findClassDefOffset(hdr, targetDesc);
                if (classDefOff < 0) continue;
                int classDataOff = hdr.buf.getInt(classDefOff + 24);
                if (classDataOff <= 0 || classDataOff >= hdr.dex.length) continue;
                int codeOff = findMethodCodeOffset(hdr, classDataOff, "toString", "()Ljava/lang/String;");
                if (codeOff > 0) {
                    return traceToStringCodeItem(hdr, dexHeaders, targetDesc, codeOff);
                }
            }
            return Collections.emptyMap();
        }

        private void ensureDexLoaded() {
            if (dexHeaders != null) return;
            List<DexHeader> loaded = new ArrayList<>();
            try (ZipFile zf = new ZipFile(apkPath)) {
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    String name = e.getName();
                    if (!e.isDirectory() && name.startsWith("classes") && name.endsWith(".dex")
                            && !name.contains("/")) {
                        byte[] dex = readEntryBytes(zf, e);
                        if (dex.length >= 112 && dex[0] == 'd' && dex[1] == 'e'
                                && dex[2] == 'x' && dex[3] == '\n') {
                            loaded.add(new DexHeader(dex,
                                    ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)));
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Keep partial or empty list.
            }
            dexHeaders = loaded;
        }

        static Map<String, String> inspectSingleDex(byte[] dex, String className) {
            if (dex == null || dex.length < 112 || className == null) {
                return Collections.emptyMap();
            }
            if (dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n') {
                return Collections.emptyMap();
            }
            ByteBuffer buf = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
            DexHeader hdr = new DexHeader(dex, buf);
            String targetDesc = "L" + className.replace('.', '/') + ";";

            int classDefOff = findClassDefOffset(hdr, targetDesc);
            if (classDefOff < 0) return Collections.emptyMap();
            int classDataOff = buf.getInt(classDefOff + 24);
            if (classDataOff <= 0 || classDataOff >= dex.length) return Collections.emptyMap();

            int codeOff = findMethodCodeOffset(hdr, classDataOff, "toString", "()Ljava/lang/String;");
            if (codeOff <= 0) return Collections.emptyMap();

            return traceToStringCodeItem(hdr, Collections.singletonList(hdr), targetDesc, codeOff);
        }

        private static final class DexHeader {
            final byte[] dex;
            final ByteBuffer buf;
            final int stringIdsSize, stringIdsOff;
            final int typeIdsSize, typeIdsOff;
            final int protoIdsSize, protoIdsOff;
            final int fieldIdsSize, fieldIdsOff;
            final int methodIdsSize, methodIdsOff;
            final int classDefsSize, classDefsOff;

            DexHeader(byte[] dex, ByteBuffer buf) {
                this.dex = dex;
                this.buf = buf;
                this.stringIdsSize = buf.getInt(56);
                this.stringIdsOff = buf.getInt(60);
                this.typeIdsSize = buf.getInt(64);
                this.typeIdsOff = buf.getInt(68);
                this.protoIdsSize = buf.getInt(72);
                this.protoIdsOff = buf.getInt(76);
                this.fieldIdsSize = buf.getInt(80);
                this.fieldIdsOff = buf.getInt(84);
                this.methodIdsSize = buf.getInt(88);
                this.methodIdsOff = buf.getInt(92);
                this.classDefsSize = buf.getInt(96);
                this.classDefsOff = buf.getInt(100);
            }

            String getString(int idx) {
                if (idx < 0 || idx >= stringIdsSize) return "";
                int dataOff = buf.getInt(stringIdsOff + idx * 4);
                if (dataOff <= 0 || dataOff >= dex.length) return "";
                int[] pos = {dataOff};
                readUleb128(dex, pos); // utf16_size
                int start = pos[0];
                int end = start;
                while (end < dex.length && dex[end] != 0) end++;
                return new String(dex, start, end - start, StandardCharsets.UTF_8);
            }

            String getType(int idx) {
                if (idx < 0 || idx >= typeIdsSize) return "";
                return getString(buf.getInt(typeIdsOff + idx * 4));
            }

            String getFieldClass(int fieldIdx) {
                if (fieldIdx < 0 || fieldIdx >= fieldIdsSize) return "";
                return getType(u16(buf, fieldIdsOff + fieldIdx * 8));
            }

            String getFieldName(int fieldIdx) {
                if (fieldIdx < 0 || fieldIdx >= fieldIdsSize) return "";
                return getString(buf.getInt(fieldIdsOff + fieldIdx * 8 + 4));
            }

            String getMethodClass(int methodIdx) {
                if (methodIdx < 0 || methodIdx >= methodIdsSize) return "";
                return getType(u16(buf, methodIdsOff + methodIdx * 8));
            }

            String getMethodName(int methodIdx) {
                if (methodIdx < 0 || methodIdx >= methodIdsSize) return "";
                return getString(buf.getInt(methodIdsOff + methodIdx * 8 + 4));
            }

            String getMethodProto(int methodIdx) {
                if (methodIdx < 0 || methodIdx >= methodIdsSize) return "";
                int protoIdx = u16(buf, methodIdsOff + methodIdx * 8 + 2);
                if (protoIdx < 0 || protoIdx >= protoIdsSize) return "";
                int pOff = protoIdsOff + protoIdx * 12;
                String ret = getType(buf.getInt(pOff + 4));
                int paramsOff = buf.getInt(pOff + 8);
                StringBuilder sb = new StringBuilder("(");
                if (paramsOff > 0 && paramsOff + 4 <= dex.length) {
                    int size = buf.getInt(paramsOff);
                    for (int i = 0; i < size && paramsOff + 4 + (i + 1) * 2 <= dex.length; i++) {
                        sb.append(getType(u16(buf, paramsOff + 4 + i * 2)));
                    }
                }
                sb.append(')').append(ret);
                return sb.toString();
            }
        }

        private static int findClassDefOffset(DexHeader hdr, String targetDesc) {
            for (int i = 0; i < hdr.classDefsSize; i++) {
                int off = hdr.classDefsOff + i * 32;
                if (off + 32 > hdr.dex.length) break;
                int classIdx = hdr.buf.getInt(off);
                if (targetDesc.equals(hdr.getType(classIdx))) {
                    return off;
                }
            }
            return -1;
        }

        private static int findMethodCodeOffset(DexHeader hdr, int classDataOff,
                                                String methodName, String protoDesc) {
            int[] pos = {classDataOff};
            int staticFields = readUleb128(hdr.dex, pos);
            int instanceFields = readUleb128(hdr.dex, pos);
            int directMethods = readUleb128(hdr.dex, pos);
            int virtualMethods = readUleb128(hdr.dex, pos);

            for (int i = 0; i < staticFields + instanceFields; i++) {
                readUleb128(hdr.dex, pos);
                readUleb128(hdr.dex, pos);
            }
            int idx = 0;
            for (int i = 0; i < directMethods; i++) {
                idx += readUleb128(hdr.dex, pos);
                readUleb128(hdr.dex, pos);
                int codeOff = readUleb128(hdr.dex, pos);
                if (methodName.equals(hdr.getMethodName(idx))
                        && (protoDesc == null || protoDesc.equals(hdr.getMethodProto(idx)))) {
                    return codeOff;
                }
            }
            idx = 0;
            for (int i = 0; i < virtualMethods; i++) {
                idx += readUleb128(hdr.dex, pos);
                readUleb128(hdr.dex, pos);
                int codeOff = readUleb128(hdr.dex, pos);
                if (methodName.equals(hdr.getMethodName(idx))
                        && (protoDesc == null || protoDesc.equals(hdr.getMethodProto(idx)))) {
                    return codeOff;
                }
            }
            return -1;
        }

        private static Map<String, String> traceToStringCodeItem(DexHeader hdr,
                                                                 List<DexHeader> allDexes,
                                                                 String ownerDesc,
                                                                 int codeOff) {
            if (codeOff + 16 > hdr.dex.length) return Collections.emptyMap();
            int insnsSize = hdr.buf.getInt(codeOff + 12);
            int insnsBase = codeOff + 16;
            if (insnsSize <= 0 || insnsBase + insnsSize * 2 > hdr.dex.length) {
                return Collections.emptyMap();
            }

            Map<Integer, String> regString = new HashMap<>();
            Map<Integer, String> regField = new HashMap<>();
            List<String[]> stream = new ArrayList<>(); // [kind ("L"|"F"), value]
            String lastInvokeResultField = null;

            int pc = 0;
            while (pc < insnsSize) {
                int word0 = u16(hdr.buf, insnsBase + pc * 2);
                int op = word0 & 0xFF;
                int width = instructionWidth(hdr.buf, insnsBase, pc, word0);
                if (width <= 0 || pc + width > insnsSize) break;

                if (op >= 0x01 && op <= 0x09) {
                    // move / move-wide / move-object (12x, 22x, 32x)
                    int dst, src;
                    int kind = (op - 1) % 3;
                    if (kind == 0) {
                        dst = (word0 >>> 8) & 0xF;
                        src = (word0 >>> 12) & 0xF;
                    } else if (kind == 1) {
                        dst = (word0 >>> 8) & 0xFF;
                        src = u16(hdr.buf, insnsBase + (pc + 1) * 2);
                    } else {
                        dst = u16(hdr.buf, insnsBase + (pc + 1) * 2);
                        src = u16(hdr.buf, insnsBase + (pc + 2) * 2);
                    }
                    copyReg(regString, src, dst);
                    copyReg(regField, src, dst);
                    lastInvokeResultField = null;
                } else if (op >= 0x0a && op <= 0x0c) {
                    // move-result / move-result-wide / move-result-object
                    int dst = (word0 >>> 8) & 0xFF;
                    regString.remove(dst);
                    if (lastInvokeResultField != null) {
                        regField.put(dst, lastInvokeResultField);
                    } else {
                        regField.remove(dst);
                    }
                    lastInvokeResultField = null;
                } else if (op == 0x1a || op == 0x1b) {
                    // const-string / const-string/jumbo
                    int dst = (word0 >>> 8) & 0xFF;
                    int strIdx = op == 0x1a
                            ? u16(hdr.buf, insnsBase + (pc + 1) * 2)
                            : hdr.buf.getInt(insnsBase + (pc + 1) * 2);
                    regString.put(dst, hdr.getString(strIdx));
                    regField.remove(dst);
                    lastInvokeResultField = null;
                } else if (op >= 0x52 && op <= 0x58) {
                    // iget* vA, vB, field@CCCC
                    int dst = (word0 >>> 8) & 0xF;
                    int fieldIdx = u16(hdr.buf, insnsBase + (pc + 1) * 2);
                    regString.remove(dst);
                    if (ownerDesc.equals(hdr.getFieldClass(fieldIdx))) {
                        regField.put(dst, hdr.getFieldName(fieldIdx));
                    } else {
                        regField.remove(dst);
                    }
                    lastInvokeResultField = null;
                } else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                    boolean isRange = op >= 0x74;
                    int methodIdx = u16(hdr.buf, insnsBase + (pc + 1) * 2);
                    int[] args = decodeInvokeArgs(hdr.buf, insnsBase, pc, word0, isRange);
                    String mCls = hdr.getMethodClass(methodIdx);
                    String mName = hdr.getMethodName(methodIdx);
                    lastInvokeResultField = null;

                    if ("Ljava/lang/StringBuilder;".equals(mCls)
                            && ("append".equals(mName) || "<init>".equals(mName))) {
                        if (args.length >= 2) {
                            emitRegToStream(args[1], regString, regField, stream);
                        }
                    } else if (op == 0x71 || op == 0x77) {
                        // Static call: could be D8 outlined StringBuilder helper OR value formatter (e.g. TextUnit.toString).
                        String protoDesc = hdr.getMethodProto(methodIdx);
                        List<Integer> labelArgIndices = new ArrayList<>();
                        String singleFieldArg = null;
                        int fieldArgCount = 0;
                        for (int i = 0; i < args.length; i++) {
                            String s = regString.get(args[i]);
                            if (extractLabelName(s) != null) {
                                labelArgIndices.add(i);
                            } else if (regField.containsKey(args[i])) {
                                singleFieldArg = regField.get(args[i]);
                                fieldArgCount++;
                            }
                        }
                        boolean isBuilderHelper = !labelArgIndices.isEmpty()
                                || protoDesc.contains("Ljava/lang/StringBuilder;");
                        if (isBuilderHelper) {
                            // D8 outlined StringBuilder helper: trace helper parameter append order across all DEX files!
                            List<Integer> helperOrder = traceHelperAppendOrder(
                                    allDexes, mCls, mName, protoDesc);
                            if (helperOrder != null && !helperOrder.isEmpty()) {
                                for (int pIdx : helperOrder) {
                                    if (pIdx >= 0 && pIdx < args.length) {
                                        emitRegToStream(args[pIdx], regString, regField, stream);
                                    }
                                }
                            }
                        } else if (fieldArgCount == 1) {
                            lastInvokeResultField = singleFieldArg;
                        }
                    } else if (args.length >= 1 && regField.containsKey(args[0])) {
                        // Instance call on a field value (e.g. this.spanStyle.getAlpha())
                        lastInvokeResultField = regField.get(args[0]);
                    }
                } else {
                    lastInvokeResultField = null;
                }
                pc += width;
            }

            Map<String, String> labelToField = new LinkedHashMap<>();
            for (int i = 0; i < stream.size() - 1; i++) {
                if ("L".equals(stream.get(i)[0]) && "F".equals(stream.get(i + 1)[0])) {
                    labelToField.putIfAbsent(stream.get(i)[1], stream.get(i + 1)[1]);
                }
            }
            return labelToField;
        }

        private static List<Integer> traceHelperAppendOrder(List<DexHeader> allDexes,
                                                            String helperDesc,
                                                            String methodName,
                                                            String protoDesc) {
            DexHeader hdr = null;
            int codeOff = -1;
            for (DexHeader candidate : allDexes) {
                int classDefOff = findClassDefOffset(candidate, helperDesc);
                if (classDefOff < 0) continue;
                int classDataOff = candidate.buf.getInt(classDefOff + 24);
                if (classDataOff <= 0) continue;
                int found = findMethodCodeOffset(candidate, classDataOff, methodName, protoDesc);
                if (found > 0 && found + 16 <= candidate.dex.length) {
                    hdr = candidate;
                    codeOff = found;
                    break;
                }
            }
            if (hdr == null || codeOff <= 0) return null;

            int regSize = u16(hdr.buf, codeOff);
            int insSize = u16(hdr.buf, codeOff + 2);
            int insnsSize = hdr.buf.getInt(codeOff + 12);
            int insnsBase = codeOff + 16;
            if (insnsSize <= 0 || insnsBase + insnsSize * 2 > hdr.dex.length) return null;

            // Parameter registers occupy [regSize - insSize .. regSize - 1].
            int firstParamReg = regSize - insSize;
            Map<Integer, Integer> regToParamSlot = new HashMap<>();
            for (int r = firstParamReg; r < regSize; r++) {
                regToParamSlot.put(r, r - firstParamReg);
            }

            List<Integer> order = new ArrayList<>();
            int pc = 0;
            while (pc < insnsSize) {
                int word0 = u16(hdr.buf, insnsBase + pc * 2);
                int op = word0 & 0xFF;
                int width = instructionWidth(hdr.buf, insnsBase, pc, word0);
                if (width <= 0 || pc + width > insnsSize) break;
                if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                    boolean isRange = op >= 0x74;
                    int methodIdx = u16(hdr.buf, insnsBase + (pc + 1) * 2);
                    int[] args = decodeInvokeArgs(hdr.buf, insnsBase, pc, word0, isRange);
                    String mCls = hdr.getMethodClass(methodIdx);
                    String mName = hdr.getMethodName(methodIdx);
                    if ("Ljava/lang/StringBuilder;".equals(mCls)
                            && ("append".equals(mName) || "<init>".equals(mName))
                            && args.length >= 2) {
                        Integer slot = regToParamSlot.get(args[1]);
                        if (slot != null) order.add(slot);
                    }
                }
                pc += width;
            }
            return order;
        }

        private static void emitRegToStream(int reg,
                                            Map<Integer, String> regString,
                                            Map<Integer, String> regField,
                                            List<String[]> stream) {
            String s = regString.get(reg);
            if (s != null) {
                String label = extractLabelName(s);
                if (label != null) {
                    stream.add(new String[]{"L", label});
                }
                return;
            }
            String f = regField.get(reg);
            if (f != null) {
                stream.add(new String[]{"F", f});
            }
        }

        private static String extractLabelName(String literal) {
            if (literal == null || literal.length() < 2 || !literal.endsWith("=")) return null;
            int eq = literal.length() - 1;
            int start = eq - 1;
            while (start >= 0) {
                char c = literal.charAt(start);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '_' || c == '$') {
                    start--;
                } else {
                    break;
                }
            }
            int nameStart = start + 1;
            if (nameStart >= eq) return null;
            // Must be preceded by '(' or ", " (Kotlin data class toString format).
            if (start >= 0) {
                char prev = literal.charAt(start);
                if (prev != '(' && prev != ' ' && prev != ',') return null;
            }
            return literal.substring(nameStart, eq);
        }

        private static void copyReg(Map<Integer, String> map, int src, int dst) {
            String val = map.get(src);
            if (val != null) map.put(dst, val);
            else map.remove(dst);
        }

        private static int[] decodeInvokeArgs(ByteBuffer buf, int insnsBase, int pc,
                                              int word0, boolean isRange) {
            if (isRange) {
                int count = (word0 >>> 8) & 0xFF;
                int first = u16(buf, insnsBase + (pc + 2) * 2);
                int[] regs = new int[count];
                for (int i = 0; i < count; i++) regs[i] = first + i;
                return regs;
            }
            int count = (word0 >>> 12) & 0xF;
            int word2 = u16(buf, insnsBase + (pc + 2) * 2);
            int[] regs = new int[Math.min(count, 5)];
            if (count >= 1) regs[0] = word2 & 0xF;
            if (count >= 2) regs[1] = (word2 >>> 4) & 0xF;
            if (count >= 3) regs[2] = (word2 >>> 8) & 0xF;
            if (count >= 4) regs[3] = (word2 >>> 12) & 0xF;
            if (count >= 5) regs[4] = (word0 >>> 8) & 0xF;
            return regs;
        }

        private static int instructionWidth(ByteBuffer buf, int insnsBase, int pc, int word0) {
            int op = word0 & 0xFF;
            if (op == 0x00) {
                if (word0 == 0x0100) {
                    int size = u16(buf, insnsBase + (pc + 1) * 2);
                    return size * 2 + 4;
                }
                if (word0 == 0x0200) {
                    int size = u16(buf, insnsBase + (pc + 1) * 2);
                    return size * 4 + 2;
                }
                if (word0 == 0x0300) {
                    int elemWidth = u16(buf, insnsBase + (pc + 1) * 2);
                    int size = buf.getInt(insnsBase + (pc + 2) * 2);
                    return (int) (((long) size * elemWidth + 1L) / 2L) + 4;
                }
                return 1;
            }
            return OPCODE_WIDTHS[op];
        }

        private static int[] buildOpcodeWidthTable() {
            int[] w = new int[256];
            Arrays.fill(w, 1);
            w[0x02] = 2; w[0x03] = 3;
            w[0x05] = 2; w[0x06] = 3;
            w[0x08] = 2; w[0x09] = 3;
            w[0x13] = 2; w[0x14] = 3; w[0x15] = 2;
            w[0x16] = 2; w[0x17] = 3; w[0x18] = 5; w[0x19] = 2;
            w[0x1a] = 2; w[0x1b] = 3; w[0x1c] = 2;
            w[0x1f] = 2; w[0x20] = 2; w[0x22] = 2; w[0x23] = 2;
            w[0x24] = 3; w[0x25] = 3; w[0x26] = 3;
            w[0x29] = 2; w[0x2a] = 3; w[0x2b] = 3; w[0x2c] = 3;
            for (int op = 0x2d; op <= 0x3d; op++) w[op] = 2;
            for (int op = 0x44; op <= 0x6d; op++) w[op] = 2;
            for (int op = 0x6e; op <= 0x72; op++) w[op] = 3;
            for (int op = 0x74; op <= 0x78; op++) w[op] = 3;
            for (int op = 0x90; op <= 0xaf; op++) w[op] = 2;
            for (int op = 0xd0; op <= 0xe2; op++) w[op] = 2;
            w[0xfa] = 4; w[0xfb] = 4; w[0xfc] = 3; w[0xfd] = 3;
            w[0xfe] = 2; w[0xff] = 2;
            return w;
        }

        private static int readUleb128(byte[] data, int[] pos) {
            int result = 0;
            int shift = 0;
            while (pos[0] < data.length) {
                int b = data[pos[0]++] & 0xFF;
                result |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            return result;
        }
    }

    // -------------------------------------------------------------------------
    // Shared byte/ZIP/JSON helpers (zero Android / org.json dependencies)
    // -------------------------------------------------------------------------

    private static byte[] readEntryBytes(ZipFile zf, ZipEntry entry) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(
                entry.getSize() > 0 && entry.getSize() < 16 * 1024 * 1024
                        ? (int) entry.getSize() : 8192);
        try (InputStream is = zf.getInputStream(entry)) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static int u8(ByteBuffer buf, int offset) {
        return buf.get(offset) & 0xFF;
    }

    private static int u16(ByteBuffer buf, int offset) {
        return buf.getShort(offset) & 0xFFFF;
    }

    private static final class SimpleJsonParser {
        private final String input;
        private final int length;
        private int pos;

        SimpleJsonParser(String input) {
            this.input = input;
            this.length = input.length();
        }

        Object parse() {
            skipWs();
            Object v = parseValue(0);
            skipWs();
            if (pos != length) throw new IllegalArgumentException("Trailing JSON content");
            return v;
        }

        private Object parseValue(int depth) {
            if (depth > 16) throw new IllegalArgumentException("Max JSON depth");
            skipWs();
            if (pos >= length) throw new IllegalArgumentException("Unexpected EOF");
            char c = input.charAt(pos);
            if (c == '{') return parseObject(depth + 1);
            if (c == '"') return parseString();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return parseLong();
            throw new IllegalArgumentException("Unexpected char: " + c);
        }

        private Map<String, Object> parseObject(int depth) {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < length && input.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < length) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos >= length || input.charAt(pos++) != ':') {
                    throw new IllegalArgumentException("Expected ':'");
                }
                Object val = parseValue(depth);
                map.put(key, val);
                skipWs();
                if (pos >= length) throw new IllegalArgumentException("Unterminated object");
                char sep = input.charAt(pos++);
                if (sep == '}') return map;
                if (sep != ',') throw new IllegalArgumentException("Expected ',' or '}'");
            }
            throw new IllegalArgumentException("Unterminated object");
        }

        private String parseString() {
            if (pos >= length || input.charAt(pos++) != '"') {
                throw new IllegalArgumentException("Expected '\"'");
            }
            StringBuilder sb = new StringBuilder();
            while (pos < length) {
                char c = input.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= length) throw new IllegalArgumentException("Truncated escape");
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > length) throw new IllegalArgumentException("Bad \\u");
                            sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Long parseLong() {
            int start = pos;
            if (input.charAt(pos) == '-') pos++;
            while (pos < length && input.charAt(pos) >= '0' && input.charAt(pos) <= '9') pos++;
            return Long.parseLong(input.substring(start, pos));
        }

        private void expect(String lit) {
            if (!input.startsWith(lit, pos)) throw new IllegalArgumentException("Expected " + lit);
            pos += lit.length();
        }

        private void skipWs() {
            while (pos < length) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++;
                else break;
            }
        }
    }
}
