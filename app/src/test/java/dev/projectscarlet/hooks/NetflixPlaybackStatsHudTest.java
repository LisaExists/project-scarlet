package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure-JVM JUnit 4 unit tests for {@link NetflixPlaybackStatsHud} layout math and telemetry
 * line formatters.
 */
public final class NetflixPlaybackStatsHudTest {

    @Test
    public void computeToggleLayoutLandscapePlacesButtonLeftOfActionCluster() {
        // 2400x1080 @ 3.0 density => widthDp = 800 (>= 560) => landscape
        float density = 3.0f;
        int safeTop = 24;
        int safeRight = 96;

        NetflixPlaybackStatsHud.ToggleLayout zeroActions =
                NetflixPlaybackStatsHud.computeToggleLayout(2400, 1080, density, safeTop, safeRight, 0);
        assertTrue(zeroActions.landscape);
        assertEquals(0, zeroActions.clampedActionsCount);
        assertEquals(safeTop + 30, zeroActions.topMarginPx);      // safeTop + 10dp
        assertEquals(safeRight + 12, zeroActions.endMarginPx);    // safeRight + 0*56dp + 4dp

        NetflixPlaybackStatsHud.ToggleLayout oneAction =
                NetflixPlaybackStatsHud.computeToggleLayout(2400, 1080, density, safeTop, safeRight, 1);
        assertEquals(1, oneAction.clampedActionsCount);
        assertEquals(safeRight + 168 + 12, oneAction.endMarginPx);

        NetflixPlaybackStatsHud.ToggleLayout twoActions =
                NetflixPlaybackStatsHud.computeToggleLayout(2400, 1080, density, safeTop, safeRight, 2);
        assertEquals(2, twoActions.clampedActionsCount);
        assertEquals(safeRight + (2 * 168) + 12, twoActions.endMarginPx);

        NetflixPlaybackStatsHud.ToggleLayout threeActions =
                NetflixPlaybackStatsHud.computeToggleLayout(2400, 1080, density, safeTop, safeRight, 3);
        assertEquals(3, threeActions.clampedActionsCount);
        assertEquals(safeRight + (3 * 168) + 12, threeActions.endMarginPx);

        // Actions > 3 clamp to 3; negative actions clamp to 0
        NetflixPlaybackStatsHud.ToggleLayout fiveActions =
                NetflixPlaybackStatsHud.computeToggleLayout(2400, 1080, density, safeTop, safeRight, 5);
        assertEquals(3, fiveActions.clampedActionsCount);
        assertEquals(threeActions.endMarginPx, fiveActions.endMarginPx);

        NetflixPlaybackStatsHud.ToggleLayout negativeActions =
                NetflixPlaybackStatsHud.computeToggleLayout(2400, 1080, density, safeTop, safeRight, -2);
        assertEquals(0, negativeActions.clampedActionsCount);
        assertEquals(zeroActions.endMarginPx, negativeActions.endMarginPx);
    }

    @Test
    public void computeToggleLayoutPortraitAndCompactPlacesButtonBelowTopBar() {
        float density = 3.0f;
        int safeTop = 84;
        int safeRight = 18;

        // Portrait: 1080x2400
        NetflixPlaybackStatsHud.ToggleLayout portrait =
                NetflixPlaybackStatsHud.computeToggleLayout(1080, 2400, density, safeTop, safeRight, 3);
        assertFalse(portrait.landscape);
        assertEquals(safeTop + 168, portrait.topMarginPx);  // safeTop + 56dp
        assertEquals(safeRight + 36, portrait.endMarginPx); // safeRight + 12dp

        // Compact landscape (width >= height, but widthDp = 480 < 560, e.g. split-screen / PiP)
        NetflixPlaybackStatsHud.ToggleLayout compact =
                NetflixPlaybackStatsHud.computeToggleLayout(960, 720, 2.0f, 20, 10, 2);
        assertFalse(compact.landscape);
        assertEquals(20 + 112, compact.topMarginPx);  // safeTop + 56dp
        assertEquals(10 + 24, compact.endMarginPx);   // safeRight + 12dp

        // Negative safe insets clamp cleanly to 0
        NetflixPlaybackStatsHud.ToggleLayout negativeInsets =
                NetflixPlaybackStatsHud.computeToggleLayout(1080, 2400, 2.0f, -10, -5, 1);
        assertEquals(112, negativeInsets.topMarginPx);
        assertEquals(24, negativeInsets.endMarginPx);
    }

