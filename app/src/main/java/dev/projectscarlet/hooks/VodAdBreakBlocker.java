package dev.projectscarlet.hooks;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runtime blocker for Netflix VOD in-stream advertisements (pre-roll, mid-roll,
 * and post-roll, including multi-ad pods).
 *
 * <p>Resolves its target repository class and ingest method from the active
 * {@link NetflixMappingProfile} (e.g. {@code o.jHW.a(long, Adverts, String, String, Steering, List)}
 * on Netflix 9.93.0) and structurally validates the parameter and field contracts at install time.
 *
 * <p>When the manifest supplies non-empty {@code adBreaks}, this hook returns
 * {@code null} — executing Netflix's exact native ad-free code path without
 * mutating manifests, fabricating network responses, dropping callbacks, or
 * touching DRM/Widevine/entitlement state. Normal ad-free titles proceed
 * unchanged. Live/DAI streams are intentionally untouched.
 */
final class VodAdBreakBlocker {
    private static final String TAG = "ProjectScarlet";
    // Built-in Netflix 9.93.0 reference defaults preserved for static/unit contract checks
    static final String REPOSITORY_CLASS = "o.jHW";
    static final String ADVERTS_CLASS = "o.jCh";
    static final String AD_BREAK_CLASS = "o.jCc";
    static final String STEERING_CLASS = "o.jOV";
    static final String VOD_PROVIDER_CLASS = "o.jIt";
    static final String INGEST_METHOD = "a";
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final String apkPath;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean enabled;
    private volatile boolean debugLogging;
    private volatile NetflixMappingProfile mappingProfile;
    private volatile boolean profileExplicitlySet;
    /** Runtime Method object supplied by DexKit; bypasses obfuscated-name re-resolution. */
    private volatile Method runtimeIngestMethod;
    private boolean installed;
    private Class<?> advertsClass;
    private Field adBreaksField;
    private volatile Class<?> adBreakClass;
    private volatile Field locationMsField;
    private volatile Field isPrerollField;
    private volatile Field adsField;

