package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

/**
 * Pure-JVM JUnit 4 unit tests for {@link NetflixPlaybackAbrController}.
 */
public final class NetflixPlaybackAbrControllerTest {

    @Test
    public void selectHighestBitrateIndexPicksHighestAvailableTrack() {
        int[] bitrates = {540_000, 1_450_000, 6_420_000, 3_180_000, 890_000};
        boolean[] excluded = {false, false, false, false, false};

        assertEquals(2, NetflixPlaybackAbrController.selectHighestBitrateIndex(bitrates, excluded, 1));
        assertEquals(2, NetflixPlaybackAbrController.selectHighestBitrateIndex(bitrates, null, 0));
    }

    @Test
    public void selectHighestBitrateIndexRespectsCdnExclusionFailover() {
        int[] bitrates = {540_000, 1_450_000, 6_420_000, 3_180_000};
        boolean[] topExcluded = {false, false, true, false};

        // Top 6.42 Mbps track failed with CDN 404/500 -> cleanly fail over to 3.18 Mbps.
        assertEquals(3, NetflixPlaybackAbrController.selectHighestBitrateIndex(bitrates, topExcluded, 0));

        // Top two excluded -> fail over to 1.45 Mbps.
        boolean[] topTwoExcluded = {false, false, true, true};
        assertEquals(1, NetflixPlaybackAbrController.selectHighestBitrateIndex(bitrates, topTwoExcluded, 0));
    }

    @Test
    public void selectHighestBitrateIndexFallsBackSafelyWhenAllExcluded() {
        int[] bitrates = {540_000, 3_180_000, 6_420_000};
        boolean[] allExcluded = {true, true, true};

        // Falls back to highest positive bitrate overall rather than returning -1.
        assertEquals(2, NetflixPlaybackAbrController.selectHighestBitrateIndex(bitrates, allExcluded, 0));
    }

    @Test
    public void selectHighestBitrateIndexHandlesEmptySingleTrackAndInvalidBitrates() {
        // Null / empty arrays preserve originalIndex.
        assertEquals(0, NetflixPlaybackAbrController.selectHighestBitrateIndex(null, null, 0));
        assertEquals(2, NetflixPlaybackAbrController.selectHighestBitrateIndex(new int[0], new boolean[0], 2));

        // Single track returns 0 safely.
        assertEquals(0, NetflixPlaybackAbrController.selectHighestBitrateIndex(
                new int[]{2_500_000}, new boolean[]{false}, 0));

        // All invalid / NO_VALUE (-1 or 0) bitrates preserve ASE's originalIndex.
        int[] unknownBitrates = {-1, 0, -1};
        assertEquals(1, NetflixPlaybackAbrController.selectHighestBitrateIndex(
                unknownBitrates, new boolean[]{false, false, false}, 1));

        // Out-of-range originalIndex clamps safely to 0 when no positive bitrate exists.
        assertEquals(0, NetflixPlaybackAbrController.selectHighestBitrateIndex(
                unknownBitrates, null, 99));

        // Shorter excluded array does not throw IndexOutOfBounds.
        int[] bitrates = {1_000_000, 4_000_000, 8_000_000};
        assertEquals(2, NetflixPlaybackAbrController.selectHighestBitrateIndex(
                bitrates, new boolean[]{true}, 0));
    }

    @Test
    public void selectHighestQualityIndexPrefersResolutionOverBitrate() {
        // 1080p AV1 @ 2.5 Mbps MUST beat 720p AVC @ 3.5 Mbps!
        int[] widths = {854, 1280, 1920, 1280};
        int[] heights = {480, 720, 1080, 720};
        int[] bitrates = {1_200_000, 3_500_000, 2_500_000, 2_100_000};
        boolean[] excluded = {false, false, false, false};

        assertEquals(2, NetflixPlaybackAbrController.selectHighestQualityIndex(
                widths, heights, bitrates, excluded, 1));

        // Same resolution ties break by bitrate descending (1080p @ 6.42M beats 1080p @ 2.5M).
        int[] widthsTie = {1280, 1920, 1920};
        int[] heightsTie = {720, 1080, 1080};
        int[] bitratesTie = {4_000_000, 2_500_000, 6_420_000};
        assertEquals(2, NetflixPlaybackAbrController.selectHighestQualityIndex(
                widthsTie, heightsTie, bitratesTie, null, 0));

        // If 1080p is CDN-excluded, cleanly fail over to highest non-excluded 720p bitrate.
        boolean[] exclude1080 = {false, false, true, false};
        assertEquals(1, NetflixPlaybackAbrController.selectHighestQualityIndex(
                widths, heights, bitrates, exclude1080, 0));

        // If every track is excluded, fall back to highest resolution/bitrate overall.
        boolean[] allExcluded = {true, true, true, true};
        assertEquals(2, NetflixPlaybackAbrController.selectHighestQualityIndex(
                widths, heights, bitrates, allExcluded, 0));

        // Unknown dimensions (<= 0) naturally fall back to highest bitrate.
        int[] zeroDims = {0, 0, 0};
        int[] brOnly = {1_500_000, 5_200_000, 3_100_000};
        assertEquals(1, NetflixPlaybackAbrController.selectHighestQualityIndex(
                zeroDims, zeroDims, brOnly, null, 0));
        assertEquals(1, NetflixPlaybackAbrController.selectHighestQualityIndex(
                null, null, brOnly, null, 0));

        // All invalid bitrates preserve safe originalIndex.
        assertEquals(2, NetflixPlaybackAbrController.selectHighestQualityIndex(
                widths, heights, new int[]{0, -1, 0, 0}, null, 2));
    }

