package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.projectscarlet.theme.ScarletTheme;

/**
 * Pure-JVM JUnit 4 unit tests for {@link NetflixMappingProfile},
 * {@link NetflixBuildRegistry}, and build-profile-driven {@link ScarletTheme}
 * color resource resolution.
 *
 * <p>Intentionally avoids reflection on classes containing {@code libxposed} hook
 * lambdas so tests run cleanly with {@code libxposed} excluded from the runtime classpath.
 */
public final class NetflixMappingProfileTest {

    private static final String FUTURE_SHA256 =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String UNKNOWN_SHA256 =
            "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    // -------------------------------------------------------------------------
    // JSON parse & serialization round-trip
    // -------------------------------------------------------------------------

    @Test
    public void builtIn993Profile_roundTripsThroughToJsonAndParseJson() {
        NetflixBuildRegistry.Resolution res993 = NetflixBuildRegistry.resolveForHash(
                NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256,
                null
        );
        assertEquals(NetflixBuildRegistry.Status.MATCHED_BUILTIN, res993.status);
        NetflixMappingProfile builtIn = res993.profile;
        assertNotNull(builtIn);
        assertTrue(builtIn.builtIn);
        assertEquals(NetflixMappingProfile.CURRENT_SCHEMA_VERSION, builtIn.schemaVersion);
        assertEquals(NetflixBuildRegistry.NETFLIX_993_VERSION_NAME, builtIn.versionName);
        assertEquals(NetflixBuildRegistry.NETFLIX_993_VERSION_CODE, builtIn.versionCode);
        assertEquals(NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256, builtIn.classes4Sha256);
        assertEquals(NetflixBuildRegistry.NETFLIX_993_PLAYER_ROOT_VIEW_ID, builtIn.playerRootViewId);
        assertEquals(62, NetflixMappingProfile.REQUIRED_SYMBOL_KEYS.size());
        assertEquals(25, NetflixMappingProfile.OPTIONAL_DECLUTTER_SYMBOL_KEYS.size());
        assertEquals(87, builtIn.symbolCount());
        assertEquals(
                NetflixMappingProfile.REQUIRED_SYMBOL_KEYS.size()
                        + NetflixMappingProfile.OPTIONAL_DECLUTTER_SYMBOL_KEYS.size(),
                builtIn.symbolCount()
        );
        assertTrue("Built-in 9.93.0 profile must populate all 25 declutter symbols",
                builtIn.hasDeclutterSymbols());
        assertEquals(164, builtIn.colorCount());

        NetflixMappingProfile latest = NetflixBuildRegistry.getDefaultBuiltInProfile();
        assertNotNull(latest);
        assertTrue(latest.builtIn);
        assertTrue(
                "Latest profile should have 86..102 symbols (core + declutter + optional QoL/state symbols), got "
                        + latest.symbolCount(),
                latest.symbolCount() >= 86 && latest.symbolCount() <= 102
        );
        assertTrue(latest.hasDeclutterSymbols());
        assertTrue(NetflixBuildRegistry.getBuiltInProfiles().size() >= 2);

        String serialized = builtIn.toJson();
        NetflixMappingProfile.ParseResult parsed = NetflixMappingProfile.parseJson(serialized);
        assertTrue("Expected built-in profile JSON to parse cleanly: " + parsed.error, parsed.isValid());
        assertNull(parsed.error);
        assertNotNull(parsed.profile);
        assertFalse("Parsed JSON profiles should be marked non-built-in", parsed.profile.builtIn);
        assertTrue(parsed.profile.hasDeclutterSymbols());
        assertEquals(builtIn, parsed.profile);
        assertEquals(builtIn.hashCode(), parsed.profile.hashCode());
        assertEquals(serialized, parsed.profile.toJson());
    }

    @Test
    public void parseJson_acceptsLegacy62SymbolSchemaV1ProfileWithoutDeclutterSymbols() {
        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        Map<String, String> coreSymbolsOnly = new LinkedHashMap<>();
        for (String requiredKey : NetflixMappingProfile.REQUIRED_SYMBOL_KEYS) {
            coreSymbolsOnly.put(requiredKey, builtIn.symbol(requiredKey));
        }
        assertEquals(62, coreSymbolsOnly.size());

        NetflixMappingProfile legacyProfile = new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.93.0-legacy",
                74889L,
                FUTURE_SHA256,
                coreSymbolsOnly,
                0x7f0b00a8,
                builtIn.colorRoles,
                false
        );
        assertFalse(legacyProfile.hasDeclutterSymbols());

