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
 * Passive diagnostic observer for Netflix ad-break callback dispatch.
 *
 * <p>Consumes {@link NetflixRuntimeTargets} discovered by DexKit (with backward-compatible
 * {@link NetflixMappingProfile} fallback). Never modifies arguments, return values, or control
 * flow.
 */
final class AdBreakCallbackProbe {
    private static final String TAG = "ProjectScarlet";
    private static final String CALLBACK_BASE =
            "com.netflix.mediaclient.service.player.streamingplayback.exostreaming."
                    + "AdBreakRequestResultCallbackWithSink";
    private static final String ERROR_STATUS_TYPE =
            "com.netflix.mediaclient.android.app.Status";
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final String apkPath;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean enabled;
    private volatile NetflixRuntimeTargets runtimeTargets;
    private volatile NetflixMappingProfile mappingProfile;
    private volatile boolean profileExplicitlySet;
    private boolean installed;
    private Field callbackField;
    private Class<?> callbackBase;

    AdBreakCallbackProbe(XposedModule module) {
        this(module, null, null, null, false);
    }

    AdBreakCallbackProbe(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    AdBreakCallbackProbe(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private AdBreakCallbackProbe(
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

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        this.runtimeTargets = targets;
        if (enabled && !installed && targets != null) {
            install();
        }
    }

    synchronized void setMappingProfile(NetflixMappingProfile profile) {
        this.mappingProfile = profile;
        this.profileExplicitlySet = true;
        if (enabled && !installed && profile != null) {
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
        NetflixRuntimeTargets targets = runtimeTargets;
        NetflixMappingProfile profile = resolveActiveProfile();
        if (targets == null && profile == null) {
            safeLog(Log.WARN,
                    "Observer refused: DexKit did not resolve ad-break callback targets.");
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            Method runMethod = null;
            if (targets != null) {
                runMethod = targets.getMethodTarget("adBreakCallbackRunMethod");
                if (runMethod == null) {
                    Class<?> callbackRunnable = targets.getClassTarget(
                            NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS);
                    if (callbackRunnable != null) {
                        runMethod = callbackRunnable.getDeclaredMethod("run");
                    }
                }
            } else if (profile != null && classLoader != null) {
                String callbackRunnableName = profile.symbol(
                        NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS);
                if (callbackRunnableName != null && !callbackRunnableName.isEmpty()) {
                    Class<?> callbackRunnable = Class.forName(
                            callbackRunnableName, false, classLoader);
                    runMethod = callbackRunnable.getDeclaredMethod("run");
                }
            }
            if (runMethod != null) {
                if (runMethod.isBridge() || runMethod.isSynthetic()
                        || runMethod.getParameterTypes().length != 0
                        || runMethod.getReturnType() != void.class) {
                    throw new NoSuchMethodException("Invalid ad-break callback run() signature");
                }
                pending.add(module.hook(runMethod).intercept(chain -> {
                    logCallbackEvent("dispatch_run", chain.getThisObject());
                    return chain.proceed();
                }));
            }

            // Optional response bridge hooks are installed only when a profile explicitly
            // supplies bridge symbols.
            if (profile != null && classLoader != null) {
                String bridgeClassName = profile.symbol("adBreakBridgeClass");
                if (bridgeClassName != null) {
                    installBridgeAndCallbackHooks(pending, profile, bridgeClassName);
                }
            }

            if (pending.isEmpty()) {
                throw new IllegalStateException("No callback probe hooks resolved");
            }

            handles.addAll(pending);
            installed = true;
            String sourceLabel = runMethod != null
                    ? runMethod.getDeclaringClass().getName()
                    : (profile != null ? "Netflix " + profile.versionName : "DexKit runtime target");
            safeLog(Log.INFO,
                    "Passive ad-break observer installed (" + pending.size()
                            + " hooks, " + sourceLabel
                            + "); all originals proceed unchanged.");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed; do not leave a partially installed probe.
                }
            }
            safeLog(Log.ERROR, "Observer installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private void installBridgeAndCallbackHooks(
            List<XposedInterface.HookHandle> pending,
            NetflixMappingProfile profile,
            String bridgeClassName
    ) throws Exception {
        Class<?> bridge = Class.forName(bridgeClassName, false, classLoader);
        callbackBase = Class.forName(CALLBACK_BASE, false, classLoader);

        callbackField = findAssignableField(bridge, callbackBase);
        if (callbackField == null) {
            throw new NoSuchFieldException("Missing callback field on " + bridgeClassName);
        }
        callbackField.setAccessible(true);

        String successResultType = profile.symbol("adBreakSuccessResultClass");
        if (successResultType != null) {
            Method resultMethod = findBridgeMethod(
                    bridge, bridgeClassName, "e", "org.json.JSONObject", successResultType);
            pending.add(module.hook(resultMethod).intercept(chain -> {
                logBridgeEvent("result_queued", chain.getThisObject(), chain.getArgs().get(1));
                return chain.proceed();
            }));
        }

        Method statusMethod = findBridgeMethod(
                bridge, bridgeClassName, "d", "org.json.JSONObject", ERROR_STATUS_TYPE);
        pending.add(module.hook(statusMethod).intercept(chain -> {
            logBridgeEvent("status_queued", chain.getThisObject(), chain.getArgs().get(1));
            return chain.proceed();
        }));

        String envelopeTypeName = profile.symbol("adBreakResultEnvelopeClass");
        String callbackImplName = profile.symbol("adBreakCallbackImplementationClass");
        if (envelopeTypeName != null && callbackImplName != null) {
            Class<?> resultEnvelope = Class.forName(envelopeTypeName, false, classLoader);
            Class<?> callbackType = Class.forName(callbackImplName, false, classLoader);
            if (!callbackBase.isAssignableFrom(callbackType)) {
                throw new ClassCastException(
                        callbackImplName + " is not an AdBreakRequestResultCallbackWithSink");
            }
            Method callbackMethod = findUniqueEnvelopeCallback(callbackType, resultEnvelope);
            pending.add(module.hook(callbackMethod).intercept(chain -> {
                Object callback = chain.getThisObject();
                logCallbackEvent("callback_enter", callback);
                try {
                    Object originalResult = chain.proceed();
                    logCallbackEvent("callback_return", callback);
                    return originalResult;
                } catch (Throwable error) {
                        logCallbackEvent(
                                "callback_throw_" + error.getClass().getSimpleName(), callback);
                        throw error;
                    }
                }));
        }
    }

    private static Method findUniqueEnvelopeCallback(Class<?> callbackType,
                                                       Class<?> envelopeType)
            throws NoSuchMethodException {
        Method match = null;
        for (Method method : callbackType.getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.isBridge() || method.isSynthetic() || method.getReturnType() != void.class
                    || parameters.length != 1 || parameters[0] != envelopeType) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException("Ambiguous callback envelope handler on "
                        + callbackType.getName());
            }
            match = method;
        }
        if (match == null) {
            throw new NoSuchMethodException("No callback envelope handler on "
                    + callbackType.getName());
        }
        return match;
    }

    private static Field findAssignableField(Class<?> owner, Class<?> targetBase) {
        Field match = null;
        for (Field field : owner.getDeclaredFields()) {
            if (targetBase.isAssignableFrom(field.getType())) {
                if (match != null) {
                    return null;
                }
                match = field;
            }
        }
        return match;
    }

    private Method findBridgeMethod(
            Class<?> bridge,
            String bridgeClassName,
            String methodName,
            String firstParameter,
            String secondParameter
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method method : bridge.getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!method.getName().equals(methodName)
                    || method.getReturnType() != void.class
                    || parameters.length != 2
                    || !parameters[0].getName().equals(firstParameter)
                    || !parameters[1].getName().equals(secondParameter)) {
                continue;
            }
            if (match != null) {
                throw new NoSuchMethodException(
                        "Ambiguous " + bridgeClassName + "." + methodName);
            }
            match = method;
        }
        if (match == null) {
            throw new NoSuchMethodException("Missing exact callback bridge method "
                    + bridgeClassName + "." + methodName);
        }
        return match;
    }

    private void logBridgeEvent(String phase, Object bridge, Object result) {
        try {
            Object callback = callbackField.get(bridge);
            String callbackType = callback == null
                    ? "null"
                    : (callbackBase.isInstance(callback)
                    ? callback.getClass().getName()
                    : "unexpected:" + callback.getClass().getName());
            int callbackId = callback == null ? 0 : System.identityHashCode(callback);
            String resultType = result == null ? "null" : result.getClass().getName();
            logBounded("phase=" + phase
                    + " callback=" + callbackType
                    + " callbackId=" + callbackId
                    + " resultType=" + resultType);
        } catch (Throwable error) {
            // Swallow diagnostic failures; never affect response dispatch.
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
        if (index > MAX_LOG_EVENTS) {
            return;
        }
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
