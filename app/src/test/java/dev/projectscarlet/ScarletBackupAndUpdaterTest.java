package dev.projectscarlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import dev.projectscarlet.theme.CustomThemeStore;
import dev.projectscarlet.theme.ScarletTheme;
import dev.projectscarlet.theme.ScarletThemeCss;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Pure-JVM tests for settings/theme backup compatibility after removing imported mappings. */
public final class ScarletBackupAndUpdaterTest {

    @Test
    public void backupRoundTripPreservesSettingsAndSavedThemesWithoutMappingPayload() {
        String mochaCss = ScarletThemeCss.format(
                ScarletTheme.findPresetById("catppuccin-mocha").theme);
        List<CustomThemeStore.SavedTheme> savedThemes = Arrays.asList(
                new CustomThemeStore.SavedTheme(
                        "theme-1", "My Mocha", "catppuccin-mocha", mochaCss, 1730000000000L),
                new CustomThemeStore.SavedTheme(
                        "theme-2", "Quote \"Test\" \\ Path", "amethyst", mochaCss, 1730000005000L)
        );

        ScarletBackup.Snapshot original = new ScarletBackup.Snapshot(
                ScarletBackup.CURRENT_SCHEMA_VERSION,
                true, true, true, mochaCss,
                true, false, true, false, true, false,
                true, true, true, ScarletConfig.POST_PLAY_AUTO_NEXT,
                true, true, true, true, true, true, true, true, 1.35f, 32, true,
                true, ScarletConfig.LAUNCH_TAB_MY_NETFLIX,
                "",
                savedThemes
        );

        String json = original.toJson();
        assertFalse("New backups must not export legacy mapping data",
                json.contains("\"customMappingJson\": \"{"));

        ScarletBackup.ParseResult parsed = ScarletBackup.parseJson(json);
        assertTrue("Expected valid backup round-trip: " + parsed.error, parsed.isValid());
        assertNotNull(parsed.snapshot);

        ScarletBackup.Snapshot restored = parsed.snapshot;
        assertTrue(restored.blockVideoAds);
        assertTrue(restored.blockPauseAds);
        assertTrue(restored.enableCustomTheme);
        assertEquals(mochaCss, restored.customThemeCss);
        assertTrue(restored.hideGames);
        assertFalse(restored.hideClips);
        assertTrue(restored.hideBillboard);
        assertTrue(restored.autoSkipIntro);
        assertTrue(restored.autoSkipRecap);
        assertTrue(restored.autoContinueWatching);
        assertEquals(ScarletConfig.POST_PLAY_AUTO_NEXT, restored.postPlayMode);
        assertTrue(restored.rememberPlayerBrightness);
        assertTrue(restored.hideContentAdvisory);
        assertTrue(restored.hidePlayerThumbs);
        assertTrue(restored.forceHighestBitrate);
        assertTrue(restored.playerQualityPicker);
        assertTrue(restored.statsForNerds);
        assertTrue(restored.disableForcedSubtitles);
        assertTrue(restored.subtitleOverrideEnabled);
        assertEquals(1.35f, restored.subtitleScale, 0.001f);
        assertEquals(32, restored.subtitleBottomOffsetDp);
        assertTrue(restored.subtitleHighContrast);
        assertTrue(restored.disableAutoplayPreviews);
        assertEquals(ScarletConfig.LAUNCH_TAB_MY_NETFLIX, restored.defaultLaunchTab);
        assertEquals(2, restored.savedThemes.size());
        assertEquals("Quote \"Test\" \\ Path", restored.savedThemes.get(1).name);
        assertEquals("", restored.customMappingJson);
    }

    @Test
    public void backupParserIgnoresLegacyMappingPayloadButRejectsMalformedBackup() {
        assertFalse(ScarletBackup.parseJson("").isValid());
        assertFalse(ScarletBackup.parseJson("{broken").isValid());
        assertFalse(ScarletBackup.parseJson("{\"schemaVersion\": 99, \"settings\": {}}").isValid());
        assertFalse(ScarletBackup.parseJson("{\"schemaVersion\": 1}").isValid());

        String legacyBackup = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"settings\": {},\n"
                + "  \"savedThemes\": [],\n"
                + "  \"customMappingJson\": \"{\\\"schemaVersion\\\": 999}\"\n"
                + "}";
        ScarletBackup.ParseResult parsed = ScarletBackup.parseJson(legacyBackup);
        assertTrue("Legacy mapping field must be ignored: " + parsed.error, parsed.isValid());
        assertEquals("", parsed.snapshot.customMappingJson);
        assertFalse(parsed.snapshot.hidePlayerThumbs);
        assertFalse(parsed.snapshot.forceHighestBitrate);
        assertFalse(parsed.snapshot.playerQualityPicker);
        assertFalse(parsed.snapshot.statsForNerds);
        assertFalse(parsed.snapshot.disableForcedSubtitles);
    }
}
