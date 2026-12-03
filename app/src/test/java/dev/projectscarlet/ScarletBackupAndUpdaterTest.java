package dev.projectscarlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.projectscarlet.hooks.NetflixBuildRegistry;
import dev.projectscarlet.hooks.NetflixMappingProfile;
import dev.projectscarlet.theme.CustomThemeStore;
import dev.projectscarlet.theme.ScarletTheme;
import dev.projectscarlet.theme.ScarletThemeCss;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM JUnit 4 unit tests for {@link ScarletBackup} and {@link MappingUpdateChecker}.
 */
public final class ScarletBackupAndUpdaterTest {

    @Test
    public void backupRoundTripPreservesAllSettingsSavedThemesAndCustomMapping() {
        String mochaCss = ScarletThemeCss.format(
                ScarletTheme.findPresetById("catppuccin-mocha").theme);
        String builtInMappingJson = NetflixBuildRegistry.getDefaultBuiltInProfile().toJson();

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
                true, true, true, 1.35f, 32, true,
                true, ScarletConfig.LAUNCH_TAB_MY_NETFLIX,
                builtInMappingJson,
                savedThemes
        );

        String json = original.toJson();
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
        assertTrue(restored.subtitleOverrideEnabled);
        assertEquals(1.35f, restored.subtitleScale, 0.001f);
        assertEquals(32, restored.subtitleBottomOffsetDp);
        assertTrue(restored.subtitleHighContrast);
        assertTrue(restored.disableAutoplayPreviews);
        assertEquals(ScarletConfig.LAUNCH_TAB_MY_NETFLIX, restored.defaultLaunchTab);
        assertEquals(2, restored.savedThemes.size());
        assertEquals("Quote \"Test\" \\ Path", restored.savedThemes.get(1).name);
        assertEquals(builtInMappingJson, restored.customMappingJson);
    }

    @Test
    public void backupParserRejectsMalformedSchemaAndInvalidCustomMapping() {
        assertFalse(ScarletBackup.parseJson("").isValid());
        assertFalse(ScarletBackup.parseJson("{broken").isValid());
        assertFalse(ScarletBackup.parseJson("{\"schemaVersion\": 99, \"settings\": {}}").isValid());
        assertFalse(ScarletBackup.parseJson("{\"schemaVersion\": 1}").isValid());

        String badMappingBackup = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"settings\": {},\n"
                + "  \"savedThemes\": [],\n"
                + "  \"customMappingJson\": \"{\\\"schemaVersion\\\": 999}\"\n"
                + "}";
        ScarletBackup.ParseResult badMapping = ScarletBackup.parseJson(badMappingBackup);
        assertFalse(badMapping.isValid());
        assertNotNull(badMapping.error);
        assertTrue(badMapping.error.contains("customMappingJson"));
    }

    @Test
    public void mappingUpdateCheckerParsesIndexAndFiltersAlreadyBuiltInProfiles() {
        String futureSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String builtInSha = NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256;
        String indexJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"profiles\": [\n"
                + "    {\n"
                + "      \"file\": \"netflix-9.95.0-75000.json\",\n"
                + "      \"versionName\": \"9.95.0\",\n"
                + "      \"versionCode\": 75000,\n"
                + "      \"classes4Sha256\": \"" + futureSha + "\",\n"
                + "      \"symbolCount\": 86,\n"
                + "      \"colorCount\": 162\n"
                + "    },\n"
                + "    {\n"
                + "      \"file\": \"../evil.json\",\n"
                + "      \"versionName\": \"9.99.0\",\n"
                + "      \"versionCode\": 99999,\n"
                + "      \"classes4Sha256\": \"" + futureSha + "\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"file\": \"netflix-9.93.0-74889.json\",\n"
                + "      \"versionName\": \"9.93.0\",\n"
                + "      \"versionCode\": 74889,\n"
                + "      \"classes4Sha256\": \"" + builtInSha + "\",\n"
                + "      \"symbolCount\": 87,\n"
                + "      \"colorCount\": 164\n"
                + "    }\n"
                + "  ]\n"
                + "}\n";

        List<MappingUpdateChecker.RemoteProfileEntry> entries =
                MappingUpdateChecker.parseIndexJson(indexJson);
        // Path traversal entry must be rejected
        assertEquals(2, entries.size());
        assertEquals("netflix-9.95.0-75000.json", entries.get(0).file);

        List<NetflixMappingProfile> builtIns = NetflixBuildRegistry.getBuiltInProfiles();

        // Installed build matches new remote 9.95.0 not in built-ins -> downloadable!
        MappingUpdateChecker.RemoteProfileEntry match = MappingUpdateChecker.findDownloadableMatch(
                entries, futureSha, builtIns, "");
        assertNotNull(match);
        assertEquals("9.95.0", match.versionName);

        // Installed build is already built-in (9.93.0) -> null (up to date)
        assertNull(MappingUpdateChecker.findDownloadableMatch(
                entries, builtInSha, builtIns, ""));

        // Installed build has no match in remote index -> null
        assertNull(MappingUpdateChecker.findDownloadableMatch(
                entries,
                "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
                builtIns,
                ""
        ));

        assertTrue(MappingUpdateChecker.isSafeMappingFilename("netflix-9.95.0-75000.json"));
        assertFalse(MappingUpdateChecker.isSafeMappingFilename("../secret.json"));
        assertFalse(MappingUpdateChecker.isSafeMappingFilename("dir/file.json"));
        assertFalse(MappingUpdateChecker.isSafeMappingFilename("script.sh"));

        assertEquals(
                "https://raw.githubusercontent.com/lisaexists/project-scarlet/main/mappings/index.json",
                ScarletConfig.MAPPINGS_INDEX_URL
        );
        assertEquals(
                "https://raw.githubusercontent.com/lisaexists/project-scarlet/main/mappings/",
                ScarletConfig.MAPPINGS_RAW_BASE_URL
        );
    }
}
