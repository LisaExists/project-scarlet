from __future__ import annotations

import copy
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
TOOL_PATH = REPO_ROOT / "tools" / "update_netflix_mappings.py"
SYNC_TOOL_PATH = REPO_ROOT / "tools" / "sync_netflix_registry.py"
FETCH_TOOL_PATH = REPO_ROOT / "tools" / "fetch_netflix_apk.py"
CANONICAL_993_PATH = REPO_ROOT / "mappings" / "netflix-9.93.0-74889.json"
INDEX_JSON_PATH = REPO_ROOT / "mappings" / "index.json"
REGISTRY_JAVA_PATH = (
    REPO_ROOT
    / "app"
    / "src"
    / "main"
    / "java"
    / "dev"
    / "projectscarlet"
    / "hooks"
    / "NetflixBuildRegistry.java"
)


def _load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


tool = _load_module("update_netflix_mappings", TOOL_PATH)
sync_tool = _load_module("sync_netflix_registry", SYNC_TOOL_PATH)
fetch_tool = _load_module("fetch_netflix_apk", FETCH_TOOL_PATH)


def _resolve_decompiled_root() -> Path | None:
    env_sources = os.environ.get("SCARLET_DECOMPILED_SOURCES")
    if env_sources:
        # SCARLET_DECOMPILED_SOURCES typically points to .../decompiled/netflix-9.93.0/sources/p000o
        candidate = Path(env_sources).parent.parent
    else:
        candidate = REPO_ROOT / "decompiled" / "netflix-9.93.0"
    if (candidate / "sources" / "p000o").is_dir() and (candidate / "resources" / "AndroidManifest.xml").is_file():
        return candidate
    return None