    @Test
    public void formatBitrateMbpsHandlesValidAndMissingValues() {
        assertEquals("6.42 Mbps", NetflixPlaybackStatsHud.formatBitrateMbps(6_420_000L));
        assertEquals("0.75 Mbps", NetflixPlaybackStatsHud.formatBitrateMbps(750_000L));
        assertEquals("18.50 Mbps", NetflixPlaybackStatsHud.formatBitrateMbps(18_500_000L));
        assertEquals("--", NetflixPlaybackStatsHud.formatBitrateMbps(0L));
        assertEquals("--", NetflixPlaybackStatsHud.formatBitrateMbps(-100L));
    }

    @Test
    public void formatVideoLineCoversNormalForcedOverrideCapBypassedAndWaiting() {
        // Waiting / no session
        assertEquals(
                "Waiting for playback\u2026",
                NetflixPlaybackStatsHud.formatVideoLine(NetflixPlaybackStatsHud.StatsData.EMPTY)
        );
        assertEquals(
                "Waiting for playback\u2026",
                NetflixPlaybackStatsHud.formatVideoLine(null)
        );

        // Normal playback
        NetflixPlaybackStatsHud.StatsData normal = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .videoBitrateBps(6_420_000L)
                .maxVideoBitrateBps(6_420_000L)
                .build();
        assertEquals("6.42 / 6.42 Mbps", NetflixPlaybackStatsHud.formatVideoLine(normal));

        // Forced max actively overrode ASE
        NetflixPlaybackStatsHud.StatsData overridden = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .videoBitrateBps(6_420_000L)
                .maxVideoBitrateBps(6_420_000L)
                .aseChosenBitrateBps(2_150_000L)
                .forcedMaxEnabled(true)
                .activelyOverrodeAse(true)
                .build();
        assertEquals(
                "6.42 / 6.42 Mbps (ASE: 2.15)",
                NetflixPlaybackStatsHud.formatVideoLine(overridden)
        );

        // Cap bypassed + ASE override together
        NetflixPlaybackStatsHud.StatsData capBypassed = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .videoBitrateBps(15_200_000L)
                .maxVideoBitrateBps(15_200_000L)
                .aseChosenBitrateBps(4_500_000L)
                .forcedMaxEnabled(true)
                .activelyOverrodeAse(true)
                .bypassedCapKbps(3000)
                .build();
        assertEquals(
                "15.20 / 15.20 Mbps (ASE: 4.50) (cap off)",
                NetflixPlaybackStatsHud.formatVideoLine(capBypassed)
        );

        // Cap bypassed without ASE override
        NetflixPlaybackStatsHud.StatsData capOnly = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .videoBitrateBps(8_000_000L)
                .maxVideoBitrateBps(8_000_000L)
                .bypassedCapKbps(2500)
                .build();
        assertEquals(
                "8.00 / 8.00 Mbps (cap off)",
                NetflixPlaybackStatsHud.formatVideoLine(capOnly)
        );
    }

    @Test
    public void formatResolutionLineShowsDimensionsFpsTracksAndMaxWhenLower() {
        NetflixPlaybackStatsHud.StatsData atMax = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .videoWidth(1920)
                .videoHeight(1080)
                .maxVideoWidth(1920)
                .maxVideoHeight(1080)
                .videoFps(23.976f)
                .videoTrackCount(8)
                .build();
        assertEquals(
                "1920x1080 @ 23.98 fps (8 tracks)",
                NetflixPlaybackStatsHud.formatResolutionLine(atMax)
        );

        NetflixPlaybackStatsHud.StatsData belowMax = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .videoWidth(1280)
                .videoHeight(720)
                .maxVideoWidth(1920)
                .maxVideoHeight(1080)
                .videoFps(24.0f)
                .videoTrackCount(1)
                .build();
        assertEquals(
                "1280x720 @ 24 fps (1 track) (max 1920x1080)",
                NetflixPlaybackStatsHud.formatResolutionLine(belowMax)
        );
    }

