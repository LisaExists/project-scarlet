from __future__ import annotations

import json
import os
import re
import unittest
from pathlib import Path

SOURCES = Path(os.environ.get(
    "SCARLET_DECOMPILED_SOURCES",
    "decompiled/netflix-9.93.0/sources/p000o",
))
DECOMPILED_SOURCES_ROOT = SOURCES.parent
HAWKINS_TOKENS_DIR = DECOMPILED_SOURCES_ROOT / "com/netflix/hawkins/consumer/tokens"
PLAYER_ACTIVITY_SRC = (
    DECOMPILED_SOURCES_ROOT / "com/netflix/mediaclient/ui/player/PlayerActivity.java"
)
MANIFEST = Path(os.environ.get(
    "SCARLET_DECOMPILED_MANIFEST",
    "decompiled/netflix-9.93.0/resources/AndroidManifest.xml",
))
PLAYER_ROOT_LAYOUT = MANIFEST.parent / "res/layout/_2131624562_res_0x7f0e0272.xml"

APP_MAIN_JAVA = Path("app/src/main/java")
HOOKS_DIR = APP_MAIN_JAVA / "dev/projectscarlet/hooks"
VOD_BLOCKER = HOOKS_DIR / "VodAdBreakBlocker.java"
PAUSE_BLOCKER = HOOKS_DIR / "PauseAdBlocker.java"
PLAYGRAPH_PROBE = HOOKS_DIR / "AdPlaygraphProbe.java"
THEME_ENGINE = HOOKS_DIR / "NetflixThemeEngine.java"
UI_DECLUTTER = HOOKS_DIR / "NetflixUiDeclutter.java"
SCARLET_MODULE = HOOKS_DIR / "ScarletModule.java"
NETFLIX_BUILD = HOOKS_DIR / "Netflix993Build.java"
NETFLIX_MAPPING_PROFILE = HOOKS_DIR / "NetflixMappingProfile.java"
NETFLIX_BUILD_REGISTRY = HOOKS_DIR / "NetflixBuildRegistry.java"
UPDATE_MAPPINGS_TOOL = Path("tools/update_netflix_mappings.py")
SYNC_REGISTRY_TOOL = Path("tools/sync_netflix_registry.py")
FETCH_APK_TOOL = Path("tools/fetch_netflix_apk.py")
NETFLIX_993_MAPPING_JSON = Path("mappings/netflix-9.93.0-74889.json")
MAPPINGS_INDEX_JSON = Path("mappings/index.json")
GITIGNORE = Path(".gitignore")
DECOMPILED_DIR = Path("decompiled")
ANDROID_BUILD_WORKFLOW = Path(".github/workflows/android-build.yml")
UPDATE_MAPPINGS_WORKFLOW = Path(".github/workflows/update-netflix-mappings.yml")
SCARLET_CONFIG = APP_MAIN_JAVA / "dev/projectscarlet/ScarletConfig.java"
MAIN_ACTIVITY = APP_MAIN_JAVA / "dev/projectscarlet/MainActivity.java"
THEME_EDITOR_ACTIVITY = APP_MAIN_JAVA / "dev/projectscarlet/ThemeEditorActivity.java"
APP_MAIN_RES = Path("app/src/main/res")
THEMES_XML = APP_MAIN_RES / "values/themes.xml"
THEMES_NIGHT_XML = APP_MAIN_RES / "values-night/themes.xml"
SCARLET_THEME_JAVA = APP_MAIN_JAVA / "dev/projectscarlet/theme/ScarletTheme.java"
NETFLIX_PREVIEW_VIEW = APP_MAIN_JAVA / "dev/projectscarlet/NetflixPreviewView.java"
THEME_TOKEN_SPECIMEN_VIEW = APP_MAIN_JAVA / "dev/projectscarlet/ThemeTokenSpecimenView.java"
APP_MANIFEST = Path("app/src/main/AndroidManifest.xml")
ACTIVITY_MAIN_LAYOUT = Path("app/src/main/res/layout/activity_main.xml")
APP_BUILD_GRADLE = Path("app/build.gradle.kts")
XPOSED_META_DIR = Path("app/src/main/resources/META-INF/xposed")
README_MD = Path("README.md")
THEMING_DOC = Path("docs/theming.md")
UPDATING_NETFLIX_DOC = Path("docs/updating-netflix.md")

EXPECTED_CLASSES4_SHA256 = (
    "46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76"
)


def _read_required(paths: dict[str, Path]) -> dict[str, str]:
    loaded: dict[str, str] = {}
    for key, path in paths.items():
        if not path.is_file():
            raise unittest.SkipTest(
                f"missing {path}; set SCARLET_DECOMPILED_SOURCES / SCARLET_DECOMPILED_MANIFEST"
            )
        loaded[key] = path.read_text(encoding="utf-8")
    return loaded


def _extract_method_body(source: str, signature_pattern: str) -> str:
    match = re.search(signature_pattern, source)
    if not match:
        raise AssertionError(f"Could not locate method matching {signature_pattern!r}")
    brace_start = source.find("{", match.end() - 1)
    if brace_start == -1:
        raise AssertionError(f"Method has no body: {signature_pattern!r}")
    depth = 0
    for idx in range(brace_start, len(source)):
        ch = source[idx]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return source[brace_start : idx + 1]
    raise AssertionError(f"Unclosed brace for method matching {signature_pattern!r}")


