package dev.projectscarlet.hooks;

import android.os.SystemClock;
import android.util.Log;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Client-side playback ABR controller and live telemetry collector operating strictly
 * at the Media3/ExoPlayer + {@code NetflixDashChunkSource} track-selection boundary.
 *
 * <p>Scope and safety invariants:
 * <ul>
 *   <li>Operates 100% client-side on the {@code Format[]} tracks already authorized and
 *       returned in the playback manifest. Never touches Widevine/DRM, L1/L3, device
 *       capabilities, entitlements, manifest/license requests, or stream extraction.</li>
 *   <li>Never replaces or proxies {@code NetflixDashChunkSource.trackSelection} (Netflix
 *       performs runtime {@code Class.isInstance} checks against its encrypted ASE class).
 *       Instead, lazily hooks the genuine runtime {@code trackSelection.getClass()} in place.</li>
 *   <li>Zero hooks are installed while {@code forceHighestBitrate}, {@code collectTelemetry},
 *       and {@code qualityPickerEnabled} are all disabled; turning them off unhooks cleanly.</li>
 *   <li>Strictly filters ABR overrides to video tracks ({@code trackType == 2}); audio
 *       ({@code trackType == 1}) is observed read-only for telemetry and text is untouched.</li>
 * </ul>
 */
public final class NetflixPlaybackAbrController {
    private static final String TAG = "ProjectScarlet";
    private static final int TRACK_TYPE_AUDIO = 1;
    private static final int TRACK_TYPE_VIDEO = 2;
    private static final long TIME_UNSET = Long.MIN_VALUE + 1L;
    private static final int MAX_LOG_EVENTS = 200;

    /** Active per-session video quality selection mode. */
    public enum SelectionMode {
        AUTO,
        HIGHEST,
        MANUAL
    }

    /** Immutable representation of a server-delivered video track in {@code ExoTrackSelection}. */
    public static final class QualityTrack {
        public final int index;
        public final int width;
        public final int height;
        public final int bitrateBps;
        public final float fps;
        public final String mimeType;
        public final String codecs;
        public final boolean excluded;

        public QualityTrack(
                int index,
                int width,
                int height,
                int bitrateBps,
                float fps,
                String mimeType,
                String codecs,
                boolean excluded
        ) {
            this.index = Math.max(0, index);
            this.width = Math.max(0, width);
            this.height = Math.max(0, height);
            this.bitrateBps = Math.max(0, bitrateBps);
            this.fps = (Float.isNaN(fps) || Float.isInfinite(fps) || fps < 0f) ? 0f : fps;
            this.mimeType = mimeType == null ? "" : mimeType;
            this.codecs = codecs == null ? "" : codecs;
            this.excluded = excluded;
        }
    }

    /** Parsed metadata extracted from Media3/ExoPlayer {@code Format.toLogString(Format)}. */
    public static final class ParsedFormat {
        public static final ParsedFormat EMPTY = new ParsedFormat(
                "", "", 0, "", 0, 0, 0f, 0, 0, "");

        public final String id;
        public final String mimeType;
        public final int bitrate;
        public final String codecs;
        public final int width;
        public final int height;
        public final float fps;
        public final int channels;
        public final int sampleRate;
        public final String language;

        public ParsedFormat(
                String id,
                String mimeType,
                int bitrate,
                String codecs,
                int width,
                int height,
                float fps,
                int channels,
                int sampleRate,
                String language
        ) {
            this.id = id == null ? "" : id;
            this.mimeType = mimeType == null ? "" : mimeType;
            this.bitrate = Math.max(0, bitrate);
            this.codecs = codecs == null ? "" : codecs;
            this.width = Math.max(0, width);
            this.height = Math.max(0, height);
            this.fps = (Float.isNaN(fps) || Float.isInfinite(fps) || fps < 0f) ? 0f : fps;
            this.channels = Math.max(0, channels);
            this.sampleRate = Math.max(0, sampleRate);
            this.language = language == null ? "" : language;
        }
    }

    /** Immutable thread-safe snapshot of live playback ABR and stream telemetry. */
    public static final class PlaybackTelemetrySnapshot {
        public static final PlaybackTelemetrySnapshot EMPTY = new PlaybackTelemetrySnapshot(
                false,
                null,
                null,
                0,
                0,
                0,
                0,
                0,
                0,
                -1L,
                -1L,
                -1L,
                -1L,
                false,
                false,
                false,
                0,
                0
        );

        public final boolean hasActiveSession;
        public final ParsedFormat videoFormat;
        public final ParsedFormat audioFormat;
        public final int videoBitrateBps;
        public final int aseChosenBitrateBps;
        public final int maxAvailableBitrateBps;
        public final int maxAvailableWidth;
        public final int maxAvailableHeight;
        public final int videoTrackCount;
        public final long bandwidthEstimateBps;
        public final long playbackPositionUs;
        public final long bufferedDurationUs;
        public final long availableDurationUs;
        public final boolean isLive;
        public final boolean forcedMaxEnabled;
        public final boolean activelyOverrodeAse;
        public final int bypassedCapKbps;
        public final int lastObservedCapKbps;
        public final SelectionMode selectionMode;
        public final int manualTrackIndex;

        public PlaybackTelemetrySnapshot(
                boolean hasActiveSession,
                ParsedFormat videoFormat,
                ParsedFormat audioFormat,
                int videoBitrateBps,
                int aseChosenBitrateBps,
                int maxAvailableBitrateBps,
                int maxAvailableWidth,
                int maxAvailableHeight,
                int videoTrackCount,
                long bandwidthEstimateBps,
                long playbackPositionUs,
                long bufferedDurationUs,
                long availableDurationUs,
                boolean isLive,
                boolean forcedMaxEnabled,
                boolean activelyOverrodeAse,
                int bypassedCapKbps,
                int lastObservedCapKbps
        ) {
            this(
                    hasActiveSession,
                    videoFormat,
                    audioFormat,
                    videoBitrateBps,
                    aseChosenBitrateBps,
                    maxAvailableBitrateBps,
                    maxAvailableWidth,
                    maxAvailableHeight,
                    videoTrackCount,
                    bandwidthEstimateBps,
                    playbackPositionUs,
                    bufferedDurationUs,
                    availableDurationUs,
                    isLive,
                    forcedMaxEnabled,
                    activelyOverrodeAse,
                    bypassedCapKbps,
                    lastObservedCapKbps,
                    forcedMaxEnabled ? SelectionMode.HIGHEST : SelectionMode.AUTO,
                    -1
            );
        }

        public PlaybackTelemetrySnapshot(
                boolean hasActiveSession,
                ParsedFormat videoFormat,
                ParsedFormat audioFormat,
                int videoBitrateBps,
                int aseChosenBitrateBps,
                int maxAvailableBitrateBps,
                int maxAvailableWidth,
                int maxAvailableHeight,
                int videoTrackCount,
                long bandwidthEstimateBps,
                long playbackPositionUs,
                long bufferedDurationUs,
                long availableDurationUs,
                boolean isLive,
                boolean forcedMaxEnabled,
                boolean activelyOverrodeAse,
                int bypassedCapKbps,
                int lastObservedCapKbps,
                SelectionMode selectionMode,
                int manualTrackIndex
        ) {
            this.hasActiveSession = hasActiveSession;
            this.videoFormat = videoFormat;
            this.audioFormat = audioFormat;
            this.videoBitrateBps = Math.max(0, videoBitrateBps);
            this.aseChosenBitrateBps = Math.max(0, aseChosenBitrateBps);
            this.maxAvailableBitrateBps = Math.max(0, maxAvailableBitrateBps);
            this.maxAvailableWidth = Math.max(0, maxAvailableWidth);
            this.maxAvailableHeight = Math.max(0, maxAvailableHeight);
            this.videoTrackCount = Math.max(0, videoTrackCount);
            this.bandwidthEstimateBps = bandwidthEstimateBps;
            this.playbackPositionUs = playbackPositionUs;
            this.bufferedDurationUs = bufferedDurationUs;
            this.availableDurationUs = availableDurationUs;
            this.isLive = isLive;
            this.forcedMaxEnabled = forcedMaxEnabled;
            this.activelyOverrodeAse = activelyOverrodeAse;
            this.bypassedCapKbps = Math.max(0, bypassedCapKbps);
            this.lastObservedCapKbps = Math.max(0, lastObservedCapKbps);
            this.selectionMode = selectionMode != null
                    ? selectionMode
                    : (forcedMaxEnabled ? SelectionMode.HIGHEST : SelectionMode.AUTO);
            this.manualTrackIndex = (this.selectionMode == SelectionMode.MANUAL)
                    ? manualTrackIndex : -1;
        }