class UpdateNetflixMappingsTests(unittest.TestCase):
    """Unit and integration tests for tools/update_netflix_mappings.py."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.canonical = json.loads(CANONICAL_993_PATH.read_text(encoding="utf-8"))

    def test_validate_mapping_accepts_canonical_netflix_993(self) -> None:
        errors = tool.validate_mapping(self.canonical)
        self.assertEqual([], errors)

    def test_validate_mapping_rejects_missing_required_symbol_key(self) -> None:
        mutated = copy.deepcopy(self.canonical)
        mutated["symbols"].pop("vodAdBlockerClass")
        errors = tool.validate_mapping(mutated)
        self.assertTrue(
            any("vodAdBlockerClass" in err for err in errors),
            f"Expected error mentioning vodAdBlockerClass, got {errors}",
        )

    def test_validate_mapping_rejects_bad_classes4_sha256(self) -> None:
        for bad_sha in ("", "not-hex", "ABCDEF" * 10 + "ABCD", "0" * 63, "0" * 65):
            with self.subTest(bad_sha=bad_sha):
                mutated = copy.deepcopy(self.canonical)
                mutated["classes4Sha256"] = bad_sha
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any("classes4Sha256" in err for err in errors),
                    f"Expected classes4Sha256 validation error for {bad_sha!r}, got {errors}",
                )

    def test_validate_mapping_rejects_invalid_color_role(self) -> None:
        mutated = copy.deepcopy(self.canonical)
        first_color_id = next(iter(mutated["resources"]["colors"]))
        mutated["resources"]["colors"][first_color_id] = "neon_laser_pink"
        errors = tool.validate_mapping(mutated)
        self.assertTrue(
            any("invalid role" in err for err in errors),
            f"Expected invalid role error, got {errors}",
        )

    def test_validate_mapping_rejects_wrong_schema_version(self) -> None:
        for bad_version in (0, 2, "1", None):
            with self.subTest(schemaVersion=bad_version):
                mutated = copy.deepcopy(self.canonical)
                mutated["schemaVersion"] = bad_version
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any("schemaVersion" in err for err in errors),
                    f"Expected schemaVersion error for {bad_version!r}, got {errors}",
                )

    def test_compute_classes4_sha256_matches_synthetic_zip_and_returns_none_when_missing(self) -> None:
        payload = b"dex\n039\x00synthetic-netflix-classes4-bytes"
        expected_sha = hashlib.sha256(payload).hexdigest()

        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)

            apk_with_dex = tmp / "netflix-valid.apk"
            with zipfile.ZipFile(apk_with_dex, "w") as zf:
                zf.writestr("classes.dex", b"primary")
                zf.writestr("classes4.dex", payload)
            self.assertEqual(expected_sha, tool.compute_classes4_sha256(apk_with_dex))

            apk_without_dex = tmp / "netflix-missing-classes4.apk"
            with zipfile.ZipFile(apk_without_dex, "w") as zf:
                zf.writestr("classes.dex", b"primary-only")
            self.assertIsNone(tool.compute_classes4_sha256(apk_without_dex))

            corrupt_apk = tmp / "corrupt.apk"
            corrupt_apk.write_bytes(b"not a zip archive")
            self.assertIsNone(tool.compute_classes4_sha256(corrupt_apk))

            missing_apk = tmp / "does-not-exist.apk"
            self.assertIsNone(tool.compute_classes4_sha256(missing_apk))

    def test_diff_mappings_identical_and_mutated(self) -> None:
        cloned = copy.deepcopy(self.canonical)
        self.assertEqual([], tool.diff_mappings(cloned, self.canonical))

        mutated = copy.deepcopy(self.canonical)
        mutated["versionName"] = "9.94.0"
        mutated["symbols"]["vodAdBlockerClass"] = "o.kZZ"
        mutated["resources"]["playerRootViewId"] = "0x7f0b9999"
        first_color_id = next(iter(mutated["resources"]["colors"]))
        mutated["resources"]["colors"][first_color_id] = "accent"
        if self.canonical["resources"]["colors"][first_color_id] == "accent":
            mutated["resources"]["colors"][first_color_id] = "surface"

        diffs = tool.diff_mappings(mutated, self.canonical)
        self.assertEqual(4, len(diffs), f"Unexpected diffs: {diffs}")
        self.assertTrue(any(d.startswith("versionName:") for d in diffs))
        self.assertTrue(any(d.startswith("symbols.vodAdBlockerClass:") for d in diffs))
        self.assertTrue(any(d.startswith("resources.playerRootViewId:") for d in diffs))
        self.assertTrue(any(d.startswith(f"resources.colors[{first_color_id}]:") for d in diffs))

    def test_discover_mapping_matches_canonical_993_when_decompiled_sources_present(self) -> None:
        decompiled_root = _resolve_decompiled_root()
        if decompiled_root is None:
            raise unittest.SkipTest(
                "decompiled/netflix-9.93.0 sources not present (expected in CI)"
            )

        discovered = tool.discover_mapping(
            decompiled_root,
            classes4_sha256=self.canonical["classes4Sha256"],
        )
        self.assertEqual([], tool.validate_mapping(discovered))
        self.assertEqual([], tool.diff_mappings(discovered, self.canonical))
        self.assertEqual(self.canonical, discovered)

    def test_hawkins_discovery_handles_renamed_token_inners_and_composer_consume(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = root / "sources" / "p000o"
            values = root / "resources" / "res" / "values"
            p000o.mkdir(parents=True)
            values.mkdir(parents=True)

            (root / "resources" / "AndroidManifest.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:versionCode="75100"\n'
                '    android:versionName="9.95.0 build 1 75100"\n'
                '    package="com.netflix.mediaclient" />\n',
                encoding="utf-8",
            )
            (values / "public.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n<resources />\n',
                encoding="utf-8",
            )
            (values / "colors.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n<resources />\n',
                encoding="utf-8",
            )

            # Hawkins Compose color resolver with R8-renamed Token.b and Composer.x(...)
            (p000o / "C11407fDh.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.fDh */\n"
                "import com.netflix.hawkins.consumer.tokens.Token;\n"
                "public final class C11407fDh {\n"
                "    public static final long k(Token.b bVar, InterfaceC2900avP composer) {\n"
                "        C11409fDj map = (C11409fDj) composer.x(HawkinsTheme.Base);\n"
                '        if (map == null) throw new IllegalStateException("Could not find base color values");\n'
                "        return 0L;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # Hawkins color map builder calling C11407fDh.k(...) >= 100 times (without final)
            calls = "\n".join("        C11407fDh.k(null, composer);" for _ in range(105))
            (p000o / "C11406fDg.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.fDg */\n"
                "import com.netflix.hawkins.consumer.tokens.Token;\n"
                "public final class C11406fDg {\n"
                "    public static C11409fDj m(InterfaceC34900pcd fn, InterfaceC2900avP composer, int i) {\n"
                f"{calls}\n"
                "        return new C11409fDj();\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # Hawkins View color resolver with Token.b
            (p000o / "fRJ.java").write_text(
                "package p000o;\n"
                "import android.graphics.Color;\n"
                "import com.netflix.hawkins.consumer.tokens.Appearance;\n"
                "import com.netflix.hawkins.consumer.tokens.Token;\n"
                "public final class fRJ {\n"
                "    public static final int p(Token.b bVar) {\n"
                '        if (bVar == null) throw new IllegalStateException("Could not find dark color values for base theme");\n'
                "        return Color.argb(255, 0, 0, 0);\n"
                "    }\n"
                "    public static int q(Token.b bVar, Appearance appearance, int i) {\n"
                "        return 0;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # Hawkins Dimen resolver with Token.e
            (p000o / "C11411fDl.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.fDl */\n"
                "import com.netflix.hawkins.consumer.tokens.Token;\n"
                "public final class C11411fDl {\n"
                "    public static final float r(Token.e eVar, InterfaceC2900avP composer) {\n"
                '        if (eVar == null) throw new IllegalStateException("Could not find base dimension values");\n'
                "        return 0.0f;\n"
                "    }\n"
                "    public static float s(Token.e eVar) {\n"
                "        return 0.0f;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # Hawkins Compose typography resolver with Token.f
            (p000o / "fDR.java").write_text(
                "package p000o;\n"
                "import androidx.compose.ui.platform.AndroidCompositionLocals_androidKt;\n"
                "import com.netflix.hawkins.consumer.tokens.Token;\n"
                "public final class fDR {\n"
                "    public static final C1642aXn t(Token.f fVar, InterfaceC2900avP composer) {\n"
                '        if (fVar == null) throw new IllegalStateException(" typography values");\n'
                "        return null;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # Hawkins View typography resolver with FQN com.netflix.hawkins.consumer.tokens.Token.f
            (p000o / "fRG.java").write_text(
                "package p000o;\n"
                "import android.view.View;\n"
                "import com.netflix.hawkins.consumer.tokens.Token;\n"
                "public final class fRG {\n"
                "    public static void u(View view, com.netflix.hawkins.consumer.tokens.Token.f fVar) {\n"
                '        if (fVar == null) throw new IllegalStateException("Typography token must have a value for the base theme");\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            mapping, report = tool.discover_mapping_with_report(root)
            syms = mapping["symbols"]
            expected_hawkins = {
                "hawkinsColorClass": "o.fDh",
                "hawkinsColorMethod": "k",
                "hawkinsColorMapClass": "o.fDg",
                "hawkinsColorMapMethod": "m",
                "hawkinsViewColorClass": "o.fRJ",
                "hawkinsViewColorMethodSingle": "p",
                "hawkinsViewColorMethodMulti": "q",
                "hawkinsDimenClass": "o.fDl",
                "hawkinsDimenComposeMethod": "r",
                "hawkinsDimenViewMethod": "s",
                "hawkinsTypographyClass": "o.fDR",
                "hawkinsTypographyMethod": "t",
                "hawkinsViewTypographyClass": "o.fRG",
                "hawkinsViewTypographyMethod": "u",
            }
            for key, expected_val in expected_hawkins.items():
                with self.subTest(symbol=key):
                    self.assertEqual(expected_val, syms.get(key))
            hawkins_errors = [e for e in report["errors"] if e.startswith("hawkins")]
            self.assertEqual([], hawkins_errors)

    def test_r8_full_mode_obfuscation_discovery_resolves_all_hardened_anchors(self) -> None:
        """Simulate Netflix 9.94.0+ R8 full-mode obfuscation under sources/o/ with zero unobfuscated
        internal Netflix/Compose class names (no Token, LogCompanion, AdBreakHydrationException,
        PlayerControls, ContentBarChipKind, FeatureExperience, LayoutDirection, Orientation,
        BottomTab.Name.Games, or R.layout.)."""
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            obf = root / "sources" / "o"
            values = root / "resources" / "res" / "values"
            layouts = root / "resources" / "res" / "layout"
            tabs_dir = (
                root
                / "sources"
                / "com"
                / "netflix"
                / "android"
                / "widgetry"
                / "widget"
                / "tabs"
            )
            player_dir = (
                root
                / "sources"
                / "com"
                / "netflix"
                / "mediaclient"
                / "ui"
                / "player"
            )
            moments_dir = (
                root
                / "sources"
                / "com"
                / "netflix"
                / "mediaclient"
                / "ui"
                / "moments"
                / "impl"
            )
            for d in (obf, values, layouts, tabs_dir, player_dir, moments_dir):
                d.mkdir(parents=True)

            (root / "resources" / "AndroidManifest.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:versionCode="75020"\n'
                '    android:versionName="9.94.0 build 5 75020"\n'
                '    package="com.netflix.mediaclient" />\n',
                encoding="utf-8",
            )
            (values / "public.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <public type="layout" name="player_frag_root" id="0x7f0e0272" />\n'
                '    <public type="id" name="player_root_container" id="0x7f0b00b9" />\n'
                '    <public type="string" name="tab_label_games" id="0x7f140101" />\n'
                '    <public type="string" name="tab_label_clips" id="0x7f140102" />\n'
                '    <public type="string" name="tab_label_new_hot" id="0x7f140103" />\n'
                '    <public type="color" name="brand_red" id="0x7f06003e" />\n'
                "</resources>\n",
                encoding="utf-8",
            )
            (values / "strings.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="tab_label_games">Games</string>\n'
                '    <string name="tab_label_clips">Clips</string>\n'
                '    <string name="tab_label_new_hot">New &amp; Hot</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            (values / "colors.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <color name="brand_red">#e50914</color>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            (layouts / "player_frag_root.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:id="@+id/player_root_container" />\n',
                encoding="utf-8",
            )

            # 1 & 2. AdPlaygraphBroker + VOD ad blocker + broker Runnables (obfuscated PlaylistTimestamp & AdInterstitialType)
            (obf / "C24009kCn.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.kCn */\n"
                "import java.util.List;\n"
                "public final class C24009kCn {\n"
                '    private static final a b = new a("AdsPlaygraphBroker");\n'
                "    public void logBad(String s, String s2) {\n"
                '        String.format("ADS - %s does not have one segment %s", s, s2);\n'
                "    }\n"
                "    public void dispatch(Object ts, long j, List list, int mode) {\n"
                "        handler.post(new C24011kCp(this, ts));\n"
                "        handler.post(new C24010kCo(this, mode, j));\n"
                "        handler.post(new C24012kCq(this, j, list));\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C24011kCp.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.kCp */\n"
                "public final class C24011kCp implements Runnable {\n"
                "    public /* synthetic */ C24011kCp(C24009kCn kcn, Object obj) {}\n"
                "    public final void run() {}\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C24010kCo.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.kCo */\n"
                "public final class C24010kCo implements Runnable {\n"
                "    public /* synthetic */ C24010kCo(C24009kCn kcn, int i, long j) {}\n"
                "    public final void run() { switch (0) { default: break; } }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C24012kCq.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.kCq */\n"
                "import java.util.List;\n"
                "public final class C24012kCq implements Runnable {\n"
                "    public /* synthetic */ C24012kCq(C24009kCn kcn, long j, List list) {}\n"
                "    public final void run() {}\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C24016kCu.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.kCu */\n"
                "import java.util.List;\n"
                "public final class C24016kCu {\n"
                '    public String obs() { return "HydrationRequestObservation(locationMs="; }\n'
                "    public C24014kCs c(long j, C23900kAa a, String s1, String s2, C24050kDv d, List list) {\n"
                "        return null;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 3. Pause ads event & metadata coroutine (no PlayerData literal)
            (obf / "AbstractC33761ope.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.ope */\n"
                "public abstract class AbstractC33761ope {\n"
                "    /* JADX INFO: renamed from: o.ope$Q */\n"
                "    public static final class Q extends AbstractC33761ope {\n"
                '        public String toString() { return new StringBuilder("PlayerPaused(pauseAdsPlayerData=").append(e).toString(); }\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C33755ooY.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.ooY */\n"
                "public final class C33755ooY extends SuspendLambda {\n"
                "    public C33755ooY(AbstractC33761ope pe, String str, Object x) {}\n"
                "    public final Object invokeSuspend(Object obj) { long b = x.bookmarkMs; return null; }\n"
                "}\n",
                encoding="utf-8",
            )
            # Distractor SuspendLambda with .bookmarkMs that does not reference pauseAdEventClass
            (obf / "C99999zzz.java").write_text(
                "package o;\n"
                "public final class C99999zzz extends SuspendLambda {\n"
                "    public C99999zzz(int n) {}\n"
                "    public final Object invokeSuspend(Object obj) { long b = x.bookmarkMs; return null; }\n"
                "}\n",
                encoding="utf-8",
            )

            # 4. All 5 Hawkins classes + ColorMap (NO Token, HawkinsTheme, Appearance, AndroidCompositionLocals_androidKt)
            (obf / "C1642aXn.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.aXn */\n"
                "public final class C1642aXn {\n"
                '    public String toString() { return "TextStyle(color=, fontWeight=, lineHeight="; }\n'
                "}\n",
                encoding="utf-8",
            )
            (obf / "C14568gcN.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.gcN */\n"
                "public final class C14568gcN {\n"
                "    public static final long b(C14000qRR.a tok, C14001qRS theme) { return 0L; }\n"
                "    public static final long e(C14000qRR.a tok, InterfaceC2999awA composer) {\n"
                "        C14570gcP map = (C14570gcP) composer.x(C14001qRS.a);\n"
                '        if (map == null) throw new IllegalStateException("Could not find base color values");\n'
                "        return 0L;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            calls = "\n".join("        C14568gcN.e(null, composer);" for _ in range(105))
            (obf / "C14567gcM.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.gcM */\n"
                "public final class C14567gcM {\n"
                "    public static C14570gcP d(InterfaceC35000pdd fn, InterfaceC2999awA composer, int i) {\n"
                f"{calls}\n"
                "        return new C14570gcP();\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C14600gdB.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.gdB */\n"
                "import android.graphics.Color;\n"
                "public final class C14600gdB {\n"
                "    public static final int a(C14000qRR.a tok) {\n"
                '        if (tok == null) throw new IllegalStateException("Could not find dark color values for base theme");\n'
                "        return Color.argb(255, 0, 0, 0);\n"
                "    }\n"
                "    public static int c(C14000qRR.a tok, C14002qRT app, int i) { return 0; }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C14575gcU.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.gcU */\n"
                "public final class C14575gcU {\n"
                "    public static final float g(C14000qRR.c tok, InterfaceC2999awA composer) {\n"
                '        if (tok == null) throw new IllegalStateException("Could not find base dimension values");\n'
                "        return 0.0f;\n"
                "    }\n"
                "    public static float h(C14000qRR.c tok) { return 0.0f; }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C14580gcZ.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.gcZ */\n"
                "public final class C14580gcZ {\n"
                "    public static final C1642aXn a(C14000qRR.d tok, InterfaceC2999awA composer) {\n"
                '        if (tok == null) throw new IllegalStateException(" typography values");\n'
                "        return null;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C14605gdG.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.gdG */\n"
                "import android.view.View;\n"
                "public final class C14605gdG {\n"
                "    public static void e(View view, C14000qRR.d tok) {\n"
                '        if (tok == null) throw new IllegalStateException("Typography token must have a value for the base theme");\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 5. composePaddingValuesClass (no Padding must be non-negative or LayoutDirection.Ltr)
            (obf / "C1104Qk.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.Qk */\n"
                "public final class C1104Qk {\n"
                '    public String toString() { return "PaddingValues(start=" + a + ", top=" + b + ", end=" + c + ", bottom=" + d; }\n'
                "}\n",
                encoding="utf-8",
            )

            # 6. epoxySpacingDecoratorClass (r.setEmpty() instead of rect.setEmpty())
            (obf / "C3001cAb.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.cAb */\n"
                "public final class C3001cAb extends RecyclerView.ItemDecoration {\n"
                "    public void getItemOffsets(Rect r, View v, RecyclerView rv, RecyclerView.s s) {\n"
                "        r.setEmpty();\n"
                "        boolean g = lm instanceof GridLayoutManager;\n"
                "        boolean l = lm instanceof LinearLayoutManager;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 7. playerVideoSurfaceClass (no implements PlayerControls)
            (obf / "C22540jZd.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.jZd */\n"
                "public final class C22540jZd {\n"
                '    private static final String TAG = "PlaylistVideoView";\n'
                '    public void load() { throw new IllegalStateException("onStarted not in correct state to load video"); }\n'
                "}\n",
                encoding="utf-8",
            )

            # 8. deppElementBaseClass + deppContainerInterface (no Orientation!)
            (obf / "C26057lRb.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.lRb */\n"
                "public final class C26057lRb {\n"
                '    private static final String TAG = "LolomoUiBackground";\n'
                '    public static Integer b(AbstractC27597lrz el) { if (el == null) log("server dominantBackgroundColor was invalid"); return null; }\n'
                "}\n",
                encoding="utf-8",
            )
            (obf / "AbstractC27597lrz.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.lrz */\n"
                "public abstract class AbstractC27597lrz {\n"
                "    public abstract String j();\n"
                "    public abstract InterfaceC6276chX.b i();\n"
                "    public final boolean equals(Object o) { return System.identityHashCode(this) == System.identityHashCode(o); }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "InterfaceC27580lri.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.lri */\n"
                "import java.util.List;\n"
                "public interface InterfaceC27580lri {\n"
                "    List a();\n"
                "    default C0999Oq b(AbstractC27597lrz el) { return null; }\n"
                "}\n",
                encoding="utf-8",
            )

            # 9. BottomTab + obfuscated BottomTab implementations (NO BottomTab.Name.Games.INSTANCE!)
            (tabs_dir / "BottomTab.java").write_text(
                "package com.netflix.android.widgetry.widget.tabs;\n"
                "public interface BottomTab {\n"
                "    boolean a();\n"
                "}\n",
                encoding="utf-8",
            )
            # Decoy HomeTab that references "games" route + AppView.browseTitles — MUST be excluded
            (obf / "mEC.java").write_text(
                "package o;\n"
                "import com.netflix.android.widgetry.widget.tabs.BottomTab;\n"
                "public final class mEC implements BottomTab {\n"
                "    public final boolean a() { return true; }\n"
                "    public Object appView() { return AppView.browseTitles; }\n"
                '    public String genreFallback() { return "games"; }\n'
                "}\n",
                encoding="utf-8",
            )
            (obf / "C29001tabG.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.tabG */\n"
                "import com.netflix.android.widgetry.widget.tabs.BottomTab;\n"
                "public final class C29001tabG implements Runnable, BottomTab {\n"
                "    public final void run() {}\n"
                "    public final boolean a() { return true; }\n"
                "    public int title() { return C1234.h._2132017409_res_0x7f140101; }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C29002tabC.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.tabC */\n"
                "import com.netflix.android.widgetry.widget.tabs.BottomTab;\n"
                "public final class C29002tabC implements BottomTab {\n"
                "    public final boolean a() { return true; }\n"
                "    public int title() { return 0x7f140102; }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C29003tabU.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.tabU */\n"
                "import com.netflix.android.widgetry.widget.tabs.BottomTab;\n"
                "public final class C29003tabU implements BottomTab {\n"
                "    public final boolean a() { return true; }\n"
                "    public Object appView() { return AppView.newsFeed; }\n"
                "}\n",
                encoding="utf-8",
            )

            # 10. contentBarBuilderClass & Method (no ContentBarChipKind.CHIP)
            (obf / "C28559mTw.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.mTw */\n"
                "public final class C28559mTw {\n"
                "    public static C28560mTx.c e(C28500a a, C28501b b) {\n"
                '        String x = "contentMenu" + "games" + "new&Hot" + DefaultGenreItem.class;\n'
                "        return null;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 11. MomentsFeatures + PlayerFeatureFlags + Builder (no FeatureExperience.AD_SUPPORTED;
            # outlined bRG.c helper in toString() with constant-folded field so len(labels) != len(this.fields))
            (moments_dir / "UserMarksEpoxyController.java").write_text(
                "package com.netflix.mediaclient.ui.moments.impl;\n"
                "import o.C24100joS;\n"
                "public class UserMarksEpoxyController {\n"
                "    private final C24100joS momentsFeatures;\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C24100joS.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.joS */\n"
                "public final class C24100joS {\n"
                "    public final C1111a a;\n"
                "    public final boolean b() { return true; }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "bRG.java").write_text(
                "package o;\n"
                "public final class bRG {\n"
                "    public static StringBuilder a(String s) { return new StringBuilder(s); }\n"
                "    public static void c(String s1, String s2, StringBuilder sb, boolean z1, boolean z2) {\n"
                "        sb.append(z1);\n"
                "        sb.append(s1);\n"
                "        sb.append(z2);\n"
                "        sb.append(s2);\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C34253oyS.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.oyS */\n"
                "public final class C34253oyS {\n"
                "    public final boolean a;\n"
                "    public final boolean u;\n"
                "    public final boolean t;\n"
                "    public final boolean k;\n"
                "    public final boolean q;\n"
                "    public C34253oyS(boolean z1, boolean z2, boolean z3, boolean z4, boolean z5) {\n"
                "        this.a = z1;\n"
                "        this.u = z2;\n"
                "        this.t = z3;\n"
                "        this.k = z4;\n"
                "        this.q = z5;\n"
                "    }\n"
                "    public C34253oyS copy() { return new C34253oyS(a, u, t, k, q); }\n"
                "    public String toString() {\n"
                "        boolean hoistedT = this.t;\n"
                '        StringBuilder sbA = bRG.a("PlayerFeatureFlags(brightnessControlsSupported=");\n'
                "        sbA.append(false);\n"
                '        sbA.append(", someFlag=");\n'
                '        bRG.c(", momentsEnabled=", ", isMomentsForAdsPlanEnabled=", sbA, this.u, hoistedT);\n'
                '        bRG.c(", liveInteractiveMomentsEnabled=", ", areAnimationsEnabled=", sbA, this.k, this.q);\n'
                '        sbA.append(")");\n'
                "        return sbA.toString();\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (obf / "C34255oyU.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.oyU */\n"
                "public final class C34255oyU {\n"
                "    private final C24100joS q;\n"
                "    public final C34253oyS b() {\n"
                "        C24100joS jos = this.q;\n"
                "        boolean zM = jos.b();\n"
                "        Object obj = jos.a.get();\n"
                "        boolean zAds = ((Boolean) obj).booleanValue();\n"
                "        return new C34253oyS(true, false, zM, zAds, false);\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 12. PlayerActivity -> C33572oma.onCreateView with if-block + obfuscated R inner class
            (player_dir / "PlayerActivity.java").write_text(
                "package com.netflix.mediaclient.ui.player;\n"
                "import o.C33572oma;\n"
                "public class PlayerActivity {\n"
                "    private C33572oma h;\n"
                '    void init() { add(this.h, "player_fragment"); }\n'
                "}\n",
                encoding="utf-8",
            )
            (obf / "C33572oma.java").write_text(
                "package o;\n"
                "/* JADX INFO: renamed from: o.oma */\n"
                "public final class C33572oma {\n"
                "    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle b) {\n"
                "        if (b != null) { container.removeAllViews(); }\n"
                "        return inflater.inflate(C12345abc.e._2131624562_res_0x7f0e0272, container, false);\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            mapping, report = tool.discover_mapping_with_report(root)
            syms = mapping["symbols"]
            expected = {
                "adPlaygraphBrokerClass": "o.kCn",
                "vodAdBlockerClass": "o.kCu",
                "vodAdBlockerMethod": "c",
                "vodAdSegmentClass": "o.kCp",
                "vodAdPlaygraphClass": "o.kCo",
                "adBreakCallbackClass": "o.kCq",
                "pauseAdEventClass": "o.ope$Q",
                "pauseAdMetadataClass": "o.ooY",
                "hawkinsColorClass": "o.gcN",
                "hawkinsColorMethod": "e",
                "hawkinsColorMapClass": "o.gcM",
                "hawkinsColorMapMethod": "d",
                "hawkinsViewColorClass": "o.gdB",
                "hawkinsViewColorMethodSingle": "a",
                "hawkinsViewColorMethodMulti": "c",
                "hawkinsDimenClass": "o.gcU",
                "hawkinsDimenComposeMethod": "g",
                "hawkinsDimenViewMethod": "h",
                "hawkinsTypographyClass": "o.gcZ",
                "hawkinsTypographyMethod": "a",
                "hawkinsViewTypographyClass": "o.gdG",
                "hawkinsViewTypographyMethod": "e",
                "composePaddingValuesClass": "o.Qk",
                "epoxySpacingDecoratorClass": "o.cAb",
                "playerVideoSurfaceClass": "o.jZd",
                "deppElementBaseClass": "o.lrz",
                "deppContainerInterface": "o.lri",
                "deppContainerChildrenMethod": "a",
                "bottomTabGamesClass": "o.tabG",
                "bottomTabClipsClass": "o.tabC",
                "bottomTabUpNextClass": "o.tabU",
                "bottomTabVisibleMethod": "a",
                "contentBarBuilderClass": "o.mTw",
                "contentBarBuilderMethod": "e",
                "momentsFeaturesClass": "o.joS",
                "momentsFeaturesEnabledMethod": "b",
                "playerFeatureFlagsClass": "o.oyS",
                "playerFeatureFlagsBuilderClass": "o.oyU",
                "playerFeatureFlagsBuilderMethod": "b",
                "playerFeatureFlagsMomentsField": "t",
                "playerFeatureFlagsAdsMomentsField": "k",
            }
            for key, expected_val in expected.items():
                with self.subTest(symbol=key):
                    self.assertEqual(expected_val, syms.get(key))

            self.assertEqual("0x7f0b00b9", mapping["resources"]["playerRootViewId"])
            self.assertEqual({"0x7f06003e": "accent"}, mapping["resources"]["colors"])

            checked_prefixes = tuple(expected.keys()) + ("resources.playerRootViewId",)
            unexpected_errs = [
                e for e in report["errors"] if any(e.startswith(p) for p in checked_prefixes)
            ]
            self.assertEqual([], unexpected_errs)

            # Also verify Netflix 9.94.0+ 5-tab layout where Games bottom tab was removed:
            # HomeTab (o.mEC) must NEVER be mis-mapped as bottomTabGamesClass; symbol is omitted cleanly.
            (obf / "C29001tabG.java").unlink()
            mapping_no_games_tab, report_no_games_tab = tool.discover_mapping_with_report(root)
            self.assertNotIn("bottomTabGamesClass", mapping_no_games_tab["symbols"])
            self.assertEqual("o.tabC", mapping_no_games_tab["symbols"].get("bottomTabClipsClass"))
            self.assertEqual("o.tabU", mapping_no_games_tab["symbols"].get("bottomTabUpNextClass"))
            self.assertFalse(
                any(e.startswith("bottomTabGamesClass:") for e in report_no_games_tab["errors"]),
                f"Unexpected bottomTabGamesClass error when all tabs accounted for: {report_no_games_tab['errors']}",
            )

    def test_player_root_view_id_handles_numeric_id_viewbinding_and_xml_fallback(self) -> None:
        """Verify _resolve_player_root_view_id handles raw numeric layout IDs, 1-hop ViewBinding
        helpers, and res/layout XML fallback."""
        for mode in ("decimal_id", "view_binding", "xml_fallback"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmpdir:
                root = Path(tmpdir)
                obf = root / "sources" / "o"
                player_dir = (
                    root / "sources" / "com" / "netflix" / "mediaclient" / "ui" / "player"
                )
                layouts = root / "resources" / "res" / "layout"
                for d in (obf, player_dir, layouts):
                    d.mkdir(parents=True)

                public_map = {
                    ("layout", "player_main"): "0x7f0e0272",
                    ("id", "player_root"): "0x7f0b00c1",
                }
                (layouts / "player_main.xml").write_text(
                    '<?xml version="1.0" encoding="utf-8"?>\n'
                    '<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"\n'
                    '    android:id="@+id/player_root">\n'
                    '    <o.jZd android:layout_width="match_parent" android:layout_height="match_parent" />\n'
                    "</FrameLayout>\n",
                    encoding="utf-8",
                )
                (player_dir / "PlayerActivity.java").write_text(
                    "package com.netflix.mediaclient.ui.player;\n"
                    "public class PlayerActivity {\n"
                    "    private final C33572oma h;\n"
                    '    void init() { add(this.h, "player_fragment"); }\n'
                    "}\n",
                    encoding="utf-8",
                )
                frag_path = obf / "C33572oma.java"
                java_map = {"C33572oma": frag_path}
                if mode == "decimal_id":
                    # 2131624562 == 0x7f0e0272
                    frag_path.write_text(
                        "package o;\n"
                        "public class C33572oma {\n"
                        "    public View onCreateView(LayoutInflater li, ViewGroup vg, Bundle b) {\n"
                        "        return li.inflate(2131624562, vg, false);\n"
                        "    }\n"
                        "}\n",
                        encoding="utf-8",
                    )
                elif mode == "view_binding":
                    vb_path = obf / "C90001vb.java"
                    vb_path.write_text(
                        "package o;\n"
                        "public class C90001vb {\n"
                        "    public static C90001vb a(LayoutInflater li, ViewGroup vg) {\n"
                        "        li.inflate(0x7f0e0272, vg, false);\n"
                        "        return new C90001vb();\n"
                        "    }\n"
                        "}\n",
                        encoding="utf-8",
                    )
                    frag_path.write_text(
                        "package o;\n"
                        "public class C33572oma {\n"
                        "    public View onCreateView(LayoutInflater li, ViewGroup vg, Bundle b) {\n"
                        "        return C90001vb.a(li, vg).root;\n"
                        "    }\n"
                        "}\n",
                        encoding="utf-8",
                    )
                    java_map["C90001vb"] = vb_path
                else:
                    frag_path.write_text(
                        "package o;\n"
                        "public class C33572oma {\n"
                        "    public View onCreateView(LayoutInflater li, ViewGroup vg, Bundle b) {\n"
                        "        return super.onCreateView(li, vg, b);\n"
                        "    }\n"
                        "}\n",
                        encoding="utf-8",
                    )

                res_id, anchor = tool._resolve_player_root_view_id(
                    root,
                    java_map,
                    public_map,
                    player_video_surface_class="o.jZd",
                )
                self.assertEqual("0x7f0b00c1", res_id, f"Failed for {mode}: {anchor}")

    def test_extract_tostring_label_fields_handles_chained_concat_and_outlined_helpers(self) -> None:
        """Verify _extract_tostring_label_fields across chained StringBuilder, '+' concat,
        and outlined D8 helpers even when helper class source is absent and fields are constant-folded."""
        chained_src = (
            "public final class Pff {\n"
            "    public final boolean t;\n"
            "    public final boolean k;\n"
            "    public final String toString() {\n"
            '        StringBuilder sb = new StringBuilder("PlayerFeatureFlags(brightnessControlsSupported=");\n'
            '        sb.append(true).append(", momentsEnabled=").append(this.t)\n'
            '          .append(", isMomentsForAdsPlanEnabled=").append(this.k).append(")");\n'
            "        return sb.toString();\n"
            "    }\n"
            "}\n"
        )
        m1 = tool._extract_tostring_label_fields(chained_src, {}, lambda p: "")
        self.assertEqual("t", m1.get("momentsEnabled"))
        self.assertEqual("k", m1.get("isMomentsForAdsPlanEnabled"))

        concat_src = (
            "public final class Pff {\n"
            "    public final boolean m;\n"
            "    public final boolean a;\n"
            "    public String toString() {\n"
            "        boolean zM = this.m;\n"
            '        return "PlayerFeatureFlags(brightnessControlsSupported=" + false + ", momentsEnabled=" + zM + ", isMomentsForAdsPlanEnabled=" + this.a + ")";\n'
            "    }\n"
            "}\n"
        )
        m2 = tool._extract_tostring_label_fields(concat_src, {}, lambda p: "")
        self.assertEqual("m", m2.get("momentsEnabled"))
        self.assertEqual("a", m2.get("isMomentsForAdsPlanEnabled"))

        outlined_no_helper_src = (
            "public final class Pff {\n"
            "    public final boolean u;\n"
            "    public final boolean t;\n"
            "    public final boolean k;\n"
            "    public final boolean q;\n"
            "    public final String toString() {\n"
            '        StringBuilder sbA = bRG.a("PlayerFeatureFlags(brightnessControlsSupported=");\n'
            '        bRG.c(", momentsEnabled=", ", isMomentsForAdsPlanEnabled=", sbA, this.u, this.t);\n'
            '        bRG.c(", liveInteractiveMomentsEnabled=", ", areAnimationsEnabled=", sbA, this.k, this.q);\n'
            "        return sbA.toString();\n"
            "    }\n"
            "}\n"
        )
        m3 = tool._extract_tostring_label_fields(outlined_no_helper_src, {}, lambda p: "")
        self.assertEqual("t", m3.get("momentsEnabled"))
        self.assertEqual("k", m3.get("isMomentsForAdsPlanEnabled"))

    def test_validate_mapping_rejects_jadx_synthetic_names_missing_pkg_missing_inner_and_duplicates(self) -> None:
        # 1. Missing package dot (e.g. raw JADX stem "oIE" or "C32468oJk")
        for bad_cls in ("oIE", "C32468oJk", "p000o.oJk", "o.C32468oJk", "o.AbstractC34209oyU", "o.InterfaceC32470oJm"):
            with self.subTest(bad_top_level=bad_cls):
                mutated = copy.deepcopy(self.canonical)
                mutated["symbols"]["playerUiStateClass"] = bad_cls
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any("playerUiStateClass" in err for err in errors),
                    f"Expected validation rejection for {bad_cls!r}, got {errors}",
                )

        # 2. Inner-class symbols must contain '$' and must not use JADX synthetic inner names
        for inner_key, bad_val in (
            ("pauseAdEventClass", "o.oyU"),
            ("composeSpacedByClass", "o.Qg"),
            ("playerNextEpisodeSeamlessClass", "o.oJm"),
            ("playerSkipCreditsClickEventClass", "o.oFx"),
            ("playerNextEpisodeClickEventClass", "o.ovx$h$b$C0123b"),
        ):
            with self.subTest(inner_key=inner_key, bad_val=bad_val):
                mutated = copy.deepcopy(self.canonical)
                mutated["symbols"][inner_key] = bad_val
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any(inner_key in err for err in errors),
                    f"Expected inner-class validation error for {inner_key}={bad_val!r}, got {errors}",
                )

        # 3. Duplicate sibling classes must be rejected
        for k1, k2, dup_val in (
            ("playerSvodExperienceClass", "playerInterrupterExperienceClass", "o.oJm$a"),
            ("playerBrightnessChangedEventClass", "playerStartedEventClass", "o.oyU$c"),
            ("playerContinueWatchingClickEventClass", "playerNextEpisodeClickEventClass", "o.oFx$b$a"),
            ("playerUiStateClass", "playerTopBarStateClass", "o.oJk"),
        ):
            with self.subTest(dup_pair=(k1, k2)):
                mutated = copy.deepcopy(self.canonical)
                mutated["symbols"][k1] = dup_val
                mutated["symbols"][k2] = dup_val
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any("duplicates sibling" in err for err in errors),
                    f"Expected duplicate sibling error for {k1}/{k2}, got {errors}",
                )

        # 4. Member symbols must be valid simple Java identifiers
        for member_key, bad_member in (
            ("vodAdBlockerMethod", "o.a"),
            ("playerFeatureFlagsMomentsField", "bad field"),
        ):
            with self.subTest(member_key=member_key, bad_member=bad_member):
                mutated = copy.deepcopy(self.canonical)
                mutated["symbols"][member_key] = bad_member
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any(member_key in err for err in errors),
                    f"Expected identifier error for {member_key}={bad_member!r}, got {errors}",
                )

        # 5. Partial 5-top-level QoL profile (cleaned 9.95.0) and full 14-QoL profile (9.94.0) are valid
        partial_qol = copy.deepcopy(self.canonical)
        partial_qol["symbols"].update(
            {
                "playerUiStateClass": "o.oJk",
                "playerTopBarStateClass": "o.oJi",
                "playerThumbsInputClass": "o.poT",
                "playerContentAdvisoryStateClass": "o.oIE",
                "playerBrightnessSliderStateClass": "o.oIN",
            }
        )
        self.assertEqual([], tool.validate_mapping(partial_qol))

        for profile_path in sorted((REPO_ROOT / "mappings").glob("netflix-*.json")):
            with self.subTest(repo_profile=profile_path.name):
                data = json.loads(profile_path.read_text(encoding="utf-8"))
                self.assertEqual([], tool.validate_mapping(data, require_sha256=True))

    def test_parse_class_spans_handles_closed_siblings_annotations_and_multi_level_nesting(self) -> None:
        src = (
            "package p000o;\n"
            "/* JADX INFO: renamed from: o.oFx, reason: case insensitive filesystem */\n"
            "/* JADX INFO: loaded from: classes4.dex */\n"
            '@Metadata(d1 = {"\\u0000", "nested {braces}"}, mv = {2, 1, 0})\n'
            "public abstract class AbstractC32373oFx {\n"
            "    public static final class ClosedSibling {\n"
            "        public final String toString() { return \"Closed\"; }\n"
            "    }\n"
            "    public static abstract class h extends AbstractC32373oFx {\n"
            "        public static abstract class b extends h {\n"
            "            /* JADX INFO: renamed from: o.oFx$h$b$b */\n"
            "            /* JADX INFO: loaded from: classes4.dex */\n"
            '            @Metadata(d1 = {"a", "b"})\n'
            "            public static final class C0123b extends b {\n"
            '                public final String toString() { return "OnNextEpisodeButtonClick"; }\n'
            "            }\n"
            "            public static final class i extends b {\n"
            '                public final String toString() { return "OnWatchCreditsButtonClick"; }\n'
            "            }\n"
            "        }\n"
            "    }\n"
            '    public String outerOnly() { return "OuterAfterClosed"; }\n'
            "}\n"
        )
        outer_rt = tool._extract_runtime_class_name(src, "AbstractC32373oFx")
        self.assertEqual("o.oFx", outer_rt)
        self.assertEqual(
            "o.oFx$h$b$b",
            tool._extract_inner_runtime_name(src, outer_rt, '"OnNextEpisodeButtonClick"'),
        )
        self.assertEqual(
            "o.oFx$h$b$i",
            tool._extract_inner_runtime_name(src, outer_rt, '"OnWatchCreditsButtonClick"'),
        )
        # Marker in outer class AFTER a closed sibling inner class must NOT be attributed to ClosedSibling
        self.assertIsNone(
            tool._extract_inner_runtime_name(src, outer_rt, '"OuterAfterClosed"')
        )

    @staticmethod
    def _write_minimal_manifest_and_resources(root: Path) -> Path:
        p000o = root / "sources" / "p000o"
        values = root / "resources" / "res" / "values"
        p000o.mkdir(parents=True, exist_ok=True)
        values.mkdir(parents=True, exist_ok=True)
        (root / "resources" / "AndroidManifest.xml").write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:versionCode="74917"\n'
            '    android:versionName="9.95.0 build 3 74917"\n'
            '    package="com.netflix.mediaclient" />\n',
            encoding="utf-8",
        )
        (values / "public.xml").write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n<resources />\n',
            encoding="utf-8",
        )
        (values / "colors.xml").write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n<resources />\n',
            encoding="utf-8",
        )
        return p000o

    def test_qol_discovery_resolves_all_14_nested_and_renamed_runtime_classes_and_cross_validates(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)

            # 1. ThumbsButtonsInput (JADX renamed C35812poT -> o.poT)
            (p000o / "C35812poT.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.poT, reason: case insensitive filesystem */\n"
                "public final class C35812poT {\n"
                "    public final String a;\n"
                "    public C35812poT(String str) { this.a = str; }\n"
                '    public final String toString() { return "ThumbsButtonsInput(topLevelVideoId=" + this.a + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )

            # 2. PlayerTopBarState (C32466oJi -> o.oJi) referencing C35812poT
            (p000o / "C32466oJi.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oJi, reason: case insensitive filesystem */\n"
                "public final class C32466oJi {\n"
                "    public final boolean a;\n"
                "    public final C35812poT b;\n"
                "    public C32466oJi(boolean z, C35812poT thumbs) { this.a = z; this.b = thumbs; }\n"
                '    public final String toString() { return "PlayerTopBarState(isVisible=" + this.a + ", thumbsButtonsInput=" + this.b + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )

            # 3. ContentAdvisoryState (oIE -> o.oIE) with Map, boolean, and advisory model field
            (p000o / "oIE.java").write_text(
                "package p000o;\n"
                "import java.util.Map;\n"
                "public final class oIE {\n"
                "    public final String a;\n"
                "    public final String b;\n"
                "    public final Map c;\n"
                "    public final boolean d;\n"
                "    public final C32400oIA e;\n"
                "    public oIE(String s1, String s2, Map map, boolean z, C32400oIA model) {\n"
                "        this.a = s1; this.b = s2; this.c = map; this.d = z; this.e = model;\n"
                "    }\n"
                '    public final String toString() { return "ContentAdvisoryState(videoId=" + this.a + ", isAdvisoryDisabled=" + this.d + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )

            # 4. PlayerBrightnessSliderState (oIN -> o.oIN) with float first param
            (p000o / "oIN.java").write_text(
                "package p000o;\n"
                "public final class oIN {\n"
                "    public final float a;\n"
                "    public final boolean b;\n"
                "    public oIN(float f, boolean z) { this.a = f; this.b = z; }\n"
                '    public final String toString() { return "PlayerBrightnessSliderState(value=" + this.a + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )

            # 5. PlayerEvent outer class (AbstractC34209oyU -> o.oyU) with pauseAdEventClass + brightness + started
            (p000o / "AbstractC34209oyU.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oyU, reason: case insensitive filesystem */\n"
                "public abstract class AbstractC34209oyU {\n"
                "    public static final class ClosedA extends AbstractC34209oyU {\n"
                '        public String toString() { return "Other"; }\n'
                "    }\n"
                "    /* JADX INFO: renamed from: o.oyU$U */\n"
                "    public static final class U extends AbstractC34209oyU {\n"
                '        public final String toString() { return "PlayerPaused(pauseAdsPlayerData=" + e + ")"; }\n'
                "    }\n"
                "    public static final class C extends AbstractC34209oyU {\n"
                "        public final float a;\n"
                "        public C(float f) { this.a = f; }\n"
                '        public final String toString() { return "PlayerBrightnessChangedEvent(newBrightnessValue=" + this.a + ")"; }\n'
                "    }\n"
                "    public static final class ag extends AbstractC34209oyU {\n"
                "        public final Object a;\n"
                "        public final float b;\n"
                "        public ag(Object item, float f) { this.a = item; this.b = f; }\n"
                '        public final String toString() { return "PlayerStarted(playbackItem=" + this.a + ", brightnessValue=" + this.b + ")"; }\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 6. PlayerExperience outer interface (InterfaceC32470oJm -> o.oJm) with depth-1 & depth-2 inners
            (p000o / "InterfaceC32470oJm.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oJm, reason: case insensitive filesystem */\n"
                "public interface InterfaceC32470oJm {\n"
                "    public static final class i implements InterfaceC32470oJm {\n"
                '        public final String toString() { return "Svod(skipCreditsType=" + a + ", isSkipCreditsVisible=" + b + ")"; }\n'
                "    }\n"
                "    public static final class e implements InterfaceC32470oJm {\n"
                '        public final String toString() { return "Interrupter(isPlayFromBeginningButtonVisible=" + a + ")"; }\n'
                "    }\n"
                "    public interface g extends InterfaceC32470oJm {\n"
                "        public static final class e implements g {\n"
                "            public final String a;\n"
                "            public final C35812poT b;\n"
                "            public e(String bg, C35812poT thumbs) { this.a = bg; this.b = thumbs; }\n"
                '            public final String toString() { return "NextEpisodeSeamless(backgroundImageUrl=" + this.a + ", thumbsButtonsInput=" + this.b + ")"; }\n'
                "        }\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 7. PlayerClickEvents outer abstract class (AbstractC32373oFx -> o.oFx) with depth 2-3 inners
            (p000o / "AbstractC32373oFx.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oFx, reason: case insensitive filesystem */\n"
                "public abstract class AbstractC32373oFx {\n"
                "    public static abstract class f extends AbstractC32373oFx {\n"
                "        public static final class d extends f {\n"
                "            public final Object a;\n"
                "            public d(Object skipType) { this.a = skipType; }\n"
                '            public final String toString() { return "OnSkipCreditsButtonClick(skipCreditsType=" + this.a + ")"; }\n'
                "        }\n"
                "    }\n"
                "    public static abstract class c extends AbstractC32373oFx {\n"
                "        public static final class a extends c {\n"
                "            public static final a d = new a();\n"
                '            public final String toString() { return "OnContinueWatchingClick"; }\n'
                "        }\n"
                "    }\n"
                "    public static abstract class h extends AbstractC32373oFx {\n"
                "        public static abstract class b extends h {\n"
                "            /* JADX INFO: renamed from: o.oFx$h$b$b */\n"
                "            public static final class C0001b extends b {\n"
                "                public static final C0001b d = new C0001b();\n"
                '                public final String toString() { return "OnNextEpisodeButtonClick"; }\n'
                "            }\n"
                "            public static final class i extends b {\n"
                "                public static final i a = new i();\n"
                '                public final String toString() { return "OnWatchCreditsButtonClick"; }\n'
                "            }\n"
                "        }\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # Decoy file referencing "OnContinueWatchingClick" outside toString() — must be ignored
            (p000o / "C99998decoy.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.dec */\n"
                "public final class C99998decoy {\n"
                "    public static final class Inner {\n"
                '        public void log() { String s = "OnContinueWatchingClick"; }\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            # 8. PlayerUiState (C32468oJk -> o.oJk) referencing TopBar, AdvisoryModel, BrightnessSlider, Experience
            (p000o / "C32468oJk.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oJk, reason: case insensitive filesystem */\n"
                "public final class C32468oJk {\n"
                "    public final C32466oJi a;\n"
                "    public final C32400oIA b;\n"
                "    public final oIN c;\n"
                "    public final InterfaceC32470oJm d;\n"
                "    public C32468oJk(C32466oJi topBar, C32400oIA adv, oIN bright, InterfaceC32470oJm exp,\n"
                "                     boolean f1, boolean f2, int f3, String f4, Object f5, Object sink) {\n"
                "        this.a = topBar; this.b = adv; this.c = bright; this.d = exp;\n"
                "    }\n"
                '    public final String toString() { return "PlayerUiState(topBarState=" + this.a + ", eventSink=" + null + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )

            mapping, report = tool.discover_mapping_with_report(root)
            syms = mapping["symbols"]
            expected_qol = {
                "playerUiStateClass": "o.oJk",
                "playerTopBarStateClass": "o.oJi",
                "playerThumbsInputClass": "o.poT",
                "playerContentAdvisoryStateClass": "o.oIE",
                "playerBrightnessSliderStateClass": "o.oIN",
                "playerBrightnessChangedEventClass": "o.oyU$C",
                "playerStartedEventClass": "o.oyU$ag",
                "playerSvodExperienceClass": "o.oJm$i",
                "playerInterrupterExperienceClass": "o.oJm$e",
                "playerNextEpisodeSeamlessClass": "o.oJm$g$e",
                "playerSkipCreditsClickEventClass": "o.oFx$f$d",
                "playerContinueWatchingClickEventClass": "o.oFx$c$a",
                "playerNextEpisodeClickEventClass": "o.oFx$h$b$b",
                "playerWatchCreditsClickEventClass": "o.oFx$h$b$i",
            }
            for key, expected_val in expected_qol.items():
                with self.subTest(qol_symbol=key):
                    self.assertEqual(expected_val, syms.get(key))

            self.assertEqual(14, report["qolResolvedCount"])
            qol_and_xcheck_errs = [
                e
                for e in report["errors"]
                if e.startswith(("player", "cross-check[", "symbols."))
                and not e.startswith(
                    (
                        "playerActivityClass:",
                        "playerOverlayHostClass:",
                        "playerAuxHostClass:",
                        "playerVideoSurfaceClass:",
                        "playerVideoCanvasClass:",
                        "playerFeatureFlags",
                    )
                )
            ]
            self.assertEqual([], qol_and_xcheck_errs)
            self.assertTrue(
                any("playerTopBarStateClass (o.oJi) references playerThumbsInputClass (o.poT)" in c for c in report["crossChecks"]),
                f"Expected thumbs cross-check confirmation in {report['crossChecks']}",
            )
            self.assertTrue(
                any("playerNextEpisodeSeamlessClass (o.oJm$g$e) references playerThumbsInputClass (o.poT)" in c for c in report["crossChecks"]),
                f"Expected seamless thumbs cross-check confirmation in {report['crossChecks']}",
            )

    def test_qol_cross_validation_fails_loudly_on_thumbs_mismatch_ambiguity_or_missing_sibling(self) -> None:
        # Case A: PlayerTopBarState does NOT declare a field/ctor param of type playerThumbsInputClass
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C35812poT.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.poT */\n"
                "public final class C35812poT {\n"
                '    public final String toString() { return "ThumbsButtonsInput(topLevelVideoId=1)"; }\n'
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C32466oJi.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oJi */\n"
                "public final class C32466oJi {\n"
                "    public final String wrongType;\n"
                "    public C32466oJi(boolean z, String s) { this.wrongType = s; }\n"
                '    public final String toString() { return "PlayerTopBarState(isVisible=true, thumbsButtonsInput=" + this.wrongType + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )
            _, report = tool.discover_mapping_with_report(root)
            self.assertTrue(
                any("cross-check[playerTopBarStateClass->playerThumbsInputClass]" in e for e in report["errors"]),
                f"Expected thumbs cross-check error, got {report['errors']}",
            )

        # Case B: Ambiguous ThumbsButtonsInput candidates must error instead of silent first-match-wins
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            for stem, rt in (("C10001aaA", "o.aaA"), ("C10002bbB", "o.bbB")):
                (p000o / f"{stem}.java").write_text(
                    "package p000o;\n"
                    f"/* JADX INFO: renamed from: {rt} */\n"
                    f"public final class {stem} {{\n"
                    '    public final String toString() { return "ThumbsButtonsInput(topLevelVideoId=1)"; }\n'
                    "}\n",
                    encoding="utf-8",
                )
            _, report = tool.discover_mapping_with_report(root)
            self.assertTrue(
                any(e.startswith("playerThumbsInputClass: ambiguous") for e in report["errors"]),
                f"Expected ambiguity error for playerThumbsInputClass, got {report['errors']}",
            )

        # Case C: PlayerUiState present while sibling QoL symbols are missing must error loudly
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C32468oJk.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oJk */\n"
                "public final class C32468oJk {\n"
                "    public C32468oJk(Object a, Object b, Object c, Object d, Object e,\n"
                "                     Object f, Object g, Object h, Object i, Object sink) {}\n"
                '    public final String toString() { return "PlayerUiState(topBarState=null, eventSink=null)"; }\n'
                "}\n",
                encoding="utf-8",
            )
            _, report = tool.discover_mapping_with_report(root)
            self.assertTrue(
                any(e.startswith("playerThumbsInputClass: unresolved while playerUiStateClass") for e in report["errors"]),
                f"Expected missing QoL sibling error, got {report['errors']}",
            )

        # Case D: Partial QoL (e.g. ThumbsButtonsInput present without PlayerUiState) must ALSO error loudly
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C35812poT.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.poT */\n"
                "public final class C35812poT {\n"
                '    public final String toString() { return "ThumbsButtonsInput(topLevelVideoId=1)"; }\n'
                "}\n",
                encoding="utf-8",
            )
            _, report = tool.discover_mapping_with_report(root)
            self.assertTrue(
                any(e.startswith("playerUiStateClass: unresolved while playerThumbsInputClass") for e in report["errors"]),
                f"Expected missing PlayerUiState completeness error, got {report['errors']}",
            )

    def test_all_groups_cross_validation_and_ambiguity_rejection(self) -> None:
        """Verify strict cross-validation and ambiguity rejection across Groups 1-7 & global invariants."""
        # Group 1: unrelated SuspendLambda with .bookmarkMs must NOT match pauseAdMetadataClass,
        # and ambiguous inner pauseAdEventClass / adBreakCallbackClass must error loudly.
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C99999zzz.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.zzz */\n"
                "public final class C99999zzz extends SuspendLambda {\n"
                "    public final Object invokeSuspend(Object obj) { long b = x.bookmarkMs; return null; }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "AbstractC33761ope.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.ope */\n"
                "public abstract class AbstractC33761ope {\n"
                "    public static final class A extends AbstractC33761ope {\n"
                '        public final String toString() { return "PlayerPaused(pauseAdsPlayerData=" + a + ")"; }\n'
                "    }\n"
                "    public static final class B extends AbstractC33761ope {\n"
                '        public final String toString() { return "PlayerPaused(pauseAdsPlayerData=" + b + ")"; }\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            mapping, report = tool.discover_mapping_with_report(root)
            self.assertNotIn("pauseAdMetadataClass", mapping["symbols"])
            self.assertNotIn("pauseAdEventClass", mapping["symbols"])
            self.assertTrue(
                any(e.startswith("pauseAdMetadataClass: 0 candidates") for e in report["errors"]),
                f"Expected pauseAdMetadataClass rejection, got {report['errors']}",
            )
            self.assertTrue(
                any(e.startswith("pauseAdEventClass: ambiguous") for e in report["errors"]),
                f"Expected pauseAdEventClass ambiguity error, got {report['errors']}",
            )

        # Group 2: Hawkins token-type mismatch, Composer mismatch, and hawkinsTypographyMethod return-type check
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C1642aXn.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.aXn */\n"
                "public final class C1642aXn {\n"
                '    public String toString() { return "TextStyle(color=" + a + ", fontWeight=" + b + ", lineHeight=" + c; }\n'
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C14580gcZ.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.gcZ */\n"
                "public final class C14580gcZ {\n"
                "    public static final String wrongRet(Token.f tok, InterfaceC2900avP composer) {\n"
                '        if (tok == null) throw new IllegalStateException(" typography values");\n'
                '        return "";\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C14575gcU.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.gcU */\n"
                "public final class C14575gcU {\n"
                "    public static final float g(Token.e tok, InterfaceC2900avP composer) {\n"
                '        if (tok == null) throw new IllegalStateException("Could not find base dimension values");\n'
                "        return 0.0f;\n"
                "    }\n"
                "    public static float h(Token.wrong tok) { return 0.0f; }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C14568gcN.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.gcN */\n"
                "public final class C14568gcN {\n"
                "    public static final long e(Token.b tok, InterfaceC9999wrong composer) {\n"
                '        if (tok == null) throw new IllegalStateException("Could not find base color values");\n'
                "        return 0L;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            mapping, report = tool.discover_mapping_with_report(root)
            self.assertNotIn("hawkinsTypographyMethod", mapping["symbols"])
            self.assertTrue(
                any(e.startswith("hawkinsTypographyMethod: 0 matches") for e in report["errors"]),
                f"Expected strict composeTextStyleClass return-type rejection, got {report['errors']}",
            )
            self.assertTrue(
                any("cross-check[HawkinsDimenToken(compose/view)]" in e for e in report["errors"]),
                f"Expected Hawkins dimen token mismatch error, got {report['errors']}",
            )
            self.assertTrue(
                any("cross-check[HawkinsComposerType]" in e for e in report["errors"]),
                f"Expected Hawkins Composer mismatch error, got {report['errors']}",
            )

        # Group 3 & 4: SnapshotState supports split R8 getValue()/setValue(Object) names (a() + e(Object))
        # and FAILS loudly if setValue(Object) is missing; FontWeight inner int field must be ignored;
        # BorderStrokeFactory supports arbitrary param names (j2, f2) and rejects non-(float, long) signatures;
        # ambiguous composeSpacedByClass inner classes must FAIL.
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C1001aBD.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.aBD */\n"
                "public final class C1001aBD {\n"
                "    public final Object a() { return null; }\n"
                "    public final void e(Object o) {}\n"
                '    public String toString() { return "MutableState(value=" + a() + ")@"; }\n'
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C1002bcy.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.bcy */\n"
                "public final class C1002bcy {\n"
                "    public final int h;\n"
                "    public static final class Inner { public final int decoy = 1; }\n"
                '    public C1002bcy(int w) { if (w < 1) throw new IllegalArgumentException("Font weight can be in range [1, 1000]. Current value: " + w); this.h = w; }\n'
                '    public String toString() { return "FontWeight(weight=" + this.h + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C1003bs.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.bs */\n"
                "public final class C1003bs {\n"
                "    public C1003bs(float f, long j) {}\n"
                '    public String toString() { return "BorderStroke(width=" + 0 + ")"; }\n'
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C1004bsf.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.bsf */\n"
                "public final class C1004bsf {\n"
                "    public static final C1003bs a(long j2, float f2) { return new C1003bs(f2, j2); }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C1005arr.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.arr */\n"
                "public final class C1005arr {\n"
                '    public String toString() { return "Arrangement#SpaceAround"; }\n'
                "    public static final class f {\n"
                '        public String toString() { return "Arrangement#spacedAligned(" + 1 + ")"; }\n'
                "    }\n"
                "    public static final class g {\n"
                '        public String toString() { return "Arrangement#spacedAligned(" + 2 + ")"; }\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            mapping, report = tool.discover_mapping_with_report(root)
            self.assertEqual("a", mapping["symbols"].get("composeSnapshotStateMethod"))
            self.assertEqual("e", mapping["symbols"].get("composeSnapshotStateSetMethod"))
            self.assertTrue(
                any("declares Object a() and void e(Object) (split R8 names)" in c for c in report["crossChecks"]),
                f"Expected split SnapshotState cross-check, got {report['crossChecks']}",
            )
            self.assertEqual("h", mapping["symbols"].get("composeFontWeightValueField"))
            self.assertEqual("o.bsf", mapping["symbols"].get("composeBorderStrokeFactoryClass"))
            self.assertNotIn("composeSpacedByClass", mapping["symbols"])
            self.assertTrue(
                any(e.startswith("composeSpacedByClass: ambiguous") for e in report["errors"]),
                f"Expected composeSpacedByClass ambiguity error, got {report['errors']}",
            )

            # Removing setter must fail composeSnapshotStateSetMethod loudly
            (p000o / "C1001aBD.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.aBD */\n"
                "public final class C1001aBD {\n"
                "    public final Object a() { return null; }\n"
                '    public String toString() { return "MutableState(value=" + a() + ")@"; }\n'
                "}\n",
                encoding="utf-8",
            )
            mapping_noset, report_noset = tool.discover_mapping_with_report(root)
            self.assertEqual("a", mapping_noset["symbols"].get("composeSnapshotStateMethod"))
            self.assertNotIn("composeSnapshotStateSetMethod", mapping_noset["symbols"])
            self.assertTrue(
                any(e.startswith("composeSnapshotStateSetMethod: 0 matches") for e in report_noset["errors"]),
                f"Expected missing setter error, got {report_noset['errors']}",
            )

        # Group 1 (9.95+ non-SuspendLambda emitter): pauseAdMetadataClass resolves unique PlayerPaused/PauseAdsPlayerData emitter
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "AbstractC34209oyU.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oyU */\n"
                "public abstract class AbstractC34209oyU {\n"
                "    public static final class U extends AbstractC34209oyU {\n"
                '        public final String toString() { return "PlayerPaused(pauseAdsPlayerData=" + e + ")"; }\n'
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C34033ovD.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.ovD */\n"
                "public final class C34033ovD {\n"
                "    public void onPause() {\n"
                "        PauseAdsPlayerData d = new PauseAdsPlayerData(0L);\n"
                "        bus.emit(new AbstractC34209oyU.U(d));\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            # Distractor SuspendLambda with only .bookmarkMs must still be ignored
            (p000o / "C99999zzz.java").write_text(
                "package p000o;\n"
                "public final class C99999zzz extends SuspendLambda {\n"
                "    public final Object invokeSuspend(Object obj) { long b = x.bookmarkMs; return null; }\n"
                "}\n",
                encoding="utf-8",
            )
            mapping_pm, report_pm = tool.discover_mapping_with_report(root)
            self.assertEqual("o.oyU$U", mapping_pm["symbols"].get("pauseAdEventClass"))
            self.assertEqual("o.ovD", mapping_pm["symbols"].get("pauseAdMetadataClass"))
            self.assertTrue(
                any("pauseAdMetadataClass (o.ovD) emits pause-ad" in c for c in report_pm["crossChecks"]),
                f"Expected pause-ad emitter cross-check, got {report_pm['crossChecks']}",
            )

        # Group 5, 6, 7: Epoxy without 4-arg method fails; ViewOutlineHelper not constructing provider fails;
        # PinotSectionData with annotated/implementing LoggingData inner class resolves cleanly.
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            p000o = self._write_minimal_manifest_and_resources(root)
            (p000o / "C2001ep.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.ep */\n"
                "public final class C2001ep {\n"
                "    public void notOffsets(RecyclerView rv, Rect r, View v) {\n"
                "        boolean a = rv instanceof GridLayoutManager; boolean b = rv instanceof LinearLayoutManager;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C2002oh.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.oh */\n"
                "public final class C2002oh {\n"
                '    public void apply(View v) { String s = "|false|"; ViewOutlineProvider p = null; v.setClipToOutline(true); }\n'
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C2003op.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.op */\n"
                "public final class C2003op extends ViewOutlineProvider {\n"
                "    private int a;\n"
                "    private boolean b;\n"
                "    private Rect c = new Rect();\n"
                "    public void getOutline(View view, Outline outline) {\n"
                "        int h = view.getMeasuredHeight() - view.getPaddingBottom();\n"
                "        outline.setRoundRect(rect, a);\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            (p000o / "C2004pin.java").write_text(
                "package p000o;\n"
                "/* JADX INFO: renamed from: o.pin */\n"
                "public final class C2004pin {\n"
                "    public final C0001a d;\n"
                "    /* JADX INFO: renamed from: o.pin$a */\n"
                '    @Metadata(d1 = {"x"})\n'
                "    public static final class C0001a implements java.io.Serializable {\n"
                "        public final String b;\n"
                '        public final String toString() { return "LoggingData(__typename=" + "x" + ", feature=" + this.b + ")"; }\n'
                "    }\n"
                '    public final String toString() { StringBuilder sb = new StringBuilder("PinotSectionData(__typename="); sb.append("x"); sb.append(", loggingData="); sb.append(this.d); return sb.toString(); }\n'
                "}\n",
                encoding="utf-8",
            )
            mapping, report = tool.discover_mapping_with_report(root)
            self.assertNotIn("epoxySpacingDecoratorClass", mapping["symbols"])
            self.assertTrue(
                any(e.startswith("epoxySpacingDecoratorClass: 0 candidates") for e in report["errors"]),
                f"Expected epoxy 4-arg signature rejection, got {report['errors']}",
            )
            self.assertTrue(
                any("cross-check[viewOutlineHelperClass->viewOutlineProviderClass]" in e for e in report["errors"]),
                f"Expected outline helper->provider cross-check failure, got {report['errors']}",
            )
            self.assertEqual("o.pin", mapping["symbols"].get("pinotSectionDataClass"))
            self.assertEqual("d", mapping["symbols"].get("pinotSectionLoggingField"))
            self.assertEqual("b", mapping["symbols"].get("pinotLoggingFeatureField"))

    def test_validate_mapping_rejects_duplicates_across_all_8_groups_and_tools_have_no_forbidden_symbols(self) -> None:
        for k1, k2, dup_val in (
            ("vodAdBlockerClass", "pauseAdMetadataClass", "o.kAA"),
            ("hawkinsColorClass", "hawkinsDimenClass", "o.giC"),
            ("composeTextStyleClass", "composeFontWeightClass", "o.baY"),
            ("composeCornerClass", "composeShapeFactoryClass", "o.Zc"),
            ("viewOutlineHelperClass", "viewOutlineProviderClass", "o.egz"),
            ("playerVideoSurfaceClass", "playerVideoCanvasClass", "o.kgz"),
            ("deppElementBaseClass", "deppFilterRegistryClass", "o.lzP"),
            ("bottomTabClipsClass", "bottomTabUpNextClass", "o.psW"),
        ):
            with self.subTest(dup_class_pair=(k1, k2)):
                mutated = copy.deepcopy(self.canonical)
                mutated["symbols"][k1] = dup_val
                mutated["symbols"][k2] = dup_val
                errors = tool.validate_mapping(mutated)
                self.assertTrue(
                    any("duplicates sibling" in err for err in errors),
                    f"Expected duplicate sibling error for {k1}/{k2}, got {errors}",
                )

        # Same-class boolean fields on PlayerFeatureFlags cannot collide
        mutated_fld = copy.deepcopy(self.canonical)
        mutated_fld["symbols"]["playerFeatureFlagsMomentsField"] = "p"
        mutated_fld["symbols"]["playerFeatureFlagsAdsMomentsField"] = "p"
        fld_errors = tool.validate_mapping(mutated_fld)
        self.assertTrue(
            any("duplicates same-class field" in err for err in fld_errors),
            f"Expected duplicate same-class field error, got {fld_errors}",
        )

        # Ensure forbidden symbols never appear anywhere in tools/
        for tool_file in sorted((REPO_ROOT / "tools").glob("*.py")):
            src = tool_file.read_text(encoding="utf-8")
            for forbidden in ("dQb", "dQc", "dQh", "classes6.dex"):
                with self.subTest(file=tool_file.name, forbidden=forbidden):
                    self.assertNotIn(forbidden, src)

    def test_update_netflix_mappings_workflow_auto_merge_configuration(self) -> None:
        workflow_path = REPO_ROOT / ".github" / "workflows" / "update-netflix-mappings.yml"
        yml = workflow_path.read_text(encoding="utf-8")
        for expected_snippet in (
            "contents: write",
            "pull-requests: write",
            "actions: write",
            "auto_merge:",
            "AUTO_MERGE:",
            "secrets.AUTO_MERGE_TOKEN || secrets.GITHUB_TOKEN",
            'gh pr merge "$PR_NUMBER" --repo "$REPO" --squash --delete-branch',
            'gh pr merge "$PR_NUMBER" --repo "$REPO" --auto --squash --delete-branch',
            'gh workflow run android-build.yml --repo "$REPO" --ref main',
            "PlayerUiState(topBarState=",
            "ThumbsButtonsInput(topLevelVideoId=",
        ):
            with self.subTest(snippet=expected_snippet):
                self.assertIn(expected_snippet, yml)


class SyncNetflixRegistryTests(unittest.TestCase):
    """Unit tests for tools/sync_netflix_registry.py."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.canonical = json.loads(CANONICAL_993_PATH.read_text(encoding="utf-8"))
        cls.registry_template = REGISTRY_JAVA_PATH.read_text(encoding="utf-8")

    def test_current_repo_registry_is_in_sync(self) -> None:
        result = sync_tool.sync_registry(
            mappings_dir=REPO_ROOT / "mappings",
            index_path=INDEX_JSON_PATH,
            registry_java_path=REGISTRY_JAVA_PATH,
            check=True,
        )
        self.assertTrue(
            result["inSync"],
            f"Repo registry is out of sync: {result['diffs']}",
        )
        self.assertFalse(result["indexChanged"])
        self.assertFalse(result["javaChanged"])
        self.assertEqual(0, sync_tool.main(["--check"]))
        registry_text = REGISTRY_JAVA_PATH.read_text(encoding="utf-8")
        self.assertIn("NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS", registry_text)
        self.assertIn("NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS", registry_text)
        self.assertNotIn('symbols.put("playerThumbsInputClass"', registry_text)
        self.assertNotIn('symbols.put("playerUiStateClass"', registry_text)

    def test_multi_profile_sync_orders_newest_first_and_preserves_older_profile(self) -> None:
        profile_993 = copy.deepcopy(self.canonical)
        profile_994 = copy.deepcopy(self.canonical)
        profile_994["versionName"] = "9.94.0"
        profile_994["versionCode"] = 75000
        profile_994["classes4Sha256"] = "b" * 64
        profile_994["symbols"]["vodAdBlockerClass"] = "o.kAA"

        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            mappings_dir = tmp / "mappings"
            mappings_dir.mkdir()
            (mappings_dir / "netflix-9.93.0-74889.json").write_text(
                json.dumps(profile_993, indent=2) + "\n",
                encoding="utf-8",
            )
            (mappings_dir / "netflix-9.94.0-75000.json").write_text(
                json.dumps(profile_994, indent=2) + "\n",
                encoding="utf-8",
            )

            java_path = tmp / "NetflixBuildRegistry.java"
            java_path.write_text(self.registry_template, encoding="utf-8")
            index_path = mappings_dir / "index.json"

            result = sync_tool.sync_registry(
                mappings_dir=mappings_dir,
                index_path=index_path,
                registry_java_path=java_path,
                check=False,
            )
            self.assertEqual(2, result["profileCount"])
            self.assertEqual("9.94.0", result["latestVersionName"])
            self.assertEqual(75000, result["latestVersionCode"])
            self.assertEqual("b" * 64, result["latestClasses4Sha256"])
            self.assertTrue(result["indexChanged"])
            self.assertTrue(result["javaChanged"])

            # Verify generated index.json puts 9.94.0 first and preserves 9.93.0.
            index_data = json.loads(index_path.read_text(encoding="utf-8"))
            self.assertEqual(1, index_data["schemaVersion"])
            self.assertEqual("9.94.0", index_data["latestVersionName"])
            self.assertEqual(75000, index_data["latestVersionCode"])
            self.assertEqual("b" * 64, index_data["latestClasses4Sha256"])
            self.assertEqual(2, len(index_data["profiles"]))
            self.assertEqual("9.94.0", index_data["profiles"][0]["versionName"])
            self.assertEqual(75000, index_data["profiles"][0]["versionCode"])
            self.assertEqual("netflix-9.94.0-75000.json", index_data["profiles"][0]["file"])
            self.assertEqual("9.93.0", index_data["profiles"][1]["versionName"])
            self.assertEqual(74889, index_data["profiles"][1]["versionCode"])
            self.assertEqual("netflix-9.93.0-74889.json", index_data["profiles"][1]["file"])

            # Verify generated NetflixBuildRegistry.java adds 9.94.0 first while preserving 9.93.0.
            generated_java = java_path.read_text(encoding="utf-8")
            add_994 = "profiles.add(buildNetflix_9_94_0_75000Profile());"
            add_993 = "profiles.add(buildNetflix_9_93_0_74889Profile());"
            self.assertIn(add_994, generated_java)
            self.assertIn(add_993, generated_java)
            self.assertLess(generated_java.index(add_994), generated_java.index(add_993))
            self.assertIn("private static NetflixMappingProfile buildNetflix_9_94_0_75000Profile()", generated_java)
            self.assertIn("private static NetflixMappingProfile buildNetflix_9_93_0_74889Profile()", generated_java)
            self.assertIn('"o.kAA"', generated_java)
            self.assertIn('"o.jHW"', generated_java)

            # Re-checking after sync must pass cleanly; mutating index must fail --check.
            check_ok = sync_tool.sync_registry(
                mappings_dir=mappings_dir,
                index_path=index_path,
                registry_java_path=java_path,
                check=True,
            )
            self.assertTrue(check_ok["inSync"])

            index_path.write_text("{}\n", encoding="utf-8")
            check_stale = sync_tool.sync_registry(
                mappings_dir=mappings_dir,
                index_path=index_path,
                registry_java_path=java_path,
                check=True,
            )
            self.assertFalse(check_stale["inSync"])
            self.assertTrue(check_stale["indexChanged"])