    VodAdBreakBlocker(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    VodAdBreakBlocker(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private VodAdBreakBlocker(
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

    void setDebugLogging(boolean enabled) {
        this.debugLogging = enabled;
    }

    synchronized void setMappingProfile(NetflixMappingProfile profile) {
        this.mappingProfile = profile;
        this.profileExplicitlySet = true;
        if (enabled && !installed && profile != null) {
            install();
        }
    }

    synchronized void setRuntimeIngestMethod(Method method) {
        this.runtimeIngestMethod = method;
        if (enabled && !installed && mappingProfile != null) {
            install();
        }
    }

    synchronized void enable() {
        enabled = true;
        if (!installed) {
            install();
        }
    }

    synchronized void disable() {
        enabled = false;
        for (XposedInterface.HookHandle handle : handles) {
            try {
                handle.unhook();
            } catch (Throwable error) {
                debugLog(Log.WARN, "Could not unhook VOD ad blocker: "
                        + error.getClass().getSimpleName());
            }
        }
        handles.clear();
        installed = false;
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
        NetflixMappingProfile profile = resolveActiveProfile();
        if (profile == null) {
            debugLog(Log.WARN,
                    "VOD ad blocker refused: Netflix build has no verified mapping profile.");
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            String repoClassName = profile.symbol(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS);
            String ingestMethodName = profile.symbol(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD);
            Method ingestMethod = runtimeIngestMethod;
            if (ingestMethod == null) {
                if (repoClassName == null || ingestMethodName == null) {
                    throw new IllegalStateException("Missing runtime VOD ingest target");
                }
                Class<?> repository = Class.forName(repoClassName, false, classLoader);
                ingestMethod = findIngestMethod(repository, ingestMethodName);
            }
            if (repoClassName != null
                    && !repoClassName.equals(ingestMethod.getDeclaringClass().getName())) {
                throw new IllegalStateException("DexKit target owner no longer matches profile");
            }
            if (ingestMethodName != null && !ingestMethodName.equals(ingestMethod.getName())) {
                throw new IllegalStateException("DexKit target method no longer matches profile");
            }
            Class<?>[] ingestParameters = ingestMethod.getParameterTypes();
            if (ingestParameters.length != 6 || ingestParameters[0] != long.class
                    || ingestParameters[2] != String.class || ingestParameters[3] != String.class
                    || ingestParameters[5] != List.class) {
                throw new IllegalStateException("Runtime VOD ingest signature changed");
            }
            Class<?> repository = ingestMethod.getDeclaringClass();
            advertsClass = ingestParameters[1];
            adBreaksField = findUniqueListField(advertsClass);
            if (adBreaksField == null) {
                throw new NoSuchFieldException("No unique List field on VOD adverts type");
            }
            adBreakClass = null;
            locationMsField = null;
            isPrerollField = null;
            adsField = null;

            pending.add(module.hook(ingestMethod).intercept(chain -> {
                if (!enabled) {
                    return chain.proceed();
                }
                Object adverts = chain.getArgs().get(1);
                SuppressionSummary summary = inspectAdverts(adverts);
                if (!summary.shouldSuppress()) {
                    return chain.proceed();
                }
                logBounded("action=suppressed breaks=" + summary.totalBreaks
                        + " preroll=" + summary.prerollBreaks
                        + " nonPreroll=" + summary.nonPrerollBreaks
                        + " prehydratedAds=" + summary.prehydratedAds);
                return null;
            }));

            handles.addAll(pending);
            installed = true;
            debugLog(Log.INFO, "VOD ad blocker installed on " + repoClassName + "."
                    + ingestMethodName + " (Netflix " + profile.versionName + ").");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed; do not leave partial hooks installed.
                }
            }
            safeLog(Log.ERROR, "VOD ad blocker installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private static Method findIngestMethod(Class<?> repository, String methodName)
            throws NoSuchMethodException {
        Method match = null;
        for (Method method : repository.getDeclaredMethods()) {
            if (!methodName.equals(method.getName()) || method.getReturnType() == void.class) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 6
                    || params[0] != long.class
                    || params[2] != String.class
                    || params[3] != String.class
                    || params[5] != List.class) {
                continue;
            }
            if (findUniqueListField(params[1]) == null) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException(
                        "Ambiguous VOD ingest method " + repository.getName() + "." + methodName);
            }
            match = method;
        }
        if (match == null) {
            throw new NoSuchMethodException(
                    "Missing VOD ingest method " + repository.getName() + "." + methodName);
        }
        return match;
    }

    private void bindAdBreakClass(Class<?> candidate) throws NoSuchFieldException {
        Field loc = findUniqueField(candidate, long.class);
        Field preroll = findUniqueField(candidate, boolean.class);
        Field ads = findUniqueListField(candidate);
        if (loc == null || preroll == null || ads == null) {
            throw new NoSuchFieldException("AdBreak field layout is ambiguous or unsupported");
        }
        loc.setAccessible(true);
        preroll.setAccessible(true);
        ads.setAccessible(true);
        this.locationMsField = loc;
        this.isPrerollField = preroll;
        this.adsField = ads;
        this.adBreakClass = candidate;
    }

    private static Field findUniqueField(Class<?> owner, Class<?> expectedType) {
        Field match = null;
        for (Field field : owner.getDeclaredFields()) {
            if (field.getType() != expectedType) continue;
            if (match != null) return null;
            match = field;
        }
        return match;
    }

    private SuppressionSummary inspectAdverts(Object adverts) {
        if (adverts == null || advertsClass == null || !advertsClass.isInstance(adverts)) {
            return SuppressionSummary.NONE;
        }
        try {
            Object rawBreaks = adBreaksField.get(adverts);
            if (!(rawBreaks instanceof List)) {
                return SuppressionSummary.NONE;
            }
            List<?> breaks = (List<?>) rawBreaks;
            if (adBreakClass == null && !breaks.isEmpty()) {
                for (Object item : breaks) {
                    if (item != null) {
                        try {
                            bindAdBreakClass(item.getClass());
                        } catch (Throwable ignored) {
                            // Still suppress non-empty breaks even if optional metadata differs.
                        }
                        break;
                    }
                }
            }
            return summarizeBreaks(breaks, adBreakClass, locationMsField, isPrerollField, adsField);
        } catch (Throwable error) {
            return SuppressionSummary.NONE;
        }
    }

    static SuppressionSummary summarizeBreaks(
            List<?> breaks,
            Class<?> breakClass,
            Field locationMsField,
            Field isPrerollField,
            Field adsField
    ) {
        if (breaks == null || breaks.isEmpty()) {
            return SuppressionSummary.NONE;
        }
        int total = breaks.size();
        int preroll = 0;
        int nonPreroll = 0;
        int prehydratedAds = 0;
        for (Object item : breaks) {
            if (item == null
                    || breakClass == null
                    || locationMsField == null
                    || isPrerollField == null
                    || adsField == null
                    || !breakClass.isInstance(item)) {
                nonPreroll++;
                continue;
            }
            try {
                long locationMs = locationMsField.getLong(item);
                boolean isPreroll = isPrerollField.getBoolean(item);
                if (locationMs == 0L || isPreroll) {
                    preroll++;
                } else {
                    nonPreroll++;
                }
                Object ads = adsField.get(item);
                if (ads instanceof List) {
                    prehydratedAds += ((List<?>) ads).size();
                }
            } catch (Throwable ignored) {
                nonPreroll++;
            }
        }
        return new SuppressionSummary(total, preroll, nonPreroll, prehydratedAds);
    }

    private void bindAdBreakClass(Class<?> candidate) throws NoSuchFieldException {
        Field loc = findUniqueField(candidate, long.class);
        Field preroll = findUniqueField(candidate, boolean.class);
        Field ads = findUniqueListField(candidate);
        if (loc == null || preroll == null || ads == null) {
            throw new NoSuchFieldException("AdBreak field layout is ambiguous or unsupported");
        }
        loc.setAccessible(true);
        preroll.setAccessible(true);
        ads.setAccessible(true);
        this.locationMsField = loc;
        this.isPrerollField = preroll;
        this.adsField = ads;
        this.adBreakClass = candidate;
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

    private static Field findUniqueField(Class<?> owner, Class<?> type) {
        Field match = null;
        for (Field field : owner.getDeclaredFields()) {
            if (field.getType() != type) continue;
            if (match != null) return null;
            match = field;
        }
        return match;
    }

    private static Field requireField(Class<?> owner, String name, Class<?> expectedType)
            throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        if (expectedType.isPrimitive()) {
            if (field.getType() != expectedType) {
                throw new NoSuchFieldException(
                        "Unexpected type for " + owner.getName() + "." + name);
            }
        } else if (!expectedType.isAssignableFrom(field.getType())) {
            throw new NoSuchFieldException(
                    "Unexpected type for " + owner.getName() + "." + name);
        }
        field.setAccessible(true);
        return field;
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "vod_adblock#" + index + " " + details);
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
            // Diagnostics must never interfere with Netflix playback.
        }
    }

    static final class SuppressionSummary {
        static final SuppressionSummary NONE = new SuppressionSummary(0, 0, 0, 0);

        final int totalBreaks;
        final int prerollBreaks;
        final int nonPrerollBreaks;
        final int prehydratedAds;

        SuppressionSummary(
                int totalBreaks,
                int prerollBreaks,
                int nonPrerollBreaks,
                int prehydratedAds
        ) {
            this.totalBreaks = totalBreaks;
            this.prerollBreaks = prerollBreaks;
            this.nonPrerollBreaks = nonPrerollBreaks;
            this.prehydratedAds = prehydratedAds;
        }

        boolean shouldSuppress() {
            return totalBreaks > 0;
        }
    }
}
