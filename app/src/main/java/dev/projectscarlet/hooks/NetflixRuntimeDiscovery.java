package dev.projectscarlet.hooks;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.io.FileInputStream;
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
        public final String apkFingerprint;
        public final String error;
        public final boolean fromCache;
        public final String cacheJson;

        private Result(NetflixMappingProfile profile, String apkFingerprint,
                       String error, boolean fromCache, String cacheJson) {
            this.profile = profile;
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
            return new Result(null, null, "Could not fingerprint installed Netflix APK.", false, null);
        }

        if (fingerprint.equalsIgnoreCase(cachedFingerprint)
                && cachedProfileJson != null && !cachedProfileJson.isEmpty()) {
            Map<String, String> cachedSymbols = parseCache(cachedProfileJson);
            if (cachedSymbols != null && validateCachedSymbols(cachedSymbols, classLoader)) {
                NetflixMappingProfile cachedProfile = createProfile(
                        cachedSymbols, classes4Sha256 != null ? classes4Sha256 : fingerprint);
                return new Result(cachedProfile, fingerprint, null, true, cachedProfileJson);
            }
        }

        try {
            ensureNativeLoaded();
            Map<String, String> symbols;
            try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
                symbols = discoverSymbols(bridge, classLoader);
            }

            if (!symbols.containsKey(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS)
                    && !symbols.containsKey(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS)) {
                return new Result(null, fingerprint,
                        "No unique supported ad targets were found in the installed DEX.", false, null);
            }

            NetflixMappingProfile profile = createProfile(
                    symbols, classes4Sha256 != null ? classes4Sha256 : fingerprint);
            return new Result(profile, fingerprint, null, false, toCacheJson(symbols));
        } catch (Throwable error) {
            String detail = error.getMessage();
            return new Result(null, fingerprint,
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
                                                        ClassLoader classLoader) {
        Map<String, String> symbols = new LinkedHashMap<>();

        // A method containing this Kotlin data-class rendering is a strong semantic anchor
        // for the VOD ad hydration/ingest path. A unique match is mandatory.
        MethodData vodIngest = uniqueMethod(bridge, VOD_INGEST_ANCHOR);
        if (vodIngest != null && validateMethod(vodIngest, classLoader)) {
            symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, vodIngest.getClassName());
            symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, vodIngest.getMethodName());
        }

        putUniqueClass(bridge, classLoader, PAUSE_EVENT_ANCHOR,
                NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, symbols);
        putUniqueClass(bridge, classLoader, PAUSE_METADATA_ANCHOR,
                NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, symbols);
        putUniqueClass(bridge, classLoader, PLAYGRAPH_BROKER_ANCHOR,
                NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, symbols);
        putUniqueClass(bridge, classLoader, SEGMENT_TIMESTAMP_ANCHOR,
                NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, symbols);

        return symbols;
    }

    private static MethodData uniqueMethod(DexKitBridge bridge, String anchor) {
        var matches = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(anchor)));
        return matches != null && matches.size() == 1 ? matches.get(0) : null;
    }

    private static void putUniqueClass(DexKitBridge bridge, ClassLoader classLoader,
                                       String anchor, String symbol, Map<String, String> out) {
        var matches = bridge.findClass(FindClass.create()
                .matcher(ClassMatcher.create().usingStrings(anchor)));
        if (matches == null || matches.size() != 1) {
            return;
        }
        String name = matches.get(0).getName();
        try {
            Class.forName(name, false, classLoader);
            out.put(symbol, name);
        } catch (Throwable ignored) {
            // A DEX candidate that cannot be loaded by Netflix's classloader is not a target.
        }
    }

    private static boolean validateMethod(MethodData data, ClassLoader classLoader) {
        try {
            data.getMethodInstance(classLoader);
            List<String> parameters = data.getParamTypeNames();
            return parameters.size() == 6
                    && "long".equals(parameters.get(0))
                    && "java.lang.String".equals(parameters.get(2))
                    && "java.lang.String".equals(parameters.get(3))
                    && "java.util.List".equals(parameters.get(5))
                    && data.getClassName() != null && !data.getClassName().isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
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