    @Test
    public void formatCodecLabelRecognizesHevcAv1AvcAndVp9() {
        assertEquals(
                "HEVC (hvc1.1.6.L120)",
                NetflixPlaybackStatsHud.formatCodecLabel("video/hevc", "hvc1.1.6.L120")
        );
        assertEquals(
                "AV1 (av01.0.08M.08)",
                NetflixPlaybackStatsHud.formatCodecLabel("video/av01", "av01.0.08M.08")
        );
        assertEquals(
                "AV1",
                NetflixPlaybackStatsHud.formatCodecLabel("video/av01", "")
        );
        assertEquals(
                "AVC (avc1.640028)",
                NetflixPlaybackStatsHud.formatCodecLabel("video/avc", "avc1.640028")
        );
        assertEquals(
                "VP9 (vp09.00.41.08)",
                NetflixPlaybackStatsHud.formatCodecLabel("video/x-vnd.on2.vp9", "vp09.00.41.08")
        );
        assertEquals("--", NetflixPlaybackStatsHud.formatCodecLabel(null, null));
    }

    @Test
    public void formatAudioLineFormatsEac3AacAndMissingLanguage() {
        NetflixPlaybackStatsHud.StatsData eac3 = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .audioBitrateBps(192_000L)
                .audioMimeType("audio/eac3")
                .audioCodecs("ec-3")
                .audioChannels(6)
                .audioSampleRate(48_000)
                .audioLanguage("en")
                .build();
        assertEquals(
                "192 kbps \u00b7 EAC3 5.1 \u00b7 48kHz (en)",
                NetflixPlaybackStatsHud.formatAudioLine(eac3)
        );

        NetflixPlaybackStatsHud.StatsData aacNoLang = new NetflixPlaybackStatsHud.StatsData.Builder()
                .hasSession(true)
                .audioBitrateBps(128_000L)
                .audioMimeType("audio/mp4a-latm")
                .audioCodecs("mp4a.40.2")
                .audioChannels(2)
                .audioSampleRate(44_100)
                .audioLanguage("")
                .build();
        assertEquals(
                "128 kbps \u00b7 AAC 2.0 \u00b7 44.1kHz",
                NetflixPlaybackStatsHud.formatAudioLine(aacNoLang)
        );

        // "und" treated as missing language
        assertEquals(
                "96 kbps \u00b7 Opus 2.0 \u00b7 48kHz",
                NetflixPlaybackStatsHud.formatAudioLine(96_000L, "audio/opus", "opus", 2, 48_000, "und")
        );

        assertEquals(
                "--",
                NetflixPlaybackStatsHud.formatAudioLine(0L, null, null, 0, 0, null)
        );
    }

    @Test
    public void formatBandwidthAndBufferLinesHandleVodAndLive() {
        assertEquals("48.2 Mbps est", NetflixPlaybackStatsHud.formatBandwidthLine(48_200_000L));
        assertEquals("6.42 Mbps est", NetflixPlaybackStatsHud.formatBandwidthLine(6_420_000L));
        assertEquals("--", NetflixPlaybackStatsHud.formatBandwidthLine(0L));

        assertEquals("24.6 s \u00b7 VOD", NetflixPlaybackStatsHud.formatBufferLine(24_600L, false));
        assertEquals("8.2 s \u00b7 LIVE", NetflixPlaybackStatsHud.formatBufferLine(8_200L, true));
        assertEquals("-- \u00b7 VOD", NetflixPlaybackStatsHud.formatBufferLine(-1L, false));
        assertEquals("-- \u00b7 LIVE", NetflixPlaybackStatsHud.formatBufferLine(-1L, true));
    }

