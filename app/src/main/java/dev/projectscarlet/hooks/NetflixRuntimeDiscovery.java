package dev.projectscarlet.hooks;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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

        return symbols;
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
