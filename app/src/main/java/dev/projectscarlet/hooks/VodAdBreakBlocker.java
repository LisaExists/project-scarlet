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
 * <p>Receives the exact ingest {@link Method} discovered from the installed DEX and
 * structurally validates its parameter and payload field contracts at install time.
 *
 * <p>When the manifest supplies non-empty {@code adBreaks}, this hook returns
 * {@code null} — executing Netflix's exact native ad-free code path without
 * mutating manifests, fabricating network responses, dropping callbacks, or
 * touching DRM/Widevine/entitlement state. Normal ad-free titles proceed
 * unchanged. Live/DAI streams are intentionally untouched.
 */
final class VodAdBreakBlocker {
    private static final String TAG = "ProjectScarlet";
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean enabled;
    private volatile boolean debugLogging;
    /** Exact ingest Method resolved by DexKit in the current Netflix process. */
    private volatile Method runtimeIngestMethod;
    private volatile Class<?> advertsClass;
    private volatile Field adBreaksField;
    private volatile Class<?> adBreakClass;
    private volatile Field locationMsField;
    private volatile Field isPrerollField;
    private volatile Field adsField;
    private boolean installed;

    VodAdBreakBlocker(XposedModule module) {
        this.module = module;
    }

    void setDebugLogging(boolean enabled) {
        this.debugLogging = enabled;
    }

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        if (targets == null) {
            runtimeIngestMethod = null;
            advertsClass = null;
            adBreaksField = null;
            adBreakClass = null;
            locationMsField = null;
            isPrerollField = null;
            adsField = null;
        } else {
            runtimeIngestMethod = targets.getMethodTarget(
                    "vodAdBlockerMethod");
            advertsClass = targets.getClassTarget("vodAdvertsClass");
            adBreaksField = targets.getFieldTarget("vodAdBreaksField");
            Class<?> resolvedBreakClass = targets.getClassTarget("vodAdBreakClass");
            adBreakClass = resolvedBreakClass != null
                    ? resolvedBreakClass
                    : targets.getClassTarget("adPlaygraphBreakClass");
            locationMsField = targets.getFieldTarget("vodAdBreakLocationField");
            isPrerollField = targets.getFieldTarget("vodAdBreakPrerollField");
            adsField = targets.getFieldTarget("vodAdBreakAdsField");
        }
        if (enabled && !installed && runtimeIngestMethod != null) {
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

    private void install() {
        Method ingestMethod = runtimeIngestMethod;
        if (ingestMethod == null) {
            debugLog(Log.WARN, "VOD ad blocker refused: DexKit did not resolve an ingest Method.");
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            Class<?>[] ingestParameters = ingestMethod.getParameterTypes();
            if (ingestMethod.isBridge() || ingestMethod.isSynthetic()
                    || ingestParameters.length != 6 || ingestParameters[0] != long.class
                    || ingestParameters[2] != String.class || ingestParameters[3] != String.class
                    || ingestParameters[5] != List.class) {
                throw new IllegalStateException("Runtime VOD ingest signature changed");
            }
            if (advertsClass == null || advertsClass != ingestParameters[1]
                    || adBreaksField == null
                    || adBreaksField.getDeclaringClass() != advertsClass
                    || !List.class.isAssignableFrom(adBreaksField.getType())) {
                throw new NoSuchFieldException("DexKit did not resolve the VOD adverts List field");
            }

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
            debugLog(Log.INFO, "VOD ad blocker installed on "
                    + ingestMethod.getDeclaringClass().getName() + "." + ingestMethod.getName()
                    + " using DexKit-resolved Method.");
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
