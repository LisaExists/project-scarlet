package dev.projectscarlet.hooks;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.FieldsMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.UsingFieldData;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.security.MessageDigest;
import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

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
    private static final String PAUSE_METADATA_ANCHOR = "bookmarkMs";
    private static final String PLAYGRAPH_BROKER_ANCHOR = "AdsPlaygraphBroker";
    private static final String SEGMENT_TIMESTAMP_ANCHOR = "PlaylistTimestamp";
    private static final String PINOT_SERVER_ELEMENT_ANCHOR =
            "PinotSectionServerElement(data=";
    private static final String PINOT_COMPOSITE_ELEMENT_ANCHOR =
            "PinotCompositeSectionData(type=";
    private static final String CONTENT_MENU_BUILDER_ANCHOR = "contentMenu";
    private static final int RUNTIME_CACHE_SCHEMA = 9;
    private static final String BOTTOM_TAB_INTERFACE =
            "com.netflix.android.widgetry.widget.tabs.BottomTab";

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
        String fingerprint = sha256File(apkPath);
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
                    NetflixRuntimeTargets targets = new NetflixRuntimeTargets(
                            cachedClasses, cachedMethods, cachedFields, cachedConstructors,
                            cachedSymbols, Collections.emptyMap(), 0);
                    return new Result(cachedVodMethod, cachedClasses, targets,
                            fingerprint, null, true, cachedSymbolsJson);
                }
            }
        }

        try {
            ensureNativeLoaded();
            Map<String, String> symbols;
            Map<String, Class<?>> resolvedClasses = new LinkedHashMap<>();
            Method[] resolvedMethods = new Method[1];
            Map<String, Method> runtimeMethods = new LinkedHashMap<>();
            Map<String, Field> runtimeFields = new LinkedHashMap<>();
            Map<String, Constructor<?>> runtimeConstructors = new LinkedHashMap<>();
            try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
                symbols = discoverSymbols(bridge, classLoader, resolvedMethods, resolvedClasses);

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
                    symbols, Collections.emptyMap(), 0);
            return new Result(resolvedMethods[0], resolvedClasses, targets, fingerprint,
                    null, false, toCacheJson(symbols));
        } catch (Throwable error) {
            String detail = error.getMessage();
            return new Result(null, null, null, fingerprint,
                    "Runtime DEX discovery failed: " + (detail == null
                            ? error.getClass().getSimpleName() : detail), false, null);
        }
    }

    private static synchronized void ensureNativeLoaded() {
        if (!nativeLoaded) {
            System.loadLibrary("dexkit");
            nativeLoaded = true;
        }
    }

    private static Map<String, String> discoverSymbols(DexKitBridge bridge,
                                                        ClassLoader classLoader,
                                                        Method[] resolvedMethods,
                                                        Map<String, Class<?>> resolvedClasses) {
        Map<String, String> symbols = new LinkedHashMap<>();

        // The diagnostic rendering is in a nested HydrationRequestObservation class,
        // not in the ingest method itself. Resolve the anchor class, move to its enclosing
        // owner, and identify the ingest method by its complete structural contract.
        Class<?> vodAnchorClass = uniqueClass(bridge, classLoader, VOD_INGEST_ANCHOR);
        Class<?> vodIngestOwner = enclosingOwner(vodAnchorClass);
        Method executable = findUniqueVodIngestMethod(vodIngestOwner);
        if (executable != null) {
            resolvedMethods[0] = executable;
            symbols.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS,
                    executable.getDeclaringClass().getName());
            resolvedClasses.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS,
                    executable.getDeclaringClass());
            symbols.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD,
                    executable.getName());
        }

        putUniqueClass(bridge, classLoader, PAUSE_EVENT_ANCHOR,
                NetflixRuntimeSymbols.SYM_PAUSE_AD_EVENT_CLASS, symbols, resolvedClasses);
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
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS, symbols, resolvedClasses,
                "Could not find base color values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_CLASS, symbols, resolvedClasses,
                "Could not find dark color values for base theme");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_DIMEN_CLASS, symbols, resolvedClasses,
                "Could not find base dimension values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_TYPOGRAPHY_CLASS, symbols, resolvedClasses,
                " typography values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, symbols, resolvedClasses,
                "Typography token must have a value for the base theme");

        // Compose text, font, snapshot, shape and spacing models.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_TEXT_STYLE_CLASS, symbols, resolvedClasses,
                "TextStyle(color=", ", fontWeight=", ", lineHeight=");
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
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_CORNER_CLASS, symbols, resolvedClasses,
                "CornerSize(size = ", ".dp)");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_NODE_CLASS, symbols, resolvedClasses,
                "BorderModifierNodeElement(width=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, symbols, resolvedClasses,
                "BorderStroke(width=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_SPACED_BY_CLASS, symbols, resolvedClasses,
                "Arrangement#spacedAligned(", "Arrangement#SpaceAround");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_PADDING_ELEMENT_CLASS, symbols, resolvedClasses,
                "Padding must be non-negative");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_COMPOSE_PADDING_VALUES_CLASS, symbols, resolvedClasses,
                "PaddingValues(start=", ", top=", ", end=", ", bottom=");

        // Android View / Netflix widgetry and player classes.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_HELPER_CLASS, symbols, resolvedClasses,
                "|false|");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_NETFLIX_BUTTON_ATTRS_CLASS, symbols, resolvedClasses,
                "NetflixButtonAttributes(strokeColor=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_NETFLIX_IMAGE_BORDER_CLASS, symbols, resolvedClasses,
                "radius should be non negative");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_OVERLAY_HOST_CLASS, symbols, resolvedClasses,
                "NonMemberPlayerActivity");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_AUX_HOST_CLASS, symbols, resolvedClasses,
                "com.netflix.mediaclient.ui.games.impl.lightbox.LightBoxActivity.EXTRA_ITEM");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_SURFACE_CLASS, symbols, resolvedClasses,
                "PlaylistVideoView", "onStarted not in correct state to load video");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_CANVAS_CLASS, symbols, resolvedClasses,
                "SimpleVideoView", "%s detachPlaybackSession %s", "setSubtitleTrackById");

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
                    deppElementClass, elementBase);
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
        putKnownClass(classLoader, "com.netflix.mediaclient.ui.player.PlayerActivity",
                NetflixRuntimeSymbols.SYM_PLAYER_ACTIVITY_CLASS, symbols, resolvedClasses);

        discoverCallbackImplementations(bridge, classLoader, symbols, resolvedClasses);

        // Structural-only Android/Compose targets. These do not expose reliable descriptive
        // string constants, so match their superclass and complete member shapes instead.
        putUniqueClassByMatcher(bridge, classLoader,
                "composeSnapshotFactoryClass", symbols, resolvedClasses,
                ClassMatcher.create().methods(MethodsMatcher.create().add(
                        MethodMatcher.create()
                                .modifiers(Modifier.PUBLIC | Modifier.STATIC)
                                .returnType("androidx.compose.runtime.ParcelableSnapshotMutableState")
                                .paramTypes("java.lang.Object"))));

        putUniqueClassByMatcher(bridge, classLoader,
                "viewOutlineProviderClass", symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass("android.view.ViewOutlineProvider")
                        .methods(MethodsMatcher.create().add(
                                MethodMatcher.create().returnType("void")
                                        .paramTypes("android.view.View", "android.graphics.Outline")))
                        .fields(FieldsMatcher.create()
                                .add(FieldMatcher.create().type("int"))
                                .add(FieldMatcher.create().type("boolean"))
                                .add(FieldMatcher.create().type("android.graphics.Rect"))));

        putUniqueClassByMatcher(bridge, classLoader,
                "epoxySpacingDecoratorClass", symbols, resolvedClasses,
                ClassMatcher.create()
                        .superClass("androidx.recyclerview.widget.RecyclerView$ItemDecoration")
                        .methods(MethodsMatcher.create().add(
                                MethodMatcher.create().name("getItemOffsets")
                                        .returnType("void")
                                        .paramTypes("android.graphics.Rect", "android.view.View",
                                                "androidx.recyclerview.widget.RecyclerView",
                                                "androidx.recyclerview.widget.RecyclerView$State"))));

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

        Class<?> borderNodeClass = resolvedClasses.get(
                NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_NODE_CLASS);
        if (borderNodeClass != null) {
            // The border-modifier implementation is the unique Netflix/Compose class that
            // constructs the discovered BorderModifierNodeElement from a Modifier factory.
            putUniqueClassByMatcher(bridge, classLoader,
                    NetflixRuntimeSymbols.SYM_COMPOSE_BORDER_MOD_CLASS, symbols, resolvedClasses,
                    ClassMatcher.create().methods(MethodsMatcher.create().add(
                            MethodMatcher.create().returnType("androidx.compose.ui.Modifier")
                                    .usingStrings("BorderModifierNodeElement"))));
        }

        // AdBreak payload objects are not reliably named in Kotlin data-class renderings.
        // Match the broker's payload shape: one long location, one List, and one boolean flag.
        putUniqueClassByMatcher(bridge, classLoader, "adPlaygraphBreakClass", symbols,
                resolvedClasses, ClassMatcher.create().fields(FieldsMatcher.create()
                        .add(FieldMatcher.create().type("long"))
                        .add(FieldMatcher.create().type("java.util.List"))
                        .add(FieldMatcher.create().type("boolean"))));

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
        discoverDeppTargets(bridge, classLoader, classes, symbols, methods, fields);

        Class<?> advertsClass = vodIngestMethod == null
                ? null : vodIngestMethod.getParameterTypes()[1];
        Field advertsList = advertsClass == null ? null : findAdBreaksListField(advertsClass);
        if (advertsClass != null) {
            symbols.put("vodAdvertsClass", advertsClass.getName());
            classes.put("vodAdvertsClass", advertsClass);
        }
        putField(symbols, fields, "vodAdBreaksField", advertsList);

        Class<?> breakClass = classes.get("adPlaygraphBreakClass");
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

        // Hawkins Compose and Android View color resolvers.
        Class<?> hawkinsColor = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS);
        Method composeColor = findUniqueDeclaredMethod(hawkinsColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == long.class
                    && p.length == 2 && !p[0].isPrimitive() && p[1].isInterface();
        });
        putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_METHOD, composeColor);
        if (composeColor != null) {
            classes.put("composeComposerClass", composeColor.getParameterTypes()[1]);
        }

        Class<?> viewColor = classes.get(NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_CLASS);
        Method singleColor = findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 1 && !p[0].isPrimitive();
        });
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, singleColor);
        Class<?> tokenColor = singleColor == null ? null : singleColor.getParameterTypes()[0];
        if (tokenColor != null) classes.put("hawkinsTokenColorClass", tokenColor);
        Method multiColor = findUniqueDeclaredMethod(viewColor, m -> {
            Class<?>[] p = m.getParameterTypes();
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && p.length == 3 && p[0] == tokenColor && !p[1].isPrimitive()
                    && p[2] == int.class;
        });
        putMethod(symbols, methods,
                NetflixRuntimeSymbols.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, multiColor);
        if (multiColor != null) {
            classes.put("hawkinsAppearanceClass", multiColor.getParameterTypes()[1]);
        }

        // Hawkins dimensions.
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

        // Typography resolvers are keyed by their discovered return/parameter classes.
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
            Field spanField = findUniqueField(textStyle,
                    f -> f.getType().getName().endsWith(".SpanStyle"));
            Field paragraphField = findUniqueField(textStyle,
                    f -> f.getType().getName().endsWith(".ParagraphStyle"));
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

        // Compose snapshot state factory and getter/setter.
        Class<?> snapshotFactory = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS);
        if (snapshotFactory != null) {
            Method createState = findUniqueDeclaredMethod(snapshotFactory, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && p.length == 1
                        && p[0] == Object.class
                        && m.getReturnType().getName().endsWith("ParcelableSnapshotMutableState");
            });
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

        // Compose corner conversion and its scalar state.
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

        // ViewOutlineProvider fields used to retain the original shape while scaling corners.
        Class<?> outlineProvider = classes.get("viewOutlineProviderClass");
        if (outlineProvider != null) {
            putField(symbols, fields, NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_RADIUS_FIELD,
                    findUniqueField(outlineProvider, int.class));
            putField(symbols, fields, NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD,
                    findUniqueField(outlineProvider, boolean.class));
            putField(symbols, fields, NetflixRuntimeSymbols.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD,
                    findUniqueField(outlineProvider, android.graphics.Rect.class));
        }

        // UI declutter's BottomTab interface contract is stable even when implementations are
        // obfuscated. The enabled-visibility method is uniquely zero-argument boolean.
        Class<?> bottomTab = classes.get(
                NetflixRuntimeSymbols.SYM_BOTTOM_TAB_INTERFACE_CLASS);
        if (bottomTab != null) {
            Method visible = resolveBottomTabVisibilityMethod(bottomTab);
            putMethod(symbols, methods, NetflixRuntimeSymbols.SYM_BOTTOM_TAB_VISIBLE_METHOD, visible);
        }

        // This Netflix build constructs PlayerFeatureFlags directly. Intercept its constructor
        // rather than assuming a no-argument builder exists; the first 12 and final 7
        // parameters are booleans, with two identical reference parameters between them.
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

        // Rebind the Home category builder by structure. Its first parameter is the live
        // server-element class and its second parameter is the current Home state object.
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

        // Compose shape/border/spacing constructors and methods.
        Class<?> shapeFactory = classes.get(NetflixRuntimeSymbols.SYM_COMPOSE_SHAPE_FACTORY_CLASS);
        if (shapeFactory != null) {
            Method roundedAll = findUniqueDeclaredMethod(shapeFactory, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && p.length == 1
                        && p[0] == float.class
                        && m.getReturnType().getName().contains("Shape");
            });
            Method roundedEach = findUniqueDeclaredMethod(shapeFactory, m -> {
                Class<?>[] p = m.getParameterTypes();
                return Modifier.isStatic(m.getModifiers()) && p.length == 4
                        && p[0] == float.class && p[1] == float.class
                        && p[2] == float.class && p[3] == float.class
                        && m.getReturnType().getName().contains("Shape");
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
                    && p[0] == long.class && p[1] == float.class;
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

        // ViewOutlineProvider targets, found by class relationship and field layout.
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

        Class<?> epoxy = classes.get("epoxySpacingDecoratorClass");
        putMethod(symbols, methods, "epoxyGetItemOffsetsMethod",
                findUniqueDeclaredMethod(epoxy, m -> m.getReturnType() == void.class
                        && java.util.Arrays.equals(m.getParameterTypes(),
                                new Class<?>[]{android.graphics.Rect.class, android.view.View.class,
                                        androidx.recyclerview.widget.RecyclerView.class,
                                        androidx.recyclerview.widget.RecyclerView.State.class})));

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
        putMethod(symbols, methods, "netflixActivityIsPlayerActivityMethod",
                findUniqueDeclaredMethod(netflixActivity, m ->
                        "isPlayerActivity".equals(m.getName())
                                && m.getReturnType() == boolean.class
                                && m.getParameterTypes().length == 0));

        Class<?> netflixTextView = classes.get(NetflixRuntimeSymbols.SYM_NETFLIX_TEXT_VIEW_CLASS);
        putConstructor(symbols, constructors, "netflixTextViewConstructor",
                findUniqueConstructor(netflixTextView, p -> java.util.Arrays.equals(p,
                        new Class<?>[]{android.content.Context.class, android.util.AttributeSet.class,
                                int.class})));
    }

    private static Constructor<?> findUniqueConstructor(Class<?> owner,
                                                            Predicate<Class<?>[]> predicate) {
        if (owner == null || predicate == null) return null;
        Constructor<?> match = null;
        for (Constructor<?> constructor : owner.getDeclaredConstructors()) {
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
        for (Constructor<?> constructor : owner.getDeclaredConstructors()) {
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

        if (bridge != null) {
            if (sectionData == null) {
                sectionData = uniqueClass(bridge, classLoader, "PinotSectionData(__typename=");
                putClass(symbols, classes, NetflixRuntimeSymbols.SYM_PINOT_SECTION_DATA_CLASS,
                        sectionData);
            }
            if (loggingData == null) {
                loggingData = uniqueClass(bridge, classLoader, "LoggingData(__typename=");
                putClass(symbols, classes, NetflixRuntimeSymbols.SYM_PINOT_LOGGING_DATA_CLASS,
                        loggingData);
            }
        }

        // The data accessor is the unique zero-argument base method whose declared return
        // contract accepts the semantically discovered PinotSectionData implementation.
        final Class<?> resolvedSectionData = sectionData;
        final Class<?> resolvedLoggingData = loggingData;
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
            Field loggingField = bridge == null
                    ? findNamedField(sectionData,
                            symbols.get(NetflixRuntimeSymbols.SYM_PINOT_SECTION_LOGGING_FIELD))
                    : findUniqueField(resolvedSectionData, field ->
                            !Modifier.isStatic(field.getModifiers())
                                    && field.getType() == resolvedLoggingData);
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
                if (field != null && "java.lang.String".equals(field.getTypeName())) {
                    feature = field;
                }
            }
            if (feature == null || !loggingData.getName().equals(feature.getClassName())) return null;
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
        for (Field field : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())
                    && java.util.Set.class.isAssignableFrom(field.getType())) {
                hasElementTypeSet = true;
                break;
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
                Method candidate = data.getMethodInstance(classLoader);
                if (!hasDeppRegistryPredicateContract(candidate, elementBase)) continue;
                if (match != null) return null;
                candidate.setAccessible(true);
                match = candidate;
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
        for (Method method : owner.getDeclaredMethods()) {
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
            for (Field field : owner.getDeclaredFields()) {
                if (name.equals(field.getName())
                        && (expectedType == null
                        || expectedType.isAssignableFrom(field.getType())
                        || field.getType() == expectedType)) {
                    if (match != null) return null;
                    match = field;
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
        for (Field field : owner.getDeclaredFields()) {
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
        for (Constructor<?> constructor : eventClass.getDeclaredConstructors()) {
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

    static Class<?> findUniqueListContainerInterface(
            Class<?> concreteElement, Class<?> elementBase
    ) {
        if (concreteElement == null || elementBase == null) return null;
        java.util.Set<Class<?>> interfaces = new java.util.LinkedHashSet<>();
        collectInterfaces(concreteElement, interfaces);
        Class<?> match = null;
        for (Class<?> candidate : interfaces) {
            Method children = findUniqueDeclaredMethod(candidate, method ->
                    method.getParameterTypes().length == 0
                            && List.class.isAssignableFrom(method.getReturnType())
                            && isListOfElementBase(method.getGenericReturnType(), elementBase));
            if (children == null) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match;
    }

    private static void collectInterfaces(Class<?> type, java.util.Set<Class<?>> result) {
        if (type == null) return;
        for (Class<?> iface : type.getInterfaces()) {
            if (result.add(iface)) collectInterfaces(iface, result);
        }
        collectInterfaces(type.getSuperclass(), result);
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
        for (Method method : owner.getDeclaredMethods()) {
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
        for (Method method : owner.getDeclaredMethods()) {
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
        }
        return match;
    }

    private static Field findUniqueListField(Class<?> owner) {
        Field match = null;
        for (Field field : owner.getDeclaredFields()) {
            if (!List.class.isAssignableFrom(field.getType())) continue;
            if (match != null) return null;
            match = field;
        }
        return match;
    }

    private static Field findAdBreaksListField(Class<?> owner) {
        if (owner == null) return null;
        Field match = null;
        for (Field field : owner.getDeclaredFields()) {
            if (!"adBreaks".equals(field.getName())
                    || !List.class.isAssignableFrom(field.getType())) continue;
            if (match != null) return null;
            match = field;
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

    private static String toCacheJson(Map<String, String> symbols) throws Exception {
        JSONObject object = new JSONObject();
        object.put("_schema", RUNTIME_CACHE_SCHEMA);
        for (Map.Entry<String, String> entry : symbols.entrySet()) {
            object.put(entry.getKey(), entry.getValue());
        }
        return object.toString();
    }

    private static boolean isCurrentCacheSchema(String json) {
        try {
            return new JSONObject(json).optInt("_schema", 0) == RUNTIME_CACHE_SCHEMA;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Map<String, String> parseCache(String json) {
        try {
            JSONObject object = new JSONObject(json);
            Map<String, String> symbols = new LinkedHashMap<>();
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = object.opt(key);
                if (value instanceof String && !((String) value).isEmpty()) {
                    symbols.put(key, (String) value);
                }
            }
            return symbols.isEmpty() ? null : symbols;
        } catch (Throwable ignored) {
            return null;
        }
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
}