    @Test
    public void computeQualityPillLayoutAvoidsOverlapWithStatsButtonInLandscapeAndPortrait() {
        float density = 3.0f;
        int safeTop = 24;
        int safeRight = 96;

        // Landscape without Stats button: inline left of 2 Netflix actions
        NetflixPlaybackStatsHud.ToggleLayout landNoStats =
                NetflixPlaybackStatsHud.computeQualityPillLayout(
                        2400, 1080, density, safeTop, safeRight, 2, false);
        assertTrue(landNoStats.landscape);
        assertEquals(safeTop + 39, landNoStats.topMarginPx);            // safeTop + 13dp
        assertEquals(safeRight + (2 * 168) + 12, landNoStats.endMarginPx);

        // Landscape with Stats button: shifted left by 36dp icon + 8dp gap = 44dp (132px @ 3x)
        NetflixPlaybackStatsHud.ToggleLayout landWithStats =
                NetflixPlaybackStatsHud.computeQualityPillLayout(
                        2400, 1080, density, safeTop, safeRight, 2, true);
        assertTrue(landWithStats.landscape);
        assertEquals(landNoStats.topMarginPx, landWithStats.topMarginPx);
        assertEquals(landNoStats.endMarginPx + 132, landWithStats.endMarginPx);

        // Portrait without Stats button: below top-right bar at safeRight + 12dp
        NetflixPlaybackStatsHud.ToggleLayout portNoStats =
                NetflixPlaybackStatsHud.computeQualityPillLayout(
                        1080, 2400, density, 84, 18, 3, false);
        assertFalse(portNoStats.landscape);
        assertEquals(84 + 177, portNoStats.topMarginPx);   // safeTop + 59dp
        assertEquals(18 + 36, portNoStats.endMarginPx);    // safeRight + 12dp

        // Portrait with Stats button: left of 36dp Stats icon + 8dp gap (safeRight + 56dp)
        NetflixPlaybackStatsHud.ToggleLayout portWithStats =
                NetflixPlaybackStatsHud.computeQualityPillLayout(
                        1080, 2400, density, 84, 18, 3, true);
        assertFalse(portWithStats.landscape);
        assertEquals(portNoStats.topMarginPx, portWithStats.topMarginPx);
        assertEquals(18 + 168, portWithStats.endMarginPx); // safeRight + 56dp
    }

    @Test
    public void qualityPillAndOptionFormattersProduceConciseReadableLabels() {
        assertEquals("1080p", NetflixPlaybackStatsHud.formatQualityPillLabel("AUTO", 1080));
        assertEquals("720p", NetflixPlaybackStatsHud.formatQualityPillLabel("MANUAL", 720));
        assertEquals("1080p", NetflixPlaybackStatsHud.formatQualityPillLabel("HIGHEST", 1080));
        assertEquals("MAX", NetflixPlaybackStatsHud.formatQualityPillLabel("HIGHEST", 0));
        assertEquals("AUTO", NetflixPlaybackStatsHud.formatQualityPillLabel("AUTO", 0));
        assertEquals("AUTO", NetflixPlaybackStatsHud.formatQualityPillLabel(null, 0));
        assertEquals("MANUAL", NetflixPlaybackStatsHud.formatQualityPillLabel("MANUAL", 0));

        NetflixPlaybackStatsHud.QualityOption hevc1080 = new NetflixPlaybackStatsHud.QualityOption(
                0, 1920, 1080, 6_420_000, 24.0f, "HEVC", false);
        assertEquals(
                "1080p \u00b7 6.42 Mbps \u00b7 HEVC \u00b7 24 fps",
                NetflixPlaybackStatsHud.formatQualityOptionLabel(hevc1080)
        );

        NetflixPlaybackStatsHud.QualityOption av1NoFps = new NetflixPlaybackStatsHud.QualityOption(
                1, 1920, 1080, 2_500_000, 0f, "AV1", true);
        assertEquals(
                "1080p \u00b7 2.50 Mbps \u00b7 AV1",
                NetflixPlaybackStatsHud.formatQualityOptionLabel(av1NoFps)
        );

        NetflixPlaybackStatsHud.QualityOption emptyTrack = new NetflixPlaybackStatsHud.QualityOption(
                2, 0, 0, 0, 0f, "", false);
        assertEquals("Track 3", NetflixPlaybackStatsHud.formatQualityOptionLabel(emptyTrack));
        assertEquals("--", NetflixPlaybackStatsHud.formatQualityOptionLabel(null));

        assertEquals("HEVC", NetflixPlaybackStatsHud.formatShortCodecFamily("video/hevc", "hvc1.1.6.L120"));
        assertEquals("AV1", NetflixPlaybackStatsHud.formatShortCodecFamily("video/av01", "av01.0.08M.08"));
        assertEquals("AVC", NetflixPlaybackStatsHud.formatShortCodecFamily("video/avc", "avc1.640028"));
    }
}