        NetflixMappingProfile.ParseResult parsed = NetflixMappingProfile.parseJson(legacyProfile.toJson());
        assertTrue("Legacy 62-symbol Schema v1 JSON must parse cleanly: " + parsed.error, parsed.isValid());
        assertNotNull(parsed.profile);
        assertEquals(62, parsed.profile.symbolCount());
        assertFalse(parsed.profile.hasDeclutterSymbols());

        NetflixBuildRegistry.Resolution resolution = NetflixBuildRegistry.resolveForHash(
                FUTURE_SHA256, legacyProfile.toJson());
        assertEquals(NetflixBuildRegistry.Status.MATCHED_CUSTOM, resolution.status);
        assertNotNull(resolution.profile);
        assertFalse(resolution.profile.hasDeclutterSymbols());
    }

    @Test
    public void parseJson_handlesOptionalComposeSnapshotStateSetMethodCleanly() {
        assertFalse(
                "composeSnapshotStateSetMethod must stay optional for backward compatibility",
                NetflixMappingProfile.REQUIRED_SYMBOL_KEYS.contains(
                        NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD)
        );
        assertEquals(
                "composeSnapshotStateSetMethod",
                NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD
        );

        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        Map<String, String> withSplitSetter = new LinkedHashMap<>(builtIn.symbols);
        withSplitSetter.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "a");
        withSplitSetter.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD, "e");

        NetflixMappingProfile splitProfile = new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.95.0-split-state",
                74917L,
                FUTURE_SHA256,
                withSplitSetter,
                builtIn.playerRootViewId,
                builtIn.colorRoles,
                false
        );

        String serialized = splitProfile.toJson();
        assertTrue(serialized.contains("\"composeSnapshotStateSetMethod\": \"e\""));

        NetflixMappingProfile.ParseResult parsed = NetflixMappingProfile.parseJson(serialized);
        assertTrue("Profile with composeSnapshotStateSetMethod must parse cleanly: " + parsed.error,
                parsed.isValid());
        assertNotNull(parsed.profile);
        assertEquals("a", parsed.profile.symbol(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD));
        assertEquals("e", parsed.profile.symbol(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD));
        assertEquals(splitProfile, parsed.profile);
        assertEquals(serialized, parsed.profile.toJson());

        // Older profiles omitting composeSnapshotStateSetMethod must still parse cleanly.
        Map<String, String> withoutSplitSetter = new LinkedHashMap<>(withSplitSetter);
        withoutSplitSetter.remove(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD);
        NetflixMappingProfile legacyProfile = new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.93.0-legacy-state",
                74889L,
                FUTURE_SHA256,
                withoutSplitSetter,
                builtIn.playerRootViewId,
                builtIn.colorRoles,
                false
        );
        NetflixMappingProfile.ParseResult parsedLegacy =
                NetflixMappingProfile.parseJson(legacyProfile.toJson());
        assertTrue("Profile omitting composeSnapshotStateSetMethod must parse cleanly: "
                + parsedLegacy.error, parsedLegacy.isValid());
        assertNotNull(parsedLegacy.profile);
        assertNull(parsedLegacy.profile.symbol(
                NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD));
    }

    @Test
    public void resolveSnapshotStateSetter_handlesSplitLegacyStructuralAndAmbiguousClasses()
            throws Exception {
        // 1. Explicit split getter/setter (Netflix 9.95.0 o.aBD: Object a() / void e(Object))
        Method themeExplicit = NetflixThemeEngine.resolveSnapshotStateSetter(
                SyntheticSplitSnapshotState.class, "e", "a");
        Method declutterExplicit = NetflixUiDeclutter.resolveSnapshotStateSetter(
                SyntheticSplitSnapshotState.class, "e", "a");
        assertEquals("e", themeExplicit.getName());
        assertEquals("e", declutterExplicit.getName());

        // 2. Legacy same-name getter/setter (Object a() / void a(Object)) when setMethodName is absent
        Method themeLegacy = NetflixThemeEngine.resolveSnapshotStateSetter(
                SyntheticLegacySnapshotState.class, null, "a");
        Method declutterLegacy = NetflixUiDeclutter.resolveSnapshotStateSetter(
                SyntheticLegacySnapshotState.class, "", "a");
        assertEquals("a", themeLegacy.getName());
        assertEquals("a", declutterLegacy.getName());

        // 3. Structural fallback on split class when setMethodName is absent
        Method themeFallback = NetflixThemeEngine.resolveSnapshotStateSetter(
                SyntheticSplitSnapshotState.class, null, "a");
        Method declutterFallback = NetflixUiDeclutter.resolveSnapshotStateSetter(
                SyntheticSplitSnapshotState.class, null, "a");
        assertEquals("e", themeFallback.getName());
        assertEquals("e", declutterFallback.getName());

        // 4. Ambiguous structural fallback fails closed with NoSuchMethodException
        try {
            NetflixThemeEngine.resolveSnapshotStateSetter(
                    SyntheticAmbiguousSnapshotState.class, null, "a");
            fail("Expected NoSuchMethodException for ambiguous SnapshotState setter");
        } catch (NoSuchMethodException expected) {
            assertTrue(expected.getMessage().contains("Ambiguous"));
        }
        try {
            NetflixUiDeclutter.resolveSnapshotStateSetter(
                    SyntheticAmbiguousSnapshotState.class, null, "a");
            fail("Expected NoSuchMethodException for ambiguous SnapshotState setter");
        } catch (NoSuchMethodException expected) {
            assertTrue(expected.getMessage().contains("Ambiguous"));
        }

        // 5. Inherited superclass setter resolves cleanly via structural fallback
        Method inheritedSetter = NetflixThemeEngine.resolveSnapshotStateSetter(
                SyntheticInheritedSnapshotState.class, null, "a");
        assertEquals("e", inheritedSetter.getName());
    }

    private static class SyntheticSnapshotStateBase {
        private Object value;

        public final Object a() {
            return value;
        }

        public final void e(Object next) {
            this.value = next;
        }
    }

    private static final class SyntheticInheritedSnapshotState extends SyntheticSnapshotStateBase {
    }

    @SuppressWarnings("unused")
    private static final class SyntheticSplitSnapshotState {
        private Object value;

        public final Object a() {
            return value;
        }

        public final void e(Object next) {
            this.value = next;
        }

        public static void staticHelper(Object ignored) {
        }

        private void privateHelper(Object ignored) {
        }

        public void typedHelper(String ignored) {
        }

        @Override
        public boolean equals(Object other) {
            return super.equals(other);
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticLegacySnapshotState {
        private Object value;

        public final Object a() {
            return value;
        }

        public final void a(Object next) {
            this.value = next;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticAmbiguousSnapshotState {
        public final Object a() {
            return null;
        }

        public final void e(Object next) {
        }

        public final void f(Object next) {
        }
    }

    // -------------------------------------------------------------------------
    // Strict Schema v1 validation rejections
    // -------------------------------------------------------------------------

    @Test
    public void parseJson_rejectsEmptyMalformedAndNonObjectInputs() {
        assertInvalid(NetflixMappingProfile.parseJson(null));
        assertInvalid(NetflixMappingProfile.parseJson("   "));
        assertInvalid(NetflixMappingProfile.parseJson("{unterminated"));
        assertInvalid(NetflixMappingProfile.parseJson("[]"));
        assertInvalid(NetflixMappingProfile.parseJson("\"just-a-string\""));
    }

    @Test
    public void parseJson_rejectsWrongSchemaVersion() {
        String validJson = NetflixBuildRegistry.getDefaultBuiltInProfile().toJson();

        NetflixMappingProfile.ParseResult v2 = NetflixMappingProfile.parseJson(
                validJson.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"));
        assertInvalid(v2);
        assertTrue(v2.error.contains("schemaVersion"));

        NetflixMappingProfile.ParseResult v0 = NetflixMappingProfile.parseJson(
                validJson.replace("\"schemaVersion\": 1", "\"schemaVersion\": 0"));
        assertInvalid(v0);

        NetflixMappingProfile.ParseResult strVer = NetflixMappingProfile.parseJson(
                validJson.replace("\"schemaVersion\": 1", "\"schemaVersion\": \"1\""));
        assertInvalid(strVer);
    }

    @Test
    public void parseJson_rejectsBadHexClasses4Sha256() {
        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        String validJson = builtIn.toJson();
        String expectedSha = builtIn.classes4Sha256;

        for (String badSha : new String[]{
                "",
                "short",
                "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz",
                expectedSha.substring(0, 63),
                expectedSha + "0"
        }) {
            NetflixMappingProfile.ParseResult result = NetflixMappingProfile.parseJson(
                    validJson.replace("\"" + expectedSha + "\"", "\"" + badSha + "\""));
            assertInvalid(result);
            assertTrue("Expected classes4Sha256 error for " + badSha + ": " + result.error,
                    result.error.contains("classes4Sha256"));
        }
    }

    @Test
    public void parseJson_rejectsMissingOrEmptyRequiredSymbolKey() {
        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        String validJson = builtIn.toJson();
        String vodClass = builtIn.symbol(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS);
        String pauseEventClass = builtIn.symbol(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS);

        String missingVod = validJson.replace(
                "    \"vodAdBlockerClass\": \"" + vodClass + "\",\n", "");
        NetflixMappingProfile.ParseResult missingResult = NetflixMappingProfile.parseJson(missingVod);
        assertInvalid(missingResult);
        assertTrue(missingResult.error.contains("vodAdBlockerClass"));

        String emptyPause = validJson.replace(
                "\"pauseAdEventClass\": \"" + pauseEventClass + "\"",
                "\"pauseAdEventClass\": \"\"");
        NetflixMappingProfile.ParseResult emptyResult = NetflixMappingProfile.parseJson(emptyPause);
        assertInvalid(emptyResult);
        assertTrue(emptyResult.error.contains("pauseAdEventClass"));
    }

    @Test
    public void parseJson_rejectsInvalidColorRoleAndInvalidColorId() {
        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        String validJson = builtIn.toJson();
        Map.Entry<Integer, String> firstColor = builtIn.colorRoles.entrySet().iterator().next();
        String colorHex = String.format(java.util.Locale.US, "0x%08x", firstColor.getKey());
        String colorRole = firstColor.getValue();

        String badRoleJson = validJson.replace(
                "\"" + colorHex + "\": \"" + colorRole + "\"",
                "\"" + colorHex + "\": \"unsupported_neon_role\"");
        NetflixMappingProfile.ParseResult badRoleResult = NetflixMappingProfile.parseJson(badRoleJson);
        assertInvalid(badRoleResult);
        assertTrue(badRoleResult.error.contains("Unknown color role"));

        String badIdJson = validJson.replace(
                "\"" + colorHex + "\": \"" + colorRole + "\"",
                "\"0x00000000\": \"" + colorRole + "\"");
        NetflixMappingProfile.ParseResult badIdResult = NetflixMappingProfile.parseJson(badIdJson);
        assertInvalid(badIdResult);
        assertTrue(badIdResult.error.contains("Invalid color resource ID"));
    }

    @Test
    public void parseJson_rejectsZeroPlayerRootViewId() {
        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        String validJson = builtIn.toJson();
        String rootHex = String.format(java.util.Locale.US, "\"0x%08x\"", builtIn.playerRootViewId);

        NetflixMappingProfile.ParseResult zeroHex = NetflixMappingProfile.parseJson(
                validJson.replace(rootHex, "\"0x00000000\""));
        assertInvalid(zeroHex);
        assertTrue(zeroHex.error.contains("playerRootViewId"));

        NetflixMappingProfile.ParseResult zeroInt = NetflixMappingProfile.parseJson(
                validJson.replace(rootHex, "0"));
        assertInvalid(zeroInt);
        assertTrue(zeroInt.error.contains("playerRootViewId"));
    }

    // -------------------------------------------------------------------------
    // NetflixBuildRegistry.resolveForHash & resolveForApk (fail-closed)
    // -------------------------------------------------------------------------

    @Test
    public void resolveForHash_matchesBuiltInProfile() {
        NetflixBuildRegistry.Resolution resolution = NetflixBuildRegistry.resolveForHash(
                NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256, null);

        assertEquals(NetflixBuildRegistry.Status.MATCHED_BUILTIN, resolution.status);
        assertTrue(resolution.isMatched());
        assertNotNull(resolution.profile);
        assertTrue(resolution.profile.builtIn);
        assertEquals(NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256, resolution.detectedClasses4Sha256);
        assertNull(resolution.customMappingError);
    }

    @Test
    public void resolveForHash_customOverrideTakesPrecedenceOverBuiltIn() {
        NetflixMappingProfile builtIn = NetflixBuildRegistry.getDefaultBuiltInProfile();
        Map<String, String> customSymbols = new LinkedHashMap<>(builtIn.symbols);
        customSymbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, "o.customOverride");

        NetflixMappingProfile customBuiltInHashProfile = new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.93.0-custom",
                74889L,
                NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256,
                customSymbols,
                0x7f0b1234,
                builtIn.colorRoles,
                false
        );

        NetflixBuildRegistry.Resolution resolution = NetflixBuildRegistry.resolveForHash(
                NetflixBuildRegistry.NETFLIX_993_CLASSES4_SHA256,
                customBuiltInHashProfile.toJson()
        );

        assertEquals(NetflixBuildRegistry.Status.MATCHED_CUSTOM, resolution.status);
        assertTrue(resolution.isMatched());
        assertNotNull(resolution.profile);
        assertFalse(resolution.profile.builtIn);
        assertEquals("o.customOverride",
                resolution.profile.symbol(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS));
        assertEquals(0x7f0b1234, resolution.profile.playerRootViewId);
        assertNull(resolution.customMappingError);
    }

    @Test
    public void resolveForHash_customMappingEnablesSyntheticFutureBuildHash() {
        NetflixMappingProfile futureProfile = buildSyntheticFutureProfile(
                "9.94.0", 75100L, FUTURE_SHA256, "o.zAA", 0x7f0b7777);

        NetflixBuildRegistry.Resolution matched = NetflixBuildRegistry.resolveForHash(
                FUTURE_SHA256, futureProfile.toJson());
        assertEquals(NetflixBuildRegistry.Status.MATCHED_CUSTOM, matched.status);
        assertTrue(matched.isMatched());
        assertNotNull(matched.profile);
        assertEquals("9.94.0", matched.profile.versionName);
        assertEquals("o.zAA", matched.profile.symbol(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS));
        assertEquals(0x7f0b7777, matched.profile.playerRootViewId);
    }

    @Test
    public void resolveForHash_unknownBuildFailsClosed() {
        NetflixBuildRegistry.Resolution noCustom = NetflixBuildRegistry.resolveForHash(
                UNKNOWN_SHA256, null);
        assertEquals(NetflixBuildRegistry.Status.UNSUPPORTED_BUILD, noCustom.status);
        assertFalse(noCustom.isMatched());
        assertNull(noCustom.profile);
        assertEquals(UNKNOWN_SHA256, noCustom.detectedClasses4Sha256);

        // Custom profile targeting a different build still fails closed with an explanation.
        NetflixMappingProfile mismatched = buildSyntheticFutureProfile(
                "9.94.0", 75100L, FUTURE_SHA256, "o.zAA", 0x7f0b7777);
        NetflixBuildRegistry.Resolution withMismatchedCustom = NetflixBuildRegistry.resolveForHash(
                UNKNOWN_SHA256, mismatched.toJson());
        assertEquals(NetflixBuildRegistry.Status.UNSUPPORTED_BUILD, withMismatchedCustom.status);
        assertFalse(withMismatchedCustom.isMatched());
        assertNull(withMismatchedCustom.profile);
        assertNotNull(withMismatchedCustom.customMappingError);
        assertTrue(withMismatchedCustom.customMappingError.contains("9.94.0"));

        // Invalid custom JSON on an unknown hash also fails closed and reports the parse error.
        NetflixBuildRegistry.Resolution withInvalidCustom = NetflixBuildRegistry.resolveForHash(
                UNKNOWN_SHA256, "{invalid-json");
        assertEquals(NetflixBuildRegistry.Status.UNSUPPORTED_BUILD, withInvalidCustom.status);
        assertNull(withInvalidCustom.profile);
        assertNotNull(withInvalidCustom.customMappingError);
    }

    @Test
    public void resolveForApk_syntheticFutureZipMatchesCustomAndFailsClosedWithoutCustom()
            throws Exception {
        byte[] syntheticDex = "dex\n039\0synthetic-future-netflix-9.95.0-classes4".getBytes(
                StandardCharsets.UTF_8);
        String syntheticSha = sha256Hex(syntheticDex);

        File apk = tempFolder.newFile("netflix-9.95.0.apk");
        writeZip(apk, Collections.singletonMap("classes4.dex", syntheticDex));

        assertEquals(syntheticSha, NetflixBuildRegistry.computeClasses4Sha256(apk.getAbsolutePath()));

        // Without custom mapping: fails closed.
        NetflixBuildRegistry.Resolution withoutCustom = NetflixBuildRegistry.resolveForApk(
                apk.getAbsolutePath(), null);
        assertEquals(NetflixBuildRegistry.Status.UNSUPPORTED_BUILD, withoutCustom.status);
        assertNull(withoutCustom.profile);
        assertEquals(syntheticSha, withoutCustom.detectedClasses4Sha256);

        // With matching custom mapping: resolves cleanly as MATCHED_CUSTOM.
        NetflixMappingProfile futureProfile = buildSyntheticFutureProfile(
                "9.95.0", 75200L, syntheticSha, "o.zBB", 0x7f0b8888);
        NetflixBuildRegistry.Resolution withCustom = NetflixBuildRegistry.resolveForApk(
                apk.getAbsolutePath(), futureProfile.toJson());
        assertEquals(NetflixBuildRegistry.Status.MATCHED_CUSTOM, withCustom.status);
        assertTrue(withCustom.isMatched());
        assertNotNull(withCustom.profile);
        assertEquals("9.95.0", withCustom.profile.versionName);
        assertEquals("o.zBB", withCustom.profile.symbol(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS));

        // APK missing classes4.dex fails closed.
        File missingDexApk = tempFolder.newFile("missing-classes4.apk");
        writeZip(missingDexApk, Collections.singletonMap(
                "classes.dex", "only-primary".getBytes(StandardCharsets.UTF_8)));
        NetflixBuildRegistry.Resolution missingDex = NetflixBuildRegistry.resolveForApk(
                missingDexApk.getAbsolutePath(), futureProfile.toJson());
        assertEquals(NetflixBuildRegistry.Status.UNSUPPORTED_BUILD, missingDex.status);
        assertNull(missingDex.profile);
        assertNull(missingDex.detectedClasses4Sha256);
    }

    // -------------------------------------------------------------------------
    // ScarletTheme.resolveResourceColor with remapped synthetic future IDs
    // -------------------------------------------------------------------------

    @Test
    public void scarletTheme_resolveResourceColorUsesCustomRemappedFutureBuildIds() {
        ScarletTheme theme = ScarletTheme.builder()
                .accent(0xFF1E88E5)
                .accentPressed(0xFF1565C0)
                .background(0xFF101418)
                .surface(0xFF1C2228)
                .border(0xFF3A4450)
                .textPrimary(0xFFF0F4F8)
                .surfaceOpacity(0.50f)
                .build();

        int syntheticAccentId = 0x7f06f101;
        int syntheticSurfaceId = 0x7f06f102;
        int syntheticBlackBgId = 0x7f06f103;
        int syntheticBorderId = 0x7f06f104;
        int syntheticTextPrimaryId = 0x7f06f105;

        Map<Integer, String> futureColorRoles = new LinkedHashMap<>();
        futureColorRoles.put(syntheticAccentId, NetflixMappingProfile.ROLE_ACCENT);
        futureColorRoles.put(syntheticSurfaceId, NetflixMappingProfile.ROLE_SURFACE);
        futureColorRoles.put(syntheticBlackBgId, NetflixMappingProfile.ROLE_BACKGROUND_BLACK);
        futureColorRoles.put(syntheticBorderId, NetflixMappingProfile.ROLE_BORDER);
        futureColorRoles.put(syntheticTextPrimaryId, NetflixMappingProfile.ROLE_TEXT_PRIMARY);

        // Built-in 9.93.0 table does not know these remapped non-brand-red IDs -> null.
        assertNull(theme.resolveResourceColor(syntheticSurfaceId, 0xFF222222, true));

        // Custom future-build colorRoles resolves every remapped ID accurately.
        assertEquals(
                Integer.valueOf(0xFF1E88E5),
                theme.resolveResourceColor(syntheticAccentId, 0xFFAAAAAA, true, futureColorRoles)
        );
        assertEquals(
                Integer.valueOf(0x801C2228),
                theme.resolveResourceColor(syntheticSurfaceId, 0xFF222222, true, futureColorRoles)
        );
        assertEquals(
                Integer.valueOf(0xFF3A4450),
                theme.resolveResourceColor(syntheticBorderId, 0xFF444444, true, futureColorRoles)
        );
        assertEquals(
                Integer.valueOf(0xFFF0F4F8),
                theme.resolveResourceColor(syntheticTextPrimaryId, 0xFFFFFFFF, true, futureColorRoles)
        );

        // background_black obeys allowBlackSurface: themed outside player, locked null in player.
        assertEquals(
                Integer.valueOf(0xFF101418),
                theme.resolveResourceColor(syntheticBlackBgId, 0xFF000000, true, futureColorRoles)
        );
        assertNull(
                "Player letterboxing must keep background_black untouched when allowBlackSurface=false",
                theme.resolveResourceColor(syntheticBlackBgId, 0xFF000000, false, futureColorRoles)
        );

        // NetflixRuntimeTargets overload uses resolved resourceColorRoles and playerRootViewId directly.
        Map<String, Class<?>> playerClasses = new LinkedHashMap<>();
        playerClasses.put(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, SyntheticSplitSnapshotState.class);
        NetflixRuntimeTargets runtimeTargets = new NetflixRuntimeTargets(
                playerClasses,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                futureColorRoles,
                0x7f0b00a8
        );
        assertEquals(
                Integer.valueOf(0xFF1E88E5),
                theme.resolveResourceColor(syntheticAccentId, 0xFFAAAAAA, runtimeTargets)
        );
        assertEquals(
                Integer.valueOf(0x801C2228),
                theme.resolveResourceColor(syntheticSurfaceId, 0xFF222222, true, runtimeTargets)
        );
        assertNull(theme.resolveResourceColor(syntheticBlackBgId, 0xFF000000, false, runtimeTargets));
        assertEquals(
                Integer.valueOf(0xFF101418),
                theme.resolveResourceColor(syntheticBlackBgId, 0xFF000000, true, runtimeTargets)
        );

        String playerClassName = SyntheticSplitSnapshotState.class.getName();
        assertTrue(NetflixThemeEngine.isVideoPlayerClassName(playerClassName, runtimeTargets));
        assertFalse(NetflixThemeEngine.isVideoPlayerClassName("com.netflix.HomeActivity", runtimeTargets));
        assertEquals(
                0xFF000000,
                NetflixThemeEngine.resolveWindowBackgroundColor(playerClassName, theme, runtimeTargets)
        );
        assertEquals(
                theme.colors.background,
                NetflixThemeEngine.resolveWindowBackgroundColor(
                        "com.netflix.HomeActivity", theme, runtimeTargets)
        );
        assertEquals(
                0xFF000000,
                NetflixThemeEngine.resolvePlayerRootBackgroundColor(
                        0x7f0b00a8, playerClassName, theme.colors.background, runtimeTargets)
        );
        assertEquals(
                theme.colors.background,
                NetflixThemeEngine.resolvePlayerRootBackgroundColor(
                        0x7f0b0001, playerClassName, theme.colors.background, runtimeTargets)
        );
        assertEquals(
                theme.colors.background,
                NetflixThemeEngine.resolvePlayerRootBackgroundColor(
                        0x7f0b00a8, "com.netflix.HomeActivity", theme.colors.background, runtimeTargets)
        );
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static void assertInvalid(NetflixMappingProfile.ParseResult result) {
        assertFalse("Expected invalid ParseResult", result.isValid());
        assertNull("Invalid ParseResult must have null profile", result.profile);
        assertNotNull("Invalid ParseResult must provide an error message", result.error);
        assertFalse(result.error.trim().isEmpty());
    }

    private static NetflixMappingProfile buildSyntheticFutureProfile(
            String versionName,
            long versionCode,
            String sha256,
            String vodClass,
            int playerRootViewId
    ) {
        NetflixMappingProfile base = NetflixBuildRegistry.getDefaultBuiltInProfile();
        Map<String, String> symbols = new LinkedHashMap<>(base.symbols);
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, vodClass);

        Map<Integer, String> colors = new LinkedHashMap<>();
        colors.put(0x7f06f001, NetflixMappingProfile.ROLE_ACCENT);
        colors.put(0x7f06f002, NetflixMappingProfile.ROLE_BACKGROUND_BLACK);

        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                versionName,
                versionCode,
                sha256,
                symbols,
                playerRootViewId,
                colors,
                false
        );
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = digest.digest(data);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            chars[i * 2] = hex[value >>> 4];
            chars[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(chars);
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
