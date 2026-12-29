package dev.projectscarlet.hooks;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.enums.UsingType;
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
import org.luckypray.dexkit.result.FieldUsingType;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;
import org.luckypray.dexkit.result.UsingFieldData;
import org.luckypray.dexkit.result.UsingNumberData;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
 * Discovers Netflix implementation symbols from the installed DEX at runtime.
 *
 * <p>Unlike the former build registry, this resolver never compares an installed DEX hash
 * against a version-specific allow-list. Stable semantic evidence (string constants and
 * method structure) is used to locate candidates, and ambiguous matches are rejected.
 * The resulting target set contains names and live reflected objects discovered from the current APK.
 */
public final class NetflixRuntimeDiscovery {
    private static final String VOD_INGEST_ANCHOR =
            "HydrationRequestObservation(locationMs=";
    private static final String PAUSE_EVENT_ANCHOR =
            "PlayerPaused(pauseAdsPlayerData=";
    private static final String PAUSE_PRODUCER_PREFIX = "Pause Ads: ";
    private static final String PAUSE_METADATA_ANCHOR = "bookmarkMs";
    private static final String PLAYGRAPH_BROKER_ANCHOR = "AdsPlaygraphBroker";
    private static final String SEGMENT_TIMESTAMP_ANCHOR = "PlaylistTimestamp";
    private static final String PINOT_SERVER_ELEMENT_ANCHOR =
            "PinotSectionServerElement(data=";
    private static final String PINOT_COMPOSITE_ELEMENT_ANCHOR =
            "PinotCompositeSectionData(type=";
    private static final String CONTENT_MENU_BUILDER_ANCHOR = "contentMenu";
    private static final String TRACK_ID_METADATA_ANCHOR =
            "unable to find ID metadata for track";
    private static final int RUNTIME_CACHE_SCHEMA = 14;
    private static final long BITRATE_CAP_EXCLUSION_MS = 86_400_000L;
    private static final String BOTTOM_TAB_INTERFACE =
            "com.netflix.android.widgetry.widget.tabs.BottomTab";
    private static final String PLAYER_ACTIVITY_NAME =
            "com.netflix.mediaclient.ui.player.PlayerActivity";
    private static final String NETFLIX_ACTIVITY_NAME =
            "com.netflix.mediaclient.android.activity.NetflixActivity";
    private static final String PARCELABLE_MUTABLE_STATE_NAME =
            "androidx.compose.runtime.ParcelableSnapshotMutableState";
    private static final String NETFLIX_ACTIVITY_RNL_ANCHOR =
            "EndRenderNavigationLevelSession: Attempting to end a non-matching RNL session. view=";
    private static final String LIGHTBOX_EXTRA_ITEM_ANCHOR =
            "com.netflix.mediaclient.ui.games.impl.lightbox.LightBoxActivity.EXTRA_ITEM";

