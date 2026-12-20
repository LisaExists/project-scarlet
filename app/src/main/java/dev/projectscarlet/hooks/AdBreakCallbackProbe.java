package dev.projectscarlet.hooks;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Passive diagnostic observer for Netflix ad-break result callbacks.
 *
 * <p>Only live Method objects discovered from the installed APK are hooked. No obfuscated
 * member names or guessed callback implementations are used. Every original callback proceeds
 * with its original arguments and return behavior.
 */
final class AdBreakCallbackProbe {
    private static final String TAG = "ProjectScarlet";
    private static final String CALLBACK_METHOD_PREFIX = "adBreakCallbackMethod";
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean enabled;
    private volatile NetflixRuntimeTargets runtimeTargets;
    private volatile boolean runtimeTargetsExplicitlySet;
    private boolean installed;

    AdBreakCallbackProbe(XposedModule module, ClassLoader ignoredClassLoader, String ignoredApkPath) {
        this(module, null, true);
    }

    AdBreakCallbackProbe(
            XposedModule module,
            ClassLoader ignoredClassLoader,
            String ignoredApkPath,
            NetflixRuntimeTargets targets
    ) {
        this(module, targets, true);
    }

    private AdBreakCallbackProbe(
            XposedModule module,
            NetflixRuntimeTargets targets,
            boolean runtimeTargetsExplicitlySet
    ) {
        this.module = module;
        this.runtimeTargets = targets;
        this.runtimeTargetsExplicitlySet = runtimeTargetsExplicitlySet;
    }

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        this.runtimeTargets = targets;
        this.runtimeTargetsExplicitlySet = true;
        if (enabled && !installed && targets != null) {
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
                safeLog(Log.WARN, "Could not unhook observer: "
                        + error.getClass().getSimpleName());
            }
        }
        handles.clear();
        installed = false;
    }

    private NetflixRuntimeTargets resolveRuntimeTargets() {
        if (runtimeTargets != null) return runtimeTargets;
        return runtimeTargetsExplicitlySet ? null : null;
    }

    private void install() {
        NetflixRuntimeTargets targets = resolveRuntimeTargets();
        if (targets == null) {
            safeLog(Log.WARN, "Observer refused: no validated runtime targets.");
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            for (Map.Entry<String, Method> entry : targets.getMethods().entrySet()) {
                if (!entry.getKey().startsWith(CALLBACK_METHOD_PREFIX)) continue;
                Method callbackMethod = entry.getValue();
                if (callbackMethod == null || callbackMethod.getReturnType() != void.class
                        || callbackMethod.getParameterTypes().length != 1) {
                    continue;
                }
                pending.add(module.hook(callbackMethod).intercept(chain -> {
                    Object callback = chain.getThisObject();
                    logCallbackEvent("callback_enter", callback);
                    try {
                        Object result = chain.proceed();
                        logCallbackEvent("callback_return", callback);
                        return result;
                    } catch (Throwable error) {
                        logCallbackEvent(
                                "callback_throw_" + error.getClass().getSimpleName(), callback);
                        throw error;
                    }
                }));
            }

            if (pending.isEmpty()) {
                throw new IllegalStateException("No uniquely discovered callback methods");
            }

            handles.addAll(pending);
            installed = true;
            safeLog(Log.INFO, "Passive ad-break observer installed (" + pending.size()
                    + " runtime-discovered callback hooks); originals proceed unchanged.");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed; do not leave a partially installed observer.
                }
            }
            safeLog(Log.ERROR, "Observer installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private void logCallbackEvent(String phase, Object callback) {
        String callbackType = callback == null ? "null" : callback.getClass().getName();
        int callbackId = callback == null ? 0 : System.identityHashCode(callback);
        logBounded("phase=" + phase
                + " callback=" + callbackType
                + " callbackId=" + callbackId);
    }

    private void logBounded(String details) {
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) return;
        safeLog(Log.INFO, "adbreak_probe#" + index + " " + details);
    }

    private void safeLog(int priority, String message) {
        try {
            module.log(priority, TAG, message);
        } catch (Throwable ignored) {
            // Diagnostics must never change the original Netflix execution path.
        }
    }
}
