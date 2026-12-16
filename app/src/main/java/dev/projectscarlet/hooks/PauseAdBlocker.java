package dev.projectscarlet.hooks;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runtime blocker for Netflix On-Pause display advertisements.
 *
 * <p>Resolves the {@code PlayerPaused(PauseAdsPlayerData)} event class from the active
 * {@link NetflixMappingProfile} (e.g. {@code o.nkh$V} on Netflix 9.93.0). Normal
 * pause-button handling, PiP updates, and non-ad UI subscribers only check
 * {@code instanceof PlayerPaused} and do not read its {@code PauseAdsPlayerData} payload.
 * Netflix itself passes {@code null} for ad-free accounts and kids profiles so the
 * pause-ads flow adapter emits nothing to {@code PauseAdsPrefetchPresenterImpl}.
 *
 * <p>Replacing a non-null {@code PauseAdsPlayerData} argument with {@code null}
 * prevents pause-ad GraphQL/Pinot fetches, asset prefetches, and overlay
 * presentation while leaving normal pausing and resuming completely intact.
 */
final class PauseAdBlocker {
    private static final String TAG = "ProjectScarlet";
    // Built-in Netflix 9.93.0 reference defaults preserved for static/unit contract checks
    static final String PLAYER_EVENT_BASE_CLASS = "o.nkh";
    static final String PLAYER_PAUSED_EVENT_CLASS = "o.nkh$V";
    static final String PAUSE_ADS_DATA_CLASS =
            "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData";
    static final String PAUSE_ADS_DATA_FIELD = "e";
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
    private volatile Class<?> runtimePausedEventClass;
    private boolean installed;

    PauseAdBlocker(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    PauseAdBlocker(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private PauseAdBlocker(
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

    synchronized void setRuntimePausedEventClass(Class<?> eventClass) {
        this.runtimePausedEventClass = eventClass;
        if (enabled && !installed && mappingProfile != null && eventClass != null) {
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
                debugLog(Log.WARN, "Could not unhook pause-ad blocker: "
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
                    "Pause-ad blocker refused: Netflix build has no verified mapping profile.");
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            String pausedEventClassName = profile.symbol(
                    NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS);
            if (pausedEventClassName == null || pausedEventClassName.isEmpty()) {
                throw new IllegalStateException("Missing pauseAdEventClass symbol in profile");
            }
            Class<?> pausedEventClass = runtimePausedEventClass;
            if (pausedEventClass == null) {
                throw new IllegalStateException("DexKit did not return a pause-event Class target");
            }
            if (!pausedEventClassName.equals(pausedEventClass.getName())) {
                throw new ClassCastException("Runtime pause-event Class no longer matches profile");
            }

            int dollarIdx = pausedEventClassName.indexOf(36);
            if (dollarIdx > 0) {
                Class<?> baseEventClass = pausedEventClass.getSuperclass();
                String expectedBaseName = pausedEventClassName.substring(0, dollarIdx);
                if (baseEventClass == null || !expectedBaseName.equals(baseEventClass.getName())
                        || !baseEventClass.isAssignableFrom(pausedEventClass)) {
                    throw new ClassCastException(pausedEventClassName
                            + " does not extend " + expectedBaseName);
                }
            }

            Constructor<?> constructor;
            Class<?> pauseAdsDataClass = null;
            try {
                pauseAdsDataClass = Class.forName(PAUSE_ADS_DATA_CLASS, false, classLoader);
            } catch (ClassNotFoundException ignored) {
                // R8 full-mode may obfuscate PauseAdsPlayerData; derive from unique 1-arg constructor.
            }
            if (pauseAdsDataClass != null) {
                Field dataField = findPayloadField(pausedEventClass, pauseAdsDataClass);
                if (dataField == null) {
                    throw new NoSuchFieldException("Missing PauseAdsPlayerData field on "
                            + pausedEventClassName);
                }
                constructor = pausedEventClass.getDeclaredConstructor(pauseAdsDataClass);
            } else {
                constructor = findUniquePayloadConstructor(pausedEventClass);
                if (constructor == null) {
                    throw new NoSuchMethodException("Missing unique 1-arg payload constructor on "
                            + pausedEventClassName);
                }
            }

            pending.add(module.hook(constructor).intercept(chain -> {
                if (!enabled) {
                    return chain.proceed();
                }
                Object pauseAdsData = chain.getArgs().get(0);
                if (!shouldSuppressPauseAd(pauseAdsData)) {
                    return chain.proceed();
                }
                logBounded("action=suppressed");
                return chain.proceed(new Object[]{null});
            }));

            handles.addAll(pending);
            installed = true;
            debugLog(Log.INFO, "Pause-ad blocker installed on " + pausedEventClassName
                    + ".<init> (Netflix " + profile.versionName + ").");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed; do not leave partial hooks installed.
                }
            }
            safeLog(Log.ERROR, "Pause-ad blocker installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private static Field findPayloadField(Class<?> pausedEventClass, Class<?> pauseAdsDataClass) {
        Field match = null;
        for (Field field : pausedEventClass.getDeclaredFields()) {
            if (field.getType() == pauseAdsDataClass) {
                if (match != null) {
                    return null; // Ambiguous
                }
                match = field;
            }
        }
        return match;
    }

    private static Constructor<?> findUniquePayloadConstructor(Class<?> pausedEventClass) {
        Constructor<?> match = null;
        for (Constructor<?> ctor : pausedEventClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length != 1 || params[0].isPrimitive() || params[0] == String.class) {
                continue;
            }
            if (findPayloadField(pausedEventClass, params[0]) == null) {
                continue;
            }
            if (match != null) {
                return null; // Ambiguous
            }
            match = ctor;
        }
        return match;
    }

    static boolean shouldSuppressPauseAd(Object pauseAdsPlayerData) {
        return pauseAdsPlayerData != null;
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "pause_adblock#" + index + " " + details);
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
}
);
            if (dollarIdx > 0) {
                Class<?> baseEventClass = pausedEventClass.getSuperclass();
                String expectedBaseName = pausedEventClassName.substring(0, dollarIdx);
                if (baseEventClass == null || !expectedBaseName.equals(baseEventClass.getName())
                        || !baseEventClass.isAssignableFrom(pausedEventClass)) {
                    throw new ClassCastException(pausedEventClassName
                            + " does not extend " + expectedBaseName);
                }
            }

