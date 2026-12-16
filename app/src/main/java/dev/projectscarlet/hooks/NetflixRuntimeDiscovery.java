package dev.projectscarlet.hooks;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.FieldsMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.MessageDigest;
import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Discovers Netflix implementation symbols from the installed DEX at runtime.
 *
 * <p>Unlike the former build registry, this resolver never compares an installed DEX hash
 * against a version-specific allow-list. Stable semantic evidence (string constants and
 * method structure) is used to locate candidates, and ambiguous matches are rejected.
 * The resulting profile is a compatibility adapter for existing hook components; it contains
 * names discovered from the current APK, not names copied from a release mapping.
 */
public final class NetflixRuntimeDiscovery {
    private static final String VOD_INGEST_ANCHOR =
            "HydrationRequestObservation(locationMs=";
    private static final String PAUSE_EVENT_ANCHOR =
            "PlayerPaused(pauseAdsPlayerData=";
    private static final String PAUSE_METADATA_ANCHOR = "bookmarkMs";
    private static final String PLAYGRAPH_BROKER_ANCHOR = "AdsPlaygraphBroker";
    private static final String SEGMENT_TIMESTAMP_ANCHOR = "PlaylistTimestamp";

    private static volatile boolean nativeLoaded;

    public static final class Result {
        public final NetflixMappingProfile profile;
        /** Exact reflected executable returned by DexKit, ready for Xposed hooking. */
        public final Method vodIngestMethod;
        /** Runtime classes resolved by DexKit and rebound from cache on each process start. */
        public final Map<String, Class<?>> resolvedClasses;
        public final String apkFingerprint;
        public final String error;
        public final boolean fromCache;
        public final String cacheJson;

        private Result(NetflixMappingProfile profile, Method vodIngestMethod,
                       Map<String, Class<?>> resolvedClasses,
                       String apkFingerprint, String error, boolean fromCache, String cacheJson) {
            this.profile = profile;
            this.vodIngestMethod = vodIngestMethod;
            this.resolvedClasses = resolvedClasses == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(resolvedClasses));
            this.apkFingerprint = apkFingerprint;
            this.error = error;
            this.fromCache = fromCache;
            this.cacheJson = cacheJson;
        }