class FetchNetflixApkTests(unittest.TestCase):
    """Unit tests for tools/fetch_netflix_apk.py."""

    @staticmethod
    def _write_synthetic_apk(target: Path, entries: dict[str, bytes]) -> None:
        with zipfile.ZipFile(target, "w") as zf:
            for name, content in entries.items():
                zf.writestr(name, content)

    def test_extract_base_apk_handles_standalone_bundle_and_split_directory(self) -> None:
        dex_bytes = b"dex\n039\x00synthetic-netflix-classes4-payload"
        expected_sha = hashlib.sha256(dex_bytes).hexdigest()
        manifest_bytes = b"synthetic-binary-android-manifest"

        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)

            # (a) Standalone synthetic APK
            standalone_apk = tmp / "standalone.apk"
            self._write_synthetic_apk(
                standalone_apk,
                {
                    "AndroidManifest.xml": manifest_bytes,
                    "classes.dex": b"primary",
                    "classes4.dex": dex_bytes,
                },
            )
            out_standalone = tmp / "out-standalone"
            extracted_a = fetch_tool.extract_base_apk(standalone_apk, out_standalone)
            self.assertEqual(out_standalone / "netflix-base.apk", extracted_a)
            meta_a = fetch_tool.build_apk_metadata(extracted_a, index_path=INDEX_JSON_PATH)
            self.assertEqual(expected_sha, meta_a["classes4Sha256"])
            self.assertFalse(meta_a["alreadyMapped"])

            # (b) Synthetic .xapk / .apks bundle containing base.apk + config.arm64_v8a.apk
            split_arm64 = tmp / "config.arm64_v8a.apk"
            self._write_synthetic_apk(
                split_arm64,
                {
                    "AndroidManifest.xml": manifest_bytes,
                    "lib/arm64-v8a/libdummy.so": b"elf",
                },
            )
            for ext in (".xapk", ".apks"):
                bundle_path = tmp / f"netflix-bundle{ext}"
                with zipfile.ZipFile(bundle_path, "w") as zf:
                    zf.write(split_arm64, arcname="config.arm64_v8a.apk")
                    zf.write(standalone_apk, arcname="base.apk")
                    zf.writestr("manifest.json", b'{"package_name":"com.netflix.mediaclient"}')

                out_bundle = tmp / f"out-{ext.lstrip('.')}"
                extracted_b = fetch_tool.extract_base_apk(bundle_path, out_bundle)
                self.assertEqual(out_bundle / "netflix-base.apk", extracted_b)
                meta_b = fetch_tool.build_apk_metadata(extracted_b, index_path=INDEX_JSON_PATH)
                self.assertEqual(expected_sha, meta_b["classes4Sha256"])

            # (c) Directory of split APKs
            split_dir = tmp / "splits"
            split_dir.mkdir()
            self._write_synthetic_apk(
                split_dir / "config.arm64_v8a.apk",
                {"AndroidManifest.xml": manifest_bytes},
            )
            self._write_synthetic_apk(
                split_dir / "base.apk",
                {
                    "AndroidManifest.xml": manifest_bytes,
                    "classes4.dex": dex_bytes,
                },
            )
            out_dir = tmp / "out-dir"
            extracted_c = fetch_tool.extract_base_apk(split_dir, out_dir)
            self.assertEqual(out_dir / "netflix-base.apk", extracted_c)
            meta_c = fetch_tool.build_apk_metadata(extracted_c, index_path=INDEX_JSON_PATH)
            self.assertEqual(expected_sha, meta_c["classes4Sha256"])

            # Archive without a valid base APK raises ValueError cleanly
            empty_bundle = tmp / "no-base.xapk"
            with zipfile.ZipFile(empty_bundle, "w") as zf:
                zf.write(split_arm64, arcname="config.arm64_v8a.apk")
            with self.assertRaises(ValueError):
                fetch_tool.extract_base_apk(empty_bundle, tmp / "out-empty")

    def test_parse_dispenser_response_accepts_valid_tokens_and_rejects_invalid_or_html(self) -> None:
        aas_res = fetch_tool.parse_dispenser_response(
            json.dumps({"email": "anon@example.com", "aasToken": "aas_et/test-token-123"})
        )
        self.assertEqual("anon@example.com", aas_res["email"])
        self.assertEqual("aas", aas_res["tokenType"])
        self.assertEqual("aas_et/test-token-123", aas_res["token"])
        self.assertEqual("aas_et/test-token-123", aas_res["aasToken"])

        auth_res = fetch_tool.parse_dispenser_response(
            json.dumps({"email": "anon2@example.com", "authToken": "auth-token-456"}).encode("utf-8")
        )
        self.assertEqual("anon2@example.com", auth_res["email"])
        self.assertEqual("auth", auth_res["tokenType"])
        self.assertEqual("auth-token-456", auth_res["token"])
        self.assertEqual("auth-token-456", auth_res["authToken"])

        invalid_inputs = [
            "",
            "   \n\t  ",
            "not-json-at-all",
            "[]",
            json.dumps({"email": "anon@example.com"}),
            json.dumps({"aasToken": "missing-email"}),
            "<!DOCTYPE html><html><head><title>Just a moment...</title></head></html>",
            "<html><body>Attention Required! | Cloudflare</body></html>",
            "<html><body>Please complete the CAPTCHA</body></html>",
        ]
        for raw in invalid_inputs:
            with self.subTest(raw=raw[:40]):
                with self.assertRaises(ValueError):
                    fetch_tool.parse_dispenser_response(raw)

    def test_is_already_mapped_matches_993_hash_and_rejects_unknown(self) -> None:
        canonical = json.loads(CANONICAL_993_PATH.read_text(encoding="utf-8"))
        sha993 = canonical["classes4Sha256"]

        self.assertTrue(fetch_tool.is_already_mapped(sha993, index=INDEX_JSON_PATH))
        self.assertTrue(fetch_tool.is_already_mapped(sha993.upper(), index=INDEX_JSON_PATH))
        self.assertFalse(fetch_tool.is_already_mapped("f" * 64, index=INDEX_JSON_PATH))
        self.assertFalse(fetch_tool.is_already_mapped("", index=INDEX_JSON_PATH))

    def test_resolve_auto_source_selects_google_play_when_credentials_present(self) -> None:
        self.assertEqual(
            "google-play",
            fetch_tool.resolve_auto_source("user@example.com", "aas_et/token123", environ={}),
        )
        self.assertEqual(
            "google-play",
            fetch_tool.resolve_auto_source(
                environ={
                    "GOOGLE_PLAY_EMAIL": "user@example.com",
                    "GOOGLE_PLAY_AAS_TOKEN": "aas_et/token123",
                }
            ),
        )
        self.assertEqual("aurora", fetch_tool.resolve_auto_source(environ={}))
        self.assertEqual(
            "aurora",
            fetch_tool.resolve_auto_source(environ={"GOOGLE_PLAY_EMAIL": "user@example.com"}),
        )
        self.assertEqual(
            "aurora",
            fetch_tool.resolve_auto_source(environ={"GOOGLE_PLAY_AAS_TOKEN": "aas_et/token123"}),
        )
        self.assertEqual(
            "aurora",
            fetch_tool.resolve_auto_source("   ", "   ", environ={}),
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
