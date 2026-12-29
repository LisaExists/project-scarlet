package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure-JVM JUnit 4 unit tests for {@link NetflixForcedSubtitlesController}.
 */
public final class NetflixForcedSubtitlesControllerTest {

    @Test
    public void shouldSuppressSubtitleTrackMatchesForcedFlagAndForcedTrackTypesOnly() {
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(true, null));
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(true, ""));
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(true, "PRIMARY"));
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(
                true, "FORCED_NARRATIVE_SUBTITLE"));

        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(
                false, "FORCED_NARRATIVE_SUBTITLE"));
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(
                false, "forced_narrative_subtitle"));
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(
                false, "FORCED_NARRATIVE"));
        assertTrue(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(
                false, "  forced_narrative  "));

        assertFalse(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(false, "PRIMARY"));
        assertFalse(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(false, "ASSISTIVE"));
        assertFalse(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(
                false, "CLOSE_CAPTION_SUBTITLE"));
        assertFalse(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(false, ""));
        assertFalse(NetflixForcedSubtitlesController.shouldSuppressSubtitleTrack(false, null));
    }

    @Test
    public void filterSelectTracksArraysNullsOnlyForcedTextSlotsAndPreservesVideoAudioAndNormalSubs() {
        Object videoCfg = new Object();
        Object audioCfg = new Object();
        Object forcedTextCfg = new Object();
        Object normalTextCfg = new Object();

        Object videoSel = "video-track";
        Object audioSel = "audio-track";
        Object forcedTextSel = "forced-subtitle-track";
        Object normalTextSel = "normal-subtitle-track";

        Object[] configs = new Object[]{videoCfg, audioCfg, forcedTextCfg, normalTextCfg};
        Object[] selections = new Object[]{videoSel, audioSel, forcedTextSel, normalTextSel};

        int suppressed = NetflixForcedSubtitlesController.filterSelectTracksArrays(
                configs,
                selections,
                "forced-subtitle-track"::equals
        );

        assertEquals(1, suppressed);
        assertSame(videoCfg, configs[0]);
        assertSame(videoSel, selections[0]);
        assertSame(audioCfg, configs[1]);
        assertSame(audioSel, selections[1]);
        assertNull(configs[2]);
        assertNull(selections[2]);
        assertSame(normalTextCfg, configs[3]);
        assertSame(normalTextSel, selections[3]);
    }

    @Test
    public void filterSelectTracksArraysHandlesNullEmptyAndMismatchedLengthsSafely() {
        assertEquals(0, NetflixForcedSubtitlesController.filterSelectTracksArrays(
                null, new Object[1], sel -> true));
        assertEquals(0, NetflixForcedSubtitlesController.filterSelectTracksArrays(
                new Object[1], null, sel -> true));
        assertEquals(0, NetflixForcedSubtitlesController.filterSelectTracksArrays(
                new Object[1], new Object[1], null));

        Object extraCfg = new Object();
        Object[] configs = new Object[]{null, new Object(), extraCfg};
        Object[] selections = new Object[]{new Object(), null};
        assertEquals(0, NetflixForcedSubtitlesController.filterSelectTracksArrays(
                configs, selections, sel -> true));
        assertNotNull(configs[1]);
        assertSame(extraCfg, configs[2]);
        assertNotNull(selections[0]);
    }
}