    @Test
    public void selectManualOrFallbackIndexLocksTrackAndFailsOverToNearestOnExclusion() {
        int[] widths = {1920, 1920, 1280, 1280, 854};
        int[] heights = {1080, 1080, 720, 720, 480};
        int[] bitrates = {6_420_000, 3_200_000, 3_500_000, 2_000_000, 1_000_000};
        boolean[] noneExcluded = {false, false, false, false, false};

        // Non-excluded manual selection is honored verbatim (even lower res than max).
        assertEquals(3, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                3, widths, heights, bitrates, noneExcluded, 0));

        // Manual 1080p @ 6.42M is excluded -> picks nearest resolution (1080p @ 3.2M, idx 1),
        // NOT 720p @ 3.5M even though 3.5M is closer in bitrate!
        boolean[] idx0Excluded = {true, false, false, false, false};
        assertEquals(1, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                0, widths, heights, bitrates, idx0Excluded, 4));

        // Manual 720p @ 3.5M (idx 2) is excluded -> picks same-res 720p @ 2.0M (idx 3).
        boolean[] idx2Excluded = {false, false, true, false, false};
        assertEquals(3, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                2, widths, heights, bitrates, idx2Excluded, 0));

        // Both 720p tracks excluded -> picks 480p (pixel area diff ~511k) over 1080p (diff ~1.15M).
        boolean[] both720Excluded = {false, false, true, true, false};
        assertEquals(4, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                2, widths, heights, bitrates, both720Excluded, 0));

        // Unknown dimensions fall back to nearest bitrate.
        int[] unknownDims = {0, 0, 0};
        int[] brs = {1_000_000, 3_000_000, 6_000_000};
        assertEquals(0, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                1, unknownDims, unknownDims, brs, new boolean[]{false, true, false}, 2));

        // Out-of-bounds manual index falls back safely to originalIndex.
        assertEquals(2, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                99, widths, heights, bitrates, noneExcluded, 2));
        assertEquals(1, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                -1, widths, heights, bitrates, noneExcluded, 1));

        // All excluded keeps manualIndex safely rather than returning -1.
        boolean[] allExcluded = {true, true, true, true, true};
        assertEquals(2, NetflixPlaybackAbrController.selectManualOrFallbackIndex(
                2, widths, heights, bitrates, allExcluded, 0));
    }

    @Test
    public void parseFormatLogStringParsesHevcAv1AndAvcVideoFormats() {
        String hevc = "id=81234567, mimeType=video/hevc, bitrate=6420000, "
                + "codecs=hvc1.1.6.L120.90, drm=[widevine,cenc], res=1920x1080, "
                + "color=BT2020/Limited range/PQ/10/10, fps=23.976, language=en";
        NetflixPlaybackAbrController.ParsedFormat parsedHevc =
                NetflixPlaybackAbrController.parseFormatLogString(hevc);

        assertEquals("81234567", parsedHevc.id);
        assertEquals("video/hevc", parsedHevc.mimeType);
        assertEquals(6_420_000, parsedHevc.bitrate);
        assertEquals("hvc1.1.6.L120.90", parsedHevc.codecs);
        assertEquals(1920, parsedHevc.width);
        assertEquals(1080, parsedHevc.height);
        assertEquals(23.976f, parsedHevc.fps, 0.001f);
        assertEquals(0, parsedHevc.channels);
        assertEquals(0, parsedHevc.sampleRate);
        assertEquals("en", parsedHevc.language);

        String av1 = "id=av1_4k, mimeType=video/av01, bitrate=14850000, "
                + "codecs=av01.0.12M.10, res=3840x2160, fps=59.94";
        NetflixPlaybackAbrController.ParsedFormat parsedAv1 =
                NetflixPlaybackAbrController.parseFormatLogString(av1);

        assertEquals("av1_4k", parsedAv1.id);
        assertEquals("video/av01", parsedAv1.mimeType);
        assertEquals(14_850_000, parsedAv1.bitrate);
        assertEquals("av01.0.12M.10", parsedAv1.codecs);
        assertEquals(3840, parsedAv1.width);
        assertEquals(2160, parsedAv1.height);
        assertEquals(59.94f, parsedAv1.fps, 0.001f);

        String avc = "id=avc_720, mimeType=video/avc, bitrate=2150000, "
                + "codecs=avc1.64001f, res=1280x720, fps=29.97";
        NetflixPlaybackAbrController.ParsedFormat parsedAvc =
                NetflixPlaybackAbrController.parseFormatLogString(avc);

        assertEquals("video/avc", parsedAvc.mimeType);
        assertEquals(2_150_000, parsedAvc.bitrate);
        assertEquals("avc1.64001f", parsedAvc.codecs);
        assertEquals(1280, parsedAvc.width);
        assertEquals(720, parsedAvc.height);
        assertEquals(29.97f, parsedAvc.fps, 0.001f);
    }

    @Test
    public void parseFormatLogStringParsesEac3AndAacAudioFormats() {
        String eac3 = "id=audio_en_51, mimeType=audio/eac3-joc, bitrate=768000, "
                + "codecs=ec+3, channels=6, sample_rate=48000, language=en, "
                + "selectionFlags=[default]";
        NetflixPlaybackAbrController.ParsedFormat parsedEac3 =
                NetflixPlaybackAbrController.parseFormatLogString(eac3);

        assertEquals("audio_en_51", parsedEac3.id);
        assertEquals("audio/eac3-joc", parsedEac3.mimeType);
        assertEquals(768_000, parsedEac3.bitrate);
        assertEquals("ec+3", parsedEac3.codecs);
        assertEquals(6, parsedEac3.channels);
        assertEquals(48_000, parsedEac3.sampleRate);
        assertEquals("en", parsedEac3.language);
        assertEquals(0, parsedEac3.width);
        assertEquals(0, parsedEac3.height);

        String aac = "id=audio_ja_20, mimeType=audio/mp4a-latm, bitrate=128000, "
                + "codecs=mp4a.40.2, channels=2, sample_rate=48000, language=ja";
        NetflixPlaybackAbrController.ParsedFormat parsedAac =
                NetflixPlaybackAbrController.parseFormatLogString(aac);

        assertEquals("audio/mp4a-latm", parsedAac.mimeType);
        assertEquals(128_000, parsedAac.bitrate);
        assertEquals("mp4a.40.2", parsedAac.codecs);
        assertEquals(2, parsedAac.channels);
        assertEquals(48_000, parsedAac.sampleRate);
        assertEquals("ja", parsedAac.language);
    }

    @Test
    public void parseFormatLogStringHandlesNullEmptyAndMalformedStringsGracefully() {
        assertSame(NetflixPlaybackAbrController.ParsedFormat.EMPTY,
                NetflixPlaybackAbrController.parseFormatLogString(null));
        assertSame(NetflixPlaybackAbrController.ParsedFormat.EMPTY,
                NetflixPlaybackAbrController.parseFormatLogString(""));
        assertSame(NetflixPlaybackAbrController.ParsedFormat.EMPTY,
                NetflixPlaybackAbrController.parseFormatLogString("   "));
        assertSame(NetflixPlaybackAbrController.ParsedFormat.EMPTY,
                NetflixPlaybackAbrController.parseFormatLogString("null"));
        assertSame(NetflixPlaybackAbrController.ParsedFormat.EMPTY,
                NetflixPlaybackAbrController.parseFormatLogString("garbage without equals"));

        // Malformed numeric fields and null tokens never throw and sanitize cleanly.
        NetflixPlaybackAbrController.ParsedFormat malformed =
                NetflixPlaybackAbrController.parseFormatLogString(
                        "id=null, mimeType=video/hevc, bitrate=NaN, res=badxres, fps=Infinity, "
                                + "channels=-2, sample_rate=abc, language=null");
        assertNotNull(malformed);
        assertEquals("", malformed.id);
        assertEquals("video/hevc", malformed.mimeType);
        assertEquals(0, malformed.bitrate);
        assertEquals(0, malformed.width);
        assertEquals(0, malformed.height);
        assertEquals(0f, malformed.fps, 0.0001f);
        assertEquals(0, malformed.channels);
        assertEquals(0, malformed.sampleRate);
        assertEquals("", malformed.language);
    }

    @Test
    public void controllerWithoutTargetsReturnsEmptySnapshotSafely() {
        NetflixPlaybackAbrController controller = new NetflixPlaybackAbrController();
        assertFalse(controller.hasRequiredTargets());
        controller.reconfigure(true, true, true, false);

        assertEquals(NetflixPlaybackAbrController.SelectionMode.HIGHEST,
                controller.getEffectiveSelectionMode());
        assertEquals(-1, controller.getManualTrackIndex());
        assertEquals(0, controller.getAvailableVideoTracks().size());

        NetflixPlaybackAbrController.PlaybackTelemetrySnapshot snap = controller.captureSnapshot();
        assertNotNull(snap);
        assertFalse(snap.hasActiveSession);
        assertEquals(NetflixPlaybackAbrController.SelectionMode.HIGHEST, snap.selectionMode);
        assertEquals(-1, snap.manualTrackIndex);
        assertEquals(-1L, snap.getBufferedDurationMs());
        assertEquals(-1L, snap.bandwidthEstimateBps);
        controller.disable();
        assertEquals(NetflixPlaybackAbrController.SelectionMode.AUTO,
                controller.getEffectiveSelectionMode());
    }
}