class VodAdBreakBlockerContractTests(unittest.TestCase):
    """Static contract between VodAdBreakBlocker and decompiled Netflix 9.93.0 sources.

    These tests verify exact class/method/field/null-handling invariants in the
    decompiled build; they do not claim runtime on-device execution.
    """

    @classmethod
    def setUpClass(cls) -> None:
        cls.files = _read_required({
            "jHW": SOURCES / "jHW.java",
            "jCh": SOURCES / "C21566jCh.java",
            "jCc": SOURCES / "C21561jCc.java",
            "jIt": SOURCES / "C21740jIt.java",
            "jOV": SOURCES / "jOV.java",
            "jPp": SOURCES / "C21865jPp.java",
            "jRG": SOURCES / "jRG.java",
            "jQT": SOURCES / "jQT.java",
            "jQr": SOURCES / "C21894jQr.java",
            "jMO": SOURCES / "jMO.java",
            "jMW": SOURCES / "jMW.java",
            "vod_blocker": VOD_BLOCKER,
        })

    def test_vod_blocker_class_and_method_constants_match_classes4_sources(self) -> None:
        blocker = self.files["vod_blocker"]
        self.assertIn('REPOSITORY_CLASS = "o.jHW"', blocker)
        self.assertIn('ADVERTS_CLASS = "o.jCh"', blocker)
        self.assertIn('AD_BREAK_CLASS = "o.jCc"', blocker)
        self.assertIn('STEERING_CLASS = "o.jOV"', blocker)
        self.assertIn('VOD_PROVIDER_CLASS = "o.jIt"', blocker)
        self.assertIn('INGEST_METHOD = "a"', blocker)

        for key in ("jHW", "jCh", "jCc", "jIt", "jOV"):
            with self.subTest(source=key):
                self.assertIn("/* JADX INFO: loaded from: classes4.dex */", self.files[key])

        self.assertIn("/* JADX INFO: renamed from: o.jCh", self.files["jCh"])
        self.assertIn("com.netflix.mediaclient.service.player.manifest.Adverts", self.files["jCh"])
        self.assertIn("/* JADX INFO: renamed from: o.jCc", self.files["jCc"])
        self.assertIn("com.netflix.mediaclient.service.player.manifest.AdBreak", self.files["jCc"])
        self.assertIn("/* JADX INFO: renamed from: o.jIt", self.files["jIt"])
        self.assertIn("public final class C21740jIt implements jHU", self.files["jIt"])
        self.assertIn("public final class jOV", self.files["jOV"])

    def test_jhw_a_exact_signature_and_native_null_return_contract(self) -> None:
        jhw = self.files["jHW"]
        blocker = self.files["vod_blocker"]

        self.assertRegex(
            jhw,
            r"public final C21740jIt a\(long j, C21566jCh c21566jCh, String str, String str2, jOV jov, List list\)",
        )
        body = _extract_method_body(
            jhw,
            r"public final C21740jIt a\(long j, C21566jCh c21566jCh, String str, String str2, jOV jov, List list\)",
        )
        # Native ad-free path returns null before inserting into this.e.
        self.assertIn("c21566jCh == null", body)
        self.assertIn("c21566jCh.adBreaks", body)
        self.assertIn("return null;", body)
        self.assertIn("this.e.put(Long.valueOf(j), c21740jIt);", body)
        self.assertLess(body.index("return null;"), body.index("this.e.put("))

        # Blocker resolves the ingest method via profile + structural 6-arg signature verification.
        self.assertIn("Method ingestMethod = runtimeIngestMethod;", blocker)
        self.assertIn("findIngestMethod(repository, ingestMethodName)", blocker)
        self.assertIn("setRuntimeIngestMethod(discovery.vodIngestMethod)", self.scarlet_module)
        find_body = _extract_method_body(
            blocker,
            r"private static Method findIngestMethod\(Class<\?> repository, String methodName\)",
        )
        self.assertIn("method.getReturnType() == void.class", find_body)
        self.assertIn("params.length != 6", find_body)
        self.assertIn("params[0] != long.class", find_body)
        self.assertIn("params[2] != String.class", find_body)
        self.assertIn("params[3] != String.class", find_body)
        self.assertIn("params[5] != List.class", find_body)
        self.assertIn("findUniqueListField(params[1])", find_body)
        self.assertIn("Object adverts = chain.getArgs().get(1);", blocker)
        self.assertIn("return null;", blocker)

    def test_adverts_and_adbreak_fields_match_blocker_reflection(self) -> None:
        jch = self.files["jCh"]
        jcc = self.files["jCc"]
        blocker = self.files["vod_blocker"]

        self.assertIn("public final List adBreaks;", jch)
        self.assertIn("public final long locationMs;", jcc)
        self.assertIn("public final boolean isPreroll;", jcc)
        self.assertIn("public final List ads;", jcc)

        self.assertIn("adBreaksField = findUniqueListField(advertsClass)", blocker)
        self.assertIn("Field loc = findUniqueField(candidate, long.class)", blocker)
        self.assertIn("Field preroll = findUniqueField(candidate, boolean.class)", blocker)
        self.assertIn("Field ads = findUniqueListField(candidate)", blocker)

    def test_preroll_midroll_postroll_and_multi_ad_pods_all_ingest_from_adbreaks(self) -> None:
        jit = self.files["jIt"]
        blocker = self.files["vod_blocker"]

        ctor = _extract_method_body(
            jit,
            r"public C21740jIt\(long j, C21566jCh c21566jCh, String str, String str2, jOV jov, List list\)",
        )
        # Single unified loop over c21566jCh.adBreaks covers pre-roll, mid-roll, post-roll,
        # and multi-ad pods (each C21561jCc.ads list hydrated via jHJ.b.b).
        self.assertIn("List<C21561jCc> list2 = c21566jCh.adBreaks;", ctor)
        self.assertIn("for (C21561jCc c21561jCc : list2)", ctor)
        self.assertIn("c21561jCc.locationMs", ctor)
        self.assertIn("jHJ.b.b(c21561jCc, this.i, null, list)", ctor)
        self.assertIn("linkedHashMap.put(Long.valueOf(j2), new jHA(", ctor)

        # Blocker classifies locationMs == 0 || isPreroll as pre-roll and suppresses
        # any non-empty break list (pre-roll, mid-roll, post-roll, multi-ad pods).
        self.assertIn("if (locationMs == 0L || isPreroll)", blocker)
        self.assertIn("prehydratedAds += ((List<?>) ads).size();", blocker)
        self.assertIn("return totalBreaks > 0;", blocker)

    def test_legacy_player_jpp_calls_jhw_a_and_handles_null_cleanly(self) -> None:
        jpp = self.files["jPp"]
        self.assertIn("public final jHW ac;", jpp)
        self.assertIn(
            "C21740jIt c21740jItA = c21865jPp2.ac.a(j, interfaceC21587jDb.d(), "
            "interfaceC21587jDb.D(), interfaceC21587jDb.h(), c21865jPp2.a(j), null);",
            jpp,
        )
        self.assertIn("listB = c21740jItA != null ? c21740jItA.b() : null;", jpp)
        self.assertIn("byte b3 = listB != null ? b : (byte) 0;", jpp)
        self.assertIn("if (c21576jCrC == null && b3 == 0)", jpp)
        # Subsequent lookups on jHW.b(j) in jPp null-check jHU.
        self.assertRegex(jpp, r"jHU jhuB = this\.ac\.b\(j\);\s*if \(jhuB == null")

    def test_playgraph_engine_jrg_and_jqr_call_jhw_a_and_skip_jqx_on_null(self) -> None:
        jrg = self.files["jRG"]
        jqt = self.files["jQT"]
        jqr = self.files["jQr"]

        self.assertIn("public final jHW e;", jqt)
        self.assertIn(
            "jhuA = jqt.e.a(interfaceC21587jDb.v().longValue(), interfaceC21587jDb.d(), "
            "interfaceC21587jDb.D(), interfaceC21587jDb.h(), jov, "
            "interfaceC21587jDb.A().auxiliaryUiResponses);",
            jrg,
        )
        # Returning null from jHW.a skips jQX construction and leaves this.h = null.
        self.assertRegex(
            jrg,
            r"if \(jhu == null\) \{\s*jqxC = null;\s*j = 0;\s*\} else \{\s*j = 0;\s*jqxC = jqt\.b\.c\(",
        )
        self.assertRegex(jrg, r"jQX jqx = \(jQX\) obj3;\s*this\.h = jqx;\s*if \(jqx != null\)")

        # PlaygraphPlaybackSession (o.jQr) null-checks jHU and jQX everywhere.
        self.assertRegex(jqr, r"jHU jhu = \(jHU\) jhw\.e\.get\(Long\.valueOf\(jB\)\);\s*if \(jhu != null\)")
        self.assertRegex(jqr, r"jHU jhuB = jhw\.b\(jB\);\s*if \(jhuB == null")
        self.assertRegex(jqr, r"jQX jqx = \(jQX\) c21902jQz\.d\.a\.get\(Long\.valueOf\(jB\)\);\s*if \(jqx != null\)")

    def test_pds_analytics_jmo_and_jmw_null_check_jhu(self) -> None:
        jmo = self.files["jMO"]
        jmw = self.files["jMW"]

        self.assertIn("public final jHU a;", jmw)
        self.assertIn("private jHU r;", jmo)
        self.assertIn("this.F = new jMW(jhu);", jmo)
        self.assertIn("if (this.i.e && (jhu = this.r) != null", jmo)
        self.assertIn("setC = jhu2 != null ? jhu2.c(jLongValue) : null;", jmo)
        self.assertIn("if (jhu3 == null || !jhu3.a())", jmo)
        self.assertIn("if (jhu != null && (strT = jhu.t()) != null)", jmo)
        self.assertIn("if (jhu != null) {", jmo)

    def test_live_dai_jhw_b_exists_and_is_not_hooked(self) -> None:
        jhw = self.files["jHW"]
        blocker = self.files["vod_blocker"]

        self.assertRegex(
            jhw,
            r"public final jHU b\(long j, jCU jcu, jOV jov, List list, boolean z, boolean z2\)",
        )
        # VodAdBreakBlocker installs exactly one hook on o.jHW.a and never hooks o.jHW.b or jCU.
        self.assertEqual(1, blocker.count(".intercept("))
        self.assertNotIn("o.jCU", blocker)
        self.assertNotIn("jCU", blocker)
        self.assertNotRegex(blocker, r'getDeclaredMethod\(\s*"b"')


class PauseAdBlockerContractTests(unittest.TestCase):
    """Static contract between PauseAdBlocker and decompiled Netflix 9.93.0 pause-event sources."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.files = _read_required({
            "nkh": SOURCES / "AbstractC31051nkh.java",
            "njn": SOURCES / "C30978njn.java",
            "nkC": SOURCES / "C30994nkC.java",
            "nkY": SOURCES / "C31016nkY.java",
            "nhk": SOURCES / "C30869nhk.java",
            "pause_blocker": PAUSE_BLOCKER,
        })

    def test_pause_blocker_targets_exact_nkh_v_constructor_and_field(self) -> None:
        nkh = self.files["nkh"]
        blocker = self.files["pause_blocker"]

        self.assertIn('PLAYER_EVENT_BASE_CLASS = "o.nkh"', blocker)
        self.assertIn('PLAYER_PAUSED_EVENT_CLASS = "o.nkh$V"', blocker)
        self.assertIn(
            'PAUSE_ADS_DATA_CLASS =\n            "com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData"',
            blocker,
        )
        self.assertIn('PAUSE_ADS_DATA_FIELD = "e"', blocker)

        self.assertIn("/* JADX INFO: renamed from: o.nkh, reason: case insensitive filesystem */", nkh)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", nkh)
        self.assertIn(
            "import com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData;",
            nkh,
        )
        self.assertIn("/* JADX INFO: renamed from: o.nkh$V */", nkh)
        self.assertIn("public static final class V extends AbstractC31051nkh {", nkh)

        v_body = _extract_method_body(
            nkh,
            r"public static final class V extends AbstractC31051nkh",
        )
        self.assertIn("public final PauseAdsPlayerData e;", v_body)
        self.assertIn("public V(PauseAdsPlayerData pauseAdsPlayerData)", v_body)
        # Null-safe equals/hashCode/toString when e == null.
        self.assertIn("if (pauseAdsPlayerData == null)", v_body)
        self.assertIn('new StringBuilder("PlayerPaused(pauseAdsPlayerData=")', v_body)

        # Blocker hooks exactly the 1-arg constructor and passes null on suppression.
        self.assertEqual(1, blocker.count(".intercept("))
        self.assertIn("pausedEventClass.getDeclaredConstructor(pauseAdsDataClass)", blocker)
        self.assertIn("return chain.proceed(new Object[]{null});", blocker)

    def test_player_fragment_nhk_natively_emits_null_pause_ads_data_for_ad_free_tiers(self) -> None:
        nhk = self.files["nhk"]
        self.assertRegex(
            nhk,
            r"FeatureExperience\.AD_SUPPORTED\)\s*\{\s*pauseAdsPlayerData = null;",
        )
        self.assertIn("new AbstractC31051nkh.V(pauseAdsPlayerData)", nhk)

    def test_normal_pause_subscribers_nkc_and_nky_ignore_v_payload(self) -> None:
        nkc = self.files["nkC"]
        nky = self.files["nkY"]

        # C30994nkC checks instanceof V and calls e() without touching V.e or PauseAdsPlayerData.
        self.assertRegex(
            nkc,
            r"if \(abstractC31051nkh instanceof AbstractC31051nkh\.V\) \{\s*e\(\);\s*return;\s*\}",
        )
        self.assertNotIn("(AbstractC31051nkh.V)", nkc)
        self.assertNotIn("PauseAdsPlayerData", nkc)

        # C31016nkY checks instanceof V and emits UI state update without touching V.e or PauseAdsPlayerData.
        self.assertRegex(
            nky,
            r"if \(abstractC31051nkh instanceof AbstractC31051nkh\.V\) \{\s*C31170nmT\.e\(",
        )
        self.assertNotIn("(AbstractC31051nkh.V)", nky)
        self.assertNotIn("PauseAdsPlayerData", nky)

    def test_pause_ads_adapter_njn_gates_emission_on_non_null_v_e(self) -> None:
        njn = self.files["njn"]
        self.assertIn("if (abstractC31051nkh instanceof AbstractC31051nkh.V)", njn)
        self.assertIn(
            "PauseAdsPlayerData pauseAdsPlayerData = ((AbstractC31051nkh.V) abstractC31051nkh).e;",
            njn,
        )
        self.assertRegex(
            njn,
            r"if \(pauseAdsPlayerData != null\) \{\s*eVar = new InterfaceC30666nds\.e\(pauseAdsPlayerData\);",
        )
        self.assertIn("if (eVar != null)", njn)
        self.assertIn("this.c.emit(eVar, c30980njp)", njn)


class IsolatedProcessContractTests(unittest.TestCase):
    """Static contract confirming isolated processes o.dQb/o.dQc/o.dQh live in classes6.dex."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.files = _read_required({
            "dQb": SOURCES / "dQb.java",
            "dQc": SOURCES / "dQc.java",
            "dQh": SOURCES / "dQh.java",
            "manifest": MANIFEST,
        })

    def test_isolated_services_live_in_classes6_dex_and_extend_service(self) -> None:
        for name in ("dQb", "dQc", "dQh"):
            src = self.files[name]
            with self.subTest(service=name):
                self.assertIn("/* JADX INFO: loaded from: classes6.dex */", src)
                self.assertIn(f"public class {name} extends Service", src)

    def test_manifest_declares_all_three_with_isolated_process_true(self) -> None:
        manifest = self.files["manifest"]
        expected = {
            "p000o.dQb": ":c",
            "p000o.dQc": ":a",
            "p000o.dQh": ":e",
        }
        for svc_name, proc_name in expected.items():
            with self.subTest(service=svc_name, process=proc_name):
                pattern = (
                    rf'<service\b[^>]*android:name="{re.escape(svc_name)}"[^>]*/>'
                )
                match = re.search(pattern, manifest, flags=re.DOTALL)
                self.assertIsNotNone(match, f"Missing <service> for {svc_name}")
                block = match.group(0)
                self.assertIn(f'android:process="{proc_name}"', block)
                self.assertIn('android:isolatedProcess="true"', block)
                self.assertIn('android:exported="false"', block)
                if svc_name == "p000o.dQh":
                    self.assertIn('android:useAppZygote="true"', block)


