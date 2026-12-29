package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class NetflixRuntimeDiscoveryTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private interface BottomTabFixture {
        boolean visible();

        default boolean hasContent() {
            return true;
        }
    }

    private interface AmbiguousBottomTabFixture {
        boolean visible();

        boolean enabled();
    }

    @Test
    public void bottomTabResolverSelectsAbstractVisibilityAndIgnoresDefaultBooleanHelper() {
        Method method = NetflixRuntimeDiscovery.resolveBottomTabVisibilityMethod(
                BottomTabFixture.class);

        assertEquals("visible", method.getName());
        assertEquals(boolean.class, method.getReturnType());
        assertEquals(0, method.getParameterTypes().length);
    }

    @Test
    public void bottomTabResolverRejectsAmbiguousAbstractBooleanContracts() {
        assertNull(NetflixRuntimeDiscovery.resolveBottomTabVisibilityMethod(
                AmbiguousBottomTabFixture.class));
    }

    @Test
    public void listContainerResolverFindsInheritedInterfaceWithElementTypedChildren() {
        assertEquals(SyntheticChildren.class,
                NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                        SyntheticServerElement.class, SyntheticElement.class));
    }

    @Test
    public void listContainerResolverRejectsAmbiguousElementLists() {
        assertNull(NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                AmbiguousSyntheticServerElement.class, SyntheticElement.class));
    }

    @Test
    public void listContainerResolverFallsBackWhenR8StripsGenericSignatures() {
        // Fallback (a): raw-List container interface also declares a method returning elementBase
        // (matching 9.96.1 o.lEw vs o.lGk where dalvik.annotation.Signature is stripped).
        assertEquals(RawSyntheticChildrenWithElementMethod.class,
                NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                        RawSyntheticServerElementWithElementMethod.class,
                        SyntheticElement.class,
                        null));

        // Fallback (b): raw-List container interface without an elementBase-returning method
        // is uniquely shared with compositeElement (matching 9.96.1 o.lGn implementing o.lEw, not o.lGk).
        assertEquals(RawSyntheticSharedChildren.class,
                NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                        RawSyntheticServerElementSharedOnly.class,
                        SyntheticElement.class,
                        RawSyntheticCompositeElement.class));

        // Without either (a) or (b), ambiguous raw-List interfaces still fail closed.
        assertNull(NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                RawSyntheticServerElementSharedOnly.class,
                SyntheticElement.class,
                null));

        // When compositeElement is the same class as concreteElement, (b) does not trivially accept all raw Lists.
        assertNull(NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                RawSyntheticServerElementSharedOnly.class,
                SyntheticElement.class,
                RawSyntheticServerElementSharedOnly.class));
    }

    @Test
    public void sectionLoggingFieldDisambiguatesAmongMultipleLoggingDataTypes() {
        // Simulates 9.96.1 where 26 classes have LoggingData(__typename=...), while PinotSectionData
        // holds a single non-static field pointing to its own nested LoggingData type (o.iyP$c).
        Set<Class<?>> allLoggingDataClasses = new HashSet<>();
        allLoggingDataClasses.add(SyntheticSectionData.LoggingData.class);
        allLoggingDataClasses.add(UnrelatedLoggingDataA.class);
        allLoggingDataClasses.add(UnrelatedLoggingDataB.class);

        Field resolved = NetflixRuntimeDiscovery.resolveSectionLoggingField(
                SyntheticSectionData.class, allLoggingDataClasses::contains);
        assertNotNull(resolved);
        assertEquals("a", resolved.getName());
        assertEquals(SyntheticSectionData.LoggingData.class, resolved.getType());

        // Ambiguous section data with two LoggingData fields fails closed.
        assertNull(NetflixRuntimeDiscovery.resolveSectionLoggingField(
                AmbiguousSectionData.class, allLoggingDataClasses::contains));
    }

    @Test
    public void deppRegistryPredicateRequiresElementSetAndFilterResolver() throws Exception {
        Method registryPredicate = SyntheticRegistry.class.getDeclaredMethod(
                "skip", SyntheticElement.class);
        Method unrelatedPredicate = UnrelatedClassifier.class.getDeclaredMethod(
                "skip", SyntheticElement.class);
        Method nonInterfaceResolverPredicate = NoFilterRegistry.class.getDeclaredMethod(
                "skip", SyntheticElement.class);

        assertTrue(NetflixRuntimeDiscovery.hasDeppRegistryPredicateContract(
                registryPredicate, SyntheticElement.class));
        assertFalse(NetflixRuntimeDiscovery.hasDeppRegistryPredicateContract(
                unrelatedPredicate, SyntheticElement.class));
        assertFalse(NetflixRuntimeDiscovery.hasDeppRegistryPredicateContract(
                nonInterfaceResolverPredicate, SyntheticElement.class));
    }

    @Test
    public void schema14CacheJsonRoundTripsSymbolsColorsAndPlayerRootViewId() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS, "o.VodOwner");
        symbols.put(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD, "ingest");
        symbols.put(NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_CLASS, "o.HawkinsColor");
        symbols.put(NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_CLASS, "o.kQF");
        symbols.put(NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_CLASS, "o.kRO");
        symbols.put(NetflixRuntimeSymbols.SYM_SUBTITLE_METADATA_CLASS, "o.kGK");

        Map<Integer, String> colors = new LinkedHashMap<>();
        colors.put(0x7f060001, "accent");
        colors.put(0x7f060002, "surface_low");
        colors.put(0x7f060003, "nav_bar");

        String json = NetflixRuntimeDiscovery.toCacheJson(symbols, 0x7f0b00a8, colors);

        assertTrue(NetflixRuntimeDiscovery.isCurrentCacheSchema(json));
        assertFalse(NetflixRuntimeDiscovery.isCurrentCacheSchema("{\"_schema\":13,\"a\":\"b\"}"));
        assertFalse(NetflixRuntimeDiscovery.isCurrentCacheSchema("{\"_schema\":12,\"a\":\"b\"}"));
        assertFalse(NetflixRuntimeDiscovery.isCurrentCacheSchema("{\"_schema\":11,\"a\":\"b\"}"));
        assertFalse(NetflixRuntimeDiscovery.isCurrentCacheSchema("{\"_schema\":10,\"a\":\"b\"}"));
        assertFalse(NetflixRuntimeDiscovery.isCurrentCacheSchema("{\"_schema\":9,\"a\":\"b\"}"));

        Map<String, String> parsedSymbols = NetflixRuntimeDiscovery.parseCache(json);
        assertNotNull(parsedSymbols);
        assertEquals(symbols, parsedSymbols);

        Map<Integer, String> parsedColors = NetflixRuntimeDiscovery.parseCachedColors(json);
        assertEquals(colors, parsedColors);
        assertEquals(0x7f0b00a8, NetflixRuntimeDiscovery.parseCachedPlayerRootViewId(json));
    }

    @Test
    public void computeDexFingerprintHashesClasses4DexWithFallback() throws Exception {
        File apkWithClasses4 = tempFolder.newFile("netflix-test.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apkWithClasses4))) {
            zos.putNextEntry(new ZipEntry("classes.dex"));
            zos.write("dex1-content".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("classes4.dex"));
            zos.write("dex4-content".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        File apkWithOnlyClasses = tempFolder.newFile("netflix-single.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apkWithOnlyClasses))) {
            zos.putNextEntry(new ZipEntry("classes.dex"));
            zos.write("dex1-content".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        String fp4 = NetflixRuntimeDiscovery.computeDexFingerprint(apkWithClasses4.getAbsolutePath());
        String fp1 = NetflixRuntimeDiscovery.computeDexFingerprint(apkWithOnlyClasses.getAbsolutePath());
        assertNotNull(fp4);
        assertNotNull(fp1);
        assertEquals(64, fp4.length());
        assertEquals(64, fp1.length());
        assertFalse("classes4.dex hash should differ from classes.dex hash", fp4.equals(fp1));
    }

    @Test
    public void localCacheFileRoundTripsWithoutRemotePreferencesWrite() throws Exception {
        File dataDir = tempFolder.newFolder("netflix_data");
        File[] cacheFiles = NetflixRuntimeDiscovery.resolveLocalCacheFiles(
                dataDir.getAbsolutePath(), "com.netflix.mediaclient");
        assertEquals(2, cacheFiles.length);
        assertNull(NetflixRuntimeDiscovery.readLocalDiscoveryCache(cacheFiles));

        String fingerprint = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String json = NetflixRuntimeDiscovery.toCacheJson(
                Collections.singletonMap(NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_CLASS, "o.Test"),
                0x7f0b00a8,
                Collections.singletonMap(0x7f060001, "accent"));

        assertTrue(NetflixRuntimeDiscovery.writeLocalDiscoveryCache(cacheFiles, fingerprint, json));
        String[] loaded = NetflixRuntimeDiscovery.readLocalDiscoveryCache(cacheFiles);
        assertNotNull(loaded);
        assertEquals(fingerprint, loaded[0]);
        assertEquals(json, loaded[1]);
    }

    @Test
    public void resolveRootViewIdFromBinaryAxmlExtractsAndroidId() {
        byte[] axml = buildMinimalAxmlWithRootId(0x7f0b00a8);
        assertEquals(0x7f0b00a8, NetflixRuntimeDiscovery.resolveRootViewIdFromAxml(axml));
    }

    @Test
    public void paletteRoleMapIncludesDetailsNeutralTokensAndExcludesPosterScrims() {
        assertEquals("surface_high", NetflixRuntimeDiscovery.resolvePaletteRole(0x38ABABAB));
        assertEquals("surface_high", NetflixRuntimeDiscovery.resolvePaletteRole(0x85ABABAB));
        assertEquals("background_black", NetflixRuntimeDiscovery.resolvePaletteRole(0xE7000000));
        assertEquals("border", NetflixRuntimeDiscovery.resolvePaletteRole(0x1AFFFFFF));
        assertEquals("border", NetflixRuntimeDiscovery.resolvePaletteRole(0x26FFFFFF));
        assertEquals("border", NetflixRuntimeDiscovery.resolvePaletteRole(0x2FFFFFFF));
        assertEquals("border", NetflixRuntimeDiscovery.resolvePaletteRole(0x33FFFFFF));
        assertEquals("border", NetflixRuntimeDiscovery.resolvePaletteRole(0x4DFFFFFF));
        assertEquals("text_primary", NetflixRuntimeDiscovery.resolvePaletteRole(0xE6FFFFFF));
        assertEquals("text_primary", NetflixRuntimeDiscovery.resolvePaletteRole(0xD9FFFFFF));
        assertEquals("text_primary", NetflixRuntimeDiscovery.resolvePaletteRole(0xCCFFFFFF));
        assertEquals("text_secondary", NetflixRuntimeDiscovery.resolvePaletteRole(0x99FFFFFF));
        assertEquals("text_secondary", NetflixRuntimeDiscovery.resolvePaletteRole(0x7FFFFFFF));
        assertEquals("text_secondary", NetflixRuntimeDiscovery.resolvePaletteRole(0x4DB3B3B3));

        // Low/mid-alpha poster scrims must remain intentionally unmapped.
        assertNull(NetflixRuntimeDiscovery.resolvePaletteRole(0x80000000));
        assertNull(NetflixRuntimeDiscovery.resolvePaletteRole(0x99000000));
        assertNull(NetflixRuntimeDiscovery.resolvePaletteRole(0xB3000000));
    }

    @Test
    public void hawkinsViewColorCrossBindsTokenParameterWhenMultipleSingleArgIntMethodsExist() {
        Method crossBound = NetflixRuntimeDiscovery.resolveHawkinsViewSingleColor(
                AmbiguousHawkinsViewColorFixture.class, SyntheticColorToken.class);
        assertNotNull(crossBound);
        assertEquals("a", crossBound.getName());
        assertEquals(SyntheticColorToken.class, crossBound.getParameterTypes()[0]);

        Method tokenFallback = NetflixRuntimeDiscovery.resolveHawkinsViewSingleColor(
                AmbiguousHawkinsViewColorFixture.class, null);
        assertNotNull(tokenFallback);
        assertEquals("a", tokenFallback.getName());
    }

    @Test
    public void hawkins9961ComposeAndMultiOnlyViewColorContractsRejectInlinedCallers() {
        // Real Hawkins Compose color resolver (9.96.1 o.gfI) vs R8-inlined void Composable callers (o.eIC/o.eJl).
        Method composeColor = NetflixRuntimeDiscovery.resolveHawkinsComposeColorMethod(
                SyntheticHawkinsComposeColor.class);
        assertNotNull(composeColor);
        assertEquals("c", composeColor.getName());
        assertEquals(SyntheticColorToken.class, composeColor.getParameterTypes()[0]);
        assertNull(NetflixRuntimeDiscovery.resolveHawkinsComposeColorMethod(
                InlinedComposeCallerFixture.class));

        // 9.96.1 view color class (o.guM): 1-arg dark helper inlined away, only 3-arg default-args resolver remains.
        assertNull(NetflixRuntimeDiscovery.resolveHawkinsViewSingleColor(
                MultiOnlyHawkinsViewColorFixture.class, SyntheticColorToken.class));
        Method multiOnly = NetflixRuntimeDiscovery.resolveHawkinsViewMultiColor(
                MultiOnlyHawkinsViewColorFixture.class, SyntheticColorToken.class);
        assertNotNull(multiOnly);
        assertEquals("c", multiOnly.getName());
        assertTrue(NetflixRuntimeDiscovery.isHawkinsViewColorResolverClass(
                MultiOnlyHawkinsViewColorFixture.class, SyntheticColorToken.class));

        // 9.93.x view color class (both 1-arg and 3-arg overloads present).
        assertTrue(NetflixRuntimeDiscovery.isHawkinsViewColorResolverClass(
                DualOverloadHawkinsViewColorFixture.class, SyntheticColorToken.class));

        // R8-inlined ViewHolder caller (9.96.1 o.nHj$d) carrying only the error string, no static int resolver.
        assertFalse(NetflixRuntimeDiscovery.isHawkinsViewColorResolverClass(
                InlinedViewHolderCallerFixture.class, SyntheticColorToken.class));
    }

    private interface SyntheticComposer { }

    private enum SyntheticAppearance { DARK, LIGHT }

    private static final class SyntheticColorToken { }

    private static final class SyntheticRgbHelper { }

    private static final class SyntheticHawkinsComposeColor {
        public static long c(SyntheticColorToken token, SyntheticComposer composer) {
            return 0xFFE50914L << 32;
        }
    }

    private static final class InlinedComposeCallerFixture {
        public static void render(String title, SyntheticComposer composer, int flags) {
        }
    }

    private static final class MultiOnlyHawkinsViewColorFixture {
        public static int c(SyntheticColorToken token, SyntheticAppearance appearance, int flags) {
            return 0xFFE50914;
        }
    }

    private static final class DualOverloadHawkinsViewColorFixture {
        public static int a(SyntheticColorToken token) {
            return 0xFFE50914;
        }

        public static int e(SyntheticColorToken token, SyntheticAppearance appearance, int flags) {
            return 0xFFE50914;
        }
    }

    private static final class InlinedViewHolderCallerFixture {
        public static void logError(Throwable error) {
        }

        public void bind(boolean active) {
        }
    }

    private static final class AmbiguousHawkinsViewColorFixture {
        public static int a(SyntheticColorToken token) {
            return 0xFFE50914;
        }

        public static int b(SyntheticRgbHelper rgb) {
            return 0xFF000000;
        }
    }

    private static byte[] buildMinimalAxmlWithRootId(int rootViewId) {
        // String pool: ["id", "FrameLayout"]
        byte[] s0 = encodeUtf8PoolString("id");
        byte[] s1 = encodeUtf8PoolString("FrameLayout");
        int stringsStart = 28 + 8; // header(28) + 2 offsets(8)
        int strBlockLen = (s0.length + s1.length + 3) & ~3;
        int poolChunkSize = stringsStart + strBlockLen;

        ByteBuffer pool = ByteBuffer.allocate(poolChunkSize).order(ByteOrder.LITTLE_ENDIAN);
        pool.putShort((short) 0x0001); // RES_STRING_POOL_TYPE
        pool.putShort((short) 28);
        pool.putInt(poolChunkSize);
        pool.putInt(2); // stringCount
        pool.putInt(0); // styleCount
        pool.putInt(0x00000100); // UTF8_FLAG
        pool.putInt(stringsStart);
        pool.putInt(0); // stylesStart
        pool.putInt(0); // offset 0
        pool.putInt(s0.length); // offset 1
        pool.put(s0);
        pool.put(s1);

        // Resource map chunk: [0x010100d0 (android:id)]
        ByteBuffer resMap = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        resMap.putShort((short) 0x0180); // RES_XML_RESOURCE_MAP_TYPE
        resMap.putShort((short) 8);
        resMap.putInt(12);
        resMap.putInt(0x010100d0);

        // Start element chunk with 1 attribute: android:id = @+id/rootViewId (TYPE_REFERENCE=1)
        int startElemSize = 16 + 20 + 20;
        ByteBuffer startElem = ByteBuffer.allocate(startElemSize).order(ByteOrder.LITTLE_ENDIAN);
        startElem.putShort((short) 0x0102); // RES_XML_START_ELEMENT_TYPE
        startElem.putShort((short) 16);
        startElem.putInt(startElemSize);
        startElem.putInt(1); // line
        startElem.putInt(-1); // comment
        startElem.putInt(-1); // ns
        startElem.putInt(1); // name ("FrameLayout")
        startElem.putShort((short) 20); // attrStart
        startElem.putShort((short) 20); // attrSize
        startElem.putShort((short) 1); // attrCount
        startElem.putShort((short) 0); // idIndex
        startElem.putShort((short) 0); // classIndex
        startElem.putShort((short) 0); // styleIndex
        // Attribute 0
        startElem.putInt(-1); // ns
        startElem.putInt(0); // name ("id" -> resMap[0] == 0x010100d0)
        startElem.putInt(-1); // rawValue
        startElem.putShort((short) 8); // value size
        startElem.put((byte) 0); // res0
        startElem.put((byte) 0x01); // TYPE_REFERENCE
        startElem.putInt(rootViewId);

        int totalSize = 8 + poolChunkSize + 12 + startElemSize;
        ByteArrayOutputStream out = new ByteArrayOutputStream(totalSize);
        ByteBuffer hdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putShort((short) 0x0003); // RES_XML_TYPE
        hdr.putShort((short) 8);
        hdr.putInt(totalSize);
        out.write(hdr.array(), 0, 8);
        out.write(pool.array(), 0, poolChunkSize);
        out.write(resMap.array(), 0, 12);
        out.write(startElem.array(), 0, startElemSize);
        return out.toByteArray();
    }

    private static byte[] encodeUtf8PoolString(String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[2 + utf8.length + 1];
        out[0] = (byte) text.length();
        out[1] = (byte) utf8.length;
        System.arraycopy(utf8, 0, out, 2, utf8.length);
        out[out.length - 1] = 0;
        return out;
    }

    private abstract static class SyntheticElement { }

    private interface SyntheticFilter { }

    private static final class SyntheticRegistry {
        private final Set<String> elementTypes = new HashSet<>();

        boolean skip(SyntheticElement element) {
            return elementTypes.contains(element.toString());
        }

        SyntheticFilter resolve(SyntheticElement element) {
            return null;
        }
    }

    private static final class UnrelatedClassifier {
        boolean skip(SyntheticElement element) {
            return false;
        }
    }

    private static final class NoFilterRegistry {
        private final Set<String> elementTypes = new HashSet<>();

        boolean skip(SyntheticElement element) {
            return elementTypes.contains(element.toString());
        }

        Object resolve(SyntheticElement element) {
            return null;
        }
    }

    private interface SyntheticChildren {
        List<SyntheticElement> children();
    }

    private interface SyntheticContainer extends SyntheticChildren { }

    private interface SyntheticEvents {
        List<String> events();
    }

    private abstract static class SyntheticServerElement
            implements SyntheticContainer, SyntheticEvents { }

    private interface FirstSyntheticChildren {
        List<SyntheticElement> firstChildren();
    }

    private interface SecondSyntheticChildren {
        List<SyntheticElement> secondChildren();
    }

    private abstract static class AmbiguousSyntheticServerElement
            implements FirstSyntheticChildren, SecondSyntheticChildren { }

    @SuppressWarnings("rawtypes")
    private interface RawSyntheticChildrenWithElementMethod {
        List d();

        SyntheticElement c(Object data, Object context);
    }

    private interface RawSyntheticContainerWithElementMethod
            extends RawSyntheticChildrenWithElementMethod { }

    @SuppressWarnings("rawtypes")
    private interface RawSyntheticEvents {
        List n();
    }

    private abstract static class RawSyntheticServerElementWithElementMethod
            implements RawSyntheticContainerWithElementMethod, RawSyntheticEvents { }

    @SuppressWarnings("rawtypes")
    private interface RawSyntheticSharedChildren {
        List d();
    }

    private abstract static class RawSyntheticServerElementSharedOnly
            implements RawSyntheticSharedChildren, RawSyntheticEvents { }

    private abstract static class RawSyntheticCompositeElement
            implements RawSyntheticSharedChildren { }

    @SuppressWarnings("unused")
    private static final class SyntheticSectionData {
        static final class LoggingData {
            final String b = "verticalClipSingleModule";
        }

        final String id = "sec-1";
        final LoggingData a = new LoggingData();
    }

    private static final class UnrelatedLoggingDataA { }

    private static final class UnrelatedLoggingDataB { }

    @Test
    public void pauseAdEventDisambiguatorSelectsSingleCandidate() {
        NetflixRuntimeDiscovery.PauseAdEventCandidate only =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.nkh$V",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "e",
                        false,
                        Collections.emptySet());

        assertEquals("o.nkh$V",
                NetflixRuntimeDiscovery.selectPauseAdEventCandidate(
                        Collections.singletonList(only)));
    }

    @Test
    public void pauseAdEventDisambiguatorPrefersPauseAdsProducerCaller() {
        NetflixRuntimeDiscovery.PauseAdEventCandidate upstream =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oFj$V",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "a",
                        true,
                        Collections.emptySet());
        NetflixRuntimeDiscovery.PauseAdEventCandidate downstream =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oxJ$d",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "c",
                        false,
                        Collections.emptySet());

        assertEquals("o.oFj$V",
                NetflixRuntimeDiscovery.selectPauseAdEventCandidate(
                        java.util.Arrays.asList(downstream, upstream)));
    }

    @Test
    public void pauseAdEventDisambiguatorFallsBackToUpstreamAdapterPattern() {
        NetflixRuntimeDiscovery.PauseAdEventCandidate upstream =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oFj$V",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "a",
                        false,
                        Collections.singleton("o.oxJ$d"));
        NetflixRuntimeDiscovery.PauseAdEventCandidate downstream =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oxJ$d",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "c",
                        false,
                        Collections.emptySet());

        assertEquals("o.oFj$V",
                NetflixRuntimeDiscovery.selectPauseAdEventCandidate(
                        java.util.Arrays.asList(downstream, upstream)));
    }

    @Test
    public void pauseAdEventDisambiguatorFailsClosedWhenAmbiguousOrDownstreamOnly() {
        NetflixRuntimeDiscovery.PauseAdEventCandidate downstreamA =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oxJ$d",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "c",
                        false,
                        Collections.emptySet());
        NetflixRuntimeDiscovery.PauseAdEventCandidate downstreamB =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.orF$c",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "d",
                        false,
                        Collections.emptySet());
        assertNull(NetflixRuntimeDiscovery.selectPauseAdEventCandidate(
                java.util.Arrays.asList(downstreamA, downstreamB)));

        NetflixRuntimeDiscovery.PauseAdEventCandidate ambiguousProducerA =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oFj$V",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "a",
                        true,
                        Collections.emptySet());
        NetflixRuntimeDiscovery.PauseAdEventCandidate ambiguousProducerB =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oxJ$d",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "c",
                        true,
                        Collections.emptySet());
        assertNull(NetflixRuntimeDiscovery.selectPauseAdEventCandidate(
                java.util.Arrays.asList(ambiguousProducerA, ambiguousProducerB)));

        NetflixRuntimeDiscovery.PauseAdEventCandidate cycleA =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oFj$V",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "a",
                        false,
                        Collections.singleton("o.oxJ$d"));
        NetflixRuntimeDiscovery.PauseAdEventCandidate cycleB =
                new NetflixRuntimeDiscovery.PauseAdEventCandidate(
                        "o.oxJ$d",
                        "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData",
                        "c",
                        false,
                        Collections.singleton("o.oFj$V"));
        assertNull(NetflixRuntimeDiscovery.selectPauseAdEventCandidate(
                java.util.Arrays.asList(cycleA, cycleB)));
        assertNull(NetflixRuntimeDiscovery.selectPauseAdEventCandidate(Collections.emptyList()));
    }

    @Test
    public void forcedSubtitleReflectionHelpersMatchUniqueContractsAndFailClosedOnAmbiguity() {
        Field entries = NetflixRuntimeDiscovery.findMetadataEntriesField(
                SyntheticMetadata.class, SyntheticTrackIdMetadata.class);
        assertNotNull(entries);
        assertEquals("entries", entries.getName());
        assertNull(NetflixRuntimeDiscovery.findMetadataEntriesField(
                AmbiguousSyntheticMetadata.class, SyntheticTrackIdMetadata.class));

        Method selectTracks = NetflixRuntimeDiscovery.findUniqueSelectTracksMethod(
                SyntheticNetflixTrackSelector.class, null);
        assertNotNull(selectTracks);
        assertEquals("a", selectTracks.getName());
        assertNotNull(NetflixRuntimeDiscovery.findUniqueSelectTracksMethod(
                SyntheticNetflixTrackSelector.class, "a"));
        assertNull(NetflixRuntimeDiscovery.findUniqueSelectTracksMethod(
                SyntheticNetflixTrackSelector.class, "wrongName"));
        assertNull(NetflixRuntimeDiscovery.findUniqueSelectTracksMethod(
                AmbiguousSyntheticTrackSelector.class, null));

        Method invalidate = NetflixRuntimeDiscovery.findTrackSelectorInvalidateMethod(
                SyntheticTrackSelectorBase.class);
        assertNotNull(invalidate);
        assertEquals("h", invalidate.getName());
        assertNull(NetflixRuntimeDiscovery.findTrackSelectorInvalidateMethod(
                AmbiguousTrackSelectorBase.class));
    }

    private interface SyntheticMetadataEntry { }

    private static class SyntheticTrackIdMetadata implements SyntheticMetadataEntry { }

    @SuppressWarnings("unused")
    private static final class SyntheticMetadata {
        public final long presentationTimeUs = 0L;
        public final SyntheticMetadataEntry[] entries = new SyntheticMetadataEntry[0];
    }

    @SuppressWarnings("unused")
    private static final class AmbiguousSyntheticMetadata {
        public final SyntheticMetadataEntry[] a = new SyntheticMetadataEntry[0];
        public final SyntheticMetadataEntry[] b = new SyntheticMetadataEntry[0];
    }

    @SuppressWarnings("unused")
    private abstract static class SyntheticTrackSelectorBase {
        public final void h() { }

        public void release() { }

        public static void staticHelper() { }
    }

    @SuppressWarnings("unused")
    private abstract static class AmbiguousTrackSelectorBase {
        public final void h() { }

        public final void j() { }
    }

    private abstract static class SyntheticMappingTrackSelector extends SyntheticTrackSelectorBase { }

    @SuppressWarnings("unused")
    private static final class SyntheticNetflixTrackSelector extends SyntheticMappingTrackSelector {
        public android.util.Pair<Object[], Object[]> a(Object info) {
            return null;
        }

        public static android.util.Pair<Object[], Object[]> ignoredStatic() {
            return null;
        }
    }

    @SuppressWarnings("unused")
    private static final class AmbiguousSyntheticTrackSelector extends SyntheticMappingTrackSelector {
        public android.util.Pair<Object[], Object[]> a() {
            return null;
        }

        public android.util.Pair<Object[], Object[]> b() {
            return null;
        }
    }

    @SuppressWarnings("unused")
    private static final class AmbiguousSectionData {
        final UnrelatedLoggingDataA a = new UnrelatedLoggingDataA();
        final UnrelatedLoggingDataB b = new UnrelatedLoggingDataB();
    }
}
