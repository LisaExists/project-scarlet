package dev.projectscarlet.hooks;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM unit tests for {@link NetflixRuntimeDiscovery} and {@link NetflixRuntimeTargets}.
 */
public class NetflixRuntimeDiscoveryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // -------------------------------------------------------------------------
    // 1. Fast DEX fingerprinting (classes4.dex preferred, classes.dex fallback)
    // -------------------------------------------------------------------------

    @Test
    public void computeDexFingerprintPrefersClasses4DexOverClassesDex() throws Exception {
        byte[] classesDex = "fake-classes-dex-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] classes4Dex = "fake-classes4-dex-bytes-primary".getBytes(StandardCharsets.UTF_8);
        File apk = tmp.newFile("netflix-test.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apk))) {
            zos.putNextEntry(new ZipEntry("classes.dex"));
            zos.write(classesDex);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("classes4.dex"));
            zos.write(classes4Dex);
            zos.closeEntry();
        }

        String actual = NetflixRuntimeDiscovery.computeDexFingerprint(apk.getAbsolutePath());
        assertEquals(sha256Hex(classes4Dex), actual);
    }

    @Test
    public void computeDexFingerprintFallsBackToClassesDexWhenClasses4Missing() throws Exception {
        byte[] classesDex = "only-classes-dex".getBytes(StandardCharsets.UTF_8);
        File apk = tmp.newFile("small.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apk))) {
            zos.putNextEntry(new ZipEntry("classes.dex"));
            zos.write(classesDex);
            zos.closeEntry();
        }

        String actual = NetflixRuntimeDiscovery.computeDexFingerprint(apk.getAbsolutePath());
        assertEquals(sha256Hex(classesDex), actual);
    }

    @Test
    public void computeDexFingerprintReturnsNullOnMissingOrInvalidApk() {
        assertNull(NetflixRuntimeDiscovery.computeDexFingerprint(null));
        assertNull(NetflixRuntimeDiscovery.computeDexFingerprint(""));
        assertNull(NetflixRuntimeDiscovery.computeDexFingerprint(
                new File(tmp.getRoot(), "nonexistent.apk").getAbsolutePath()));
    }

    // -------------------------------------------------------------------------
    // 2. Cache JSON v2 serialization, round-trip, and cache-hit rebinding
    // -------------------------------------------------------------------------

    @Test
    public void cacheJsonRoundTripsSymbolsPlayerRootViewIdAndColorRoles() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, FakeVodBlocker.class.getName());
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "ingest");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, FakePauseEvent.class.getName());

        Map<Integer, String> colors = new LinkedHashMap<>();
        colors.put(0x7f06001c, NetflixMappingProfile.ROLE_NAV_BAR);
        colors.put(0x7f06003e, NetflixMappingProfile.ROLE_ACCENT);
        colors.put(0x7f060023, NetflixMappingProfile.ROLE_BACKGROUND_BLACK);

        String json = NetflixRuntimeDiscovery.toCacheJson(symbols, 0x7f0b00a8, colors);
        NetflixRuntimeDiscovery.CachePayload parsed = NetflixRuntimeDiscovery.parseCache(json);

        assertNotNull(parsed);
        assertEquals(NetflixRuntimeDiscovery.CACHE_VERSION, parsed.cacheVersion);
        assertEquals(0x7f0b00a8, parsed.playerRootViewId);
        assertEquals(symbols, parsed.symbols);
        assertEquals(colors, parsed.resourceColorRoles);
    }

    @Test
    public void parseCacheRejectsLegacyFlatJsonWithoutCacheVersion() {
        assertNull(NetflixRuntimeDiscovery.parseCache("{\"vodAdBlockerClass\":\"o.kKu\"}"));
        assertNull(NetflixRuntimeDiscovery.parseCache("{\"cacheVersion\":1,\"symbols\":{\"a\":\"b\"}}"));
        assertNull(NetflixRuntimeDiscovery.parseCache("not-json"));
        assertNull(NetflixRuntimeDiscovery.parseCache(""));
    }

    @Test
    public void resolveUsesCacheHitAndRestoresPlayerRootViewIdAndColorsWithoutDexKit()
            throws Exception {
        byte[] classes4 = "cached-classes4-dex".getBytes(StandardCharsets.UTF_8);
        File apk = tmp.newFile("cached.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apk))) {
            zos.putNextEntry(new ZipEntry("classes4.dex"));
            zos.write(classes4);
            zos.closeEntry();
        }
        String fp = sha256Hex(classes4);

        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, FakeVodBlocker.class.getName());
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "ingest");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, FakePauseEvent.class.getName());
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, FakeHawkinsColor.class.getName());
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, FakeHawkinsColorMap.class.getName());
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, "buildMap");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS,
                FakeSplitSnapshotState.class.getName());
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD, "e");

        Map<Integer, String> colors = new LinkedHashMap<>();
        colors.put(0x7f06003e, NetflixMappingProfile.ROLE_ACCENT);
        colors.put(0x7f06001c, NetflixMappingProfile.ROLE_NAV_BAR);

        String cacheJson = NetflixRuntimeDiscovery.toCacheJson(symbols, 0x7f0b00a8, colors);

        NetflixRuntimeDiscovery.Result result = NetflixRuntimeDiscovery.resolve(
                apk.getAbsolutePath(),
                getClass().getClassLoader(),
                null,
                fp,
                cacheJson);

        assertTrue(result.isUsable());
        assertTrue(result.fromCache);
        assertEquals(fp, result.apkFingerprint);
        assertEquals(fp, result.profile.classes4Sha256);
        assertEquals(0x7f0b00a8, result.targets.playerRootViewId);
        assertEquals(0x7f0b00a8, result.targets.getPlayerRootViewId());
        assertEquals(0x7f0b00a8, result.profile.playerRootViewId);
        assertEquals(colors, result.targets.getResourceColorRoles());
        assertEquals(NetflixMappingProfile.ROLE_ACCENT,
                result.targets.getResourceColorRole(0x7f06003e));
        assertEquals(colors, result.profile.colorRoles);

        // Verify key executable targets rebound on cache hit
        assertNotNull(result.vodIngestMethod);
        assertEquals("ingest", result.vodIngestMethod.getName());
        assertNotNull(result.targets.getFieldTarget("pauseAdPayloadField"));
        assertNotNull(result.targets.getConstructorTarget("pauseAdEventConstructor"));
        assertNotNull(result.targets.getMethodTarget(
                NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD));
        assertEquals("e", result.targets.getMethodTarget(
                NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD).getName());
    }

    // -------------------------------------------------------------------------
    // 3. Split & inherited Compose SnapshotState setter resolution
    // -------------------------------------------------------------------------

    @Test
    public void resolveSnapshotStateSetterSupportsSplitOverloadedAndInheritedSetters()
            throws Exception {
        // Split R8 names: a() getter, e(Object) setter
        Method splitGet = NetflixRuntimeDiscovery.resolveSnapshotStateGetter(
                FakeSplitSnapshotState.class, null);
        Method splitSet = NetflixRuntimeDiscovery.resolveSnapshotStateSetter(
                FakeSplitSnapshotState.class, null, splitGet);
        assertNotNull(splitGet);
        assertNotNull(splitSet);
        assertEquals("a", splitGet.getName());
        assertEquals("e", splitSet.getName());

        // Overloaded same-name pair: d() getter, d(Object) setter
        Method overGet = NetflixRuntimeDiscovery.resolveSnapshotStateGetter(
                FakeOverloadedSnapshotState.class, null);
        Method overSet = NetflixRuntimeDiscovery.resolveSnapshotStateSetter(
                FakeOverloadedSnapshotState.class, null, overGet);
        assertNotNull(overGet);
        assertNotNull(overSet);
        assertEquals("d", overGet.getName());
        assertEquals("d", overSet.getName());

        // Inherited setter declared on superclass
        Method inhGet = NetflixRuntimeDiscovery.resolveSnapshotStateGetter(
                FakeInheritedSnapshotState.class, null);
        Method inhSet = NetflixRuntimeDiscovery.resolveSnapshotStateSetter(
                FakeInheritedSnapshotState.class, null, inhGet);
        assertNotNull(inhGet);
        assertNotNull(inhSet);
        assertEquals("getVal", inhGet.getName());
        assertEquals("setVal", inhSet.getName());

        // Ambiguous setters fail closed (return null when no preferred name matches)
        Method ambGet = NetflixRuntimeDiscovery.resolveSnapshotStateGetter(
                FakeAmbiguousSnapshotState.class, null);
        assertNull(NetflixRuntimeDiscovery.resolveSnapshotStateSetter(
                FakeAmbiguousSnapshotState.class, null, ambGet));
    }

    // -------------------------------------------------------------------------
    // 4. Executable target binding across Adblock, Hawkins, Compose, Declutter
    // -------------------------------------------------------------------------

    @Test
    public void discoverExecutableTargetsBindsAllCriticalHookTargets() throws Exception {
        Map<String, String> symbols = new LinkedHashMap<>();
        Map<String, Class<?>> classes = new LinkedHashMap<>();
        Map<String, Method> methods = new LinkedHashMap<>();
        Map<String, Field> fields = new LinkedHashMap<>();
        Map<String, Constructor<?>> ctors = new LinkedHashMap<>();

        classes.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, FakeVodBlocker.class);
        classes.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, FakePauseEvent.class);
        classes.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, FakeCallbackRunnable.class);
        classes.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, FakePlaygraphBroker.class);
        classes.put("adPlaygraphBreakClass", FakePlaygraphBreak.class);
        classes.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, FakeHawkinsColor.class);
        classes.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, FakeHawkinsColorMap.class);
        classes.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, FakeShapeFactory.class);
        classes.put("netflixActivityClass", FakeNetflixActivity.class);
        symbols.put("netflixActivityIsPlayerActivityMethod", "az");
        classes.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS, FakeDeppElem.class);
        classes.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, FakeDeppContainer.class);
        classes.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS, FakeDeppFilter.class);
        classes.put(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, FakePinotSection.class);
        symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, "b");
        classes.put("bottomTabInterface", FakeBottomTab.class);
        classes.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, FakeContentBar.class);
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD, "buildChips");
        classes.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, FakeMomentsFeatures.class);
        classes.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, FakeFeatureFlags.class);
        classes.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS,
                FakeFeatureFlagsBuilder.class);
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD, "p");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD, "n");

        Method vodIngest = FakeVodBlocker.class.getDeclaredMethod(
                "ingest", long.class, FakeAdverts.class, String.class, String.class,
                Object.class, List.class);

        NetflixRuntimeDiscovery.discoverExecutableTargets(
                symbols, classes, vodIngest, methods, fields, ctors,
                getClass().getClassLoader(), null, null);

        // Adblock & Probes
        assertEquals("adBreaks", fields.get("vodAdBreaksField").getName());
        assertEquals(FakeVodBreak.class, classes.get("vodAdBreakClass"));
        assertEquals("locationMs", fields.get("vodAdBreakLocationField").getName());
        assertEquals("isPreroll", fields.get("vodAdBreakPrerollField").getName());
        assertEquals("ads", fields.get("vodAdBreakAdsField").getName());
        assertEquals("payload", fields.get("pauseAdPayloadField").getName());
        assertNotNull(ctors.get("pauseAdEventConstructor"));
        assertEquals("run", methods.get("adBreakCallbackRunMethod").getName());
        assertEquals("addB", methods.get("adPlaygraphAddBreaksMethod").getName());
        assertEquals("remB", methods.get("adPlaygraphRemoveBreaksMethod").getName());
        assertEquals("skipIdx", methods.get("adPlaygraphSkipToIndexMethod").getName());
        assertEquals("skipBrk", methods.get("adPlaygraphSkipBreakMethod").getName());
        assertEquals("m", fields.get("adPlaygraphBreakLocationField").getName());
        assertEquals("d", fields.get("adPlaygraphBreakTypeField").getName());
        assertEquals("c", fields.get("adPlaygraphBreakSegmentsField").getName());
        assertEquals("g", fields.get("adPlaygraphBreakHydratedField").getName());

        // Hawkins color map (obfuscated non-java.util.Map return type)
        assertEquals("buildMap", methods.get(
                NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD).getName());

        // Compose shape factory returning obfuscated shape class without "Shape" in name
        assertEquals("b", methods.get("composeShapeRoundedAllMethod").getName());
        assertEquals("d", methods.get("composeShapeRoundedEachMethod").getName());

        // NetflixActivity R8-renamed isPlayerActivity
        assertEquals("az", methods.get("netflixActivityIsPlayerActivityMethod").getName());

        // UI Declutter targets
        assertEquals("j", methods.get(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD).getName());
        assertEquals("h", methods.get(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD).getName());
        assertEquals("b", methods.get(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD).getName());
        assertEquals("d", methods.get(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD).getName());
        assertEquals("d", fields.get(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD).getName());
        assertEquals("b", fields.get(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD).getName());
        assertEquals("d", methods.get(NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD).getName());
        assertEquals("buildChips", methods.get(
                NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD).getName());
        assertEquals("e", methods.get(
                NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD).getName());
        assertEquals("a", methods.get(
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD).getName());
        assertEquals("p", fields.get(
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD).getName());
        assertEquals("n", fields.get(
                NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD).getName());
    }

    // -------------------------------------------------------------------------
    // 5. Pure-Java resources.arsc color palette & binary AXML root view ID parser
    // -------------------------------------------------------------------------

    @Test
    public void parseArscResolvesCompactNightAliasesAndPairedPressedRed() throws Exception {
        byte[] arsc = buildSyntheticResourcesArsc();
        File apk = tmp.newFile("res-test.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apk))) {
            zos.putNextEntry(new ZipEntry("resources.arsc"));
            zos.write(arsc);
            zos.closeEntry();
        }

        Map<Integer, String> roles = NetflixRuntimeDiscovery.resolveColorRolesFromApk(
                apk.getAbsolutePath());

        // 0x7f010000: #fff6121d -> accent
        assertEquals(NetflixMappingProfile.ROLE_ACCENT, roles.get(0x7f010000));
        // 0x7f010001: #ffe50914 immediately after #fff6121d -> accent_pressed
        assertEquals(NetflixMappingProfile.ROLE_ACCENT_PRESSED, roles.get(0x7f010001));
        // 0x7f010002: day=#ffffffff overridden by night=#ff121212 -> nav_bar
        assertEquals(NetflixMappingProfile.ROLE_NAV_BAR, roles.get(0x7f010002));
        // 0x7f010003: TYPE_REFERENCE -> 0x7f010002 -> nav_bar
        assertEquals(NetflixMappingProfile.ROLE_NAV_BAR, roles.get(0x7f010003));
        // 0x7f010004: transparent #00000000 -> omitted
        assertFalse(roles.containsKey(0x7f010004));
    }

    @Test
    public void resolveRootViewIdFromAxmlExtractsAndroidId() {
        byte[] axml = buildSyntheticLayoutAxml(0x7f0b00a8);
        assertEquals(0x7f0b00a8, NetflixRuntimeDiscovery.resolveRootViewIdFromAxml(axml));
    }

    // -------------------------------------------------------------------------
    // 6. Pure-Java Dalvik toString() label-to-field bytecode inspector
    // -------------------------------------------------------------------------

    @Test
    public void inspectToStringLabelFieldsExtractsObfuscatedFieldNamesFromDex() {
        byte[] dex = buildSyntheticFlagsDex();
        Map<String, String> labels = NetflixRuntimeDiscovery.inspectToStringLabelFields(
                dex, "o.oIS");
        assertEquals("p", labels.get("momentsEnabled"));
        assertEquals("n", labels.get("isMomentsForAdsPlanEnabled"));
    }

    // -------------------------------------------------------------------------
    // Test fixtures
    // -------------------------------------------------------------------------

    static final class FakeVodBreak {
        long locationMs;
        boolean isPreroll;
        List<Object> ads;
    }

    static final class FakeAdverts {
        List<FakeVodBreak> adBreaks;
    }

    static final class FakeVodBlocker {
        Object ingest(long id, FakeAdverts adverts, String a, String b, Object s, List<?> list) {
            return null;
        }
    }

    static final class FakePausePayload {}

    static final class FakePauseEvent {
        final FakePausePayload payload;
        FakePauseEvent(FakePausePayload payload) {
            this.payload = payload;
        }
    }

    static final class FakeCallbackRunnable implements Runnable {
        @Override public void run() {}
    }

    enum FakePresentationType { PREROLL, MIDROLL }

    static final class FakePlaygraphBreak {
        long m;
        FakePresentationType d;
        List<Object> c;
        boolean g;
    }

    static final class FakePlaygraphBroker {
        void addB(long id, List<FakePlaygraphBreak> breaks) {}
        void remB(long id, ArrayList<FakePlaygraphBreak> breaks) {}
        void skipIdx(int idx, long a, long b) {}
        void skipBrk(long a, long b) {}
    }

    interface FakeComposer {}
    static final class FakeColorToken {}
    static final class FakeColorMapHolder {}

    static final class FakeHawkinsColor {
        public static long d(FakeColorToken token, FakeComposer composer) {
            return 0L;
        }
    }

    static final class FakeHawkinsColorMap {
        public static FakeColorMapHolder buildMap(Object fn, FakeComposer composer, int mask) {
            return new FakeColorMapHolder();
        }
    }

    static final class FakeSplitSnapshotState {
        public Object a() { return null; }
        public void e(Object v) {}
    }

    static final class FakeOverloadedSnapshotState {
        public Object d() { return null; }
        public void d(Object v) {}
    }

    static class FakeBaseSnapshotState {
        public void setVal(Object v) {}
    }

    static final class FakeInheritedSnapshotState extends FakeBaseSnapshotState {
        public Object getVal() { return null; }
    }

    static final class FakeAmbiguousSnapshotState {
        public Object getVal() { return null; }
        public void setA(Object v) {}
        public void setB(Object v) {}
    }

    static final class FakeObfRoundedShape {}

    static final class FakeShapeFactory {
        public static FakeObfRoundedShape b(float r) { return new FakeObfRoundedShape(); }
        public static FakeObfRoundedShape d(float a, float b, float c, float d) {
            return new FakeObfRoundedShape();
        }
    }

    static class FakeNetflixActivity {
        public boolean az() { return false; }
    }

    static abstract class FakeDeppElem {
        static final class GraphqlData {}
        public abstract String j();
        public abstract GraphqlData h();
    }

    interface FakeDeppContainer {
        List<FakeDeppElem> b();
    }

    static final class FakeDeppFilter {
        public final boolean d(FakeDeppElem elem) { return false; }
    }

    static final class FakePinotSection {
        static final class LoggingData {
            public final String a = "type";
            public final String b = "feature";
        }
        public final LoggingData d = new LoggingData();
    }

    interface FakeBottomTab {
        boolean d();
    }

    static final class FakeContentBar {
        public static List<String> buildChips() { return Collections.emptyList(); }
    }

    static final class FakeMomentsFeatures {
        public boolean e() { return true; }
    }

    static final class FakeFeatureFlags {
        public final boolean p = true;
        public final boolean n = true;
    }

    static final class FakeFeatureFlagsBuilder {
        public FakeFeatureFlags a() { return new FakeFeatureFlags(); }
    }

    // -------------------------------------------------------------------------
    // Synthetic binary builders (resources.arsc, AXML, minimal DEX)
    // -------------------------------------------------------------------------

    private static byte[] buildSyntheticResourcesArsc() {
        byte[] globalPool = buildUtf8StringPool(new String[0]);
        byte[] typePool = buildUtf8StringPool(new String[]{"color"});
        byte[] keyPool = buildUtf8StringPool(new String[]{"c0", "c1", "c2", "c3", "c4"});

        // Default config: 5 color entries (4 compact + 1 standard)
        byte[] dayType = buildColorTypeChunk(1, false, new int[][]{
                {0, 0x1c, 0xFFF6121D, 1}, // compact ARGB8
                {1, 0x1c, 0xFFE50914, 1}, // compact ARGB8 (paired after #f6121d -> accent_pressed)
                {2, 0x1c, 0xFFFFFFFF, 0}, // normal ARGB8 (overridden by night)
                {3, 0x01, 0x7f010002, 1}, // compact TYPE_REFERENCE -> c2
                {4, 0x1c, 0x00000000, 1}  // transparent -> ignored
        });
        // Night config: overrides entry 2 with #ff121212 (nav_bar)
        byte[] nightType = buildColorTypeChunk(1, true, new int[][]{
                {2, 0x1c, 0xFF121212, 1}
        });

        int pkgHeaderSize = 288;
        int typePoolOff = pkgHeaderSize;
        int keyPoolOff = typePoolOff + typePool.length;
        int pkgSize = keyPoolOff + keyPool.length + dayType.length + nightType.length;

        ByteBuffer pkg = ByteBuffer.allocate(pkgSize).order(ByteOrder.LITTLE_ENDIAN);
        pkg.putShort((short) 0x0200); // RES_TABLE_PACKAGE_TYPE
        pkg.putShort((short) pkgHeaderSize);
        pkg.putInt(pkgSize);
        pkg.putInt(0x7f); // packageId
        pkg.position(268);
        pkg.putInt(typePoolOff);
        pkg.putInt(1);
        pkg.putInt(keyPoolOff);
        pkg.putInt(5);
        pkg.putInt(0);
        pkg.position(pkgHeaderSize);
        pkg.put(typePool);
        pkg.put(keyPool);
        pkg.put(dayType);
        pkg.put(nightType);

        int tableSize = 12 + globalPool.length + pkgSize;
        ByteBuffer table = ByteBuffer.allocate(tableSize).order(ByteOrder.LITTLE_ENDIAN);
        table.putShort((short) 0x0002); // RES_TABLE_TYPE
        table.putShort((short) 12);
        table.putInt(tableSize);
        table.putInt(1); // packageCount
        table.put(globalPool);
        table.put(pkg.array());
        return table.array();
    }

    private static byte[] buildColorTypeChunk(int typeId, boolean night, int[][] entries) {
        int entryCount = 5;
        int cfgSize = 48;
        int headerSize = 20 + cfgSize;
        int offsetsSize = entryCount * 4;
        int entriesStart = headerSize + offsetsSize;

        ByteArrayOutputStream entryData = new ByteArrayOutputStream();
        int[] offsets = new int[entryCount];
        Arrays.fill(offsets, -1);
        for (int[] e : entries) {
            int idx = e[0];
            int dataType = e[1];
            int val = e[2];
            boolean compact = e[3] == 1;
            offsets[idx] = entryData.size();
            if (compact) {
                ByteBuffer eb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                eb.putShort((short) idx);
                eb.putShort((short) (0x0008 | (dataType << 8)));
                eb.putInt(val);
                entryData.write(eb.array(), 0, 8);
            } else {
                ByteBuffer eb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                eb.putShort((short) 8); // size
                eb.putShort((short) 0); // flags
                eb.putInt(idx);         // key
                eb.putShort((short) 8); // Res_value.size
                eb.put((byte) 0);
                eb.put((byte) dataType);
                eb.putInt(val);
                entryData.write(eb.array(), 0, 16);
            }
        }

        byte[] dataBytes = entryData.toByteArray();
        int totalSize = entriesStart + dataBytes.length;
        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0x0201); // RES_TABLE_TYPE_TYPE
        buf.putShort((short) headerSize);
        buf.putInt(totalSize);
        buf.put((byte) typeId);
        buf.put((byte) 0); // flags
        buf.putShort((short) 0);
        buf.putInt(entryCount);
        buf.putInt(entriesStart);
        buf.putInt(cfgSize); // ResTable_config.size at offset 20
        if (night) {
            buf.put(20 + 29, (byte) 0x20); // UI_MODE_NIGHT_YES
        }
        buf.position(headerSize);
        for (int off : offsets) buf.putInt(off);
        buf.put(dataBytes);
        return buf.array();
    }

    private static byte[] buildSyntheticLayoutAxml(int rootViewId) {
        byte[] strPool = buildUtf8StringPool(new String[]{"id", "FrameLayout"});
        ByteBuffer resMap = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        resMap.putShort((short) 0x0180); // RES_XML_RESOURCE_MAP_TYPE
        resMap.putShort((short) 8);
        resMap.putInt(12);
        resMap.putInt(0x010100d0); // android:id

        // START_ELEMENT (36-byte header + one 20-byte attribute = 56 bytes)
        ByteBuffer elem = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
        elem.putShort((short) 0x0102); // RES_XML_START_ELEMENT_TYPE
        elem.putShort((short) 16);
        elem.putInt(56);
        elem.putInt(1);  // lineNumber
        elem.putInt(-1); // comment
        elem.putInt(-1); // ns
        elem.putInt(1);  // name ("FrameLayout")
        elem.putShort((short) 20); // attributeStart (relative to chunkStart + 16)
        elem.putShort((short) 20); // attributeSize
        elem.putShort((short) 1);  // attributeCount
        elem.putShort((short) 0);
        elem.putShort((short) 0);
        elem.putShort((short) 0);
        // Attribute 0: android:id = @id/rootViewId
        elem.putInt(-1);           // ns
        elem.putInt(0);            // nameIdx ("id" -> 0x010100d0)
        elem.putInt(-1);           // rawValue
        elem.putShort((short) 8);  // size
        elem.put((byte) 0);
        elem.put((byte) 0x01);     // TYPE_REFERENCE
        elem.putInt(rootViewId);

        int total = 8 + strPool.length + resMap.capacity() + elem.capacity();
        ByteBuffer xml = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        xml.putShort((short) 0x0003); // RES_XML_TYPE
        xml.putShort((short) 8);
        xml.putInt(total);
        xml.put(strPool);
        xml.put(resMap.array());
        xml.put(elem.array());
        return xml.array();
    }

    private static byte[] buildUtf8StringPool(String[] strings) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            offsets[i] = data.size();
            byte[] utf8 = strings[i].getBytes(StandardCharsets.UTF_8);
            data.write(strings[i].length() & 0x7F);
            data.write(utf8.length & 0x7F);
            data.write(utf8, 0, utf8.length);
            data.write(0);
        }
        while ((data.size() & 3) != 0) data.write(0);
        byte[] strBytes = data.toByteArray();
        int headerSize = 28;
        int stringsStart = headerSize + strings.length * 4;
        int chunkSize = stringsStart + strBytes.length;
        ByteBuffer buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0x0001); // RES_STRING_POOL_TYPE
        buf.putShort((short) headerSize);
        buf.putInt(chunkSize);
        buf.putInt(strings.length);
        buf.putInt(0);      // styleCount
        buf.putInt(0x0100); // UTF8_FLAG
        buf.putInt(stringsStart);
        buf.putInt(0);      // stylesStart
        for (int off : offsets) buf.putInt(off);
        buf.put(strBytes);
        return buf.array();
    }

    /**
     * Builds a minimal valid DEX binary containing class {@code o.oIS} whose {@code toString()}
     * reads {@code this.p} after {@code ", momentsEnabled="} and {@code this.n} after
     * {@code ", isMomentsForAdsPlanEnabled="} into {@code StringBuilder.append}.
     */
    private static byte[] buildSyntheticFlagsDex() {
        String[] strings = {
                ", isMomentsForAdsPlanEnabled=", // 0
                ", momentsEnabled=",              // 1
                "Ljava/lang/Object;",             // 2
                "Ljava/lang/String;",             // 3
                "Ljava/lang/StringBuilder;",      // 4
                "Lo/oIS;",                        // 5
                "Z",                              // 6
                "append",                         // 7
                "n",                              // 8
                "p",                              // 9
                "toString"                        // 10
        };
        // Types: 0=Object, 1=String, 2=StringBuilder, 3=o.oIS, 4=Z
        int[] typeStrIdx = {2, 3, 4, 5, 6};

        ByteBuffer dex = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN);
        // Header magic
        dex.put("dex\n035\0".getBytes(StandardCharsets.US_ASCII));

        int stringIdsOff = 112;
        int typeIdsOff = stringIdsOff + strings.length * 4;
        int protoIdsOff = typeIdsOff + typeStrIdx.length * 4; // 3 protos * 12
        int fieldIdsOff = protoIdsOff + 3 * 12;               // 2 fields * 8
        int methodIdsOff = fieldIdsOff + 2 * 8;               // 3 methods * 8
        int classDefsOff = methodIdsOff + 3 * 8;              // 1 classDef * 32
        int dataCursor = classDefsOff + 32;

        // Write header counts & offsets
        dex.putInt(56, strings.length);
        dex.putInt(60, stringIdsOff);
        dex.putInt(64, typeStrIdx.length);
        dex.putInt(68, typeIdsOff);
        dex.putInt(72, 3);
        dex.putInt(76, protoIdsOff);
        dex.putInt(80, 2);
        dex.putInt(84, fieldIdsOff);
        dex.putInt(88, 3);
        dex.putInt(92, methodIdsOff);
        dex.putInt(96, 1);
        dex.putInt(100, classDefsOff);

        // Write string_data_items
        for (int i = 0; i < strings.length; i++) {
            dex.putInt(stringIdsOff + i * 4, dataCursor);
            byte[] utf8 = strings[i].getBytes(StandardCharsets.UTF_8);
            dex.put(dataCursor++, (byte) strings[i].length());
            for (byte b : utf8) dex.put(dataCursor++, b);
            dex.put(dataCursor++, (byte) 0);
        }
        dataCursor = (dataCursor + 3) & ~3;

        // Write type_ids
        for (int i = 0; i < typeStrIdx.length; i++) {
            dex.putInt(typeIdsOff + i * 4, typeStrIdx[i]);
        }

        // Write type_lists for protos:
        // proto 0: ()Ljava/lang/String; (paramsOff=0, ret=type 1)
        // proto 1: (Ljava/lang/String;)Ljava/lang/StringBuilder;
        // proto 2: (Z)Ljava/lang/StringBuilder;
        int p1ParamsOff = dataCursor;
        dex.putInt(dataCursor, 1); dataCursor += 4;
        dex.putShort(dataCursor, (short) 1); dataCursor += 2;
        dataCursor = (dataCursor + 3) & ~3;

        int p2ParamsOff = dataCursor;
        dex.putInt(dataCursor, 1); dataCursor += 4;
        dex.putShort(dataCursor, (short) 4); dataCursor += 2;
        dataCursor = (dataCursor + 3) & ~3;

        // proto 0
        dex.putInt(protoIdsOff + 4, 1);
        dex.putInt(protoIdsOff + 8, 0);
        // proto 1
        dex.putInt(protoIdsOff + 12 + 4, 2);
        dex.putInt(protoIdsOff + 12 + 8, p1ParamsOff);
        // proto 2
        dex.putInt(protoIdsOff + 24 + 4, 2);
        dex.putInt(protoIdsOff + 24 + 8, p2ParamsOff);

        // field 0: o.oIS.n (Z), field 1: o.oIS.p (Z)
        dex.putShort(fieldIdsOff, (short) 3);
        dex.putShort(fieldIdsOff + 2, (short) 4);
        dex.putInt(fieldIdsOff + 4, 8);
        dex.putShort(fieldIdsOff + 8, (short) 3);
        dex.putShort(fieldIdsOff + 10, (short) 4);
        dex.putInt(fieldIdsOff + 12, 9);

        // method 0: StringBuilder.append(String) (cls=2, proto=1, name=7)
        dex.putShort(methodIdsOff, (short) 2);
        dex.putShort(methodIdsOff + 2, (short) 1);
        dex.putInt(methodIdsOff + 4, 7);
        // method 1: StringBuilder.append(boolean) (cls=2, proto=2, name=7)
        dex.putShort(methodIdsOff + 8, (short) 2);
        dex.putShort(methodIdsOff + 10, (short) 2);
        dex.putInt(methodIdsOff + 12, 7);
        // method 2: o.oIS.toString() (cls=3, proto=0, name=10)
        dex.putShort(methodIdsOff + 16, (short) 3);
        dex.putShort(methodIdsOff + 18, (short) 0);
        dex.putInt(methodIdsOff + 20, 10);

        // code_item for o.oIS.toString():
        // v0 = StringBuilder, v1 = tmp, v2 = this
        // 1) const-string v1, ", momentsEnabled=" (strIdx=1)
        // 2) invoke-virtual {v0, v1}, append(String) (method 0)
        // 3) iget-boolean v1, v2, field 1 (p)
        // 4) invoke-virtual {v0, v1}, append(Z) (method 1)
        // 5) const-string v1, ", isMomentsForAdsPlanEnabled=" (strIdx=0)
        // 6) invoke-virtual {v0, v1}, append(String) (method 0)
        // 7) iget-boolean v1, v2, field 0 (n)
        // 8) invoke-virtual {v0, v1}, append(Z) (method 1)
        // 9) return-object v1
        short[] insns = {
                (short) 0x011a, (short) 1,
                (short) 0x206e, (short) 0, (short) 0x0010,
                (short) 0x2155, (short) 1,
                (short) 0x206e, (short) 1, (short) 0x0010,
                (short) 0x011a, (short) 0,
                (short) 0x206e, (short) 0, (short) 0x0010,
                (short) 0x2155, (short) 0,
                (short) 0x206e, (short) 1, (short) 0x0010,
                (short) 0x0111
        };
        int codeOff = dataCursor;
        dex.putShort(dataCursor, (short) 3);      // registers_size
        dex.putShort(dataCursor + 2, (short) 1);  // ins_size
        dex.putShort(dataCursor + 4, (short) 2);  // outs_size
        dex.putShort(dataCursor + 6, (short) 0);  // tries_size
        dex.putInt(dataCursor + 8, 0);            // debug_info_off
        dex.putInt(dataCursor + 12, insns.length);
        dataCursor += 16;
        for (short s : insns) {
            dex.putShort(dataCursor, s);
            dataCursor += 2;
        }
        dataCursor = (dataCursor + 3) & ~3;

        // class_data_item for o.oIS: 0 static, 0 instance, 0 direct, 1 virtual (method 2)
        int classDataOff = dataCursor;
        dex.put(dataCursor++, (byte) 0); // static_fields
        dex.put(dataCursor++, (byte) 0); // instance_fields
        dex.put(dataCursor++, (byte) 0); // direct_methods
        dex.put(dataCursor++, (byte) 1); // virtual_methods
        dex.put(dataCursor++, (byte) 2); // method_idx_diff = 2
        dex.put(dataCursor++, (byte) 1); // access_flags = PUBLIC
        dataCursor = writeUleb128(dex, dataCursor, codeOff);

        // class_def 0: class_idx=3 (Lo/oIS;), super=0 (Object), class_data_off
        dex.putInt(classDefsOff, 3);
        dex.putInt(classDefsOff + 8, 0);
        dex.putInt(classDefsOff + 24, classDataOff);

        return Arrays.copyOf(dex.array(), dataCursor);
    }

    private static int writeUleb128(ByteBuffer buf, int pos, int value) {
        int v = value;
        do {
            int b = v & 0x7F;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            buf.put(pos++, (byte) b);
        } while (v != 0);
        return pos;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }
}
