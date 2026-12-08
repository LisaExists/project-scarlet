package dev.projectscarlet.hooks;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Central registry of built-in and hot-importable Netflix build mapping profiles.
 *
 * <p>Identifies installed Netflix APK builds strictly by SHA-256 of {@code classes4.dex}.
 * Unknown builds fail closed ({@link Status#UNSUPPORTED_BUILD}) unless a matching, validated
 * custom mapping JSON profile is supplied via Remote Preferences.
 *
 * <p>Contains zero Android framework or {@code libxposed} dependencies so pure JDK 17 JVM
 * unit tests and the Manager app can call every method directly.
 */
public final class NetflixBuildRegistry {
    public static final String NETFLIX_993_VERSION_NAME = "9.93.0";
    public static final long NETFLIX_993_VERSION_CODE = 74889L;
    public static final String NETFLIX_993_CLASSES4_SHA256 =
            "46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76";
    public static final int NETFLIX_993_PLAYER_ROOT_VIEW_ID = 0x7f0b00a8;

    private static final List<NetflixMappingProfile> BUILTIN_PROFILES =
            buildBuiltInProfiles();

    private NetflixBuildRegistry() {
        throw new AssertionError("No instances");
    }

    /** Returns the unmodifiable list of built-in verified Netflix mapping profiles. */
    public static List<NetflixMappingProfile> getBuiltInProfiles() {
        return BUILTIN_PROFILES;
    }

    /** Returns the default (newest) built-in verified mapping profile. */
    public static NetflixMappingProfile getDefaultBuiltInProfile() {
        return BUILTIN_PROFILES.get(0);
    }

    /** Validates a candidate custom mapping JSON string (used by Manager import UI). */
    public static NetflixMappingProfile.ParseResult validateCustomMappingJson(String json) {
        return NetflixMappingProfile.parseJson(json);
    }

    /**
     * Computes the lowercase 64-character SHA-256 hex digest of {@code classes4.dex} inside
     * {@code apkPath}, or returns {@code null} if the APK cannot be read or lacks {@code classes4.dex}.
     */
    public static String computeClasses4Sha256(String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) {
            return null;
        }
        try (ZipFile apk = new ZipFile(apkPath)) {
            ZipEntry dex = apk.getEntry("classes4.dex");
            if (dex == null) {
                return null;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = apk.getInputStream(dex)) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return toHex(digest.digest());
        } catch (Throwable error) {
            return null;
        }
    }

    /**
     * Resolves a {@link NetflixMappingProfile} for a known {@code classes4.dex} SHA-256 hash.
     *
     * <p>Resolution order:
     * <ol>
     *   <li>Custom mapping JSON (if non-empty, valid Schema v1, and its {@code classes4Sha256}
     *       matches {@code classes4Sha256}) -> {@link Status#MATCHED_CUSTOM}.</li>
     *   <li>Built-in profiles matching {@code classes4Sha256} -> {@link Status#MATCHED_BUILTIN}.</li>
     *   <li>Fail closed -> {@link Status#UNSUPPORTED_BUILD} with {@code profile == null}.</li>
     * </ol>
     */
    public static Resolution resolveForHash(String classes4Sha256, String customMappingJson) {
        String normalizedHash = NetflixMappingProfile.normalizeSha256(classes4Sha256);
        boolean validHash = NetflixMappingProfile.isValidSha256Hex(normalizedHash);
        String reportedHash = validHash ? normalizedHash : null;

        String customError = null;
        boolean hasCustom = customMappingJson != null && !customMappingJson.trim().isEmpty();
        if (hasCustom) {
            NetflixMappingProfile.ParseResult parsed =
                    NetflixMappingProfile.parseJson(customMappingJson);
            if (parsed.isValid()) {
                if (validHash && parsed.profile.classes4Sha256.equals(normalizedHash)) {
                    return new Resolution(Status.MATCHED_CUSTOM, parsed.profile, normalizedHash, null);
                }
                customError = "Custom mapping targets Netflix " + parsed.profile.versionName
                        + " (" + parsed.profile.shortSha256()
                        + "), which does not match the installed build.";
            } else {
                customError = parsed.error;
            }
        }

        if (validHash) {
            for (NetflixMappingProfile builtIn : BUILTIN_PROFILES) {
                if (builtIn.classes4Sha256.equals(normalizedHash)) {
                    return new Resolution(Status.MATCHED_BUILTIN, builtIn, normalizedHash, null);
                }
            }
        }

        return new Resolution(Status.UNSUPPORTED_BUILD, null, reportedHash, customError);
    }

    /** Computes the APK's {@code classes4.dex} SHA-256 and delegates to {@link #resolveForHash}. */
    public static Resolution resolveForApk(String apkPath, String customMappingJson) {
        String sha256 = computeClasses4Sha256(apkPath);
        return resolveForHash(sha256, customMappingJson);
    }

    private static String toHex(byte[] bytes) {
        final char[] hex = "0123456789abcdef".toCharArray();
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            chars[i * 2] = hex[value >>> 4];
            chars[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(chars);
    }

    // BEGIN GENERATED BUILT-IN PROFILES
    private static List<NetflixMappingProfile> buildBuiltInProfiles() {
        List<NetflixMappingProfile> profiles = new ArrayList<>(5);
        profiles.add(buildNetflix_9_95_0_74917Profile());
        profiles.add(buildNetflix_9_95_0_74836Profile());
        profiles.add(buildNetflix_9_94_0_74897Profile());
        profiles.add(buildNetflix_9_94_0_74816Profile());
        profiles.add(buildNetflix_9_93_0_74889Profile());
        return Collections.unmodifiableList(profiles);
    }

    // Generated from mappings/netflix-9.95.0-74917.json
    private static NetflixMappingProfile buildNetflix_9_95_0_74917Profile() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, "o.kKu");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, "o.kKp");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS, "o.kKs");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, "o.oyU$U");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, "o.ovD");
        symbols.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, "o.kKm");
        symbols.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, "o.kKk");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, "o.giC");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, "o.giE");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS, "o.gxJ");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, "c");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS, "o.giJ");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, "o.gjh");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, "o.gxK");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS, "o.baY");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS, "o.bcy");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD, "h");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS, "o.bck");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS, "o.bfr");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, "o.aBE");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, "o.aBD");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, "o.Zc");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD, "e");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, "o.Zg");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, "o.IL");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, "o.IE");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, "o.IJ");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, "o.Qg$f");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, "o.RF");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, "o.RK");
        symbols.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, "o.cgE");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS, "o.egz");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS, "o.egD");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS, "o.hNf");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS, "o.hMY");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, "o.hMH");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS, "o.hMK");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS, "o.hNQ");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, "o.hNo");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS, "o.hNb");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, "com.netflix.mediaclient.ui.player.PlayerActivity");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, "o.ouR");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, "o.nkp");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, "o.kgz");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS, "o.kgI");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS, "o.lzP");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD, "j");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD, "h");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, "o.lzp");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS, "o.lHi");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, "o.ivs");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD, "d");
        symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, "o.mYd");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, "o.naC");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, "o.psW");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, "o.pru");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, "o.nbC");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, "o.kqd");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, "o.oIQ");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, "o.oIS");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD, "p");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD, "n");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_UI_STATE_CLASS, "o.oJk");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS, "o.oJi");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS, "o.poT");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS, "o.oIE");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS, "o.oIN");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS, "o.oyU$z");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_STARTED_EVENT_CLASS, "o.oyU$af");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS, "o.oJm$h");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS, "o.oJm$d");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS, "o.oJm$f$e");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS, "o.oFx$i$a");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS, "o.oFx$e$a");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS, "o.oFx$f$e$c");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS, "o.oFx$f$e$j");

        Map<Integer, String> colors = buildNetflix_9_95_0_74917ColorRoles();

        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.95.0",
                74917L,
                "c298d15c8256757d0db3875e466c3836e3ab3157b441a3ece435b14b0f21216b",
                symbols,
                0x7f0b00a8,
                colors,
                true
        );
    }

    private static Map<Integer, String> buildNetflix_9_95_0_74917ColorRoles() {
        Map<Integer, String> colors = new LinkedHashMap<>();
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT,
                0x7f06003e, 0x7f060065, 0x7f0602cf, 0x7f0604e7, 0x7f0609aa, 0x7f0609ab,
                0x7f0609cd, 0x7f0609dc, 0x7f0609ed
        );
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT_PRESSED,
                0x7f0603ea, 0x7f0604a9, 0x7f06096d, 0x7f0609ce
        );
        putColors(colors, NetflixMappingProfile.ROLE_BACKGROUND_BLACK,
                0x7f060023, 0x7f060024, 0x7f060033, 0x7f060064, 0x7f060088, 0x7f060089,
                0x7f06008a, 0x7f060123, 0x7f060124, 0x7f0602c2, 0x7f0602c8, 0x7f0604d5,
                0x7f060926, 0x7f060981, 0x7f0609c1, 0x7f0609e4, 0x7f0609f4, 0x7f060a1a
        );
        putColors(colors, NetflixMappingProfile.ROLE_NAV_BAR,
                0x7f06001c, 0x7f060039, 0x7f060091
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_LOW,
                0x7f0600c7, 0x7f0604df, 0x7f0604f3, 0x7f0605fe, 0x7f060993, 0x7f0609e0,
                0x7f060a1b
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE,
                0x7f06003c, 0x7f060082, 0x7f0600c8, 0x7f0602ef, 0x7f0602f0, 0x7f0604e1,
                0x7f0605f1, 0x7f0605f9, 0x7f0608c6, 0x7f060915, 0x7f060916, 0x7f06097e,
                0x7f0609d0
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_HIGH,
                0x7f060020, 0x7f060022, 0x7f060027, 0x7f060029, 0x7f060038, 0x7f060050,
                0x7f06007b, 0x7f0600a8, 0x7f0600b3, 0x7f0600b5, 0x7f0600c9, 0x7f0600ca,
                0x7f0600cb, 0x7f0600cc, 0x7f0602eb, 0x7f0605f5, 0x7f0608c4, 0x7f0608c5,
                0x7f060996, 0x7f06099b, 0x7f0609ad, 0x7f0609b2, 0x7f0609cf, 0x7f0609d1,
                0x7f0609d2, 0x7f0609de
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_PRIMARY,
                0x7f06001f, 0x7f060025, 0x7f060026, 0x7f060040, 0x7f06004b, 0x7f060051,
                0x7f06006c, 0x7f060078, 0x7f060079, 0x7f060087, 0x7f06008b, 0x7f0600ae,
                0x7f0600d4, 0x7f0601b9, 0x7f06026d, 0x7f0602bf, 0x7f0604d8, 0x7f0604e2,
                0x7f06059f, 0x7f0605a0, 0x7f0605f2, 0x7f0605f4, 0x7f0605f6, 0x7f0605f7,
                0x7f0605fc, 0x7f0605fd, 0x7f0605ff, 0x7f06091f, 0x7f060927, 0x7f06092c,
                0x7f060980, 0x7f060982, 0x7f060992, 0x7f06099d, 0x7f0609a6, 0x7f0609d4,
                0x7f0609d5, 0x7f0609df, 0x7f0609e3, 0x7f0609e5, 0x7f0609eb, 0x7f0609ee,
                0x7f060a1d, 0x7f060a22
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_SECONDARY,
                0x7f060021, 0x7f060069, 0x7f06007a, 0x7f0600ad, 0x7f0600c6, 0x7f0600cd,
                0x7f0600ce, 0x7f0600cf, 0x7f0600d0, 0x7f0600d1, 0x7f0600d2, 0x7f0600d3,
                0x7f060271, 0x7f0602d1, 0x7f0605ea, 0x7f0605f0, 0x7f0605f8, 0x7f06091b,
                0x7f06091c, 0x7f060986, 0x7f060987, 0x7f060994, 0x7f060995, 0x7f060997,
                0x7f06099c, 0x7f0609a5, 0x7f0609b4, 0x7f0609b6, 0x7f0609c2, 0x7f0609c3,
                0x7f0609dd, 0x7f0609e1, 0x7f0609e2, 0x7f0609e6, 0x7f0609ef, 0x7f060a0f,
                0x7f060a20, 0x7f060a21
        );
        return colors;
    }

    // Generated from mappings/netflix-9.95.0-74836.json
    private static NetflixMappingProfile buildNetflix_9_95_0_74836Profile() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, "o.kJV");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, "o.kJQ");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS, "o.kJT");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, "o.oyw$X");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, "o.ove");
        symbols.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, "o.kJS");
        symbols.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, "o.kJP");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, "o.giH");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, "o.giG");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS, "o.gxj");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, "b");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, "e");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS, "o.giO");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, "o.gjk");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, "o.gxl");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS, "o.baY");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS, "o.bcy");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD, "j");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS, "o.bco");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS, "o.bfo");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, "o.aBF");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, "o.aBB");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, "o.Zb");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, "o.Zk");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, "o.IL");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, "o.IH");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, "o.IK");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, "o.Qh$g");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, "o.RF");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, "o.RJ");
        symbols.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, "o.cgG");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS, "o.egD");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS, "o.egM");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD, "d");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS, "o.hMD");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS, "o.hMF");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, "o.hMk");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS, "o.hMl");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS, "o.hNr");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, "o.hMQ");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS, "o.hME");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, "com.netflix.mediaclient.ui.player.PlayerActivity");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, "o.ous");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, "o.njU");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, "o.kgc");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS, "o.kgf");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS, "o.lzn");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD, "i");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD, "f");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, "o.lyS");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS, "o.lGK");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, "o.iuV");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD, "e");
        symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, "o.mXD");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, "o.naa");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, "o.psx");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, "o.pqV");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, "o.nbg");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, "o.kpG");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, "o.oIs");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, "o.oIu");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD, "t");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD, "n");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_UI_STATE_CLASS, "o.oIO");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS, "o.oIL");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS, "o.pov");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS, "o.oIe");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS, "o.oIn");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS, "o.oyw$A");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_STARTED_EVENT_CLASS, "o.oyw$ag");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS, "o.oIP$g");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS, "o.oIP$a");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS, "o.oIP$f$c");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS, "o.oFh$j$b");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS, "o.oFh$a$e");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS, "o.oFh$h$d$a");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS, "o.oFh$h$d$g");

        Map<Integer, String> colors = buildNetflix_9_95_0_74836ColorRoles();

        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.95.0",
                74836L,
                "c286f677438e9ca0f810cf5ea7d2610923bd72b114374f12b2948ee3f2018009",
                symbols,
                0x7f0b00a8,
                colors,
                true
        );
    }

    private static Map<Integer, String> buildNetflix_9_95_0_74836ColorRoles() {
        Map<Integer, String> colors = new LinkedHashMap<>();
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT,
                0x7f06003e, 0x7f060065, 0x7f0602cf, 0x7f0604e7, 0x7f0609aa, 0x7f0609ab,
                0x7f0609cd, 0x7f0609dc, 0x7f0609ed
        );
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT_PRESSED,
                0x7f0603ea, 0x7f0604a9, 0x7f06096d, 0x7f0609ce
        );
        putColors(colors, NetflixMappingProfile.ROLE_BACKGROUND_BLACK,
                0x7f060023, 0x7f060024, 0x7f060033, 0x7f060064, 0x7f060088, 0x7f060089,
                0x7f06008a, 0x7f060123, 0x7f060124, 0x7f0602c2, 0x7f0602c8, 0x7f0604d5,
                0x7f060926, 0x7f060981, 0x7f0609c1, 0x7f0609e4, 0x7f0609f4, 0x7f060a1a
        );
        putColors(colors, NetflixMappingProfile.ROLE_NAV_BAR,
                0x7f06001c, 0x7f060039, 0x7f060091
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_LOW,
                0x7f0600c7, 0x7f0604df, 0x7f0604f3, 0x7f0605fe, 0x7f060993, 0x7f0609e0,
                0x7f060a1b
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE,
                0x7f06003c, 0x7f060082, 0x7f0600c8, 0x7f0602ef, 0x7f0602f0, 0x7f0604e1,
                0x7f0605f1, 0x7f0605f9, 0x7f0608c6, 0x7f060915, 0x7f060916, 0x7f06097e,
                0x7f0609d0
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_HIGH,
                0x7f060020, 0x7f060022, 0x7f060027, 0x7f060029, 0x7f060038, 0x7f060050,
                0x7f06007b, 0x7f0600a8, 0x7f0600b3, 0x7f0600b5, 0x7f0600c9, 0x7f0600ca,
                0x7f0600cb, 0x7f0600cc, 0x7f0602eb, 0x7f0605f5, 0x7f0608c4, 0x7f0608c5,
                0x7f060996, 0x7f06099b, 0x7f0609ad, 0x7f0609b2, 0x7f0609cf, 0x7f0609d1,
                0x7f0609d2, 0x7f0609de
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_PRIMARY,
                0x7f06001f, 0x7f060025, 0x7f060026, 0x7f060040, 0x7f06004b, 0x7f060051,
                0x7f06006c, 0x7f060078, 0x7f060079, 0x7f060087, 0x7f06008b, 0x7f0600ae,
                0x7f0600d4, 0x7f0601b9, 0x7f06026d, 0x7f0602bf, 0x7f0604d8, 0x7f0604e2,
                0x7f06059f, 0x7f0605a0, 0x7f0605f2, 0x7f0605f4, 0x7f0605f6, 0x7f0605f7,
                0x7f0605fc, 0x7f0605fd, 0x7f0605ff, 0x7f06091f, 0x7f060927, 0x7f06092c,
                0x7f060980, 0x7f060982, 0x7f060992, 0x7f06099d, 0x7f0609a6, 0x7f0609d4,
                0x7f0609d5, 0x7f0609df, 0x7f0609e3, 0x7f0609e5, 0x7f0609eb, 0x7f0609ee,
                0x7f060a1d, 0x7f060a22
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_SECONDARY,
                0x7f060021, 0x7f060069, 0x7f06007a, 0x7f0600ad, 0x7f0600c6, 0x7f0600cd,
                0x7f0600ce, 0x7f0600cf, 0x7f0600d0, 0x7f0600d1, 0x7f0600d2, 0x7f0600d3,
                0x7f060271, 0x7f0602d1, 0x7f0605ea, 0x7f0605f0, 0x7f0605f8, 0x7f06091b,
                0x7f06091c, 0x7f060986, 0x7f060987, 0x7f060994, 0x7f060995, 0x7f060997,
                0x7f06099c, 0x7f0609a5, 0x7f0609b4, 0x7f0609b6, 0x7f0609c2, 0x7f0609c3,
                0x7f0609dd, 0x7f0609e1, 0x7f0609e2, 0x7f0609e6, 0x7f0609ef, 0x7f060a0f,
                0x7f060a20, 0x7f060a21
        );
        return colors;
    }

    // Generated from mappings/netflix-9.94.0-74897.json
    private static NetflixMappingProfile buildNetflix_9_94_0_74897Profile() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, "o.kCt");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, "o.kCo");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS, "o.kCn");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, "o.ope$T");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, "o.oma");
        symbols.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, "o.kCm");
        symbols.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, "o.kCl");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, "o.gcP");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, "o.gcN");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS, "o.grU");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, "b");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, "e");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS, "o.gcV");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, "o.gdu");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, "o.grW");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS, "o.aZv");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS, "o.baS");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD, "f");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS, "o.baL");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS, "o.bdQ");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, "o.aAh");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, "o.aAc");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, "o.XB");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, "o.XG");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, "o.Hm");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, "o.Hi");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, "o.Hq");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, "o.OH$f");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, "o.Qi");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, "o.Qj");
        symbols.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, "o.cbo");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS, "o.eaW");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS, "o.ebd");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD, "e");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD, "d");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS, "o.hGk");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS, "o.hGo");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, "o.hFQ");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS, "o.hFR");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS, "o.hGY");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, "o.hGA");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS, "o.hGn");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, "com.netflix.mediaclient.ui.player.PlayerActivity");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, "o.oll");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, "o.ncg");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, "o.jZd");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS, "o.jZe");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS, "o.lrC");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD, "i");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD, "j");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, "o.lqZ");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS, "o.lyW");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, "o.iok");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, "e");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, "o.mPW");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, "o.mSw");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, "o.pit");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, "o.pgU");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, "o.mTx");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, "o.kip");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, "o.oyQ");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, "o.oyO");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD, "p");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD, "n");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_UI_STATE_CLASS, "o.ozg");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS, "o.ozi");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS, "o.pew");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS, "o.oyE");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS, "o.oyP");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS, "o.ope$C");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_STARTED_EVENT_CLASS, "o.ope$ag");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS, "o.ozj$i");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS, "o.ozj$e");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS, "o.ozj$g$e");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS, "o.ovx$f$d");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS, "o.ovx$c$a");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS, "o.ovx$h$b$b");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS, "o.ovx$h$b$i");

        Map<Integer, String> colors = buildNetflix_9_94_0_74897ColorRoles();

        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.94.0",
                74897L,
                "22bb9188a9859c7fad9e83c0e1014b02ce03ea7a05c1b327ca901195df5a2683",
                symbols,
                0x7f0b00a8,
                colors,
                true
        );
    }

    private static Map<Integer, String> buildNetflix_9_94_0_74897ColorRoles() {
        Map<Integer, String> colors = new LinkedHashMap<>();
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT,
                0x7f06003e, 0x7f060065, 0x7f0602d2, 0x7f0604ea, 0x7f0609ad, 0x7f0609ae,
                0x7f0609d0, 0x7f0609df, 0x7f0609f0
        );
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT_PRESSED,
                0x7f0603ed, 0x7f0604ac, 0x7f060970, 0x7f0609d1
        );
        putColors(colors, NetflixMappingProfile.ROLE_BACKGROUND_BLACK,
                0x7f060023, 0x7f060024, 0x7f060033, 0x7f060064, 0x7f060088, 0x7f060089,
                0x7f06008a, 0x7f060126, 0x7f060127, 0x7f0602c5, 0x7f0602cb, 0x7f0604d8,
                0x7f060929, 0x7f060984, 0x7f0609c4, 0x7f0609e7, 0x7f0609f7, 0x7f060a1d
        );
        putColors(colors, NetflixMappingProfile.ROLE_NAV_BAR,
                0x7f06001c, 0x7f060039, 0x7f060091
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_LOW,
                0x7f0600ca, 0x7f0604e2, 0x7f0604f6, 0x7f060601, 0x7f060996, 0x7f0609e3,
                0x7f060a1e
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE,
                0x7f06003c, 0x7f060082, 0x7f0600cb, 0x7f0602f2, 0x7f0602f3, 0x7f0604e4,
                0x7f0605f4, 0x7f0605fc, 0x7f0608c9, 0x7f060918, 0x7f060919, 0x7f060981,
                0x7f0609d3
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_HIGH,
                0x7f060020, 0x7f060022, 0x7f060027, 0x7f060029, 0x7f060038, 0x7f060050,
                0x7f06007b, 0x7f0600a8, 0x7f0600b3, 0x7f0600b5, 0x7f0600cc, 0x7f0600cd,
                0x7f0600ce, 0x7f0600cf, 0x7f0602ee, 0x7f0605f8, 0x7f0608c7, 0x7f0608c8,
                0x7f060999, 0x7f06099e, 0x7f0609b0, 0x7f0609b5, 0x7f0609d2, 0x7f0609d4,
                0x7f0609d5, 0x7f0609e1
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_PRIMARY,
                0x7f06001f, 0x7f060025, 0x7f060026, 0x7f060040, 0x7f06004b, 0x7f060051,
                0x7f06006c, 0x7f060078, 0x7f060079, 0x7f060087, 0x7f06008b, 0x7f0600ae,
                0x7f0600d7, 0x7f0601bc, 0x7f060270, 0x7f0602c2, 0x7f0604db, 0x7f0604e5,
                0x7f0605a2, 0x7f0605a3, 0x7f0605f5, 0x7f0605f7, 0x7f0605f9, 0x7f0605fa,
                0x7f0605ff, 0x7f060600, 0x7f060602, 0x7f060922, 0x7f06092a, 0x7f06092f,
                0x7f060983, 0x7f060985, 0x7f060995, 0x7f0609a0, 0x7f0609a9, 0x7f0609d7,
                0x7f0609d8, 0x7f0609e2, 0x7f0609e6, 0x7f0609e8, 0x7f0609ee, 0x7f0609f1,
                0x7f060a20, 0x7f060a25
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_SECONDARY,
                0x7f060021, 0x7f060069, 0x7f06007a, 0x7f0600ad, 0x7f0600c9, 0x7f0600d0,
                0x7f0600d1, 0x7f0600d2, 0x7f0600d3, 0x7f0600d4, 0x7f0600d5, 0x7f0600d6,
                0x7f060274, 0x7f0602d4, 0x7f0605ed, 0x7f0605f3, 0x7f0605fb, 0x7f06091e,
                0x7f06091f, 0x7f060989, 0x7f06098a, 0x7f060997, 0x7f060998, 0x7f06099a,
                0x7f06099f, 0x7f0609a8, 0x7f0609b7, 0x7f0609b9, 0x7f0609c5, 0x7f0609c6,
                0x7f0609e0, 0x7f0609e4, 0x7f0609e5, 0x7f0609e9, 0x7f0609f2, 0x7f060a12,
                0x7f060a23, 0x7f060a24
        );
        return colors;
    }

    // Generated from mappings/netflix-9.94.0-74816.json
    private static NetflixMappingProfile buildNetflix_9_94_0_74816Profile() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, "o.kCu");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, "o.kCm");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS, "o.kCo");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, "o.ope$W");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, "o.oma");
        symbols.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, "o.kCp");
        symbols.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, "o.kCn");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, "o.gcN");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, "o.gcP");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS, "o.grS");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, "d");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, "b");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS, "o.gcU");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, "o.gdv");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, "o.grT");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS, "o.aZz");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS, "o.baW");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD, "j");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS, "o.baL");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS, "o.bdN");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, "o.aAh");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, "o.aAb");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, "o.XD");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, "o.XG");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, "o.Hq");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, "o.Hi");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, "o.Hp");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, "o.OL$g");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, "o.Qi");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, "o.Qk");
        symbols.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, "o.cbq");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS, "o.eaZ");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS, "o.ebf");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS, "o.hGm");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS, "o.hGo");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, "o.hFS");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS, "o.hFY");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS, "o.hHb");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, "o.hGz");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS, "o.hGk");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, "com.netflix.mediaclient.ui.player.PlayerActivity");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, "o.oli");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, "o.ncj");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, "o.jZd");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS, "o.jZe");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS, "o.lrz");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD, "j");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD, "f");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, "o.lrb");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS, "o.lyU");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, "o.ioi");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD, "e");
        symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, "o.mPZ");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, "o.mSw");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, "o.piq");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, "o.pgT");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, "o.mTw");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, "o.kip");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, "o.oyQ");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, "o.oyS");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD, "s");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD, "m");

        Map<Integer, String> colors = buildNetflix_9_94_0_74816ColorRoles();

        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.94.0",
                74816L,
                "c6f42d6ed23dc85ab0435a197be85177750335349c508a497d6aa741700fed6a",
                symbols,
                0x7f0b00a8,
                colors,
                true
        );
    }

    private static Map<Integer, String> buildNetflix_9_94_0_74816ColorRoles() {
        Map<Integer, String> colors = new LinkedHashMap<>();
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT,
                0x7f06003e, 0x7f060065, 0x7f0602d2, 0x7f0604ea, 0x7f0609ad, 0x7f0609ae,
                0x7f0609d0, 0x7f0609df, 0x7f0609f0
        );
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT_PRESSED,
                0x7f0603ed, 0x7f0604ac, 0x7f060970, 0x7f0609d1
        );
        putColors(colors, NetflixMappingProfile.ROLE_BACKGROUND_BLACK,
                0x7f060023, 0x7f060024, 0x7f060033, 0x7f060064, 0x7f060088, 0x7f060089,
                0x7f06008a, 0x7f060126, 0x7f060127, 0x7f0602c5, 0x7f0602cb, 0x7f0604d8,
                0x7f060929, 0x7f060984, 0x7f0609c4, 0x7f0609e7, 0x7f0609f7, 0x7f060a1d
        );
        putColors(colors, NetflixMappingProfile.ROLE_NAV_BAR,
                0x7f06001c, 0x7f060039, 0x7f060091
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_LOW,
                0x7f0600ca, 0x7f0604e2, 0x7f0604f6, 0x7f060601, 0x7f060996, 0x7f0609e3,
                0x7f060a1e
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE,
                0x7f06003c, 0x7f060082, 0x7f0600cb, 0x7f0602f2, 0x7f0602f3, 0x7f0604e4,
                0x7f0605f4, 0x7f0605fc, 0x7f0608c9, 0x7f060918, 0x7f060919, 0x7f060981,
                0x7f0609d3
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_HIGH,
                0x7f060020, 0x7f060022, 0x7f060027, 0x7f060029, 0x7f060038, 0x7f060050,
                0x7f06007b, 0x7f0600a8, 0x7f0600b3, 0x7f0600b5, 0x7f0600cc, 0x7f0600cd,
                0x7f0600ce, 0x7f0600cf, 0x7f0602ee, 0x7f0605f8, 0x7f0608c7, 0x7f0608c8,
                0x7f060999, 0x7f06099e, 0x7f0609b0, 0x7f0609b5, 0x7f0609d2, 0x7f0609d4,
                0x7f0609d5, 0x7f0609e1
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_PRIMARY,
                0x7f06001f, 0x7f060025, 0x7f060026, 0x7f060040, 0x7f06004b, 0x7f060051,
                0x7f06006c, 0x7f060078, 0x7f060079, 0x7f060087, 0x7f06008b, 0x7f0600ae,
                0x7f0600d7, 0x7f0601bc, 0x7f060270, 0x7f0602c2, 0x7f0604db, 0x7f0604e5,
                0x7f0605a2, 0x7f0605a3, 0x7f0605f5, 0x7f0605f7, 0x7f0605f9, 0x7f0605fa,
                0x7f0605ff, 0x7f060600, 0x7f060602, 0x7f060922, 0x7f06092a, 0x7f06092f,
                0x7f060983, 0x7f060985, 0x7f060995, 0x7f0609a0, 0x7f0609a9, 0x7f0609d7,
                0x7f0609d8, 0x7f0609e2, 0x7f0609e6, 0x7f0609e8, 0x7f0609ee, 0x7f0609f1,
                0x7f060a20, 0x7f060a25
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_SECONDARY,
                0x7f060021, 0x7f060069, 0x7f06007a, 0x7f0600ad, 0x7f0600c9, 0x7f0600d0,
                0x7f0600d1, 0x7f0600d2, 0x7f0600d3, 0x7f0600d4, 0x7f0600d5, 0x7f0600d6,
                0x7f060274, 0x7f0602d4, 0x7f0605ed, 0x7f0605f3, 0x7f0605fb, 0x7f06091e,
                0x7f06091f, 0x7f060989, 0x7f06098a, 0x7f060997, 0x7f060998, 0x7f06099a,
                0x7f06099f, 0x7f0609a8, 0x7f0609b7, 0x7f0609b9, 0x7f0609c5, 0x7f0609c6,
                0x7f0609e0, 0x7f0609e4, 0x7f0609e5, 0x7f0609e9, 0x7f0609f2, 0x7f060a12,
                0x7f060a23, 0x7f060a24
        );
        return colors;
    }

    // Generated from mappings/netflix-9.93.0-74889.json
    private static NetflixMappingProfile buildNetflix_9_93_0_74889Profile() {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS, "o.jHW");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS, "o.jHR");
        symbols.put(NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS, "o.jHQ");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS, "o.nkh$V");
        symbols.put(NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS, "o.nkc");
        symbols.put(NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS, "o.jHS");
        symbols.put(NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS, "o.jHP");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS, "o.fDg");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS, "o.fDf");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS, "o.fRG");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI, "e");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS, "o.fDl");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS, "o.fDL");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS, "o.fRJ");
        symbols.put(NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS, "o.aXn");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD, "c");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS, "o.aYK");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD, "g");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS, "o.aYy");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS, "o.bby");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS, "o.ayz");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD, "d");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS, "o.ayw");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS, "o.Wr");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS, "o.Wx");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS, "o.Gl");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS, "o.Ge");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS, "o.Gj");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS, "o.NA$i");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS, "o.OT");
        symbols.put(NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS, "o.Pa");
        symbols.put(NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS, "o.bXm");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS, "o.dSJ");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS, "o.dSM");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD, "b");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD, "a");
        symbols.put(NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS, "o.gTY");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS, "o.gTZ");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS, "o.gTG");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS, "o.gTJ");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS, "o.gUO");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS, "o.gUi");
        symbols.put(NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS, "o.gTW");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS, "com.netflix.mediaclient.ui.player.PlayerActivity");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS, "o.ngu");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS, "o.mao");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS, "o.jfT");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS, "o.jfX");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS, "o.ksO");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD, "j");
        symbols.put(NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD, "i");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE, "o.kso");
        symbols.put(NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS, "o.kzT");
        symbols.put(NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS, "o.hAU");
        symbols.put(NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD, "d");
        symbols.put(NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD, "c");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS, "o.lOG");
        symbols.put(NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS, "o.lRb");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_GAMES_CLASS, "o.loo");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS, "o.ocv");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS, "o.oaU");
        symbols.put(NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD, "a");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS, "o.lRY");
        symbols.put(NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD, "e");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS, "o.joN");
        symbols.put(NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS, "o.ntF");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD, "b");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS, "o.ntD");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD, "t");
        symbols.put(NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD, "k");

        Map<Integer, String> colors = buildNetflix_9_93_0_74889ColorRoles();

        return new NetflixMappingProfile(
                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,
                "9.93.0",
                74889L,
                "46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76",
                symbols,
                0x7f0b00a8,
                colors,
                true
        );
    }

    private static Map<Integer, String> buildNetflix_9_93_0_74889ColorRoles() {
        Map<Integer, String> colors = new LinkedHashMap<>();
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT,
                0x7f06003e, 0x7f060065, 0x7f0602d4, 0x7f0604ec, 0x7f0609af, 0x7f0609b0,
                0x7f0609d2, 0x7f0609e1, 0x7f0609f2
        );
        putColors(colors, NetflixMappingProfile.ROLE_ACCENT_PRESSED,
                0x7f0603ef, 0x7f0604ae, 0x7f060972, 0x7f0609d3
        );
        putColors(colors, NetflixMappingProfile.ROLE_BACKGROUND_BLACK,
                0x7f060023, 0x7f060024, 0x7f060033, 0x7f060064, 0x7f060088, 0x7f060089,
                0x7f06008a, 0x7f060126, 0x7f060127, 0x7f0602c7, 0x7f0602cd, 0x7f0604da,
                0x7f06092b, 0x7f060986, 0x7f0609c6, 0x7f0609e9, 0x7f0609f9, 0x7f060a1f
        );
        putColors(colors, NetflixMappingProfile.ROLE_NAV_BAR,
                0x7f06001c, 0x7f060039, 0x7f060091
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_LOW,
                0x7f0600ca, 0x7f0604e4, 0x7f0604f8, 0x7f060603, 0x7f060998, 0x7f0609e5,
                0x7f060a20
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE,
                0x7f06003c, 0x7f060082, 0x7f0600cb, 0x7f0602f4, 0x7f0602f5, 0x7f0604d4,
                0x7f0604e6, 0x7f0605f6, 0x7f0605fe, 0x7f0608cb, 0x7f06091a, 0x7f06091b,
                0x7f060983, 0x7f0609d5
        );
        putColors(colors, NetflixMappingProfile.ROLE_SURFACE_HIGH,
                0x7f060020, 0x7f060022, 0x7f060027, 0x7f060029, 0x7f060038, 0x7f060050,
                0x7f06007b, 0x7f0600a8, 0x7f0600b3, 0x7f0600b5, 0x7f0600cc, 0x7f0600cd,
                0x7f0600ce, 0x7f0600cf, 0x7f0602f0, 0x7f0605fa, 0x7f0608c9, 0x7f0608ca,
                0x7f06099b, 0x7f0609a0, 0x7f0609b2, 0x7f0609b7, 0x7f0609d4, 0x7f0609d6,
                0x7f0609d7, 0x7f0609e3
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_PRIMARY,
                0x7f06001f, 0x7f060025, 0x7f060026, 0x7f060040, 0x7f06004b, 0x7f060051,
                0x7f06006c, 0x7f060078, 0x7f060079, 0x7f060087, 0x7f06008b, 0x7f0600ae,
                0x7f0600d7, 0x7f0601bc, 0x7f060272, 0x7f0602c4, 0x7f0604dd, 0x7f0604e7,
                0x7f0605a4, 0x7f0605a5, 0x7f0605f7, 0x7f0605f9, 0x7f0605fb, 0x7f0605fc,
                0x7f060601, 0x7f060602, 0x7f060604, 0x7f060924, 0x7f06092c, 0x7f060931,
                0x7f060985, 0x7f060987, 0x7f060997, 0x7f0609a2, 0x7f0609ab, 0x7f0609d9,
                0x7f0609da, 0x7f0609e4, 0x7f0609e8, 0x7f0609ea, 0x7f0609f0, 0x7f0609f3,
                0x7f060a22, 0x7f060a27
        );
        putColors(colors, NetflixMappingProfile.ROLE_TEXT_SECONDARY,
                0x7f060021, 0x7f060069, 0x7f06007a, 0x7f0600ad, 0x7f0600c9, 0x7f0600d0,
                0x7f0600d1, 0x7f0600d2, 0x7f0600d3, 0x7f0600d4, 0x7f0600d5, 0x7f0600d6,
                0x7f060276, 0x7f0602d6, 0x7f060380, 0x7f0605ef, 0x7f0605f5, 0x7f0605fd,
                0x7f060920, 0x7f060921, 0x7f06098b, 0x7f06098c, 0x7f060999, 0x7f06099a,
                0x7f06099c, 0x7f0609a1, 0x7f0609aa, 0x7f0609b9, 0x7f0609bb, 0x7f0609c7,
                0x7f0609c8, 0x7f0609e2, 0x7f0609e6, 0x7f0609e7, 0x7f0609eb, 0x7f0609f4,
                0x7f060a14, 0x7f060a25, 0x7f060a26
        );
        return colors;
    }
    // END GENERATED BUILT-IN PROFILES

    private static void putColors(Map<Integer, String> target, String role, int... resIds) {
        for (int resId : resIds) {
            target.put(resId, role);
        }
    }

    /** Resolution status returned by {@link #resolveForHash} and {@link #resolveForApk}. */
    public enum Status {
        MATCHED_CUSTOM,
        MATCHED_BUILTIN,
        UNSUPPORTED_BUILD
    }

    /** Immutable outcome of resolving a Netflix build against custom and built-in profiles. */
    public static final class Resolution {
        public final Status status;
        public final NetflixMappingProfile profile;
        public final String detectedClasses4Sha256;
        public final String customMappingError;

        public Resolution(
                Status status,
                NetflixMappingProfile profile,
                String detectedClasses4Sha256,
                String customMappingError
        ) {
            this.status = Objects.requireNonNull(status, "status");
            this.profile = profile;
            this.detectedClasses4Sha256 = detectedClasses4Sha256;
            this.customMappingError = customMappingError;
        }

        public boolean isMatched() {
            return profile != null
                    && (status == Status.MATCHED_CUSTOM || status == Status.MATCHED_BUILTIN);
        }

        public String shortDetectedSha256() {
            if (detectedClasses4Sha256 == null) {
                return "";
            }
            return detectedClasses4Sha256.length() > 12
                    ? detectedClasses4Sha256.substring(0, 12)
                    : detectedClasses4Sha256;
        }
    }
}
