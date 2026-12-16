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
 * Passive observer of Netflix's ads playgraph broker (resolved from the active
 * {@link NetflixMappingProfile}, e.g. {@code o.jHP} "AdsPlaygraphBroker" on 9.93.0).
 *
 * <p>Records when hydrated ad breaks are added to or removed from the playlist map,
 * and when a break is skipped. Never alters arguments, results, or control flow,
 * and logs only counts, enum names, and flags; no tokens, URLs, titles, or account data.
 */
final class AdPlaygraphProbe {
    private static final String TAG = "ProjectScarlet";
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final String apkPath;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean enabled;
    private volatile NetflixMappingProfile mappingProfile;
    private volatile boolean profileExplicitlySet;
    private volatile Class<?> runtimeBrokerClass;
    private boolean installed;
    private Class<?> breakClass;
    private Field locationField;   // jHA.m  (long, break location ms)
    private Field typeField;       // jHA.d  (AdBreakPresentationType)
    private Field segmentsField;   // jHA.c  (List of segments)
    private Field hydratedField;   // jHA.g  (boolean)
    private Field consumedField;   // jHA.p  (boolean)
    private Field noAdField;       // jHA.l  (boolean)

    AdPlaygraphProbe(XposedModule module, ClassLoader classLoader, String apkPath) {
        this(module, classLoader, apkPath, null, false);
    }

    AdPlaygraphProbe(
            XposedModule module,
            ClassLoader classLoader,
            String apkPath,
            NetflixMappingProfile profile
    ) {
        this(module, classLoader, apkPath, profile, true);
    }