class NetflixThemeEngineContractTests(unittest.TestCase):
    """Static contract between NetflixThemeEngine and decompiled Netflix 9.93.0 Hawkins/player sources."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.files = _read_required({
            "Token": HAWKINS_TOKENS_DIR / "Token.java",
            "Appearance": HAWKINS_TOKENS_DIR / "Appearance.java",
            "fDf": SOURCES / "C11400fDf.java",
            "fDg": SOURCES / "C11401fDg.java",
            "fRG": SOURCES / "fRG.java",
            "fDl": SOURCES / "C11406fDl.java",
            "Wr": SOURCES / "C0920Wr.java",
            "Wx": SOURCES / "C0926Wx.java",
            "Gl": SOURCES / "C0498Gl.java",
            "Ge": SOURCES / "C0491Ge.java",
            "Gj": SOURCES / "C0496Gj.java",
            "NA": SOURCES / "NA.java",
            "OT": SOURCES / "OT.java",
            "Pa": SOURCES / "C0721Pa.java",
            "bXm": SOURCES / "C3730bXm.java",
            "dSM": SOURCES / "dSM.java",
            "gTY": SOURCES / "gTY.java",
            "gUO": SOURCES / "gUO.java",
            "gUi": SOURCES / "C13945gUi.java",
            "gTJ": SOURCES / "gTJ.java",
            "gTW": SOURCES / "gTW.java",
            "fDL": SOURCES / "fDL.java",
            "fRJ": SOURCES / "fRJ.java",
            "ayz": SOURCES / "C3031ayz.java",
            "PlayerActivity": PLAYER_ACTIVITY_SRC,
            "ngu": SOURCES / "ActivityC30826ngu.java",
            "mao": SOURCES / "ActivityC28420mao.java",
            "jfT": SOURCES / "C22431jfT.java",
            "jfX": SOURCES / "C22435jfX.java",
            "nkn": SOURCES / "C31084nkn.java",
            "player_root_layout": PLAYER_ROOT_LAYOUT,
            "theme_engine": THEME_ENGINE,
        })

    def test_hawkins_token_and_appearance_exist_in_classes2_dex(self) -> None:
        token = self.files["Token"]
        appearance = self.files["Appearance"]
        engine = self.files["theme_engine"]

        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", token)
        self.assertIn("public interface Token {", token)
        self.assertIn("String d();", token)
        self.assertIn("public interface a extends Token {", token)
        self.assertIn("public interface c extends Token {", token)
        self.assertIn("public interface d extends Token {", token)
        self.assertIn("Map c();", token)

        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", appearance)
        self.assertIn("public final class Appearance {", appearance)
        self.assertIn("Dark,", appearance)
        self.assertIn("Light;", appearance)

        # Runtime hook code must not pin the discovered interface or obfuscated accessor.
        for stale in ("TOKEN_CLASS =", "TOKEN_COLOR_CLASS =", "TOKEN_DIMEN_CLASS =",
                      "TOKEN_TYPOGRAPHY_CLASS =", "APPEARANCE_CLASS =", "TOKEN_NAME_METHOD ="):
            self.assertNotIn(stale, engine)
        symbols = Path("app/src/main/java/dev/projectscarlet/hooks/NetflixRuntimeSymbols.java").read_text()
        self.assertIn("SYM_HAWKINS_COLOR_CLASS", symbols)
        self.assertIn("SYM_HAWKINS_COLOR_METHOD", symbols)

    def test_compose_resolver_fdg_e_matches_classes2_dex_signature(self) -> None:
        fdg = self.files["fDg"]
        engine = self.files["theme_engine"]

        self.assertIn("/* JADX INFO: renamed from: o.fDg", fdg)
        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", fdg)
        self.assertRegex(
            fdg,
            r"public static final long e\(Token\.a aVar, InterfaceC2835avO interfaceC2835avO\)",
        )

        self.assertNotIn("COMPOSE_RESOLVER_CLASS =", engine)
        self.assertNotIn("COMPOSE_RESOLVE_METHOD =", engine)
        symbols = Path("app/src/main/java/dev/projectscarlet/hooks/NetflixRuntimeSymbols.java").read_text()
        self.assertIn("SYM_HAWKINS_COLOR_METHOD", symbols)
        self.assertIn("if (composeResolve.getReturnType() != long.class)", engine)

    def test_view_resolver_frg_a_and_e_match_classes2_dex_signatures(self) -> None:
        frg = self.files["fRG"]
        engine = self.files["theme_engine"]

        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", frg)
        self.assertIn("public final class fRG {", frg)
        self.assertRegex(frg, r"public static final int a\(Token\.a aVar\)")
        self.assertRegex(frg, r"public static int e\(Token\.a aVar, Appearance appearance, int i\)")

        self.assertNotIn("VIEW_RESOLVER_CLASS =", engine)
        self.assertNotIn("VIEW_RESOLVE_DARK_METHOD =", engine)
        self.assertNotIn("VIEW_RESOLVE_APPEARANCE_METHOD =", engine)
        symbols = Path("app/src/main/java/dev/projectscarlet/hooks/NetflixRuntimeSymbols.java").read_text()
        self.assertIn("SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE", symbols)
        self.assertIn("SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI", symbols)
        self.assertIn("if (viewResolveDark.getReturnType() != int.class)", engine)
        self.assertIn("if (viewResolveAppearance.getReturnType() != int.class)", engine)

    def test_letterboxing_targets_exist_in_decompiled_sources(self) -> None:
        engine = self.files["theme_engine"]

        self.assertIn('new c("PlayerActivity")', self.files["PlayerActivity"])
        self.assertIn("/* JADX INFO: renamed from: o.ngu", self.files["ngu"])
        self.assertIn("extends PlayerActivity", self.files["ngu"])
        self.assertIn("/* JADX INFO: renamed from: o.mao", self.files["mao"])
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", self.files["mao"])

        self.assertIn("/* JADX INFO: renamed from: o.jfT", self.files["jfT"])
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", self.files["jfT"])
        self.assertIn("public final void onAttachedToWindow()", self.files["jfT"])

        self.assertIn("/* JADX INFO: renamed from: o.jfX", self.files["jfX"])
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", self.files["jfX"])
        self.assertIn("public C22435jfX(Context context)", self.files["jfX"])

        # PlayerFragment root 0x7f0b00a8 & Moments Creation exit setBackgroundColor(0x7f060033)
        self.assertIn("0x7f0b00a8", self.files["player_root_layout"])
        self.assertIn("0x7f060033", self.files["nkn"])
        self.assertIn(".setBackgroundColor(", self.files["nkn"])

        # Letterboxing targets are rebound from runtime-discovered classes, not release constants.
        for stale in ("PLAYER_ACTIVITY_CLASS =", "NON_MEMBER_PLAYER_ACTIVITY_CLASS =",
                      "LIGHTBOX_ACTIVITY_CLASS =", "PLAYLIST_VIDEO_VIEW_CLASS =",
                      "SIMPLE_VIDEO_VIEW_CLASS =", "PLAYER_FRAGMENT_ROOT_ID ="):
            self.assertNotIn(stale, engine)
        self.assertIn("LETTERBOX_COLOR = 0xFF000000;", engine)
        symbols = Path("app/src/main/java/dev/projectscarlet/hooks/NetflixRuntimeSymbols.java").read_text()
        self.assertIn("SYM_PLAYER_ACTIVITY_CLASS", symbols)
        self.assertIn("SYM_PLAYER_VIDEO_SURFACE_CLASS", symbols)

    def test_expanded_non_color_hawkins_and_view_targets_match_decompiled_sources(self) -> None:
        engine = self.files["theme_engine"]

        # o.fDf.c(o.pcc, o.avO, int) Hawkins color map builder guard (classes2.dex)
        fdf = self.files["fDf"]
        self.assertIn("/* JADX INFO: renamed from: o.fDf", fdf)
        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", fdf)
        self.assertRegex(
            fdf,
            r"public static final C11403fDi c\(InterfaceC34805pcc interfaceC34805pcc, InterfaceC2835avO interfaceC2835avO, int i\)",
        )

        # o.fDl.a(Token.c, o.avO):float & o.fDl.b(Token.c):float (classes2.dex)
        fdl_dim = self.files["fDl"]
        self.assertIn("/* JADX INFO: renamed from: o.fDl", fdl_dim)
        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", fdl_dim)
        self.assertRegex(fdl_dim, r"public static final float b\(Token\.c cVar\)")
        self.assertRegex(
            fdl_dim,
            r"public static final float a\(Token\.c cVar, InterfaceC2835avO interfaceC2835avO\)",
        )

        # o.Wr (DpCornerSize): field a & method e(long, o.bbi):float (classes.dex)
        wr = self.files["Wr"]
        self.assertIn("/* JADX INFO: renamed from: o.Wr", wr)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", wr)
        self.assertIn("public final float a;", wr)
        self.assertIn("public final float e(long j, InterfaceC3886bbi interfaceC3886bbi)", wr)

        # o.Wx (RoundedCornerShape factory): b(float) & d(float,float,float,float) (classes.dex)
        wx = self.files["Wx"]
        self.assertIn("/* JADX INFO: renamed from: o.Wx", wx)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", wx)
        self.assertIn("public static final WA b(float f)", wx)
        self.assertIn("public static final WA d(float f, float f2, float f3, float f4)", wx)

        # o.Gl (BorderModifierNodeElement) & o.Ge / o.Gj border factories (classes.dex)
        gl = self.files["Gl"]
        self.assertIn("/* JADX INFO: renamed from: o.Gl", gl)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", gl)
        self.assertIn("public C0498Gl(float f, aGX agx, aHO aho)", gl)

        ge = self.files["Ge"]
        self.assertIn("/* JADX INFO: renamed from: o.Ge", ge)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", ge)
        self.assertIn(
            "public static final InterfaceC1111aDv b(float f, InterfaceC1111aDv interfaceC1111aDv, aGX agx, aHO aho)",
            ge,
        )
        self.assertIn(
            "public static final InterfaceC1111aDv e(float f, long j, InterfaceC1111aDv interfaceC1111aDv, aHO aho)",
            ge,
        )

        gj = self.files["Gj"]
        self.assertIn("/* JADX INFO: renamed from: o.Gj", gj)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", gj)
        self.assertIn("public static final C0500Gn a(long j, float f)", gj)

        # o.NA$i (Arrangement.spacedBy), o.OT (Modifier.padding), o.Pa (PaddingValuesImpl) (classes.dex)
        na = self.files["NA"]
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", na)
        self.assertIn("public static final class i implements InterfaceC0694Nz", na)
        self.assertIn("public i(float f, boolean z, f fVar)", na)

        ot = self.files["OT"]
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", ot)
        self.assertIn(
            "public OT(float f, float f2, float f3, float f4, boolean z, InterfaceC34737pbN interfaceC34737pbN)",
            ot,
        )

        pa = self.files["Pa"]
        self.assertIn("/* JADX INFO: renamed from: o.Pa", pa)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", pa)
        self.assertIn("public C0721Pa(float f, float f2, float f3, float f4)", pa)

        # o.bXm (Epoxy RecyclerView ItemDecoration): getItemOffsets (classes.dex)
        bxm = self.files["bXm"]
        self.assertIn("/* JADX INFO: renamed from: o.bXm", bxm)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", bxm)
        self.assertIn("extends RecyclerView.ItemDecoration", bxm)
        self.assertIn(
            "public final void getItemOffsets(Rect rect, View view, RecyclerView recyclerView, RecyclerView.s sVar)",
            bxm,
        )

        # View outlines & image border drawable: o.dSM, o.gTY, o.gUO, o.gUi
        dsm = self.files["dSM"]
        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", dsm)
        self.assertIn("public final class dSM extends ViewOutlineProvider", dsm)
        self.assertIn("public final void getOutline(View view, Outline outline)", dsm)

        gty = self.files["gTY"]
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", gty)
        self.assertIn("public final class gTY extends ViewOutlineProvider", gty)
        self.assertIn("public final void getOutline(View view, Outline outline)", gty)

        guo = self.files["gUO"]
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", guo)
        self.assertIn("public final class gUO extends ViewOutlineProvider", guo)
        self.assertIn("public final void getOutline(View view, Outline outline)", guo)

        gui = self.files["gUi"]
        self.assertIn("/* JADX INFO: renamed from: o.gUi", gui)
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", gui)
        self.assertIn("public final class C13945gUi extends Drawable", gui)
        self.assertIn("public final void c()", gui)

        # o.gTJ.<init>(o.gTG) (classes3.dex) & o.gTW.<init>(Context, AttributeSet, int) (classes3.dex)
        gtj = self.files["gTJ"]
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", gtj)
        self.assertIn("public gTJ(gTG gtg)", gtj)

        gtw = self.files["gTW"]
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", gtw)
        self.assertIn("public class gTW extends AppCompatTextView", gtw)
        self.assertIn("public gTW(Context context, AttributeSet attributeSet, int i)", gtw)

        # o.fDL.a(Token.d, o.avO):o.aXn (classes2.dex)
        fdl_typo = self.files["fDL"]
        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", fdl_typo)
        self.assertRegex(
            fdl_typo,
            r"public static final C1642aXn a\(Token\.d dVar, InterfaceC2835avO interfaceC2835avO\)",
        )

        # o.fRJ.e(View, Token.d):void (classes2.dex)
        frj = self.files["fRJ"]
        self.assertIn("/* JADX INFO: loaded from: classes2.dex */", frj)
        self.assertIn("public static void e(View view, Token.d dVar)", frj)

        # o.ayz.d(Object) Compose SnapshotMutableState factory (classes.dex)
        ayz = self.files["ayz"]
        self.assertIn("/* JADX INFO: renamed from: o.ayz", ayz)
        self.assertIn("/* JADX INFO: loaded from: classes.dex */", ayz)
        self.assertIn("public static InterfaceC2970axr d(Object obj)", ayz)

        # All Netflix implementation names are discovered at runtime.
        for line in engine.splitlines():
            if "static final String" in line or "static final int" in line:
                self.assertNotRegex(line, r'"(?:o\.|com\.netflix\.)')
        runtime_symbols = Path(
            "app/src/main/java/dev/projectscarlet/hooks/NetflixRuntimeSymbols.java"
        ).read_text(encoding="utf-8")
        for key in (
            "SYM_COMPOSE_CORNER_CLASS",
            "SYM_COMPOSE_BORDER_NODE_CLASS",
            "SYM_COMPOSE_PADDING_ELEMENT_CLASS",
            "SYM_EPOXY_SPACING_DECORATOR_CLASS",
            "SYM_VIEW_OUTLINE_PROVIDER_CLASS",
            "SYM_NETFLIX_IMAGE_BORDER_CLASS",
            "SYM_COMPOSE_TEXT_STYLE_CLASS",
            "SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS",
        ):
            with self.subTest(runtime_symbol=key):
                self.assertIn(key, runtime_symbols)



class NetflixUiDeclutterContractTests(unittest.TestCase):
    """Static contract between NetflixUiDeclutter and decompiled Netflix 9.93.0 UI/DEPP sources."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.files = _read_required({
            "kzT": SOURCES / "C25562kzT.java",
            "ksO": SOURCES / "AbstractC25186ksO.java",
            "kso": SOURCES / "InterfaceC25212kso.java",
            "hAU": SOURCES / "hAU.java",
            "lOG": SOURCES / "lOG.java",
            "lRb": SOURCES / "C26057lRb.java",
            "loo": SOURCES / "C27081loo.java",
            "ocv": SOURCES / "C32744ocv.java",
            "oaU": SOURCES / "C32611oaU.java",
            "lRY": SOURCES / "lRY.java",
            "joN": SOURCES / "C22879joN.java",
            "ntF": SOURCES / "C31527ntF.java",
            "ntD": SOURCES / "C31525ntD.java",
            "ui_declutter": UI_DECLUTTER,
        })

    def test_depp_filter_funnel_symbols_match_decompiled_sources(self) -> None:
        kzt = self.files["kzT"]
        kso_base = self.files["ksO"]
        kso_iface = self.files["kso"]
        hau = self.files["hAU"]
        declutter = self.files["ui_declutter"]

        # o.kzT.a(o.ksO):boolean (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.kzT", kzt)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", kzt)
        self.assertIn("public final boolean a(AbstractC25186ksO abstractC25186ksO)", kzt)
        self.assertIn("return this.e.contains(abstractC25186ksO.j());", kzt)

        # o.ksO: j() -> String element type, i() -> data payload (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.ksO", kso_base)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", kso_base)
        self.assertIn("public abstract String j();", kso_base)
        self.assertIn("public abstract InterfaceC6276chX.b i();", kso_base)

        # o.kso: container interface with List a() children (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.kso", kso_iface)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", kso_iface)
        self.assertIn("public interface InterfaceC25212kso {", kso_iface)
        self.assertIn("List a();", kso_iface)

        # o.hAU (PinotSectionData): field d -> LoggingData(c -> feature String) (classes3.dex)
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", hau)
        self.assertIn("public final class hAU", hau)
        self.assertIn("public final c d;", hau)
        self.assertIn("public static final class c {", hau)
        self.assertIn("public final String c;", hau)
        self.assertIn("PinotSectionData(__typename=", hau)
        self.assertIn('LoggingData(__typename=', hau)
        self.assertIn(', feature="', hau)

        for sym in (
            "SYM_DEPP_ELEMENT_BASE_CLASS",
            "SYM_DEPP_ELEMENT_TYPE_METHOD",
            "SYM_DEPP_ELEMENT_DATA_METHOD",
            "SYM_DEPP_CONTAINER_INTERFACE",
            "SYM_DEPP_CONTAINER_CHILDREN_METHOD",
            "SYM_DEPP_FILTER_REGISTRY_CLASS",
            "SYM_DEPP_FILTER_SKIP_METHOD",
            "SYM_PINOT_SECTION_DATA_CLASS",
            "SYM_PINOT_SECTION_LOGGING_FIELD",
            "SYM_PINOT_LOGGING_FEATURE_FIELD",
        ):
            with self.subTest(symbol=sym):
                self.assertIn(sym, declutter)

    def test_billboard_backdrop_funnel_symbols_match_decompiled_sources(self) -> None:
        log_cls = self.files["lOG"]
        lrb = self.files["lRb"]
        declutter = self.files["ui_declutter"]

        # o.lOG (ComposeLolomoBackgroundController) (classes4.dex)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", log_cls)
        self.assertIn("public final class lOG", log_cls)
        self.assertIn("ComposeLolomoBackgroundController", log_cls)
        self.assertIn(
            "public final AbstractC12083fbO.d c(AbstractC25186ksO abstractC25186ksO, boolean z)",
            log_cls,
        )
        self.assertIn(
            "public final void c(AbstractC25186ksO abstractC25186ksO, C26065lRj c26065lRj)",
            log_cls,
        )

        # o.lRb.b(o.ksO):Integer (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.lRb", lrb)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", lrb)
        self.assertIn("public static final Integer b(AbstractC25186ksO abstractC25186ksO)", lrb)

        self.assertIn("SYM_BILLBOARD_BG_CONTROLLER_CLASS", declutter)
        self.assertIn("SYM_BILLBOARD_UI_BG_CLASS", declutter)

    def test_bottom_tabs_and_top_chips_symbols_match_decompiled_sources(self) -> None:
        loo = self.files["loo"]
        ocv = self.files["ocv"]
        oau = self.files["oaU"]
        lry = self.files["lRY"]
        declutter = self.files["ui_declutter"]

        # Games BottomTab o.loo (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.loo", loo)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", loo)
        self.assertIn("implements BottomTab", loo)
        self.assertIn("BottomTab.Name.Games.INSTANCE", loo)
        self.assertIn("public final boolean a()", loo)

        # Clips/VerticalVideoFeed BottomTab o.ocv (classes5.dex)
        self.assertIn("/* JADX INFO: renamed from: o.ocv", ocv)
        self.assertIn("/* JADX INFO: loaded from: classes5.dex */", ocv)
        self.assertIn("implements BottomTab", ocv)
        self.assertIn("BottomTab.Name.VerticalVideoFeed.INSTANCE", ocv)
        self.assertIn("public final boolean a()", ocv)

        # UpNext (New & Hot) BottomTab o.oaU (classes5.dex)
        self.assertIn("/* JADX INFO: renamed from: o.oaU", oau)
        self.assertIn("/* JADX INFO: loaded from: classes5.dex */", oau)
        self.assertIn("implements BottomTab", oau)
        self.assertIn("BottomTab.Name.UpNext.INSTANCE", oau)
        self.assertIn("public final boolean a()", oau)

        # Top Home category filter chips builder o.lRY.e (classes4.dex)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", lry)
        self.assertIn("public final class lRY {", lry)
        self.assertIn(
            "public static InterfaceC27647lzX.c e(C25278kuA c25278kuA, C25610lAn c25610lAn)",
            lry,
        )

        for sym in (
            "SYM_BOTTOM_TAB_GAMES_CLASS",
            "SYM_BOTTOM_TAB_CLIPS_CLASS",
            "SYM_BOTTOM_TAB_UP_NEXT_CLASS",
            "SYM_BOTTOM_TAB_VISIBLE_METHOD",
            "SYM_CONTENT_BAR_BUILDER_CLASS",
            "SYM_CONTENT_BAR_BUILDER_METHOD",
        ):
            with self.subTest(symbol=sym):
                self.assertIn(sym, declutter)

    def test_moments_button_funnel_symbols_match_decompiled_sources(self) -> None:
        jon = self.files["joN"]
        ntf = self.files["ntF"]
        ntd = self.files["ntD"]
        declutter = self.files["ui_declutter"]

        # o.joN.b():boolean (classes3.dex)
        self.assertIn("/* JADX INFO: renamed from: o.joN", jon)
        self.assertIn("/* JADX INFO: loaded from: classes3.dex */", jon)
        self.assertIn("public final boolean b()", jon)

        # o.ntF.b():o.ntD (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.ntF", ntf)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", ntf)
        self.assertIn("private C22879joN q;", ntf)
        self.assertIn("public final C31525ntD b()", ntf)

        # o.ntD (PlayerFeatureFlags): t (momentsEnabled) and k (isMomentsForAdsPlanEnabled) (classes4.dex)
        self.assertIn("/* JADX INFO: renamed from: o.ntD", ntd)
        self.assertIn("/* JADX INFO: loaded from: classes4.dex */", ntd)
        self.assertIn("public final boolean t;", ntd)
        self.assertIn("public final boolean k;", ntd)
        self.assertIn('PlayerFeatureFlags(brightnessControlsSupported=', ntd)
        self.assertIn('", momentsEnabled=", ", isMomentsForAdsPlanEnabled=", sbA, this.u, this.t', ntd)
        self.assertIn('", liveInteractiveMomentsEnabled=", ", areAnimationsEnabled=", sbA, this.k, this.q', ntd)

        self.assertIn("SYM_PLAYER_FEATURE_FLAGS_CLASS", declutter)
        self.assertIn("SYM_PLAYER_FEATURE_FLAGS_CONSTRUCTOR", declutter)
        self.assertIn("getConstructorTarget", declutter)
        self.assertIn("arguments[2] = Boolean.FALSE", declutter)
        self.assertIn("arguments[3] = Boolean.FALSE", declutter)