        public long getBufferedDurationMs() {
            return bufferedDurationUs >= 0L ? (bufferedDurationUs / 1000L) : -1L;
        }
    }

    private static final class VideoSelectionState {
        volatile WeakReference<Object> chunkSourceRef;
        volatile WeakReference<Object> activeVideoFormatRef;
        volatile WeakReference<Object> maxVideoFormatRef;
        volatile int lastOriginalIndex = -1;
        volatile int lastBestIndex = -1;
        volatile int lastEffectiveIndex = -1;
        volatile int lastVideoBitrateBps;
        volatile int lastAseChosenBitrateBps;
        volatile int lastMaxAvailableBitrateBps;
        volatile int lastVideoTrackCount;
        volatile long lastPlaybackPositionUs = -1L;
        volatile long lastBufferedDurationUs = -1L;
        volatile long lastAvailableDurationUs = -1L;
        volatile boolean activelyOverrodeAse;
        volatile int bypassedCapKbps;
        volatile int lastObservedCapKbps;
        /** Per-session user override; null follows Manager config (HIGHEST or AUTO). */
        volatile SelectionMode overrideMode;
        volatile int manualTrackIndex = -1;

        VideoSelectionState(Object chunkSource) {
            this.chunkSourceRef = chunkSource == null ? null : new WeakReference<>(chunkSource);
        }
    }

    private final XposedModule module;
    private final AtomicLong logCounter = new AtomicLong();
    private final List<XposedInterface.HookHandle> staticHandles = new ArrayList<>();
    private final List<XposedInterface.HookHandle> dynamicSelectionHandles = new ArrayList<>();
    private final ConcurrentHashMap<Class<?>, Boolean> hookedSelectionClasses =
            new ConcurrentHashMap<>();
    private final Set<Method> hookedRuntimeMethods = new HashSet<>();
    private final Map<Object, VideoSelectionState> trackedVideoSelections =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, ParsedFormat> parsedFormatCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    // Resolved DexKit runtime targets.
    private volatile Class<?> dashChunkSourceClass;
    private volatile Method getNextChunkMethod;
    private volatile Method applyBitrateCapMethod;
    private volatile Method updateTrackSelectionMethod;
    private volatile Field trackTypeField;
    private volatile Field trackSelectionField;
    private volatile Field bandwidthMeterField;
    private volatile Field manifestField;
    private volatile Field bufferTrackerField;

    private volatile Class<?> exoTrackSelectionClass;
    private volatile Class<?> baseTrackSelectionClass;
    private volatile Method updateSelectedTrackMethod;
    private volatile Method trackSelectionLengthMethod;
    private volatile Method trackSelectionGetFormatMethod;
    private volatile Method getSelectedFormatMethod;
    private volatile Method getSelectedIndexMethod;
    private volatile Method getSelectedIndexInGroupMethod;
    private volatile Method isTrackExcludedMethod;
    private volatile Method evaluateQueueSizeMethod;
    private volatile Method shouldCancelLoadMethod;

    private volatile Class<?> formatClass;
    private volatile Field formatBitrateField;
    private volatile Method formatToLogStringMethod;

    private volatile Method bandwidthMeterGetEstimateMethod;
    private volatile Field dashManifestDynamicField;
    private volatile Method bufferTrackerBufferedMethod;

    // Live weak references to active playback components (never prevent GC).
    private volatile WeakReference<Object> activeVideoChunkSourceRef;
    private volatile WeakReference<Object> activeVideoSelectionRef;
    private volatile WeakReference<Object> activeAudioSelectionRef;
    private volatile WeakReference<Object> activeBandwidthMeterRef;
    private volatile WeakReference<Object> activeManifestRef;
    private volatile WeakReference<Object> activeBufferTrackerRef;
    private volatile int lastChunkSourceObservedCapKbps;
    private volatile int lastChunkSourceBypassedCapKbps;

    // Active configuration & hook installation state.
    private volatile boolean forceHighestBitrate;
    private volatile boolean collectTelemetry;
    private volatile boolean qualityPickerEnabled;
    private volatile boolean debugLogging;
    private volatile boolean active;
    private boolean staticInstalled;
    private boolean missingTargetsLogged;

    /** Package-private no-arg constructor for pure-JVM unit tests (no XposedModule on classpath). */
    NetflixPlaybackAbrController() {
        this.module = null;
    }

    public NetflixPlaybackAbrController(XposedModule module) {
        this.module = module;
    }

