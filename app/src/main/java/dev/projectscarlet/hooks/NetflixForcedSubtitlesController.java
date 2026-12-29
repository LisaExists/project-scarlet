package dev.projectscarlet.hooks;

import android.util.Log;
import android.util.Pair;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Client-side forced-narrative subtitle suppressor operating strictly at Netflix's
 * Media3/ExoPlayer {@code NetflixTrackSelector.selectTracks(...)} boundary.
 *
 * <p>Scope and safety invariants:
 * <ul>
 *   <li>Only checks entries that are instances of {@code SubtitleMetadata} (audio and video
 *       tracks carry base {@code TrackIdMetadata}, never {@code SubtitleMetadata}), guaranteeing
 *       zero false positives on audio or video renderers.</li>
 *   <li>Never modifies {@code Subtitle.isForcedNarrative()}, keeping Netflix's Audio &amp;
 *       Subtitles menu ("Off" option, normal subtitles, and audio switching) 100% intact.</li>
 *   <li>Installs zero hooks while disabled; toggling ON or OFF invokes
 *       {@code TrackSelector.invalidate()} on tracked live selectors so playback updates
 *       immediately without restarting.</li>
 * </ul>
 */
public final class NetflixForcedSubtitlesController {
    private static final String TAG = "ProjectScarlet";
    private static final int MAX_LOG_EVENTS = 200;

    private final XposedModule module;
    private final AtomicLong eventCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> activeHandles = new ArrayList<>();
    private final Set<Object> activeSelectors = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    private volatile NetflixRuntimeTargets runtimeTargets;
    private volatile boolean enabled;
    private volatile boolean debugLogging;
    private volatile Class<?> cachedRuntimeSelectionClass;
    private volatile Method cachedRuntimeGetFormatMethod;

    NetflixForcedSubtitlesController(XposedModule module) {
        this.module = module;
    }

    // -------------------------------------------------------------------------
    // Pure-Java policy helpers (directly callable from JVM JUnit 4 tests)
    // -------------------------------------------------------------------------

    public static boolean shouldSuppressSubtitleTrack(
            boolean isForcedNarrative,
            String trackType
    ) {
        if (isForcedNarrative) {
            return true;
        }
        if (trackType == null) {
            return false;
        }
        String normalized = trackType.trim();
        return "FORCED_NARRATIVE_SUBTITLE".equalsIgnoreCase(normalized)
                || "FORCED_NARRATIVE".equalsIgnoreCase(normalized);
    }

    public static int filterSelectTracksArrays(
            Object[] configs,
            Object[] selections,
            Predicate<Object> isForcedSelection
    ) {
        if (configs == null || selections == null || isForcedSelection == null) {
            return 0;
        }
        int len = Math.min(configs.length, selections.length);
        int suppressed = 0;
        for (int r = 0; r < len; r++) {
            if (configs[r] == null || selections[r] == null) {
                continue;
            }
            if (isForcedSelection.test(selections[r])) {
                configs[r] = null;
                selections[r] = null;
                suppressed++;
            }
        }
        return suppressed;
    }

    // -------------------------------------------------------------------------
    // Lifecycle & lazy hook management
    // -------------------------------------------------------------------------

    synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        this.runtimeTargets = targets;
        this.cachedRuntimeSelectionClass = null;
        this.cachedRuntimeGetFormatMethod = null;
        if (enabled) {
            reconcileHook();
        }
    }

    synchronized void reconfigure(boolean disableForcedSubtitles, boolean debugLogging) {
        boolean wasEnabled = this.enabled;
        this.debugLogging = debugLogging;
        this.enabled = disableForcedSubtitles;
        if (disableForcedSubtitles) {
            reconcileHook();
            if (!wasEnabled) {
                invalidateActiveSelectors();
            }
        } else {
            unhookAll();
            if (wasEnabled) {
                invalidateActiveSelectors();
            }
        }
    }

    synchronized void disable() {
        boolean wasEnabled = this.enabled;
        this.enabled = false;
        unhookAll();
        if (wasEnabled) {
            invalidateActiveSelectors();
        }
    }

    private synchronized void reconcileHook() {
        if (!enabled) {
            unhookAll();
            return;
        }
        if (!activeHandles.isEmpty()) {
            return;
        }
        NetflixRuntimeTargets targets = runtimeTargets;
        if (targets == null || module == null) {
            return;
        }

        Method selectTracks = targets.getMethodTarget(
                NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD);
        Class<?> subtitleMetadataClass = targets.getClassTarget(
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_CLASS);
        Field forcedNarrativeField = targets.getFieldTarget(
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_FORCED_NARRATIVE_FIELD);
        Field trackTypeField = targets.getFieldTarget(
                NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_TRACK_TYPE_FIELD);
        Field formatMetadataField = targets.getFieldTarget(
                NetflixRuntimeSymbols.SYM_EXO_FORMAT_METADATA_FIELD);
        Field metadataEntriesField = targets.getFieldTarget(
                NetflixRuntimeSymbols.SYM_EXO_METADATA_ENTRIES_FIELD);

        if (selectTracks == null
                || subtitleMetadataClass == null
                || forcedNarrativeField == null
                || trackTypeField == null
                || formatMetadataField == null
                || metadataEntriesField == null) {
            debugLog(Log.WARN,
                    "Forced subtitles hook skipped: incomplete runtime discovery targets.");
            return;
        }

        Class<?> formatClass = targets.getClassTarget(NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS);
        Method getFormatMethod = targets.getMethodTarget(
                NetflixRuntimeSymbols.SYM_TRACK_SELECTION_GET_FORMAT_METHOD);
        Method lengthMethod = targets.getMethodTarget(
                NetflixRuntimeSymbols.SYM_TRACK_SELECTION_LENGTH_METHOD);

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            pending.add(module.hook(selectTracks).intercept(chain -> {
                Object selector = chain.getThisObject();
                if (selector != null) {
                    activeSelectors.add(selector);
                }
                Object result = chain.proceed();
                if (!enabled || !(result instanceof Pair)) {
                    return result;
                }
                try {
                    Pair<?, ?> pair = (Pair<?, ?>) result;
                    if (!(pair.first instanceof Object[]) || !(pair.second instanceof Object[])) {
                        return result;
                    }
                    Object[] configs = (Object[]) pair.first;
                    Object[] selections = (Object[]) pair.second;
                    int suppressed = filterSelectTracksArrays(
                            configs,
                            selections,
                            selection -> isForcedNarrativeSelection(
                                    selection,
                                    formatClass,
                                    subtitleMetadataClass,
                                    forcedNarrativeField,
                                    trackTypeField,
                                    formatMetadataField,
                                    metadataEntriesField,
                                    getFormatMethod,
                                    lengthMethod
                            )
                    );
                    if (suppressed > 0) {
                        logBounded("action=suppressedForcedSubtitles slots=" + suppressed);
                    }
                } catch (Throwable error) {
                    debugLog(Log.WARN, "Forced subtitles filter error: "
                            + error.getClass().getSimpleName());
                }
                return result;
            }));
            activeHandles.addAll(pending);
            debugLog(Log.INFO, "Forced subtitles hook installed on "
                    + selectTracks.getDeclaringClass().getName() + "." + selectTracks.getName());
        } catch (Throwable error) {
            unhookHandles(pending);
            safeLog(Log.ERROR, "Forced subtitles hook failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private boolean isForcedNarrativeSelection(
            Object selection,
            Class<?> formatClass,
            Class<?> subtitleMetadataClass,
            Field forcedNarrativeField,
            Field trackTypeField,
            Field formatMetadataField,
            Field metadataEntriesField,
            Method getFormatMethod,
            Method lengthMethod
    ) {
        if (selection == null) {
            return false;
        }
        try {
            if (lengthMethod != null) {
                Object lenObj = lengthMethod.invoke(selection);
                if (!(lenObj instanceof Integer) || ((Integer) lenObj) <= 0) {
                    return false;
                }
            }
            Method effectiveGetFormat = getFormatMethod != null
                    ? getFormatMethod
                    : resolveRuntimeGetFormatMethod(selection.getClass(), formatClass);
            if (effectiveGetFormat == null) {
                return false;
            }
            Object format;
            try {
                format = effectiveGetFormat.invoke(selection, 0);
            } catch (InvocationTargetException ite) {
                if (ite.getCause() instanceof IndexOutOfBoundsException) {
                    return false;
                }
                throw ite;
            }
            if (format == null) {
                return false;
            }
            Object metadata = formatMetadataField.get(format);
            if (metadata == null) {
                return false;
            }
            Object rawEntries = metadataEntriesField.get(metadata);
            if (!(rawEntries instanceof Object[])) {
                return false;
            }
            Object[] entries = (Object[]) rawEntries;
            for (Object entry : entries) {
                if (entry == null || !subtitleMetadataClass.isInstance(entry)) {
                    continue;
                }
                boolean isForcedNarrative = forcedNarrativeField.getBoolean(entry);
                Object rawTrackType = trackTypeField.get(entry);
                String trackType = rawTrackType instanceof String ? (String) rawTrackType : null;
                if (shouldSuppressSubtitleTrack(isForcedNarrative, trackType)) {
                    return true;
                }
            }
        } catch (Throwable error) {
            debugLog(Log.WARN, "Forced subtitles track inspection skipped: "
                    + error.getClass().getSimpleName());
        }
        return false;
    }

    private Method resolveRuntimeGetFormatMethod(Class<?> selectionClass, Class<?> formatClass) {
        if (selectionClass == null || formatClass == null) {
            return null;
        }
        if (selectionClass == cachedRuntimeSelectionClass && cachedRuntimeGetFormatMethod != null) {
            return cachedRuntimeGetFormatMethod;
        }
        Method found = null;
        for (Method m : selectionClass.getMethods()) {
            if (m.isBridge() || m.isSynthetic() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1 && params[0] == int.class && m.getReturnType() == formatClass) {
                if (found != null) {
                    return null;
                }
                found = m;
            }
        }
        if (found != null) {
            try {
                found.setAccessible(true);
            } catch (Throwable ignored) {
                // Public interface method already accessible.
            }
            cachedRuntimeSelectionClass = selectionClass;
            cachedRuntimeGetFormatMethod = found;
        }
        return found;
    }

    private void invalidateActiveSelectors() {
        NetflixRuntimeTargets targets = runtimeTargets;
        if (targets == null) {
            return;
        }
        Method invalidate = targets.getMethodTarget(
                NetflixRuntimeSymbols.SYM_TRACK_SELECTOR_INVALIDATE_METHOD);
        if (invalidate == null) {
            return;
        }
        List<Object> snapshot;
        synchronized (activeSelectors) {
            if (activeSelectors.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(activeSelectors);
        }
        int invalidated = 0;
        for (Object selector : snapshot) {
            if (selector == null) {
                continue;
            }
            try {
                invalidate.invoke(selector);
                invalidated++;
            } catch (Throwable error) {
                debugLog(Log.WARN, "TrackSelector.invalidate skipped: "
                        + error.getClass().getSimpleName());
            }
        }
        if (invalidated > 0) {
            logBounded("action=invalidatedTrackSelectors count=" + invalidated
                    + " enabled=" + enabled);
        }
    }

    private synchronized void unhookAll() {
        if (activeHandles.isEmpty()) {
            return;
        }
        unhookHandles(activeHandles);
        activeHandles.clear();
    }

    private static void unhookHandles(List<XposedInterface.HookHandle> handles) {
        for (XposedInterface.HookHandle handle : handles) {
            try {
                handle.unhook();
            } catch (Throwable ignored) {
                // Best-effort cleanup.
            }
        }
    }

    private void logBounded(String detail) {
        if (!debugLogging) {
            return;
        }
        long index = eventCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "ForcedSubs#" + index + " " + detail);
    }

    private void debugLog(int priority, String message) {
        if (!debugLogging) {
            return;
        }
        safeLog(priority, message);
    }

    private void safeLog(int priority, String message) {
        try {
            if (module != null) {
                module.log(priority, TAG, message);
            }
        } catch (Throwable ignored) {
            // Avoid secondary failures when logging.
        }
    }
}
