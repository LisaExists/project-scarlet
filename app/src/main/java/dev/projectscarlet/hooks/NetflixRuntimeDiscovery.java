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

        private Result(NetflixMappingProfile profile, String apkFingerprint,
                       String error, boolean fromCache) {
            this.profile = profile;
            this.apkFingerprint = apkFingerprint;
            this.error = error;
            this.fromCache = fromCache;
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
            return new Result(null, null, "Could not fingerprint installed Netflix APK.", false);
        }

        if (fingerprint.equalsIgnoreCase(cachedFingerprint)
                && cachedProfileJson != null && !cachedProfileJson.isEmpty()) {
            NetflixMappingProfile.ParseResult cached =
                    NetflixMappingProfile.parseJson(cachedProfileJson);
            if (cached.isValid() && validateCachedProfile(cached.profile, classLoader)) {
                return new Result(cached.profile, fingerprint, null, true);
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
                        "No unique supported ad targets were found in the installed DEX.", false);
            }

            NetflixMappingProfile profile = new NetflixMappingProfile(
                    NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                    "runtime-discovered",
                    0L,
                    classes4Sha256,
                    symbols,
                    0,
                    Collections.emptyMap(),
                    false
            );
            return new Result(profile, fingerprint, null, false);
        } catch (Throwable error) {
            String detail = error.getMessage();
            return new Result(null, fingerprint,
                    "Runtime DEX discovery failed: " + (detail == null
                            ? error.getClass().getSimpleName() : detail), false);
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
            symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, vodIngest.className);
            symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, vodIngest.methodName);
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
        List<MethodData> matches = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(anchor)));
        return matches != null && matches.size() == 1 ? matches.get(0) : null;
    }

    private static void putUniqueClass(DexKitBridge bridge, ClassLoader classLoader,
                                       String anchor, String symbol, Map<String, String> out) {
        List<ClassData> matches = bridge.findClass(FindClass.create()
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
            return data.paramCount >= 1 && data.className != null && !data.className.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean validateCachedProfile(NetflixMappingProfile profile,
                                                  ClassLoader classLoader) {
        for (Map.Entry<String, String> entry : profile.symbols.entrySet()) {
            try {
                Class.forName(entry.getValue(), false, classLoader);
            } catch (Throwable ignored) {
                // Method symbols are intentionally not treated as class names.
                if (entry.getKey().endsWith("Class")) {
                    return false;
                }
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
