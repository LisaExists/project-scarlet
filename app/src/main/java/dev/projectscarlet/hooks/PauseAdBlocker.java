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
 * <p>Receives the {@code PlayerPaused(PauseAdsPlayerData)} event class and its unique
 * payload constructor/field as live reflection targets discovered from the installed DEX. Normal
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
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean enabled;
    private volatile boolean debugLogging;
    private volatile Class<?> runtimePausedEventClass;
    private volatile Constructor<?> runtimePausedEventConstructor;
    private volatile Field runtimePausePayloadField;
    private boolean installed;
    private boolean refusalLogged;

    PauseAdBlocker(XposedModule module) {
        this.module = module;
    }

    void setDebugLogging(boolean enabled) {
        this.debugLogging = enabled;
    }

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        if (targets == null) {
            runtimePausedEventClass = null;
            runtimePausedEventConstructor = null;
            runtimePausePayloadField = null;
        } else {
            runtimePausedEventClass = targets.getClassTarget(
                    "pauseAdEventClass");
            runtimePausedEventConstructor = targets.getConstructorTarget("pauseAdEventConstructor");
            runtimePausePayloadField = targets.getFieldTarget("pauseAdPayloadField");
        }
        if (enabled && !installed && runtimePausedEventClass != null
                && runtimePausedEventConstructor != null && runtimePausePayloadField != null) {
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
        refusalLogged = false;
    }

    private void install() {
        Class<?> pausedEventClass = runtimePausedEventClass;
        Constructor<?> constructor = runtimePausedEventConstructor;
        Field payloadField = runtimePausePayloadField;
        if (pausedEventClass == null || constructor == null || payloadField == null) {
            if (!refusalLogged) {
                refusalLogged = true;
                safeLog(Log.WARN,
                        "Pause-ad blocker refused: DexKit did not resolve the event constructor and payload field.");
            }
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (constructor.getDeclaringClass() != pausedEventClass
                    || parameters.length != 1
                    || parameters[0] != payloadField.getType()
                    || payloadField.getDeclaringClass() != pausedEventClass) {
                throw new IllegalStateException("Pause-event constructor/field targets disagree");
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
            refusalLogged = false;
            debugLog(Log.INFO, "Pause-ad blocker installed on "
                    + pausedEventClass.getName() + ".<init> (DexKit runtime target).");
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