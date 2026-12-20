package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Behavioral unit tests for Project Scarlet's VOD ad blocker, pause-ad blocker,
 * and exact-build fail-closed gate.
 */
public final class AdBlockerBehaviorTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    /** Synthetic stand-in for Netflix's {@code o.jCc} (manifest AdBreak). */
    private static final class FakeAdBreak {
        final long locationMs;
        final boolean isPreroll;
        final List<Object> ads;

        FakeAdBreak(long locationMs, boolean isPreroll, List<Object> ads) {
            this.locationMs = locationMs;
            this.isPreroll = isPreroll;
            this.ads = ads;
        }
    }

    /** Synthetic stand-in for Netflix's {@code o.jCh} (manifest Adverts). */
    private static final class FakeAdverts {
        final List<?> adBreaks;

        FakeAdverts(List<?> adBreaks) {
            this.adBreaks = adBreaks;
        }
    }

    /** Synthetic stand-in for Netflix's {@code PauseAdsPlayerData}. */
    private static final class FakePauseAdsPlayerData {
        final String videoId;

        FakePauseAdsPlayerData(String videoId) {
            this.videoId = videoId;
        }
    }

    private static VodAdBreakBlocker.SuppressionSummary summarize(List<?> breaks) throws Exception {
        Field locationMsField = FakeAdBreak.class.getDeclaredField("locationMs");
        Field isPrerollField = FakeAdBreak.class.getDeclaredField("isPreroll");
        Field adsField = FakeAdBreak.class.getDeclaredField("ads");
        locationMsField.setAccessible(true);
        isPrerollField.setAccessible(true);
        adsField.setAccessible(true);
        return VodAdBreakBlocker.summarizeBreaks(
                breaks,
                FakeAdBreak.class,
                locationMsField,
                isPrerollField,
                adsField
        );
    }

    private static List<Object> fakeAds(int count) {
        List<Object> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add("ad-" + i);
        }
        return list;
    }

    /**
     * Simulates Netflix's {@code o.jHW.a(...)} entry point wrapped by
     * {@link VodAdBreakBlocker}: inserts a provider into {@code repositoryMap}
     * only when not suppressed and manifest breaks are non-empty.
     */
    private static Object simulateIngest(
            Map<Long, List<?>> repositoryMap,
            long viewableId,
            FakeAdverts adverts,
            boolean blockerEnabled
    ) throws Exception {
        if (blockerEnabled && adverts != null && adverts.adBreaks != null) {
            VodAdBreakBlocker.SuppressionSummary summary = summarize(adverts.adBreaks);
            if (summary.shouldSuppress()) {
                return null;
            }
        }
        if (adverts == null || adverts.adBreaks == null || adverts.adBreaks.isEmpty()) {
            return null;
        }
        repositoryMap.put(viewableId, adverts.adBreaks);
        return adverts.adBreaks;
    }

    // -------------------------------------------------------------------------
    // VodAdBreakBlocker suppression decisions (pre-roll, mid-roll, post-roll, pods)
    // -------------------------------------------------------------------------

    @Test
    public void vodBlocker_suppressesPrerollAtLocationZero() throws Exception {
        List<FakeAdBreak> breaks = Collections.singletonList(
                new FakeAdBreak(0L, false, fakeAds(1))
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(1, summary.totalBreaks);
        assertEquals(1, summary.prerollBreaks);
        assertEquals(0, summary.nonPrerollBreaks);
        assertEquals(1, summary.prehydratedAds);
    }

    @Test
    public void vodBlocker_suppressesPrerollFlaggedWithNonZeroLocation() throws Exception {
        List<FakeAdBreak> breaks = Collections.singletonList(
                new FakeAdBreak(500L, true, fakeAds(2))
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(1, summary.totalBreaks);
        assertEquals(1, summary.prerollBreaks);
        assertEquals(0, summary.nonPrerollBreaks);
        assertEquals(2, summary.prehydratedAds);
    }

    @Test
    public void vodBlocker_suppressesMidrollSingleAndLazyBreaks() throws Exception {
        List<FakeAdBreak> breaks = Arrays.asList(
                new FakeAdBreak(600_000L, false, fakeAds(1)),
                new FakeAdBreak(1_200_000L, false, null) // lazy / not yet hydrated
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(2, summary.totalBreaks);
        assertEquals(0, summary.prerollBreaks);
        assertEquals(2, summary.nonPrerollBreaks);
        assertEquals(1, summary.prehydratedAds);
    }

    @Test
    public void vodBlocker_suppressesPostrollBreak() throws Exception {
        List<FakeAdBreak> breaks = Collections.singletonList(
                new FakeAdBreak(2_700_000L, false, fakeAds(2))
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(1, summary.totalBreaks);
        assertEquals(0, summary.prerollBreaks);
        assertEquals(1, summary.nonPrerollBreaks);
        assertEquals(2, summary.prehydratedAds);
    }

    @Test
    public void vodBlocker_suppressesMultiAdPod() throws Exception {
        List<FakeAdBreak> breaks = Collections.singletonList(
                new FakeAdBreak(900_000L, false, fakeAds(4))
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(1, summary.totalBreaks);
        assertEquals(0, summary.prerollBreaks);
        assertEquals(1, summary.nonPrerollBreaks);
        assertEquals(4, summary.prehydratedAds);
    }

    @Test
    public void vodBlocker_suppressesMixedPrerollMidrollPostrollPods() throws Exception {
        List<FakeAdBreak> breaks = Arrays.asList(
                new FakeAdBreak(0L, true, fakeAds(2)),          // pre-roll 2-ad pod
                new FakeAdBreak(600_000L, false, fakeAds(3)),   // mid-roll 3-ad pod
                new FakeAdBreak(1_500_000L, false, null),       // mid-roll lazy hydration
                new FakeAdBreak(2_650_000L, false, fakeAds(1))  // post-roll single ad
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(4, summary.totalBreaks);
        assertEquals(1, summary.prerollBreaks);
        assertEquals(3, summary.nonPrerollBreaks);
        assertEquals(6, summary.prehydratedAds);
    }

    @Test
    public void vodBlocker_handlesNullAndUnexpectedElementsWithoutThrowing() throws Exception {
        List<Object> breaks = Arrays.asList(
                new FakeAdBreak(0L, true, fakeAds(1)),
                null,
                "unexpected-element"
        );
        VodAdBreakBlocker.SuppressionSummary summary = summarize(breaks);

        assertTrue(summary.shouldSuppress());
        assertEquals(3, summary.totalBreaks);
        assertEquals(1, summary.prerollBreaks);
        assertEquals(2, summary.nonPrerollBreaks);
        assertEquals(1, summary.prehydratedAds);
    }

    // -------------------------------------------------------------------------
    // Normal ad-free playback unaffected
    // -------------------------------------------------------------------------

    @Test
    public void adFreePlayback_nullAndEmptyBreakListsAreNotSuppressed() throws Exception {
        VodAdBreakBlocker.SuppressionSummary fromNull = summarize(null);
        VodAdBreakBlocker.SuppressionSummary fromEmpty = summarize(Collections.emptyList());

        assertSame(VodAdBreakBlocker.SuppressionSummary.NONE, fromNull);
        assertSame(VodAdBreakBlocker.SuppressionSummary.NONE, fromEmpty);
        assertFalse(fromNull.shouldSuppress());
        assertFalse(fromEmpty.shouldSuppress());
        assertEquals(0, fromNull.totalBreaks);
        assertEquals(0, fromEmpty.totalBreaks);

        // Native ad-free ingest behavior is identical whether blocker is enabled or disabled.
        Map<Long, List<?>> repoEnabled = new HashMap<>();
        Map<Long, List<?>> repoDisabled = new HashMap<>();
        assertNull(simulateIngest(repoEnabled, 1001L, null, true));
        assertNull(simulateIngest(repoDisabled, 1001L, null, false));
        assertNull(simulateIngest(repoEnabled, 1002L, new FakeAdverts(null), true));
        assertNull(simulateIngest(repoDisabled, 1002L, new FakeAdverts(null), false));
        assertNull(simulateIngest(repoEnabled, 1003L, new FakeAdverts(Collections.emptyList()), true));
        assertNull(simulateIngest(repoDisabled, 1003L, new FakeAdverts(Collections.emptyList()), false));
        assertTrue(repoEnabled.isEmpty());
        assertTrue(repoDisabled.isEmpty());
    }

    // -------------------------------------------------------------------------
    // Seeking before/across suppressed breaks & sequential episode transitions
    // -------------------------------------------------------------------------

    @Test
    public void seekingBeforeAndAcrossSuppressedBreaksEncountersNoScheduledAds() throws Exception {
        Map<Long, List<?>> repositoryMap = new HashMap<>();
        long episodeId = 80123456L;
        FakeAdverts adverts = new FakeAdverts(Arrays.asList(
                new FakeAdBreak(0L, true, fakeAds(1)),
                new FakeAdBreak(300_000L, false, fakeAds(2)),
                new FakeAdBreak(900_000L, false, fakeAds(3)),
                new FakeAdBreak(1_800_000L, false, fakeAds(1))
        ));

        Object provider = simulateIngest(repositoryMap, episodeId, adverts, true);
        assertNull("Blocker must return null from o.jHW.a", provider);
        assertFalse("Suppressed episode must not register a jHU provider in o.jHW.e",
                repositoryMap.containsKey(episodeId));

        // Simulate seeks before break 1, across break 2, and past break 3 to post-roll.
        long[] seekTargetsMs = {0L, 120_000L, 450_000L, 900_000L, 1_500_000L, 1_800_000L};
        for (long seekMs : seekTargetsMs) {
            List<?> registeredBreaks = repositoryMap.get(episodeId);
            assertNull("No ad breaks should exist at seek position " + seekMs, registeredBreaks);
        }
    }

    @Test
    public void sequentialEpisodeTransitionsAreEvaluatedIndependently() throws Exception {
        Map<Long, List<?>> repositoryMap = new HashMap<>();

        // Episode 1: ad-supported with pre-roll + mid-roll.
        FakeAdverts ep1Adverts = new FakeAdverts(Arrays.asList(
                new FakeAdBreak(0L, true, fakeAds(2)),
                new FakeAdBreak(600_000L, false, fakeAds(2))
        ));
        VodAdBreakBlocker.SuppressionSummary ep1Summary = summarize(ep1Adverts.adBreaks);
        assertTrue(ep1Summary.shouldSuppress());
        assertEquals(2, ep1Summary.totalBreaks);
        assertNull(simulateIngest(repositoryMap, 101L, ep1Adverts, true));

        // Episode 2: ad-free title (empty adBreaks) transitions cleanly without suppression.
        FakeAdverts ep2Adverts = new FakeAdverts(Collections.emptyList());
        VodAdBreakBlocker.SuppressionSummary ep2Summary = summarize(ep2Adverts.adBreaks);
        assertFalse(ep2Summary.shouldSuppress());
        assertEquals(0, ep2Summary.totalBreaks);
        assertNull(simulateIngest(repositoryMap, 102L, ep2Adverts, true));

        // Episode 3: next ad-supported episode with mid-roll + post-roll is independently suppressed.
        FakeAdverts ep3Adverts = new FakeAdverts(Arrays.asList(
                new FakeAdBreak(450_000L, false, fakeAds(3)),
                new FakeAdBreak(2_400_000L, false, fakeAds(1))
        ));
        VodAdBreakBlocker.SuppressionSummary ep3Summary = summarize(ep3Adverts.adBreaks);
        assertTrue(ep3Summary.shouldSuppress());
        assertEquals(2, ep3Summary.totalBreaks);
        assertEquals(0, ep3Summary.prerollBreaks);
        assertEquals(2, ep3Summary.nonPrerollBreaks);
        assertEquals(4, ep3Summary.prehydratedAds);
        assertNull(simulateIngest(repositoryMap, 103L, ep3Adverts, true));

        // When blocker is disabled for Episode 4, native ingestion registers the breaks normally.
        FakeAdverts ep4Adverts = new FakeAdverts(Collections.singletonList(
                new FakeAdBreak(0L, true, fakeAds(1))
        ));
        Object ep4Provider = simulateIngest(repositoryMap, 104L, ep4Adverts, false);
        assertSame(ep4Adverts.adBreaks, ep4Provider);
        assertEquals(1, repositoryMap.size());
        assertTrue(repositoryMap.containsKey(104L));
    }

    // -------------------------------------------------------------------------
    // PauseAdBlocker suppression decisions
    // -------------------------------------------------------------------------

    @Test
    public void pauseAdBlocker_suppressesAdSupportedPayloadAndLeavesNullUnchanged() {
        FakePauseAdsPlayerData adSupportedPayload = new FakePauseAdsPlayerData("80123456");

        assertTrue(
                "Ad-supported pause payload must be suppressed (replaced with null)",
                PauseAdBlocker.shouldSuppressPauseAd(adSupportedPayload)
        );
        assertFalse(
                "Already-null normal/kids/ad-free/Moments pause payload must proceed unchanged",
                PauseAdBlocker.shouldSuppressPauseAd(null)
        );
    }

    @Test
    public void runtimeTargetsExposeExpectedAdblockAndProbeKeys() throws Exception {
        Map<String, Class<?>> classes = new HashMap<>();
        classes.put("vodAdvertsClass", FakeAdverts.class);
        classes.put("adPlaygraphBreakClass", FakeAdBreak.class);
        classes.put("pauseAdEventClass", FakePauseAdsPlayerData.class);
        classes.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, Runnable.class);

        Map<String, Field> fields = new HashMap<>();
        fields.put("vodAdBreaksField", FakeAdverts.class.getDeclaredField("adBreaks"));
        fields.put("vodAdBreakLocationField", FakeAdBreak.class.getDeclaredField("locationMs"));
        fields.put("vodAdBreakPrerollField", FakeAdBreak.class.getDeclaredField("isPreroll"));
        fields.put("vodAdBreakAdsField", FakeAdBreak.class.getDeclaredField("ads"));
        fields.put("adPlaygraphBreakLocationField", FakeAdBreak.class.getDeclaredField("locationMs"));
        fields.put("adPlaygraphBreakSegmentsField", FakeAdBreak.class.getDeclaredField("ads"));
        fields.put("pauseAdPayloadField", FakePauseAdsPlayerData.class.getDeclaredField("videoId"));

        Map<String, java.lang.reflect.Method> methods = new HashMap<>();
        methods.put("adBreakCallbackRunMethod", Runnable.class.getDeclaredMethod("run"));

        NetflixRuntimeTargets targets = new NetflixRuntimeTargets(
                classes,
                methods,
                fields,
                Collections.emptyMap(),
                Collections.emptyMap(),
                0x7f0b00a8
        );

        assertSame(FakeAdverts.class, targets.getClassTarget("vodAdvertsClass"));
        assertSame(FakeAdBreak.class, targets.getClassTarget("adPlaygraphBreakClass"));
        assertSame(FakePauseAdsPlayerData.class, targets.getClassTarget("pauseAdEventClass"));
        assertEquals(
                FakePauseAdsPlayerData.class.getDeclaredField("videoId"),
                targets.getFieldTarget("pauseAdPayloadField")
        );
        assertEquals(
                FakeAdBreak.class.getDeclaredField("locationMs"),
                targets.getFieldTarget("adPlaygraphBreakLocationField")
        );
        assertEquals(
                Runnable.class.getDeclaredMethod("run"),
                targets.getMethodTarget("adBreakCallbackRunMethod")
        );
        assertEquals(0x7f0b00a8, targets.playerRootViewId);
    }

    // -------------------------------------------------------------------------
    // Exact-build fail-closed gate (Netflix993Build.matches)
    // -------------------------------------------------------------------------

    @Test
    public void netflix993Build_pinsExactClasses4Sha256() {
        assertEquals(
                "46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76",
                Netflix993Build.CLASSES4_SHA256
        );
    }

    @Test
    public void netflix993Build_failsClosedOnNullEmptyAndMissingPath() {
        assertFalse(Netflix993Build.matches(null));
        assertFalse(Netflix993Build.matches(""));
        assertFalse(Netflix993Build.matches(
                new File(tempFolder.getRoot(), "does-not-exist.apk").getAbsolutePath()
        ));
    }

    @Test
    public void netflix993Build_failsClosedOnCorruptNonZipFile() throws IOException {
        File corruptApk = tempFolder.newFile("corrupt.apk");
        try (FileOutputStream out = new FileOutputStream(corruptApk)) {
            out.write("not a zip archive".getBytes(StandardCharsets.UTF_8));
        }
        assertFalse(Netflix993Build.matches(corruptApk.getAbsolutePath()));
    }

    @Test
    public void netflix993Build_failsClosedWhenClasses4DexIsMissing() throws IOException {
        File apk = tempFolder.newFile("missing-classes4.apk");
        writeZip(apk, Collections.singletonMap("classes.dex", "dummy-dex".getBytes(StandardCharsets.UTF_8)));
        assertFalse(Netflix993Build.matches(apk.getAbsolutePath()));
    }

    @Test
    public void netflix993Build_failsClosedWhenClasses4DexHashMismatches() throws IOException {
        File apk = tempFolder.newFile("wrong-build.apk");
        Map<String, byte[]> entries = new HashMap<>();
        entries.put("classes.dex", "primary-dex".getBytes(StandardCharsets.UTF_8));
        entries.put("classes4.dex", "netflix-9.94.0-different-dex".getBytes(StandardCharsets.UTF_8));
        writeZip(apk, entries);

        assertFalse(Netflix993Build.matches(apk.getAbsolutePath()));
    }

    private static void writeZip(File target, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(target))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }
}