    public synchronized void setRuntimeTargets(NetflixRuntimeTargets targets) {
        boolean wasInstalled = staticInstalled;
        if (wasInstalled) {
            unhookAllLocked();
        }

        if (targets == null) {
            clearTargets();
        } else {
            dashChunkSourceClass = targets.getClassTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_CLASS);
            getNextChunkMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_GET_NEXT_CHUNK_METHOD);
            applyBitrateCapMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_APPLY_BITRATE_CAP_METHOD);
            updateTrackSelectionMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_UPDATE_TRACK_SELECTION_METHOD);
            trackTypeField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_TRACK_TYPE_FIELD);
            trackSelectionField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_TRACK_SELECTION_FIELD);
            bandwidthMeterField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_BANDWIDTH_METER_FIELD);
            manifestField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_MANIFEST_FIELD);
            bufferTrackerField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_BUFFER_TRACKER_FIELD);

            exoTrackSelectionClass = targets.getClassTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_CLASS);
            baseTrackSelectionClass = targets.getClassTarget(
                    NetflixRuntimeSymbols.SYM_BASE_TRACK_SELECTION_CLASS);
            updateSelectedTrackMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_UPDATE_METHOD);
            trackSelectionLengthMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_TRACK_SELECTION_LENGTH_METHOD);
            trackSelectionGetFormatMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_TRACK_SELECTION_GET_FORMAT_METHOD);
            getSelectedFormatMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_FORMAT_METHOD);
            getSelectedIndexMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_METHOD);
            getSelectedIndexInGroupMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_GET_SELECTED_INDEX_IN_GROUP_METHOD);
            isTrackExcludedMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_IS_TRACK_EXCLUDED_METHOD);
            evaluateQueueSizeMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_EVALUATE_QUEUE_SIZE_METHOD);
            shouldCancelLoadMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_TRACK_SELECTION_SHOULD_CANCEL_LOAD_METHOD);

            formatClass = targets.getClassTarget(
                    NetflixRuntimeSymbols.SYM_EXO_FORMAT_CLASS);
            formatBitrateField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_EXO_FORMAT_BITRATE_FIELD);
            formatToLogStringMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_FORMAT_TO_LOG_STRING_METHOD);

            bandwidthMeterGetEstimateMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_EXO_BANDWIDTH_METER_GET_ESTIMATE_METHOD);
            dashManifestDynamicField = targets.getFieldTarget(
                    NetflixRuntimeSymbols.SYM_DASH_MANIFEST_DYNAMIC_FIELD);
            bufferTrackerBufferedMethod = targets.getMethodTarget(
                    NetflixRuntimeSymbols.SYM_BUFFER_TRACKER_BUFFERED_METHOD);
        }

        missingTargetsLogged = false;
        if (active && !staticInstalled) {
            installStaticHooksLocked();
        }
    }

    public boolean hasRequiredTargets() {
        return dashChunkSourceClass != null
                && trackTypeField != null
                && trackSelectionField != null
                && updateTrackSelectionMethod != null
                && exoTrackSelectionClass != null
                && trackSelectionLengthMethod != null
                && trackSelectionGetFormatMethod != null
                && getSelectedIndexMethod != null
                && formatClass != null
                && formatBitrateField != null;
    }

    public synchronized void reconfigure(
            boolean forceHighestBitrate,
            boolean collectTelemetry,
            boolean debugLogging
    ) {
        reconfigure(forceHighestBitrate, collectTelemetry, false, debugLogging);
    }

    public synchronized void reconfigure(
            boolean forceHighestBitrate,
            boolean collectTelemetry,
            boolean qualityPickerEnabled,
            boolean debugLogging
    ) {
        this.forceHighestBitrate = forceHighestBitrate;
        this.collectTelemetry = collectTelemetry;
        this.qualityPickerEnabled = qualityPickerEnabled;
        this.debugLogging = debugLogging;
        boolean shouldBeActive = forceHighestBitrate || collectTelemetry || qualityPickerEnabled;
        this.active = shouldBeActive;

        if (!shouldBeActive) {
            disable();
            return;
        }
        if (!staticInstalled) {
            installStaticHooksLocked();
        }
    }

    public synchronized void disable() {
        this.forceHighestBitrate = false;
        this.collectTelemetry = false;
        this.qualityPickerEnabled = false;
        this.active = false;
        unhookAllLocked();
        clearSessionRefs();
    }

    /**
     * Returns all video tracks currently delivered by Netflix's server in the active
     * {@code ExoTrackSelection}, sorted by pixel area descending, then bitrate descending.
     */
    public List<QualityTrack> getAvailableVideoTracks() {
        Object selection = unwrapRef(activeVideoSelectionRef);
        if (selection == null
                || trackSelectionLengthMethod == null
                || trackSelectionGetFormatMethod == null) {
            return Collections.emptyList();
        }
        int length = invokeIntQuiet(trackSelectionLengthMethod, selection, 0);
        if (length <= 0) {
            return Collections.emptyList();
        }
        long nowMs = isTrackExcludedMethod != null ? safeElapsedRealtime() : 0L;
        List<QualityTrack> tracks = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            Object fmt = invokeMethodQuiet(trackSelectionGetFormatMethod, selection, i);
            ParsedFormat parsed = getOrParseFormat(fmt);
            int width = parsed != null ? parsed.width : 0;
            int height = parsed != null ? parsed.height : 0;
            int bitrate = (parsed != null && parsed.bitrate > 0)
                    ? parsed.bitrate : readFormatBitrate(fmt);
            float fps = parsed != null ? parsed.fps : 0f;
            String mimeType = parsed != null ? parsed.mimeType : "";
            String codecs = parsed != null ? parsed.codecs : "";
            boolean excluded = isTrackExcludedMethod != null
                    && invokeBooleanQuiet(isTrackExcludedMethod, selection, i, nowMs);
            tracks.add(new QualityTrack(i, width, height, bitrate, fps, mimeType, codecs, excluded));
        }
        tracks.sort((a, b) -> {
            long areaA = (long) a.width * (long) a.height;
            long areaB = (long) b.width * (long) b.height;
            int areaCmp = Long.compare(areaB, areaA);
            if (areaCmp != 0) {
                return areaCmp;
            }
            int brCmp = Integer.compare(b.bitrateBps, a.bitrateBps);
            if (brCmp != 0) {
                return brCmp;
            }
            return Integer.compare(a.index, b.index);
        });
        return Collections.unmodifiableList(tracks);
    }

    /**
     * Sets the per-session quality selection mode on the currently active video
     * {@code ExoTrackSelection}. New video sessions automatically start fresh following
     * the Manager configuration.
     */
    public void setSessionSelection(SelectionMode mode, int manualTrackIndex) {
        Object videoSelection = unwrapRef(activeVideoSelectionRef);
        if (videoSelection == null) {
            return;
        }
        VideoSelectionState state = trackedVideoSelections.get(videoSelection);
        if (state == null) {
            return;
        }
        SelectionMode safeMode = mode != null ? mode : SelectionMode.AUTO;
        state.overrideMode = safeMode;
        state.manualTrackIndex = (safeMode == SelectionMode.MANUAL) ? manualTrackIndex : -1;

        if (safeMode == SelectionMode.MANUAL
                && manualTrackIndex >= 0
                && trackSelectionLengthMethod != null
                && trackSelectionGetFormatMethod != null) {
            runGuarded(() -> {
                int len = invokeIntQuiet(trackSelectionLengthMethod, videoSelection, 0);
                if (manualTrackIndex < len) {
                    Object fmt = invokeMethodQuiet(
                            trackSelectionGetFormatMethod, videoSelection, manualTrackIndex);
                    if (fmt != null) {
                        state.lastEffectiveIndex = manualTrackIndex;
                        state.activeVideoFormatRef = new WeakReference<>(fmt);
                        ParsedFormat pf = getOrParseFormat(fmt);
                        int br = (pf != null && pf.bitrate > 0)
                                ? pf.bitrate : readFormatBitrate(fmt);
                        if (br > 0) {
                            state.lastVideoBitrateBps = br;
                        }
                    }
                }
            });
        } else if (safeMode == SelectionMode.HIGHEST && state.lastBestIndex >= 0) {
            runGuarded(() -> {
                Object maxFmt = unwrapRef(state.maxVideoFormatRef);
                if (maxFmt != null) {
                    state.lastEffectiveIndex = state.lastBestIndex;
                    state.activeVideoFormatRef = new WeakReference<>(maxFmt);
                    ParsedFormat pf = getOrParseFormat(maxFmt);
                    int br = (pf != null && pf.bitrate > 0)
                            ? pf.bitrate : readFormatBitrate(maxFmt);
                    if (br > 0) {
                        state.lastVideoBitrateBps = br;
                    }
                }
            });
        }
        logBounded("action=session_selection mode=" + safeMode.name()
                + " manualIdx=" + state.manualTrackIndex);
    }

    /** Returns the effective selection mode for the active video session (or Manager default). */
    public SelectionMode getEffectiveSelectionMode() {
        Object videoSelection = unwrapRef(activeVideoSelectionRef);
        VideoSelectionState state = videoSelection == null
                ? null : trackedVideoSelections.get(videoSelection);
        return resolveEffectiveMode(state);
    }

    /** Returns the manually selected server track index, or {@code -1} if not in {@link SelectionMode#MANUAL}. */
    public int getManualTrackIndex() {
        Object videoSelection = unwrapRef(activeVideoSelectionRef);
        VideoSelectionState state = videoSelection == null
                ? null : trackedVideoSelections.get(videoSelection);
        if (state != null && resolveEffectiveMode(state) == SelectionMode.MANUAL) {
            return state.manualTrackIndex;
        }
        return -1;
    }

    private SelectionMode resolveEffectiveMode(VideoSelectionState state) {
        SelectionMode override = state != null ? state.overrideMode : null;
        if (override != null) {
            return override;
        }
        return forceHighestBitrate ? SelectionMode.HIGHEST : SelectionMode.AUTO;
    }

    private static boolean isForcingMode(SelectionMode mode) {
        return mode == SelectionMode.HIGHEST || mode == SelectionMode.MANUAL;
    }

    public PlaybackTelemetrySnapshot captureSnapshot() {
        Object videoSelection = unwrapRef(activeVideoSelectionRef);
        VideoSelectionState state = videoSelection == null
                ? null : trackedVideoSelections.get(videoSelection);

        if (videoSelection == null && state == null) {
            SelectionMode defaultMode = forceHighestBitrate
                    ? SelectionMode.HIGHEST : SelectionMode.AUTO;
            return new PlaybackTelemetrySnapshot(
                    false, null, null,
                    0, 0, 0, 0, 0, 0,
                    pollBandwidthEstimateBps(),
                    -1L, -1L, -1L,
                    false,
                    isForcingMode(defaultMode),
                    false,
                    0,
                    0,
                    defaultMode,
                    -1
            );
        }

        Object rawVideoFormat = state != null ? unwrapRef(state.activeVideoFormatRef) : null;
        if (rawVideoFormat == null && videoSelection != null && getSelectedFormatMethod != null) {
            rawVideoFormat = invokeMethodQuiet(getSelectedFormatMethod, videoSelection);
        }
        ParsedFormat videoFormat = getOrParseFormat(rawVideoFormat);

        Object rawMaxFormat = state != null ? unwrapRef(state.maxVideoFormatRef) : null;
        ParsedFormat maxFormat = rawMaxFormat != null ? getOrParseFormat(rawMaxFormat) : videoFormat;

        Object audioSelection = unwrapRef(activeAudioSelectionRef);
        ParsedFormat audioFormat = null;
        if (audioSelection != null) {
            Object rawAudioFormat = null;
            if (getSelectedFormatMethod != null) {
                rawAudioFormat = invokeMethodQuiet(getSelectedFormatMethod, audioSelection);
            }
            if (rawAudioFormat == null && getSelectedIndexMethod != null
                    && trackSelectionGetFormatMethod != null) {
                int audioIdx = invokeIntQuiet(getSelectedIndexMethod, audioSelection, -1);
                if (audioIdx >= 0) {
                    rawAudioFormat = invokeMethodQuiet(
                            trackSelectionGetFormatMethod, audioSelection, audioIdx);
                }
            }
            if (rawAudioFormat != null) {
                audioFormat = getOrParseFormat(rawAudioFormat);
            }
        }

        int videoBitrateBps = state != null && state.lastVideoBitrateBps > 0
                ? state.lastVideoBitrateBps
                : (videoFormat != null ? videoFormat.bitrate : readFormatBitrate(rawVideoFormat));
        int aseChosenBitrateBps = state != null ? state.lastAseChosenBitrateBps : videoBitrateBps;
        int maxAvailableBitrateBps = state != null && state.lastMaxAvailableBitrateBps > 0
                ? state.lastMaxAvailableBitrateBps
                : Math.max(videoBitrateBps, maxFormat != null ? maxFormat.bitrate : 0);
        int maxAvailableWidth = maxFormat != null ? maxFormat.width : 0;
        int maxAvailableHeight = maxFormat != null ? maxFormat.height : 0;
        int videoTrackCount = state != null ? state.lastVideoTrackCount : 0;

        long playbackPositionUs = state != null ? state.lastPlaybackPositionUs : -1L;
        long availableDurationUs = state != null ? state.lastAvailableDurationUs : -1L;
        long bufferedDurationUs = pollBufferedDurationUs(
                playbackPositionUs,
                state != null ? state.lastBufferedDurationUs : -1L);
        long bandwidthEstimateBps = pollBandwidthEstimateBps();
        boolean isLive = pollIsLive(availableDurationUs);

        SelectionMode effectiveMode = resolveEffectiveMode(state);
        boolean effectiveForcing = isForcingMode(effectiveMode);
        int manualIdx = (effectiveMode == SelectionMode.MANUAL && state != null)
                ? state.manualTrackIndex : -1;

        int observedCap = state != null && state.lastObservedCapKbps > 0
                ? state.lastObservedCapKbps : lastChunkSourceObservedCapKbps;
        int bypassedCap = state != null && state.bypassedCapKbps > 0
                ? state.bypassedCapKbps : lastChunkSourceBypassedCapKbps;
        boolean overrodeAse = effectiveForcing && state != null && state.activelyOverrodeAse;

        return new PlaybackTelemetrySnapshot(
                true,
                videoFormat,
                audioFormat,
                videoBitrateBps,
                aseChosenBitrateBps,
                maxAvailableBitrateBps,
                maxAvailableWidth,
                maxAvailableHeight,
                videoTrackCount,
                bandwidthEstimateBps,
                playbackPositionUs,
                bufferedDurationUs,
                availableDurationUs,
                isLive,
                effectiveForcing,
                overrodeAse,
                effectiveForcing ? bypassedCap : 0,
                observedCap,
                effectiveMode,
                manualIdx
        );
    }

    // -------------------------------------------------------------------------
    // Pure-Java policy & parsing helpers (directly callable from JVM JUnit tests)
    // -------------------------------------------------------------------------

    /**
     * Selects the highest quality track index by ranking pixel area ({@code width * height})
     * descending first, breaking ties by {@code bitrate} descending, while respecting CDN
     * error exclusions ({@code isTrackExcluded}). Falls back to all positive-bitrate tracks
     * if every track is excluded, or {@code originalIndex} if no track has a positive bitrate.
     * When all tracks have unknown dimensions ({@code <= 0}), naturally falls back to highest
     * bitrate.
     */
    public static int selectHighestQualityIndex(
            int[] widths,
            int[] heights,
            int[] bitrates,
            boolean[] excluded,
            int originalIndex
    ) {
        if (bitrates == null || bitrates.length == 0) {
            return originalIndex;
        }
        int safeOriginal = (originalIndex >= 0 && originalIndex < bitrates.length)
                ? originalIndex : 0;
        if (bitrates.length == 1) {
            return safeOriginal;
        }

        int bestAllowedIdx = -1;
        long bestAllowedArea = -1L;
        int bestAllowedBitrate = 0;
        for (int i = 0; i < bitrates.length; i++) {
            int br = bitrates[i];
            if (br <= 0) {
                continue;
            }
            boolean isExcluded = excluded != null && i < excluded.length && excluded[i];
            if (isExcluded) {
                continue;
            }
            long area = pixelArea(widths, heights, i);
            if (bestAllowedIdx < 0
                    || area > bestAllowedArea
                    || (area == bestAllowedArea && br > bestAllowedBitrate)) {
                bestAllowedIdx = i;
                bestAllowedArea = area;
                bestAllowedBitrate = br;
            }
        }
        if (bestAllowedIdx >= 0) {
            return bestAllowedIdx;
        }

        int bestAnyIdx = -1;
        long bestAnyArea = -1L;
        int bestAnyBitrate = 0;
        for (int i = 0; i < bitrates.length; i++) {
            int br = bitrates[i];
            if (br <= 0) {
                continue;
            }
            long area = pixelArea(widths, heights, i);
            if (bestAnyIdx < 0
                    || area > bestAnyArea
                    || (area == bestAnyArea && br > bestAnyBitrate)) {
                bestAnyIdx = i;
                bestAnyArea = area;
                bestAnyBitrate = br;
            }
        }
        if (bestAnyIdx >= 0) {
            return bestAnyIdx;
        }

        return safeOriginal;
    }

    /**
     * Returns {@code manualIndex} if it is in bounds and not CDN-excluded; otherwise picks
     * the nearest non-excluded track by resolution (pixel area) proximity first and bitrate
     * proximity second so playback never stalls on a dead CDN edge.
     */
    public static int selectManualOrFallbackIndex(
            int manualIndex,
            int[] widths,
            int[] heights,
            int[] bitrates,
            boolean[] excluded,
            int originalIndex
    ) {
        if (bitrates == null || bitrates.length == 0) {
            return originalIndex;
        }
        int len = bitrates.length;
        int safeOriginal = (originalIndex >= 0 && originalIndex < len) ? originalIndex : 0;
        if (manualIndex < 0 || manualIndex >= len) {
            return safeOriginal;
        }
        boolean manualExcluded = excluded != null
                && manualIndex < excluded.length
                && excluded[manualIndex];
        if (!manualExcluded) {
            return manualIndex;
        }

        long targetArea = pixelArea(widths, heights, manualIndex);
        long targetBitrate = Math.max(0, bitrates[manualIndex]);

        int bestIdx = findNearestNonExcludedTrack(
                manualIndex, targetArea, targetBitrate, widths, heights, bitrates, excluded, true);
        if (bestIdx >= 0) {
            return bestIdx;
        }
        bestIdx = findNearestNonExcludedTrack(
                manualIndex, targetArea, targetBitrate, widths, heights, bitrates, excluded, false);
        if (bestIdx >= 0) {
            return bestIdx;
        }
        return manualIndex;
    }

    private static int findNearestNonExcludedTrack(
            int manualIndex,
            long targetArea,
            long targetBitrate,
            int[] widths,
            int[] heights,
            int[] bitrates,
            boolean[] excluded,
            boolean requirePositiveBitrate
    ) {
        int bestIdx = -1;
        long bestAreaDiff = Long.MAX_VALUE;
        long bestBitrateDiff = Long.MAX_VALUE;
        long bestArea = -1L;
        int bestBitrate = -1;

        for (int i = 0; i < bitrates.length; i++) {
            if (i == manualIndex) {
                continue;
            }
            boolean isExcluded = excluded != null && i < excluded.length && excluded[i];
            if (isExcluded) {
                continue;
            }
            int br = bitrates[i];
            if (requirePositiveBitrate && br <= 0) {
                continue;
            }
            long area = pixelArea(widths, heights, i);
            long areaDiff = Math.abs(area - targetArea);
            long brDiff = Math.abs((long) Math.max(0, br) - targetBitrate);

            boolean better = false;
            if (bestIdx < 0) {
                better = true;
            } else if (areaDiff < bestAreaDiff) {
                better = true;
            } else if (areaDiff == bestAreaDiff) {
                if (brDiff < bestBitrateDiff) {
                    better = true;
                } else if (brDiff == bestBitrateDiff) {
                    if (area > bestArea || (area == bestArea && br > bestBitrate)) {
                        better = true;
                    }
                }
            }
            if (better) {
                bestIdx = i;
                bestAreaDiff = areaDiff;
                bestBitrateDiff = brDiff;
                bestArea = area;
                bestBitrate = br;
            }
        }
        return bestIdx;
    }

    private static long pixelArea(int[] widths, int[] heights, int index) {
        if (widths == null || heights == null || index < 0
                || index >= widths.length || index >= heights.length) {
            return 0L;
        }
        int w = Math.max(0, widths[index]);
        int h = Math.max(0, heights[index]);
        return (long) w * (long) h;
    }

    /**
     * Selects the track index with the highest positive bitrate while respecting CDN
     * error exclusions ({@code isTrackExcluded}). Falls back to the highest positive
     * bitrate overall if every track is excluded, or {@code originalIndex} if no track
     * exposes a positive bitrate.
     */
    public static int selectHighestBitrateIndex(
            int[] bitrates,
            boolean[] excluded,
            int originalIndex
    ) {
        if (bitrates == null || bitrates.length == 0) {
            return originalIndex;
        }
        int safeOriginal = (originalIndex >= 0 && originalIndex < bitrates.length)
                ? originalIndex : 0;
        if (bitrates.length == 1) {
            return safeOriginal;
        }

        int bestAllowedIdx = -1;
        int bestAllowedBitrate = 0;
        for (int i = 0; i < bitrates.length; i++) {
            int br = bitrates[i];
            if (br <= 0) {
                continue;
            }
            boolean isExcluded = excluded != null && i < excluded.length && excluded[i];
            if (isExcluded) {
                continue;
            }
            if (br > bestAllowedBitrate) {
                bestAllowedBitrate = br;
                bestAllowedIdx = i;
            }
        }
        if (bestAllowedIdx >= 0) {
            return bestAllowedIdx;
        }

        int bestAnyIdx = -1;
        int bestAnyBitrate = 0;
        for (int i = 0; i < bitrates.length; i++) {
            int br = bitrates[i];
            if (br > bestAnyBitrate) {
                bestAnyBitrate = br;
                bestAnyIdx = i;
            }
        }
        if (bestAnyIdx >= 0) {
            return bestAnyIdx;
        }

        return safeOriginal;
    }

    /**
     * Parses a Media3/ExoPlayer {@code Format.toLogString(Format)} string into a
     * structured {@link ParsedFormat} without regex or field-order assumptions.
     */
    public static ParsedFormat parseFormatLogString(String raw) {
        if (raw == null) {
            return ParsedFormat.EMPTY;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equals(trimmed)) {
            return ParsedFormat.EMPTY;
        }
        if (trimmed.startsWith("Format(") && trimmed.endsWith(")")) {
            trimmed = trimmed.substring("Format(".length(), trimmed.length() - 1).trim();
        }

        String id = "";
        String mimeType = "";
        int bitrate = 0;
        String codecs = "";
        int width = 0;
        int height = 0;
        float fps = 0f;
        int channels = 0;
        int sampleRate = 0;
        String language = "";

        int len = trimmed.length();
        int bracketDepth = 0;
        int tokenStart = 0;
        for (int i = 0; i <= len; i++) {
            boolean atEnd = (i == len);
            char c = atEnd ? '\0' : trimmed.charAt(i);
            if (!atEnd) {
                if (c == '[') {
                    bracketDepth++;
                    continue;
                } else if (c == ']') {
                    if (bracketDepth > 0) {
                        bracketDepth--;
                    }
                    continue;
                }
            }
            boolean isDelimiter = atEnd || (bracketDepth == 0 && c == ',');
            if (!isDelimiter) {
                continue;
            }
            String token = trimmed.substring(tokenStart, i).trim();
            tokenStart = i + 1;
            int eq = token.indexOf('=');
            if (eq <= 0 || eq >= token.length() - 1) {
                continue;
            }
            String key = token.substring(0, eq).trim();
            String value = token.substring(eq + 1).trim();
            if (value.isEmpty() || "null".equals(value)) {
                continue;
            }
            switch (key) {
                case "id":
                    id = value;
                    break;
                case "mimeType":
                    mimeType = value;
                    break;
                case "bitrate":
                    bitrate = parsePositiveInt(value);
                    break;
                case "codecs":
                    codecs = value;
                    break;
                case "res": {
                    int xIdx = value.indexOf('x');
                    if (xIdx < 0) {
                        xIdx = value.indexOf('X');
                    }
                    if (xIdx < 0) {
                        xIdx = value.indexOf('\u00d7');
                    }
                    if (xIdx > 0 && xIdx < value.length() - 1) {
                        int w = parsePositiveInt(value.substring(0, xIdx));
                        int h = parsePositiveInt(value.substring(xIdx + 1));
                        if (w > 0 && h > 0) {
                            width = w;
                            height = h;
                        }
                    }
                    break;
                }
                case "fps":
                    fps = parsePositiveFloat(value);
                    break;
                case "channels":
                    channels = parsePositiveInt(value);
                    break;
                case "sample_rate":
                case "sampleRate":
                    sampleRate = parsePositiveInt(value);
                    break;
                case "language":
                    language = value;
                    break;
                default:
                    break;
            }
        }

        if (id.isEmpty() && mimeType.isEmpty() && bitrate == 0 && codecs.isEmpty()
                && width == 0 && height == 0 && fps == 0f
                && channels == 0 && sampleRate == 0 && language.isEmpty()) {
            return ParsedFormat.EMPTY;
        }
        return new ParsedFormat(
                id, mimeType, bitrate, codecs, width, height, fps, channels, sampleRate, language);
    }

    private static int parsePositiveInt(String value) {
        if (value == null || value.isEmpty()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return Math.max(0, parsed);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static float parsePositiveFloat(String value) {
        if (value == null || value.isEmpty()) {
            return 0f;
        }
        try {
            float parsed = Float.parseFloat(value.trim());
            if (Float.isNaN(parsed) || Float.isInfinite(parsed) || parsed <= 0f) {
                return 0f;
            }
            return parsed;
        } catch (NumberFormatException ignored) {
            return 0f;
        }
    }

    // -------------------------------------------------------------------------
    // Hook installation & teardown
    // -------------------------------------------------------------------------

    private void installStaticHooksLocked() {
        if (module == null || !hasRequiredTargets()) {
            if (!missingTargetsLogged) {
                missingTargetsLogged = true;
                debugLog(Log.WARN, "ABR controller skipped: required DexKit ABR targets unavailable.");
            }
            return;
        }

        List<XposedInterface.HookHandle> pending = new ArrayList<>();
        try {
            Class<?> chunkSourceCls = dashChunkSourceClass;
            Constructor<?>[] ctors = safeDeclaredConstructors(chunkSourceCls);
            for (Constructor<?> ctor : ctors) {
                if (ctor.isSynthetic()) {
                    continue;
                }
                pending.add(module.hook(ctor).intercept(chain -> {
                    Object result = chain.proceed();
                    if (active) {
                        runGuarded(() -> registerChunkSource(chain.getThisObject(), null));
                    }
                    return result;
                }));
            }

            Method updateSel = updateTrackSelectionMethod;
            pending.add(module.hook(updateSel).intercept(chain -> {
                Object result = chain.proceed();
                if (active) {
                    Object newSelection = chain.getArgs().isEmpty() ? null : chain.getArgs().get(0);
                    runGuarded(() -> registerChunkSource(chain.getThisObject(), newSelection));
                }
                return result;
            }));

            Method applyCap = applyBitrateCapMethod;
            if (applyCap != null) {
                pending.add(module.hook(applyCap).intercept(chain -> {
                    if (!active) {
                        return chain.proceed();
                    }
                    Object thisObj = chain.getThisObject();
                    int trackType = readTrackType(thisObj);
                    if (trackType == TRACK_TYPE_VIDEO) {
                        int capKbps = readIntArg(chain.getArgs(), 0, 0);
                        Object selection = readFieldQuiet(trackSelectionField, thisObj);
                        VideoSelectionState state = selection != null
                                ? trackedVideoSelections.get(selection) : null;
                        boolean bypass = isForcingMode(resolveEffectiveMode(state));
                        recordObservedCap(thisObj, capKbps, bypass);
                        if (bypass) {
                            logBounded("action=bypass_bitrate_cap capKbps=" + capKbps);
                            return null;
                        }
                    }
                    return chain.proceed();
                }));
            }

            staticHandles.addAll(pending);
            staticInstalled = true;
            missingTargetsLogged = false;
            debugLog(Log.INFO, "ABR controller installed on " + chunkSourceCls.getName()
                    + " (forceMax=" + forceHighestBitrate
                    + " telemetry=" + collectTelemetry
                    + " picker=" + qualityPickerEnabled + ").");
        } catch (Throwable error) {
            for (XposedInterface.HookHandle handle : pending) {
                unhookQuiet(handle);
            }
            safeLog(Log.ERROR, "ABR controller installation failed closed: "
                    + error.getClass().getSimpleName());
        }
    }

    private void unhookAllLocked() {
        for (XposedInterface.HookHandle handle : dynamicSelectionHandles) {
            unhookQuiet(handle);
        }
        dynamicSelectionHandles.clear();
        for (XposedInterface.HookHandle handle : staticHandles) {
            unhookQuiet(handle);
        }
        staticHandles.clear();
        hookedSelectionClasses.clear();
        hookedRuntimeMethods.clear();
        staticInstalled = false;
    }

    private void clearTargets() {
        dashChunkSourceClass = null;
        getNextChunkMethod = null;
        applyBitrateCapMethod = null;
        updateTrackSelectionMethod = null;
        trackTypeField = null;
        trackSelectionField = null;
        bandwidthMeterField = null;
        manifestField = null;
        bufferTrackerField = null;
        exoTrackSelectionClass = null;
        baseTrackSelectionClass = null;
        updateSelectedTrackMethod = null;
        trackSelectionLengthMethod = null;
        trackSelectionGetFormatMethod = null;
        getSelectedFormatMethod = null;
        getSelectedIndexMethod = null;
        getSelectedIndexInGroupMethod = null;
        isTrackExcludedMethod = null;
        evaluateQueueSizeMethod = null;
        shouldCancelLoadMethod = null;
        formatClass = null;
        formatBitrateField = null;
        formatToLogStringMethod = null;
        bandwidthMeterGetEstimateMethod = null;
        dashManifestDynamicField = null;
        bufferTrackerBufferedMethod = null;
    }

    private void clearSessionRefs() {
        trackedVideoSelections.clear();
        parsedFormatCache.clear();
        activeVideoChunkSourceRef = null;
        activeVideoSelectionRef = null;
        activeAudioSelectionRef = null;
        activeBandwidthMeterRef = null;
        activeManifestRef = null;
        activeBufferTrackerRef = null;
        lastChunkSourceObservedCapKbps = 0;
        lastChunkSourceBypassedCapKbps = 0;
    }

    // -------------------------------------------------------------------------
    // Runtime chunk-source registration & lazy ExoTrackSelection class hooking
    // -------------------------------------------------------------------------

    private void registerChunkSource(Object chunkSource, Object explicitSelection) {
        if (chunkSource == null) {
            return;
        }
        int trackType = readTrackType(chunkSource);
        Object selection = explicitSelection != null
                ? explicitSelection : readFieldQuiet(trackSelectionField, chunkSource);

        if (trackType == TRACK_TYPE_VIDEO) {
            activeVideoChunkSourceRef = new WeakReference<>(chunkSource);

            Object bwMeter = readFieldQuiet(bandwidthMeterField, chunkSource);
            if (bwMeter != null) {
                activeBandwidthMeterRef = new WeakReference<>(bwMeter);
            }
            Object manifest = readFieldQuiet(manifestField, chunkSource);
            if (manifest != null) {
                activeManifestRef = new WeakReference<>(manifest);
            }
            Object bufferTracker = readFieldQuiet(bufferTrackerField, chunkSource);
            if (bufferTracker != null) {
                activeBufferTrackerRef = new WeakReference<>(bufferTracker);
            }

            if (selection != null) {
                VideoSelectionState state = trackedVideoSelections.get(selection);
                if (state == null) {
                    state = new VideoSelectionState(chunkSource);
                    trackedVideoSelections.put(selection, state);
                } else {
                    state.chunkSourceRef = new WeakReference<>(chunkSource);
                }
                activeVideoSelectionRef = new WeakReference<>(selection);
                ensureTrackSelectionClassHooked(selection.getClass());
                seedInitialVideoLadderTelemetry(selection, state);
            }
        } else if (trackType == TRACK_TYPE_AUDIO) {
            // Strictly read-only observation for Stats for Nerds audio line; never modify selection.
            if (selection != null) {
                activeAudioSelectionRef = new WeakReference<>(selection);
            }
        }
    }

    private void seedInitialVideoLadderTelemetry(Object selection, VideoSelectionState state) {
        if (selection == null || state == null) {
            return;
        }
        int length = invokeIntQuiet(trackSelectionLengthMethod, selection, 0);
        if (length <= 0) {
            return;
        }
        int maxBitrate = 0;
        long bestArea = -1L;
        int bestAreaBitrate = -1;
        Object bestFormat = null;
        for (int i = 0; i < length; i++) {
            Object fmt = invokeMethodQuiet(trackSelectionGetFormatMethod, selection, i);
            ParsedFormat parsed = getOrParseFormat(fmt);
            int br = (parsed != null && parsed.bitrate > 0)
                    ? parsed.bitrate : readFormatBitrate(fmt);
            if (br > maxBitrate) {
                maxBitrate = br;
            }
            long area = parsed != null ? (long) parsed.width * (long) parsed.height : 0L;
            if (fmt != null && (bestFormat == null
                    || area > bestArea
                    || (area == bestArea && br > bestAreaBitrate))) {
                bestArea = area;
                bestAreaBitrate = br;
                bestFormat = fmt;
            }
        }
        state.lastVideoTrackCount = length;
        if (maxBitrate > 0) {
            state.lastMaxAvailableBitrateBps = maxBitrate;
        }
        if (bestFormat != null) {
            state.maxVideoFormatRef = new WeakReference<>(bestFormat);
        }
    }

    private void ensureTrackSelectionClassHooked(Class<?> runtimeClass) {
        if (runtimeClass == null || hookedSelectionClasses.containsKey(runtimeClass)) {
            return;
        }
        synchronized (this) {
            if (!active || hookedSelectionClasses.containsKey(runtimeClass)) {
                return;
            }
            hookedSelectionClasses.put(runtimeClass, Boolean.TRUE);
            if (module == null) {
                return;
            }

            // 1. Hook getSelectedIndex() on the concrete runtime class hierarchy.
            Method concreteGetSelectedIndex = findConcreteMethodInHierarchy(
                    runtimeClass, getSelectedIndexMethod);
            if (concreteGetSelectedIndex != null && hookedRuntimeMethods.add(concreteGetSelectedIndex)) {
                runGuarded(() -> dynamicSelectionHandles.add(
                        module.hook(concreteGetSelectedIndex).intercept(chain -> {
                            Object rawOrig = chain.proceed();
                            int origIdx = (rawOrig instanceof Integer) ? (Integer) rawOrig : 0;
                            if (!active) {
                                return origIdx;
                            }
                            Object thisObj = chain.getThisObject();
                            VideoSelectionState state = thisObj == null
                                    ? null : trackedVideoSelections.get(thisObj);
                            if (state == null) {
                                return origIdx;
                            }
                            return evaluateAndRecordVideoSelection(thisObj, state, origIdx);
                        })));
            }

            // 2. If concrete class does NOT extend BaseTrackSelection, keep getSelectedFormat()
            //    and getSelectedIndexInTrackGroup() consistent with our selected index.
            boolean extendsBase = baseTrackSelectionClass != null
                    && baseTrackSelectionClass.isAssignableFrom(runtimeClass);
            if (!extendsBase) {
                Method concreteGetSelectedFormat = findConcreteMethodInHierarchy(
                        runtimeClass, getSelectedFormatMethod);
                if (concreteGetSelectedFormat != null
                        && hookedRuntimeMethods.add(concreteGetSelectedFormat)) {
                    runGuarded(() -> dynamicSelectionHandles.add(
                            module.hook(concreteGetSelectedFormat).intercept(chain -> {
                                if (!active) {
                                    return chain.proceed();
                                }
                                Object thisObj = chain.getThisObject();
                                VideoSelectionState state = thisObj == null
                                        ? null : trackedVideoSelections.get(thisObj);
                                if (state == null || !isForcingMode(resolveEffectiveMode(state))) {
                                    return chain.proceed();
                                }
                                int idx = state.lastEffectiveIndex;
                                if (idx < 0 && getSelectedIndexMethod != null) {
                                    idx = invokeIntQuiet(getSelectedIndexMethod, thisObj, -1);
                                }
                                if (idx >= 0) {
                                    Object fmt = invokeMethodQuiet(
                                            trackSelectionGetFormatMethod, thisObj, idx);
                                    if (fmt != null) {
                                        return fmt;
                                    }
                                }
                                return chain.proceed();
                            })));
                }

                Method concreteGetSelectedIndexInGroup = findConcreteMethodInHierarchy(
                        runtimeClass, getSelectedIndexInGroupMethod);
                if (concreteGetSelectedIndexInGroup != null
                        && hookedRuntimeMethods.add(concreteGetSelectedIndexInGroup)) {
                    runGuarded(() -> dynamicSelectionHandles.add(
                            module.hook(concreteGetSelectedIndexInGroup).intercept(chain -> {
                                Object rawOrig = chain.proceed();
                                if (!active) {
                                    return rawOrig;
                                }
                                Object thisObj = chain.getThisObject();
                                VideoSelectionState state = thisObj == null
                                        ? null : trackedVideoSelections.get(thisObj);
                                if (state == null || !isForcingMode(resolveEffectiveMode(state))) {
                                    return rawOrig;
                                }
                                // Prefer BaseTrackSelection-equivalent mapping when available;
                                // if tracks are identity-ordered, effective index matches group index.
                                int effIdx = state.lastEffectiveIndex;
                                if (effIdx >= 0 && effIdx != state.lastOriginalIndex) {
                                    int mapped = resolveIndexInTrackGroupQuiet(thisObj, effIdx);
                                    if (mapped >= 0) {
                                        return mapped;
                                    }
                                }
                                return rawOrig;
                            })));
                }
            }

            // 3. Passively observe updateSelectedTrack(...) for live position/buffer/live state.
            Method concreteUpdate = findConcreteMethodInHierarchy(
                    runtimeClass, updateSelectedTrackMethod);
            if (concreteUpdate != null && hookedRuntimeMethods.add(concreteUpdate)) {
                runGuarded(() -> dynamicSelectionHandles.add(
                        module.hook(concreteUpdate).intercept(chain -> {
                            if (active) {
                                Object thisObj = chain.getThisObject();
                                VideoSelectionState state = thisObj == null
                                        ? null : trackedVideoSelections.get(thisObj);
                                if (state != null) {
                                    List<Object> args = chain.getArgs();
                                    if (args.size() >= 3) {
                                        if (args.get(0) instanceof Long) {
                                            state.lastPlaybackPositionUs = (Long) args.get(0);
                                        }
                                        if (args.get(1) instanceof Long) {
                                            state.lastBufferedDurationUs = (Long) args.get(1);
                                        }
                                        if (args.get(2) instanceof Long) {
                                            state.lastAvailableDurationUs = (Long) args.get(2);
                                        }
                                    }
                                }
                            }
                            return chain.proceed();
                        })));
            }

            // 4. Prevent slow-network cancel/discard thrash while HIGHEST or MANUAL mode is active.
            Method concreteShouldCancel = findConcreteMethodInHierarchy(
                    runtimeClass, shouldCancelLoadMethod);
            if (concreteShouldCancel != null && hookedRuntimeMethods.add(concreteShouldCancel)) {
                runGuarded(() -> dynamicSelectionHandles.add(
                        module.hook(concreteShouldCancel).intercept(chain -> {
                            if (active) {
                                Object thisObj = chain.getThisObject();
                                VideoSelectionState state = thisObj == null
                                        ? null : trackedVideoSelections.get(thisObj);
                                if (state != null && isForcingMode(resolveEffectiveMode(state))) {
                                    return Boolean.FALSE;
                                }
                            }
                            return chain.proceed();
                        })));
            }

            Method concreteEvaluateQueue = findConcreteMethodInHierarchy(
                    runtimeClass, evaluateQueueSizeMethod);
            if (concreteEvaluateQueue != null && hookedRuntimeMethods.add(concreteEvaluateQueue)) {
                runGuarded(() -> dynamicSelectionHandles.add(
                        module.hook(concreteEvaluateQueue).intercept(chain -> {
                            if (active) {
                                Object thisObj = chain.getThisObject();
                                VideoSelectionState state = thisObj == null
                                        ? null : trackedVideoSelections.get(thisObj);
                                if (state != null && isForcingMode(resolveEffectiveMode(state))) {
                                    List<?> queue = extractListArg(chain.getArgs());
                                    if (queue != null) {
                                        return queue.size();
                                    }
                                }
                            }
                            return chain.proceed();
                        })));
            }

            debugLog(Log.INFO, "ABR controller attached runtime hooks to " + runtimeClass.getName()
                    + " (extendsBase=" + extendsBase + ").");
        }
    }

    private int evaluateAndRecordVideoSelection(
            Object selection,
            VideoSelectionState state,
            int origIdx
    ) {
        try {
            int length = invokeIntQuiet(trackSelectionLengthMethod, selection, 0);
            if (length <= 0) {
                return origIdx;
            }

            int[] widths = new int[length];
            int[] heights = new int[length];
            int[] bitrates = new int[length];
            Object[] formats = new Object[length];
            boolean[] excluded = length > 1 ? new boolean[length] : null;
            long nowMs = (length > 1 && isTrackExcludedMethod != null) ? safeElapsedRealtime() : 0L;

            int maxBitrate = 0;
            long bestQualityArea = -1L;
            int bestQualityBitrate = -1;
            Object maxFormat = null;
            for (int i = 0; i < length; i++) {
                Object fmt = invokeMethodQuiet(trackSelectionGetFormatMethod, selection, i);
                formats[i] = fmt;
                ParsedFormat parsed = getOrParseFormat(fmt);
                int w = parsed != null ? parsed.width : 0;
                int h = parsed != null ? parsed.height : 0;
                int br = (parsed != null && parsed.bitrate > 0)
                        ? parsed.bitrate : readFormatBitrate(fmt);
                widths[i] = w;
                heights[i] = h;
                bitrates[i] = br;
                if (br > maxBitrate) {
                    maxBitrate = br;
                }
                long area = (long) w * (long) h;
                if (fmt != null && (maxFormat == null
                        || area > bestQualityArea
                        || (area == bestQualityArea && br > bestQualityBitrate))) {
                    bestQualityArea = area;
                    bestQualityBitrate = br;
                    maxFormat = fmt;
                }
                if (excluded != null && isTrackExcludedMethod != null) {
                    excluded[i] = invokeBooleanQuiet(isTrackExcludedMethod, selection, i, nowMs);
                }
            }

            int bestIdx = selectHighestQualityIndex(widths, heights, bitrates, excluded, origIdx);
            SelectionMode mode = resolveEffectiveMode(state);
            boolean forcing = isForcingMode(mode);
            int effectiveIdx;
            if (mode == SelectionMode.HIGHEST && length > 1) {
                effectiveIdx = bestIdx;
            } else if (mode == SelectionMode.MANUAL && length > 1) {
                effectiveIdx = selectManualOrFallbackIndex(
                        state.manualTrackIndex, widths, heights, bitrates, excluded, origIdx);
            } else {
                effectiveIdx = origIdx;
            }

            state.lastOriginalIndex = origIdx;
            state.lastBestIndex = bestIdx;
            state.lastEffectiveIndex = effectiveIdx;
            state.lastVideoTrackCount = length;
            state.lastAseChosenBitrateBps = (origIdx >= 0 && origIdx < length)
                    ? Math.max(0, bitrates[origIdx]) : 0;
            state.lastVideoBitrateBps = (effectiveIdx >= 0 && effectiveIdx < length)
                    ? Math.max(0, bitrates[effectiveIdx]) : 0;
            state.lastMaxAvailableBitrateBps = maxBitrate;
            state.activelyOverrodeAse = forcing && (effectiveIdx != origIdx);
            if (effectiveIdx >= 0 && effectiveIdx < length && formats[effectiveIdx] != null) {
                state.activeVideoFormatRef = new WeakReference<>(formats[effectiveIdx]);
            }
            if (maxFormat != null) {
                state.maxVideoFormatRef = new WeakReference<>(maxFormat);
            }
            activeVideoSelectionRef = new WeakReference<>(selection);
            Object ownerChunkSource = unwrapRef(state.chunkSourceRef);
            if (ownerChunkSource != null && ownerChunkSource != unwrapRef(activeVideoChunkSourceRef)) {
                activeVideoChunkSourceRef = new WeakReference<>(ownerChunkSource);
                Object bwMeter = readFieldQuiet(bandwidthMeterField, ownerChunkSource);
                if (bwMeter != null) {
                    activeBandwidthMeterRef = new WeakReference<>(bwMeter);
                }
                Object manifest = readFieldQuiet(manifestField, ownerChunkSource);
                if (manifest != null) {
                    activeManifestRef = new WeakReference<>(manifest);
                }
                Object bufferTracker = readFieldQuiet(bufferTrackerField, ownerChunkSource);
                if (bufferTracker != null) {
                    activeBufferTrackerRef = new WeakReference<>(bufferTracker);
                }
            }

            if (forcing && effectiveIdx != origIdx) {
                logBounded("action=override_video_track origIdx=" + origIdx
                        + " bestIdx=" + effectiveIdx
                        + " aseBps=" + state.lastAseChosenBitrateBps
                        + " forcedBps=" + state.lastVideoBitrateBps
                        + " tracks=" + length);
            }
            return effectiveIdx;
        } catch (Throwable error) {
            debugLog(Log.WARN, "ABR video track evaluation fell back to ASE: "
                    + error.getClass().getSimpleName());
            return origIdx;
        }
    }

    private void recordObservedCap(Object chunkSource, int capKbps, boolean bypassed) {
        if (capKbps > 0) {
            lastChunkSourceObservedCapKbps = capKbps;
            if (bypassed) {
                lastChunkSourceBypassedCapKbps = capKbps;
            }
        }
        Object selection = readFieldQuiet(trackSelectionField, chunkSource);
        if (selection != null) {
            VideoSelectionState state = trackedVideoSelections.get(selection);
            if (state != null && capKbps > 0) {
                state.lastObservedCapKbps = capKbps;
                if (bypassed) {
                    state.bypassedCapKbps = capKbps;
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Live telemetry polling & Format parsing cache
    // -------------------------------------------------------------------------

    private ParsedFormat getOrParseFormat(Object rawFormat) {
        if (rawFormat == null) {
            return null;
        }
        ParsedFormat cached = parsedFormatCache.get(rawFormat);
        if (cached != null) {
            return cached;
        }
        ParsedFormat parsed = null;
        if (formatToLogStringMethod != null) {
            Object rawStr = invokeStaticMethodQuiet(formatToLogStringMethod, rawFormat);
            if (rawStr instanceof String) {
                parsed = parseFormatLogString((String) rawStr);
            }
        }
        if (parsed == null || parsed == ParsedFormat.EMPTY) {
            int br = readFormatBitrate(rawFormat);
            parsed = br > 0
                    ? new ParsedFormat("", "", br, "", 0, 0, 0f, 0, 0, "")
                    : ParsedFormat.EMPTY;
        } else if (parsed.bitrate == 0) {
            int fieldBr = readFormatBitrate(rawFormat);
            if (fieldBr > 0) {
                parsed = new ParsedFormat(
                        parsed.id, parsed.mimeType, fieldBr, parsed.codecs,
                        parsed.width, parsed.height, parsed.fps,
                        parsed.channels, parsed.sampleRate, parsed.language);
            }
        }
        parsedFormatCache.put(rawFormat, parsed);
        return parsed;
    }

    private long pollBandwidthEstimateBps() {
        Object bwMeter = unwrapRef(activeBandwidthMeterRef);
        Method getter = bandwidthMeterGetEstimateMethod;
        if (bwMeter == null || getter == null) {
            return -1L;
        }
        Object res = invokeMethodQuiet(getter, bwMeter);
        if (res instanceof Long) {
            long estimate = (Long) res;
            return estimate > 0L ? estimate : -1L;
        }
        return -1L;
    }

    private long pollBufferedDurationUs(long playbackPositionUs, long fallbackBufferedUs) {
        Object tracker = unwrapRef(activeBufferTrackerRef);
        Method method = bufferTrackerBufferedMethod;
        if (tracker != null && method != null && playbackPositionUs >= 0L) {
            Object res = invokeMethodQuiet(method, tracker, playbackPositionUs);
            if (res instanceof Long) {
                long polled = (Long) res;
                if (polled >= 0L) {
                    return polled;
                }
            }
        }
        return fallbackBufferedUs >= 0L ? fallbackBufferedUs : -1L;
    }

    private boolean pollIsLive(long availableDurationUs) {
        Object manifest = unwrapRef(activeManifestRef);
        Field dynamicField = dashManifestDynamicField;
        if (manifest != null && dynamicField != null) {
            try {
                return dynamicField.getBoolean(manifest);
            } catch (Throwable ignored) {
                // Fall through to availableDurationUs heuristic.
            }
        }
        return availableDurationUs >= 0L && availableDurationUs != TIME_UNSET;
    }

    // -------------------------------------------------------------------------
    // Safe reflection & utility helpers
    // -------------------------------------------------------------------------

    private int readTrackType(Object chunkSource) {
        Field f = trackTypeField;
        if (chunkSource == null || f == null) {
            return -1;
        }
        try {
            return f.getInt(chunkSource);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private int readFormatBitrate(Object format) {
        Field f = formatBitrateField;
        if (format == null || f == null) {
            return 0;
        }
        try {
            int br = f.getInt(format);
            return Math.max(0, br);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private int resolveIndexInTrackGroupQuiet(Object selection, int selectionIndex) {
        if (selection == null || selectionIndex < 0) {
            return -1;
        }
        try {
            Object targetFormat = invokeMethodQuiet(
                    trackSelectionGetFormatMethod, selection, selectionIndex);
            if (targetFormat == null) {
                return -1;
            }
            // Look for TrackSelection's TrackGroup (zero-arg method returning a non-Format class
            // that owns a Format[] field) and locate targetFormat inside it.
            Class<?> cur = selection.getClass();
            while (cur != null && cur != Object.class) {
                for (Field f : safeDeclaredFields(cur)) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    Class<?> ft = f.getType();
                    if (ft == int[].class) {
                        f.setAccessible(true);
                        int[] arr = (int[]) f.get(selection);
                        if (arr != null && selectionIndex < arr.length) {
                            int len = invokeIntQuiet(trackSelectionLengthMethod, selection, -1);
                            if (arr.length == len && arr[selectionIndex] >= 0) {
                                return arr[selectionIndex];
                            }
                        }
                    }
                }
                cur = cur.getSuperclass();
            }
        } catch (Throwable ignored) {
            // Fall back safely.
        }
        return -1;
    }

    private static Method findConcreteMethodInHierarchy(Class<?> runtimeClass, Method interfaceMethod) {
        if (runtimeClass == null || interfaceMethod == null) {
            return null;
        }
        String name = interfaceMethod.getName();
        Class<?>[] params = interfaceMethod.getParameterTypes();
        Class<?> cur = runtimeClass;
        while (cur != null && cur != Object.class) {
            for (Method m : safeDeclaredMethods(cur)) {
                if (m.isBridge() || m.isSynthetic()
                        || Modifier.isAbstract(m.getModifiers())
                        || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (name.equals(m.getName()) && Arrays.equals(params, m.getParameterTypes())) {
                    try {
                        m.setAccessible(true);
                    } catch (Throwable ignored) {
                        // Proceed; libxposed can still hook inaccessible methods.
                    }
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private static List<?> extractListArg(List<Object> args) {
        if (args == null) {
            return null;
        }
        for (int i = args.size() - 1; i >= 0; i--) {
            Object arg = args.get(i);
            if (arg instanceof List) {
                return (List<?>) arg;
            }
        }
        return null;
    }

    private static int readIntArg(List<Object> args, int index, int fallback) {
        if (args == null || index < 0 || index >= args.size()) {
            return fallback;
        }
        Object val = args.get(index);
        return (val instanceof Integer) ? (Integer) val : fallback;
    }

    private static Object unwrapRef(WeakReference<Object> ref) {
        return ref == null ? null : ref.get();
    }

    private static Object readFieldQuiet(Field field, Object owner) {
        if (field == null || owner == null) {
            return null;
        }
        try {
            return field.get(owner);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeMethodQuiet(Method method, Object receiver, Object... args) {
        if (method == null || receiver == null) {
            return null;
        }
        try {
            return method.invoke(receiver, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeStaticMethodQuiet(Method method, Object... args) {
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(null, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int invokeIntQuiet(Method method, Object receiver, int fallback, Object... args) {
        Object res = invokeMethodQuiet(method, receiver, args);
        return (res instanceof Integer) ? (Integer) res : fallback;
    }

    private static boolean invokeBooleanQuiet(Method method, Object receiver, Object... args) {
        Object res = invokeMethodQuiet(method, receiver, args);
        return (res instanceof Boolean) && (Boolean) res;
    }

    private static long safeElapsedRealtime() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static Constructor<?>[] safeDeclaredConstructors(Class<?> owner) {
        if (owner == null) return new Constructor<?>[0];
        try {
            return owner.getDeclaredConstructors();
        } catch (Throwable ignored) {
            return new Constructor<?>[0];
        }
    }

    private static Method[] safeDeclaredMethods(Class<?> owner) {
        if (owner == null) return new Method[0];
        try {
            return owner.getDeclaredMethods();
        } catch (Throwable ignored) {
            return new Method[0];
        }
    }

    private static Field[] safeDeclaredFields(Class<?> owner) {
        if (owner == null) return new Field[0];
        try {
            return owner.getDeclaredFields();
        } catch (Throwable ignored) {
            return new Field[0];
        }
    }

    private static void runGuarded(Runnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // Hooks must never disrupt Netflix playback.
        }
    }

    private void unhookQuiet(XposedInterface.HookHandle handle) {
        if (handle == null) {
            return;
        }
        try {
            handle.unhook();
        } catch (Throwable error) {
            debugLog(Log.WARN, "Could not unhook ABR handle: " + error.getClass().getSimpleName());
        }
    }

    private void logBounded(String details) {
        if (!debugLogging) {
            return;
        }
        long index = logCounter.incrementAndGet();
        if (index > MAX_LOG_EVENTS) {
            return;
        }
        safeLog(Log.INFO, "playback_abr#" + index + " " + details);
    }

    private void debugLog(int priority, String message) {
        if (debugLogging) {
            safeLog(priority, message);
        }
    }

    private void safeLog(int priority, String message) {
        if (module == null) {
            return;
        }
        try {
            module.log(priority, TAG, message);
        } catch (Throwable ignored) {
            // Diagnostics must never interfere with Netflix playback.
        }
    }
}