        public boolean isUsable() {
            return profile != null;
        }
    }

    private NetflixRuntimeDiscovery() {
        throw new AssertionError("No instances");
    }

    public static Result resolve(String apkPath, ClassLoader classLoader,
                                 String classes4Sha256, String cachedFingerprint,
                                 String cachedProfileJson) {
        String fingerprint = sha256File(apkPath);
        if (fingerprint == null) {
            return new Result(null, null, null, null,
                    "Could not fingerprint installed Netflix APK.", false, null);
        }

        if (fingerprint.equalsIgnoreCase(cachedFingerprint)
                && cachedProfileJson != null && !cachedProfileJson.isEmpty()) {
            Map<String, String> cachedSymbols = parseCache(cachedProfileJson);
            Map<String, Class<?>> cachedClasses =
                    cachedSymbols == null ? null : resolveCachedClasses(cachedSymbols, classLoader);
            if (cachedSymbols != null && cachedClasses != null) {
                Method cachedVodMethod = resolveCachedVodMethod(cachedSymbols, classLoader);
                if (cachedSymbols.containsKey(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD)
                        && cachedVodMethod == null) {
                    // A stale or incomplete cache is never trusted for executable targets.
                } else {
                    NetflixMappingProfile cachedProfile = createProfile(cachedSymbols, classes4Sha256);
                    return new Result(cachedProfile, cachedVodMethod, cachedClasses, fingerprint,
                            null, true, cachedProfileJson);
                }
            }
        }

        try {
            ensureNativeLoaded();
            Map<String, String> symbols;
            Map<String, Class<?>> resolvedClasses = new LinkedHashMap<>();
            Method[] resolvedMethods = new Method[1];
            try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
                symbols = discoverSymbols(bridge, classLoader, resolvedMethods, resolvedClasses);
            }

            if (!symbols.containsKey(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS)
                    && !symbols.containsKey(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS)) {
                return new Result(null, null, resolvedClasses, fingerprint,
                        "No unique supported ad targets were found in the installed DEX.", false, null);
            }

            NetflixMappingProfile profile = createProfile(symbols, classes4Sha256);
            return new Result(profile, resolvedMethods[0], resolvedClasses, fingerprint,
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

        // A method containing this Kotlin data-class rendering is a strong semantic anchor
        // for the VOD ad hydration/ingest path. A unique match is mandatory.
        MethodData vodIngest = uniqueMethod(bridge, VOD_INGEST_ANCHOR);
        if (vodIngest != null) {
            Method executable = validateMethod(vodIngest, classLoader);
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

        putUniqueClass(bridge, classLoader, PAUSE_EVENT_ANCHOR,
                NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, symbols, resolvedClasses);
        putUniqueClass(bridge, classLoader, PAUSE_METADATA_ANCHOR,
                NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, symbols, resolvedClasses);
        putUniqueClass(bridge, classLoader, PLAYGRAPH_BROKER_ANCHOR,
                NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, symbols, resolvedClasses);
        putUniqueClass(bridge, classLoader, SEGMENT_TIMESTAMP_ANCHOR,
                NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, symbols, resolvedClasses);

        // Hawkins token resolvers. These strings are emitted by the token classes'
        // stable diagnostic paths and are independent of R8-assigned class/member names.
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
                NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, symbols, resolvedClasses,
                " typography values");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, symbols, resolvedClasses,
                "Typography token must have a value for the base theme");

        // Compose text, font, snapshot, shape and spacing models.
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
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, symbols, resolvedClasses,
                "CornerSize(size = ", ".dp)");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, symbols, resolvedClasses,
                "BorderModifierNodeElement(width=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, symbols, resolvedClasses,
                "BorderStroke(width=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, symbols, resolvedClasses,
                "Arrangement#spacedAligned(", "Arrangement#SpaceAround");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, symbols, resolvedClasses,
                "Padding must be non-negative");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, symbols, resolvedClasses,
                "PaddingValues(start=", ", top=", ", end=", ", bottom=");

        // Android View / Netflix widgetry and player classes.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS, symbols, resolvedClasses,
                "|false|");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, symbols, resolvedClasses,
                "NetflixButtonAttributes(strokeColor=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, symbols, resolvedClasses,
                "radius should be non negative");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, symbols, resolvedClasses,
                "NonMemberPlayerActivity");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, symbols, resolvedClasses,
                "com.netflix.mediaclient.ui.games.impl.lightbox.LightBoxActivity.EXTRA_ITEM");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, symbols, resolvedClasses,
                "PlaylistVideoView", "onStarted not in correct state to load video");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS, symbols, resolvedClasses,
                "SimpleVideoView", "%s detachPlaybackSession %s", "setSubtitleTrackById");

        // Pinot, Billboard, ContentBar and feature-flag state used by UI declutter.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, symbols, resolvedClasses,
                "PinotSectionData(__typename=", ", loggingData=",
                "LoggingData(__typename=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, symbols, resolvedClasses,
                "ComposeLolomoBackgroundControllerImpl",
                "billboard dominantBackgroundColor was invalid");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, symbols, resolvedClasses,
                "LolomoUiBackground", "server dominantBackgroundColor was invalid");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, symbols, resolvedClasses,
                "contentMenu", "games", "new&Hot");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, symbols, resolvedClasses,
                "PlayerFeatureFlags(brightnessControlsSupported=", ", momentsEnabled=",
                ", isMomentsForAdsPlanEnabled=");

        // Player QoL model and event classes. Inner event classes are matched on their
        // generated toString labels, then cross-checked against the shared outer event types.
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS, symbols, resolvedClasses,
                "ThumbsButtonsInput(topLevelVideoId=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS, symbols, resolvedClasses,
                "PlayerTopBarState(isVisible=", ", thumbsButtonsInput=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS, symbols, resolvedClasses,
                "ContentAdvisoryState(videoId=", ", isAdvisoryDisabled=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS, symbols, resolvedClasses,
                "PlayerBrightnessSliderState(value=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS, symbols, resolvedClasses,
                "PlayerBrightnessChangedEvent(newBrightnessValue=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_STARTED_EVENT_CLASS, symbols, resolvedClasses,
                "PlayerStarted(playbackItem=", ", brightnessValue=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS, symbols, resolvedClasses,
                "Svod(skipCreditsType=", ", isSkipCreditsVisible=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS, symbols, resolvedClasses,
                "Interrupter(isPlayFromBeginningButtonVisible=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS, symbols, resolvedClasses,
                "NextEpisodeSeamless(backgroundImageUrl=", ", thumbsButtonsInput=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnSkipCreditsButtonClick(skipCreditsType=");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnContinueWatchingClick");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnNextEpisodeButtonClick");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS, symbols, resolvedClasses,
                "OnWatchCreditsButtonClick");
        putUniqueClassByStrings(bridge, classLoader,
                NetflixMappingProfile.SYM_PLAYER_UI_STATE_CLASS, symbols, resolvedClasses,
                "PlayerUiState(topBarState=", ", eventSink=");

        // The player activity is a public Android component and is not R8-obfuscated.
        putKnownClass(classLoader, "com.netflix.mediaclient.ui.player.PlayerActivity",
                NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, symbols, resolvedClasses);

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

        putKnownClass(classLoader,
                "com.netflix.android.widgetry.widget.tabs.BottomTab",
                "bottomTabInterface", symbols, resolvedClasses);

        Class<?> flagsClass = resolvedClasses.get(
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS);
        if (flagsClass != null) {
            putUniqueClassByMatcher(bridge, classLoader,
                    NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, symbols,
                    resolvedClasses,
                    ClassMatcher.create().methods(MethodsMatcher.create().add(
                            MethodMatcher.create().modifiers(Modifier.PUBLIC)
                                    .returnType(flagsClass.getName()).paramTypes())));
        }

        Class<?> borderNodeClass = resolvedClasses.get(
                NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS);
        if (borderNodeClass != null) {
            // The border-modifier implementation is the unique Netflix/Compose class that
            // constructs the discovered BorderModifierNodeElement from a Modifier factory.
            putUniqueClassByMatcher(bridge, classLoader,
                    NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, symbols, resolvedClasses,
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

    private static MethodData uniqueMethod(DexKitBridge bridge, String anchor) {
        var matches = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(anchor)));
        return matches != null && matches.size() == 1 ? matches.get(0) : null;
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

    private static Method validateMethod(MethodData data, ClassLoader classLoader) {
        try {
            Method method = data.getMethodInstance(classLoader);
            Class<?>[] parameters = method.getParameterTypes();
            if (method.isBridge() || method.isSynthetic() || method.getReturnType() == void.class
                    || parameters.length != 6 || parameters[0] != long.class
                    || parameters[2] != String.class || parameters[3] != String.class
                    || parameters[5] != List.class || parameters[1].isPrimitive()
                    || findUniqueListField(parameters[1]) == null) {
                return null;
            }
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Rebinds a cached semantic result to a live Method object. The cache stores only names;
     * reflection revalidates the full signature and uniqueness on every process start.
     */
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
        for (Method method : owner.getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!methodName.equals(method.getName()) || method.isBridge() || method.isSynthetic()
                    || method.getReturnType() == void.class || parameters.length != 6
                    || parameters[0] != long.class || parameters[2] != String.class
                    || parameters[3] != String.class || parameters[5] != List.class
                    || parameters[1].isPrimitive() || findUniqueListField(parameters[1]) == null) {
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

    private static NetflixMappingProfile createProfile(Map<String, String> symbols,
                                                          String classes4Sha256) {
        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "runtime-discovered",
                1L,
                classes4Sha256,
                symbols,
                0,
                Collections.emptyMap(),
                false
        );
    }

    private static String toCacheJson(Map<String, String> symbols) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<String, String> entry : symbols.entrySet()) {
            object.put(entry.getKey(), entry.getValue());
        }
        return object.toString();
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
            if (!entry.getKey().endsWith("Class")) continue;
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