            Constructor<?> constructor;
            Class<?> pauseAdsDataClass = null;
            try {
                pauseAdsDataClass = Class.forName(PAUSE_ADS_DATA_CLASS, false, classLoader);
            } catch (ClassNotFoundException ignored) {
                // R8 full-mode may obfuscate PauseAdsPlayerData; derive from unique 1-arg constructor.
            }
            if (pauseAdsDataClass != null) {
                Field dataField = findPayloadField(pausedEventClass, pauseAdsDataClass);
                if (dataField == null) {
                    throw new NoSuchFieldException("Missing PauseAdsPlayerData field on "
                            + pausedEventClassName);
                }
                constructor = pausedEventClass.getDeclaredConstructor(pauseAdsDataClass);
            } else {
                constructor = findUniquePayloadConstructor(pausedEventClass);
                if (constructor == null) {
                    throw new NoSuchMethodException("Missing unique 1-arg payload constructor on "
                            + pausedEventClassName);
                }
            }

            pending.add(module.hook(constructor).intercept(chain -> {
                if (!enabled) {
                    return chain.proceed();
                }
                Object pauseAdsData = chain.getArgs().get(0);
                if (!shouldSuppressPauseAd(pauseAdsData)) {
                    return chain.proceed();
                }
                logBounded("action=suppressed");
                return chain.proceed(new Object[]{null});
            }));

            handles.addAll(pending);
            installed = true;
            debugLog(Log.INFO, "Pause-ad blocker installed on " + pausedEventClassName
                    + ".<init> (Netflix " + profile.versionName + ").");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed; do not leave partial hooks installed.
                }
            }
            safeLog(Log.ERROR, "Pause-ad blocker installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private static Field findPayloadField(Class<?> pausedEventClass, Class<?> pauseAdsDataClass) {
        Field match = null;
        for (Field field : pausedEventClass.getDeclaredFields()) {
            if (field.getType() == pauseAdsDataClass) {
                if (match != null) {
                    return null; // Ambiguous
                }
                match = field;
            }
        }
        return match;
    }

    private static Constructor<?> findUniquePayloadConstructor(Class<?> pausedEventClass) {
        Constructor<?> match = null;
        for (Constructor<?> ctor : pausedEventClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length != 1 || params[0].isPrimitive() || params[0] == String.class) {
                continue;
            }
            if (findPayloadField(pausedEventClass, params[0]) == null) {
                continue;
            }
            if (match != null) {
                return null; // Ambiguous
            }
            match = ctor;
        }
        return match;
    }

    static boolean shouldSuppressPauseAd(Object pauseAdsPlayerData) {
        return pauseAdsPlayerData != null;
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "pause_adblock#" + index + " " + details);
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
}