    private AdPlaygraphProbe(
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

    synchronized void setMappingProfile(NetflixMappingProfile profile) {
        this.mappingProfile = profile;
        this.profileExplicitlySet = true;
        if (enabled && !installed && profile != null) {
            install();
        }
    }

    synchronized void setRuntimeBrokerClass(Class<?> brokerClass) {
        this.runtimeBrokerClass = brokerClass;
        if (enabled && !installed && mappingProfile != null && brokerClass != null) {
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
                safeLog(Log.WARN, "Could not unhook playgraph observer: "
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
            safeLog(Log.WARN,
                    "Playgraph observer refused: Netflix build has no verified mapping profile.");
            return;
        }
        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            String brokerClassName = profile.symbol(
                    NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS);
            if (brokerClassName == null || brokerClassName.isEmpty()) {
                throw new IllegalStateException("Missing adPlaygraphBrokerClass symbol in profile");
            }
            Class<?> broker = runtimeBrokerClass;
            if (broker == null || !brokerClassName.equals(broker.getName())) {
                throw new IllegalStateException("DexKit did not provide the active playgraph broker Class");
            }

            initBreakMetadataFields(profile);

            Method add = findUniqueVoidMethod(broker, long.class, List.class);
            Method remove = findUniqueVoidMethod(broker, long.class, ArrayList.class);
            Method skipToIndex = findUniqueVoidMethod(broker, int.class, long.class, long.class);
            Method skipBreak = findUniqueVoidMethod(broker, long.class, long.class);

            pending.add(module.hook(add).intercept(chain -> {
                observeList("breaks_add", chain.getArgs().get(1));
                return chain.proceed();
            }));
            pending.add(module.hook(remove).intercept(chain -> {
                observeList("breaks_remove", chain.getArgs().get(1));
                return chain.proceed();
            }));
            pending.add(module.hook(skipToIndex).intercept(chain -> {
                logBounded("phase=skip_to_index segmentIndex=" + chain.getArgs().get(0));
                return chain.proceed();
            }));
            pending.add(module.hook(skipBreak).intercept(chain -> {
                logBounded("phase=skip_break");
                return chain.proceed();
            }));

            handles.addAll(pending);
            installed = true;
            safeLog(Log.INFO, "Passive ad-playgraph observer installed on " + brokerClassName
                    + " (Netflix " + profile.versionName + "); all originals proceed unchanged.");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                try {
                    handle.unhook();
                } catch (Throwable ignored) {
                    // Fail closed.
                }
            }
            safeLog(Log.ERROR, "Playgraph observer installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private void initBreakMetadataFields(NetflixMappingProfile profile) {
        breakClass = null;
        locationField = null;
        typeField = null;
        segmentsField = null;
        hydratedField = null;
        consumedField = null;
        noAdField = null;

        String breakClassName = profile.symbol("adPlaygraphBreakClass");
        if (breakClassName == null) {
            return;
        }
        try {
            Class<?> resolved = Class.forName(breakClassName, false, classLoader);
            locationField = findUniqueField(resolved, long.class);
            typeField = findUniqueNonPrimitiveField(resolved);
            segmentsField = findUniqueField(resolved, List.class);
            hydratedField = findUniqueField(resolved, boolean.class);
            consumedField = null;
            noAdField = null;
            if (locationField == null || typeField == null || segmentsField == null) {
                throw new NoSuchFieldException("Break metadata layout is ambiguous");
            }
            locationField.setAccessible(true);
            typeField.setAccessible(true);
            segmentsField.setAccessible(true);
            if (hydratedField != null) hydratedField.setAccessible(true);
            breakClass = resolved;
        } catch (Throwable ignored) {
            // Optional metadata fields unavailable; describeBreak degrades gracefully.
            breakClass = null;
        }
    }

    private static Method findUniqueVoidMethod(
            Class<?> owner,
            Class<?>... expectedParams
    ) throws NoSuchMethodException {
        Method match = null;
        for (Method candidate : owner.getDeclaredMethods()) {
            if (candidate.isBridge() || candidate.isSynthetic()
                    || candidate.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] params = candidate.getParameterTypes();
            if (params.length != expectedParams.length) continue;
            boolean paramsMatch = true;
            for (int i = 0; i < params.length; i++) {
                if (params[i] != expectedParams[i]) {
                    paramsMatch = false;
                    break;
                }
            }
            if (!paramsMatch) continue;
            if (match != null) {
                throw new NoSuchMethodException(
                        "Ambiguous playgraph method signature on " + owner.getName());
            }
            match = candidate;
        }
        if (match == null) {
            throw new NoSuchMethodException(
                    "Missing playgraph method signature on " + owner.getName());
        }
        return match;
    }

    private static Field findUniqueField(Class<?> owner, Class<?> expected) {
        Field match = null;
        for (Field candidate : owner.getDeclaredFields()) {
            if (candidate.getType() != expected) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match;
    }

    private static Field findUniqueNonPrimitiveField(Class<?> owner) {
        Field match = null;
        for (Field candidate : owner.getDeclaredFields()) {
            Class<?> type = candidate.getType();
            if (type.isPrimitive() || type.isArray() || type.getName().startsWith("java.")) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match;
    }

    private void observeList(String phase, Object list) {
        try {
            if (!(list instanceof List)) {
                logBounded("phase=" + phase + " listType="
                        + (list == null ? "null" : list.getClass().getName()));
                return;
            }
            List<?> items = (List<?>) list;
            StringBuilder sb = new StringBuilder("phase=").append(phase)
                    .append(" count=").append(items.size());
            int shown = 0;
            for (Object item : items) {
                if (shown++ >= 8) {
                    sb.append(" ...");
                    break;
                }
                sb.append(" [").append(describeBreak(item)).append("]");
            }
            logBounded(sb.toString());
        } catch (Throwable error) {
            // Never affect Netflix execution.
        }
    }

    private String describeBreak(Object item) {
        if (item == null || breakClass == null || !breakClass.isInstance(item)) {
            return "elem=" + (item == null ? "null" : item.getClass().getName());
        }
        try {
            List<?> segments = (List<?>) segmentsField.get(item);
            return "locMs=" + locationField.getLong(item)
                    + " type=" + typeField.get(item)
                    + " segs=" + (segments == null ? -1 : segments.size())
                    + " hydrated=" + (hydratedField == null ? "?" : hydratedField.getBoolean(item))
                    + " consumed=" + (consumedField == null ? "?" : consumedField.getBoolean(item))
                    + " noAd=" + (noAdField == null ? "?" : noAdField.getBoolean(item));
        } catch (Throwable error) {
            return "describe_failed";
        }
    }

    private void logBounded(String details) {
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "adplaygraph_probe#" + index + " " + details);
    }

    private void safeLog(int priority, String message) {
        try {
            module.log(priority, TAG, message);
        } catch (Throwable ignored) {
            // Diagnostics must never change the original execution path.
        }
    }
}