    private static final Set<String> VALID_COLOR_ROLES = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(
                    "background_black", "background", "surface_low", "surface", "surface_high",
                    "nav_bar", "accent", "accent_pressed", "text_primary", "text_secondary",
                    "text_muted", "border"
            )));
    private static final Map<Integer, String> PALETTE_ARGB_TO_ROLE = buildPaletteRoleMap();

    private static volatile boolean nativeLoaded;

    public static final class Result {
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

        private Result(Method vodIngestMethod,
                       Map<String, Class<?>> resolvedClasses, NetflixRuntimeTargets targets,
                       String apkFingerprint, String error, boolean fromCache, String cacheJson) {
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
            return targets != null && !targets.isEmpty();
        }
    }

    private NetflixRuntimeDiscovery() {
        throw new AssertionError("No instances");
    }

    public static Result resolve(String apkPath, ClassLoader classLoader,
                                 String cachedFingerprint,
                                 String cachedSymbolsJson) {
        return resolve(apkPath, classLoader, cachedFingerprint, cachedSymbolsJson, null);
    }

    public static Result resolve(String apkPath, ClassLoader classLoader,
                                 String cachedFingerprint,
                                 String cachedSymbolsJson,
                                 String moduleNativeLibDir) {
        String fingerprint = computeDexFingerprint(apkPath);
        if (fingerprint == null) {
            return new Result(null, null, null, null,
                    "Could not fingerprint installed Netflix APK.", false, null);
        }

        if (fingerprint.equalsIgnoreCase(cachedFingerprint)
                && cachedSymbolsJson != null && !cachedSymbolsJson.isEmpty()
                && isCurrentCacheSchema(cachedSymbolsJson)) {
            Map<String, String> cachedSymbols = parseCache(cachedSymbolsJson);
            Map<String, Class<?>> cachedClasses =
                    cachedSymbols == null ? null : resolveCachedClasses(cachedSymbols, classLoader);
            if (cachedSymbols != null && cachedClasses != null) {
                Method cachedVodMethod = resolveCachedVodMethod(cachedSymbols, classLoader);
                if (cachedSymbols.containsKey(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD)
                        && cachedVodMethod == null) {
                    // A stale or incomplete cache is never trusted for executable targets.
                } else {
                    Map<String, Method> cachedMethods = new LinkedHashMap<>();
                    Map<String, Field> cachedFields = new LinkedHashMap<>();
                    Map<String, Constructor<?>> cachedConstructors = new LinkedHashMap<>();
                    discoverExecutableTargets(null, cachedSymbols, cachedClasses, cachedVodMethod,
                            cachedMethods, cachedFields, cachedConstructors, classLoader);
                    Map<Integer, String> cachedColorRoles = parseCachedColors(cachedSymbolsJson);
                    int cachedPlayerRootId = parseCachedPlayerRootViewId(cachedSymbolsJson);
                    NetflixRuntimeTargets targets = new NetflixRuntimeTargets(
                            cachedClasses, cachedMethods, cachedFields, cachedConstructors,
                            cachedSymbols, cachedColorRoles, cachedPlayerRootId);
                    return new Result(cachedVodMethod, cachedClasses, targets,
                            fingerprint, null, true, cachedSymbolsJson);
                }
            }
        }

        try {
            ensureNativeLoaded(moduleNativeLibDir);
            ApkResourceIndex resourceIndex = ApkResourceIndex.load(apkPath);
            Map<Integer, String> colorRoles = resourceIndex != null
                    ? resourceIndex.resolveColorRoles()
                    : Collections.emptyMap();
            int[] resolvedPlayerRootId = new int[1];
            Map<String, String> symbols;
            Map<String, Class<?>> resolvedClasses = new LinkedHashMap<>();
            Method[] resolvedMethods = new Method[1];
            Map<String, Method> runtimeMethods = new LinkedHashMap<>();
            Map<String, Field> runtimeFields = new LinkedHashMap<>();
            Map<String, Constructor<?>> runtimeConstructors = new LinkedHashMap<>();
            try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
                symbols = discoverSymbols(bridge, classLoader, resolvedMethods, resolvedClasses,
                        resourceIndex, resolvedPlayerRootId);

                if (!symbols.containsKey(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS)
                        && !symbols.containsKey(NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS)) {
                    return new Result(null, resolvedClasses, null, fingerprint,
                            "No unique supported runtime targets were found in the installed DEX.",
                            false, null);
                }

                discoverExecutableTargets(bridge, symbols, resolvedClasses, resolvedMethods[0],
                        runtimeMethods, runtimeFields, runtimeConstructors, classLoader);
            }
            NetflixRuntimeTargets targets = new NetflixRuntimeTargets(
                    resolvedClasses, runtimeMethods, runtimeFields, runtimeConstructors,
                    symbols, colorRoles, resolvedPlayerRootId[0]);
            return new Result(resolvedMethods[0], resolvedClasses, targets, fingerprint,
                    null, false, toCacheJson(symbols, resolvedPlayerRootId[0], colorRoles));
        } catch (Throwable error) {
            String detail = error.getMessage();
            return new Result(null, null, null, fingerprint,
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

    private static Map<String, String> discoverSymbols(DexKitBridge bridge,
                                                        ClassLoader classLoader,
                                                        Method[] resolvedMethods,
                                                        Map<String, Class<?>> resolvedClasses,
                                                        ApkResourceIndex resourceIndex,
                                                        int[] resolvedPlayerRootId) {
        Map<String, String> symbols = new LinkedHashMap<>();

        // The diagnostic rendering is in a nested HydrationRequestObservation class,
        // not in the ingest method itself. Resolve the anchor class, move to its enclosing
        // owner, and identify the ingest method by its complete structural contract.
        Class<?> vodAnchorClass = uniqueClass(bridge, classLoader, VOD_INGEST_ANCHOR);
        Class<?> vodIngestOwner = enclosingOwner(vodAnchorClass);
        Method executable = findUniqueVodIngestMethod(vodIngestOwner);
        if (executable == null && vodAnchorClass != null && vodAnchorClass != vodIngestOwner) {
            executable = findUniqueVodIngestMethod(vodAnchorClass);
        }
        if (executable != null) {
            resolvedMethods[0] = executable;
            symbols.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS,
                    executable.getDeclaringClass().getName());
            resolvedClasses.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS,
                    executable.getDeclaringClass());
            symbols.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD,
                    executable.getName());
        }

        runGuarded(() -> discoverPauseAdEventClass(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClass(bridge, classLoader, PAUSE_METADATA_ANCHOR,
                NetflixRuntimeSymbols.SYM_PAUSE_AD_METADATA_CLASS, symbols, resolvedClasses);

        // The request/result envelope has a stable Kotlin diagnostic rendering. Callback
        // implementations are discovered as subclasses of Netflix's public callback base.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_AD_BREAK_RESULT_ENVELOPE_CLASS, symbols, resolvedClasses,
                "AdBreakRequestResult(status=");
        putUniqueClass(bridge, classLoader, PLAYGRAPH_BROKER_ANCHOR,
                NetflixRuntimeSymbols.SYM_AD_PLAYGRAPH_BROKER_CLASS, symbols, resolvedClasses);
        putUniqueClass(bridge, classLoader, SEGMENT_TIMESTAMP_ANCHOR,
                NetflixRuntimeSymbols.SYM_VOD_AD_SEGMENT_CLASS, symbols, resolvedClasses);

        // Hawkins token resolvers. These strings are emitted by the token classes'
        // stable diagnostic paths and are independent of R8-assigned class/member names.
        runGuarded(() -> discoverHawkinsColorClass(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverHawkinsViewColorClass(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_DIMEN_CLASS, symbols, resolvedClasses,
                "Could not find base dimension values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, symbols, resolvedClasses,
                "Typography token must have a value for the base theme");

        // Compose text, font, snapshot, shape and spacing models.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_CLASS, symbols, resolvedClasses,
                "TextStyle(color=", ", fontWeight=", ", lineHeight=");
        putUniqueClassByStrings(bridge, classLoader,
                "composeSpanStyleClass", symbols, resolvedClasses,
                "SpanStyle(color=", ", fontSize=");
        putUniqueClassByStrings(bridge, classLoader,
                "composeParagraphStyleClass", symbols, resolvedClasses,
                "ParagraphStyle(textAlign=", ", lineHeight=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_FONT_WEIGHT_CLASS, symbols, resolvedClasses,
                "Font weight can be in range [1, 1000]. Current value: ",
                "FontWeight(weight=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_FONT_FAMILY_CLASS, symbols, resolvedClasses,
                "FontFamily.SansSerif", "FontFamily.Serif",
                "FontFamily.Monospace", "FontFamily.Cursive");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_UNIT_CLASS, symbols, resolvedClasses,
                "Cannot perform operation for Unspecified type.");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, symbols, resolvedClasses,
                "MutableState(value=", ")@");
        runGuarded(() -> discoverHawkinsTypographyClass(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverHawkinsColorMapTarget(bridge, classLoader, symbols, resolvedClasses));

        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_CORNER_CLASS, symbols, resolvedClasses,
                "CornerSize(size = ", ".dp)");
        runGuarded(() -> discoverComposeShapeFactory(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_NODE_CLASS, symbols, resolvedClasses,
                "BorderModifierNodeElement(width=");
        runGuarded(() -> discoverComposeBorderStrokeFactory(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverComposeSpacedByClass(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_PADDING_ELEMENT_CLASS, symbols, resolvedClasses,
                "Padding must be non-negative");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_PADDING_VALUES_CLASS, symbols, resolvedClasses,
                "PaddingValues(start=", ", top=", ", end=", ", bottom=");

        // Android View / Netflix widgetry and player classes.
        runGuarded(() -> discoverViewOutlineTargets(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverNetflixButtonAndCardTargets(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByMatcher(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_NETFLIX_IMAGE_BORDER_CLASS, symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass("android.graphics.drawable.Drawable")
                        .usingStrings("radius should be non negative"));
        runGuarded(() -> discoverNetflixTextViewClass(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_OVERLAY_HOST_CLASS, symbols, resolvedClasses,
                "NonMemberPlayerActivity");
        runGuarded(() -> discoverPlayerAuxHostClass(bridge, classLoader, symbols, resolvedClasses));
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_SURFACE_CLASS, symbols, resolvedClasses,
                "PlaylistVideoView", "onStarted not in correct state to load video");
        runGuarded(() -> discoverPlayerVideoCanvasClass(bridge, classLoader, symbols, resolvedClasses));
        if (resolvedPlayerRootId != null && resolvedPlayerRootId.length > 0) {
            runGuarded(() -> resolvedPlayerRootId[0] = discoverPlayerRootViewId(
                    bridge, classLoader, resourceIndex,
                    symbols.get(NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_SURFACE_CLASS)));
        }

        // Resolve the concrete server element and optional composite container by their
        // generated diagnostic renderings. The concrete server element itself is a valid
        // DEPP element subclass and is preferred when the separate composite model is absent.
        Class<?> serverElementClass = uniqueClass(
                bridge, classLoader, PINOT_SERVER_ELEMENT_ANCHOR);
        if (serverElementClass != null) {
            putClass(symbols, resolvedClasses,
                    NetflixRuntimeSymbols.SYM_PINOT_SERVER_ELEMENT_CLASS, serverElementClass);
        }

        Class<?> compositeElementClass = uniqueClass(
                bridge, classLoader, PINOT_COMPOSITE_ELEMENT_ANCHOR);
        Class<?> deppElementClass = serverElementClass != null
                ? serverElementClass : compositeElementClass;
        if (deppElementClass != null) {
            Class<?> elementBase = deppElementClass.getSuperclass();
            if (elementBase != null && elementBase != Object.class) {
                putClass(symbols, resolvedClasses,
                        NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_BASE_CLASS, elementBase);
            }
            Class<?> containerInterface = findUniqueListContainerInterface(
                    deppElementClass, elementBase, compositeElementClass);
            if (containerInterface != null) {
                putClass(symbols, resolvedClasses,
                        NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_INTERFACE, containerInterface);
                Method children = findUniqueDeclaredMethod(containerInterface, method ->
                        method.getParameterTypes().length == 0
                                && List.class.isAssignableFrom(method.getReturnType()));
                if (children != null) {
                    symbols.put(NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_CHILDREN_METHOD,
                            children.getName());
                }
            }
        }

        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_BILLBOARD_BG_CONTROLLER_CLASS, symbols, resolvedClasses,
                "ComposeLolomoBackgroundControllerImpl",
                "billboard dominantBackgroundColor was invalid");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_BILLBOARD_UI_BG_CLASS, symbols, resolvedClasses,
                "LolomoUiBackground", "server dominantBackgroundColor was invalid");

        // Resolve the builder method directly rather than looking up its containing
        // class by the generic "contentMenu" string (also present in Compose callers).
        // The two-argument shape and first parameter bind it to the live server element.
        if (serverElementClass != null) {
            try {
                var builderMatches = bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create()
                                .paramTypes(serverElementClass.getName(), (String) null)
                                .usingStrings(CONTENT_MENU_BUILDER_ANCHOR)));
                if (builderMatches != null && builderMatches.size() == 1) {
                    MethodData builderData = builderMatches.get(0);
                    Method builder = builderData.getMethodInstance(classLoader);
                    Class<?>[] parameters = builder.getParameterTypes();
                    if (!Modifier.isStatic(builder.getModifiers())
                            && parameters.length == 2
                            && parameters[0] == serverElementClass
                            && !parameters[1].isPrimitive()
                            && builder.getReturnType() != void.class) {
                        Class<?> builderClass = builder.getDeclaringClass();
                        symbols.put(NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_CLASS,
                                builderClass.getName());
                        resolvedClasses.put(NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_CLASS,
                                builderClass);
                        // Store the live name for cache rebinding; executable Method is
                        // reconstructed by discoverExecutableTargets on every startup.
                        symbols.put(NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_METHOD,
                                builder.getName());
                    }
                }
            } catch (Throwable ignored) {
                // A missing/ambiguous builder leaves only Home chips disabled.
            }
        }

        Class<?> flagsClass = uniqueClass(bridge, classLoader,
                "PlayerFeatureFlags(brightnessControlsSupported=");
        if (flagsClass != null) {
            symbols.put(NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CLASS,
                    flagsClass.getName());
            resolvedClasses.put(NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CLASS,
                    flagsClass);
            discoverMomentsFlagFields(bridge, flagsClass, symbols);
        }

        // Player QoL model and event classes. Inner event classes are matched on their
        // generated toString labels, then cross-checked against the shared outer event types.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_THUMBS_INPUT_CLASS, symbols, resolvedClasses,
                "ThumbsButtonsInput(topLevelVideoId=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_TOP_BAR_STATE_CLASS, symbols, resolvedClasses,
                "PlayerTopBarState(isVisible=", ", thumbsButtonsInput=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS, symbols, resolvedClasses,
                "ContentAdvisoryState(videoId=", ", isAdvisoryDisabled=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS, symbols, resolvedClasses,
                "PlayerBrightnessSliderState(value=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS, symbols, resolvedClasses,
                "PlayerBrightnessChangedEvent(newBrightnessValue=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_STARTED_EVENT_CLASS, symbols, resolvedClasses,
                "PlayerStarted(playbackItem=", ", brightnessValue=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_SVOD_EXPERIENCE_CLASS, symbols, resolvedClasses,
                "Svod(skipCreditsType=", ", isSkipCreditsVisible=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS, symbols, resolvedClasses,
                "Interrupter(isPlayFromBeginningButtonVisible=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS, symbols, resolvedClasses,
                "NextEpisodeSeamless(backgroundImageUrl=", ", thumbsButtonsInput=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnSkipCreditsButtonClick(skipCreditsType=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnContinueWatchingClick");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnNextEpisodeButtonClick");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnWatchCreditsButtonClick");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_UI_STATE_CLASS, symbols, resolvedClasses,
                "PlayerUiState(topBarState=", ", eventSink=");

        // The player activity is a public Android component and is not R8-obfuscated.
        putKnownClass(classLoader, PLAYER_ACTIVITY_NAME,
                NetflixRuntimeSymbols.SYM_PLAYER_ACTIVITY_CLASS, symbols, resolvedClasses);
        runGuarded(() -> discoverNetflixActivityTarget(bridge, classLoader, symbols, resolvedClasses));

        discoverCallbackImplementations(bridge, classLoader, symbols, resolvedClasses);

        // Structural-only Android/Compose targets. These do not expose reliable descriptive
        // string constants, so match their superclass and complete member shapes instead.
        runGuarded(() -> discoverComposeSnapshotFactory(bridge, classLoader, symbols, resolvedClasses));
        runGuarded(() -> discoverEpoxySpacingDecorator(bridge, classLoader, symbols, resolvedClasses));

        Class<?> bottomTabInterface = null;
        try {
            bottomTabInterface = Class.forName(BOTTOM_TAB_INTERFACE, false, classLoader);
            symbols.put(NetflixRuntimeSymbols.SYM_BOTTOM_TAB_INTERFACE_CLASS,
                    bottomTabInterface.getName());
            resolvedClasses.put(NetflixRuntimeSymbols.SYM_BOTTOM_TAB_INTERFACE_CLASS,
                    bottomTabInterface);
        } catch (Throwable ignored) {
            // The public interface may be renamed or removed in a future release.
        }
        if (bottomTabInterface != null) {
            discoverBottomTabImplementations(bridge, classLoader, bottomTabInterface,
                    symbols, resolvedClasses);
        }

        Class<?> discoveredFlagsClass = resolvedClasses.get(
                NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CLASS);
        if (discoveredFlagsClass != null) {
            putUniqueClassByMatcher(bridge, classLoader,
                    NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, symbols,
                    resolvedClasses,
                    ClassMatcher.create().methods(MethodsMatcher.create().add(
                            MethodMatcher.create().modifiers(Modifier.PUBLIC)
                                    .returnType(discoveredFlagsClass.getName()).paramTypes())));
        }

        runGuarded(() -> discoverComposeBorderModClass(bridge, classLoader, symbols, resolvedClasses));

        Class<?> resolvedBroker = resolvedClasses.get(
                NetflixRuntimeSymbols.SYM_AD_PLAYGRAPH_BROKER_CLASS);
        if (resolvedBroker != null) {
            runGuarded(() -> discoverAdPlaygraphBreakClass(
                    bridge, classLoader, resolvedBroker, symbols, resolvedClasses));
        }

        return symbols;
    }

    private static Method resolveGenreItemIdentifierMethod(
            DexKitBridge bridge,
            Map<String, String> symbols,
            Map<String, Class<?>> classes,
            ClassLoader classLoader
    ) {
        final String genreItemName =
                "com.netflix.mediaclient.servicemgr.interface_.genre.GenreItem";
        try {
            Class<?> genreItem = Class.forName(genreItemName, false, classLoader);
            String cachedName = symbols.get(
                    NetflixRuntimeSymbols.SYM_GENRE_ITEM_IDENTIFIER_METHOD);
            if (bridge == null) {
                if (cachedName == null || cachedName.isEmpty()) return null;
                Method rebound = null;
                for (Method method : genreItem.getMethods()) {
                    if (!cachedName.equals(method.getName())
                            || method.getParameterTypes().length != 0
                            || method.getReturnType() != String.class) {
                        continue;
                    }
                    if (rebound != null) return null;
                    rebound = method;
                }
                return rebound;
            }

            Class<?> builderClass = classes.get(
                    NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_CLASS);
            String builderMethod = symbols.get(
                    NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_METHOD);
            if (builderClass == null || builderMethod == null) return null;

            List<Class<?>> interfaceGraph = new java.util.ArrayList<>();
            interfaceGraph.add(genreItem);
            for (int i = 0; i < interfaceGraph.size(); i++) {
                for (Class<?> parent : interfaceGraph.get(i).getInterfaces()) {
                    if (!interfaceGraph.contains(parent)) interfaceGraph.add(parent);
                }
            }

            Method resolved = null;
            for (Class<?> declaringInterface : interfaceGraph) {
                if (!declaringInterface.isInterface()) continue;
                var matches = bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create()
                                .declaredClass(declaringInterface.getName())
                                .returnType(String.class.getName())
                                .paramTypes()
                                .callerMethods(MethodsMatcher.create().add(
                                        MethodMatcher.create()
                                                .declaredClass(builderClass.getName())
                                                .name(builderMethod)))));
                if (matches == null) continue;
                for (MethodData data : matches) {
                    Method candidate = data.getMethodInstance(classLoader);
                    if (candidate.getParameterTypes().length != 0
                            || candidate.getReturnType() != String.class
                            || !declaringInterface.isAssignableFrom(candidate.getDeclaringClass())
                            && !candidate.getDeclaringClass().isAssignableFrom(declaringInterface)) {
                        continue;
                    }
                    if (resolved != null && !resolved.equals(candidate)) return null;
                    resolved = candidate;
                }
            }
            return resolved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findUniqueBrokerSkipMethod(
            DexKitBridge bridge, Class<?> broker, Class<?> ingestOwner, ClassLoader classLoader
    ) {
        if (broker == null || ingestOwner == null) return null;
        try {
            var matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(broker.getName())
                            .returnType("void").paramTypes("long", "long")));
            if (matches == null || matches.isEmpty()) return null;

            Method match = null;
            for (MethodData data : matches) {
                boolean usesIngestCoordinator = false;
                List<UsingFieldData> usedFields = data.getUsingFields();
                if (usedFields == null) continue;
                for (UsingFieldData usedField : usedFields) {
                    FieldData field = usedField.getField();
                    if (broker.getName().equals(field.getClassName())
                            && ingestOwner.getName().equals(field.getTypeName())) {
                        usesIngestCoordinator = true;
                        break;
                    }
                }
                if (!usesIngestCoordinator) continue;
                Method candidate = data.getMethodInstance(classLoader);
                if (!isVoidSignature(candidate, long.class, long.class)) continue;
                if (match != null) return null;
                match = candidate;
            }
            return match;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void discoverCallbackImplementations(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Map<String, String> symbols,
            Map<String, Class<?>> resolvedClasses
    ) {
        Class<?> envelope = resolvedClasses.get(
                NetflixRuntimeSymbols.SYM_AD_BREAK_RESULT_ENVELOPE_CLASS);
        if (envelope == null) return;

        // The callback base class has changed package/shape across Netflix releases. Instead
        // of naming it, discover concrete instance methods by the payload contract itself.
        // Only non-static, non-abstract methods declared on concrete classes are accepted.
        try {
            var matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().returnType("void")
                            .paramTypes(envelope.getName())));
            if (matches == null || matches.isEmpty()) return;

            Map<String, Class<?>> candidates = new java.util.TreeMap<>();
            Map<String, Method> callbackMethods = new java.util.TreeMap<>();
            java.util.Set<String> ambiguousOwners = new java.util.HashSet<>();
            for (MethodData data : matches) {
                try {
                    Method callback = data.getMethodInstance(classLoader);
                    Class<?> owner = callback.getDeclaringClass();
                    if (owner == null || owner.isInterface()
                            || Modifier.isAbstract(callback.getModifiers())
                            || Modifier.isStatic(callback.getModifiers())
                            || callback.isBridge() || callback.isSynthetic()
                            || callback.getReturnType() != void.class
                            || !java.util.Arrays.equals(callback.getParameterTypes(),
                                    new Class<?>[]{envelope})) {
                        continue;
                    }
                    String ownerName = owner.getName();
                    if (ambiguousOwners.contains(ownerName)) continue;
                    if (callbackMethods.containsKey(ownerName)) {
                        // An owner with more than one candidate callback method is ambiguous.
                        callbackMethods.remove(ownerName);
                        candidates.remove(ownerName);
                        ambiguousOwners.add(ownerName);
                        continue;
                    }
                    candidates.put(ownerName, owner);
                    callbackMethods.put(ownerName, callback);
                } catch (Throwable ignored) {
                    // One inaccessible candidate must not invalidate other callback targets.
                }
            }

            int index = 0;
            for (Map.Entry<String, Class<?>> entry : candidates.entrySet()) {
                String key = NetflixRuntimeSymbols.SYM_AD_BREAK_CALLBACK_CLASS_PREFIX
                        + index + "Class";
                symbols.put(key, entry.getValue().getName());
                resolvedClasses.put(key, entry.getValue());
                index++;
            }
        } catch (Throwable ignored) {
            // Callback observation is optional; missing evidence leaves it disabled.
        }
    }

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

    private static void discoverExecutableTargets(
            DexKitBridge bridge,
            Map<String, String> symbols,
            Map<String, Class<?>> classes,
            Method vodIngestMethod,
            Map<String, Method> methods,
            Map<String, Field> fields,
            Map<String, Constructor<?>> constructors,
            ClassLoader classLoader
    ) {
        if (vodIngestMethod != null) {
            methods.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD, vodIngestMethod);
        }

        // Resolve DEPP's element accessors, section logging metadata and filter entry point
        // from the live element/container contracts. Missing or ambiguous members remain
        // absent, so the corresponding declutter funnel fails closed.
        runGuarded(() -> discoverDeppTargets(bridge, classLoader, classes, symbols, methods, fields));

        runGuarded(() -> {
            Class<?> advertsClass = vodIngestMethod == null
                    ? null : vodIngestMethod.getParameterTypes()[1];
            Field advertsList = advertsClass == null ? null : findAdBreaksListField(advertsClass);
            if (advertsClass != null) {
                symbols.put("vodAdvertsClass", advertsClass.getName());
                classes.put("vodAdvertsClass", advertsClass);
            }
            putField(symbols, fields, "vodAdBreaksField", advertsList);

            Class<?> vodBreakClass = advertsList != null
                    ? extractFirstTypeArg(safeGenericType(advertsList)) : null;
            if (vodBreakClass != null && vodBreakClass != Object.class) {
                symbols.put("vodAdBreakClass", vodBreakClass.getName());
                classes.put("vodAdBreakClass", vodBreakClass);
            }

            Class<?> playgraphBreakClass = classes.get("adPlaygraphBreakClass");
            if (playgraphBreakClass != null) {
                bindAdPlaygraphBreakFields(playgraphBreakClass, symbols, fields);
            }
            Class<?> breakClass = vodBreakClass != null ? vodBreakClass : playgraphBreakClass;
            if (breakClass != null) {
                putField(symbols, fields, "vodAdBreakLocationField",
                        findSemanticField(breakClass, "locationMs", long.class,
                                findUniqueField(breakClass, long.class)));
                putField(symbols, fields, "vodAdBreakPrerollField",
                        findSemanticField(breakClass, "isPreroll", boolean.class,
                                findUniqueField(breakClass, boolean.class)));
                putField(symbols, fields, "vodAdBreakAdsField",
                        findSemanticField(breakClass, "ads", List.class,
                                findUniqueListField(breakClass)));
            }
        });

        runGuarded(() -> {
            Class<?> callbackEnvelope = classes.get(
                    NetflixRuntimeSymbols.SYM_AD_BREAK_RESULT_ENVELOPE_CLASS);
            if (callbackEnvelope != null) {
                for (Map.Entry<String, Class<?>> entry : classes.entrySet()) {
                    String classKey = entry.getKey();
                    if (!classKey.startsWith(
                            NetflixRuntimeSymbols.SYM_AD_BREAK_CALLBACK_CLASS_PREFIX)
                            || !classKey.endsWith("Class")) {
                        continue;
                    }
                    String suffix = classKey.substring(
                            NetflixRuntimeSymbols.SYM_AD_BREAK_CALLBACK_CLASS_PREFIX.length(),
                            classKey.length() - "Class".length());
                    Method callback = findUniqueDeclaredMethod(entry.getValue(), method -> {
                        Class<?>[] parameters = method.getParameterTypes();
                        return method.getReturnType() == void.class
                                && parameters.length == 1 && parameters[0] == callbackEnvelope;
                    });
                    putMethod(symbols, methods, "adBreakCallbackMethod" + suffix, callback);
                }
            }
        });

        runGuarded(() -> {
            Class<?> pauseEvent = classes.get(NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS);
            if (pauseEvent != null) {
                Constructor<?> pauseCtor = findUniquePayloadConstructor(pauseEvent);
                if (pauseCtor != null) {
                    constructors.put("pauseAdEventConstructor", pauseCtor);
                    pauseCtor.setAccessible(true);
                    symbols.put("pauseAdEventConstructor", pauseCtor.getName());
                    Field payloadField = findUniqueField(
                            pauseEvent, field -> field.getType() == pauseCtor.getParameterTypes()[0]);
                    putField(symbols, fields, "pauseAdPayloadField", payloadField);
                }
            }
        });

        runGuarded(() -> {
            Class<?> broker = classes.get(NetflixRuntimeSymbols.SYM_AD_PLAYGRAPH_BROKER_CLASS);
            if (broker != null) {
                putMethod(symbols, methods, "adPlaygraphAddBreaksMethod",
                        findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, List.class)));
                putMethod(symbols, methods, "adPlaygraphRemoveBreaksMethod",
                        findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, long.class, java.util.ArrayList.class)));
                putMethod(symbols, methods, "adPlaygraphSkipToIndexMethod",
                        findUniqueDeclaredMethod(broker, m -> isVoidSignature(m, int.class, long.class, long.class)));
                Class<?> ingestOwner = classes.get(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS);
                String cachedSkipMethod = symbols.get("adPlaygraphSkipBreakMethod");
                Method skipBreak = bridge == null
                        ? findUniqueDeclaredMethod(broker, method ->
                                cachedSkipMethod != null
                                        && cachedSkipMethod.equals(method.getName())
                                        && isVoidSignature(method, long.class, long.class))
                        : findUniqueBrokerSkipMethod(bridge, broker, ingestOwner, classLoader);
                putMethod(symbols, methods, "adPlaygraphSkipBreakMethod", skipBreak);
            }
        });

        // Hawkins Compose and Android View color resolvers.
        runGuarded(() -> {
            Class<?> hawkinsColor = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS);
            Method composeColor = resolveHawkinsComposeColorMethod(hawkinsColor);
            putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_METHOD, composeColor);
            Class<?> composerClass = composeColor == null ? null : composeColor.getParameterTypes()[1];
            if (composerClass != null) {
                classes.put("composeComposerClass", composerClass);
            }

            Class<?> hawkinsColorMap = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_MAP_CLASS);
            if (hawkinsColorMap != null && composerClass != null) {
                String cachedMapMethod = symbols.get(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_MAP_METHOD);
                Method colorMapMethod = findUniqueDeclaredMethod(hawkinsColorMap, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return (cachedMapMethod == null || cachedMapMethod.equals(m.getName()))
                            && Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() != void.class && !m.getReturnType().isPrimitive()
                            && p.length == 3 && !p[0].isPrimitive()
                            && p[1] == composerClass && p[2] == int.class;
                });
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_MAP_METHOD, colorMapMethod);
            }

            Class<?> composeTokenColor = composeColor == null ? null : composeColor.getParameterTypes()[0];
            Class<?> viewColor = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_CLASS);
            Method singleColor = resolveHawkinsViewSingleColor(viewColor, composeTokenColor);
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, singleColor);
            Class<?> tokenColor = singleColor != null
                    ? singleColor.getParameterTypes()[0] : composeTokenColor;
            if (tokenColor != null) classes.put("hawkinsTokenColorClass", tokenColor);
            Method multiColor = resolveHawkinsViewMultiColor(viewColor, tokenColor);
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, multiColor);
            if (multiColor != null) {
                classes.put("hawkinsAppearanceClass", multiColor.getParameterTypes()[1]);
            }
        });

        // Hawkins dimensions.
        runGuarded(() -> {
            Class<?> dimenClass = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_DIMEN_CLASS);
            Method viewDimen = findUniqueDeclaredMethod(dimenClass, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == float.class
                        && p.length == 1 && !p[0].isPrimitive();
            });
            putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_HAWKINS_DIMEN_VIEW_METHOD, viewDimen);
            if (viewDimen != null) classes.put("hawkinsTokenDimenClass", viewDimen.getParameterTypes()[0]);
            Class<?> dimenToken = viewDimen == null ? null : viewDimen.getParameterTypes()[0];
            Method composeDimen = findUniqueDeclaredMethod(dimenClass, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == float.class
                        && p.length == 2 && p[0] == dimenToken && p[1].isInterface();
            });
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, composeDimen);
        });

        // Typography resolvers are keyed by their discovered return/parameter classes.
        runGuarded(() -> {
            Class<?> textStyle = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_CLASS);
            Class<?> hawkinsTypo = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_TYPOGRAPHY_CLASS);
            Method composeTypo = findUniqueDeclaredMethod(hawkinsTypo, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == textStyle
                        && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
            });
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_HAWKINS_TYPOGRAPHY_METHOD, composeTypo);
            Class<?> viewTypo = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS);
            Method applyViewTypo = findUniqueDeclaredMethod(viewTypo, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == void.class
                        && p.length == 2 && android.view.View.class.isAssignableFrom(p[0])
                        && !p[1].isPrimitive();
            });
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, applyViewTypo);

            // Compose TextStyle copy and its SpanStyle/ParagraphStyle fields.
            if (textStyle != null) {
                Class<?> spanStyleClass = classes.get("composeSpanStyleClass");
                Class<?> paraStyleClass = classes.get("composeParagraphStyleClass");
                Field spanField = spanStyleClass != null
                        ? findUniqueField(textStyle, f -> f.getType() == spanStyleClass)
                        : null;
                if (spanField == null) {
                    spanField = findUniqueField(textStyle,
                            f -> f.getType().getName().endsWith(".SpanStyle"));
                }
                Field paragraphField = paraStyleClass != null
                        ? findUniqueField(textStyle, f -> f.getType() == paraStyleClass)
                        : null;
                if (paragraphField == null) {
                    paragraphField = findUniqueField(textStyle,
                            f -> f.getType().getName().endsWith(".ParagraphStyle"));
                }
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD,
                        spanField);
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD,
                        paragraphField);
                if (spanField != null) {
                    putField(symbols, fields, "composeSpanFontSizeField",
                            findUniqueField(spanField.getType(), long.class));
                    putField(symbols, fields, "composeSpanFontWeightField",
                            findUniqueField(spanField.getType(), f -> {
                                Class<?> fw = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_FONT_WEIGHT_CLASS);
                                return fw != null && f.getType() == fw;
                            }));
                }
                if (paragraphField != null) {
                    putField(symbols, fields, "composeParagraphLineHeightField",
                            findUniqueField(paragraphField.getType(), long.class));
                }
                Class<?> fontWeight = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_FONT_WEIGHT_CLASS);
                Class<?> fontFamily = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_FONT_FAMILY_CLASS);
                Method copy = findUniqueDeclaredMethod(textStyle, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == textStyle
                            && p.length >= 5 && p[0] == textStyle && p[1] == long.class
                            && p[2] == long.class && containsType(p, fontWeight)
                            && containsType(p, fontFamily);
                });
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, copy);
            }

            Class<?> fontWeight = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_FONT_WEIGHT_CLASS);
            putField(symbols, fields, NetflixRuntimeSymbols.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD,
                    findUniqueField(fontWeight, int.class));
            putConstructor(symbols, constructors, "composeFontWeightConstructor",
                    findUniqueConstructor(fontWeight,
                            p -> java.util.Arrays.equals(p, new Class<?>[]{int.class})));
        });

        // Compose snapshot state factory and getter/setter.
        runGuarded(() -> {
            Class<?> snapshotFactory = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS);
            if (snapshotFactory != null) {
                String cachedFactoryMethod = symbols.get(
                        NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD);
                Method createState = null;
                if (cachedFactoryMethod != null && !cachedFactoryMethod.isEmpty()) {
                    Method direct = safeGetDeclaredMethod(snapshotFactory, cachedFactoryMethod, Object.class);
                    if (direct != null && Modifier.isStatic(direct.getModifiers())
                            && direct.getReturnType() != void.class
                            && !direct.getReturnType().isPrimitive()) {
                        createState = direct;
                    }
                }
                if (createState == null) {
                    createState = findUniqueDeclaredMethod(snapshotFactory, m -> {
                        Class<?>[] p = m.getParameterTypes();
                        return Modifier.isStatic(m.getModifiers()) && p.length == 1
                                && p[0] == Object.class
                                && m.getReturnType().getName().endsWith("ParcelableSnapshotMutableState");
                    });
                }
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, createState);
            }
            Class<?> snapshotState = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_CLASS);
            if (snapshotState != null) {
                Method getter = findUniqueDeclaredMethod(snapshotState, m -> {
                    return m.getReturnType() == Object.class && m.getParameterTypes().length == 0
                            && !"clone".equals(m.getName());
                });
                Method setter = findUniqueDeclaredMethod(snapshotState, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return m.getReturnType() == void.class && p.length == 1 && p[0] == Object.class;
                });
                putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, getter);
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD, setter);
            }
        });

        // Compose corner conversion and its scalar state.
        runGuarded(() -> {
            Class<?> corner = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_CORNER_CLASS);
            if (corner != null) {
                Method toPx = findUniqueDeclaredMethod(corner, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return m.getReturnType() == float.class && p.length == 2
                            && p[0] == long.class && !p[1].isPrimitive();
                });
                putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_COMPOSE_CORNER_METHOD, toPx);
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_COMPOSE_CORNER_DP_FIELD,
                        findUniqueField(corner, float.class));
            }
        });

        // ViewOutlineProvider fields used to retain the original shape while scaling corners.
        runGuarded(() -> {
            Class<?> outlineProvider = classes.get(NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_PROVIDER_CLASS);
            if (outlineProvider != null) {
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_RADIUS_FIELD,
                        findUniqueField(outlineProvider, int.class));
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD,
                        findUniqueField(outlineProvider, boolean.class));
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD,
                        findUniqueField(outlineProvider, android.graphics.Rect.class));
            }
        });

        // UI declutter's BottomTab interface contract is stable even when implementations are
        // obfuscated. The enabled-visibility method is uniquely zero-argument abstract boolean.
        runGuarded(() -> {
            Class<?> bottomTab = classes.get(
                    NetflixRuntimeSymbols.SYM_BOTTOM_TAB_INTERFACE_CLASS);
            if (bottomTab != null) {
                Method visible = resolveBottomTabVisibilityMethod(bottomTab);
                putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_BOTTOM_TAB_VISIBLE_METHOD, visible);
            }
        });

        // This Netflix build constructs PlayerFeatureFlags directly. Intercept its constructor
        // rather than assuming a no-argument builder exists; the first 12 and final 7
        // parameters are booleans, with two identical reference parameters between them.
        runGuarded(() -> {
            Class<?> flags = classes.get(NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CLASS);
            if (flags != null) {
                putField(symbols, fields, NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD,
                        findNamedField(flags, symbols.get(
                                NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD), boolean.class));
                putField(symbols, fields,
                        NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD,
                        findNamedField(flags, symbols.get(
                                NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD), boolean.class));
                Constructor<?> flagsConstructor = findUniqueDeclaredConstructor(
                        flags, NetflixRuntimeDiscovery::isPlayerFeatureFlagsConstructor);
                putConstructor(symbols, constructors,
                        NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_CONSTRUCTOR, flagsConstructor);
            }
        });

        // Rebind the Home category builder by structure. Its first parameter is the live
        // server-element class and its second parameter is the current Home state object.
        runGuarded(() -> {
            Class<?> contentBarBuilder = classes.get(
                    NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_CLASS);
            Class<?> serverElement = classes.get(
                    NetflixRuntimeSymbols.SYM_PINOT_SERVER_ELEMENT_CLASS);
            if (contentBarBuilder != null && serverElement != null) {
                Method builder = findUniqueDeclaredMethod(contentBarBuilder, method -> {
                    Class<?>[] parameters = method.getParameterTypes();
                    return !Modifier.isStatic(method.getModifiers())
                            && parameters.length == 2
                            && parameters[0] == serverElement
                            && !parameters[1].isPrimitive()
                            && method.getReturnType() != void.class;
                });
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_CONTENT_BAR_BUILDER_METHOD, builder);
            }

            // GenreItem has multiple String accessors in this release. Resolve the genre-ID
            // accessor as the unique String-returning method invoked by the discovered Home chip
            // builder, rather than assuming a source-level method name or picking by return type.
            Method genreIdentifier = resolveGenreItemIdentifierMethod(
                    bridge, symbols, classes, classLoader);
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_GENRE_ITEM_IDENTIFIER_METHOD, genreIdentifier);
        });

        // Compose shape/border/spacing constructors and methods.
        runGuarded(() -> {
            Class<?> shapeFactory = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_SHAPE_FACTORY_CLASS);
            if (shapeFactory != null) {
                Method roundedAll = findUniqueDeclaredMethod(shapeFactory, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return Modifier.isStatic(m.getModifiers()) && p.length == 1
                            && p[0] == float.class
                            && !m.getReturnType().isPrimitive() && m.getReturnType() != void.class;
                });
                Method roundedEach = findUniqueDeclaredMethod(shapeFactory, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return Modifier.isStatic(m.getModifiers()) && p.length == 4
                            && p[0] == float.class && p[1] == float.class
                            && p[2] == float.class && p[3] == float.class
                            && !m.getReturnType().isPrimitive() && m.getReturnType() != void.class;
                });
                putMethod(symbols, methods, "composeShapeRoundedAllMethod", roundedAll);
                putMethod(symbols, methods, "composeShapeRoundedEachMethod", roundedEach);
            }

            Class<?> borderNode = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_NODE_CLASS);
            if (borderNode != null) {
                Constructor<?> ctor = findUniqueConstructor(borderNode, p ->
                        p.length == 3 && p[0] == float.class
                                && !p[1].isPrimitive() && !p[2].isPrimitive());
                putConstructor(symbols, constructors, "composeBorderNodeConstructor", ctor);
                if (ctor != null) {
                    Class<?> brush = ctor.getParameterTypes()[1];
                    Class<?> shape = ctor.getParameterTypes()[2];
                    Class<?> borderFactory = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_MOD_CLASS);
                    Method borderBrush = findUniqueDeclaredMethod(borderFactory, m -> {
                        Class<?>[] p = m.getParameterTypes();
                        return Modifier.isStatic(m.getModifiers()) && p.length == 4
                                && p[0] == float.class && p[2] == brush && p[3] == shape;
                    });
                    Method borderColor = findUniqueDeclaredMethod(borderFactory, m -> {
                        Class<?>[] p = m.getParameterTypes();
                        return Modifier.isStatic(m.getModifiers()) && p.length == 4
                                && p[0] == float.class && p[1] == long.class && p[3] == shape;
                    });
                    putMethod(symbols, methods, "composeBorderModifierBrushMethod", borderBrush);
                    putMethod(symbols, methods, "composeBorderModifierColorMethod", borderColor);
                }
            }

            Class<?> strokeFactory = classes.get(
                    NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS);
            Method strokeFactoryMethod = findUniqueDeclaredMethod(strokeFactory, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && p.length == 2
                        && ((p[0] == float.class && p[1] == long.class)
                                || (p[0] == long.class && p[1] == float.class));
            });
            putMethod(symbols, methods, "composeBorderStrokeFactoryMethod", strokeFactoryMethod);

            Class<?> spacedBy = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_SPACED_BY_CLASS);
            putConstructor(symbols, constructors, "composeSpacedByConstructor",
                    findUniqueConstructor(spacedBy, p -> p.length == 3
                            && p[0] == float.class && p[1] == boolean.class && !p[2].isPrimitive()));
            Class<?> paddingElement = classes.get(
                    NetflixRuntimeSymbols.SYM_COMPOSE_PADDING_ELEMENT_CLASS);
            putConstructor(symbols, constructors, "composePaddingElementConstructor",
                    findUniqueConstructor(paddingElement, p -> p.length == 6
                            && p[0] == float.class && p[1] == float.class
                            && p[2] == float.class && p[3] == float.class
                            && p[4] == boolean.class && !p[5].isPrimitive()));
            Class<?> paddingValues = classes.get(
                    NetflixRuntimeSymbols.SYM_COMPOSE_PADDING_VALUES_CLASS);
            putConstructor(symbols, constructors, "composePaddingValuesConstructor",
                    findUniqueConstructor(paddingValues, p -> p.length == 4
                            && p[0] == float.class && p[1] == float.class
                            && p[2] == float.class && p[3] == float.class));
        });

        // ViewOutlineProvider, Netflix widgets, Epoxy, and player hooks.
        runGuarded(() -> {
            Class<?> mappedOutlineProvider = classes.get(NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_PROVIDER_CLASS);
            putMethod(symbols, methods, "viewOutlineGetOutlineMethod",
                    findUniqueDeclaredMethod(mappedOutlineProvider, m -> m.getReturnType() == void.class
                            && java.util.Arrays.equals(m.getParameterTypes(),
                                    new Class<?>[]{android.view.View.class, android.graphics.Outline.class})));

            Class<?> buttonView = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_VIEW_CLASS);
            Class<?> buttonAttrs = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_ATTRS_CLASS);
            Class<?> buttonOutline = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_OUTLINE_CLASS);
            if (buttonOutline != null && buttonView != null) {
                putField(symbols, fields, "netflixButtonOutlineViewField",
                        findUniqueField(buttonOutline, f -> f.getType() == buttonView));
                putField(symbols, fields, "netflixButtonOutlineRectField",
                        findUniqueField(buttonOutline, android.graphics.Rect.class));
                putMethod(symbols, methods, "netflixButtonOutlineGetOutlineMethod",
                        findUniqueDeclaredMethod(buttonOutline, m -> m.getReturnType() == void.class
                                && java.util.Arrays.equals(m.getParameterTypes(),
                                        new Class<?>[]{android.view.View.class, android.graphics.Outline.class})));
            }
            if (buttonView != null && buttonAttrs != null) {
                putField(symbols, fields, "netflixButtonAttributesField",
                        findUniqueField(buttonView, f -> f.getType() == buttonAttrs));
                putMethod(symbols, methods, "netflixButtonSetAttributesMethod",
                        findUniqueDeclaredMethod(buttonView, m -> m.getReturnType() == void.class
                                && containsType(m.getParameterTypes(), buttonAttrs)));
                putField(symbols, fields, "netflixButtonCornerRadiusField",
                        findUniqueField(buttonAttrs, int.class));
                putField(symbols, fields, "netflixButtonBorderlessField",
                        findUniqueField(buttonAttrs, boolean.class));
            }

            Class<?> cardOutline = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_CARD_OUTLINE_CLASS);
            putField(symbols, fields, "netflixCardOutlineRadiusField",
                    findUniqueField(cardOutline, int.class));
            putMethod(symbols, methods, "netflixCardOutlineGetOutlineMethod",
                    findUniqueDeclaredMethod(cardOutline, m -> m.getReturnType() == void.class
                            && java.util.Arrays.equals(m.getParameterTypes(),
                                    new Class<?>[]{android.view.View.class, android.graphics.Outline.class})));

            Class<?> buttonDrawable = classes.get(
                    NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS);
            if (buttonDrawable != null && buttonAttrs != null) {
                putConstructor(symbols, constructors, "netflixButtonDrawableConstructor",
                        findUniqueConstructor(buttonDrawable,
                                p -> java.util.Arrays.equals(p, new Class<?>[]{buttonAttrs})));
            }

            Class<?> imageBorder = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_IMAGE_BORDER_CLASS);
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

            // Cross-ClassLoader safe RecyclerView parameter matching by class name.
            Class<?> epoxy = classes.get(NetflixRuntimeSymbols.SYM_EPOXY_SPACING_DECORATOR_CLASS);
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

            Class<?> videoSurface = classes.get(NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_SURFACE_CLASS);
            putMethod(symbols, methods, "playerVideoSurfaceOnAttachedMethod",
                    findUniqueDeclaredMethod(videoSurface, m ->
                            "onAttachedToWindow".equals(m.getName())
                                    && m.getReturnType() == void.class
                                    && m.getParameterTypes().length == 0));
            Class<?> videoCanvas = classes.get(NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_CANVAS_CLASS);
            putConstructor(symbols, constructors, "playerVideoCanvasConstructor",
                    findUniqueConstructor(videoCanvas, p -> java.util.Arrays.equals(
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

            Class<?> netflixTextView = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_TEXT_VIEW_CLASS);
            putConstructor(symbols, constructors, "netflixTextViewConstructor",
                    findUniqueConstructor(netflixTextView, p -> java.util.Arrays.equals(p,
                            new Class<?>[]{android.content.Context.class, android.util.AttributeSet.class,
                                    int.class})));
        });

        // Playback ABR & live telemetry boundary (Media3/ExoPlayer + NetflixDashChunkSource).
        runGuarded(() -> discoverAbrTargets(bridge, classLoader, classes, symbols, methods, fields));

        // Forced-narrative subtitle suppression boundary (Media3/ExoPlayer TrackSelector + SubtitleMetadata).
        runGuarded(() -> discoverForcedSubtitleTargets(
                bridge, classLoader, classes, symbols, methods, fields));
    }

    private static void discoverAbrTargets(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Map<String, Class<?>> classes,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        Class<?> dashChunkSource = classes.get(NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_CLASS);
        if (dashChunkSource == null && bridge != null) {
            putUniqueClassByStrings(bridge, classLoader,
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_CLASS, symbols, classes,
                    "samurai-req-wall", "nflx://dummy");
            dashChunkSource = classes.get(NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_CLASS);
        }
        if (dashChunkSource == null) {
            return;
        }

        Class<?> formatClass = classes.get(NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS);
        if (formatClass == null && bridge != null) {
            putUniqueClassByStrings(bridge, classLoader,
                    NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS, symbols, classes,
                    "Format(", ", mimeType=", ", bitrate=");
            formatClass = classes.get(NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS);
        }

        // Unique public final int trackType field on NetflixDashChunkSource (1=audio, 2=video, 3=text).
        Field trackTypeField = findUniqueField(dashChunkSource, f -> {
            int mod = f.getModifiers();
            return !f.isSynthetic() && !Modifier.isStatic(mod)
                    && Modifier.isPublic(mod) && Modifier.isFinal(mod)
                    && f.getType() == int.class;
        });
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_TRACK_TYPE_FIELD, trackTypeField);

        // Unique virtual (Object, long, List, Object) -> void getNextChunk method.
        Method getNextChunk = findUniqueDeclaredMethod(dashChunkSource, m -> {
            if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())
                    || m.getReturnType() != void.class) {
                return false;
            }
            Class<?>[] p = m.getParameterTypes();
            return p.length == 4
                    && !p[0].isPrimitive()
                    && p[1] == long.class
                    && p[2] == List.class
                    && !p[3].isPrimitive();
        });
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_GET_NEXT_CHUNK_METHOD, getNextChunk);

        // applyBitrateCap(int) -> void & Format.bitrate (int field used by applyBitrateCap).
        final Class<?> resolvedDashChunkSource = dashChunkSource;
        final Class<?> resolvedFormatClass = formatClass;
        runGuarded(() -> discoverAbrBitrateCapAndFormatTargets(
                bridge, classLoader, resolvedDashChunkSource, resolvedFormatClass, symbols, methods, fields));

        // updateTrackSelection(ExoTrackSelection) -> void, ExoTrackSelection, TrackSelection,
        // BaseTrackSelection, and all ExoTrackSelection / TrackSelection methods.
        runGuarded(() -> discoverAbrTrackSelectionTargets(
                bridge, classLoader, resolvedDashChunkSource, resolvedFormatClass, classes, symbols, methods, fields));

        // BandwidthMeter interface, getBitrateEstimate() -> long, and field on NetflixDashChunkSource.
        runGuarded(() -> discoverAbrBandwidthMeterTargets(
                bridge, classLoader, resolvedDashChunkSource, classes, symbols, methods, fields));

        // Optional fail-open telemetry helpers: DashManifest.dynamic and BufferTracker.
        runGuarded(() -> discoverAbrManifestDynamicTarget(
                resolvedDashChunkSource, symbols, fields));
        runGuarded(() -> discoverAbrBufferTrackerTarget(
                bridge, resolvedDashChunkSource, getNextChunk, symbols, methods, fields));
    }

    private static void discoverAbrBitrateCapAndFormatTargets(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Class<?> dashChunkSource,
            Class<?> formatClass,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        if (bridge == null) {
            Method cachedCap = findNamedDeclaredMethod(
                    dashChunkSource,
                    symbols.get(NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_APPLY_BITRATE_CAP_METHOD),
                    int.class);
            if (cachedCap != null
                    && !Modifier.isStatic(cachedCap.getModifiers())
                    && cachedCap.getReturnType() == void.class) {
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_APPLY_BITRATE_CAP_METHOD, cachedCap);
            }
            if (formatClass != null) {
                Field cachedBitrate = findNamedField(
                        formatClass,
                        symbols.get(NetflixRuntimeSymbols.SYM_EXO_FORMAT_BITRATE_FIELD),
                        int.class);
                putField(symbols, fields,
                        NetflixRuntimeSymbols.SYM_EXO_FORMAT_BITRATE_FIELD, cachedBitrate);
                Method cachedToLog = findNamedDeclaredMethod(
                        formatClass,
                        symbols.get(NetflixRuntimeSymbols.SYM_EXO_FORMAT_TO_LOG_STRING_METHOD),
                        formatClass);
                if (cachedToLog != null
                        && Modifier.isStatic(cachedToLog.getModifiers())
                        && cachedToLog.getReturnType() == String.class) {
                    putMethod(symbols, methods,
                            NetflixRuntimeSymbols.SYM_EXO_FORMAT_TO_LOG_STRING_METHOD, cachedToLog);
                }
            }
            return;
        }

        MethodData applyCapData = null;
        try {
            MethodDataList intVoidMethods = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create()
                            .declaredClass(dashChunkSource.getName())
                            .returnType("void")
                            .paramTypes("int")));
            if (intVoidMethods != null && !intVoidMethods.isEmpty()) {
                List<MethodData> nonStatic = new ArrayList<>();
                List<MethodData> with24hConst = new ArrayList<>();
                for (MethodData md : intVoidMethods) {
                    if (md.isConstructor() || md.isStaticInitializer()
                            || Modifier.isStatic(md.getModifiers())
                            || Modifier.isAbstract(md.getModifiers())) {
                        continue;
                    }
                    nonStatic.add(md);
                    List<UsingNumberData> nums = md.getUsingNumbers();
                    if (nums != null) {
                        for (UsingNumberData num : nums) {
                            if (num.longValue() == BITRATE_CAP_EXCLUSION_MS
                                    || num.intValue() == (int) BITRATE_CAP_EXCLUSION_MS) {
                                with24hConst.add(md);
                                break;
                            }
                        }
                    }
                }
                if (with24hConst.size() == 1) {
                    applyCapData = with24hConst.get(0);
                } else if (with24hConst.isEmpty() && nonStatic.size() == 1) {
                    applyCapData = nonStatic.get(0);
                }
            }
        } catch (Throwable ignored) {
            applyCapData = null;
        }

        if (applyCapData != null) {
            try {
                Method applyCap = applyCapData.getMethodInstance(classLoader);
                if (applyCap != null && !applyCap.isBridge() && !applyCap.isSynthetic()
                        && applyCap.getReturnType() == void.class) {
                    applyCap.setAccessible(true);
                    putMethod(symbols, methods,
                            NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_APPLY_BITRATE_CAP_METHOD,
                            applyCap);
                }
            } catch (Throwable ignored) {
                // Fail closed for applyBitrateCap.
            }

            if (formatClass != null) {
                try {
                    Set<String> formatIntFields = new LinkedHashSet<>();
                    List<UsingFieldData> usedFields = applyCapData.getUsingFields();
                    if (usedFields != null) {
                        for (UsingFieldData ufd : usedFields) {
                            FieldData fd = ufd.getField();
                            if (fd != null
                                    && formatClass.getName().equals(fd.getDeclaredClassName())
                                    && "int".equals(fd.getTypeName())) {
                                formatIntFields.add(fd.getName());
                            }
                        }
                    }
                    if (formatIntFields.size() == 1) {
                        Field bitrateField = findNamedField(
                                formatClass, formatIntFields.iterator().next(), int.class);
                        putField(symbols, fields,
                                NetflixRuntimeSymbols.SYM_EXO_FORMAT_BITRATE_FIELD, bitrateField);
                    }
                } catch (Throwable ignored) {
                    // Fail closed for Format.bitrate.
                }
            }
        }

        if (formatClass != null) {
            try {
                MethodDataList toLogMatches = bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create()
                                .declaredClass(formatClass.getName())
                                .modifiers(Modifier.STATIC)
                                .returnType(String.class.getName())
                                .paramTypes(formatClass.getName())
                                .usingStrings(", mimeType=", ", bitrate=", ", res=")));
                if (toLogMatches != null && toLogMatches.size() == 1) {
                    Method toLog = toLogMatches.get(0).getMethodInstance(classLoader);
                    if (toLog != null && !toLog.isBridge() && !toLog.isSynthetic()
                            && Modifier.isStatic(toLog.getModifiers())
                            && toLog.getReturnType() == String.class) {
                        toLog.setAccessible(true);
                        putMethod(symbols, methods,
                                NetflixRuntimeSymbols.SYM_EXO_FORMAT_TO_LOG_STRING_METHOD, toLog);
                    }
                }
            } catch (Throwable ignored) {
                // Optional Format.toLogString metadata helper.
            }
        }
    }

    private static void discoverAbrTrackSelectionTargets(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Class<?> dashChunkSource,
            Class<?> formatClass,
            Map<String, Class<?>> classes,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        Method updateTrackSelection = null;
        Method updateSelectedTrack = null;
        for (Method m : safeDeclaredMethods(dashChunkSource)) {
            if (m.isBridge() || m.isSynthetic()
                    || Modifier.isStatic(m.getModifiers())
                    || Modifier.isAbstract(m.getModifiers())
                    || m.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params;
            try {
                params = m.getParameterTypes();
            } catch (Throwable ignored) {
                continue;
            }
            if (params.length != 1 || !params[0].isInterface()) {
                continue;
            }
            Method updateCandidate = findUniqueDeclaredMethod(params[0], im -> {
                if (Modifier.isStatic(im.getModifiers()) || im.getReturnType() != void.class) {
                    return false;
                }
                Class<?>[] ip = im.getParameterTypes();
                return ip.length == 5
                        && ip[0] == long.class
                        && ip[1] == long.class
                        && ip[2] == long.class
                        && ip[3] == List.class
                        && ip[4].isArray()
                        && !ip[4].getComponentType().isPrimitive();
            });
            if (updateCandidate == null) {
                continue;
            }
            if (updateTrackSelection != null) {
                updateTrackSelection = null;
                updateSelectedTrack = null;
                break;
            }
            updateTrackSelection = m;
            updateSelectedTrack = updateCandidate;
        }
        if (updateTrackSelection == null || updateSelectedTrack == null) {
            return;
        }

        try {
            updateTrackSelection.setAccessible(true);
            updateSelectedTrack.setAccessible(true);
        } catch (Throwable ignored) {
            return;
        }

        Class<?> exoTrackSelection = updateTrackSelection.getParameterTypes()[0];
        putClass(symbols, classes,
                NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_CLASS, exoTrackSelection);
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_UPDATE_TRACK_SELECTION_METHOD,
                updateTrackSelection);
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_UPDATE_METHOD,
                updateSelectedTrack);

        Field trackSelectionField = findUniqueField(dashChunkSource, f ->
                !f.isSynthetic() && !Modifier.isStatic(f.getModifiers())
                        && f.getType() == exoTrackSelection);
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_TRACK_SELECTION_FIELD,
                trackSelectionField);

        Class<?>[] superIfaces = safeGetInterfaces(exoTrackSelection);
        Class<?> trackSelection = superIfaces.length == 1 ? superIfaces[0] : null;
        if (trackSelection != null) {
            putClass(symbols, classes,
                    NetflixRuntimeSymbols.SYM_TRACK_SELECTION_CLASS, trackSelection);
            Method lengthMethod = findUniqueDeclaredMethod(trackSelection, m ->
                    !Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == int.class
                            && m.getParameterTypes().length == 0);
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_TRACK_SELECTION_LENGTH_METHOD, lengthMethod);

            if (formatClass != null) {
                Method getFormatMethod = findUniqueDeclaredMethod(trackSelection, m -> {
                    Class<?>[] p = m.getParameterTypes();
                    return !Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == formatClass
                            && p.length == 1 && p[0] == int.class;
                });
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_TRACK_SELECTION_GET_FORMAT_METHOD, getFormatMethod);
            }
        }

        Method getSelectedFormat = null;
        if (formatClass != null) {
            getSelectedFormat = findUniqueDeclaredMethod(exoTrackSelection, m ->
                    !Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == formatClass
                            && m.getParameterTypes().length == 0);
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_FORMAT_METHOD,
                    getSelectedFormat);
        }

        // evaluateQueueSize: (List) -> int (R8-trimmed in Netflix 9.95/9.96) or (long, List) -> int.
        Method evaluateQueueSize = findUniqueDeclaredMethod(exoTrackSelection, m -> {
            Class<?>[] p = m.getParameterTypes();
            return !Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == int.class
                    && p.length == 1 && p[0] == List.class;
        });
        if (evaluateQueueSize == null) {
            evaluateQueueSize = findUniqueDeclaredMethod(exoTrackSelection, m -> {
                Class<?>[] p = m.getParameterTypes();
                return !Modifier.isStatic(m.getModifiers())
                        && m.getReturnType() == int.class
                        && p.length == 2 && p[0] == long.class && p[1] == List.class;
            });
        }
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_EVALUATE_QUEUE_SIZE_METHOD,
                evaluateQueueSize);

        // shouldCancelChunkLoad: (long, Chunk, List) -> boolean.
        Method shouldCancelLoad = findUniqueDeclaredMethod(exoTrackSelection, m -> {
            Class<?>[] p = m.getParameterTypes();
            return !Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == boolean.class
                    && p.length == 3
                    && p[0] == long.class
                    && !p[1].isPrimitive()
                    && p[2] == List.class;
        });
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_SHOULD_CANCEL_LOAD_METHOD,
                shouldCancelLoad);

        // BaseTrackSelection (unique abstract class implementing ExoTrackSelection).
        Class<?> baseTrackSelection = classes.get(NetflixRuntimeSymbols.SYM_BASE_TRACK_SELECTION_CLASS);
        if (baseTrackSelection == null && bridge != null) {
            try {
                ClassDataList impls = bridge.findClass(FindClass.create().matcher(
                        ClassMatcher.create().addInterface(exoTrackSelection.getName())));
                if (impls != null && !impls.isEmpty()) {
                    List<Class<?>> abstractImpls = new ArrayList<>();
                    for (ClassData cd : impls) {
                        Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                        if (cls != null && !cls.isInterface()
                                && Modifier.isAbstract(cls.getModifiers())
                                && exoTrackSelection.isAssignableFrom(cls)) {
                            abstractImpls.add(cls);
                        }
                    }
                    if (abstractImpls.size() == 1) {
                        baseTrackSelection = abstractImpls.get(0);
                    } else if (abstractImpls.size() > 1) {
                        List<Class<?>> rootAbstracts = new ArrayList<>();
                        for (Class<?> candidate : abstractImpls) {
                            if (safeGetSuperclass(candidate) == Object.class) {
                                rootAbstracts.add(candidate);
                            }
                        }
                        if (rootAbstracts.size() == 1) {
                            baseTrackSelection = rootAbstracts.get(0);
                        }
                    }
                    if (baseTrackSelection != null) {
                        putClass(symbols, classes,
                                NetflixRuntimeSymbols.SYM_BASE_TRACK_SELECTION_CLASS,
                                baseTrackSelection);
                    }
                }
            } catch (Throwable ignored) {
                baseTrackSelection = null;
            }
        }

        if (bridge == null) {
            Method cachedGetSelectedIndex = findNamedDeclaredMethod(
                    exoTrackSelection,
                    symbols.get(NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_METHOD));
            if (cachedGetSelectedIndex != null
                    && cachedGetSelectedIndex.getReturnType() == int.class) {
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_METHOD,
                        cachedGetSelectedIndex);
            }
            Method cachedGetSelectedIndexInGroup = findNamedDeclaredMethod(
                    exoTrackSelection,
                    symbols.get(NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_IN_GROUP_METHOD));
            if (cachedGetSelectedIndexInGroup != null
                    && cachedGetSelectedIndexInGroup.getReturnType() == int.class) {
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_IN_GROUP_METHOD,
                        cachedGetSelectedIndexInGroup);
            }
            Method cachedIsExcluded = findNamedDeclaredMethod(
                    exoTrackSelection,
                    symbols.get(NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_IS_TRACK_EXCLUDED_METHOD),
                    int.class, long.class);
            if (cachedIsExcluded != null && cachedIsExcluded.getReturnType() == boolean.class) {
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_IS_TRACK_EXCLUDED_METHOD,
                        cachedIsExcluded);
            }
            return;
        }

        if (baseTrackSelection == null) {
            return;
        }

        ClassData baseData = null;
        try {
            baseData = bridge.getClassData(baseTrackSelection.getName());
        } catch (Throwable ignored) {
            baseData = null;
        }
        if (baseData == null) {
            return;
        }

        Set<String> exoZeroArgIntNames = new HashSet<>();
        Set<String> exoIntLongBoolNames = new HashSet<>();
        for (Method m : safeDeclaredMethods(exoTrackSelection)) {
            if (m.isBridge() || m.isSynthetic() || Modifier.isStatic(m.getModifiers())) continue;
            try {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 0 && m.getReturnType() == int.class) {
                    exoZeroArgIntNames.add(m.getName());
                } else if (p.length == 2 && p[0] == int.class && p[1] == long.class
                        && m.getReturnType() == boolean.class) {
                    exoIntLongBoolNames.add(m.getName());
                }
            } catch (Throwable ignored) {
                continue;
            }
        }

        // getSelectedIndex: unique () -> int on ExoTrackSelection invoked by BaseTrackSelection.getSelectedFormat().
        Method getSelectedIndex = null;
        if (getSelectedFormat != null && formatClass != null) {
            Set<String> invokedIdxNames = new LinkedHashSet<>();
            for (MethodData md : baseData.getMethods()) {
                if (md.isConstructor() || md.isStaticInitializer()
                        || Modifier.isStatic(md.getModifiers())
                        || !getSelectedFormat.getName().equals(md.getName())
                        || md.getParamCount() != 0
                        || !formatClass.getName().equals(md.getReturnTypeName())) {
                    continue;
                }
                for (MethodData inv : md.getInvokes()) {
                    String invOwner = inv.getDeclaredClassName();
                    if ("int".equals(inv.getReturnTypeName())
                            && inv.getParamCount() == 0
                            && (baseTrackSelection.getName().equals(invOwner)
                            || exoTrackSelection.getName().equals(invOwner))
                            && exoZeroArgIntNames.contains(inv.getName())) {
                        invokedIdxNames.add(inv.getName());
                    }
                }
            }
            if (invokedIdxNames.size() == 1) {
                Method resolved = findNamedDeclaredMethod(
                        exoTrackSelection, invokedIdxNames.iterator().next());
                if (resolved != null && resolved.getReturnType() == int.class) {
                    getSelectedIndex = resolved;
                    putMethod(symbols, methods,
                            NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_METHOD,
                            getSelectedIndex);
                }
            }
        }

        // getSelectedIndexInTrackGroup: unique concrete () -> int on BaseTrackSelection invoking getSelectedIndex().
        if (getSelectedIndex != null) {
            String selectedIdxName = getSelectedIndex.getName();
            Set<String> inGroupNames = new LinkedHashSet<>();
            for (MethodData md : baseData.getMethods()) {
                if (md.isConstructor() || md.isStaticInitializer()
                        || Modifier.isStatic(md.getModifiers())
                        || Modifier.isAbstract(md.getModifiers())
                        || md.getParamCount() != 0
                        || !"int".equals(md.getReturnTypeName())
                        || selectedIdxName.equals(md.getName())
                        || !exoZeroArgIntNames.contains(md.getName())) {
                    continue;
                }
                for (MethodData inv : md.getInvokes()) {
                    String invOwner = inv.getDeclaredClassName();
                    if (selectedIdxName.equals(inv.getName())
                            && inv.getParamCount() == 0
                            && "int".equals(inv.getReturnTypeName())
                            && (baseTrackSelection.getName().equals(invOwner)
                            || exoTrackSelection.getName().equals(invOwner))) {
                        inGroupNames.add(md.getName());
                        break;
                    }
                }
            }
            if (inGroupNames.size() == 1) {
                Method resolved = findNamedDeclaredMethod(
                        exoTrackSelection, inGroupNames.iterator().next());
                if (resolved != null && resolved.getReturnType() == int.class) {
                    putMethod(symbols, methods,
                            NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_IN_GROUP_METHOD,
                            resolved);
                }
            }
        }

        // isTrackExcluded: (int, long) -> boolean on BaseTrackSelection NOT invoking SystemClock.elapsedRealtime().
        Set<String> nonElapsedNames = new LinkedHashSet<>();
        for (MethodData md : baseData.getMethods()) {
            if (md.isConstructor() || md.isStaticInitializer()
                    || Modifier.isStatic(md.getModifiers())
                    || Modifier.isAbstract(md.getModifiers())
                    || !"boolean".equals(md.getReturnTypeName())
                    || md.getParamCount() != 2
                    || !Arrays.asList("int", "long").equals(md.getParamTypeNames())
                    || !exoIntLongBoolNames.contains(md.getName())) {
                continue;
            }
            boolean invokesElapsedRealtime = false;
            for (MethodData inv : md.getInvokes()) {
                if ("android.os.SystemClock".equals(inv.getDeclaredClassName())
                        && "elapsedRealtime".equals(inv.getName())) {
                    invokesElapsedRealtime = true;
                    break;
                }
            }
            if (!invokesElapsedRealtime) {
                nonElapsedNames.add(md.getName());
            }
        }
        if (nonElapsedNames.size() == 1) {
            Method resolved = findNamedDeclaredMethod(
                    exoTrackSelection, nonElapsedNames.iterator().next(), int.class, long.class);
            if (resolved != null && resolved.getReturnType() == boolean.class) {
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_IS_TRACK_EXCLUDED_METHOD,
                        resolved);
            }
        }
    }

    private static void discoverAbrBandwidthMeterTargets(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Class<?> dashChunkSource,
            Map<String, Class<?>> classes,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        Class<?> bandwidthMeter = classes.get(NetflixRuntimeSymbols.SYM_EXO_BANDWIDTH_METER_CLASS);
        if (bandwidthMeter == null && bridge != null) {
            try {
                MethodDataList sampleMatches = bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create()
                                .name("onBandwidthSample")
                                .returnType("void")
                                .paramTypes("int", "long", "long")));
                if (sampleMatches != null && !sampleMatches.isEmpty()) {
                    Set<Class<?>> outerCandidates = new LinkedHashSet<>();
                    for (MethodData md : sampleMatches) {
                        Class<?> listenerIface = loadClassQuiet(md.getDeclaredClassName(), classLoader);
                        if (listenerIface == null || !listenerIface.isInterface()) {
                            continue;
                        }
                        Class<?> owner = null;
                        try {
                            owner = listenerIface.getEnclosingClass();
                            if (owner == null) {
                                owner = listenerIface.getDeclaringClass();
                            }
                        } catch (Throwable ignored) {
                            owner = null;
                        }
                        if (owner == null) {
                            String name = listenerIface.getName();
                            int dollar = name.lastIndexOf('$');
                            if (dollar > 0) {
                                owner = loadClassQuiet(name.substring(0, dollar), classLoader);
                            }
                        }
                        if (owner != null && owner.isInterface()) {
                            outerCandidates.add(owner);
                        }
                    }
                    if (outerCandidates.size() == 1) {
                        bandwidthMeter = outerCandidates.iterator().next();
                        putClass(symbols, classes,
                                NetflixRuntimeSymbols.SYM_EXO_BANDWIDTH_METER_CLASS, bandwidthMeter);
                    }
                }
            } catch (Throwable ignored) {
                bandwidthMeter = null;
            }
        }
        if (bandwidthMeter == null) {
            return;
        }

        Method getEstimate = findUniqueDeclaredMethod(bandwidthMeter, m ->
                !Modifier.isStatic(m.getModifiers())
                        && m.getReturnType() == long.class
                        && m.getParameterTypes().length == 0);
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_EXO_BANDWIDTH_METER_GET_ESTIMATE_METHOD, getEstimate);

        final Class<?> resolvedBwMeter = bandwidthMeter;
        Field bwField = findUniqueField(dashChunkSource, f ->
                !f.isSynthetic() && !Modifier.isStatic(f.getModifiers())
                        && resolvedBwMeter.isAssignableFrom(f.getType()));
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_BANDWIDTH_METER_FIELD, bwField);
    }

    private static void discoverAbrManifestDynamicTarget(
            Class<?> dashChunkSource,
            Map<String, String> symbols,
            Map<String, Field> fields
    ) {
        // DashChunkSource.updateManifest(DashManifest, int) -> void gives the DashManifest
        // superclass whose unique non-static boolean field is DashManifest.dynamic.
        // Works via pure reflection in both cold discovery and warm cache rebind.
        Field matchedManifestField = null;
        Field matchedDynamicField = null;
        int matchCount = 0;
        for (Method m : safeDeclaredMethods(dashChunkSource)) {
            if (m.isBridge() || m.isSynthetic()
                    || Modifier.isStatic(m.getModifiers())
                    || Modifier.isAbstract(m.getModifiers())
                    || m.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] p;
            try {
                p = m.getParameterTypes();
            } catch (Throwable ignored) {
                continue;
            }
            if (p.length != 2 || p[1] != int.class
                    || p[0].isPrimitive() || p[0].isInterface()
                    || p[0] == Object.class || p[0] == String.class) {
                continue;
            }
            final Class<?> manifestSuper = p[0];
            Field dynamicCandidate = findUniqueField(manifestSuper, f ->
                    !f.isSynthetic() && !Modifier.isStatic(f.getModifiers())
                            && f.getType() == boolean.class);
            if (dynamicCandidate == null) {
                continue;
            }
            Field manifestFieldCandidate = findUniqueField(dashChunkSource, f ->
                    !f.isSynthetic() && !Modifier.isStatic(f.getModifiers())
                            && manifestSuper.isAssignableFrom(f.getType()));
            if (manifestFieldCandidate == null) {
                continue;
            }
            matchCount++;
            matchedManifestField = manifestFieldCandidate;
            matchedDynamicField = dynamicCandidate;
        }
        if (matchCount == 1 && matchedManifestField != null && matchedDynamicField != null) {
            putField(symbols, fields,
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_MANIFEST_FIELD,
                    matchedManifestField);
            putField(symbols, fields,
                    NetflixRuntimeSymbols.SYM_DASH_MANIFEST_DYNAMIC_FIELD,
                    matchedDynamicField);
        }
    }

    private static void discoverAbrBufferTrackerTarget(
            DexKitBridge bridge,
            Class<?> dashChunkSource,
            Method getNextChunk,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        if (bridge == null) {
            Field cachedBt = findNamedField(
                    dashChunkSource,
                    symbols.get(NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_BUFFER_TRACKER_FIELD));
            if (cachedBt != null) {
                putField(symbols, fields,
                        NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_BUFFER_TRACKER_FIELD, cachedBt);
                Method cachedBuffered = findNamedDeclaredMethod(
                        cachedBt.getType(),
                        symbols.get(NetflixRuntimeSymbols.SYM_BUFFER_TRACKER_BUFFERED_METHOD),
                        long.class);
                if (cachedBuffered != null
                        && !Modifier.isStatic(cachedBuffered.getModifiers())
                        && cachedBuffered.getReturnType() == long.class) {
                    putMethod(symbols, methods,
                            NetflixRuntimeSymbols.SYM_BUFFER_TRACKER_BUFFERED_METHOD,
                            cachedBuffered);
                }
            }
            return;
        }

        if (getNextChunk == null) {
            return;
        }
        try {
            MethodDataList gncMatches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create()
                            .declaredClass(dashChunkSource.getName())
                            .name(getNextChunk.getName())
                            .returnType("void")
                            .paramCount(4)));
            if (gncMatches == null || gncMatches.size() != 1) {
                return;
            }
            MethodData gnc = gncMatches.get(0);
            Map<String, Set<String>> invokedLongToLong = new HashMap<>();
            for (MethodData inv : gnc.getInvokes()) {
                if ("long".equals(inv.getReturnTypeName())
                        && inv.getParamCount() == 1
                        && Collections.singletonList("long").equals(inv.getParamTypeNames())) {
                    String owner = inv.getDeclaredClassName();
                    if (!isJdkOrAndroidClass(owner)) {
                        invokedLongToLong.computeIfAbsent(owner, k -> new LinkedHashSet<>())
                                .add(inv.getName());
                    }
                }
            }
            if (invokedLongToLong.isEmpty()) {
                return;
            }

            Map<String, Field> candidateFields = new LinkedHashMap<>();
            Map<String, Method> candidateMethods = new LinkedHashMap<>();
            List<UsingFieldData> usedFields = gnc.getUsingFields();
            if (usedFields != null) {
                for (UsingFieldData ufd : usedFields) {
                    FieldData fd = ufd.getField();
                    if (fd == null || !dashChunkSource.getName().equals(fd.getDeclaredClassName())) {
                        continue;
                    }
                    String fieldTypeName = fd.getTypeName();
                    Set<String> calledNames = invokedLongToLong.get(fieldTypeName);
                    if (calledNames == null || calledNames.isEmpty()) {
                        continue;
                    }
                    Field f = findNamedField(dashChunkSource, fd.getName());
                    if (f == null || Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Method uniqueLongToLong = findUniqueDeclaredMethod(f.getType(), m -> {
                        Class<?>[] p = m.getParameterTypes();
                        return !Modifier.isStatic(m.getModifiers())
                                && m.getReturnType() == long.class
                                && p.length == 1 && p[0] == long.class;
                    });
                    if (uniqueLongToLong != null && calledNames.contains(uniqueLongToLong.getName())) {
                        candidateFields.put(f.getName(), f);
                        candidateMethods.put(f.getName(), uniqueLongToLong);
                    }
                }
            }
            if (candidateFields.size() == 1) {
                String onlyName = candidateFields.keySet().iterator().next();
                putField(symbols, fields,
                        NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_BUFFER_TRACKER_FIELD,
                        candidateFields.get(onlyName));
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_BUFFER_TRACKER_BUFFERED_METHOD,
                        candidateMethods.get(onlyName));
            }
        } catch (Throwable ignored) {
            // Optional BufferTracker helper; updateSelectedTrack still provides bufferedDurationUs.
        }
    }

    private static void discoverForcedSubtitleTargets(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Map<String, Class<?>> classes,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        if (bridge == null) {
            rebindForcedSubtitleTargetsFromCache(classes, symbols, methods, fields);
            return;
        }

        // 1. TrackIdMetadata + fromFormat(Format) via unique error message string.
        MethodData fromFormatData = null;
        try {
            MethodDataList matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings(TRACK_ID_METADATA_ANCHOR)));
            if (matches != null && matches.size() == 1) {
                fromFormatData = matches.get(0);
            }
        } catch (Throwable ignored) {
            fromFormatData = null;
        }
        if (fromFormatData == null || fromFormatData.getParamCount() != 1) {
            return;
        }

        Method fromFormatMethod;
        try {
            fromFormatMethod = fromFormatData.getMethodInstance(classLoader);
        } catch (Throwable ignored) {
            return;
        }
        if (fromFormatMethod == null || fromFormatMethod.getParameterTypes().length != 1) {
            return;
        }

        Class<?> trackIdMetadataClass = fromFormatMethod.getDeclaringClass();
        Class<?> paramFormatClass = fromFormatMethod.getParameterTypes()[0];
        Class<?> existingFormatClass = classes.get(NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS);
        if (existingFormatClass != null && existingFormatClass != paramFormatClass) {
            return;
        }
        Class<?> exoFormatClass = paramFormatClass;
        putClass(symbols, classes, NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS, exoFormatClass);
        putClass(symbols, classes,
                NetflixRuntimeSymbols.SYM_TRACK_ID_METADATA_CLASS, trackIdMetadataClass);

        // 2. SubtitleMetadata: unique direct subclass of TrackIdMetadata.
        Class<?> subtitleMetadataClass = null;
        try {
            ClassDataList subMatches = bridge.findClass(FindClass.create().matcher(
                    ClassMatcher.create().superClass(trackIdMetadataClass.getName())));
            if (subMatches != null && subMatches.size() == 1) {
                subtitleMetadataClass = loadClassQuiet(subMatches.get(0).getName(), classLoader);
            }
        } catch (Throwable ignored) {
            subtitleMetadataClass = null;
        }
        if (subtitleMetadataClass == null
                || !trackIdMetadataClass.isAssignableFrom(subtitleMetadataClass)) {
            return;
        }
        putClass(symbols, classes,
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_CLASS, subtitleMetadataClass);

        // 3. Format.metadata (unique Read field on exoFormatClass in fromFormat) & Metadata.entries.
        Field formatMetadataField = null;
        try {
            Set<String> readFormatFields = new LinkedHashSet<>();
            List<UsingFieldData> usedFields = fromFormatData.getUsingFields();
            if (usedFields != null) {
                for (UsingFieldData ufd : usedFields) {
                    if (ufd.getUsingType() != FieldUsingType.Read) {
                        continue;
                    }
                    FieldData fd = ufd.getField();
                    if (fd != null && exoFormatClass.getName().equals(fd.getDeclaredClassName())) {
                        readFormatFields.add(fd.getName());
                    }
                }
            }
            if (readFormatFields.size() == 1) {
                Field candidate = findNamedField(
                        exoFormatClass, readFormatFields.iterator().next());
                if (candidate != null
                        && !Modifier.isStatic(candidate.getModifiers())
                        && !candidate.getType().isPrimitive()) {
                    formatMetadataField = candidate;
                }
            }
        } catch (Throwable ignored) {
            formatMetadataField = null;
        }
        if (formatMetadataField == null) {
            return;
        }
        Field metadataEntriesField = findMetadataEntriesField(
                formatMetadataField.getType(), trackIdMetadataClass);
        if (metadataEntriesField == null) {
            return;
        }
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_EXO_FORMAT_METADATA_FIELD, formatMetadataField);
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_EXO_METADATA_ENTRIES_FIELD, metadataEntriesField);

        // 4. SubtitleMetadata.isForcedNarrative & SubtitleMetadata.trackType from unique <init>.
        Field forcedNarrativeField = null;
        Field trackTypeField = null;
        try {
            ClassData subClassData = bridge.getClassData(subtitleMetadataClass.getName());
            if (subClassData != null) {
                List<MethodData> ctors = new ArrayList<>();
                for (MethodData md : subClassData.getMethods()) {
                    if (md.isConstructor()) {
                        ctors.add(md);
                    }
                }
                if (ctors.size() == 1) {
                    List<UsingFieldData> initFields = ctors.get(0).getUsingFields();
                    if (initFields != null && initFields.size() >= 2) {
                        Set<String> forcedNames = new LinkedHashSet<>();
                        Set<String> trackTypeNames = new LinkedHashSet<>();
                        String subName = subtitleMetadataClass.getName();
                        for (int i = 0; i + 1 < initFields.size(); i++) {
                            UsingFieldData read = initFields.get(i);
                            UsingFieldData write = initFields.get(i + 1);
                            if (read.getUsingType() != FieldUsingType.Read
                                    || write.getUsingType() != FieldUsingType.Write) {
                                continue;
                            }
                            FieldData rf = read.getField();
                            FieldData wf = write.getField();
                            if (rf == null || wf == null || !subName.equals(wf.getDeclaredClassName())) {
                                continue;
                            }
                            if ("isForcedNarrative".equals(rf.getName())
                                    && "boolean".equals(rf.getTypeName())
                                    && "boolean".equals(wf.getTypeName())) {
                                forcedNames.add(wf.getName());
                            } else if ("trackType".equals(rf.getName())
                                    && "java.lang.String".equals(rf.getTypeName())
                                    && "java.lang.String".equals(wf.getTypeName())) {
                                trackTypeNames.add(wf.getName());
                            }
                        }
                        if (forcedNames.size() == 1) {
                            forcedNarrativeField = findNamedField(
                                    subtitleMetadataClass,
                                    forcedNames.iterator().next(),
                                    boolean.class);
                        }
                        if (trackTypeNames.size() == 1) {
                            trackTypeField = findNamedField(
                                    subtitleMetadataClass,
                                    trackTypeNames.iterator().next(),
                                    String.class);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            forcedNarrativeField = null;
            trackTypeField = null;
        }
        if (forcedNarrativeField == null || trackTypeField == null) {
            return;
        }
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_FORCED_NARRATIVE_FIELD,
                forcedNarrativeField);
        putField(symbols, fields,
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_TRACK_TYPE_FIELD,
                trackTypeField);

        // 5. NetflixTrackSelector & selectTracks: callers of TrackIdMetadata.fromFormat(Format)
        //    with an abstract MappingTrackSelector superclass and a unique non-static Pair-returning method.
        Class<?> selectorClass = null;
        Method selectTracksMethod = null;
        try {
            MethodDataList callers = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().addInvoke(
                            MethodMatcher.create()
                                    .declaredClass(trackIdMetadataClass.getName())
                                    .name(fromFormatMethod.getName())
                                    .paramTypes(exoFormatClass.getName()))));
            if (callers != null && !callers.isEmpty()) {
                Set<String> callerClassNames = new LinkedHashSet<>();
                for (MethodData md : callers) {
                    String owner = md.getDeclaredClassName();
                    if (owner != null && !owner.equals(trackIdMetadataClass.getName())) {
                        callerClassNames.add(owner);
                    }
                }
                List<Class<?>> matchedClasses = new ArrayList<>();
                List<Method> matchedMethods = new ArrayList<>();
                for (String ownerName : callerClassNames) {
                    Class<?> candidate = loadClassQuiet(ownerName, classLoader);
                    if (candidate == null
                            || candidate.isInterface()
                            || Modifier.isAbstract(candidate.getModifiers())) {
                        continue;
                    }
                    Class<?> directSuper = safeGetSuperclass(candidate);
                    if (directSuper == null
                            || directSuper == Object.class
                            || !Modifier.isAbstract(directSuper.getModifiers())) {
                        continue;
                    }
                    Method pairMethod = findUniqueSelectTracksMethod(candidate, null);
                    if (pairMethod != null) {
                        matchedClasses.add(candidate);
                        matchedMethods.add(pairMethod);
                    }
                }
                if (matchedClasses.size() == 1) {
                    selectorClass = matchedClasses.get(0);
                    selectTracksMethod = matchedMethods.get(0);
                }
            }
        } catch (Throwable ignored) {
            selectorClass = null;
            selectTracksMethod = null;
        }
        if (selectorClass == null || selectTracksMethod == null) {
            return;
        }
        putClass(symbols, classes,
                NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_CLASS, selectorClass);
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD,
                selectTracksMethod);

        // 6. TrackSelector.invalidate(): unique public final non-static () -> void on grandparent.
        Class<?> mappingTrackSelector = safeGetSuperclass(selectorClass);
        Class<?> trackSelectorBase = mappingTrackSelector != null
                ? safeGetSuperclass(mappingTrackSelector) : null;
        Method invalidateMethod = findTrackSelectorInvalidateMethod(trackSelectorBase);
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_TRACK_SELECTOR_INVALIDATE_METHOD, invalidateMethod);
    }

    private static void rebindForcedSubtitleTargetsFromCache(
            Map<String, Class<?>> classes,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        Class<?> trackIdMetadataClass = classes.get(
                NetflixRuntimeSymbols.SYM_TRACK_ID_METADATA_CLASS);
        Class<?> subtitleMetadataClass = classes.get(
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_CLASS);
        Class<?> exoFormatClass = classes.get(
                NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS);
        Class<?> selectorClass = classes.get(
                NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_CLASS);

        if (exoFormatClass != null) {
            Field formatMetadataField = findNamedField(
                    exoFormatClass,
                    symbols.get(NetflixRuntimeSymbols.SYM_EXO_FORMAT_METADATA_FIELD));
            if (formatMetadataField != null
                    && !Modifier.isStatic(formatMetadataField.getModifiers())
                    && !formatMetadataField.getType().isPrimitive()) {
                putField(symbols, fields,
                        NetflixRuntimeSymbols.SYM_EXO_FORMAT_METADATA_FIELD, formatMetadataField);
                if (trackIdMetadataClass != null) {
                    Class<?> metadataClass = formatMetadataField.getType();
                    Field entriesField = findNamedField(
                            metadataClass,
                            symbols.get(NetflixRuntimeSymbols.SYM_EXO_METADATA_ENTRIES_FIELD));
                    if (entriesField == null
                            || Modifier.isStatic(entriesField.getModifiers())
                            || !entriesField.getType().isArray()
                            || !entriesField.getType().getComponentType()
                                    .isAssignableFrom(trackIdMetadataClass)) {
                        entriesField = findMetadataEntriesField(metadataClass, trackIdMetadataClass);
                    }
                    putField(symbols, fields,
                            NetflixRuntimeSymbols.SYM_EXO_METADATA_ENTRIES_FIELD, entriesField);
                }
            }
        }

        if (subtitleMetadataClass != null) {
            Field forcedField = findNamedField(
                    subtitleMetadataClass,
                    symbols.get(NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_FORCED_NARRATIVE_FIELD),
                    boolean.class);
            Field trackTypeField = findNamedField(
                    subtitleMetadataClass,
                    symbols.get(NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_TRACK_TYPE_FIELD),
                    String.class);
            putField(symbols, fields,
                    NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_FORCED_NARRATIVE_FIELD,
                    forcedField);
            putField(symbols, fields,
                    NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_TRACK_TYPE_FIELD,
                    trackTypeField);
        }

        if (selectorClass != null) {
            String cachedSelectName = symbols.get(
                    NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD);
            Method selectTracks = findUniqueSelectTracksMethod(selectorClass, cachedSelectName);
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD,
                    selectTracks);

            Class<?> mappingTrackSelector = safeGetSuperclass(selectorClass);
            Class<?> trackSelectorBase = mappingTrackSelector != null
                    ? safeGetSuperclass(mappingTrackSelector) : null;
            if (trackSelectorBase != null) {
                Method invalidate = findNamedDeclaredMethod(
                        trackSelectorBase,
                        symbols.get(NetflixRuntimeSymbols.SYM_TRACK_SELECTOR_INVALIDATE_METHOD));
                if (invalidate == null
                        || invalidate.getReturnType() != void.class
                        || Modifier.isStatic(invalidate.getModifiers())
                        || !Modifier.isPublic(invalidate.getModifiers())
                        || !Modifier.isFinal(invalidate.getModifiers())) {
                    invalidate = findTrackSelectorInvalidateMethod(trackSelectorBase);
                }
                putMethod(symbols, methods,
                        NetflixRuntimeSymbols.SYM_TRACK_SELECTOR_INVALIDATE_METHOD, invalidate);
            }
        }
    }

    static Field findMetadataEntriesField(Class<?> metadataClass, Class<?> trackIdMetadataClass) {
        if (metadataClass == null || trackIdMetadataClass == null) {
            return null;
        }
        return findUniqueField(metadataClass, f ->
                !f.isSynthetic()
                        && !Modifier.isStatic(f.getModifiers())
                        && f.getType().isArray()
                        && f.getType().getComponentType().isAssignableFrom(trackIdMetadataClass));
    }

    static Method findUniqueSelectTracksMethod(Class<?> selectorClass, String expectedName) {
        if (selectorClass == null) {
            return null;
        }
        return findUniqueDeclaredMethod(selectorClass, m ->
                !Modifier.isStatic(m.getModifiers())
                        && !Modifier.isAbstract(m.getModifiers())
                        && "android.util.Pair".equals(m.getReturnType().getName())
                        && (expectedName == null || expectedName.isEmpty()
                                || expectedName.equals(m.getName())));
    }

    static Method findTrackSelectorInvalidateMethod(Class<?> trackSelectorBase) {
        if (trackSelectorBase == null || trackSelectorBase == Object.class) {
            return null;
        }
        return findUniqueDeclaredMethod(trackSelectorBase, m -> {
            int mod = m.getModifiers();
            return !Modifier.isStatic(mod)
                    && Modifier.isPublic(mod)
                    && Modifier.isFinal(mod)
                    && m.getReturnType() == void.class
                    && m.getParameterTypes().length == 0;
        });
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

    private static Constructor<?> findUniqueDeclaredConstructor(
            Class<?> owner, Predicate<Constructor<?>> predicate
    ) {
        if (owner == null || predicate == null) return null;
        Constructor<?> match = null;
        for (Constructor<?> constructor : safeDeclaredConstructors(owner)) {
            try {
                if (!predicate.test(constructor)) continue;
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

    private static boolean isPlayerFeatureFlagsConstructor(Constructor<?> constructor) {
        if (constructor == null) return false;
        Class<?>[] parameters = constructor.getParameterTypes();
        if (parameters.length != 21) return false;
        for (int i = 0; i < 12; i++) {
            if (parameters[i] != boolean.class) return false;
        }
        if (parameters[12].isPrimitive()
                || parameters[13] != parameters[12]) return false;
        for (int i = 14; i < 21; i++) {
            if (parameters[i] != boolean.class) return false;
        }
        return true;
    }

    private static void discoverDeppTargets(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Map<String, Class<?>> classes,
            Map<String, String> symbols,
            Map<String, Method> methods,
            Map<String, Field> fields
    ) {
        Class<?> elementBase = classes.get(NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_BASE_CLASS);
        if (elementBase == null) return;

        Class<?> containerInterface = classes.get(
                NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_INTERFACE);
        Method childrenMethod = findNamedDeclaredMethod(containerInterface,
                symbols.get(NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_CHILDREN_METHOD));
        if (childrenMethod != null
                && childrenMethod.getParameterTypes().length == 0
                && List.class.isAssignableFrom(childrenMethod.getReturnType())) {
            putMethod(symbols, methods,
                    NetflixRuntimeSymbols.SYM_DEPP_CONTAINER_CHILDREN_METHOD, childrenMethod);
        }

        Class<?> serverElement = classes.get(NetflixRuntimeSymbols.SYM_PINOT_SERVER_ELEMENT_CLASS);
        Class<?> sectionData = classes.get(NetflixRuntimeSymbols.SYM_PINOT_SECTION_DATA_CLASS);
        Class<?> loggingData = classes.get(NetflixRuntimeSymbols.SYM_PINOT_LOGGING_DATA_CLASS);
        Field loggingField = null;

        if (bridge != null) {
            if (sectionData == null) {
                sectionData = uniqueClass(bridge, classLoader, "PinotSectionData(__typename=");
                putClass(symbols, classes, NetflixRuntimeSymbols.SYM_PINOT_SECTION_DATA_CLASS,
                        sectionData);
            }
            if (sectionData != null) {
                if (loggingData == null) {
                    loggingField = resolveSectionLoggingField(
                            sectionData, type -> hasPinotLoggingDataMethod(bridge, type));
                    if (loggingField != null) {
                        loggingData = loggingField.getType();
                        putClass(symbols, classes,
                                NetflixRuntimeSymbols.SYM_PINOT_LOGGING_DATA_CLASS, loggingData);
                    }
                } else {
                    final Class<?> resolvedLoggingType = loggingData;
                    loggingField = findUniqueField(sectionData, field ->
                            !field.isSynthetic()
                                    && !Modifier.isStatic(field.getModifiers())
                                    && field.getType() == resolvedLoggingType);
                }
            }
        }

        // The data accessor is the unique zero-argument base method whose declared return
        // contract accepts the semantically discovered PinotSectionData implementation.
        final Class<?> resolvedSectionData = sectionData;
        Method dataMethod = bridge == null
                ? findNamedDeclaredMethod(elementBase,
                        symbols.get(NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_DATA_METHOD))
                : findUniqueDeclaredMethod(elementBase, method ->
                        !Modifier.isStatic(method.getModifiers())
                                && method.getParameterTypes().length == 0
                                && resolvedSectionData != null
                                && method.getReturnType().isAssignableFrom(resolvedSectionData));
        putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_DATA_METHOD,
                dataMethod);

        // Both DEPP type and identity accessors return String. Resolve the type accessor by
        // tracing which concrete server-element getter reads the first String field emitted
        // after the data/context fields in its diagnostic toString().
        Method typeMethod = bridge == null
                ? findNamedDeclaredMethod(elementBase,
                        symbols.get(NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_TYPE_METHOD))
                : resolveDeppElementTypeMethod(bridge, elementBase, serverElement);
        putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_DEPP_ELEMENT_TYPE_METHOD,
                typeMethod);

        if (sectionData != null && loggingData != null) {
            if (bridge == null) {
                loggingField = findNamedField(sectionData,
                        symbols.get(NetflixRuntimeSymbols.SYM_PINOT_SECTION_LOGGING_FIELD));
            }
            putField(symbols, fields, NetflixRuntimeSymbols.SYM_PINOT_SECTION_LOGGING_FIELD,
                    loggingField);

            Field featureField = bridge == null
                    ? findNamedField(loggingData,
                            symbols.get(NetflixRuntimeSymbols.SYM_PINOT_LOGGING_FEATURE_FIELD))
                    : resolveLoggingFeatureField(bridge, loggingData);
            putField(symbols, fields, NetflixRuntimeSymbols.SYM_PINOT_LOGGING_FEATURE_FIELD,
                    featureField);
        }

        // Resolve the DEPP skip predicate by its complete executable contract. A single
        // candidate is required across the DEX; ambiguity deliberately disables this funnel.
        Class<?> registryClass = classes.get(NetflixRuntimeSymbols.SYM_DEPP_FILTER_REGISTRY_CLASS);
        Method skipMethod = bridge == null
                ? findNamedDeclaredMethod(registryClass,
                        symbols.get(NetflixRuntimeSymbols.SYM_DEPP_FILTER_SKIP_METHOD), elementBase)
                : resolveUniqueDeppSkipMethod(bridge, elementBase, classLoader);
        if (skipMethod != null) {
            registryClass = skipMethod.getDeclaringClass();
            putClass(symbols, classes, NetflixRuntimeSymbols.SYM_DEPP_FILTER_REGISTRY_CLASS,
                    registryClass);
            putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_DEPP_FILTER_SKIP_METHOD,
                    skipMethod);
        }
    }

    private static Method resolveDeppElementTypeMethod(
            DexKitBridge bridge, Class<?> elementBase, Class<?> serverElement
    ) {
        if (elementBase == null || serverElement == null) return null;
        try {
            var toStringMatches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(serverElement.getName())
                            .usingStrings(PINOT_SERVER_ELEMENT_ANCHOR)));
            if (toStringMatches == null || toStringMatches.size() != 1) return null;
            List<UsingFieldData> toStringFields = toStringMatches.get(0).getUsingFields();
            if (toStringFields == null) return null;

            FieldData typeField = null;
            for (UsingFieldData used : toStringFields) {
                FieldData field = used.getField();
                if (field != null && "java.lang.String".equals(field.getTypeName())) {
                    typeField = field;
                    break;
                }
            }
            if (typeField == null) return null;

            Method match = null;
            for (Method baseMethod : elementBase.getDeclaredMethods()) {
                if (baseMethod.isBridge() || baseMethod.isSynthetic()
                        || !Modifier.isAbstract(baseMethod.getModifiers())
                        || baseMethod.getReturnType() != String.class
                        || baseMethod.getParameterTypes().length != 0) {
                    continue;
                }
                var implementationMatches = bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create().declaredClass(serverElement.getName())
                                .name(baseMethod.getName())
                                .returnType(String.class.getName())
                                .paramTypes()));
                if (implementationMatches == null || implementationMatches.size() != 1) continue;
                List<UsingFieldData> usedFields = implementationMatches.get(0).getUsingFields();
                if (usedFields == null) continue;
                boolean readsTypeField = false;
                for (UsingFieldData used : usedFields) {
                    FieldData field = used.getField();
                    if (field != null
                            && serverElement.getName().equals(field.getClassName())
                            && typeField.getName().equals(field.getName())
                            && typeField.getTypeName().equals(field.getTypeName())) {
                        readsTypeField = true;
                        break;
                    }
                }
                if (!readsTypeField) continue;
                if (match != null) return null;
                baseMethod.setAccessible(true);
                match = baseMethod;
            }
            return match;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Field resolveSectionLoggingField(
            Class<?> sectionData, Predicate<Class<?>> isLoggingDataType
    ) {
        if (sectionData == null || isLoggingDataType == null) return null;
        return findUniqueField(sectionData, field -> {
            if (field.isSynthetic() || Modifier.isStatic(field.getModifiers())) return false;
            Class<?> fieldType = field.getType();
            if (fieldType == null || fieldType.isPrimitive() || fieldType == String.class) {
                return false;
            }
            return isLoggingDataType.test(fieldType);
        });
    }

    private static boolean hasPinotLoggingDataMethod(DexKitBridge bridge, Class<?> candidate) {
        if (bridge == null || candidate == null) return false;
        try {
            var matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(candidate.getName())
                            .usingStrings("LoggingData(__typename=", ", trackId=", ", feature=")));
            return matches != null && matches.size() == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Field resolveLoggingFeatureField(DexKitBridge bridge, Class<?> loggingData) {
        if (loggingData == null) return null;
        try {
            var matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(loggingData.getName())
                            .usingStrings("LoggingData(__typename=", ", trackId=", ", feature=")));
            if (matches == null || matches.size() != 1) return null;
            List<UsingFieldData> usedFields = matches.get(0).getUsingFields();
            if (usedFields == null) return null;

            FieldData feature = null;
            // In the generated LoggingData toString, feature is the final String member
            // after __typename and trackId. Select that field by semantic rendering order.
            for (UsingFieldData used : usedFields) {
                FieldData field = used.getField();
                if (field != null
                        && loggingData.getName().equals(field.getClassName())
                        && "java.lang.String".equals(field.getTypeName())) {
                    feature = field;
                }
            }
            if (feature == null) return null;
            return findNamedField(loggingData, feature.getName());
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean hasDeppRegistryPredicateContract(
            Method candidate, Class<?> elementBase
    ) {
        if (candidate == null || elementBase == null
                || candidate.getReturnType() != boolean.class
                || !java.util.Arrays.equals(candidate.getParameterTypes(),
                        new Class<?>[]{elementBase})
                || Modifier.isAbstract(candidate.getModifiers())
                || Modifier.isStatic(candidate.getModifiers())
                || candidate.getDeclaringClass().isInterface()
                || candidate.isBridge() || candidate.isSynthetic()) {
            return false;
        }

        Class<?> owner = candidate.getDeclaringClass();
        boolean hasElementTypeSet = false;
        for (Field field : safeDeclaredFields(owner)) {
            try {
                if (!Modifier.isStatic(field.getModifiers())
                        && java.util.Set.class.isAssignableFrom(field.getType())) {
                    hasElementTypeSet = true;
                    break;
                }
            } catch (Throwable ignored) {
                continue;
            }
        }
        if (!hasElementTypeSet) return false;

        // The filter registry pairs its boolean skip predicate with a resolver returning
        // a filter interface for the same element type.
        return findUniqueDeclaredMethod(owner, method ->
                !Modifier.isStatic(method.getModifiers())
                        && method.getParameterTypes().length == 1
                        && method.getParameterTypes()[0] == elementBase
                        && method.getReturnType().isInterface()) != null;
    }

    private static Method resolveUniqueDeppSkipMethod(
            DexKitBridge bridge, Class<?> elementBase, ClassLoader classLoader
    ) {
        if (elementBase == null) return null;
        try {
            var matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().returnType("boolean")
                            .paramTypes(elementBase.getName())));
            if (matches == null) return null;
            Method match = null;
            for (MethodData data : matches) {
                try {
                    Method candidate = data.getMethodInstance(classLoader);
                    if (!hasDeppRegistryPredicateContract(candidate, elementBase)) continue;
                    if (match != null) return null;
                    candidate.setAccessible(true);
                    match = candidate;
                } catch (Throwable ignored) {
                    continue;
                }
            }
            return match;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void putClass(Map<String, String> symbols, Map<String, Class<?>> classes,
                                 String key, Class<?> value) {
        if (value == null) return;
        symbols.put(key, value.getName());
        classes.put(key, value);
    }

    private static Method findNamedDeclaredMethod(Class<?> owner, String name,
                                                   Class<?>... parameterTypes) {
        if (owner == null || name == null || name.isEmpty()) return null;
        try {
            Method method = owner.getDeclaredMethod(name,
                    parameterTypes == null ? new Class<?>[0] : parameterTypes);
            if (method.isBridge() || method.isSynthetic()) return null;
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findNamedField(Class<?> owner, String name) {
        if (owner == null || name == null || name.isEmpty()) return null;
        try {
            Field field = owner.getDeclaredField(name);
            if (field.isSynthetic()) return null;
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Method resolveHawkinsComposeColorMethod(Class<?> hawkinsColor) {
        if (hawkinsColor == null) return null;
        Method composeColor = findUniqueDeclaredMethod(hawkinsColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == long.class
                    && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
        });
        if (composeColor == null) {
            composeColor = findUniqueDeclaredMethod(hawkinsColor, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == long.class
                        && p.length == 2 && p[0].getName().contains("Token") && p[1].isInterface();
            });
        }
        return composeColor;
    }

    static Method resolveHawkinsViewSingleColor(Class<?> viewColor, Class<?> composeTokenColor) {
        if (viewColor == null) return null;
        if (composeTokenColor != null) {
            Method crossBound = findUniqueDeclaredMethod(viewColor, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                        && p.length == 1 && p[0] == composeTokenColor;
            });
            if (crossBound != null) return crossBound;
        }
        Method tokenNamed = findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 1 && p[0].getName().contains("Token");
        });
        if (tokenNamed != null) return tokenNamed;
        return findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 1 && !p[0].isPrimitive();
        });
    }

    static Method resolveHawkinsViewMultiColor(Class<?> viewColor, Class<?> tokenColor) {
        if (viewColor == null || tokenColor == null) return null;
        return findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 3 && p[0] == tokenColor && !p[1].isPrimitive()
                    && p[2] == int.class;
        });
    }

    static boolean isHawkinsViewColorResolverClass(Class<?> candidate, Class<?> composeTokenColor) {
        if (candidate == null) return false;
        Method single = resolveHawkinsViewSingleColor(candidate, composeTokenColor);
        Class<?> tokenColor = single != null ? single.getParameterTypes()[0] : composeTokenColor;
        return resolveHawkinsViewMultiColor(candidate, tokenColor) != null;
    }

    static Method resolveBottomTabVisibilityMethod(Class<?> bottomTab) {
        if (bottomTab == null || !bottomTab.isInterface()) return null;
        // BottomTab also exposes a default zero-argument boolean helper. Visibility is
        // the unique abstract zero-argument boolean contract, not the default helper.
        return findUniqueDeclaredMethod(bottomTab, method ->
                Modifier.isAbstract(method.getModifiers())
                        && method.getReturnType() == boolean.class
                        && method.getParameterTypes().length == 0);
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

    private static Field findSemanticField(Class<?> owner, String name,
                                           Class<?> expectedType, Field fallback) {
        if (owner != null && name != null) {
            Field match = null;
            for (Field field : safeDeclaredFields(owner)) {
                try {
                    if (name.equals(field.getName())
                            && (expectedType == null
                            || expectedType.isAssignableFrom(field.getType())
                            || field.getType() == expectedType)) {
                        if (match != null) return null;
                        match = field;
                    }
                } catch (Throwable ignored) {
                    continue;
                }
            }
            if (match != null) {
                try {
                    match.setAccessible(true);
                    return match;
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return fallback;
    }

    private static Field findUniqueField(Class<?> owner, Class<?> type) {
        return findUniqueField(owner, field -> field.getType() == type);
    }

    private static Field findUniqueField(Class<?> owner, Predicate<Field> predicate) {
        if (owner == null || predicate == null) return null;
        Field match = null;
        for (Field field : safeDeclaredFields(owner)) {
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

    private static boolean containsType(Class<?>[] types, Class<?> target) {
        if (target == null) return false;
        for (Class<?> type : types) if (type == target) return true;
        return false;
    }

    private static boolean isVoidSignature(Method method, Class<?>... params) {
        return method.getReturnType() == void.class
                && java.util.Arrays.equals(method.getParameterTypes(), params);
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
            try {
                Class<?>[] p = constructor.getParameterTypes();
                if (p.length != 1 || p[0].isPrimitive() || p[0] == String.class) continue;
                if (findUniqueField(eventClass, f -> f.getType() == p[0]) == null) continue;
                if (match != null) return null;
                match = constructor;
            } catch (Throwable ignored) {
                continue;
            }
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

    static Class<?> findUniqueListContainerInterface(
            Class<?> concreteElement, Class<?> elementBase
    ) {
        return findUniqueListContainerInterface(concreteElement, elementBase, null);
    }

    static Class<?> findUniqueListContainerInterface(
            Class<?> concreteElement, Class<?> elementBase, Class<?> compositeElement
    ) {
        if (concreteElement == null || elementBase == null) return null;
        java.util.Set<Class<?>> interfaces = new java.util.LinkedHashSet<>();
        collectInterfaces(concreteElement, interfaces);

        // Pass 1: Prefer generic List<? extends ElementBase> when generic Signature metadata is intact.
        Class<?> genericMatch = null;
        int genericMatchCount = 0;
        for (Class<?> candidate : interfaces) {
            Method children = findUniqueDeclaredMethod(candidate, method ->
                    !Modifier.isStatic(method.getModifiers())
                            && method.getParameterTypes().length == 0
                            && List.class.isAssignableFrom(method.getReturnType())
                            && isListOfElementBase(method.getGenericReturnType(), elementBase));
            if (children == null) continue;
            genericMatchCount++;
            genericMatch = candidate;
        }
        if (genericMatchCount == 1) return genericMatch;
        if (genericMatchCount > 1) return null;

        // Pass 2: When R8 strips dalvik.annotation.Signature (leaving raw java.util.List),
        // disambiguate raw-List interfaces by (a) also declaring a method returning elementBase,
        // or (b) being shared with compositeElement.
        List<Class<?>> rawListCandidates = new ArrayList<>();
        for (Class<?> candidate : interfaces) {
            Method children = findUniqueDeclaredMethod(candidate, method ->
                    !Modifier.isStatic(method.getModifiers())
                            && method.getParameterTypes().length == 0
                            && List.class.isAssignableFrom(method.getReturnType())
                            && !(method.getGenericReturnType() instanceof ParameterizedType));
            if (children != null) {
                rawListCandidates.add(candidate);
            }
        }
        if (rawListCandidates.isEmpty()) return null;

        Class<?> elementReturningMatch = null;
        int elementReturningCount = 0;
        for (Class<?> candidate : rawListCandidates) {
            if (declaresMethodReturning(candidate, elementBase)) {
                elementReturningCount++;
                elementReturningMatch = candidate;
            }
        }
        if (elementReturningCount == 1) return elementReturningMatch;
        if (elementReturningCount > 1) return null;

        if (compositeElement != null && compositeElement != concreteElement) {
            Class<?> sharedMatch = null;
            int sharedCount = 0;
            for (Class<?> candidate : rawListCandidates) {
                if (candidate.isAssignableFrom(compositeElement)) {
                    sharedCount++;
                    sharedMatch = candidate;
                }
            }
            if (sharedCount == 1) return sharedMatch;
        }
        return null;
    }

    private static boolean declaresMethodReturning(Class<?> owner, Class<?> targetReturnType) {
        if (owner == null || targetReturnType == null) return false;
        for (Method method : safeDeclaredMethods(owner)) {
            if (method.isBridge() || method.isSynthetic()
                    || Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            try {
                Class<?> returnType = method.getReturnType();
                if (returnType != null && targetReturnType.isAssignableFrom(returnType)) {
                    return true;
                }
            } catch (Throwable ignored) {
                continue;
            }
        }
        return false;
    }

    private static void collectInterfaces(Class<?> type, java.util.Set<Class<?>> result) {
        if (type == null) return;
        for (Class<?> iface : safeGetInterfaces(type)) {
            if (result.add(iface)) collectInterfaces(iface, result);
        }
        collectInterfaces(safeGetSuperclass(type), result);
    }

    private static boolean isListOfElementBase(
            java.lang.reflect.Type genericReturnType, Class<?> elementBase
    ) {
        if (!(genericReturnType instanceof java.lang.reflect.ParameterizedType)) return false;
        java.lang.reflect.Type[] arguments =
                ((java.lang.reflect.ParameterizedType) genericReturnType).getActualTypeArguments();
        if (arguments.length != 1) return false;
        return isElementTypeArgument(arguments[0], elementBase);
    }

    private static boolean isElementTypeArgument(
            java.lang.reflect.Type type, Class<?> elementBase
    ) {
        if (type instanceof Class<?>) {
            Class<?> candidate = (Class<?>) type;
            return candidate == elementBase || elementBase.isAssignableFrom(candidate);
        }
        if (type instanceof java.lang.reflect.ParameterizedType) {
            return isElementTypeArgument(
                    ((java.lang.reflect.ParameterizedType) type).getRawType(), elementBase);
        }
        if (type instanceof java.lang.reflect.WildcardType) {
            java.lang.reflect.WildcardType wildcard =
                    (java.lang.reflect.WildcardType) type;
            for (java.lang.reflect.Type bound : wildcard.getUpperBounds()) {
                if (isElementTypeArgument(bound, elementBase)) return true;
            }
            return false;
        }
        if (type instanceof java.lang.reflect.TypeVariable<?>) {
            for (java.lang.reflect.Type bound :
                    ((java.lang.reflect.TypeVariable<?>) type).getBounds()) {
                if (isElementTypeArgument(bound, elementBase)) return true;
            }
        }
        return false;
    }

    private static void discoverBottomTabImplementations(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Class<?> bottomTabInterface,
            Map<String, String> symbols,
            Map<String, Class<?>> resolvedClasses
    ) {
        try {
            var matches = bridge.findClass(FindClass.create().matcher(
                    ClassMatcher.create().addInterface(bottomTabInterface.getName())));
            if (matches == null || matches.isEmpty()) return;
            int index = 0;
            for (var candidateData : matches) {
                try {
                    Class<?> candidate = Class.forName(
                            candidateData.getName(), false, classLoader);
                    if (candidate == bottomTabInterface || candidate.isInterface()
                            || Modifier.isAbstract(candidate.getModifiers())
                            || !bottomTabInterface.isAssignableFrom(candidate)) {
                        continue;
                    }
                    String key = NetflixRuntimeSymbols.SYM_BOTTOM_TAB_IMPLEMENTATION_CLASS_PREFIX
                            + index + "Class";
                    symbols.put(key, candidate.getName());
                    resolvedClasses.put(key, candidate);
                    index++;
                } catch (Throwable ignored) {
                    // One unavailable tab implementation must not block other tabs.
                }
            }
        } catch (Throwable ignored) {
            // Bottom tab discovery is optional; no class is guessed from old names.
        }
    }

    private static void discoverMomentsFlagFields(
            DexKitBridge bridge,
            Class<?> flagsClass,
            Map<String, String> symbols
    ) {
        // The generated toString labels surround the moments values in semantic order.
        // DexKit's usingFields result preserves the field-access order in that method.
        try {
            var matches = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings(
                            "PlayerFeatureFlags(brightnessControlsSupported=",
                            ", momentsEnabled=",
                            ", isMomentsForAdsPlanEnabled=")));
            if (matches == null || matches.size() != 1) return;
            MethodData toStringData = matches.get(0);
            if (!flagsClass.getName().equals(toStringData.getClassName())) return;
            List<UsingFieldData> usingFields = toStringData.getUsingFields();
            if (usingFields == null || usingFields.size() < 4) return;

            FieldData moments = usingFields.get(2).getField();
            FieldData adsMoments = usingFields.get(3).getField();
            if (!flagsClass.getName().equals(moments.getClassName())
                    || !flagsClass.getName().equals(adsMoments.getClassName())
                    || !"boolean".equals(moments.getTypeName())
                    || !"boolean".equals(adsMoments.getTypeName())
                    || moments.getName().equals(adsMoments.getName())) {
                return;
            }
            symbols.put(NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD,
                    moments.getName());
            symbols.put(NetflixRuntimeSymbols.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD,
                    adsMoments.getName());
        } catch (Throwable ignored) {
            // Without a uniquely matched toString and typed field sequence, Moments stays off.
        }
    }

    private static Field findNamedField(Class<?> owner, String name, Class<?> expectedType) {
        if (owner == null || name == null || name.isEmpty()) return null;
        try {
            Field field = owner.getDeclaredField(name);
            if (expectedType != null && field.getType() != expectedType) return null;
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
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

    private static Class<?> uniqueClass(DexKitBridge bridge, ClassLoader classLoader,
                                        String anchor) {
        try {
            var matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings(anchor)));
            if (matches == null || matches.size() != 1) return null;
            return Class.forName(matches.get(0).getName(), false, classLoader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Class<?> enclosingOwner(Class<?> candidate) {
        if (candidate == null) return null;
        try {
            Class<?> enclosing = candidate.getEnclosingClass();
            if (enclosing != null) return enclosing;
            Class<?> declaring = candidate.getDeclaringClass();
            return declaring != null ? declaring : candidate;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findUniqueVodIngestMethod(Class<?> owner) {
        if (owner == null) return null;
        Method match = null;
        for (Method method : safeDeclaredMethods(owner)) {
            try {
                Class<?>[] parameters = method.getParameterTypes();
                if (method.isBridge() || method.isSynthetic()
                        || method.getReturnType() == void.class || method.getReturnType().isPrimitive()
                        || parameters.length != 6 || parameters[0] != long.class
                        || parameters[1].isPrimitive() || !hasAdBreaksListField(parameters[1])
                        || parameters[2] != String.class || parameters[3] != String.class
                        || parameters[4].isPrimitive() || parameters[5] != List.class) {
                    continue;
                }
                if (match != null) return null;
                match = method;
            } catch (Throwable ignored) {
                continue;
            }
        }
        return match;
    }

    private static boolean hasAdBreaksListField(Class<?> owner) {
        return findAdBreaksListField(owner) != null;
    }

    private static void putUniqueClass(DexKitBridge bridge, ClassLoader classLoader,
                                       String anchor, String symbol, Map<String, String> out,
                                       Map<String, Class<?>> resolvedClasses) {
        var matches = bridge.findClass(FindClass.create()
                .matcher(ClassMatcher.create().usingStrings(anchor)));
        if (matches == null || matches.size() != 1) {
            return;
        }
        String name = matches.get(0).getName();
        try {
            Class<?> resolved = Class.forName(name, false, classLoader);
            out.put(symbol, name);
            resolvedClasses.put(symbol, resolved);
        } catch (Throwable ignored) {
            // A DEX candidate that cannot be loaded by Netflix's classloader is not a target.
        }
    }

    static final class PauseAdEventCandidate {
        final String className;
        final String payloadTypeName;
        final String payloadFieldName;
        final boolean hasPauseAdsProducerCaller;
        final Set<String> adaptedToCandidates;

        PauseAdEventCandidate(String className,
                              String payloadTypeName,
                              String payloadFieldName,
                              boolean hasPauseAdsProducerCaller,
                              Set<String> adaptedToCandidates) {
            this.className = className;
            this.payloadTypeName = payloadTypeName;
            this.payloadFieldName = payloadFieldName;
            this.hasPauseAdsProducerCaller = hasPauseAdsProducerCaller;
            this.adaptedToCandidates = adaptedToCandidates == null
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(adaptedToCandidates));
        }
    }

    static String selectPauseAdEventCandidate(List<PauseAdEventCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() == 1) {
            return candidates.get(0).className;
        }

        // Primary disambiguator: upstream PlayerPaused event is constructed by PlayerFragment
        // eligibility logic containing "Pause Ads: " diagnostic strings.
        String primaryWinner = null;
        int primaryCount = 0;
        for (PauseAdEventCandidate candidate : candidates) {
            if (candidate != null && candidate.hasPauseAdsProducerCaller) {
                primaryWinner = candidate.className;
                primaryCount++;
            }
        }
        if (primaryCount == 1) {
            return primaryWinner;
        }

        // Fallback disambiguator: upstream event's payload field is read by an adapter method
        // that invokes another candidate's <init>(P) (upstream -> adapter -> downstream).
        Set<String> candidateNames = new HashSet<>();
        for (PauseAdEventCandidate candidate : candidates) {
            if (candidate != null && candidate.className != null) {
                candidateNames.add(candidate.className);
            }
        }
        String fallbackWinner = null;
        int fallbackCount = 0;
        for (PauseAdEventCandidate candidate : candidates) {
            if (candidate == null || candidate.className == null) {
                continue;
            }
            boolean adaptsToPeer = false;
            for (String target : candidate.adaptedToCandidates) {
                if (target != null
                        && !target.equals(candidate.className)
                        && candidateNames.contains(target)) {
                    adaptsToPeer = true;
                    break;
                }
            }
            if (adaptsToPeer) {
                fallbackWinner = candidate.className;
                fallbackCount++;
            }
        }
        return fallbackCount == 1 ? fallbackWinner : null;
    }

    private static void discoverPauseAdEventClass(DexKitBridge bridge,
                                                  ClassLoader classLoader,
                                                  Map<String, String> symbols,
                                                  Map<String, Class<?>> resolvedClasses) {
        ClassDataList matches = bridge.findClass(FindClass.create()
                .matcher(ClassMatcher.create().usingStrings(PAUSE_EVENT_ANCHOR)));
        if (matches == null || matches.isEmpty()) {
            return;
        }

        Map<String, Class<?>> validClasses = new LinkedHashMap<>();
        Map<String, Constructor<?>> validCtors = new LinkedHashMap<>();
        Map<String, Field> validFields = new LinkedHashMap<>();
        for (ClassData match : matches) {
            String name = match.getName();
            if (name == null || validClasses.containsKey(name)) {
                continue;
            }
            Class<?> cls = loadClassQuiet(name, classLoader);
            if (cls == null) {
                continue;
            }
            Constructor<?> ctor = findUniquePayloadConstructor(cls);
            if (ctor == null) {
                continue;
            }
            Field payloadField = findUniqueField(
                    cls, field -> field.getType() == ctor.getParameterTypes()[0]);
            if (payloadField == null) {
                continue;
            }
            validClasses.put(name, cls);
            validCtors.put(name, ctor);
            validFields.put(name, payloadField);
        }

        if (validClasses.isEmpty()) {
            return;
        }
        if (validClasses.size() == 1) {
            Map.Entry<String, Class<?>> only = validClasses.entrySet().iterator().next();
            symbols.put(NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS, only.getKey());
            resolvedClasses.put(NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS, only.getValue());
            return;
        }

        // Primary check: native DexKit query for a method using a "Pause Ads: " string
        // that invokes candidate.<init>(payloadType).
        Map<String, Boolean> hasProducer = new LinkedHashMap<>();
        int producerMatches = 0;
        for (Map.Entry<String, Class<?>> entry : validClasses.entrySet()) {
            String className = entry.getKey();
            String payloadTypeName = validCtors.get(className).getParameterTypes()[0].getName();
            boolean found = false;
            try {
                MethodDataList producers = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .usingStrings(Collections.singletonList(PAUSE_PRODUCER_PREFIX),
                                        StringMatchType.StartsWith)
                                .addInvoke(MethodMatcher.create()
                                        .declaredClass(className)
                                        .name("<init>")
                                        .paramTypes(payloadTypeName))));
                found = producers != null && !producers.isEmpty();
            } catch (Throwable ignored) {
                found = false;
            }
            hasProducer.put(className, found);
            if (found) {
                producerMatches++;
            }
        }

        // Fallback check (only queried when primary does not yield a unique survivor):
        // find methods that read candidate X's payload field and invoke peer candidate Y.<init>(P).
        Map<String, Set<String>> adaptedTargets = new LinkedHashMap<>();
        if (producerMatches != 1) {
            Set<String> allCandidateNames = validClasses.keySet();
            for (Map.Entry<String, Class<?>> entry : validClasses.entrySet()) {
                String className = entry.getKey();
                Field payloadField = validFields.get(className);
                String payloadTypeName = payloadField.getType().getName();
                Set<String> peerTargets = new LinkedHashSet<>();
                try {
                    MethodDataList readers = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .addUsingField(FieldMatcher.create()
                                            .declaredClass(className)
                                            .name(payloadField.getName())
                                            .type(payloadTypeName), UsingType.Read)));
                    if (readers != null) {
                        for (MethodData reader : readers) {
                            for (MethodData inv : reader.getInvokes()) {
                                String targetClass = inv.getDeclaredClassName();
                                if (!inv.isConstructor()
                                        || targetClass == null
                                        || targetClass.equals(className)
                                        || !allCandidateNames.contains(targetClass)) {
                                    continue;
                                }
                                List<String> params = inv.getParamTypeNames();
                                if (params != null && params.size() == 1
                                        && payloadTypeName.equals(params.get(0))) {
                                    peerTargets.add(targetClass);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // Fail closed on fallback query errors.
                }
                adaptedTargets.put(className, peerTargets);
            }
        }

        List<PauseAdEventCandidate> candidates = new ArrayList<>(validClasses.size());
        for (Map.Entry<String, Class<?>> entry : validClasses.entrySet()) {
            String className = entry.getKey();
            Field payloadField = validFields.get(className);
            candidates.add(new PauseAdEventCandidate(
                    className,
                    payloadField.getType().getName(),
                    payloadField.getName(),
                    Boolean.TRUE.equals(hasProducer.get(className)),
                    adaptedTargets.get(className)));
        }

        String selected = selectPauseAdEventCandidate(candidates);
        if (selected != null) {
            Class<?> resolved = validClasses.get(selected);
            if (resolved != null) {
                symbols.put(NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS, selected);
                resolvedClasses.put(NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS, resolved);
            }
        }
    }

    /**
     * Rebinds a cached semantic result to a live Method object. The cache stores only names;
     * reflection revalidates the full signature and uniqueness on every process start.
     */
    private static Method resolveCachedVodMethod(Map<String, String> symbols,
                                                  ClassLoader classLoader) {
        String className = symbols.get(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS);
        String methodName = symbols.get(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD);
        if (className == null || methodName == null) return null;
        try {
            Class<?> owner = Class.forName(className, false, classLoader);
            return findUniqueIngestMethod(owner, methodName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findUniqueIngestMethod(Class<?> owner, String methodName) {
        if (owner == null) return null;
        Method match = null;
        for (Method method : safeDeclaredMethods(owner)) {
            try {
                Class<?>[] parameters = method.getParameterTypes();
                if (methodName != null && !methodName.equals(method.getName())) continue;
                if (method.isBridge() || method.isSynthetic()
                        || method.getReturnType() == void.class || method.getReturnType().isPrimitive()
                        || parameters.length != 6 || parameters[0] != long.class
                        || parameters[1].isPrimitive() || !hasAdBreaksListField(parameters[1])
                        || parameters[2] != String.class || parameters[3] != String.class
                        || parameters[4].isPrimitive() || parameters[5] != List.class) {
                    continue;
                }
                if (match != null) return null;
                match = method;
            } catch (Throwable ignored) {
                continue;
            }
        }
        return match;
    }

    private static Field findUniqueListField(Class<?> owner) {
        Field match = null;
        for (Field field : safeDeclaredFields(owner)) {
            try {
                if (!List.class.isAssignableFrom(field.getType())) continue;
                if (match != null) return null;
                match = field;
            } catch (Throwable ignored) {
                continue;
            }
        }
        return match;
    }

    private static Field findAdBreaksListField(Class<?> owner) {
        if (owner == null) return null;
        Field match = null;
        for (Field field : safeDeclaredFields(owner)) {
            try {
                if (!"adBreaks".equals(field.getName())
                        || !List.class.isAssignableFrom(field.getType())) continue;
                if (match != null) return null;
                match = field;
            } catch (Throwable ignored) {
                continue;
            }
        }
        if (match != null) {
            try {
                match.setAccessible(true);
                return match;
            } catch (Throwable ignored) {
                return null;
            }
        }
        // Only accept a structural fallback when a single List field exists.
        return findUniqueListField(owner);
    }

    private static final String LOCAL_DISCOVERY_CACHE_FILE = "scarlet_runtime_discovery.json";
    private static final long MAX_LOCAL_CACHE_BYTES = 512L * 1024L;

    static File[] resolveLocalCacheFiles(String dataDir, String targetPackage) {
        String effectiveDataDir = (dataDir != null && !dataDir.isEmpty())
                ? dataDir
                : ("/data/user/0/" + targetPackage);
        return new File[]{
                new File(new File(effectiveDataDir, "cache"), LOCAL_DISCOVERY_CACHE_FILE),
                new File(new File(effectiveDataDir, "code_cache"), LOCAL_DISCOVERY_CACHE_FILE)
        };
    }

    static String[] readLocalDiscoveryCache(File[] cacheFiles) {
        if (cacheFiles == null) return null;
        for (File cacheFile : cacheFiles) {
            String[] parsed = readLocalDiscoveryCache(cacheFile);
            if (parsed != null) return parsed;
        }
        return null;
    }

    static String[] readLocalDiscoveryCache(File cacheFile) {
        if (cacheFile == null) return null;
        try {
            if (!cacheFile.isFile()) return null;
            long length = cacheFile.length();
            if (length <= 0L || length > MAX_LOCAL_CACHE_BYTES) return null;
            byte[] bytes;
            try (FileInputStream in = new FileInputStream(cacheFile);
                 ByteArrayOutputStream out = new ByteArrayOutputStream((int) length)) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                bytes = out.toByteArray();
            }
            String content = new String(bytes, StandardCharsets.UTF_8);
            int newline = content.indexOf('\n');
            if (newline <= 0 || newline + 1 >= content.length()) return null;
            String fingerprint = content.substring(0, newline).trim();
            String cacheJson = content.substring(newline + 1).trim();
            if (fingerprint.isEmpty() || cacheJson.isEmpty()) return null;
            return new String[]{fingerprint, cacheJson};
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean writeLocalDiscoveryCache(File[] cacheFiles, String fingerprint, String cacheJson) {
        if (cacheFiles == null) return false;
        for (File cacheFile : cacheFiles) {
            if (writeLocalDiscoveryCache(cacheFile, fingerprint, cacheJson)) return true;
        }
        return false;
    }

    static boolean writeLocalDiscoveryCache(File cacheFile, String fingerprint, String cacheJson) {
        if (cacheFile == null
                || fingerprint == null || fingerprint.isEmpty()
                || cacheJson == null || cacheJson.isEmpty()) {
            return false;
        }
        try {
            File parent = cacheFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            byte[] payload = (fingerprint.trim() + "\n" + cacheJson).getBytes(StandardCharsets.UTF_8);
            File tempFile = new File(parent, cacheFile.getName() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tempFile)) {
                out.write(payload);
            }
            if (!tempFile.renameTo(cacheFile)) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(cacheFile)) {
                    out.write(payload);
                }
                tempFile.delete();
            }
            return cacheFile.isFile() && cacheFile.length() > 0L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static String toCacheJson(Map<String, String> symbols) {
        return toCacheJson(symbols, 0, Collections.emptyMap());
    }

    static String toCacheJson(Map<String, String> symbols,
                              int playerRootViewId,
                              Map<Integer, String> resourceColorRoles) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\"_schema\":").append(RUNTIME_CACHE_SCHEMA);
        if (playerRootViewId != 0) {
            sb.append(",\"_playerRootViewId\":");
            appendJsonString(sb, formatHexId(playerRootViewId));
        }
        if (symbols != null) {
            for (Map.Entry<String, String> entry : symbols.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null
                        || entry.getValue().isEmpty() || entry.getKey().startsWith("_")) {
                    continue;
                }
                sb.append(',');
                appendJsonString(sb, entry.getKey());
                sb.append(':');
                appendJsonString(sb, entry.getValue());
            }
        }
        if (resourceColorRoles != null && !resourceColorRoles.isEmpty()) {
            sb.append(",\"_colors\":{");
            boolean first = true;
            for (Map.Entry<Integer, String> entry : resourceColorRoles.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                    continue;
                }
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, formatHexId(entry.getKey()));
                sb.append(':');
                appendJsonString(sb, entry.getValue());
            }
            sb.append('}');
        }
        sb.append('}');
        return sb.toString();
    }

    static boolean isCurrentCacheSchema(String json) {
        if (json == null || json.trim().isEmpty()) return false;
        try {
            Object parsed = new SimpleJsonParser(json).parse();
            if (!(parsed instanceof Map)) return false;
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object schemaObj = root.get("_schema");
            return schemaObj instanceof Number
                    && ((Number) schemaObj).intValue() == RUNTIME_CACHE_SCHEMA;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Map<String, String> parseCache(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            Object parsed = new SimpleJsonParser(json).parse();
            if (!(parsed instanceof Map)) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) parsed;
            Map<String, String> symbols = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : root.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (key != null && !key.startsWith("_")
                        && value instanceof String && !((String) value).isEmpty()) {
                    symbols.put(key, (String) value);
                }
            }
            return symbols.isEmpty() ? null : symbols;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Map<Integer, String> parseCachedColors(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyMap();
        try {
            Object parsed = new SimpleJsonParser(json).parse();
            if (!(parsed instanceof Map)) return Collections.emptyMap();
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object colObj = root.get("_colors");
            if (!(colObj instanceof Map)) return Collections.emptyMap();
            @SuppressWarnings("unchecked")
            Map<String, Object> rawCol = (Map<String, Object>) colObj;
            Map<Integer, String> colors = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : rawCol.entrySet()) {
                int id = parseHexOrInt(entry.getKey());
                if (id != 0 && entry.getValue() instanceof String
                        && VALID_COLOR_ROLES.contains(entry.getValue())) {
                    colors.put(id, (String) entry.getValue());
                }
            }
            return colors;
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
    }

    static int parseCachedPlayerRootViewId(String json) {
        if (json == null || json.trim().isEmpty()) return 0;
        try {
            Object parsed = new SimpleJsonParser(json).parse();
            if (!(parsed instanceof Map)) return 0;
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) parsed;
            return parseHexOrInt(root.get("_playerRootViewId"));
        } catch (Throwable ignored) {
            return 0;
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

    private static String formatHexId(int id) {
        return String.format(Locale.US, "0x%08x", id);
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
                    && !entry.getKey().endsWith("Interface")) continue;
            try {
                resolved.put(entry.getKey(),
                        Class.forName(entry.getValue(), false, classLoader));
            } catch (Throwable ignored) {
                return null;
            }
        }
        return resolved;
    }

    private static boolean validateCachedSymbols(Map<String, String> symbols,
                                                  ClassLoader classLoader) {
        for (Map.Entry<String, String> entry : symbols.entrySet()) {
            if (!entry.getKey().endsWith("Class")) continue;
            try {
                Class.forName(entry.getValue(), false, classLoader);
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    static String computeDexFingerprint(String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) return null;
        File file = new File(apkPath);
        if (!file.isFile()) return null;
        try (ZipFile zipFile = new ZipFile(file)) {
            ZipEntry entry = zipFile.getEntry("classes4.dex");
            if (entry == null) {
                entry = zipFile.getEntry("classes.dex");
            }
            if (entry != null) {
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
            }
        } catch (Throwable ignored) {
            // Fall back to whole-file SHA-256 for non-zip inputs.
        }
        return sha256File(apkPath);
    }

    private static String sha256File(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (FileInputStream input = new FileInputStream(new File(path))) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            StringBuilder out = new StringBuilder(64);
            for (byte value : digest.digest()) out.append(String.format(Locale.US, "%02x", value & 0xff));
            return out.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // ART-safe reflection helpers
    // -------------------------------------------------------------------------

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

    private static Class<?>[] safeGetInterfaces(Class<?> owner) {
        if (owner == null) return new Class<?>[0];
        try {
            return owner.getInterfaces();
        } catch (Throwable ignored) {
            return new Class<?>[0];
        }
    }

    private static Class<?> safeGetSuperclass(Class<?> owner) {
        if (owner == null) return null;
        try {
            return owner.getSuperclass();
        } catch (Throwable ignored) {
            return null;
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

    private static Type safeGenericParamType(Method method, int index) {
        if (method == null || index < 0) return null;
        try {
            Type[] params = method.getGenericParameterTypes();
            return index < params.length ? params[index] : null;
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

    private static Class<?> loadClassQuiet(String name, ClassLoader classLoader) {
        if (name == null || name.isEmpty()) return null;
        try {
            return Class.forName(name, false, classLoader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void putLoadedClass(String className, ClassLoader classLoader,
                                       String symbolKey, Map<String, String> symbols,
                                       Map<String, Class<?>> resolvedClasses) {
        Class<?> cls = loadClassQuiet(className, classLoader);
        if (cls != null) {
            symbols.put(symbolKey, cls.getName());
            resolvedClasses.put(symbolKey, cls);
        }
    }

    private static Class<?> extractFirstTypeArg(Type genericType) {
        if (!(genericType instanceof ParameterizedType)) return null;
        Type[] args = ((ParameterizedType) genericType).getActualTypeArguments();
        if (args.length != 1) return null;
        Type arg = args[0];
        if (arg instanceof Class<?>) {
            return (Class<?>) arg;
        }
        if (arg instanceof java.lang.reflect.WildcardType) {
            Type[] upper = ((java.lang.reflect.WildcardType) arg).getUpperBounds();
            if (upper.length == 1 && upper[0] instanceof Class<?>) {
                return (Class<?>) upper[0];
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Live-verified Group 1-6 discovery helpers (Hawkins, Compose, Views, Player, AdBreak)
    // -------------------------------------------------------------------------

    private static void discoverAdPlaygraphBreakClass(
            DexKitBridge bridge,
            ClassLoader classLoader,
            Class<?> broker,
            Map<String, String> symbols,
            Map<String, Class<?>> resolvedClasses
    ) {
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

        ClassData brokerData = null;
        try {
            brokerData = bridge.getClassData(broker.getName());
        } catch (Throwable ignored) {
            // Fall through.
        }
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

        putUniqueClassByMatcher(bridge, classLoader, "adPlaygraphBreakClass", symbols,
                resolvedClasses, ClassMatcher.create().fields(FieldsMatcher.create()
                        .add(FieldMatcher.create().type("long"))
                        .add(FieldMatcher.create().type("java.util.List"))
                        .add(FieldMatcher.create().type("boolean"))
                        .add(FieldMatcher.create().type(
                                ClassMatcher.create().className("AdBreakPresentationType",
                                        StringMatchType.Contains)))));
    }

    private static boolean isPlaygraphBreakCandidate(Class<?> cls) {
        if (cls == null || cls.isInterface() || cls.isPrimitive() || cls.isEnum()) return false;
        boolean hasLong = false;
        boolean hasList = false;
        boolean hasBoolean = false;
        for (Field f : safeDeclaredFields(cls)) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            try {
                Class<?> t = f.getType();
                if (t == long.class) hasLong = true;
                else if (List.class.isAssignableFrom(t)) hasList = true;
                else if (t == boolean.class) hasBoolean = true;
            } catch (Throwable ignored) {
                continue;
            }
        }
        return hasLong && hasList && hasBoolean;
    }

    private static void bindAdPlaygraphBreakFields(Class<?> breakClass,
                                                   Map<String, String> symbols,
                                                   Map<String, Field> fields) {
        putField(symbols, fields, "adPlaygraphBreakLocationField",
                findSemanticField(breakClass, "locationMs", long.class,
                        findUniqueField(breakClass, long.class)));
        putField(symbols, fields, "adPlaygraphBreakTypeField",
                findUniqueField(breakClass, f -> {
                    Class<?> t = f.getType();
                    return t.isEnum() || t.getName().contains("AdBreakPresentationType");
                }));
        putField(symbols, fields, "adPlaygraphBreakSegmentsField",
                findSemanticField(breakClass, "ads", List.class,
                        findUniqueListField(breakClass)));
        putField(symbols, fields, "adPlaygraphBreakHydratedField",
                findSemanticField(breakClass, "isHydrated", boolean.class,
                        findUniqueField(breakClass, boolean.class)));
    }

    private static void discoverHawkinsColorClass(DexKitBridge bridge,
                                                  ClassLoader classLoader,
                                                  Map<String, String> symbols,
                                                  Map<String, Class<?>> resolvedClasses) {
        try {
            // R8 may inline the diagnostic string into unrelated Compose void callers, so filter
            // candidates to classes that actually declare the unique static (Token.Color, Composer) -> long
            // resolver contract.
            ClassDataList matches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings("Could not find base color values")));
            if (matches == null || matches.isEmpty()) return;
            List<Class<?>> candidates = new ArrayList<>();
            for (ClassData cd : matches) {
                Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                if (resolveHawkinsComposeColorMethod(cls) != null) {
                    candidates.add(cls);
                }
            }
            if (candidates.size() == 1) {
                putClass(symbols, resolvedClasses,
                        NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS, candidates.get(0));
            }
        } catch (Throwable ignored) {
            // Fail closed.
        }
    }

    private static void discoverHawkinsViewColorClass(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> hawkinsColor = resolvedClasses.get(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS);
        Method composeColor = resolveHawkinsComposeColorMethod(hawkinsColor);
        Class<?> composeTokenColor = composeColor == null ? null : composeColor.getParameterTypes()[0];

        try {
            // Builds where the 1-arg dark helper remains on the view color class alongside the
            // 3-arg appearance resolver. Validate the class declares the Hawkins view color
            // contract so R8-inlined callers (e.g., ViewHolders carrying only the error string)
            // are rejected.
            ClassDataList darkMatches = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .usingStrings("Could not find dark color values for base theme")));
            if (darkMatches != null && !darkMatches.isEmpty()) {
                List<Class<?>> candidates = new ArrayList<>();
                for (ClassData cd : darkMatches) {
                    Class<?> cls = loadClassQuiet(cd.getName(), classLoader);
                    if (isHawkinsViewColorResolverClass(cls, composeTokenColor)) {
                        candidates.add(cls);
                    }
                }
                if (candidates.size() == 1) {
                    putClass(symbols, resolvedClasses,
                            NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_CLASS, candidates.get(0));
                    return;
                }
            }

            // Builds (e.g. 9.96.1+) where R8 inlined the 1-arg dark overload into its caller,
            // leaving only the 3-arg Kotlin default-args resolver (Token.Color, Theme, int) -> int
            // emitting "Could not find " + ... + " color values".
            if (composeTokenColor == null) return;
            MethodDataList multiMatches = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.STATIC)
                            .returnType("int")
                            .paramTypes(composeTokenColor.getName(), (String) null, "int")
                            .usingStrings("Could not find ", " color values")));
            if (multiMatches == null || multiMatches.isEmpty()) return;

            Set<Class<?>> candidates = new LinkedHashSet<>();
            for (MethodData md : multiMatches) {
                Class<?> cls = loadClassQuiet(md.getDeclaredClassName(), classLoader);
                if (isHawkinsViewColorResolverClass(cls, composeTokenColor)) {
                    candidates.add(cls);
                }
            }
            if (candidates.size() == 1) {
                putClass(symbols, resolvedClasses,
                        NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_CLASS,
                        candidates.iterator().next());
            }
        } catch (Throwable ignored) {
            // Fail closed.
        }
    }

    private static void discoverHawkinsTypographyClass(DexKitBridge bridge,
                                                       ClassLoader classLoader,
                                                       Map<String, String> symbols,
                                                       Map<String, Class<?>> resolvedClasses) {
        Class<?> viewTypo = resolvedClasses.get(NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS);
        Class<?> textStyle = resolvedClasses.get(NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_CLASS);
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
                symbols.put(NetflixRuntimeSymbols.SYM_HAWKINS_TYPOGRAPHY_CLASS, resolved.getName());
                resolvedClasses.put(NetflixRuntimeSymbols.SYM_HAWKINS_TYPOGRAPHY_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Fail closed.
        }
    }

    private static void discoverHawkinsColorMapTarget(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> hawkinsColor = resolvedClasses.get(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS);
        Method composeColor = resolveHawkinsComposeColorMethod(hawkinsColor);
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
                    symbols.put(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_MAP_CLASS, mapClass.getName());
                    resolvedClasses.put(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_MAP_CLASS, mapClass);
                    symbols.put(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_MAP_METHOD, hit.getName());
                }
            }
        } catch (Throwable ignored) {
            // Optional guard.
        }
    }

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
            if (matches != null && !matches.isEmpty()) {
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
                        symbols.put(NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS,
                                factory.getName());
                        resolvedClasses.put(NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS,
                                factory);
                        symbols.put(NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD,
                                hit.getName());
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to direct returnType matcher.
        }
        putUniqueClassByMatcher(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, symbols, resolvedClasses,
                ClassMatcher.create().methods(MethodsMatcher.create().add(
                        MethodMatcher.create()
                                .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                                .returnType(PARCELABLE_MUTABLE_STATE_NAME)
                                .paramTypes("java.lang.Object"))));
    }

    private static void discoverComposeShapeFactory(DexKitBridge bridge,
                                                    ClassLoader classLoader,
                                                    Map<String, String> symbols,
                                                    Map<String, Class<?>> resolvedClasses) {
        Class<?> cornerClass = resolvedClasses.get(NetflixRuntimeSymbols.SYM_COMPOSE_CORNER_CLASS);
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
                String owner = md.getDeclaredClassName();
                if (!seen.add(owner)) continue;
                String ret = md.getReturnTypeName();
                if (ret == null || "void".equals(ret) || isPrimitiveName(ret)) continue;
                Class<?> cls = loadClassQuiet(owner, classLoader);
                if (cls == null) continue;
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
                symbols.put(NetflixRuntimeSymbols.SYM_COMPOSE_SHAPE_FACTORY_CLASS, resolved.getName());
                resolvedClasses.put(NetflixRuntimeSymbols.SYM_COMPOSE_SHAPE_FACTORY_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Optional Compose shape hook.
        }
    }

    private static void discoverComposeBorderModClass(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> borderNode = resolvedClasses.get(NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_NODE_CLASS);
        if (borderNode == null) return;
        try {
            MethodDataList callers = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                            .paramCount(4)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(borderNode.getName())
                                    .name("<init>"))));
            if (callers != null && !callers.isEmpty()) {
                Set<String> ownerNames = new LinkedHashSet<>();
                for (MethodData md : callers) {
                    String owner = md.getDeclaredClassName();
                    if (!owner.equals(borderNode.getName())) {
                        ownerNames.add(owner);
                    }
                }
                if (ownerNames.size() == 1) {
                    putLoadedClass(ownerNames.iterator().next(), classLoader,
                            NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_MOD_CLASS,
                            symbols, resolvedClasses);
                    return;
                }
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
                        NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS,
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
                symbols.put(NetflixRuntimeSymbols.SYM_COMPOSE_SPACED_BY_CLASS, resolved.getName());
                resolvedClasses.put(NetflixRuntimeSymbols.SYM_COMPOSE_SPACED_BY_CLASS, resolved);
            }
        } catch (Throwable ignored) {
            // Optional Compose spacing hook.
        }
    }

    private static void discoverEpoxySpacingDecorator(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> unobf = loadClassQuiet("com.airbnb.epoxy.EpoxyItemSpacingDecorator", classLoader);
        if (unobf != null) {
            symbols.put(NetflixRuntimeSymbols.SYM_EPOXY_SPACING_DECORATOR_CLASS, unobf.getName());
            resolvedClasses.put(NetflixRuntimeSymbols.SYM_EPOXY_SPACING_DECORATOR_CLASS, unobf);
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
            candidates = narrowClassData(candidates, cd -> classWritesAllRectEdges(cd));
            candidates = narrowClassData(candidates, cd ->
                    classUsesTypeOrString(cd, "androidx.recyclerview.widget.GridLayoutManager")
                            && classUsesTypeOrString(cd, "androidx.recyclerview.widget.LinearLayoutManager"));
            candidates = narrowClassData(candidates, cd ->
                    classInvokesMethod(cd, null, "canScrollHorizontally")
                            && classInvokesMethod(cd, null, "canScrollVertically"));
            candidates = narrowClassData(candidates, cd -> classHasIntAndMultipleBooleans(cd));

            if (candidates.size() == 1) {
                putLoadedClass(candidates.get(0).getName(), classLoader,
                        NetflixRuntimeSymbols.SYM_EPOXY_SPACING_DECORATOR_CLASS,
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
                        NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_HELPER_CLASS,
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
                        NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_PROVIDER_CLASS,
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
                NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_ATTRS_CLASS, symbols, resolvedClasses,
                "NetflixButtonAttributes(strokeColor=");
        Class<?> buttonAttrs = resolvedClasses.get(NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_ATTRS_CLASS);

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
                                NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_VIEW_CLASS,
                                symbols, resolvedClasses);
                    }
                }
            } catch (Throwable ignored) {
                // Optional.
            }
        }

        Class<?> buttonView = resolvedClasses.get(NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_VIEW_CLASS);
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
                                NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_OUTLINE_CLASS,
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
                                    NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS,
                                    symbols, resolvedClasses);
                        }
                    }
                } catch (Throwable ignored) {
                    // Optional.
                }
            }
        }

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
                            NetflixRuntimeSymbols.SYM_NETFLIX_CARD_OUTLINE_CLASS,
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
                NetflixRuntimeSymbols.SYM_NETFLIX_TEXT_VIEW_CLASS, symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass("androidx.appcompat.widget.AppCompatTextView")
                        .addMethod(MethodMatcher.create().name("setTextOrGone")));
    }

    private static void discoverNetflixActivityTarget(DexKitBridge bridge,
                                                      ClassLoader classLoader,
                                                      Map<String, String> symbols,
                                                      Map<String, Class<?>> resolvedClasses) {
        Class<?> netflixAct = loadClassQuiet(NETFLIX_ACTIVITY_NAME, classLoader);
        if (netflixAct == null) {
            Class<?> playerAct = resolvedClasses.get(NetflixRuntimeSymbols.SYM_PLAYER_ACTIVITY_CLASS);
            if (playerAct != null) {
                Class<?> cur = safeGetSuperclass(playerAct);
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
                    cur = safeGetSuperclass(cur);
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

        Method named = safeGetDeclaredMethod(netflixAct, "isPlayerActivity");
        if (named != null && named.getReturnType() == boolean.class) {
            symbols.put("netflixActivityIsPlayerActivityMethod", named.getName());
            return;
        }

        Class<?> playerAct = resolvedClasses.get(NetflixRuntimeSymbols.SYM_PLAYER_ACTIVITY_CLASS);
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
                int dollar = cd.getName().indexOf('$');
                if (dollar > 0) {
                    Class<?> outer = loadClassQuiet(cd.getName().substring(0, dollar), classLoader);
                    if (outer != null && android.app.Activity.class.isAssignableFrom(outer)
                            && seen.add(outer.getName())) {
                        activityCandidates.add(outer);
                        continue;
                    }
                }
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
                symbols.put(NetflixRuntimeSymbols.SYM_PLAYER_AUX_HOST_CLASS, resolved.getName());
                resolvedClasses.put(NetflixRuntimeSymbols.SYM_PLAYER_AUX_HOST_CLASS, resolved);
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
                        NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_CANVAS_CLASS,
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
            cur = safeGetSuperclass(cur);
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // DexKit narrowing utilities
    // -------------------------------------------------------------------------

    private static List<ClassData> narrowClassData(List<ClassData> candidates,
                                                   Predicate<ClassData> predicate) {
        if (candidates.size() <= 1) return candidates;
        List<ClassData> matched = new ArrayList<>();
        for (ClassData cd : candidates) {
            try {
                if (predicate.test(cd)) matched.add(cd);
            } catch (Throwable ignored) {
                // Skip unreadable candidate.
            }
        }
        return matched.isEmpty() ? candidates : matched;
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
                if (methodName.equals(inv.getName())
                        && (ownerClassOrNull == null
                        || ownerClassOrNull.equals(inv.getDeclaredClassName()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean classWritesAllRectEdges(ClassData cd) {
        Set<String> edges = new HashSet<>();
        for (MethodData md : cd.getMethods()) {
            for (UsingFieldData ufd : md.getUsingFields()) {
                FieldData fd = ufd.getField();
                if ("android.graphics.Rect".equals(fd.getDeclaredClassName())) {
                    String fn = fd.getName();
                    if ("left".equals(fn) || "top".equals(fn)
                            || "right".equals(fn) || "bottom".equals(fn)) {
                        edges.add(fn);
                    }
                }
            }
        }
        return edges.size() == 4;
    }

    private static boolean classHasIntAndMultipleBooleans(ClassData cd) {
        int ints = 0;
        int bools = 0;
        for (FieldData fd : cd.getFields()) {
            if (Modifier.isStatic(fd.getModifiers())) continue;
            if ("int".equals(fd.getTypeName())) ints++;
            else if ("boolean".equals(fd.getTypeName())) bools++;
        }
        return ints >= 1 && bools >= 4;
    }

    private static boolean classUsesString(ClassData cd, String needle) {
        for (MethodData md : cd.getMethods()) {
            if (methodUsesString(md, needle)) return true;
        }
        return false;
    }

    private static boolean methodUsesString(MethodData md, String needle) {
        List<String> strs = md.getUsingStrings();
        return strs != null && strs.contains(needle);
    }

    private static boolean classUsesTypeOrString(ClassData cd, String needle) {
        for (MethodData md : cd.getMethods()) {
            if (needle.equals(md.getReturnTypeName())) return true;
            for (String p : md.getParamTypeNames()) {
                if (needle.equals(p)) return true;
            }
            for (MethodData inv : md.getInvokes()) {
                if (needle.equals(inv.getDeclaredClassName())
                        || needle.equals(inv.getReturnTypeName())) {
                    return true;
                }
                for (String p : inv.getParamTypeNames()) {
                    if (needle.equals(p)) return true;
                }
            }
            for (UsingFieldData ufd : md.getUsingFields()) {
                if (needle.equals(ufd.getField().getDeclaredClassName())
                        || needle.equals(ufd.getField().getTypeName())) {
                    return true;
                }
            }
        }
        for (FieldData fd : cd.getFields()) {
            if (needle.equals(fd.getTypeName())) return true;
        }
        return false;
    }

    private static Set<String> collectConstructedClasses(ClassData cd) {
        Set<String> out = new LinkedHashSet<>();
        for (MethodData md : cd.getMethods()) {
            for (MethodData inv : md.getInvokes()) {
                if (inv.isConstructor()) out.add(inv.getDeclaredClassName());
            }
        }
        return out;
    }

    private static boolean isPrimitiveName(String typeName) {
        return "boolean".equals(typeName) || "byte".equals(typeName) || "short".equals(typeName)
                || "char".equals(typeName) || "int".equals(typeName) || "long".equals(typeName)
                || "float".equals(typeName) || "double".equals(typeName);
    }

    private static boolean isJdkOrAndroidClass(String name) {
        return name == null || name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("android.") || name.startsWith("androidx.")
                || name.startsWith("kotlin.") || name.startsWith("kotlinx.")
                || name.startsWith("dalvik.");
    }

    private static Map<Integer, String> buildPaletteRoleMap() {
        Map<Integer, String> m = new HashMap<>();
        m.put(0xFFE50914, "accent");
        m.put(0xFFE52115, "accent");
        m.put(0xFFF6121D, "accent");
        m.put(0xFFD0021B, "accent");
        m.put(0xFFB20710, "accent_pressed");
        m.put(0xFFC11119, "accent_pressed");
        m.put(0xFF000000, "background_black");
        m.put(0xE7000000, "background_black");
        m.put(0xFF121212, "nav_bar");
        m.put(0xFF0F0F0F, "surface_low");
        m.put(0xFF161616, "surface_low");
        m.put(0xFF1A1A1A, "surface_low");
        m.put(0xFF1F1F1F, "surface");
        m.put(0xFF212121, "surface");
        m.put(0xFF221F1F, "surface");
        m.put(0xFF232323, "surface");
        m.put(0xFF252525, "surface");
        m.put(0xFF262626, "surface");
        m.put(0xFF2B2B2B, "surface_high");
        m.put(0xFF2D2D2D, "surface_high");
        m.put(0xFF303030, "surface_high");
        m.put(0xFF323232, "surface_high");
        m.put(0xFF333333, "surface_high");
        m.put(0xFF414141, "surface_high");
        m.put(0xFF424242, "surface_high");
        m.put(0xFF444444, "surface_high");
        m.put(0xFF4D4D4D, "surface_high");
        m.put(0xFF4F4F4F, "surface_high");
        m.put(0x38ABABAB, "surface_high");
        m.put(0x85ABABAB, "surface_high");
        m.put(0x1AFFFFFF, "border");
        m.put(0x26FFFFFF, "border");
        m.put(0x2FFFFFFF, "border");
        m.put(0x33FFFFFF, "border");
        m.put(0x4DFFFFFF, "border");
        m.put(0xFFFFFFFF, "text_primary");
        m.put(0xFFF5F5F1, "text_primary");
        m.put(0xFFEAEAEA, "text_primary");
        m.put(0xFFE6E6E6, "text_primary");
        m.put(0xFFE5E5E5, "text_primary");
        m.put(0xE6FFFFFF, "text_primary");
        m.put(0xD9FFFFFF, "text_primary");
        m.put(0xCCFFFFFF, "text_primary");
        m.put(0xB2FFFFFF, "text_secondary");
        m.put(0xB3FFFFFF, "text_secondary");
        m.put(0x99FFFFFF, "text_secondary");
        m.put(0x7FFFFFFF, "text_secondary");
        m.put(0x4DB3B3B3, "text_secondary");
        m.put(0xFFCCCCCC, "text_secondary");
        m.put(0xFFC3C3C3, "text_secondary");
        m.put(0xFFB3B3B3, "text_secondary");
        m.put(0xFF999999, "text_secondary");
        m.put(0xFF8C8C8C, "text_secondary");
        m.put(0xFF8B8B8B, "text_secondary");
        m.put(0xFF7F7F7F, "text_secondary");
        m.put(0xFF737373, "text_secondary");
        m.put(0xFF666666, "text_secondary");
        return Collections.unmodifiableMap(m);
    }

    static String resolvePaletteRole(int argb) {
        return PALETTE_ARGB_TO_ROLE.get(argb);
    }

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
                    role = "accent_pressed";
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