class ScarletSafetyAndPrivacyInvariantTests(unittest.TestCase):
    """Module-side safety, privacy, and build-gate invariants (always run, no decompiled APK needed)."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.vod_blocker = VOD_BLOCKER.read_text(encoding="utf-8")
        cls.pause_blocker = PAUSE_BLOCKER.read_text(encoding="utf-8")
        cls.playgraph_probe = PLAYGRAPH_PROBE.read_text(encoding="utf-8")
        cls.theme_engine = THEME_ENGINE.read_text(encoding="utf-8")
        cls.ui_declutter = UI_DECLUTTER.read_text(encoding="utf-8")
        cls.scarlet_module = SCARLET_MODULE.read_text(encoding="utf-8")
        cls.scarlet_config = SCARLET_CONFIG.read_text(encoding="utf-8")
        cls.main_activity = MAIN_ACTIVITY.read_text(encoding="utf-8")
        cls.theme_editor_activity = THEME_EDITOR_ACTIVITY.read_text(encoding="utf-8")
        cls.app_manifest = APP_MANIFEST.read_text(encoding="utf-8")
        cls.activity_main_layout = ACTIVITY_MAIN_LAYOUT.read_text(encoding="utf-8")
        cls.build_gradle = APP_BUILD_GRADLE.read_text(encoding="utf-8")
        cls.workflow = ANDROID_BUILD_WORKFLOW.read_text(encoding="utf-8")
        cls.readme_md = README_MD.read_text(encoding="utf-8")
        cls.java_init_list = (XPOSED_META_DIR / "java_init.list").read_text(encoding="utf-8")
        cls.module_prop = (XPOSED_META_DIR / "module.prop").read_text(encoding="utf-8")
        cls.scope_list = (XPOSED_META_DIR / "scope.list").read_text(encoding="utf-8")
        cls.all_main_java = {
            path: path.read_text(encoding="utf-8")
            for path in sorted(APP_MAIN_JAVA.rglob("*.java"))
        }

    def test_isolated_processes_are_never_referenced_in_app_main_java(self) -> None:
        isolated_symbols = ("dQb", "dQc", "dQh", "dQo", "dQl", "dQp", "dQQ")
        for path, content in self.all_main_java.items():
            for token in isolated_symbols:
                with self.subTest(file=str(path), token=token):
                    self.assertNotIn(token, content)
            stripped = re.sub(r"/\*.*?\*/", "", content, flags=re.DOTALL)
            stripped = re.sub(r"//.*", "", stripped)
            with self.subTest(file=str(path), token="classes6.dex"):
                self.assertNotIn("classes6.dex", stripped)

    def test_all_features_default_disabled_in_module_and_ui(self) -> None:
        pref_keys = (
            "PREF_BLOCK_VIDEO_ADS",
            "PREF_BLOCK_PAUSE_ADS",
            "PREF_ENABLE_CUSTOM_THEME",
            "PREF_HIDE_GAMES",
            "PREF_HIDE_CLIPS",
            "PREF_HIDE_BILLBOARD",
            "PREF_HIDE_NEW_AND_HOT",
            "PREF_HIDE_PROMO_ROWS",
            "PREF_HIDE_TOP_TEN_ROWS",
            "PREF_AUTO_SKIP_INTRO",
            "PREF_AUTO_SKIP_RECAP",
            "PREF_AUTO_CONTINUE_WATCHING",
            "PREF_REMEMBER_PLAYER_BRIGHTNESS",
            "PREF_HIDE_CONTENT_ADVISORY",
            "PREF_HIDE_PLAYER_THUMBS",
            "PREF_FORCE_HIGHEST_BITRATE",
            "PREF_PLAYER_QUALITY_PICKER",
            "PREF_STATS_FOR_NERDS",
            "PREF_DISABLE_FORCED_SUBTITLES",
            "PREF_SUBTITLE_OVERRIDE_ENABLED",
            "PREF_SUBTITLE_HIGH_CONTRAST",
            "PREF_DISABLE_AUTOPLAY_PREVIEWS",
            "PREF_DEBUG_LOGGING",
            "PREF_OBSERVE_AD_BREAK_CALLBACKS",
            "PREF_OBSERVE_AD_PLAYGRAPH",
        )
        for key in pref_keys:
            with self.subTest(pref=key):
                self.assertIn(key, self.scarlet_config)
                self.assertRegex(
                    self.scarlet_module,
                    rf"preferences\.getBoolean\(\s*ScarletConfig\.{key},\s*false\)",
                )
                self.assertNotRegex(
                    self.scarlet_module,
                    rf"getBoolean\(\s*ScarletConfig\.{key},\s*true\)",
                )
                self.assertRegex(
                    self.main_activity,
                    rf"\.getBoolean\(\s*ScarletConfig\.{key},\s*false\)",
                )
                self.assertNotRegex(
                    self.main_activity,
                    rf"\.getBoolean\(\s*ScarletConfig\.{key},\s*true\)",
                )

        # Live Preview also defaults disabled (false) in module & UI.
        self.assertRegex(
            self.scarlet_module,
            r"preferences\.getBoolean\(\s*ScarletConfig\.PREF_PREVIEW_ACTIVE,\s*false\)",
        )
        self.assertRegex(
            self.main_activity,
            r"\.getBoolean\(\s*ScarletConfig\.PREF_PREVIEW_ACTIVE,\s*false\)",
        )

        # Custom theme CSS defaults to empty string.
        self.assertIn("PREF_CUSTOM_THEME_CSS", self.scarlet_config)
        self.assertRegex(
            self.scarlet_module,
            r'preferences\.getString\(\s*ScarletConfig\.PREF_CUSTOM_THEME_CSS,\s*""\)',
        )
        self.assertRegex(
            self.main_activity,
            r'\.getString\(\s*ScarletConfig\.PREF_CUSTOM_THEME_CSS,\s*""\)',
        )

    def test_live_preview_manifest_token_auth_and_theming_docs(self) -> None:
        # Android 11+ <queries> for Netflix + exported singleTop ThemeEditorActivity
        self.assertRegex(
            self.app_manifest,
            r'<queries>\s*<package\s+android:name="com\.netflix\.mediaclient"\s*/>\s*</queries>',
        )
        editor_activity = re.search(
            r'<activity\b[^>]*android:name="\.ThemeEditorActivity"[^>]*(?:/>|>.*?</activity>)',
            self.app_manifest,
            flags=re.DOTALL,
        )
        self.assertIsNotNone(editor_activity, "Missing .ThemeEditorActivity in AndroidManifest.xml")
        block = editor_activity.group(0)
        self.assertIn('android:exported="true"', block)
        self.assertIn('android:launchMode="singleTop"', block)

        # ThemeEditorActivity authenticates incoming HUD intents with PREF_PREVIEW_TOKEN
        self.assertIn("ScarletConfig.PREF_PREVIEW_TOKEN", self.theme_editor_activity)
        self.assertIn("ScarletConfig.EXTRA_PREVIEW_TOKEN", self.theme_editor_activity)
        self.assertIn("!storedToken.equals(providedToken)", self.theme_editor_activity)
        self.assertIn("ScarletConfig.ACTION_PREVIEW_APPLY", self.theme_editor_activity)
        self.assertIn("ScarletConfig.ACTION_PREVIEW_DISCARD", self.theme_editor_activity)
        self.assertIn("ScarletConfig.ACTION_PREVIEW_EDIT", self.theme_editor_activity)

        # Developer theming documentation exists and is linked from README.md
        self.assertTrue(THEMING_DOC.is_file(), "Missing docs/theming.md")
        self.assertIn("docs/theming.md", self.readme_md)

    def test_theme_studio_specimen_live_preview_draft_letterboxing_and_daynight_themes(self) -> None:
        # Old Canvas mockup NetflixPreviewView is removed with zero remaining references in app/src/main/
        self.assertFalse(
            NETFLIX_PREVIEW_VIEW.exists(),
            "NetflixPreviewView.java should be removed",
        )
        for path in sorted(Path("app/src/main").rglob("*")):
            if path.is_file() and path.suffix in (".java", ".xml"):
                content = path.read_text(encoding="utf-8")
                with self.subTest(file=str(path)):
                    self.assertNotIn("NetflixPreviewView", content)

        # Honest ThemeTokenSpecimenView exists and EXTRA_PREVIEW_DRAFT_CSS is wired end-to-end
        self.assertTrue(
            THEME_TOKEN_SPECIMEN_VIEW.is_file(),
            "Missing ThemeTokenSpecimenView.java",
        )
        self.assertIn("EXTRA_PREVIEW_DRAFT_CSS", self.scarlet_config)
        self.assertIn("ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS", self.theme_engine)
        self.assertIn("ScarletConfig.EXTRA_PREVIEW_DRAFT_CSS", self.theme_editor_activity)

        # Surface opacity floor updated to 0.35f (no stale 0.70f floor)
        scarlet_theme_src = SCARLET_THEME_JAVA.read_text(encoding="utf-8")
        self.assertIn("MIN_SURFACE_OPACITY = 0.35f;", scarlet_theme_src)
        self.assertNotIn("MIN_SURFACE_OPACITY = 0.70f;", scarlet_theme_src)

        # #FF000000 player letterboxing protections remain intact in NetflixThemeEngine
        for token in (
            "LETTERBOX_COLOR = 0xFF000000;",
            "public static boolean isVideoPlayerClassName(",
            "public static int resolveWindowBackgroundColor(",
            "public static int resolvePlayerRootBackgroundColor(",
            "NetflixRuntimeSymbols.SYM_PLAYER_ACTIVITY_CLASS",
            "NetflixRuntimeSymbols.SYM_PLAYER_VIDEO_SURFACE_CLASS",
        ):
            with self.subTest(letterbox_token=token):
                self.assertIn(token, self.theme_engine)

        # Both light and night app themes inherit Theme.Material3.DayNight.NoActionBar
        # and never reference Theme.Material3.DynamicColors.DayNight.NoActionBar.
        for theme_xml in (THEMES_XML, THEMES_NIGHT_XML):
            with self.subTest(theme_xml=str(theme_xml)):
                self.assertTrue(theme_xml.is_file(), f"Missing {theme_xml}")
                xml_text = theme_xml.read_text(encoding="utf-8")
                self.assertIn(
                    'parent="Theme.Material3.DayNight.NoActionBar"',
                    xml_text,
                )
                self.assertNotIn(
                    "Theme.Material3.DynamicColors.DayNight.NoActionBar",
                    xml_text,
                )

        for path in sorted(Path("app/src/main").rglob("*")):
            if path.is_file() and path.suffix in (".java", ".xml"):
                with self.subTest(no_dynamic_parent=str(path)):
                    self.assertNotIn(
                        "Theme.Material3.DynamicColors.DayNight.NoActionBar",
                        path.read_text(encoding="utf-8"),
                    )

    def test_runtime_dex_discovery_replaces_build_hash_gate(self) -> None:
        runtime = Path("app/src/main/java/dev/projectscarlet/hooks/NetflixRuntimeDiscovery.java")
        self.assertTrue(runtime.is_file())
        resolver = runtime.read_text(encoding="utf-8")

        # Runtime startup discovers candidates from DEX semantics and never consults the
        # version-specific SHA registry to decide whether hooks may run.
        self.assertIn("DexKitBridge.create(apkPath)", resolver)
        self.assertIn("HydrationRequestObservation(locationMs=", resolver)
        self.assertIn("PlayerPaused(pauseAdsPlayerData=", resolver)
        self.assertIn("matches.size() != 1", resolver)
        self.assertIn("uniqueClass(bridge, classLoader, VOD_INGEST_ANCHOR)", resolver)
        self.assertIn("enclosingOwner(vodAnchorClass)", resolver)
        self.assertIn("findUniqueVodIngestMethod", resolver)
        self.assertIn("hasAdBreaksListField", resolver)
        self.assertIn("findAdBreaksListField", resolver)
        self.assertIn("findUniqueBrokerSkipMethod", resolver)
        self.assertIn("ingestOwner.getName().equals(field.getTypeName())", resolver)
        self.assertIn("PINOT_SERVER_ELEMENT_ANCHOR", resolver)
        self.assertIn("CONTENT_MENU_BUILDER_ANCHOR", resolver)
        self.assertIn("SYM_BOTTOM_TAB_IMPLEMENTATION_CLASS_PREFIX", resolver)
        self.assertIn("discoverMomentsFlagFields", resolver)
        self.assertIn("findUniqueDeclaredConstructor", resolver)
        self.assertIn("isPlayerFeatureFlagsConstructor", resolver)
        self.assertIn("SYM_PLAYER_FEATURE_FLAGS_CONSTRUCTOR", resolver)
        self.assertIn('"pauseAdPayloadField"', resolver)
        self.assertIn("public final Method vodIngestMethod", resolver)
        self.assertIn("public final Map<String, Class<?>> resolvedClasses", resolver)
        self.assertIn("resolvedClasses.put(symbol, resolved)", resolver)

        # Runtime resolution now includes the semantic class families used by the
        # theme, UI-declutter and player-QoL engines, not only ad diagnostics.
        for semantic_anchor in (
            "Could not find base color values",
            "Could not find dark color values for base theme",
            "Could not find base dimension values",
            "TextStyle(color=",
            "FontWeight(weight=",
            "CornerSize(size = ",
            "BorderModifierNodeElement(width=",
            "PaddingValues(start=",
            "NetflixButtonAttributes(strokeColor=",
            "PinotSectionServerElement(data=",
            "PinotCompositeSectionData(type=",
            "ComposeLolomoBackgroundControllerImpl",
            "PlayerUiState(topBarState=",
            "PlayerTopBarState(isVisible=",
            "ContentAdvisoryState(videoId=",
            "PlayerBrightnessSliderState(value=",
            "NextEpisodeSeamless(backgroundImageUrl=",
        ):
            with self.subTest(runtime_anchor=semantic_anchor):
                self.assertIn(semantic_anchor, resolver)
        self.assertIn("ClassMatcher.create().usingStrings(anchors)", resolver)
        self.assertIn("putUniqueClassByMatcher", resolver)
        self.assertIn('superClass("android.view.ViewOutlineProvider")', resolver)
        self.assertIn('superClass("androidx.recyclerview.widget.RecyclerView$ItemDecoration")', resolver)
        self.assertIn('com.netflix.android.widgetry.widget.tabs.BottomTab', resolver)
        self.assertIn('androidx.compose.runtime.ParcelableSnapshotMutableState', resolver)
        self.assertIn("setRuntimeTargets(discovery.targets)", self.scarlet_module)
        self.assertIn("runtimePausedEventConstructor", self.pause_blocker)
        self.assertIn("runtimeAddBreaks", self.playgraph_probe)
        self.assertIn("runtimeIngestMethod", self.vod_blocker)
        for hook in (self.vod_blocker, self.pause_blocker, self.playgraph_probe):
            self.assertNotIn("NetflixMappingProfile", hook)

        self.assertNotIn("NetflixBuildRegistry", self.scarlet_module)
        self.assertIn("owner.getDeclaredMethods()", resolver)
        self.assertIn("getMethodInstance(classLoader)", resolver)
        self.assertIn("computeDexFingerprint(apkPath)", resolver)
        self.assertIn("sha256File(apkPath)", resolver)
        self.assertIn('"classes4.dex"', resolver)
        self.assertIn("resolveModuleNativeLibDir()", self.scarlet_module)
        # Remote preferences are read-only inside target processes in libxposed API 102.
        self.assertNotIn("preferences.edit()", self.scarlet_module)
        self.assertIn("writeLocalDiscoveryCache(", self.scarlet_module)
        self.assertIn("readLocalDiscoveryCache(", self.scarlet_module)

        # Runtime cache and UI-declutter discovery must be semantic, version-independent,
        # and validated against the full Pinot element contract.
        self.assertIn("RUNTIME_CACHE_SCHEMA = 14", resolver)
        self.assertIn("discoverAbrTargets", resolver)
        self.assertIn("discoverForcedSubtitleTargets", resolver)
        self.assertIn("SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD", resolver)
        self.assertIn("SYM_SUBTITLE_METADATA_CLASS", resolver)
        self.assertIn("SYM_TRACK_SELECTOR_INVALIDATE_METHOD", resolver)
        self.assertIn("NetflixDashChunkSource", resolver)
        self.assertIn("SYM_DASH_CHUNK_SOURCE_CLASS", resolver)
        self.assertIn("SYM_EXO_FORMAT_TO_LOG_STRING_METHOD", resolver)
        self.assertIn("SYM_EXO_BANDWIDTH_METER_GET_ESTIMATE_METHOD", resolver)
        self.assertIn("discoverPauseAdEventClass", resolver)
        self.assertIn("selectPauseAdEventCandidate", resolver)
        self.assertIn("Pause Ads: ", resolver)
        self.assertIn("isCurrentCacheSchema(cachedSymbolsJson)", resolver)
        self.assertIn("resolveDeppElementTypeMethod", resolver)
        self.assertIn("findUniqueListContainerInterface", resolver)
        self.assertIn("isListOfElementBase", resolver)
        self.assertIn("resolveUniqueDeppSkipMethod", resolver)
        self.assertIn("java.util.Set.class.isAssignableFrom(field.getType())", resolver)
        self.assertIn("method.getReturnType().isInterface()", resolver)
        self.assertIn("resolveBottomTabVisibilityMethod", resolver)
        self.assertNotIn("AdBreakRequestResultCallbackWithSink", resolver)
        self.assertIn("collectInterfaces(concreteElement, interfaces)", resolver)

        self.assertIn('implementation("org.luckypray:dexkit:2.3.0")', self.build_gradle)
        self.assertIn("NetflixRuntimeDiscovery.resolve(", self.scarlet_module)
        self.assertIn("PREF_RUNTIME_DISCOVERY_FINGERPRINT", self.scarlet_module)
        self.assertIn("PREF_RUNTIME_DISCOVERY_CACHE", self.scarlet_module)
        self.assertNotIn("NetflixBuildRegistry.resolveForHash(", self.scarlet_module)

        # Runtime hook components no longer fall back to version-specific registry entries.
        for path in (
            "VodAdBreakBlocker.java", "PauseAdBlocker.java", "AdPlaygraphProbe.java",
            "AdBreakCallbackProbe.java", "NetflixThemeEngine.java",
            "NetflixUiDeclutter.java", "NetflixQolEngine.java",
        ):
            hook_src = (HOOKS_DIR / path).read_text(encoding="utf-8")
            with self.subTest(legacy_registry_fallback=path):
                self.assertNotIn("NetflixBuildRegistry", hook_src)

        # Every active engine consumes the immutable runtime target set. No legacy
        # mapping profile or registry remains in production hook code.
        for name, src in (
            ("VodAdBreakBlocker", self.vod_blocker),
            ("PauseAdBlocker", self.pause_blocker),
            ("AdPlaygraphProbe", self.playgraph_probe),
        ):
            with self.subTest(direct_runtime_targets=name):
                install_body = _extract_method_body(src, r"private void install\(\)")
                self.assertNotIn("NetflixMappingProfile", install_body)
                self.assertIn("module.hook(", install_body)

        # Theme, UI declutter, QoL, and callback probe all consume live NetflixRuntimeTargets.
        theme_install = _extract_method_body(self.theme_engine, r"private void install\(\)")
        self.assertIn("NetflixRuntimeTargets targets = runtimeTargets", theme_install)
        self.assertIn("targets.getMethodTarget(", theme_install)
        self.assertNotIn("NetflixMappingProfile", self.theme_engine)
        self.assertNotIn("NetflixBuildRegistry", self.theme_engine)
        self.assertNotIn("APP_COLOR_RES_PREFIX", self.theme_engine)
        self.assertIn("targets.playerRootViewId", self.theme_engine)
        self.assertIn("targets.getResourceColorRoles()", self.theme_engine)
        self.assertIn("isNetflixColorResource", self.theme_engine)
        self.assertIn("findPlayerContentRoot", self.theme_engine)
        self.assertIn("containsDiscoveredVideoSurface", self.theme_engine)
        self.assertNotIn('getStaticFieldValue(fontFamilyClass, "c")', self.theme_engine)

        ui_install = _extract_method_body(self.ui_declutter, r"private void install\(\)")
        self.assertIn("NetflixRuntimeTargets profile = resolveRuntimeTargets();", ui_install)
        self.assertRegex(ui_install, r"if \(profile == null\)\s*\{[^}]*return;")
        self.assertIn("profile.hasDeclutterSymbols()", ui_install)

        qol_src = (HOOKS_DIR / "NetflixQolEngine.java").read_text(encoding="utf-8")
        reconcile_body = _extract_method_body(qol_src, r"private synchronized void reconcileHooks\(\)")
        self.assertIn("NetflixRuntimeTargets profile = resolveRuntimeTargets();", reconcile_body)
        self.assertIn("if (profile == null ||", reconcile_body)
        for hook in (self.theme_engine, self.ui_declutter, qol_src):
            self.assertNotIn("NetflixMappingProfile", hook)
            self.assertNotIn("NetflixBuildRegistry", hook)

        # Feature engines consume the already-bound Class/Method/Field objects; only
        # stable public framework interfaces may still be loaded by their declared name.
        self.assertIn("profile.getClassTarget(", self.ui_declutter)
        self.assertIn("profile.getMethodTarget(", self.ui_declutter)
        self.assertIn("targets.getFieldTarget(", self.ui_declutter)
        self.assertNotIn("requireSymbol(profile", self.ui_declutter)
        self.assertIn("profile.getClassTarget(", qol_src)
        self.assertNotIn("profile.getSymbol(NetflixRuntimeSymbols.SYM_PLAYER_", qol_src)

        # Playback ABR controller, Stats for Nerds HUD, and Forced Subtitles controller are wired
        # into QoL engine and adhere strictly to client-side manifest track selection (no DRM/entitlement hooks).
        abr_src = (HOOKS_DIR / "NetflixPlaybackAbrController.java").read_text(encoding="utf-8")
        hud_src = (HOOKS_DIR / "NetflixPlaybackStatsHud.java").read_text(encoding="utf-8")
        forced_subs_src = (HOOKS_DIR / "NetflixForcedSubtitlesController.java").read_text(encoding="utf-8")
        self.assertIn("NetflixPlaybackAbrController", qol_src)
        self.assertIn("NetflixPlaybackStatsHud", qol_src)
        self.assertIn("NetflixForcedSubtitlesController", qol_src)
        self.assertIn("shouldSuppressSubtitleTrack", forced_subs_src)
        self.assertIn("filterSelectTracksArrays", forced_subs_src)
        self.assertIn("SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD", forced_subs_src)
        self.assertIn("SYM_TRACK_SELECTOR_INVALIDATE_METHOD", forced_subs_src)
        self.assertIn("TAG_TOGGLE_BUTTON", qol_src)
        self.assertIn("TAG_STATS_HUD", qol_src)
        self.assertIn("TAG_QUALITY_BUTTON", qol_src)
        self.assertIn("TAG_QUALITY_MENU", qol_src)
        self.assertIn("SYM_DASH_CHUNK_SOURCE_CLASS", abr_src)
        self.assertIn("selectHighestBitrateIndex", abr_src)
        self.assertIn("selectHighestQualityIndex", abr_src)
        self.assertIn("selectManualOrFallbackIndex", abr_src)
        self.assertIn("parseFormatLogString", abr_src)
        self.assertIn("TAG_TOGGLE_BUTTON", hud_src)
        self.assertIn("TAG_STATS_HUD", hud_src)
        self.assertIn("TAG_QUALITY_BUTTON", hud_src)
        self.assertIn("TAG_QUALITY_MENU", hud_src)
        self.assertIn("computeQualityPillLayout", hud_src)

    def test_runtime_discovery_cache_and_pr_build_artifact(self) -> None:
        self.assertIn('PREF_RUNTIME_DISCOVERY_CACHE = "runtimeDiscoveryCache"', self.scarlet_config)
        self.assertIn('PREF_RUNTIME_DISCOVERY_FINGERPRINT = "runtimeDiscoveryFingerprint"', self.scarlet_config)
        self.assertIn("on:\n  pull_request:", self.workflow)
        self.assertIn("actions/upload-artifact@v4", self.workflow)
        self.assertIn("retention-days: 14", self.workflow)
        self.assertIn("github.event_name != 'pull_request'", self.workflow)
        self.assertIn("docs/theming.md", self.readme_md)
        self.assertIn("docs/updating-netflix.md", self.readme_md)

        # Manager must not keep the old hash-gated profile/update path alive.
        self.assertNotIn("NetflixBuildRegistry", self.main_activity)
        self.assertNotIn("NetflixMappingProfile", self.main_activity)
        self.assertNotIn("MappingUpdateChecker", self.main_activity)
        self.assertNotIn("showImportMappingChooser", self.main_activity)
        self.assertNotIn("checkRemoteMappingUpdates", self.main_activity)
        self.assertIn("PREF_RUNTIME_DISCOVERY_CACHE", self.main_activity)

    def test_fail_closed_unhooking_and_bounded_debug_gated_logging_in_hooks(self) -> None:
        for name, src in (
            ("VodAdBreakBlocker", self.vod_blocker),
            ("PauseAdBlocker", self.pause_blocker),
            ("NetflixThemeEngine", self.theme_engine),
            ("NetflixUiDeclutter", self.ui_declutter),
        ):
            with self.subTest(hook=name):
                self.assertIn("catch (Throwable error)", src)
                self.assertRegex(
                    src,
                    r"for \(XposedInterface\.HookHandle handle : pending\)\s*\{\s*try \{\s*handle\.unhook\(\);",
                )
                self.assertIn("private static final int MAX_LOG_EVENTS = 200;", src)
                self.assertIn("if (index > MAX_LOG_EVENTS)", src)
                # Routine info/diagnostic logging is off by default and gated on debugLogging.
                self.assertIn("private volatile boolean debugLogging;", src)
                self.assertIn("void setDebugLogging(", src)
                log_bounded_body = _extract_method_body(src, r"private void logBounded\([^)]*\)")
                self.assertIn("if (!debugLogging)", log_bounded_body)
                # No unconditional safeLog(Log.INFO, ...) outside debug-gated helpers.
                self.assertNotIn("safeLog(Log.INFO", _extract_method_body(src, r"private void install\(\)"))
                # Errors log only simple exception class name, never stack/data payloads.
                self.assertIn("error.getClass().getSimpleName()", src)

        # ScarletModule stays quiet on process load unless PREF_DEBUG_LOGGING is enabled.
        on_module_loaded = _extract_method_body(
            self.scarlet_module,
            r"public void onModuleLoaded\([^)]*\)",
        )
        self.assertNotIn("Log.INFO", on_module_loaded)
        on_package_ready = _extract_method_body(
            self.scarlet_module,
            r"public void onPackageReady\([^)]*\)",
        )
        self.assertRegex(
            on_package_ready,
            r"if \(remotePreferences\.getBoolean\(ScarletConfig\.PREF_DEBUG_LOGGING,\s*false\)\)\s*\{\s*log\(Log\.INFO,",
        )

    def test_hidden_debug_settings_in_manager_ui(self) -> None:
        self.assertIn('android:id="@+id/section_debug_container"', self.activity_main_layout)
        debug_block_match = re.search(
            r'<LinearLayout[^>]*android:id="@\+id/section_debug_container"[^>]*>',
            self.activity_main_layout,
            flags=re.DOTALL,
        )
        self.assertIsNotNone(debug_block_match)
        self.assertIn('android:visibility="gone"', debug_block_match.group(0))
        self.assertIn("DEBUG_UNLOCK_TAPS_REQUIRED = 7", self.main_activity)
        self.assertIn('getBoolean(KEY_DEBUG_UNLOCKED, false)', self.main_activity)

    def test_no_sensitive_tokens_urls_or_identifiers_logged_in_hooks(self) -> None:
        forbidden_fields = (
            "auditPingUrl",
            "endAuditPingUrl",
            "adBreakToken",
            "adBreakTriggerId",
            "playbackContextId",
            "auxiliaryManifestToken",
            "privacySafeUserAgent",
            "stickySteeringToken",
            "unifiedEntityId",
            "videoId",
            "getUrl",
            "actionAdBreakEvents",
        )
        for name, src in (
            ("VodAdBreakBlocker", self.vod_blocker),
            ("PauseAdBlocker", self.pause_blocker),
            ("NetflixThemeEngine", self.theme_engine),
            ("NetflixUiDeclutter", self.ui_declutter),
        ):
            for field in forbidden_fields:
                with self.subTest(hook=name, forbidden=field):
                    self.assertNotIn(field, src)

        # PauseAdBlocker must never log the PauseAdsPlayerData payload object itself.
        self.assertNotIn("pauseAdsData.toString", self.pause_blocker)
        self.assertIn('logBounded("action=suppressed")', self.pause_blocker)

    def test_no_drm_or_entitlement_modifications_in_app_main_java(self) -> None:
        forbidden = (
            "MediaDrm",
            "Widevine",
            "FeatureExperience",
            "C30869nhk",
            "o.nhk",
            "adverts.adBreaks =",
        )
        for path, content in self.all_main_java.items():
            # Allow javadoc mentions of Widevine in comments ("without touching DRM/Widevine/entitlement state")
            stripped = re.sub(r"/\*.*?\*/", "", content, flags=re.DOTALL)
            stripped = re.sub(r"//.*", "", stripped)
            for token in forbidden:
                with self.subTest(file=str(path), token=token):
                    self.assertNotIn(token, stripped)

    def test_package_name_and_fixed_netflix_only_xposed_scope(self) -> None:
        self.assertIn('namespace = "dev.projectscarlet"', self.build_gradle)
        self.assertIn('applicationId = "dev.projectscarlet"', self.build_gradle)

        java_init_entries = [
            line.strip() for line in self.java_init_list.splitlines() if line.strip()
        ]
        self.assertEqual(java_init_entries, ["dev.projectscarlet.hooks.ScarletModule"])

        prop_lines = {
            line.strip() for line in self.module_prop.splitlines() if line.strip()
        }
        self.assertIn("minApiVersion=102", prop_lines)
        self.assertIn("targetApiVersion=102", prop_lines)
        self.assertIn("staticScope=true", prop_lines)

        scope_entries = [
            line.strip() for line in self.scope_list.splitlines() if line.strip()
        ]
        self.assertEqual(scope_entries, ["com.netflix.mediaclient"])

        on_module_loaded = _extract_method_body(
            self.scarlet_module,
            r"public void onModuleLoaded\([^)]*\)",
        )
        on_package_ready = _extract_method_body(
            self.scarlet_module,
            r"public void onPackageReady\([^)]*\)",
        )
        self.assertIn("!ScarletConfig.TARGET_PACKAGE.equals(", on_module_loaded)
        self.assertIn("!ScarletConfig.TARGET_PACKAGE.equals(param.getPackageName())", on_package_ready)

    def test_decompiled_removed_gitignore_and_automation_workflows_valid(self) -> None:
        # Decompiled APK sources must not exist in the repository and must be ignored by git.
        self.assertFalse(
            DECOMPILED_DIR.exists(),
            "decompiled/ directory must not exist in repository",
        )
        self.assertTrue(GITIGNORE.is_file(), "Missing .gitignore")
        gitignore_lines = {
            line.strip() for line in GITIGNORE.read_text(encoding="utf-8").splitlines()
        }
        self.assertIn("decompiled/", gitignore_lines)
        self.assertIn("__pycache__/", gitignore_lines)
        self.assertIn("*.log", gitignore_lines)

        # Runtime discovery replaces the versioned registry/update pipeline.
        self.assertTrue(FETCH_APK_TOOL.is_file())
        self.assertTrue(ANDROID_BUILD_WORKFLOW.is_file())
        self.assertFalse(SYNC_REGISTRY_TOOL.exists())
        self.assertFalse(MAPPINGS_INDEX_JSON.exists())
        self.assertFalse(UPDATE_MAPPINGS_WORKFLOW.exists())
        self.assertFalse(Path("tools/update_netflix_mappings.py").exists())
        self.assertFalse(Path("app/src/main/java/dev/projectscarlet/hooks/NetflixBuildRegistry.java").exists())
        self.assertFalse(Path("app/src/main/java/dev/projectscarlet/hooks/NetflixMappingProfile.java").exists())

        android_yml = ANDROID_BUILD_WORKFLOW.read_text(encoding="utf-8")
        for expected_snippet in (
            "tests/test_netflix_993_playgraph_signatures.py",
            "tests/test_netflix_993_adblock_contracts.py",
            ":app:testDebugUnitTest",
            ":app:assembleDebug",
            "actions/upload-artifact@v4",
        ):
            with self.subTest(android_build_snippet=expected_snippet):
                self.assertIn(expected_snippet, android_yml)

        # Runtime analysis automation must not reintroduce a version/hash mapping registry.
        for path in Path(".github/workflows").glob("*.yml"):
            content = path.read_text(encoding="utf-8")
            with self.subTest(workflow=str(path)):
                self.assertNotIn("update_netflix_mappings.py", content)
                self.assertNotIn("sync_netflix_registry.py", content)



if __name__ == "__main__":
    unittest.main(verbosity=2)
