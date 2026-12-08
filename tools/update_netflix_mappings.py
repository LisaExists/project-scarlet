#!/usr/bin/env python3
"""Automated Netflix version-mapping discovery & verification CLI for Project Scarlet.

Scans a JADX-decompiled Netflix APK directory using stable, non-obfuscated
structural and semantic anchors (public framework/Netflix class names, log tags,
toString() literals, error strings, resource XML structures, and type-graph
cross-references) to produce a canonical Schema v1 JSON profile.

Scope is strictly limited to Project Scarlet's existing ad-blocking, passive
probe, theming, UI declutter, and player letterboxing-guard symbols plus
view/color resource IDs.
"""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
import time
from typing import Any
import xml.etree.ElementTree as ET
import zipfile

SCHEMA_VERSION = 1

CORE_SYMBOL_KEYS: tuple[str, ...] = (
    # Adblock & passive probes
    "vodAdBlockerClass",
    "vodAdBlockerMethod",
    "vodAdSegmentClass",
    "vodAdPlaygraphClass",
    "pauseAdEventClass",
    "pauseAdMetadataClass",
    "adBreakCallbackClass",
    "adPlaygraphBrokerClass",
    # Hawkins tokens
    "hawkinsColorClass",
    "hawkinsColorMethod",
    "hawkinsColorMapClass",
    "hawkinsColorMapMethod",
    "hawkinsViewColorClass",
    "hawkinsViewColorMethodSingle",
    "hawkinsViewColorMethodMulti",
    "hawkinsDimenClass",
    "hawkinsDimenComposeMethod",
    "hawkinsDimenViewMethod",
    "hawkinsTypographyClass",
    "hawkinsTypographyMethod",
    "hawkinsViewTypographyClass",
    "hawkinsViewTypographyMethod",
    # Compose typography & snapshot state
    "composeTextStyleClass",
    "composeTextStyleSpanField",
    "composeTextStyleParaField",
    "composeTextStyleCopyMethod",
    "composeFontWeightClass",
    "composeFontWeightValueField",
    "composeFontFamilyClass",
    "composeTextUnitClass",
    "composeSnapshotFactoryClass",
    "composeSnapshotFactoryMethod",
    "composeSnapshotStateClass",
    "composeSnapshotStateMethod",
    "composeSnapshotStateSetMethod",
    # Compose shapes, borders, spacing
    "composeCornerClass",
    "composeCornerMethod",
    "composeCornerDpField",
    "composeShapeFactoryClass",
    "composeBorderNodeClass",
    "composeBorderModClass",
    "composeBorderStrokeFactoryClass",
    "composeSpacedByClass",
    "composePaddingElementClass",
    "composePaddingValuesClass",
    # Android Views & Epoxy
    "epoxySpacingDecoratorClass",
    "viewOutlineHelperClass",
    "viewOutlineProviderClass",
    "viewOutlineRadiusField",
    "viewOutlineTopOnlyField",
    "viewOutlineBottomOnlyField",
    "netflixButtonOutlineClass",
    "netflixButtonViewClass",
    "netflixButtonAttrsClass",
    "netflixButtonDrawableClass",
    "netflixCardOutlineClass",
    "netflixImageBorderClass",
    "netflixTextViewClass",
    # Player / letterboxing guards
    "playerActivityClass",
    "playerOverlayHostClass",
    "playerAuxHostClass",
    "playerVideoSurfaceClass",
    "playerVideoCanvasClass",
)

DECLUTTER_SYMBOL_KEYS: tuple[str, ...] = (
    # UI Declutter (DEPP / Pinot, Billboard, BottomTabs, ContentBar, Moments, PlayerFeatureFlags)
    "deppElementBaseClass",
    "deppElementTypeMethod",
    "deppElementDataMethod",
    "deppContainerInterface",
    "deppContainerChildrenMethod",
    "deppFilterRegistryClass",
    "deppFilterSkipMethod",
    "pinotSectionDataClass",
    "pinotSectionLoggingField",
    "pinotLoggingFeatureField",
    "billboardBgControllerClass",
    "billboardUiBgClass",
    "bottomTabGamesClass",
    "bottomTabClipsClass",
    "bottomTabUpNextClass",
    "bottomTabVisibleMethod",
    "contentBarBuilderClass",
    "contentBarBuilderMethod",
    "momentsFeaturesClass",
    "momentsFeaturesEnabledMethod",
    "playerFeatureFlagsBuilderClass",
    "playerFeatureFlagsBuilderMethod",
    "playerFeatureFlagsClass",
    "playerFeatureFlagsMomentsField",
    "playerFeatureFlagsAdsMomentsField",
)

QOL_TOP_LEVEL_SYMBOL_KEYS: tuple[str, ...] = (
    "playerUiStateClass",
    "playerTopBarStateClass",
    "playerThumbsInputClass",
    "playerContentAdvisoryStateClass",
    "playerBrightnessSliderStateClass",
)

QOL_INNER_SYMBOL_KEYS: tuple[str, ...] = (
    "playerBrightnessChangedEventClass",
    "playerStartedEventClass",
    "playerSvodExperienceClass",
    "playerInterrupterExperienceClass",
    "playerNextEpisodeSeamlessClass",
    "playerSkipCreditsClickEventClass",
    "playerContinueWatchingClickEventClass",
    "playerNextEpisodeClickEventClass",
    "playerWatchCreditsClickEventClass",
)

QOL_SYMBOL_KEYS: tuple[str, ...] = QOL_TOP_LEVEL_SYMBOL_KEYS + QOL_INNER_SYMBOL_KEYS

REQUIRED_SYMBOL_KEYS: tuple[str, ...] = CORE_SYMBOL_KEYS + DECLUTTER_SYMBOL_KEYS
ALL_KNOWN_SYMBOL_KEYS: tuple[str, ...] = REQUIRED_SYMBOL_KEYS + QOL_SYMBOL_KEYS

# Bottom tabs that Netflix may remove in newer app releases (e.g. Games bottom tab
# removed in Netflix 9.94.0; Games remains a Home top filter chip + Pinot/DEPP rows).
# Omitted from `symbols` when absent in the APK; still validated when present.
OPTIONAL_ABSENT_SYMBOL_KEYS: frozenset[str] = frozenset(
    {"bottomTabGamesClass", "composeSnapshotStateSetMethod", *QOL_SYMBOL_KEYS}
)

# Symbol keys that represent JVM/DEX runtime class or interface names vs method/field identifiers.
CLASS_SYMBOL_KEYS: frozenset[str] = frozenset(
    k for k in ALL_KNOWN_SYMBOL_KEYS if k.endswith(("Class", "Interface"))
)
MEMBER_SYMBOL_KEYS: frozenset[str] = frozenset(
    k for k in ALL_KNOWN_SYMBOL_KEYS if k not in CLASS_SYMBOL_KEYS
)
INNER_CLASS_SYMBOL_KEYS: frozenset[str] = frozenset(
    {"pauseAdEventClass", "composeSpacedByClass", *QOL_INNER_SYMBOL_KEYS}
)
DISTINCT_SIBLING_CLASS_GROUPS: tuple[tuple[str, ...], ...] = (
    # Group 1: Adblock & passive probes
    (
        "vodAdBlockerClass",
        "vodAdSegmentClass",
        "vodAdPlaygraphClass",
        "adBreakCallbackClass",
        "adPlaygraphBrokerClass",
        "pauseAdEventClass",
        "pauseAdMetadataClass",
    ),
    # Group 2: Hawkins tokens & color resolvers
    (
        "hawkinsColorClass",
        "hawkinsColorMapClass",
        "hawkinsViewColorClass",
        "hawkinsDimenClass",
        "hawkinsTypographyClass",
        "hawkinsViewTypographyClass",
    ),
    # Group 3: Compose typography & snapshot state
    (
        "composeTextStyleClass",
        "composeFontWeightClass",
        "composeFontFamilyClass",
        "composeTextUnitClass",
        "composeSnapshotFactoryClass",
        "composeSnapshotStateClass",
    ),
    # Group 4: Compose shapes, borders, spacing
    (
        "composeCornerClass",
        "composeShapeFactoryClass",
        "composeBorderNodeClass",
        "composeBorderModClass",
        "composeBorderStrokeFactoryClass",
        "composeSpacedByClass",
        "composePaddingElementClass",
        "composePaddingValuesClass",
    ),
    # Group 5: Android Views & Epoxy
    (
        "epoxySpacingDecoratorClass",
        "viewOutlineHelperClass",
        "viewOutlineProviderClass",
        "netflixButtonOutlineClass",
        "netflixButtonViewClass",
        "netflixButtonAttrsClass",
        "netflixButtonDrawableClass",
        "netflixCardOutlineClass",
        "netflixImageBorderClass",
        "netflixTextViewClass",
    ),
    # Group 6: Player / letterboxing guards
    (
        "playerActivityClass",
        "playerOverlayHostClass",
        "playerAuxHostClass",
        "playerVideoSurfaceClass",
        "playerVideoCanvasClass",
    ),
    # Group 7: UI Declutter (DEPP / Pinot, Billboard, BottomTabs, ContentBar, Moments, FeatureFlags)
    (
        "deppElementBaseClass",
        "deppContainerInterface",
        "deppFilterRegistryClass",
        "pinotSectionDataClass",
        "billboardBgControllerClass",
        "billboardUiBgClass",
        "contentBarBuilderClass",
        "momentsFeaturesClass",
        "playerFeatureFlagsBuilderClass",
        "playerFeatureFlagsClass",
    ),
    ("bottomTabGamesClass", "bottomTabClipsClass", "bottomTabUpNextClass"),
    # Group 8: Player QoL state & event classes
    QOL_TOP_LEVEL_SYMBOL_KEYS,
    (
        "pauseAdEventClass",
        "playerBrightnessChangedEventClass",
        "playerStartedEventClass",
    ),
    (
        "playerSvodExperienceClass",
        "playerInterrupterExperienceClass",
        "playerNextEpisodeSeamlessClass",
    ),
    (
        "playerSkipCreditsClickEventClass",
        "playerContinueWatchingClickEventClass",
        "playerNextEpisodeClickEventClass",
        "playerWatchCreditsClickEventClass",
    ),
)

# Same-type fields declared on the same class can never share a runtime DEX field name.
DISTINCT_SAME_CLASS_FIELD_GROUPS: tuple[tuple[str, ...], ...] = (
    ("playerFeatureFlagsMomentsField", "playerFeatureFlagsAdsMomentsField"),
)

VALID_COLOR_ROLES: frozenset[str] = frozenset(
    {
        "background_black",
        "background",
        "surface_low",
        "surface",
        "surface_high",
        "nav_bar",
        "accent",
        "accent_pressed",
        "text_primary",
        "text_secondary",
        "text_muted",
        "border",
    }
)

# Dark-theme palette hex values (normalized #aarrggbb) mapped to Scarlet roles.
# Transparent (#00......) and translucent black scrims are deliberately omitted.
PALETTE_HEX_TO_ROLE: dict[str, str] = {
    # Brand / accent primary
    "#ffe50914": "accent",
    "#ffe52115": "accent",
    "#fff6121d": "accent",
    "#ffd0021b": "accent",
    # Brand / accent pressed
    "#ffb20710": "accent_pressed",
    "#ffc11119": "accent_pressed",
    # Pure black canvas (strictly guarded off in video player)
    "#ff000000": "background_black",
    # Navigation bar
    "#ff121212": "nav_bar",
    # Low surfaces
    "#ff0f0f0f": "surface_low",
    "#ff161616": "surface_low",
    "#ff1a1a1a": "surface_low",
    # Mid surfaces
    "#ff1f1f1f": "surface",
    "#ff212121": "surface",
    "#ff221f1f": "surface",
    "#ff232323": "surface",
    "#ff252525": "surface",
    "#ff262626": "surface",
    # High surfaces
    "#ff2b2b2b": "surface_high",
    "#ff2d2d2d": "surface_high",
    "#ff303030": "surface_high",
    "#ff323232": "surface_high",
    "#ff333333": "surface_high",
    "#ff414141": "surface_high",
    "#ff424242": "surface_high",
    "#ff444444": "surface_high",
    "#ff4d4d4d": "surface_high",
    "#ff4f4f4f": "surface_high",
    # Primary text / icons
    "#ffffffff": "text_primary",
    "#fff5f5f1": "text_primary",
    "#ffeaeaea": "text_primary",
    "#ffe6e6e6": "text_primary",
    "#ffe5e5e5": "text_primary",
    # Secondary / muted text / icons
    "#b2ffffff": "text_secondary",
    "#b3ffffff": "text_secondary",
    "#ffcccccc": "text_secondary",
    "#ffc3c3c3": "text_secondary",
    "#ffb3b3b3": "text_secondary",
    "#ff999999": "text_secondary",
    "#ff8c8c8c": "text_secondary",
    "#ff8b8b8b": "text_secondary",
    "#ff7f7f7f": "text_secondary",
    "#ff737373": "text_secondary",
    "#ff666666": "text_secondary",
}

PLAYER_ACTIVITY_FQN = "com.netflix.mediaclient.ui.player.PlayerActivity"

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
VIEW_ID_RE = re.compile(r"^0x7f[0-9a-f]{6}$")
COLOR_ID_RE = re.compile(r"^0x7f06[0-9a-f]{4}$")
RES_ID_SUFFIX_RE = re.compile(r"res_(0x[0-9a-fA-F]{8})$")
JADX_RENAMED_TOP_RE = re.compile(
    r"/\*\s*JADX INFO:\s*renamed from:\s*([A-Za-z0-9_.$]+)"
)
TOP_CLASS_DECL_RE = re.compile(
    r"^(?:(?:public|abstract|final|static|sealed|non-sealed|strictfp)[ \t]+|/\*[ \t]*[^*\n]*\*/[ \t]+)*"
    r"(?:class|interface|enum)[ \t]+([A-Za-z0-9_$]+)\b",
    re.MULTILINE,
)
OBFUSCATED_PKG_PREFIX_RE = re.compile(r"^p\d{3,}([A-Za-z])(?:\.|$)")
JADX_SYNTHETIC_CLASS_SEG_RE = re.compile(
    r"(?:^|[.$])(?:C|AbstractC|InterfaceC|ActivityC|EnumC|RunnableC|"
    r"ViewOnClickListenerC|DialogInterfaceOnClickListenerC|FragmentC|ServiceC)\d+[A-Za-z]"
)
JAVA_IDENT_RE = re.compile(r"^[A-Za-z_$][A-Za-z0-9_$]*$")
RUNTIME_CLASS_RE = re.compile(
    r"^[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)+(?:\$[A-Za-z0-9_$]+)*$"
)
_TYPE_HEADER_RE = re.compile(
    r"^(?:(?:public|protected|private|static|final|abstract|strictfp|sealed|non-sealed)\s+)*"
    r"(class|interface|enum)\s+([A-Za-z0-9_$]+)\b"
)


def _hash_classes4_in_zip(zf: zipfile.ZipFile) -> str | None:
    try:
        info = zf.getinfo("classes4.dex")
    except KeyError:
        return None
    digest = hashlib.sha256()
    with zf.open(info, "r") as fh:
        while True:
            chunk = fh.read(65536)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def _rank_split_apk_name(name: str) -> tuple[int, str]:
    lower = Path(name).name.lower()
    if lower == "base.apk":
        return (0, lower)
    if lower == "com.netflix.mediaclient.apk":
        return (1, lower)
    if "base" in lower and not lower.startswith(("config.", "split_config.")):
        return (2, lower)
    if not lower.startswith(("config.", "split_config.")):
        return (3, lower)
    return (4, lower)


def compute_classes4_sha256(apk_path: str | Path) -> str | None:
    """Compute lowercase SHA-256 hex digest of classes4.dex inside a Netflix APK or split bundle (.xapk/.apks/dir)."""
    path = Path(apk_path)
    if not path.exists():
        return None

    if path.is_dir():
        apk_files = sorted(
            (p for p in path.rglob("*") if p.is_file() and p.suffix.lower() == ".apk"),
            key=lambda p: _rank_split_apk_name(p.name),
        )
        for candidate in apk_files:
            digest = compute_classes4_sha256(candidate)
            if digest:
                return digest
        bundle_files = sorted(
            p for p in path.rglob("*") if p.is_file() and p.suffix.lower() in (".xapk", ".apks", ".zip")
        )
        for bundle in bundle_files:
            digest = compute_classes4_sha256(bundle)
            if digest:
                return digest
        return None

    if not path.is_file():
        return None

    try:
        with zipfile.ZipFile(path, "r") as zf:
            direct = _hash_classes4_in_zip(zf)
            if direct is not None:
                return direct

            # Split APK / XAPK / APKS archive: inspect nested .apk entries for base.apk with classes4.dex.
            nested_apks = sorted(
                (
                    info
                    for info in zf.infolist()
                    if not info.is_dir() and info.filename.lower().endswith(".apk")
                ),
                key=lambda info: _rank_split_apk_name(info.filename),
            )
            for info in nested_apks:
                with tempfile.TemporaryFile() as tmp_fh:
                    with zf.open(info, "r") as src_fh:
                        shutil.copyfileobj(src_fh, tmp_fh, length=65536)
                    tmp_fh.seek(0)
                    try:
                        with zipfile.ZipFile(tmp_fh, "r") as nested_zf:
                            nested_digest = _hash_classes4_in_zip(nested_zf)
                            if nested_digest is not None:
                                return nested_digest
                    except (zipfile.BadZipFile, OSError):
                        continue
        return None
    except (zipfile.BadZipFile, OSError):
        return None


def _parse_manifest_version(resources_dir: Path) -> tuple[str, int, str]:
    manifest_path = resources_dir / "AndroidManifest.xml"
    if not manifest_path.is_file():
        raise FileNotFoundError(f"AndroidManifest.xml not found: {manifest_path}")
    tree = ET.parse(manifest_path)
    root = tree.getroot()
    raw_version_name = root.attrib.get(f"{ANDROID_NS}versionName", "").strip()
    raw_version_code = root.attrib.get(f"{ANDROID_NS}versionCode", "").strip()
    if not raw_version_name or not raw_version_code:
        raise ValueError(
            "AndroidManifest.xml is missing android:versionName or android:versionCode"
        )
    # Netflix manifests format versionName as "9.93.0 build 8 74889"; keep canonical "9.93.0".
    version_name = raw_version_name.split()[0]
    version_code = int(raw_version_code)
    return version_name, version_code, raw_version_name


def _normalize_runtime_class_name(name: str) -> str:
    """Normalize JADX obfuscated package prefixes such as p000o.Foo -> o.Foo."""
    return re.sub(r"^p\d{3,}([A-Za-z])\.", r"\1.", name.strip())


def _extract_runtime_class_name(text: str, java_simple_name: str) -> str:
    """Extract the runtime DEX class name from a JADX-decompiled package p000o/o file."""
    pkg_match = re.search(r"^\s*package\s+([A-Za-z0-9_.]+);", text, re.MULTILINE)
    pkg = pkg_match.group(1) if pkg_match else "p000o"
    header = text[:1500]
    class_pos = len(header)
    decl_match = TOP_CLASS_DECL_RE.search(text)
    if decl_match:
        class_pos = decl_match.start(1)
    preamble = text[:class_pos]
    renamed = [r for r in JADX_RENAMED_TOP_RE.findall(preamble) if "$" not in r]
    if renamed:
        return _normalize_runtime_class_name(renamed[-1])
    simple = decl_match.group(1) if decl_match else java_simple_name
    normalized_pkg = re.sub(r"^p\d{3,}([A-Za-z])$", r"\1", pkg)
    return f"{normalized_pkg}.{simple}"


_KNOWN_NON_OBFUSCATED_ROOT_PKGS = frozenset({
    "android",
    "androidx",
    "com",
    "dagger",
    "defpackage",
    "io",
    "java",
    "javax",
    "kotlin",
    "kotlinx",
    "okhttp3",
    "okio",
    "org",
    "retrofit2",
    "rx",
})


def _find_obfuscated_package_dir(sources_dir: Path) -> Path:
    """Locate the R8 obfuscated package directory under sources/ (e.g. p000o or o)."""
    for preferred in ("p000o", "o"):
        candidate = sources_dir / preferred
        if candidate.is_dir():
            return candidate
    if not sources_dir.is_dir():
        raise FileNotFoundError(f"Decompiled sources directory not found: {sources_dir}")
    best_dir: Path | None = None
    best_count = 0
    for entry in sources_dir.iterdir():
        if not entry.is_dir() or entry.name in _KNOWN_NON_OBFUSCATED_ROOT_PKGS:
            continue
        count = sum(1 for child in os.scandir(entry) if child.is_file() and child.name.endswith(".java"))
        if count > best_count:
            best_count = count
            best_dir = entry
    if best_dir is not None and best_count > 0:
        return best_dir
    raise FileNotFoundError(
        f"No obfuscated package directory found under {sources_dir} "
        f"(entries: {sorted(p.name for p in sources_dir.iterdir())})"
    )


def _strip_comments_and_annotations(raw: str) -> str:
    """Strip Java comments and @Annotation(...) clauses from a type declaration header."""
    out: list[str] = []
    i = 0
    n = len(raw)
    while i < n:
        ch = raw[i]
        nxt = raw[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            nl = raw.find("\n", i + 2)
            i = n if nl < 0 else nl + 1
            out.append(" ")
            continue
        if ch == "/" and nxt == "*":
            end = raw.find("*/", i + 2)
            i = n if end < 0 else end + 2
            out.append(" ")
            continue
        if ch == "@" and i + 1 < n and (raw[i + 1].isalpha() or raw[i + 1] in ("_", "$")):
            # Do not strip @interface keyword
            if raw[i : i + 10] == "@interface" and (
                i + 10 == n or not (raw[i + 10].isalnum() or raw[i + 10] in ("_", "$"))
            ):
                out.append(ch)
                i += 1
                continue
            j = i + 1
            while j < n and (raw[j].isalnum() or raw[j] in ("_", "$", ".")):
                j += 1
            k = j
            while k < n and raw[k].isspace():
                k += 1
            if k < n and raw[k] == "(":
                bal = _extract_balanced_delims(raw, k, "(", ")")
                i = bal[1] + 1 if bal is not None else k + 1
            else:
                i = j
            out.append(" ")
            continue
        out.append(ch)
        i += 1
    return re.sub(r"\s+", " ", "".join(out)).strip()


def _parse_class_spans(text: str, outer_runtime: str) -> list[dict[str, Any]]:
    """Parse top-level and nested class/interface/enum spans with brace-aware depth tracking.

    Correctly handles closed sibling inner classes, arbitrary nesting depth (e.g.
    o.ozj$g$e, o.ovx$h$b$b), multi-comment JADX preambles, @Metadata annotations,
    and abstract/interface/enum inner types.
    """
    spans: list[dict[str, Any]] = []
    stack: list[dict[str, Any]] = []
    stmt_start = 0
    paren_depth = 0
    in_str = False
    in_chr = False
    in_line_comment = False
    in_block_comment = False
    escape = False
    i = 0
    n = len(text)

    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
            i += 1
            continue
        if in_block_comment:
            if ch == "*" and nxt == "/":
                in_block_comment = False
                i += 2
                continue
            i += 1
            continue
        if in_str:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_str = False
            i += 1
            continue
        if in_chr:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == "'":
                in_chr = False
            i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            in_block_comment = True
            i += 2
            continue
        if ch == '"':
            in_str = True
            i += 1
            continue
        if ch == "'":
            in_chr = True
            i += 1
            continue

        if ch == "(":
            paren_depth += 1
            i += 1
            continue
        if ch == ")":
            paren_depth = max(0, paren_depth - 1)
            i += 1
            continue

        if paren_depth > 0:
            i += 1
            continue

        if ch == ";":
            if not stack or stack[-1]["kind"] == "class":
                stmt_start = i + 1
            i += 1
            continue

        if ch == "{":
            can_be_class = (not stack) or (stack[-1]["kind"] == "class")
            if can_be_class:
                raw_header = text[stmt_start:i]
                cleaned_header = _strip_comments_and_annotations(raw_header)
                tm = _TYPE_HEADER_RE.match(cleaned_header)
            else:
                raw_header = ""
                tm = None

            if tm is not None:
                simple = tm.group(2)
                if not stack:
                    runtime = outer_runtime
                    parent_runtime = None
                    depth = 0
                else:
                    parent_runtime = stack[-1]["runtime"]
                    depth = stack[-1]["depth"] + 1
                    renamed_hits = JADX_RENAMED_TOP_RE.findall(raw_header)
                    runtime = f"{parent_runtime}${simple}"
                    if renamed_hits:
                        cand_ren = _normalize_runtime_class_name(renamed_hits[-1])
                        if "$" in cand_ren:
                            runtime = cand_ren
                        elif "." not in cand_ren:
                            runtime = f"{parent_runtime}${cand_ren}"
                frame: dict[str, Any] = {
                    "kind": "class",
                    "runtime": runtime,
                    "simple": simple,
                    "parent_runtime": parent_runtime,
                    "depth": depth,
                    "header_start": stmt_start,
                    "body_start": i,
                    "body_end": n - 1,
                }
                stack.append(frame)
            else:
                stack.append({"kind": "other", "body_start": i})
            stmt_start = i + 1
            i += 1
            continue

        if ch == "}":
            if stack:
                frame = stack.pop()
                if frame["kind"] == "class":
                    frame["body_end"] = i
                    spans.append(frame)
            if not stack or stack[-1]["kind"] == "class":
                stmt_start = i + 1
            i += 1
            continue

        i += 1

    while stack:
        frame = stack.pop()
        if frame["kind"] == "class":
            frame["body_end"] = n - 1
            spans.append(frame)

    return spans


def _class_own_body(
    text: str, span: dict[str, Any], all_spans: list[dict[str, Any]]
) -> str:
    """Return a class's body slice with direct nested inner-class bodies stripped out."""
    b_start = span["body_start"]
    b_end = span["body_end"]
    child_depth = span["depth"] + 1
    children = sorted(
        (
            ch
            for ch in all_spans
            if ch["depth"] == child_depth
            and ch["header_start"] >= b_start
            and ch["body_end"] <= b_end
        ),
        key=lambda ch: ch["header_start"],
    )
    if not children:
        return text[b_start : b_end + 1]
    parts: list[str] = []
    cursor = b_start
    for ch in children:
        if ch["header_start"] > cursor:
            parts.append(text[cursor : ch["header_start"]])
        parts.append(" ")
        cursor = max(cursor, ch["body_end"] + 1)
    if cursor <= b_end:
        parts.append(text[cursor : b_end + 1])
    return "".join(parts)


def _find_enclosing_class_info(
    text: str,
    outer_runtime: str,
    pos: int,
    spans: list[dict[str, Any]] | None = None,
) -> dict[str, Any] | None:
    """Return the innermost enclosing class span dict covering offset pos."""
    if pos < 0 or pos >= len(text):
        return None
    if spans is None:
        spans = _parse_class_spans(text, outer_runtime)
    containing = [sp for sp in spans if sp["body_start"] <= pos <= sp["body_end"]]
    if not containing:
        return None
    return max(containing, key=lambda sp: sp["depth"])


def _extract_inner_runtime_name(
    text: str, outer_runtime: str, marker_substring: str
) -> str | None:
    """Find the innermost inner class containing marker_substring and return its runtime name."""
    idx = text.find(marker_substring)
    if idx < 0:
        return None
    spans = _parse_class_spans(text, outer_runtime)
    info = _find_enclosing_class_info(text, outer_runtime, idx, spans=spans)
    if info is not None and info["depth"] >= 1 and info["runtime"] != outer_runtime:
        return info["runtime"]
    return None


def _extract_class_constructors(own_body: str, simple_name: str) -> list[list[str]]:
    """Return parameter-type lists for constructors of simple_name (preferring non-synthetic)."""
    non_synth: list[list[str]] = []
    all_ctors: list[list[str]] = []
    pat = re.compile(
        rf"(?:^|[\n;{{])\s*(?:(?:public|protected|private)\s+)?(?:/\*\s*[^*]*\*/\s*)*{re.escape(simple_name)}\s*\("
    )
    for m in pat.finditer(own_body):
        bal = _extract_balanced_delims(own_body, m.end() - 1, "(", ")")
        if bal is None:
            continue
        raw_params = [p.strip() for p in _split_top_level_args(bal[0]) if p.strip()]
        ptypes: list[str] = []
        for rp in raw_params:
            cleaned = re.sub(r"@\w+(?:\([^)]*\))?\s*", "", rp)
            cleaned = re.sub(r"\bfinal\s+", "", cleaned).strip()
            parts = cleaned.rsplit(None, 1)
            if len(parts) == 2:
                base_type = re.sub(r"<.*>", "", parts[0]).strip()
                ptypes.append(base_type)
        all_ctors.append(ptypes)
        is_default_marker = bool(ptypes) and ptypes[-1].endswith("DefaultConstructorMarker")
        is_synth = "synthetic" in m.group(0)
        if not is_default_marker and not is_synth:
            non_synth.append(ptypes)
    return non_synth if non_synth else all_ctors


_JAVA_STMT_KEYWORDS: frozenset[str] = frozenset(
    {
        "return",
        "throw",
        "new",
        "case",
        "package",
        "import",
        "else",
        "do",
        "try",
        "catch",
        "finally",
        "if",
        "for",
        "while",
        "switch",
        "super",
        "this",
        "assert",
    }
)


def _extract_declared_field_types(own_body: str) -> list[str]:
    """Extract declared field types from a class's own body."""
    types: list[str] = []
    for m in re.finditer(
        r"^\s*(?:(?:public|private|protected|static|final|volatile|transient)\s+|/\*\s*[^*]*\*/\s*)*"
        r"([A-Za-z0-9_$.<>]+)\s+[A-Za-z0-9_$]+\s*(?:=|;)",
        own_body,
        re.MULTILINE,
    ):
        raw_t = re.sub(r"<.*>", "", m.group(1)).strip()
        if not raw_t or raw_t in _JAVA_STMT_KEYWORDS:
            continue
        types.append(raw_t)
    return types


def _class_references_type(
    own_body: str,
    simple_name: str,
    target_java_stem: str,
    target_runtime: str,
) -> bool:
    """Return True if a class's own fields or constructors reference target class."""
    target_tokens = {
        target_java_stem,
        target_runtime,
        target_runtime.rsplit(".", 1)[-1],
    }
    target_tokens.discard("")

    def _matches_type(type_expr: str) -> bool:
        cleaned = type_expr.replace("[]", "").strip()
        if cleaned in target_tokens:
            return True
        tail = cleaned.rsplit(".", 1)[-1]
        return tail in target_tokens

    for ftype in _extract_declared_field_types(own_body):
        if _matches_type(ftype):
            return True
    for ptypes in _extract_class_constructors(own_body, simple_name):
        for pt in ptypes:
            if _matches_type(pt):
                return True
    return False


def _split_top_level_args(arg_list: str) -> list[str]:
    """Split a Java argument/parameter list by top-level commas."""
    parts: list[str] = []
    cur: list[str] = []
    paren = 0
    bracket = 0
    angle = 0
    in_str = False
    escape = False
    for ch in arg_list:
        if in_str:
            cur.append(ch)
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
            cur.append(ch)
        elif ch == "(":
            paren += 1
            cur.append(ch)
        elif ch == ")":
            paren = max(0, paren - 1)
            cur.append(ch)
        elif ch == "[":
            bracket += 1
            cur.append(ch)
        elif ch == "]":
            bracket = max(0, bracket - 1)
            cur.append(ch)
        elif ch == "<":
            angle += 1
            cur.append(ch)
        elif ch == ">":
            angle = max(0, angle - 1)
            cur.append(ch)
        elif ch == "," and paren == 0 and bracket == 0 and angle == 0:
            parts.append("".join(cur).strip())
            cur = []
        else:
            cur.append(ch)
    tail = "".join(cur).strip()
    if tail:
        parts.append(tail)
    return parts


def _resolve_runtime_field_name(class_text: str, java_field: str) -> str:
    """Resolve a JADX-decompiled field name back to its runtime DEX field name if renamed."""
    m = re.search(
        rf"/\*\s*JADX INFO:\s*renamed from:\s*([A-Za-z0-9_$]+)\b[^*]*\*/\s*"
        rf"(?:/\*[^*]*\*/\s*)*"
        rf"(?:(?:public|private|protected)\s+)?(?:static\s+)?(?:final\s+)?"
        rf"(?:/\*\s*synthetic\s*\*/\s*)?[A-Za-z0-9_$.<>]+\s+{re.escape(java_field)}\b",
        class_text,
    )
    return m.group(1) if m else java_field


_JAVA_PRIMITIVES: frozenset[str] = frozenset(
    {"boolean", "byte", "char", "short", "int", "long", "float", "double", "void"}
)


def _extract_balanced_delims(
    text: str, open_idx: int, open_ch: str, close_ch: str
) -> tuple[str, int] | None:
    """Return (inner_text, close_idx) for a balanced delimiter pair starting at open_idx."""
    if open_idx < 0 or open_idx >= len(text) or text[open_idx] != open_ch:
        return None
    depth = 0
    in_str = False
    in_chr = False
    in_line_comment = False
    in_block_comment = False
    escape = False
    i = open_idx
    n = len(text)
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
            i += 1
            continue
        if in_block_comment:
            if ch == "*" and nxt == "/":
                in_block_comment = False
                i += 2
                continue
            i += 1
            continue
        if in_str:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_str = False
            i += 1
            continue
        if in_chr:
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == "'":
                in_chr = False
            i += 1
            continue
        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            in_block_comment = True
            i += 2
            continue
        if ch == '"':
            in_str = True
            i += 1
            continue
        if ch == "'":
            in_chr = True
            i += 1
            continue
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return text[open_idx + 1 : i], i
        i += 1
    return None


def _extract_method_body(text: str, header_pattern: str) -> str | None:
    """Match header_pattern ending with '{' and return its balanced brace body."""
    m = re.search(header_pattern, text, re.DOTALL)
    if not m:
        return None
    brace_idx = text.find("{", m.start(), m.end())
    if brace_idx < 0:
        brace_idx = m.end() - 1
    res = _extract_balanced_delims(text, brace_idx, "{", "}")
    return res[0] if res is not None else None


def _narrow_if_ambiguous(candidates: list[Path], predicate) -> list[Path]:
    """Narrow candidate list with predicate only when ambiguous and predicate yields matches."""
    if len(candidates) <= 1:
        return candidates
    filtered = [p for p in candidates if predicate(p)]
    return filtered if filtered else candidates


def _parse_strings_xml(values_dir: Path) -> dict[str, str]:
    """Return {res_name: string_value} from values/strings.xml if present."""
    strings_xml = values_dir / "strings.xml"
    mapping: dict[str, str] = {}
    if not strings_xml.is_file():
        return mapping
    try:
        tree = ET.parse(strings_xml)
    except ET.ParseError:
        return mapping
    for elem in tree.getroot().findall("string"):
        name = elem.attrib.get("name", "").strip()
        val = "".join(elem.itertext()).strip()
        if name:
            mapping[name] = val
    return mapping


def _extract_tostring_label_fields(
    pff_txt: str,
    java_name_to_path: dict[str, Path],
    read_text,
) -> dict[str, str]:
    """Parse PlayerFeatureFlags.toString() into {label: runtime_field_name}.

    Handles direct StringBuilder.append chains, '+' string concatenation, hoisted
    local boolean/object variables, constant-folded fields, and D8 outlined
    StringBuilder helper calls (e.g. bRG.c(", a=", ", b=", sb, this.x, this.y)).
    """
    ts_body = _extract_method_body(
        pff_txt,
        r"public\s+(?:final\s+)?String\s+toString\s*\(\s*\)\s*\{",
    )
    if not ts_body:
        return {}

    # Map local variables hoisted at top of toString() back to their runtime DEX field name.
    local_var_to_field: dict[str, str] = {}
    for var_name, field_name in re.findall(
        r"\b(?:boolean|int|long|float|double|byte|short|char|String|[A-Za-z0-9_$.<>]+)\s+"
        r"([A-Za-z0-9_$]+)\s*=\s*this\.([A-Za-z0-9_$]+)\s*;",
        ts_body,
    ):
        local_var_to_field[var_name] = _resolve_runtime_field_name(pff_txt, field_name)

    def expr_to_field(expr: str) -> str | None:
        cleaned = expr.strip()
        while cleaned.startswith("(") and cleaned.endswith(")"):
            inner = _extract_balanced_delims(cleaned, 0, "(", ")")
            if inner is None or inner[1] != len(cleaned) - 1:
                break
            cleaned = inner[0].strip()
        m_this = re.fullmatch(r"this\.([A-Za-z0-9_$]+)", cleaned)
        if m_this:
            return _resolve_runtime_field_name(pff_txt, m_this.group(1))
        if cleaned in local_var_to_field:
            return local_var_to_field[cleaned]
        return None

    label_literal_re = re.compile(
        r'^"(?:PlayerFeatureFlags\(|,\s*)([A-Za-z0-9_$]+)="\s*$'
    )

    # Identify StringBuilder local variable names in toString().
    sb_vars: set[str] = set(
        re.findall(r"\bStringBuilder\s+([A-Za-z0-9_$]+)\b", ts_body)
    )
    sb_vars.update(re.findall(r"\b([A-Za-z0-9_$]+)\.append\s*\(", ts_body))

    # Helper method cache: (cls, method, type_sig) -> list of param indices in append() order
    helper_order_cache: dict[tuple[str, str, tuple[str, ...]], list[int] | None] = {}

    def _classify_call_arg(arg: str) -> str:
        s = arg.strip()
        if s.startswith('"'):
            return "String"
        if s in sb_vars:
            return "StringBuilder"
        return "other"

    def _classify_param_type(param_decl: str) -> str:
        parts = param_decl.strip().split()
        ptype = parts[-2] if len(parts) >= 2 else ""
        if ptype == "String":
            return "String"
        if ptype == "StringBuilder":
            return "StringBuilder"
        return "other"

    def get_helper_append_order(
        cls_name: str, method_name: str, call_args: list[str]
    ) -> list[int] | None:
        type_sig = tuple(_classify_call_arg(a) for a in call_args)
        key = (cls_name, method_name, type_sig)
        if key in helper_order_cache:
            return helper_order_cache[key]
        hpath = java_name_to_path.get(cls_name)
        if hpath is None or not hpath.is_file():
            helper_order_cache[key] = None
            return None
        htxt = read_text(hpath)
        fallback_order: list[int] | None = None
        for m in re.finditer(
            rf"public\s+static\s+(?:final\s+)?[A-Za-z0-9_$.<>]+\s+{re.escape(method_name)}\s*\(([^)]*)\)\s*\{{",
            htxt,
        ):
            raw_params = [p.strip() for p in _split_top_level_args(m.group(1)) if p.strip()]
            if len(raw_params) != len(call_args):
                continue
            params = [p.split()[-1] for p in raw_params]
            param_sig = tuple(_classify_param_type(p) for p in raw_params)
            brace_idx = m.end() - 1
            body_res = _extract_balanced_delims(htxt, brace_idx, "{", "}")
            if body_res is None:
                continue
            body = body_res[0]
            param_idx = {p: idx for idx, p in enumerate(params)}
            order: list[int] = []
            for tok in re.findall(
                r"(?:new\s+StringBuilder|\.append)\s*\(\s*([A-Za-z0-9_$]+)\s*\)",
                body,
            ):
                if tok in param_idx:
                    order.append(param_idx[tok])
            if not order:
                continue
            if param_sig == type_sig:
                helper_order_cache[key] = order
                return order
            if fallback_order is None:
                fallback_order = order
        helper_order_cache[key] = fallback_order
        return fallback_order

    # Walk calls in ts_body in source order to build a flattened (label, val) stream.
    stream: list[tuple[str, str]] = []
    # Check for '+' string concatenation return expression first if no StringBuilder is used.
    if not sb_vars and "PlayerFeatureFlags(" in ts_body:
        ret_m = re.search(r'\breturn\s+("PlayerFeatureFlags\([^;]+);', ts_body, re.DOTALL)
        if ret_m:
            # Split top-level '+' concatenation
            expr = ret_m.group(1)
            parts: list[str] = []
            cur: list[str] = []
            in_str = False
            esc = False
            paren = 0
            for ch in expr:
                if in_str:
                    cur.append(ch)
                    if esc:
                        esc = False
                    elif ch == "\\":
                        esc = True
                    elif ch == '"':
                        in_str = False
                elif ch == '"':
                    in_str = True
                    cur.append(ch)
                elif ch == "(":
                    paren += 1
                    cur.append(ch)
                elif ch == ")":
                    paren = max(0, paren - 1)
                    cur.append(ch)
                elif ch == "+" and paren == 0:
                    parts.append("".join(cur).strip())
                    cur = []
                else:
                    cur.append(ch)
            if cur:
                parts.append("".join(cur).strip())
            for part in parts:
                lm = label_literal_re.match(part)
                if lm:
                    stream.append(("label", lm.group(1)))
                elif not part.startswith('"'):
                    stream.append(("val", part))

    if not stream:
        call_re = re.compile(
            r"(?:new\s+StringBuilder|\b([A-Za-z0-9_$]+)\.([A-Za-z0-9_$]+)|\.(append))\s*\("
        )
        pos = 0
        while pos < len(ts_body):
            cm = call_re.search(ts_body, pos)
            if not cm:
                break
            open_p = cm.end() - 1
            balanced = _extract_balanced_delims(ts_body, open_p, "(", ")")
            if balanced is None:
                pos = cm.end()
                continue
            args_raw, close_p = balanced
            args = _split_top_level_args(args_raw)
            recv, method, chained_append = cm.group(1), cm.group(2), cm.group(3)

            if recv is None and chained_append is None:
                # new StringBuilder(...)
                for arg in args:
                    lm = label_literal_re.match(arg)
                    if lm:
                        stream.append(("label", lm.group(1)))
                pos = close_p + 1
                continue

            if (method == "append" or chained_append == "append") and len(args) == 1:
                arg = args[0]
                lm = label_literal_re.match(arg)
                if lm:
                    stream.append(("label", lm.group(1)))
                elif not arg.startswith('"'):
                    stream.append(("val", arg))
                pos = close_p + 1
                continue

            # Check if this is an outlined StringBuilder helper call (has label literal args)
            labeled_indices: dict[int, str] = {}
            for idx, arg in enumerate(args):
                lm = label_literal_re.match(arg)
                if lm:
                    labeled_indices[idx] = lm.group(1)

            if labeled_indices:
                order = get_helper_append_order(recv, method, args)
                if order is not None:
                    for idx in order:
                        if idx in labeled_indices:
                            stream.append(("label", labeled_indices[idx]))
                        elif args[idx] not in sb_vars and not args[idx].startswith('"'):
                            stream.append(("val", args[idx]))
                else:
                    lbls = [labeled_indices[i] for i in sorted(labeled_indices)]
                    vals = [
                        arg
                        for i, arg in enumerate(args)
                        if i not in labeled_indices
                        and arg not in sb_vars
                        and not arg.startswith('"')
                    ]
                    if stream and stream[-1][0] == "label":
                        # Buffer already ends with "prevLabel=", so helper appends val first.
                        for i in range(max(len(lbls), len(vals))):
                            if i < len(vals):
                                stream.append(("val", vals[i]))
                            if i < len(lbls):
                                stream.append(("label", lbls[i]))
                    else:
                        for i in range(max(len(lbls), len(vals))):
                            if i < len(lbls):
                                stream.append(("label", lbls[i]))
                            if i < len(vals):
                                stream.append(("val", vals[i]))
                pos = close_p + 1
                continue

            pos = cm.end()

    label_map: dict[str, str] = {}
    for idx in range(len(stream) - 1):
        if stream[idx][0] == "label" and stream[idx + 1][0] == "val":
            fld = expr_to_field(stream[idx + 1][1])
            if fld:
                label_map[stream[idx][1]] = fld

    # Classic exact-length fallback (preserves 100% compatibility with 9.93.0)
    if "momentsEnabled" not in label_map or "isMomentsForAdsPlanEnabled" not in label_map:
        ts_labels = re.findall(
            r'(?:PlayerFeatureFlags\(|,\s*)([A-Za-z0-9_$]+)="(?!\))', ts_body
        )
        ts_fields = [
            _resolve_runtime_field_name(pff_txt, f)
            for f in re.findall(r"\bthis\.([A-Za-z0-9_$]+)\b", ts_body)
        ]
        if len(ts_labels) == len(ts_fields):
            for lbl, fld in zip(ts_labels, ts_fields):
                label_map.setdefault(lbl, fld)

    return label_map


def _normalize_hex_color(raw: str) -> str | None:
    val = raw.strip().lower()
    if not val.startswith("#"):
        return None
    digits = val[1:]
    if len(digits) == 6 and all(c in "0123456789abcdef" for c in digits):
        return f"#ff{digits}"
    if len(digits) == 8 and all(c in "0123456789abcdef" for c in digits):
        return f"#{digits}"
    return None


def _parse_public_xml(values_dir: Path) -> dict[tuple[str, str], str]:
    """Return {(res_type, res_name): '0x7f......'} from values/public.xml if present."""
    public_xml = values_dir / "public.xml"
    mapping: dict[tuple[str, str], str] = {}
    if not public_xml.is_file():
        return mapping
    tree = ET.parse(public_xml)
    for elem in tree.getroot().findall("public"):
        rtype = elem.attrib.get("type", "").strip()
        name = elem.attrib.get("name", "").strip()
        rid = elem.attrib.get("id", "").strip().lower()
        if rtype and name and rid:
            mapping[(rtype, name)] = rid
    return mapping


def _resolve_resource_id(
    res_type: str, res_name: str, public_map: dict[tuple[str, str], str]
) -> str | None:
    if (res_type, res_name) in public_map:
        return public_map[(res_type, res_name)].lower()
    match = RES_ID_SUFFIX_RE.search(res_name)
    if match:
        return match.group(1).lower()
    return None


def _resolve_layout_xml_from_token(
    token: str,
    layout_dir: Path,
    layout_id_to_name: dict[str, str],
) -> tuple[Path | None, str | None]:
    """Resolve a layout name, obfuscated _res_0x7f0eXXXX name, or numeric ID to a layout XML."""
    tok = token.strip()
    if not tok:
        return None, None
    # Convert hex/decimal numeric IDs to canonical 0x7f......
    hex_id: str | None = None
    if re.fullmatch(r"0x[0-9a-fA-F]{8}", tok):
        hex_id = tok.lower()
    elif re.fullmatch(r"213\d{7}", tok):
        hex_id = f"0x{int(tok):08x}"
    else:
        direct = layout_dir / f"{tok}.xml"
        if direct.is_file():
            return direct, tok
        suffix_m = RES_ID_SUFFIX_RE.search(tok)
        if suffix_m:
            hex_id = suffix_m.group(1).lower()

    if hex_id:
        mapped_name = layout_id_to_name.get(hex_id)
        if mapped_name:
            cand = layout_dir / f"{mapped_name}.xml"
            if cand.is_file():
                return cand, mapped_name
        if layout_dir.is_dir():
            needle = f"res_{hex_id}.xml"
            for entry in os.scandir(layout_dir):
                if entry.is_file() and entry.name.lower().endswith(needle):
                    p = Path(entry.path)
                    return p, p.stem
    return None, None


def _extract_layout_tokens_from_code(
    code: str,
    public_map: dict[tuple[str, str], str],
    layout_dir: Path,
    layout_id_to_name: dict[str, str],
    *,
    require_inflate: bool = True,
) -> list[tuple[Path, str]]:
    """Extract candidate layout XMLs referenced by inflate() or layout IDs in code."""
    results: list[tuple[Path, str]] = []
    seen: set[Path] = set()

    def try_add(token: str) -> None:
        xml_path, name = _resolve_layout_xml_from_token(token, layout_dir, layout_id_to_name)
        if xml_path is not None and name is not None and xml_path not in seen:
            seen.add(xml_path)
            results.append((xml_path, name))

    scopes: list[str] = []
    if require_inflate:
        for m in re.finditer(r"\binflate\s*\(", code):
            bal = _extract_balanced_delims(code, m.end() - 1, "(", ")")
            if bal is not None:
                scopes.append(bal[0])
    else:
        scopes.append(code)

    for scope in scopes:
        # 1. Classic R.layout.<name>
        for name in re.findall(r"\bR\.layout\.([A-Za-z0-9_$]+)\b", scope):
            try_add(name)
        # 2. Obfuscated R inner class: C1234.e._2131624562_res_0x7f0e0272 (or any *res_0x7f0eXXXX)
        for name in re.findall(
            r"\b[A-Za-z0-9_$.]+\.([A-Za-z0-9_$]*res_0x7f[0-9a-fA-F]{6})\b", scope
        ):
            suffix_m = RES_ID_SUFFIX_RE.search(name)
            if suffix_m:
                hex_val = suffix_m.group(1).lower()
                if hex_val.startswith("0x7f0e") or hex_val in layout_id_to_name:
                    try_add(name)
        # 3. Raw hex (0x7f0eXXXX / public layout ID) or decimal (213XXXXXXX) layout IDs
        for num in re.findall(r"\b(0x7f[0-9a-fA-F]{6}|213\d{7})\b", scope):
            hex_val = num.lower() if num.startswith("0x") else f"0x{int(num):08x}"
            if not hex_val.startswith("0x7f0e") and hex_val not in layout_id_to_name:
                continue
            try_add(num)
        # 4. Obfuscated R inner class with named layout constant present in public.xml or res/layout/
        for name in re.findall(r"\b[A-Za-z0-9_$.]+\.([A-Za-z0-9_$]+)\b", scope):
            if ("layout", name) in public_map or (layout_dir / f"{name}.xml").is_file():
                try_add(name)

    return results


def _read_root_view_id_from_layout(
    layout_xml: Path, public_map: dict[tuple[str, str], str]
) -> str | None:
    """Parse a layout XML and return its root element's resolved numeric view ID."""
    try:
        root = ET.parse(layout_xml).getroot()
    except ET.ParseError:
        return None
    raw_id = (
        root.attrib.get(f"{ANDROID_NS}id")
        or root.attrib.get("id")
        or ""
    ).strip()
    if not raw_id:
        return None
    id_name = raw_id.split("/", 1)[-1]
    res_id = _resolve_resource_id("id", id_name, public_map)
    if res_id and VIEW_ID_RE.match(res_id):
        return res_id
    return None


def _resolve_player_root_view_id(
    decompiled_dir: Path,
    java_name_to_path: dict[str, Path],
    public_map: dict[tuple[str, str], str],
    player_video_surface_class: str | None = None,
) -> tuple[str | None, str]:
    """Resolve playerRootViewId via PlayerActivity -> player_fragment -> onCreateView -> layout XML."""
    layout_dir = decompiled_dir / "resources" / "res" / "layout"
    layout_id_to_name: dict[str, str] = {
        rid.lower(): name
        for (rtype, name), rid in public_map.items()
        if rtype == "layout"
    }

    player_act = (
        decompiled_dir
        / "sources"
        / "com"
        / "netflix"
        / "mediaclient"
        / "ui"
        / "player"
        / "PlayerActivity.java"
    )
    if not player_act.is_file():
        return None, "PlayerActivity.java not found"
    act_text = player_act.read_text(encoding="utf-8", errors="replace")

    frag_field_match = re.search(
        r"this\.([A-Za-z0-9_$]+)\s*,\s*\"player_fragment\"", act_text
    )
    if not frag_field_match:
        return None, 'Could not find "player_fragment" field in PlayerActivity.java'
    frag_field = frag_field_match.group(1)

    type_match = re.search(
        rf"\b(?:public|private|protected)\s+(?:final\s+)?(?:volatile\s+)?([A-Za-z0-9_$]+)\s+{re.escape(frag_field)}\s*;",
        act_text,
    )
    if not type_match:
        return None, f"Could not find field type for PlayerActivity.{frag_field}"
    frag_java_class = type_match.group(1)

    frag_path = java_name_to_path.get(frag_java_class)
    if frag_path is None or not frag_path.is_file():
        return None, f"Player fragment source file not found for {frag_java_class}"
    frag_text = frag_path.read_text(encoding="utf-8", errors="replace")

    on_create_body = _extract_method_body(
        frag_text,
        r"\bonCreateView\s*\([^)]*\)\s*\{",
    )

    layout_hits: list[tuple[Path, str]] = []
    anchor_via = f"{frag_java_class}.onCreateView"

    if on_create_body:
        # Step 1: inflate(...) inside onCreateView
        layout_hits = _extract_layout_tokens_from_code(
            on_create_body, public_map, layout_dir, layout_id_to_name, require_inflate=True
        )
        # Step 2: any layout ID reference inside onCreateView
        if not layout_hits:
            layout_hits = _extract_layout_tokens_from_code(
                on_create_body, public_map, layout_dir, layout_id_to_name, require_inflate=False
            )
        # Step 3: 1-hop ViewBinding / helper class called from onCreateView
        if not layout_hits:
            for helper_cls in dict.fromkeys(
                re.findall(r"\b([A-Za-z0-9_$]+)\.[A-Za-z0-9_$]+\s*\(", on_create_body)
            ):
                hpath = java_name_to_path.get(helper_cls)
                if hpath is None or hpath == frag_path or not hpath.is_file():
                    continue
                htxt = hpath.read_text(encoding="utf-8", errors="replace")
                hits = _extract_layout_tokens_from_code(
                    htxt, public_map, layout_dir, layout_id_to_name, require_inflate=True
                )
                if hits:
                    layout_hits.extend(hits)
                    anchor_via = f"{frag_java_class}.onCreateView->{helper_cls}"
                    break

    # Step 4: inflate(...) anywhere in frag_text (helper method or Fragment(layoutId))
    if not layout_hits:
        layout_hits = _extract_layout_tokens_from_code(
            frag_text, public_map, layout_dir, layout_id_to_name, require_inflate=True
        )
        if layout_hits:
            anchor_via = f"{frag_java_class}.inflate"

    # Step 5: Fallback — scan res/layout/*.xml for unique player fragment root layout
    if not layout_hits and layout_dir.is_dir():
        surface_needles: list[bytes] = [b"PlaylistVideoView", b"player_root"]
        if player_video_surface_class:
            surface_needles.append(player_video_surface_class.encode("utf-8"))
        xml_cands: list[tuple[Path, str]] = []
        with os.scandir(layout_dir) as it:
            for entry in it:
                if not entry.is_file() or not entry.name.endswith(".xml"):
                    continue
                raw_xml = Path(entry.path).read_bytes()
                if b"android:id=" not in raw_xml:
                    continue
                if any(n in raw_xml for n in surface_needles):
                    p = Path(entry.path)
                    if _read_root_view_id_from_layout(p, public_map):
                        xml_cands.append((p, p.stem))
        if len(xml_cands) > 1:
            player_named = [c for c in xml_cands if "player" in c[1].lower()]
            if len(player_named) == 1:
                xml_cands = player_named
        if len(xml_cands) == 1:
            layout_hits = xml_cands
            anchor_via = f"{frag_java_class} (layout XML fallback)"

    if not layout_hits:
        return None, f"Could not find layout inflation in {frag_java_class}.onCreateView"

    for layout_xml, layout_name in layout_hits:
        res_id = _read_root_view_id_from_layout(layout_xml, public_map)
        if res_id:
            anchor = (
                f"PlayerActivity.'player_fragment'->{anchor_via}"
                f"->layout/{layout_name}.xml root id"
            )
            return res_id, anchor

    return None, f"Root element in {layout_hits[0][0].name} has no resolvable numeric id"


def _resolve_color_resources(
    resources_dir: Path, public_map: dict[tuple[str, str], str]
) -> tuple[dict[str, str], dict[str, int]]:
    """Resolve 0x7f06xxxx dark-palette color resource IDs to Scarlet color roles."""
    values_dir = resources_dir / "res" / "values"
    night_dir = resources_dir / "res" / "values-night"
    colors_xml = values_dir / "colors.xml"
    if not colors_xml.is_file():
        raise FileNotFoundError(f"colors.xml not found: {colors_xml}")

    def parse_color_file(path: Path) -> tuple[dict[str, str], list[tuple[str, str]], dict[str, str]]:
        by_id: dict[str, str] = {}
        ordered: list[tuple[str, str]] = []
        id_to_name: dict[str, str] = {}
        if not path.is_file():
            return by_id, ordered, id_to_name
        tree = ET.parse(path)
        for elem in tree.getroot().findall("color"):
            name = elem.attrib.get("name", "").strip()
            val = (elem.text or "").strip()
            cid = _resolve_resource_id("color", name, public_map)
            if cid and COLOR_ID_RE.match(cid):
                by_id[cid] = val
                ordered.append((cid, val))
                id_to_name[cid] = name
        return by_id, ordered, id_to_name

    day_map, day_ordered, id_to_name = parse_color_file(colors_xml)
    night_map, _, night_names = parse_color_file(night_dir / "colors.xml")
    id_to_name.update(night_names)

    # Night values override day values so dark-mode colors map to their active dark roles.
    merged = dict(day_map)
    merged.update(night_map)

    # Map resource name -> color ID for resolving @color/<name> aliases.
    name_to_id: dict[str, str] = {name: cid for cid, name in id_to_name.items()}

    # Inspect styles.xml to identify primary colorAccent / nb_buttonColor brand red IDs.
    primary_accent_ids: set[str] = set()
    styles_xml = values_dir / "styles.xml"
    if styles_xml.is_file():
        styles_text = styles_xml.read_text(encoding="utf-8", errors="replace")
        for m in re.finditer(
            r'name="(?:colorAccent|nb_buttonColor)"[^>]*>@color/([A-Za-z0-9_$]+)<',
            styles_text,
        ):
            cid = _resolve_resource_id("color", m.group(1), public_map)
            if cid:
                primary_accent_ids.add(cid)

    # Identify the paired secondary #e50914 right after #f6121d in colors.xml (pressed red).
    paired_pressed_red_ids: set[str] = set()
    for idx in range(1, len(day_ordered)):
        prev_val = _normalize_hex_color(day_ordered[idx - 1][1])
        cur_id, cur_raw = day_ordered[idx]
        cur_val = _normalize_hex_color(cur_raw)
        if (
            prev_val == "#fff6121d"
            and cur_val == "#ffe50914"
            and cur_id not in primary_accent_ids
        ):
            paired_pressed_red_ids.add(cur_id)

    def resolve_hex(cid: str, seen: set[str] | None = None) -> str | None:
        if seen is None:
            seen = set()
        if cid in seen:
            return None
        seen.add(cid)
        raw = merged.get(cid)
        if not raw:
            return None
        if raw.startswith("#"):
            return _normalize_hex_color(raw)
        if raw.startswith("@color/"):
            target_name = raw[len("@color/") :].strip()
            target_id = name_to_id.get(target_name) or _resolve_resource_id(
                "color", target_name, public_map
            )
            if target_id:
                return resolve_hex(target_id, seen)
        return None

    resolved_colors: dict[str, str] = {}
    role_counts: Counter[str] = Counter()
    for cid in sorted(merged.keys()):
        raw = merged[cid]
        norm_hex = resolve_hex(cid)
        if not norm_hex:
            continue
        role = PALETTE_HEX_TO_ROLE.get(norm_hex)
        if not role:
            continue
        # Direct (non-alias) secondary #e50914 paired with #f6121d is accent_pressed.
        if cid in paired_pressed_red_ids and raw.startswith("#"):
            role = "accent_pressed"
        resolved_colors[cid] = role
        role_counts[role] += 1

    return resolved_colors, dict(sorted(role_counts.items()))


def _scan_obfuscated_sources(p000o_dir: Path) -> tuple[dict[str, Path], dict[str, list[Path]]]:
    """Single-pass fast byte scan over sources/p000o/ (or sources/o/) to bucket anchor candidates."""
    java_name_to_path: dict[str, Path] = {}
    buckets: dict[str, list[Path]] = {
        "adPlaygraphBrokerClass": [],
        "vodAdBlockerClass": [],
        "vodAdPlaygraphClass": [],
        "vodAdSegmentClass": [],
        "pauseAdEventClass": [],
        "pauseAdMetadataClass": [],
        "hawkinsColorClass": [],
        "hawkinsViewColorClass": [],
        "hawkinsDimenClass": [],
        "hawkinsTypographyClass": [],
        "hawkinsViewTypographyClass": [],
        "composeTextStyleClass": [],
        "composeFontWeightClass": [],
        "composeFontFamilyClass": [],
        "composeTextUnitClass": [],
        "composeSnapshotFactoryClass": [],
        "composeSnapshotStateClass": [],
        "composeCornerClass": [],
        "composeShapeFactoryCandidates": [],
        "composeBorderNodeClass": [],
        "composeBorderModCandidates": [],
        "composeBorderStrokeClass": [],
        "composeBorderStrokeFactoryCandidates": [],
        "composeSpacedByClass": [],
        "composePaddingElementClass": [],
        "composePaddingValuesClass": [],
        "epoxySpacingDecoratorClass": [],
        "viewOutlineHelperClass": [],
        "viewOutlineProviderClass": [],
        "netflixButtonAttrsClass": [],
        "netflixButtonViewClass": [],
        "netflixCardOutlineClass": [],
        "netflixImageBorderClass": [],
        "netflixTextViewClass": [],
        "playerOverlayHostClass": [],
        "playerAuxHostRef": [],
        "playerVideoSurfaceClass": [],
        "playerVideoCanvasClass": [],
        "deppElementBaseCandidates": [],
        "deppContainerCandidates": [],
        "deppFilterRegistryCandidates": [],
        "pinotSectionDataClass": [],
        "billboardBgControllerClass": [],
        "billboardUiBgClass": [],
        "bottomTabImplementations": [],
        "bottomTabNameSubclasses": [],
        "contentBarBuilderClass": [],
        "playerFeatureFlagsClass": [],
        # Group 8: Player QoL Compose state & event classes
        "qolPlayerUiState": [],
        "qolPlayerTopBarState": [],
        "qolPlayerThumbsInput": [],
        "qolPlayerContentAdvisoryState": [],
        "qolPlayerBrightnessSliderState": [],
        "qolPlayerBrightnessChangedEvent": [],
        "qolPlayerStartedEvent": [],
        "qolPlayerSvodExperience": [],
        "qolPlayerInterrupterExperience": [],
        "qolPlayerNextEpisodeSeamless": [],
        "qolPlayerSkipCreditsClickEvent": [],
        "qolPlayerContinueWatchingClickEvent": [],
        "qolPlayerNextEpisodeClickEvent": [],
        "qolPlayerWatchCreditsClickEvent": [],
    }

    with os.scandir(p000o_dir) as it:
        for entry in it:
            name = entry.name
            if not name.endswith(".java") or not entry.is_file():
                continue
            path = Path(entry.path)
            java_name_to_path[name[:-5]] = path
            with open(entry.path, "rb") as fh:
                raw = fh.read()

            # Group 1: Adblock & probes
            if b'"AdsPlaygraphBroker"' in raw and (
                b'"ADS - %s does not have one segment %s"' in raw
                or b"PlaylistMap" in raw
            ):
                buckets["adPlaygraphBrokerClass"].append(path)
            if b'"HydrationRequestObservation(locationMs="' in raw:
                buckets["vodAdBlockerClass"].append(path)
            if (
                b"implements Runnable" in raw
                and b"AdInterstitialType.AdInterstitialAfter" in raw
                and b"AdInterstitialType.AdInterstitialBefore" in raw
            ):
                buckets["vodAdPlaygraphClass"].append(path)
            if (
                b"implements Runnable" in raw
                and b"PlaylistTimestamp" in raw
                and b"(PlaylistTimestamp)" in raw
            ):
                buckets["vodAdSegmentClass"].append(path)
            if (
                b'"PlayerPaused(pauseAdsPlayerData="' in raw
                and b"public abstract class " in raw
            ):
                buckets["pauseAdEventClass"].append(path)
            if (
                b"extends SuspendLambda" in raw or b"invokeSuspend(" in raw
            ) and (b".bookmarkMs" in raw or b"PauseAdsPlayerData" in raw):
                buckets["pauseAdMetadataClass"].append(path)

            # Group 2: Hawkins (R8-proof: no dependency on unobfuscated Token / HawkinsTheme / Appearance)
            if b'"Could not find base color values"' in raw:
                buckets["hawkinsColorClass"].append(path)
            if (
                b'"Could not find dark color values for base theme"' in raw
                and b"Color.argb(" in raw
            ):
                buckets["hawkinsViewColorClass"].append(path)
            if b'"Could not find base dimension values"' in raw:
                buckets["hawkinsDimenClass"].append(path)
            if (
                b'" typography values"' in raw
                and b'"Typography token must have a value for the base theme"' not in raw
            ):
                buckets["hawkinsTypographyClass"].append(path)
            if b'"Typography token must have a value for the base theme"' in raw:
                buckets["hawkinsViewTypographyClass"].append(path)

            # Group 3: Compose typography & snapshot
            if (
                b'"TextStyle(color="' in raw
                and b'", fontWeight="' in raw
                and b'", lineHeight="' in raw
            ):
                buckets["composeTextStyleClass"].append(path)
            if (
                b'"Font weight can be in range [1, 1000]. Current value: "' in raw
                and b'"FontWeight(weight="' in raw
            ):
                buckets["composeFontWeightClass"].append(path)
            if (
                b'"FontFamily.SansSerif"' in raw
                and b'"FontFamily.Serif"' in raw
                and b'"FontFamily.Monospace"' in raw
                and b'"FontFamily.Cursive"' in raw
            ):
                buckets["composeFontFamilyClass"].append(path)
            if (
                b'"Cannot perform operation for Unspecified type."' in raw
                and b"4294967296L" in raw
                and b"Float.floatToRawIntBits(" in raw
            ):
                buckets["composeTextUnitClass"].append(path)
            if (
                b"import androidx.compose.runtime.ParcelableSnapshotMutableState;" in raw
                and b"new ParcelableSnapshotMutableState(" in raw
            ):
                buckets["composeSnapshotFactoryClass"].append(path)
            if b'"MutableState(value="' in raw and b'")@"' in raw:
                buckets["composeSnapshotStateClass"].append(path)

            # Group 4: Compose shapes, borders, spacing
            if b'"CornerSize(size = "' in raw and b'".dp)"' in raw:
                buckets["composeCornerClass"].append(path)
            if len(raw) < 4096 and b"(i & 8) != 0" in raw and b"0.0f" in raw:
                buckets["composeShapeFactoryCandidates"].append(path)
            if b'"BorderModifierNodeElement(width="' in raw:
                buckets["composeBorderNodeClass"].append(path)
            if (
                b"Float.intBitsToFloat((int) (j >> 32))" in raw
                and b"Math.max(0.0f," in raw
            ):
                buckets["composeBorderModCandidates"].append(path)
            if b'"BorderStroke(width="' in raw:
                buckets["composeBorderStrokeClass"].append(path)
            if (
                len(raw) < 2048
                and b"public final class " in raw
                and b"return new " in raw
                and b"long " in raw
                and b"float " in raw
            ):
                buckets["composeBorderStrokeFactoryCandidates"].append(path)
            if (
                b'"Arrangement#spacedAligned("' in raw
                and b'"Arrangement#SpaceAround"' in raw
            ):
                buckets["composeSpacedByClass"].append(path)
            if b'"Padding must be non-negative"' in raw and b"Float.isNaN(" in raw:
                buckets["composePaddingElementClass"].append(path)
            if (
                b'"PaddingValues(start="' in raw
                and b'", top="' in raw
                and b'", end="' in raw
                and b'", bottom="' in raw
            ):
                buckets["composePaddingValuesClass"].append(path)

            # Group 5: Views & Epoxy
            if b"RecyclerView" in raw and b"Rect " in raw and b"View " in raw:
                if (
                    (b"GridLayoutManager" in raw and b"LinearLayoutManager" in raw)
                    or (
                        b".left =" in raw
                        and b".right =" in raw
                        and b".top =" in raw
                        and b".bottom =" in raw
                        and (b".setEmpty()" in raw or b"canScrollHorizontally(" in raw)
                    )
                ):
                    buckets["epoxySpacingDecoratorClass"].append(path)
            if (
                b'"|false|"' in raw
                and b"ViewOutlineProvider" in raw
                and b"setClipToOutline(true)" in raw
            ):
                buckets["viewOutlineHelperClass"].append(path)
            if b"extends ViewOutlineProvider" in raw:
                if (
                    b"getMeasuredHeight() - view.getPaddingBottom()" in raw
                    and b"outline.setRoundRect(rect," in raw
                ):
                    buckets["viewOutlineProviderClass"].append(path)
                if (
                    b"outline.setRoundRect(0, 0," in raw
                    and b"view.getMeasuredWidth()" in raw
                    and b"view.getMeasuredHeight()" in raw
                    and b" + " in raw
                    and len(raw) < 1024
                ):
                    buckets["netflixCardOutlineClass"].append(path)
            if b'"NetflixButtonAttributes(strokeColor="' in raw:
                buckets["netflixButtonAttrsClass"].append(path)
            if (
                b"setAttributes$lib_widgetry(" in raw
                and b"setOutlineProvider(new " in raw
                and b"setBackground(new " in raw
            ):
                buckets["netflixButtonViewClass"].append(path)
            if (
                b'"radius should be non negative"' in raw
                and b"extends Drawable" in raw
                and b"addRoundRect(" in raw
            ):
                buckets["netflixImageBorderClass"].append(path)
            if (
                b"extends AppCompatTextView" in raw
                and b"R.attr.netflixTextViewStyle" in raw
                and b"setTextOrGone(" in raw
            ):
                buckets["netflixTextViewClass"].append(path)

            # Group 6: Player / letterboxing
            if (
                b"extends PlayerActivity" in raw
                and b'"NonMemberPlayerActivity"' in raw
            ):
                buckets["playerOverlayHostClass"].append(path)
            if (
                b'"com.netflix.mediaclient.ui.games.impl.lightbox.LightBoxActivity.EXTRA_ITEM"'
                in raw
            ):
                buckets["playerAuxHostRef"].append(path)
            if b'"PlaylistVideoView"' in raw and (
                b'"onStarted not in correct state to load video"' in raw
                or b"implements PlayerControls" in raw
            ):
                buckets["playerVideoSurfaceClass"].append(path)
            if (
                b'"SimpleVideoView"' in raw
                and b'"%s detachPlaybackSession %s"' in raw
                and b"setSubtitleTrackById" in raw
            ):
                buckets["playerVideoCanvasClass"].append(path)

            # Group 7: UI Declutter (DEPP/Pinot, Billboard, BottomTabs, ContentBar, PlayerFeatureFlags)
            if (
                b"public abstract class " in raw
                and b"System.identityHashCode(this)" in raw
                and b"public final boolean equals(Object " in raw
            ):
                buckets["deppElementBaseCandidates"].append(path)
            if (
                len(raw) < 8192
                and b"public interface " in raw
                and b"List" in raw
            ):
                buckets["deppContainerCandidates"].append(path)
            if (
                len(raw) < 4096
                and b"import java.util.Set;" in raw
                and b".contains(" in raw
                and b"public final boolean " in raw
            ):
                buckets["deppFilterRegistryCandidates"].append(path)
            if (
                b'"PinotSectionData(__typename="' in raw
                and b'", loggingData="' in raw
                and b'"LoggingData(__typename="' in raw
            ):
                buckets["pinotSectionDataClass"].append(path)
            if (
                b'"ComposeLolomoBackgroundControllerImpl"' in raw
                and b'"billboard dominantBackgroundColor was invalid"' in raw
            ):
                buckets["billboardBgControllerClass"].append(path)
            if (
                b'"LolomoUiBackground"' in raw
                and b'"server dominantBackgroundColor was invalid"' in raw
            ):
                buckets["billboardUiBgClass"].append(path)
            if (
                b"implements " in raw
                and b"BottomTab" in raw
                and b"public " in raw
            ):
                buckets["bottomTabImplementations"].append(path)
            if b"extends BottomTab.Name" in raw:
                buckets["bottomTabNameSubclasses"].append(path)
            if (
                b'"contentMenu"' in raw
                and b'"games"' in raw
                and b'"new&Hot"' in raw
            ):
                buckets["contentBarBuilderClass"].append(path)
            if (
                b'"PlayerFeatureFlags(brightnessControlsSupported="' in raw
                and b'", momentsEnabled="' in raw
                and b'", isMomentsForAdsPlanEnabled="' in raw
            ):
                buckets["playerFeatureFlagsClass"].append(path)

            # Group 8: Player QoL Compose state & event classes (Netflix 9.94.0+)
            if b"PlayerUiState(topBarState=" in raw and b", eventSink=" in raw:
                buckets["qolPlayerUiState"].append(path)
            if b"PlayerTopBarState(isVisible=" in raw and b", thumbsButtonsInput=" in raw:
                buckets["qolPlayerTopBarState"].append(path)
            if b"ThumbsButtonsInput(topLevelVideoId=" in raw:
                buckets["qolPlayerThumbsInput"].append(path)
            if b"ContentAdvisoryState(videoId=" in raw and b", isAdvisoryDisabled=" in raw:
                buckets["qolPlayerContentAdvisoryState"].append(path)
            if b"PlayerBrightnessSliderState(value=" in raw:
                buckets["qolPlayerBrightnessSliderState"].append(path)
            if b"PlayerBrightnessChangedEvent(newBrightnessValue=" in raw:
                buckets["qolPlayerBrightnessChangedEvent"].append(path)
            if b"PlayerStarted(playbackItem=" in raw and b", brightnessValue=" in raw:
                buckets["qolPlayerStartedEvent"].append(path)
            if b"Svod(skipCreditsType=" in raw and b", isSkipCreditsVisible=" in raw:
                buckets["qolPlayerSvodExperience"].append(path)
            if b"Interrupter(isPlayFromBeginningButtonVisible=" in raw:
                buckets["qolPlayerInterrupterExperience"].append(path)
            if b"NextEpisodeSeamless(backgroundImageUrl=" in raw and b", thumbsButtonsInput=" in raw:
                buckets["qolPlayerNextEpisodeSeamless"].append(path)
            if b"OnSkipCreditsButtonClick(skipCreditsType=" in raw:
                buckets["qolPlayerSkipCreditsClickEvent"].append(path)
            if b'"OnContinueWatchingClick"' in raw:
                buckets["qolPlayerContinueWatchingClickEvent"].append(path)
            if b'"OnNextEpisodeButtonClick"' in raw:
                buckets["qolPlayerNextEpisodeClickEvent"].append(path)
            if b'"OnWatchCreditsButtonClick"' in raw:
                buckets["qolPlayerWatchCreditsClickEvent"].append(path)

    return java_name_to_path, buckets


def discover_mapping_with_report(
    decompiled_dir: str | Path,
    *,
    apk_path: str | Path | None = None,
    classes4_sha256: str | None = None,
) -> tuple[dict[str, Any], dict[str, Any]]:
    """Discover all Scarlet symbols and resources from a decompiled Netflix directory.

    Returns (mapping_dict, report_dict).
    """
    t0 = time.monotonic()
    root = Path(decompiled_dir)
    p000o_dir = _find_obfuscated_package_dir(root / "sources")
    resources_dir = root / "resources"
    if not resources_dir.is_dir():
        raise FileNotFoundError(f"Decompiled resources directory not found: {resources_dir}")

    version_name, version_code, raw_version_name = _parse_manifest_version(resources_dir)
    if apk_path is not None:
        computed_sha256 = compute_classes4_sha256(apk_path)
        if computed_sha256 is None:
            raise ValueError(f"Could not compute classes4.dex SHA-256 from APK: {apk_path}")
        resolved_sha256 = computed_sha256
        sha_source = f"apk:{apk_path}"
    elif classes4_sha256:
        resolved_sha256 = classes4_sha256.strip().lower()
        sha_source = "cli:--classes4-sha256"
    else:
        resolved_sha256 = ""
        sha_source = "unset"

    java_name_to_path, buckets = _scan_obfuscated_sources(p000o_dir)
    public_map = _parse_public_xml(resources_dir / "res" / "values")
    strings_map = _parse_strings_xml(resources_dir / "res" / "values")

    text_cache: dict[Path, str] = {}

    def read_text(path: Path) -> str:
        cached = text_cache.get(path)
        if cached is None:
            cached = path.read_text(encoding="utf-8", errors="replace")
            text_cache[path] = cached
        return cached

    symbols: dict[str, str] = {}
    anchors: dict[str, str] = {}
    errors: list[str] = []
    resolved_paths: dict[str, Path] = {}
    cross_checks: list[str] = []
    spans_cache: dict[Path, tuple[str, list[dict[str, Any]]]] = {}

    def _get_file_spans(path: Path) -> tuple[str, list[dict[str, Any]]]:
        cached = spans_cache.get(path)
        if cached is None:
            txt = read_text(path)
            outer_rt = _extract_runtime_class_name(txt, path.stem)
            cached = (outer_rt, _parse_class_spans(txt, outer_rt))
            spans_cache[path] = cached
        return cached

    def _get_outer_span_and_body(path: Path) -> tuple[dict[str, Any] | None, str]:
        txt = read_text(path)
        _, all_spans = _get_file_spans(path)
        outer_spans = [sp for sp in all_spans if sp["depth"] == 0]
        if not outer_spans:
            return None, txt
        outer_sp = outer_spans[0]
        return outer_sp, _class_own_body(txt, outer_sp, all_spans)

    def _find_unique_inner_by_tostring(
        path: Path, anchor1: str, anchor2: str = ""
    ) -> tuple[dict[str, Any] | None, str | None, str | None]:
        """Return (span, own_body, error_reason) for a unique inner class whose toString contains anchors."""
        txt = read_text(path)
        _, all_spans = _get_file_spans(path)
        hits: list[tuple[dict[str, Any], str]] = []
        for sp in all_spans:
            if sp["depth"] < 1:
                continue
            own_body = _class_own_body(txt, sp, all_spans)
            ts_body = _extract_method_body(
                own_body,
                r"public\s+(?:final\s+)?String\s+toString\s*\(\s*\)\s*\{",
            )
            haystack = ts_body if ts_body is not None else (own_body if "toString(" in own_body else "")
            if haystack and anchor1 in haystack and (not anchor2 or anchor2 in haystack):
                hits.append((sp, own_body))
        if len(hits) == 1:
            return hits[0][0], hits[0][1], None
        if len(hits) == 0:
            return None, None, f"0 inner classes in {path.name} matched toString anchor {anchor1!r}"
        names = ", ".join(sorted(sp["runtime"] for sp, _ in hits[:6]))
        return None, None, f"ambiguous ({len(hits)} inner classes: {names}) in {path.name} for {anchor1!r}"

    def _norm_type_tail(t: str) -> str:
        """Normalize a Java type name for cross-method comparison (keeps Token.<inner> intact)."""
        cleaned = re.sub(r"<.*>", "", t).strip()
        if ".Token." in cleaned:
            return "Token." + cleaned.split(".Token.", 1)[1]
        parts = cleaned.split(".")
        if len(parts) >= 2 and parts[-2] and parts[-2][0].isupper():
            return f"{parts[-2]}.{parts[-1]}"
        return parts[-1]

    def require_unique_file(key: str, paths: list[Path], anchor_desc: str) -> tuple[Path | None, str | None]:
        if len(paths) == 1:
            p = paths[0]
            runtime = _extract_runtime_class_name(read_text(p), p.stem)
            symbols[key] = runtime
            anchors[key] = f"{anchor_desc} ({p.name})"
            resolved_paths[key] = p
            return p, runtime
        if len(paths) == 0:
            errors.append(f"{key}: 0 candidates matched anchor [{anchor_desc}]")
        else:
            names = ", ".join(sorted(p.name for p in paths[:8]))
            errors.append(
                f"{key}: ambiguous ({len(paths)} candidates: {names}) for anchor [{anchor_desc}]"
            )
        return None, None

    def set_member(key: str, matches: list[str], anchor_desc: str) -> str | None:
        unique = list(dict.fromkeys(matches))
        if len(unique) == 1:
            symbols[key] = unique[0]
            anchors[key] = anchor_desc
            return unique[0]
        if len(unique) == 0:
            errors.append(f"{key}: 0 matches for [{anchor_desc}]")
        else:
            errors.append(f"{key}: ambiguous ({unique}) for [{anchor_desc}]")
        return None

    # ---- Group 1: Adblock & Probes ----
    broker_path, _ = require_unique_file(
        "adPlaygraphBrokerClass",
        buckets["adPlaygraphBrokerClass"],
        '"AdsPlaygraphBroker" + "ADS - %s does not have one segment %s" / PlaylistMap',
    )
    ingest_method_re = re.compile(
        r"public\s+(?:final\s+)?([A-Za-z0-9_$.<>]+)\s+([A-Za-z0-9_$]+)\s*\(\s*long\s+\w+\s*,\s*"
        r"([A-Za-z0-9_$.<>]+)\s+\w+\s*,\s*String\s+\w+\s*,\s*String\s+\w+\s*,\s*"
        r"([A-Za-z0-9_$.<>]+)\s+\w+\s*,\s*List(?:<[^>]*>)?\s+\w+\s*\)"
    )

    def _find_vod_ingest_methods(txt: str) -> list[str]:
        return [
            m
            for ret_t, m, t2, t5 in ingest_method_re.findall(txt)
            if t2 not in _JAVA_PRIMITIVES and t5 not in _JAVA_PRIMITIVES
        ]

    blocker_candidates = _narrow_if_ambiguous(
        buckets["vodAdBlockerClass"],
        lambda p: bool(_find_vod_ingest_methods(read_text(p))),
    )
    blocker_path, _ = require_unique_file(
        "vodAdBlockerClass",
        blocker_candidates,
        '"HydrationRequestObservation(locationMs="',
    )
    if blocker_path is not None:
        _, blocker_own_body = _get_outer_span_and_body(blocker_path)
        m_ingest = _find_vod_ingest_methods(blocker_own_body)
        vod_ingest_method = set_member(
            "vodAdBlockerMethod",
            m_ingest,
            f"6-arg VOD ad-break ingest method (long, Adverts, String, String, Steering, List) in {blocker_path.name}",
        )
        if vod_ingest_method:
            cross_checks.append(
                f"OK vodAdBlockerClass ({symbols['vodAdBlockerClass']}) declares 6-arg ingest method {vod_ingest_method}"
            )
    else:
        errors.append("vodAdBlockerMethod: skipped because vodAdBlockerClass unresolved")

    # Resolve adBreakCallbackClass, vodAdSegmentClass & vodAdPlaygraphClass via broker reference
    if broker_path is not None:
        broker_java = broker_path.stem
        broker_txt = read_text(broker_path)

        def _is_broker_runnable(path: Path) -> bool:
            txt = read_text(path)
            return "implements Runnable" in txt and bool(
                re.search(
                    rf"public\s+(?:/\*\s*synthetic\s*\*/\s+)?{re.escape(path.stem)}\s*\(\s*{re.escape(broker_java)}\s+\w+\s*,",
                    txt,
                )
            )

        def _matches_cb_ctor(path: Path) -> bool:
            txt = read_text(path)
            return "implements Runnable" in txt and bool(
                re.search(
                    rf"public\s+(?:/\*\s*synthetic\s*\*/\s+)?{re.escape(path.stem)}\s*\(\s*"
                    rf"{re.escape(broker_java)}\s+\w+\s*,\s*long\s+\w+\s*,\s*List(?:<[^>]*>)?\s+\w+"
                    rf"(?:\s*,\s*byte\s+\w+)?\s*\)",
                    txt,
                )
            )

        def _matches_seg_obj_ctor(path: Path) -> bool:
            txt = read_text(path)
            return "implements Runnable" in txt and bool(
                re.search(
                    rf"public\s+(?:/\*\s*synthetic\s*\*/\s+)?{re.escape(path.stem)}\s*\(\s*"
                    rf"{re.escape(broker_java)}\s+\w+\s*,\s*Object\s+\w+"
                    rf"(?:\s*,\s*byte\s+\w+)?\s*\)",
                    txt,
                )
            )

        def _matches_seg_single_ref_ctor(path: Path) -> bool:
            txt = read_text(path)
            if "implements Runnable" not in txt:
                return False
            m_c = re.search(
                rf"public\s+(?:/\*\s*synthetic\s*\*/\s+)?{re.escape(path.stem)}\s*\(\s*"
                rf"{re.escape(broker_java)}\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+"
                rf"(?:\s*,\s*byte\s+\w+)?\s*\)",
                txt,
            )
            if not m_c:
                return False
            arg_type = m_c.group(1)
            return (
                arg_type not in _JAVA_PRIMITIVES
                and arg_type != "List"
                and "switch (" not in txt
                and ".ordinal()" not in txt
            )

        # Collect all Runnable helper classes constructed inside broker_path taking (broker_java, ...)
        broker_new_names = list(
            dict.fromkeys(re.findall(r"\bnew\s+([A-Za-z0-9_$]+)\s*\(", broker_txt))
        )
        broker_runnables: list[Path] = [
            java_name_to_path[c]
            for c in broker_new_names
            if c in java_name_to_path and _is_broker_runnable(java_name_to_path[c])
        ]

        p000o_broker_runnables_cache: list[Path] | None = None

        def _scan_p000o_broker_runnables() -> list[Path]:
            nonlocal p000o_broker_runnables_cache
            if p000o_broker_runnables_cache is not None:
                return p000o_broker_runnables_cache
            needle = broker_java.encode("utf-8")
            found: list[Path] = []
            with os.scandir(p000o_dir) as it:
                for entry in it:
                    if not entry.name.endswith(".java") or not entry.is_file():
                        continue
                    with open(entry.path, "rb") as fh:
                        raw = fh.read()
                    if b"implements Runnable" in raw and needle in raw:
                        cand = Path(entry.path)
                        if _is_broker_runnable(cand):
                            found.append(cand)
            p000o_broker_runnables_cache = found
            return found

        # 1. adBreakCallbackClass: post(new <Cls>(this, j, list[, (byte) 0]))
        cb_post_names = list(
            dict.fromkeys(
                re.findall(
                    r"\.post\s*\(\s*new\s+([A-Za-z0-9_$]+)\s*\(",
                    broker_txt,
                )
            )
        )
        cb_paths = [
            java_name_to_path[c]
            for c in cb_post_names
            if c in java_name_to_path and _matches_cb_ctor(java_name_to_path[c])
        ]
        if not cb_paths:
            cb_paths = [p for p in broker_runnables if _matches_cb_ctor(p)]
        if not cb_paths:
            cb_paths = [p for p in _scan_p000o_broker_runnables() if _matches_cb_ctor(p)]
        cb_set = set(cb_paths)

        # 2. vodAdSegmentClass: primary (PlaylistTimestamp) -> fallback (broker Runnable(broker, Object[, byte]))
        seg_candidates = [
            p for p in buckets["vodAdSegmentClass"] if _matches_seg_obj_ctor(p)
        ]
        if not seg_candidates:
            seg_candidates = [
                p for p in broker_runnables if p not in cb_set and _matches_seg_obj_ctor(p)
            ]
        if not seg_candidates:
            seg_candidates = [
                p for p in broker_runnables if p not in cb_set and _matches_seg_single_ref_ctor(p)
            ]
        if not seg_candidates:
            seg_candidates = [
                p
                for p in _scan_p000o_broker_runnables()
                if p not in cb_set and _matches_seg_obj_ctor(p)
            ]
        seg_set = set(seg_candidates)

        # 3. vodAdPlaygraphClass: primary (AdInterstitialBefore/After) -> fallback (remaining broker Runnable)
        pg_candidates = [
            p for p in buckets["vodAdPlaygraphClass"] if _is_broker_runnable(p)
        ]
        if not pg_candidates:
            pg_candidates = [
                p for p in broker_runnables if p not in cb_set and p not in seg_set
            ]
            pg_candidates = _narrow_if_ambiguous(
                pg_candidates,
                lambda p: any(
                    tok in read_text(p)
                    for tok in ("switch (", ".ordinal()", "AdInterstitial", "PlaylistMap")
                ),
            )
        if not pg_candidates:
            pg_candidates = [
                p
                for p in _scan_p000o_broker_runnables()
                if p not in cb_set and p not in seg_set
            ]
            pg_candidates = _narrow_if_ambiguous(
                pg_candidates,
                lambda p: any(
                    tok in read_text(p)
                    for tok in ("switch (", ".ordinal()", "AdInterstitial", "PlaylistMap")
                ),
            )

        seg_path, _ = require_unique_file(
            "vodAdSegmentClass",
            seg_candidates,
            f"Runnable(broker={broker_java}, Object[, byte]) dispatching segment timestamp",
        )
        pg_path, _ = require_unique_file(
            "vodAdPlaygraphClass",
            pg_candidates,
            f"Runnable(broker={broker_java}, ...) dispatching playgraph interstitials",
        )
        cb_path, _ = require_unique_file(
            "adBreakCallbackClass",
            cb_paths,
            f"Runnable(broker={broker_java}, long, List[, byte]) posted from {broker_path.name}",
        )
        # Cross-validate Playgraph broker <-> Runnable helpers
        for helper_key, helper_path, sig_check, sig_desc in (
            ("adBreakCallbackClass", cb_path, _matches_cb_ctor, "(broker, long, List[, byte])"),
            ("vodAdSegmentClass", seg_path, lambda p: _matches_seg_obj_ctor(p) or _matches_seg_single_ref_ctor(p), "(broker, <ref>[, byte])"),
            ("vodAdPlaygraphClass", pg_path, _is_broker_runnable, "(broker, ...)"),
        ):
            if helper_path is None:
                continue
            if not sig_check(helper_path):
                errors.append(
                    f"cross-check[{helper_key}->adPlaygraphBrokerClass]: "
                    f"{symbols.get(helper_key)} ({helper_path.name}) does not match Runnable{sig_desc} for {broker_java}"
                )
            elif f"new {helper_path.stem}(" in broker_txt or helper_path.stem in broker_txt:
                cross_checks.append(
                    f"OK {helper_key} ({symbols[helper_key]}) is Runnable{sig_desc} constructed/referenced by adPlaygraphBrokerClass ({symbols['adPlaygraphBrokerClass']})"
                )
            else:
                cross_checks.append(
                    f"OK {helper_key} ({symbols[helper_key]}) is Runnable{sig_desc} referencing adPlaygraphBrokerClass ({symbols['adPlaygraphBrokerClass']})"
                )
    else:
        for missing_k in ("vodAdSegmentClass", "vodAdPlaygraphClass", "adBreakCallbackClass"):
            errors.append(f"{missing_k}: skipped because adPlaygraphBrokerClass was unresolved")

    # Pause ad event inner class & metadata coroutine
    pe_candidates = _narrow_if_ambiguous(
        buckets["pauseAdEventClass"],
        lambda p: "PauseAdsPlayerData" in read_text(p),
    )
    pe_candidates = _narrow_if_ambiguous(
        pe_candidates,
        lambda p: "PlayerExtras" in read_text(p),
    )
    pe_path: Path | None = None
    pe_inner_body: str | None = None
    if len(pe_candidates) == 1:
        pe_path = pe_candidates[0]
        pe_sp, pe_inner_body, pe_err = _find_unique_inner_by_tostring(
            pe_path, "PlayerPaused(pauseAdsPlayerData="
        )
        if pe_sp is not None and pe_inner_body is not None:
            symbols["pauseAdEventClass"] = pe_sp["runtime"]
            resolved_paths["pauseAdEventClass"] = pe_path
            anchors["pauseAdEventClass"] = (
                f'Unique inner class toString "PlayerPaused(pauseAdsPlayerData=" [depth={pe_sp["depth"]}] ({pe_path.name})'
            )
            cross_checks.append(
                f"OK pauseAdEventClass ({pe_sp['runtime']}) verified as unique PlayerEvent inner class in {pe_path.name}"
            )
        else:
            errors.append(f"pauseAdEventClass: {pe_err}")
    else:
        errors.append(
            f'pauseAdEventClass: expected 1 file with "PlayerPaused(pauseAdsPlayerData=", got {len(pe_candidates)}'
        )

    # Primary (9.93-9.94): SuspendLambda/invokeSuspend coroutine referencing PlayerEvent / PauseAdsPlayerData / PauseAds.
    # Never accept an unrelated SuspendLambda that only has .bookmarkMs.
    pm_candidates = [
        p
        for p in buckets["pauseAdMetadataClass"]
        if (
            ("extends SuspendLambda" in read_text(p) or "invokeSuspend(" in read_text(p))
            and (
                (pe_path is not None and pe_path.stem in read_text(p))
                or "PauseAdsPlayerData" in read_text(p)
                or "PauseAds" in read_text(p)
            )
        )
    ]
    pm_ctor_needle = ""
    if pe_path is not None:
        inner_short = (
            symbols.get("pauseAdEventClass", "").rsplit("$", 1)[-1]
            if "$" in symbols.get("pauseAdEventClass", "")
            else ""
        )
        if inner_short:
            pm_ctor_needle = f"new {pe_path.stem}.{inner_short}("
    # Secondary (9.95+): non-SuspendLambda PlayerPaused / PauseAdsPlayerData emitter (e.g. PlayerFragmentV2 o.ovD)
    if not pm_candidates:
        ctor_needle_bytes = pm_ctor_needle.encode("ascii", errors="ignore") if pm_ctor_needle else b""
        with os.scandir(p000o_dir) as it:
            for entry in it:
                if not entry.name.endswith(".java") or not entry.is_file():
                    continue
                if pe_path is not None and entry.name == pe_path.name:
                    continue
                with open(entry.path, "rb") as fh:
                    raw_pm = fh.read()
                if (ctor_needle_bytes and ctor_needle_bytes in raw_pm) or (
                    b"new PauseAdsPlayerData(" in raw_pm
                ):
                    pm_candidates.append(Path(entry.path))
        if pm_ctor_needle:
            pm_candidates = _narrow_if_ambiguous(
                pm_candidates, lambda p: pm_ctor_needle in read_text(p)
            )
        pm_candidates = _narrow_if_ambiguous(
            pm_candidates, lambda p: "new PauseAdsPlayerData(" in read_text(p)
        )
    pm_candidates = _narrow_if_ambiguous(
        pm_candidates, lambda p: ".bookmarkMs" in read_text(p)
    )
    pm_candidates = _narrow_if_ambiguous(
        pm_candidates, lambda p: "String str," in read_text(p)
    )
    if pe_path is not None:
        pm_candidates = _narrow_if_ambiguous(
            pm_candidates,
            lambda p: pe_path.stem in read_text(p) or "PauseAds" in read_text(p),
        )
    for pm_hint in (
        "PlayerExtras",
        "PlayContext",
        "TaskMode",
        "Lcom/netflix/mediaclient/ui/player/v2/PlayerData;",
        "invokeSuspend(",
    ):
        pm_candidates = _narrow_if_ambiguous(
            pm_candidates, lambda p, h=pm_hint: h in read_text(p)
        )
    pm_path, _ = require_unique_file(
        "pauseAdMetadataClass",
        pm_candidates,
        "pause-ad metadata/emitter class (SuspendLambda + PauseAds/PlayerEvent OR new PauseAdsPlayerData / PlayerPaused emitter)",
    )
    if pm_path is not None:
        pm_txt = read_text(pm_path)
        has_emitter = (pm_ctor_needle and pm_ctor_needle in pm_txt) or (
            "new PauseAdsPlayerData(" in pm_txt
        )
        has_coro = ("extends SuspendLambda" in pm_txt or "invokeSuspend(" in pm_txt) and (
            (pe_path is not None and pe_path.stem in pm_txt)
            or "PauseAdsPlayerData" in pm_txt
            or "PauseAds" in pm_txt
        )
        if has_emitter:
            via = []
            if pm_ctor_needle and pm_ctor_needle in pm_txt:
                via.append(pm_ctor_needle + "...)")
            if "new PauseAdsPlayerData(" in pm_txt:
                via.append("new PauseAdsPlayerData(...)")
            cross_checks.append(
                f"OK pauseAdMetadataClass ({symbols['pauseAdMetadataClass']}) emits pause-ad via {' + '.join(via)}"
            )
        elif has_coro:
            link_via = (
                pe_path.stem
                if (pe_path is not None and pe_path.stem in pm_txt)
                else ("PauseAdsPlayerData" if "PauseAdsPlayerData" in pm_txt else "PauseAds")
            )
            cross_checks.append(
                f"OK pauseAdMetadataClass ({symbols['pauseAdMetadataClass']}) coroutine links to pause-ad flow via {link_via}"
            )
        else:
            errors.append(
                f"cross-check[pauseAdMetadataClass]: {symbols['pauseAdMetadataClass']} ({pm_path.name}) "
                f"neither emits PauseAdsPlayerData/PlayerPaused nor is a PauseAds coroutine"
            )

    # ---- Group 2: Hawkins (R8-full-mode resilient: zero dependency on Token / Appearance / HawkinsTheme) ----
    ts_peek_java = (
        buckets["composeTextStyleClass"][0].stem
        if len(buckets["composeTextStyleClass"]) == 1
        else None
    )
    hk_color_token_type: str | None = None
    hk_composer_types: dict[str, str] = {}
    hk_view_color_single_tok: str | None = None
    hk_view_color_multi_tok: str | None = None
    hk_dimen_compose_tok: str | None = None
    hk_dimen_view_tok: str | None = None
    hk_typo_compose_tok: str | None = None
    hk_typo_view_tok: str | None = None

    hk_color_path, _ = require_unique_file(
        "hawkinsColorClass",
        buckets["hawkinsColorClass"],
        '"Could not find base color values"',
    )
    hk_color_method = None
    if hk_color_path is not None:
        _, hk_color_own = _get_outer_span_and_body(hk_color_path)
        m_hc_tuples = [
            (m, t1, t2)
            for m, t1, t2 in re.findall(
                r"public\s+static\s+(?:final\s+)?long\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"([A-Za-z0-9_$.]+)\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                hk_color_own,
            )
            if t1 not in _JAVA_PRIMITIVES and t2 not in _JAVA_PRIMITIVES
        ]
        selected_hc = list(m_hc_tuples)
        if len(dict.fromkeys(m for m, _, _ in selected_hc)) > 1:
            by_iface = [
                tup
                for tup in selected_hc
                if tup[2].startswith("InterfaceC") or "Composer" in tup[2]
            ]
            if by_iface:
                selected_hc = by_iface
        if len(dict.fromkeys(m for m, _, _ in selected_hc)) > 1:
            by_token = [tup for tup in selected_hc if "Token." in tup[1]]
            if by_token:
                selected_hc = by_token
        m_hc = list(dict.fromkeys(m for m, _, _ in selected_hc))
        hk_color_method = set_member(
            "hawkinsColorMethod",
            m_hc,
            f"2-arg static long(<TokenColor>, <Composer>) in {hk_color_path.name}",
        )
        if hk_color_method is not None and len(selected_hc) >= 1:
            matching_hc = [tup for tup in selected_hc if tup[0] == hk_color_method]
            if matching_hc:
                hk_color_token_type = _norm_type_tail(matching_hc[0][1])
                hk_composer_types["hawkinsColorMethod"] = _norm_type_tail(matching_hc[0][2])
    else:
        errors.append("hawkinsColorMethod: skipped because hawkinsColorClass unresolved")

    if hk_color_path is not None and hk_color_method:
        hk_color_txt = read_text(hk_color_path)
        cast_types = list(
            dict.fromkeys(
                re.findall(
                    r"([A-Za-z0-9_$]+)\s+\w+\s*=\s*\(\1\)\s*\w+\.[A-Za-z0-9_$]+\(",
                    hk_color_txt,
                )
            )
        )
        call_needle = f"{hk_color_path.stem}.{hk_color_method}("
        call_needle_bytes = call_needle.encode("utf-8")
        heavy_callers: list[Path] = []
        with os.scandir(p000o_dir) as it:
            for entry in it:
                if not entry.name.endswith(".java") or not entry.is_file():
                    continue
                cand = Path(entry.path)
                if cand == hk_color_path:
                    continue
                with open(entry.path, "rb") as fh:
                    raw = fh.read()
                if call_needle_bytes in raw and raw.count(call_needle_bytes) >= 100:
                    heavy_callers.append(cand)
        matched_map_types = [
            t for t in cast_types if any(f"new {t}(" in read_text(p) for p in heavy_callers)
        ]
        map_type_name = matched_map_types[0] if len(matched_map_types) == 1 else None
        if map_type_name is not None:
            color_map_candidates = [
                p for p in heavy_callers if f"new {map_type_name}(" in read_text(p)
            ]
        else:
            color_map_candidates = heavy_callers
        hk_map_path, _ = require_unique_file(
            "hawkinsColorMapClass",
            color_map_candidates,
            f"Hawkins color map builder constructing {map_type_name or 'ColorMap'} & calling {call_needle} >=100x",
        )
        if hk_map_path is not None:
            _, hk_map_own = _get_outer_span_and_body(hk_map_path)
            ret_pat = re.escape(map_type_name) if map_type_name else r"[A-Za-z0-9_$.]+"
            m_hm_tuples = [
                (ret_t, m, t1, t2)
                for ret_t, m, t1, t2 in re.findall(
                    rf"public\s+static\s+(?:final\s+)?({ret_pat})\s+([A-Za-z0-9_$]+)\s*\(\s*"
                    r"([A-Za-z0-9_$.]+)\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*,\s*int\s+\w+\s*\)",
                    hk_map_own,
                )
                if ret_t not in _JAVA_PRIMITIVES
                and t1 not in _JAVA_PRIMITIVES
                and t2 not in _JAVA_PRIMITIVES
            ]
            hk_map_method = set_member(
                "hawkinsColorMapMethod",
                [m for _, m, _, _ in m_hm_tuples],
                f"static {map_type_name or 'ColorMap'}(Fn, Composer, int) in {hk_map_path.name}",
            )
            if hk_map_method is not None and m_hm_tuples:
                hm_hit = next(tup for tup in m_hm_tuples if tup[1] == hk_map_method)
                hk_composer_types["hawkinsColorMapMethod"] = _norm_type_tail(hm_hit[3])
                cross_checks.append(
                    f"OK hawkinsColorMapClass ({symbols['hawkinsColorMapClass']}.{hk_map_method} -> {hm_hit[0]}) "
                    f"calls {symbols['hawkinsColorClass']}.{hk_color_method} >=100x"
                )
        else:
            errors.append("hawkinsColorMapMethod: skipped because hawkinsColorMapClass unresolved")
    else:
        errors.append("hawkinsColorMapClass: skipped because hawkinsColorClass/Method unresolved")
        errors.append("hawkinsColorMapMethod: skipped because hawkinsColorClass/Method unresolved")

    hk_view_color_path, _ = require_unique_file(
        "hawkinsViewColorClass",
        buckets["hawkinsViewColorClass"],
        '"Could not find dark color values for base theme" + Color.argb',
    )
    if hk_view_color_path is not None:
        _, hvc_own = _get_outer_span_and_body(hk_view_color_path)
        m_hvc_single_tuples = [
            (m, t1)
            for m, t1 in re.findall(
                r"public\s+static\s+(?:final\s+)?int\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                hvc_own,
            )
            if t1 not in _JAVA_PRIMITIVES
        ]
        sel_hvc_single = list(m_hvc_single_tuples)
        if len(dict.fromkeys(m for m, _ in sel_hvc_single)) > 1:
            by_tok = [tup for tup in sel_hvc_single if "Token." in tup[1]]
            if by_tok:
                sel_hvc_single = by_tok
        hvc_single_m = set_member(
            "hawkinsViewColorMethodSingle",
            [m for m, _ in sel_hvc_single],
            f"1-arg static int(<TokenColor>) in {hk_view_color_path.name}",
        )
        if hvc_single_m is not None:
            hk_view_color_single_tok = _norm_type_tail(
                next(t1 for m, t1 in sel_hvc_single if m == hvc_single_m)
            )
        m_hvc_multi_tuples = [
            (m, t1, t2)
            for m, t1, t2 in re.findall(
                r"public\s+static\s+(?:final\s+)?int\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"([A-Za-z0-9_$.]+)\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*,\s*int\s+\w+\s*\)",
                hvc_own,
            )
            if t1 not in _JAVA_PRIMITIVES and t2 not in _JAVA_PRIMITIVES
        ]
        hvc_multi_m = set_member(
            "hawkinsViewColorMethodMulti",
            [m for m, _, _ in m_hvc_multi_tuples],
            f"3-arg static int(<TokenColor>, <Appearance>, int) in {hk_view_color_path.name}",
        )
        if hvc_multi_m is not None:
            hk_view_color_multi_tok = _norm_type_tail(
                next(t1 for m, t1, _ in m_hvc_multi_tuples if m == hvc_multi_m)
            )
    else:
        errors.append("hawkinsViewColorMethodSingle: skipped because hawkinsViewColorClass unresolved")
        errors.append("hawkinsViewColorMethodMulti: skipped because hawkinsViewColorClass unresolved")

    hk_dimen_path, _ = require_unique_file(
        "hawkinsDimenClass",
        buckets["hawkinsDimenClass"],
        '"Could not find base dimension values"',
    )
    if hk_dimen_path is not None:
        _, hd_own = _get_outer_span_and_body(hk_dimen_path)
        m_hd_compose_tuples = [
            (m, t1, t2)
            for m, t1, t2 in re.findall(
                r"public\s+static\s+(?:final\s+)?float\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"([A-Za-z0-9_$.]+)\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                hd_own,
            )
            if t1 not in _JAVA_PRIMITIVES and t2 not in _JAVA_PRIMITIVES
        ]
        sel_hd_compose = list(m_hd_compose_tuples)
        if len(dict.fromkeys(m for m, _, _ in sel_hd_compose)) > 1:
            by_iface = [
                tup
                for tup in sel_hd_compose
                if tup[2].startswith("InterfaceC") or "Composer" in tup[2]
            ]
            if by_iface:
                sel_hd_compose = by_iface
        hd_compose_m = set_member(
            "hawkinsDimenComposeMethod",
            [m for m, _, _ in sel_hd_compose],
            f"2-arg static float(<TokenDimen>, <Composer>) in {hk_dimen_path.name}",
        )
        if hd_compose_m is not None:
            hd_hit = next(tup for tup in sel_hd_compose if tup[0] == hd_compose_m)
            hk_dimen_compose_tok = _norm_type_tail(hd_hit[1])
            hk_composer_types["hawkinsDimenComposeMethod"] = _norm_type_tail(hd_hit[2])
        m_hd_view_tuples = [
            (m, t1)
            for m, t1 in re.findall(
                r"public\s+static\s+(?:final\s+)?float\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                hd_own,
            )
            if t1 not in _JAVA_PRIMITIVES
        ]
        hd_view_m = set_member(
            "hawkinsDimenViewMethod",
            [m for m, _ in m_hd_view_tuples],
            f"1-arg static float(<TokenDimen>) in {hk_dimen_path.name}",
        )
        if hd_view_m is not None:
            hk_dimen_view_tok = _norm_type_tail(
                next(t1 for m, t1 in m_hd_view_tuples if m == hd_view_m)
            )
    else:
        errors.append("hawkinsDimenComposeMethod: skipped because hawkinsDimenClass unresolved")
        errors.append("hawkinsDimenViewMethod: skipped because hawkinsDimenClass unresolved")

    hk_typo_candidates = list(buckets["hawkinsTypographyClass"])
    if ts_peek_java:
        hk_typo_candidates = _narrow_if_ambiguous(
            hk_typo_candidates, lambda p: ts_peek_java in read_text(p)
        )
    hk_typo_path, _ = require_unique_file(
        "hawkinsTypographyClass",
        hk_typo_candidates,
        '" typography values" (Compose Hawkins typography resolver)',
    )
    if hk_typo_path is not None:
        _, ht_own = _get_outer_span_and_body(hk_typo_path)
        m_ht_tuples = [
            (ret_t, m, t1, t2)
            for ret_t, m, t1, t2 in re.findall(
                r"public\s+static\s+(?:final\s+)?([A-Za-z0-9_$.]+)\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"([A-Za-z0-9_$.]+)\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                ht_own,
            )
            if ret_t not in _JAVA_PRIMITIVES
            and t1 not in _JAVA_PRIMITIVES
            and t2 not in _JAVA_PRIMITIVES
        ]
        sel_ht = list(m_ht_tuples)
        if ts_peek_java:
            # Strict cross-type requirement: Compose typography resolver MUST return composeTextStyleClass.
            sel_ht = [
                tup
                for tup in sel_ht
                if tup[0] == ts_peek_java or tup[0].endswith(f".{ts_peek_java}")
            ]
        if len(dict.fromkeys(m for _, m, _, _ in sel_ht)) > 1:
            by_iface = [
                tup
                for tup in sel_ht
                if tup[3].startswith("InterfaceC") or "Composer" in tup[3]
            ]
            if by_iface:
                sel_ht = by_iface
        ht_m = set_member(
            "hawkinsTypographyMethod",
            [m for _, m, _, _ in sel_ht],
            f"2-arg static {ts_peek_java or 'TextStyle'}(<TokenTypo>, <Composer>) in {hk_typo_path.name}",
        )
        if ht_m is not None:
            ht_hit = next(tup for tup in sel_ht if tup[1] == ht_m)
            hk_typo_compose_tok = _norm_type_tail(ht_hit[2])
            hk_composer_types["hawkinsTypographyMethod"] = _norm_type_tail(ht_hit[3])
            if ts_peek_java:
                cross_checks.append(
                    f"OK hawkinsTypographyMethod ({symbols['hawkinsTypographyClass']}.{ht_m}) returns composeTextStyleClass ({ts_peek_java})"
                )
    else:
        errors.append("hawkinsTypographyMethod: skipped because hawkinsTypographyClass unresolved")

    hk_view_typo_path, _ = require_unique_file(
        "hawkinsViewTypographyClass",
        buckets["hawkinsViewTypographyClass"],
        '"Typography token must have a value for the base theme"',
    )
    if hk_view_typo_path is not None:
        _, hvt_own = _get_outer_span_and_body(hk_view_typo_path)
        m_hvt_tuples = [
            (m, t2)
            for m, t2 in re.findall(
                r"public\s+static\s+(?:final\s+)?void\s+([A-Za-z0-9_$]+)\s*\(\s*"
                r"(?:[A-Za-z0-9_.]+\.)?View\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                hvt_own,
            )
            if t2 not in _JAVA_PRIMITIVES
        ]
        hvt_m = set_member(
            "hawkinsViewTypographyMethod",
            [m for m, _ in m_hvt_tuples],
            f"2-arg static void(View, <TokenTypo>) in {hk_view_typo_path.name}",
        )
        if hvt_m is not None:
            hk_typo_view_tok = _norm_type_tail(
                next(t2 for m, t2 in m_hvt_tuples if m == hvt_m)
            )
    else:
        errors.append("hawkinsViewTypographyMethod: skipped because hawkinsViewTypographyClass unresolved")

    # Cross-validate Hawkins token-type & Compose Composer parameter consistency
    for hk_pair_label, tok_a, tok_b in (
        ("HawkinsColorToken(compose/viewSingle)", hk_color_token_type, hk_view_color_single_tok),
        ("HawkinsColorToken(viewSingle/viewMulti)", hk_view_color_single_tok, hk_view_color_multi_tok),
        ("HawkinsDimenToken(compose/view)", hk_dimen_compose_tok, hk_dimen_view_tok),
        ("HawkinsTypographyToken(compose/view)", hk_typo_compose_tok, hk_typo_view_tok),
    ):
        if tok_a and tok_b:
            if tok_a == tok_b:
                cross_checks.append(f"OK {hk_pair_label} share token type {tok_a}")
            else:
                errors.append(
                    f"cross-check[{hk_pair_label}]: token type mismatch ({tok_a!r} != {tok_b!r})"
                )
    if len(hk_composer_types) >= 2:
        unique_composers = set(hk_composer_types.values())
        if len(unique_composers) == 1:
            cross_checks.append(
                f"OK Hawkins Compose resolvers ({len(hk_composer_types)}) share Composer type {next(iter(unique_composers))}"
            )
        else:
            details = ", ".join(f"{k}={v}" for k, v in sorted(hk_composer_types.items()))
            errors.append(
                f"cross-check[HawkinsComposerType]: Compose Hawkins methods disagree on Composer param type ({details})"
            )

    # ---- Group 3: Compose Typography & Snapshot ----
    ts_path, _ = require_unique_file(
        "composeTextStyleClass",
        buckets["composeTextStyleClass"],
        '"TextStyle(color=" + ", fontWeight=" + ", lineHeight="',
    )
    fw_path, _ = require_unique_file(
        "composeFontWeightClass",
        buckets["composeFontWeightClass"],
        '"Font weight can be in range [1, 1000]. Current value: " + "FontWeight(weight="',
    )
    ff_path, _ = require_unique_file(
        "composeFontFamilyClass",
        buckets["composeFontFamilyClass"],
        '"FontFamily.SansSerif" + "FontFamily.Serif" + "FontFamily.Monospace"',
    )
    require_unique_file(
        "composeTextUnitClass",
        buckets["composeTextUnitClass"],
        '"Cannot perform operation for Unspecified type." + 4294967296L',
    )

    if ts_path is not None:
        _, ts_own = _get_outer_span_and_body(ts_path)
        ts_java = ts_path.stem
        span_matches = [
            _resolve_runtime_field_name(ts_own, f)
            for f in re.findall(
                r'", alpha="\);\s*[A-Za-z0-9_$]+\s+\w+\s*=\s*this\.([A-Za-z0-9_$]+)\s*;',
                ts_own,
            )
        ]
        ts_span_fld = set_member(
            "composeTextStyleSpanField",
            span_matches,
            f'SpanStyle field read after ", alpha=" in {ts_path.name}.toString()',
        )
        para_matches = [
            _resolve_runtime_field_name(ts_own, f)
            for f in re.findall(
                r'", textAlign="\);\s*[A-Za-z0-9_$]+\s+\w+\s*=\s*this\.([A-Za-z0-9_$]+)\s*;',
                ts_own,
            )
        ]
        ts_para_fld = set_member(
            "composeTextStyleParaField",
            para_matches,
            f'ParagraphStyle field read after ", textAlign=" in {ts_path.name}.toString()',
        )
        if fw_path is not None and ff_path is not None:
            copy_matches = re.findall(
                rf"public\s+static\s+{re.escape(ts_java)}\s+([A-Za-z0-9_$]+)\s*\(\s*"
                rf"{re.escape(ts_java)}\s+\w+\s*,\s*long\s+\w+\s*,\s*long\s+\w+\s*,\s*"
                rf"{re.escape(fw_path.stem)}\s+\w+\s*,\s*{re.escape(ff_path.stem)}\s+\w+\s*,",
                ts_own,
            )
            ts_copy_m = set_member(
                "composeTextStyleCopyMethod",
                copy_matches,
                f"static copy(TextStyle, long, long, FontWeight, FontFamily, ...) in {ts_path.name}",
            )
            if ts_copy_m:
                cross_checks.append(
                    f"OK composeTextStyleClass ({symbols['composeTextStyleClass']}.{ts_copy_m}) "
                    f"links composeFontWeightClass ({symbols['composeFontWeightClass']}) & composeFontFamilyClass ({symbols['composeFontFamilyClass']})"
                )
        else:
            errors.append(
                "composeTextStyleCopyMethod: skipped because composeFontWeightClass/composeFontFamilyClass unresolved"
            )
    else:
        for missing_k in (
            "composeTextStyleSpanField",
            "composeTextStyleParaField",
            "composeTextStyleCopyMethod",
        ):
            errors.append(f"{missing_k}: skipped because composeTextStyleClass unresolved")

    if fw_path is not None:
        _, fw_own = _get_outer_span_and_body(fw_path)
        set_member(
            "composeFontWeightValueField",
            [
                _resolve_runtime_field_name(fw_own, f)
                for f in re.findall(r"public\s+final\s+int\s+([A-Za-z0-9_$]+)\s*;", fw_own)
            ],
            f"public final int weight field in {fw_path.name}",
        )
    else:
        errors.append("composeFontWeightValueField: skipped because composeFontWeightClass unresolved")

    sf_method_pat = (
        r"public\s+static\s+(?:final\s+)?[A-Za-z0-9_$]+\s+([A-Za-z0-9_$]+)\s*"
        r"\(\s*Object\s+\w+\s*\)\s*\{\s*return\s+new\s+ParcelableSnapshotMutableState\s*\("
    )
    sf_candidates = [
        p
        for p in buckets["composeSnapshotFactoryClass"]
        if re.search(sf_method_pat, read_text(p))
    ]
    sf_path, _ = require_unique_file(
        "composeSnapshotFactoryClass",
        sf_candidates,
        "1-arg static mutableStateOf(Object) returning ParcelableSnapshotMutableState",
    )
    if sf_path is not None:
        _, sf_own = _get_outer_span_and_body(sf_path)
        sf_m = set_member(
            "composeSnapshotFactoryMethod",
            re.findall(sf_method_pat, sf_own),
            f"1-arg static mutableStateOf(Object) returning ParcelableSnapshotMutableState in {sf_path.name}",
        )
        if sf_m:
            cross_checks.append(
                f"OK composeSnapshotFactoryClass ({symbols['composeSnapshotFactoryClass']}.{sf_m}) returns ParcelableSnapshotMutableState"
            )
    else:
        errors.append("composeSnapshotFactoryMethod: skipped because composeSnapshotFactoryClass unresolved")

    ss_path, _ = require_unique_file(
        "composeSnapshotStateClass",
        buckets["composeSnapshotStateClass"],
        '"MutableState(value=" + ")@"',
    )
    if ss_path is not None:
        _, ss_own = _get_outer_span_and_body(ss_path)
        getters = [
            m
            for m in re.findall(
                r"public\s+(?:final\s+)?Object\s+([A-Za-z0-9_$]+)\s*\(\s*\)",
                ss_own,
            )
            if m != "clone"
        ]
        setters = [
            m
            for m in re.findall(
                r"public\s+(?:final\s+)?void\s+([A-Za-z0-9_$]+)\s*\(\s*Object\s+\w+\s*\)",
                ss_own,
            )
            if m != "equals"
        ]
        # Prefer overloaded getter/setter pair when multiple getters or setters exist; otherwise resolve each uniquely
        # (R8 may assign distinct obfuscated names to getValue() and setValue(Object), e.g. a() and e(Object) on 9.95.0-74917).
        if len(dict.fromkeys(getters)) > 1:
            paired_g = [m for m in getters if m in set(setters)]
            if paired_g:
                getters = paired_g
        if len(dict.fromkeys(setters)) > 1:
            paired_s = [m for m in setters if m in set(getters)]
            if paired_s:
                setters = paired_s
            else:
                sync_s = [
                    m
                    for m in setters
                    if "synchronized" in (
                        _extract_method_body(
                            ss_own,
                            rf"public\s+(?:final\s+)?void\s+{re.escape(m)}\s*\(\s*Object\s+\w+\s*\)\s*\{{",
                        )
                        or ""
                    )
                ]
                if sync_s:
                    setters = sync_s
        ss_get_m = set_member(
            "composeSnapshotStateMethod",
            getters,
            f"0-arg Object getValue() method in {ss_path.name}",
        )
        ss_set_m = set_member(
            "composeSnapshotStateSetMethod",
            setters,
            f"1-arg void setValue(Object) method in {ss_path.name}",
        )
        if ss_get_m and ss_set_m:
            split_note = " (split R8 names)" if ss_get_m != ss_set_m else " (overloaded)"
            cross_checks.append(
                f"OK composeSnapshotStateClass ({symbols['composeSnapshotStateClass']}) declares Object {ss_get_m}() and void {ss_set_m}(Object){split_note}"
            )
    else:
        errors.append("composeSnapshotStateMethod: skipped because composeSnapshotStateClass unresolved")
        errors.append("composeSnapshotStateSetMethod: skipped because composeSnapshotStateClass unresolved")

    # ---- Group 4: Compose Shapes, Borders, Spacing ----
    corner_path, _ = require_unique_file(
        "composeCornerClass",
        buckets["composeCornerClass"],
        '"CornerSize(size = " + ".dp)"',
    )
    if corner_path is not None:
        _, c_own = _get_outer_span_and_body(corner_path)
        set_member(
            "composeCornerMethod",
            [
                m
                for m, t2 in re.findall(
                    r"public\s+(?:final\s+)?float\s+([A-Za-z0-9_$]+)\s*\(\s*long\s+\w+\s*,\s*([A-Za-z0-9_$.]+)\s+\w+\s*\)",
                    c_own,
                )
                if t2 not in _JAVA_PRIMITIVES
            ],
            f"toPx(long, Density) method in {corner_path.name}",
        )
        set_member(
            "composeCornerDpField",
            [
                _resolve_runtime_field_name(c_own, f)
                for f in re.findall(r"public\s+final\s+float\s+([A-Za-z0-9_$]+)\s*;", c_own)
            ],
            f"public final float dp field in {corner_path.name}",
        )

        shape_factory_candidates = [
            p
            for p in buckets["composeShapeFactoryCandidates"]
            if f"new {corner_path.stem}(" in read_text(p)
        ]
        sf_shape_path, _ = require_unique_file(
            "composeShapeFactoryClass",
            shape_factory_candidates,
            f"RoundedCornerShape factory constructing new {corner_path.stem}(...) with 4-corner bitmask",
        )
        if sf_shape_path is not None:
            cross_checks.append(
                f"OK composeShapeFactoryClass ({symbols['composeShapeFactoryClass']}) constructs composeCornerClass ({symbols['composeCornerClass']})"
            )
    else:
        for missing_k in ("composeCornerMethod", "composeCornerDpField", "composeShapeFactoryClass"):
            errors.append(f"{missing_k}: skipped because composeCornerClass unresolved")

    border_node_path, _ = require_unique_file(
        "composeBorderNodeClass",
        buckets["composeBorderNodeClass"],
        '"BorderModifierNodeElement(width="',
    )
    if border_node_path is not None:
        border_mod_candidates = [
            p
            for p in buckets["composeBorderModCandidates"]
            if f"new {border_node_path.stem}(" in read_text(p)
        ]
        bm_path, _ = require_unique_file(
            "composeBorderModClass",
            border_mod_candidates,
            f"Modifier.border factory constructing new {border_node_path.stem}(...) + CornerRadius shrink",
        )
        if bm_path is not None:
            cross_checks.append(
                f"OK composeBorderModClass ({symbols['composeBorderModClass']}) constructs composeBorderNodeClass ({symbols['composeBorderNodeClass']})"
            )
    else:
        errors.append("composeBorderModClass: skipped because composeBorderNodeClass unresolved")

    if len(buckets["composeBorderStrokeClass"]) == 1:
        bs_java = buckets["composeBorderStrokeClass"][0].stem
        bs_factory_sig_re = re.compile(
            rf"public\s+static\s+(?:final\s+)?{re.escape(bs_java)}\s+[A-Za-z0-9_$]+\s*\(\s*"
            r"(?:float\s+\w+\s*,\s*long\s+\w+|long\s+\w+\s*,\s*float\s+\w+)\s*\)"
        )
        bs_factory_candidates = [
            p
            for p in buckets["composeBorderStrokeFactoryCandidates"]
            if f"return new {bs_java}(" in read_text(p) and bs_factory_sig_re.search(read_text(p))
        ]
        bsf_path, _ = require_unique_file(
            "composeBorderStrokeFactoryClass",
            bs_factory_candidates,
            f"BorderStroke(float/long) static factory returning new {bs_java}(...)",
        )
        if bsf_path is not None:
            cross_checks.append(
                f"OK composeBorderStrokeFactoryClass ({symbols['composeBorderStrokeFactoryClass']}) returns BorderStroke ({bs_java})"
            )
    else:
        errors.append(
            f'composeBorderStrokeFactoryClass: expected 1 BorderStroke class, got {len(buckets["composeBorderStrokeClass"])}'
        )

    if len(buckets["composeSpacedByClass"]) == 1:
        arr_path = buckets["composeSpacedByClass"][0]
        arr_sp, _, arr_err = _find_unique_inner_by_tostring(
            arr_path, "Arrangement#spacedAligned("
        )
        if arr_sp is not None:
            symbols["composeSpacedByClass"] = arr_sp["runtime"]
            resolved_paths["composeSpacedByClass"] = arr_path
            anchors["composeSpacedByClass"] = (
                f'Unique inner class toString "Arrangement#spacedAligned(" [depth={arr_sp["depth"]}] ({arr_path.name})'
            )
            cross_checks.append(
                f"OK composeSpacedByClass ({arr_sp['runtime']}) verified as unique Arrangement inner class in {arr_path.name}"
            )
        else:
            errors.append(f"composeSpacedByClass: {arr_err}")
    else:
        errors.append(
            f'composeSpacedByClass: expected 1 Arrangement file, got {len(buckets["composeSpacedByClass"])}'
        )

    require_unique_file(
        "composePaddingElementClass",
        buckets["composePaddingElementClass"],
        '"Padding must be non-negative" + Float.isNaN',
    )
    require_unique_file(
        "composePaddingValuesClass",
        buckets["composePaddingValuesClass"],
        '"PaddingValues(start=" + ", top=" + ", end=" + ", bottom="',
    )

    # ---- Group 5: Android Views & Epoxy ----
    epoxy_candidates = list(buckets["epoxySpacingDecoratorClass"])
    if not epoxy_candidates:
        unobf_epoxy = (
            root / "sources" / "com" / "airbnb" / "epoxy" / "EpoxyItemSpacingDecorator.java"
        )
        if unobf_epoxy.is_file():
            epoxy_candidates.append(unobf_epoxy)
        else:
            airbnb_dir = root / "sources" / "com" / "airbnb"
            if airbnb_dir.is_dir():
                for cand in airbnb_dir.rglob("*.java"):
                    txt = read_text(cand)
                    if "Rect " in txt and "View " in txt and "RecyclerView " in txt:
                        epoxy_candidates.append(cand)
    epoxy_4arg_re = re.compile(
        r"public\s+(?:final\s+)?void\s+[A-Za-z0-9_$]+\s*\(\s*Rect\s+\w+\s*,\s*View\s+\w+\s*,\s*RecyclerView\s+\w+\s*,"
    )
    # Mandatory signature filter: never accept a class without void(Rect, View, RecyclerView, ...).
    epoxy_candidates = [p for p in epoxy_candidates if epoxy_4arg_re.search(read_text(p))]
    for ep_pred in (
        lambda p: ".setEmpty()" in read_text(p),
        lambda p: ".left =" in read_text(p)
        and ".right =" in read_text(p)
        and ".top =" in read_text(p)
        and ".bottom =" in read_text(p),
        lambda p: "GridLayoutManager" in read_text(p)
        and "LinearLayoutManager" in read_text(p),
        lambda p: "canScrollHorizontally(" in read_text(p)
        and "canScrollVertically(" in read_text(p),
        lambda p: "/ 2" in read_text(p) or ">> 1" in read_text(p),
        lambda p: "getItemOffsets(" in read_text(p),
        lambda p: "RecyclerView.ItemDecoration" in read_text(p),
    ):
        epoxy_candidates = _narrow_if_ambiguous(epoxy_candidates, ep_pred)
    epoxy_path, _ = require_unique_file(
        "epoxySpacingDecoratorClass",
        epoxy_candidates,
        "EpoxyItemSpacingDecorator (void(Rect, View, RecyclerView, ...) + Rect insets + setEmpty/GridLayoutManager)",
    )
    if epoxy_path is not None:
        cross_checks.append(
            f"OK epoxySpacingDecoratorClass ({symbols['epoxySpacingDecoratorClass']}) declares void(Rect, View, RecyclerView, ...)"
        )
    outline_helper_path, _ = require_unique_file(
        "viewOutlineHelperClass",
        buckets["viewOutlineHelperClass"],
        '"|false|" + ViewOutlineProvider + setClipToOutline(true)',
    )
    outline_prov_candidates = list(buckets["viewOutlineProviderClass"])
    if outline_helper_path is not None:
        helper_txt = read_text(outline_helper_path)
        referenced = {
            m
            for m in re.findall(r"new\s+([A-Za-z0-9_$]+)\s*\(\s*\w+\s*,\s*\w+\s*\)", helper_txt)
        }
        if len(outline_prov_candidates) > 1 and referenced:
            outline_prov_candidates = [
                p for p in outline_prov_candidates if p.stem in referenced
            ]
    outline_prov_path, _ = require_unique_file(
        "viewOutlineProviderClass",
        outline_prov_candidates,
        "ViewOutlineProvider(int, boolean) with getMeasuredHeight() - getPaddingBottom() + setRoundRect(rect, i)",
    )
    if outline_prov_path is not None:
        if outline_helper_path is not None:
            helper_txt = read_text(outline_helper_path)
            if f"new {outline_prov_path.stem}(" in helper_txt:
                cross_checks.append(
                    f"OK viewOutlineHelperClass ({symbols['viewOutlineHelperClass']}) constructs viewOutlineProviderClass ({symbols['viewOutlineProviderClass']})"
                )
            else:
                errors.append(
                    f"cross-check[viewOutlineHelperClass->viewOutlineProviderClass]: "
                    f"{symbols['viewOutlineHelperClass']} ({outline_helper_path.name}) does not construct new {outline_prov_path.stem}(...)"
                )
        _, op_own = _get_outer_span_and_body(outline_prov_path)
        set_member(
            "viewOutlineRadiusField",
            [
                _resolve_runtime_field_name(op_own, f)
                for f in re.findall(
                    r"private\s+(?:/\*\s*synthetic\s*\*/\s+)?int\s+([A-Za-z0-9_$]+)\s*;",
                    op_own,
                )
            ],
            f"int radius field in {outline_prov_path.name}",
        )
        set_member(
            "viewOutlineTopOnlyField",
            [
                _resolve_runtime_field_name(op_own, f)
                for f in re.findall(
                    r"private\s+(?:/\*\s*synthetic\s*\*/\s+)?boolean\s+([A-Za-z0-9_$]+)\s*;",
                    op_own,
                )
            ],
            f"boolean clipBottom/topOnly field in {outline_prov_path.name}",
        )
        set_member(
            "viewOutlineBottomOnlyField",
            [
                _resolve_runtime_field_name(op_own, f)
                for f in re.findall(
                    r"private\s+Rect\s+([A-Za-z0-9_$]+)\s*=\s*new\s+Rect\s*\(\s*\)\s*;",
                    op_own,
                )
            ],
            f"Rect outline bounds field in {outline_prov_path.name}",
        )
    else:
        for missing_k in ("viewOutlineRadiusField", "viewOutlineTopOnlyField", "viewOutlineBottomOnlyField"):
            errors.append(f"{missing_k}: skipped because viewOutlineProviderClass unresolved")

    btn_attrs_candidates = _narrow_if_ambiguous(
        buckets["netflixButtonAttrsClass"],
        lambda p: "nb_strokeColor" in read_text(p),
    )
    btn_attrs_path, _ = require_unique_file(
        "netflixButtonAttrsClass",
        btn_attrs_candidates,
        '"NetflixButtonAttributes(strokeColor="',
    )
    btn_view_path, _ = require_unique_file(
        "netflixButtonViewClass",
        buckets["netflixButtonViewClass"],
        "setAttributes$lib_widgetry(...) + setOutlineProvider + setBackground",
    )
    if btn_view_path is not None:
        bv_txt = read_text(btn_view_path)
        if btn_attrs_path is not None:
            if re.search(rf"\b{re.escape(btn_attrs_path.stem)}\b", bv_txt):
                cross_checks.append(
                    f"OK netflixButtonViewClass ({symbols['netflixButtonViewClass']}) references netflixButtonAttrsClass ({symbols['netflixButtonAttrsClass']})"
                )
            else:
                errors.append(
                    f"cross-check[netflixButtonViewClass->netflixButtonAttrsClass]: "
                    f"{symbols['netflixButtonViewClass']} ({btn_view_path.name}) does not reference {btn_attrs_path.stem}"
                )
        outline_refs = list(
            dict.fromkeys(
                re.findall(r"setOutlineProvider\s*\(\s*new\s+([A-Za-z0-9_$]+)\s*\(\s*this\s*\)", bv_txt)
            )
        )
        outline_paths = [
            java_name_to_path[c]
            for c in outline_refs
            if c in java_name_to_path
            and "extends ViewOutlineProvider" in read_text(java_name_to_path[c])
        ]
        btn_outline_path, _ = require_unique_file(
            "netflixButtonOutlineClass",
            outline_paths,
            f"ViewOutlineProvider constructed in {btn_view_path.name}.setOutlineProvider(new ...(this))",
        )
        if btn_outline_path is not None:
            cross_checks.append(
                f"OK netflixButtonOutlineClass ({symbols['netflixButtonOutlineClass']}) extends ViewOutlineProvider & constructed by {symbols['netflixButtonViewClass']}"
            )

        drawable_refs = list(
            dict.fromkeys(
                re.findall(r"setBackground\s*\(\s*new\s+([A-Za-z0-9_$]+)\s*\(", bv_txt)
            )
        )
        drawable_paths = [
            java_name_to_path[c]
            for c in drawable_refs
            if c in java_name_to_path
            and "extends RippleDrawable" in read_text(java_name_to_path[c])
            and (
                btn_attrs_path is None
                or btn_attrs_path.stem in read_text(java_name_to_path[c])
            )
        ]
        btn_drawable_path, _ = require_unique_file(
            "netflixButtonDrawableClass",
            drawable_paths,
            f"RippleDrawable constructed in {btn_view_path.name}.setBackground(new ...(...))",
        )
        if btn_drawable_path is not None:
            cross_checks.append(
                f"OK netflixButtonDrawableClass ({symbols['netflixButtonDrawableClass']}) extends RippleDrawable & constructed by {symbols['netflixButtonViewClass']}"
            )
    else:
        errors.append("netflixButtonOutlineClass: skipped because netflixButtonViewClass unresolved")
        errors.append("netflixButtonDrawableClass: skipped because netflixButtonViewClass unresolved")

    require_unique_file(
        "netflixCardOutlineClass",
        buckets["netflixCardOutlineClass"],
        "ViewOutlineProvider with outline.setRoundRect(0, 0, measuredWidth, measuredHeight + i, i)",
    )
    require_unique_file(
        "netflixImageBorderClass",
        buckets["netflixImageBorderClass"],
        'Drawable with "radius should be non negative" + addRoundRect',
    )
    require_unique_file(
        "netflixTextViewClass",
        buckets["netflixTextViewClass"],
        "AppCompatTextView with R.attr.netflixTextViewStyle + setTextOrGone",
    )

    # ---- Group 6: Player / Letterboxing ----
    player_act_path = (
        root / "sources" / "com" / "netflix" / "mediaclient" / "ui" / "player" / "PlayerActivity.java"
    )
    if player_act_path.is_file():
        pa_txt = read_text(player_act_path)
        if re.search(r"\bclass\s+PlayerActivity\b", pa_txt):
            symbols["playerActivityClass"] = PLAYER_ACTIVITY_FQN
            anchors["playerActivityClass"] = "sources/com/netflix/mediaclient/ui/player/PlayerActivity.java"
            resolved_paths["playerActivityClass"] = player_act_path
        else:
            errors.append(f"playerActivityClass: {player_act_path} does not declare class PlayerActivity")
    else:
        errors.append(f"playerActivityClass: {player_act_path} not found")

    overlay_host_path, _ = require_unique_file(
        "playerOverlayHostClass",
        buckets["playerOverlayHostClass"],
        'extends PlayerActivity + LogCompanion("NonMemberPlayerActivity")',
    )
    if overlay_host_path is not None:
        cross_checks.append(
            f"OK playerOverlayHostClass ({symbols['playerOverlayHostClass']}) extends PlayerActivity"
        )

    aux_paths: list[Path] = []
    for ref_path in buckets["playerAuxHostRef"]:
        ref_txt = read_text(ref_path)
        for cls_name in re.findall(r"\b([A-Za-z0-9_$]+)\.class\.getName\(\)", ref_txt):
            target = java_name_to_path.get(cls_name)
            if target is not None and target not in aux_paths:
                aux_paths.append(target)
    require_unique_file(
        "playerAuxHostClass",
        aux_paths,
        'Activity class referenced alongside "LightBoxActivity.EXTRA_ITEM"',
    )

    require_unique_file(
        "playerVideoSurfaceClass",
        buckets["playerVideoSurfaceClass"],
        '"PlaylistVideoView" + "onStarted not in correct state to load video" / implements PlayerControls',
    )
    require_unique_file(
        "playerVideoCanvasClass",
        buckets["playerVideoCanvasClass"],
        '"SimpleVideoView" + "%s detachPlaybackSession %s" + setSubtitleTrackById',
    )

    # ---- Group 7: UI Declutter ----
    require_unique_file(
        "billboardBgControllerClass",
        buckets["billboardBgControllerClass"],
        '"ComposeLolomoBackgroundControllerImpl" + "billboard dominantBackgroundColor was invalid"',
    )
    billboard_ui_bg_path, _ = require_unique_file(
        "billboardUiBgClass",
        buckets["billboardUiBgClass"],
        '"LolomoUiBackground" + "server dominantBackgroundColor was invalid"',
    )

    depp_elem_candidates: list[Path] = []
    bb_ui_txt = read_text(billboard_ui_bg_path) if billboard_ui_bg_path is not None else None
    for cand in buckets["deppElementBaseCandidates"]:
        cand_txt = read_text(cand)
        if not re.search(
            r"public\s+abstract\s+[A-Za-z0-9_$]+\.[A-Za-z0-9_$]+\s+[A-Za-z0-9_$]+\s*\(\s*\)\s*;",
            cand_txt,
        ):
            continue
        if not re.search(
            r"public\s+abstract\s+String\s+[A-Za-z0-9_$]+\s*\(\s*\)\s*;",
            cand_txt,
        ):
            continue
        if bb_ui_txt is not None and not re.search(rf"\b{re.escape(cand.stem)}\b", bb_ui_txt):
            continue
        depp_elem_candidates.append(cand)
    depp_elem_path, _ = require_unique_file(
        "deppElementBaseClass",
        depp_elem_candidates,
        "abstract DEPP element base with identityHashCode + abstract String & data accessor",
    )

    if depp_elem_path is not None:
        depp_elem_txt = read_text(depp_elem_path)
        depp_elem_java = depp_elem_path.stem
        data_methods = re.findall(
            r"public\s+abstract\s+[A-Za-z0-9_$]+\.[A-Za-z0-9_$]+\s+([A-Za-z0-9_$]+)\s*\(\s*\)\s*;",
            depp_elem_txt,
        )
        if bb_ui_txt is not None and len(data_methods) > 1:
            data_methods = [m for m in data_methods if f".{m}()" in bb_ui_txt]
        set_member(
            "deppElementDataMethod",
            data_methods,
            f"abstract GraphQL data accessor in {depp_elem_path.name}",
        )

        depp_container_candidates = [
            p
            for p in buckets["deppContainerCandidates"]
            if re.search(rf"\b{re.escape(depp_elem_java)}\b", read_text(p))
            and re.search(
                r"^\s*(?:public\s+)?List(?:<[^>]*>)?\s+[A-Za-z0-9_$]+\s*\(\s*\)\s*;",
                read_text(p),
                re.MULTILINE,
            )
        ]
        depp_container_candidates = _narrow_if_ambiguous(
            depp_container_candidates, lambda p: "default " in read_text(p)
        )
        depp_container_candidates = _narrow_if_ambiguous(
            depp_container_candidates, lambda p: "return null;" in read_text(p)
        )
        depp_container_candidates = _narrow_if_ambiguous(
            depp_container_candidates, lambda p: "Orientation" in read_text(p)
        )
        depp_container_path, _ = require_unique_file(
            "deppContainerInterface",
            depp_container_candidates,
            f"DEPP container interface with List() referencing {depp_elem_java}",
        )
        if depp_container_path is not None:
            dc_children_m = set_member(
                "deppContainerChildrenMethod",
                re.findall(
                    r"^\s*(?:public\s+)?List(?:<[^>]*>)?\s+([A-Za-z0-9_$]+)\s*\(\s*\)\s*;",
                    read_text(depp_container_path),
                    re.MULTILINE,
                ),
                f"List children() method in {depp_container_path.name}",
            )
            if dc_children_m:
                cross_checks.append(
                    f"OK deppContainerInterface ({symbols['deppContainerInterface']}.{dc_children_m}) references deppElementBaseClass ({symbols['deppElementBaseClass']})"
                )
        else:
            errors.append("deppContainerChildrenMethod: skipped because deppContainerInterface unresolved")

        skip_pat = re.compile(
            rf"public\s+final\s+boolean\s+([A-Za-z0-9_$]+)\s*\(\s*{re.escape(depp_elem_java)}\s+(\w+)\s*\)\s*\{{\s*"
            r"return\s+this\.[A-Za-z0-9_$]+\.contains\(\s*\2\.([A-Za-z0-9_$]+)\(\s*\)\s*\)\s*;\s*\}",
            re.DOTALL,
        )
        depp_filter_candidates = [
            p for p in buckets["deppFilterRegistryCandidates"] if skip_pat.search(read_text(p))
        ]
        depp_filter_path, _ = require_unique_file(
            "deppFilterRegistryClass",
            depp_filter_candidates,
            f"DEPP renderer/filter registry with Set.contains({depp_elem_java}.<type>())",
        )
        if depp_filter_path is not None:
            skip_matches = skip_pat.findall(read_text(depp_filter_path))
            df_skip_m = set_member(
                "deppFilterSkipMethod",
                [m[0] for m in skip_matches],
                f"boolean skip({depp_elem_java}) returning Set.contains(elem.<type>()) in {depp_filter_path.name}",
            )
            abstract_str_methods = set(
                re.findall(
                    r"public\s+abstract\s+String\s+([A-Za-z0-9_$]+)\s*\(\s*\)\s*;",
                    depp_elem_txt,
                )
            )
            type_methods = [m[2] for m in skip_matches if m[2] in abstract_str_methods]
            de_type_m = set_member(
                "deppElementTypeMethod",
                type_methods,
                f"abstract String type() called by {depp_filter_path.name} on {depp_elem_path.name}",
            )
            if df_skip_m and de_type_m:
                cross_checks.append(
                    f"OK deppFilterRegistryClass ({symbols['deppFilterRegistryClass']}.{df_skip_m}) "
                    f"calls deppElementBaseClass ({symbols['deppElementBaseClass']}.{de_type_m})"
                )
        else:
            errors.append("deppFilterSkipMethod: skipped because deppFilterRegistryClass unresolved")
            errors.append("deppElementTypeMethod: skipped because deppFilterRegistryClass unresolved")
    else:
        for missing_k in (
            "deppElementDataMethod",
            "deppElementTypeMethod",
            "deppContainerInterface",
            "deppContainerChildrenMethod",
            "deppFilterRegistryClass",
            "deppFilterSkipMethod",
        ):
            errors.append(f"{missing_k}: skipped because deppElementBaseClass unresolved")

    pinot_sec_path, _ = require_unique_file(
        "pinotSectionDataClass",
        buckets["pinotSectionDataClass"],
        '"PinotSectionData(__typename=" + ", loggingData=" + "LoggingData(__typename="',
    )
    pinot_logging_inner_body: str | None = None
    if pinot_sec_path is not None:
        pinot_txt = read_text(pinot_sec_path)
        _, pinot_spans = _get_file_spans(pinot_sec_path)
        _, pinot_outer_body = _get_outer_span_and_body(pinot_sec_path)
        logging_inner_hits: list[tuple[dict[str, Any], str]] = []
        for sp in pinot_spans:
            if sp["depth"] < 1:
                continue
            ibody = _class_own_body(pinot_txt, sp, pinot_spans)
            if '"LoggingData(__typename="' in ibody and '", feature="' in ibody:
                logging_inner_hits.append((sp, ibody))
        logging_inner_name: str | None = None
        if len(logging_inner_hits) == 1:
            logging_inner_name = logging_inner_hits[0][0]["simple"]
            pinot_logging_inner_body = logging_inner_hits[0][1]

        logging_field_matches = re.findall(
            r'", loggingData="\);\s*\w+\.append\(this\.([A-Za-z0-9_$]+)\)\s*;',
            pinot_outer_body,
        )
        if logging_inner_name is not None:
            typed_logging_fields = set(
                re.findall(
                    rf"public\s+final\s+{re.escape(logging_inner_name)}\s+([A-Za-z0-9_$]+)\s*;",
                    pinot_outer_body,
                )
            )
            if logging_field_matches:
                logging_field_matches = [
                    f for f in logging_field_matches if f in typed_logging_fields
                ]
            else:
                logging_field_matches = list(typed_logging_fields)
        logging_field_matches = [
            _resolve_runtime_field_name(pinot_outer_body, f) for f in logging_field_matches
        ]
        pinot_log_fld = set_member(
            "pinotSectionLoggingField",
            logging_field_matches,
            f'loggingData field in {pinot_sec_path.name} ("PinotSectionData")',
        )

        if pinot_logging_inner_body is not None:
            ts_slice = (
                _extract_method_body(
                    pinot_logging_inner_body,
                    r"public\s+(?:final\s+)?String\s+toString\s*\(\s*\)\s*\{",
                )
                or pinot_logging_inner_body
            )
            feature_fields = re.findall(
                r'", feature="[^;]*?\bthis\.([A-Za-z0-9_$]+)\b',
                ts_slice,
            )
            declared_str_fields = set(
                re.findall(
                    r"public\s+final\s+String\s+([A-Za-z0-9_$]+)\s*;",
                    pinot_logging_inner_body,
                )
            )
            feature_fields = [
                _resolve_runtime_field_name(pinot_logging_inner_body, f)
                for f in feature_fields
                if f in declared_str_fields
            ]
            pinot_feat_fld = set_member(
                "pinotLoggingFeatureField",
                feature_fields,
                f'String feature field in {pinot_sec_path.name}.{logging_inner_name} ("LoggingData")',
            )
            if pinot_log_fld and pinot_feat_fld:
                cross_checks.append(
                    f"OK pinotSectionDataClass ({symbols['pinotSectionDataClass']}.{pinot_log_fld} -> {logging_inner_name}.{pinot_feat_fld})"
                )
        else:
            errors.append(
                f'pinotLoggingFeatureField: expected 1 LoggingData inner class in {pinot_sec_path.name}, got {len(logging_inner_hits)}'
            )
    else:
        errors.append("pinotSectionLoggingField: skipped because pinotSectionDataClass unresolved")
        errors.append("pinotLoggingFeatureField: skipped because pinotSectionDataClass unresolved")

    bottom_tab_path = (
        root
        / "sources"
        / "com"
        / "netflix"
        / "android"
        / "widgetry"
        / "widget"
        / "tabs"
        / "BottomTab.java"
    )
    bt_iface_txt = read_text(bottom_tab_path) if bottom_tab_path.is_file() else ""
    if bottom_tab_path.is_file():
        set_member(
            "bottomTabVisibleMethod",
            re.findall(
                r"^\s*boolean\s+([A-Za-z0-9_$]+)\s*\(\s*\)\s*;",
                bt_iface_txt,
                re.MULTILINE,
            ),
            "sole abstract zero-arg boolean() visibility method on BottomTab.java",
        )
    else:
        errors.append(f"bottomTabVisibleMethod: {bottom_tab_path} not found")

    # Classify BottomTab implementations (4-layer R8-resilient matcher with Home/MyNetflix/Search exclusion)
    bt_impl_class_re = re.compile(
        r"\bclass\s+[A-Za-z0-9_$]+[^{]*\bimplements\b[^{]*\b(?:com\.netflix\.android\.widgetry\.widget\.tabs\.)?BottomTab\b"
    )
    bt_impls = [
        p
        for p in buckets["bottomTabImplementations"]
        if bt_impl_class_re.search(read_text(p))
    ]
    res_id_to_str: dict[str, tuple[str, str]] = {
        rid.lower(): (name, strings_map.get(name, ""))
        for (rtype, name), rid in public_map.items()
        if rtype == "string"
    }
    res_id_to_id_name: dict[str, str] = {
        rid.lower(): name
        for (rtype, name), rid in public_map.items()
        if rtype == "id"
    }

    # Layer 2 helper: map any obfuscated BottomTab.Name subclass to its tab kind via string clues
    name_sub_kind: dict[str, str] = {}
    name_sub_patterns: dict[str, tuple[str, ...]] = {
        "home": ('"Home"', '"home"', "browseTitles", "HomeCommand"),
        "my_netflix": ('"MyNetflix"', '"My Netflix"', "myNetflix"),
        "search": ('"Search"', '"search"'),
        "games": ('"Games"', '"games"', "gamesTab"),
        "clips": ('"VerticalVideoFeed"', '"verticalVideoFeed"', '"Clips"', '"clips"', '"FastLaughs"'),
        "up_next": ('"UpNext"', '"upNext"', '"NewAndHot"', '"newAndHot"', '"ComingSoon"'),
    }
    if bt_iface_txt:
        # Check inner classes inside BottomTab.java (e.g. Name$a / Name$b with toString/name literal)
        inner_decls = list(
            re.finditer(
                r"public\s+(?:static\s+)?(?:final\s+)?class\s+([A-Za-z0-9_$]+)\b[^{]*\{",
                bt_iface_txt,
            )
        )
        for decl in inner_decls:
            cname = decl.group(1)
            if cname in ("BottomTab", "Name", "Companion"):
                continue
            bal = _extract_balanced_delims(bt_iface_txt, decl.end() - 1, "{", "}")
            body = bal[0] if bal else ""
            for kind, needles in name_sub_patterns.items():
                if any(n in body for n in needles):
                    name_sub_kind[f"Name.{cname}"] = kind
                    if len(cname) >= 3:
                        name_sub_kind[cname] = kind
                    break
    for sub_path in buckets["bottomTabNameSubclasses"]:
        stxt = read_text(sub_path)
        for kind, needles in name_sub_patterns.items():
            if any(n in stxt for n in needles):
                name_sub_kind[sub_path.stem] = kind
                break

    def _bt_non_import_text(path: Path) -> str:
        return "\n".join(
            line for line in read_text(path).splitlines() if not line.lstrip().startswith("import ")
        )

    def _bt_referenced_resources(txt: str) -> tuple[set[str], set[str]]:
        """Return (lowercase_res_names, lowercase_string_values) referenced by a BottomTab impl."""
        res_names: set[str] = set()
        str_vals: set[str] = set()
        for rname in re.findall(r"\bR\.(?:string|id)\.([A-Za-z0-9_$]+)\b", txt):
            res_names.add(rname.lower())
            if rname in strings_map:
                str_vals.add(strings_map[rname].lower())
        hex_ids: set[str] = set()
        for m_res in re.findall(r"res_(0x7f[0-9a-fA-F]{6})\b", txt):
            hex_ids.add(m_res.lower())
        for m_hex in re.findall(r"\b(0x7f[0-9a-fA-F]{6})\b", txt):
            hex_ids.add(m_hex.lower())
        for m_dec in re.findall(r"\b(213\d{7})\b", txt):
            hex_ids.add(f"0x{int(m_dec):08x}")
        for hid in hex_ids:
            if hid in res_id_to_str:
                rname, sval = res_id_to_str[hid]
                res_names.add(rname.lower())
                if sval:
                    str_vals.add(sval.lower())
            if hid in res_id_to_id_name:
                res_names.add(res_id_to_id_name[hid].lower())
        return res_names, str_vals

    def _bt_is_protected_system_tab(path: Path) -> str | None:
        """Identify protected system tabs (Home, MyNetflix, Search) so they are never hidden."""
        txt = read_text(path)
        body = _bt_non_import_text(path)
        if re.search(r"\bBottomTab\.Name\.Home\b", txt):
            return "home"
        if re.search(r"\bBottomTab\.Name\.MyNetflix\b", txt):
            return "my_netflix"
        if re.search(r"\bBottomTab\.Name\.Search\b", txt):
            return "search"
        for protected_kind in ("home", "my_netflix", "search"):
            tokens = [tok for tok, k in name_sub_kind.items() if k == protected_kind]
            if any(re.search(rf"\b{re.escape(tok)}\b", txt) for tok in tokens):
                return protected_kind
        if any(
            clue in body
            for clue in (
                "AppView.browseTitles",
                "CommandValue.HomeCommand",
                "AppView.home",
            )
        ):
            return "home"
        if any(
            clue in body
            for clue in (
                "AppView.myNetflix",
                "CommandValue.MyNetflixCommand",
            )
        ):
            return "my_netflix"
        if any(
            clue in body
            for clue in (
                "AppView.search",
                "CommandValue.SearchCommand",
            )
        ):
            return "search"
        rnames, svals = _bt_referenced_resources(txt)
        if "home" in svals or any(
            h in rn for rn in rnames for h in ("tab_home", "home_tab", "tab_text_home", "bottom_tab_home")
        ):
            return "home"
        if "my netflix" in svals or any(
            h in rn for rn in rnames for h in ("tab_my_netflix", "my_netflix_tab", "tab_profile")
        ):
            return "my_netflix"
        if "search" in svals or any(
            h in rn for rn in rnames for h in ("tab_search", "search_tab", "tab_text_search")
        ):
            return "search"
        return None

    protected_bt_paths: dict[Path, str] = {}
    for p in bt_impls:
        prot = _bt_is_protected_system_tab(p)
        if prot is not None:
            protected_bt_paths[p] = prot

    # Filter out protected system tabs (Home, MyNetflix, Search) from hideable tab candidates
    hideable_bt_impls = [p for p in bt_impls if p not in protected_bt_paths]

    bt_specs: list[tuple[str, str, str, tuple[str, ...], set[str], tuple[str, ...]]] = [
        (
            "bottomTabGamesClass",
            "games",
            r"\bBottomTab\.Name\.Games\b",
            (
                "AppView.gamesTab",
                "CommandValue.GamesTabCommand",
                "gamesTab",
                "GamesTab",
                "GameTab",
                "R.id.games",
                "games_tab",
                "tab_games",
                "tab_text_games",
            ),
            {"games"},
            ("tab_games", "games_tab", "bottom_tab_games", "tab_text_games"),
        ),
        (
            "bottomTabClipsClass",
            "clips",
            r"\bBottomTab\.Name\.VerticalVideoFeed\b",
            (
                "VerticalVideoFeed",
                "verticalVideoFeed",
                "vertical_video_feed",
                "FastLaughs",
                "fastLaughs",
                "fast_laughs",
                "AppView.clips",
                "AppView.fastLaughs",
                "AppView.verticalVideoFeed",
                "CommandValue.FastLaughsCommand",
                "CommandValue.ClipsCommand",
                "clipsTab",
                "clips_tab",
                "tab_clips",
                "tab_text_clips",
                "feed_tab",
            ),
            {"clips", "fast laughs", "my clips", "shorts", "feed"},
            ("clips", "fast_laughs", "vertical_video_feed"),
        ),
        (
            "bottomTabUpNextClass",
            "up_next",
            r"\bBottomTab\.Name\.UpNext\b",
            (
                "UpNext",
                "upNext",
                "up_next",
                "NewAndHot",
                "newAndHot",
                "new_and_hot",
                "ComingSoon",
                "comingSoon",
                "coming_soon",
                "AppView.newsFeed",
                "CommandValue.NewsFeedCommand",
                "newsFeed",
                "news_feed",
                '"New & Hot"',
                '"new&Hot"',
                "up_next_tab",
                "tab_up_next",
                "tab_text_new_and_hot",
            ),
            {"new & hot", "new &amp; hot", "coming soon", "up next"},
            ("up_next", "new_and_hot", "coming_soon", "news_feed"),
        ),
    ]

    bt_resolved_paths: dict[str, list[Path]] = {}
    bt_claimed: set[Path] = set()

    # Pass 1: Layer 1 (exact BottomTab.Name.<Tab>) + Layer 2 (BottomTab.Name subclass mapping)
    for sym_key, kind, exact_pat, _, _, _ in bt_specs:
        cands = [p for p in hideable_bt_impls if re.search(exact_pat, read_text(p))]
        if not cands:
            name_tokens = [tok for tok, k in name_sub_kind.items() if k == kind]
            if name_tokens:
                cands = [
                    p
                    for p in hideable_bt_impls
                    if any(
                        re.search(rf"\b{re.escape(tok)}\b", read_text(p))
                        for tok in name_tokens
                    )
                ]
        if len(cands) == 1:
            bt_resolved_paths[sym_key] = cands
            bt_claimed.add(cands[0])

    # Pass 2: Layer 3 (unambiguous CL AppView / CommandValue / identifier clues)
    #         + Layer 4 (strings.xml / public.xml tab label & resource IDs)
    for sym_key, kind, _, code_clues, label_vals, res_name_hints in bt_specs:
        if sym_key in bt_resolved_paths:
            continue
        pool = [p for p in hideable_bt_impls if p not in bt_claimed]
        cands = [
            p
            for p in pool
            if any(clue in _bt_non_import_text(p) for clue in code_clues)
        ]
        if not cands:
            res_cands: list[Path] = []
            for p in pool:
                rnames, svals = _bt_referenced_resources(read_text(p))
                if (svals & label_vals) or any(
                    hint in rn for rn in rnames for hint in res_name_hints
                ):
                    res_cands.append(p)
            cands = res_cands
        bt_resolved_paths[sym_key] = cands
        if len(cands) == 1:
            bt_claimed.add(cands[0])

    def _bt_diag_summary() -> str:
        parts: list[str] = []
        for p in sorted(bt_impls, key=lambda x: x.name):
            txt = read_text(p)
            rt_name = _extract_runtime_class_name(txt, p.stem)
            app_views = sorted(set(re.findall(r"AppView\.[A-Za-z0-9_$]+", txt)))[:3]
            cmds = sorted(set(re.findall(r"CommandValue\.[A-Za-z0-9_$]+", txt)))[:3]
            rnames, svals = _bt_referenced_resources(txt)
            prot = protected_bt_paths.get(p)
            tag = f"PROTECTED:{prot}" if prot else "hideable"
            parts.append(
                f"{rt_name}[{tag},av={app_views},cmd={cmds},lbl={sorted(svals)[:4]},res={sorted(rnames)[:4]}]"
            )
        return "; ".join(parts)

    bt_diag = _bt_diag_summary()

    games_bt_cands = bt_resolved_paths.get("bottomTabGamesClass", [])
    clips_bt_cands = bt_resolved_paths.get("bottomTabClipsClass", [])
    up_next_bt_cands = bt_resolved_paths.get("bottomTabUpNextClass", [])
    unaccounted_bt = [
        p for p in hideable_bt_impls if p not in bt_claimed
    ]
    if (
        len(games_bt_cands) == 0
        and len(clips_bt_cands) == 1
        and len(up_next_bt_cands) == 1
        and len(unaccounted_bt) == 0
    ):
        # Netflix 9.94.0+ removed the dedicated Games bottom tab (all BottomTab impls are
        # accounted for by Home, MyNetflix, Search, Clips, and UpNext). Omit cleanly so
        # HomeTab is never mis-mapped as GamesTab.
        anchors["bottomTabGamesClass"] = (
            f"not present in this Netflix build (all {len(bt_impls)} BottomTab impls accounted for; "
            f"excluded {len(protected_bt_paths)} protected tabs)"
        )
    else:
        require_unique_file(
            "bottomTabGamesClass",
            games_bt_cands,
            f"implements BottomTab (Games tab; excluded {len(protected_bt_paths)} protected tabs; all={bt_diag})",
        )
    require_unique_file(
        "bottomTabClipsClass",
        clips_bt_cands,
        "implements BottomTab (Clips/VerticalVideoFeed tab: BottomTab.Name.VerticalVideoFeed / AppView / strings.xml)",
    )
    require_unique_file(
        "bottomTabUpNextClass",
        up_next_bt_cands,
        "implements BottomTab (UpNext / New & Hot tab: BottomTab.Name.UpNext / AppView.newsFeed / strings.xml)",
    )

    content_bar_candidates = _narrow_if_ambiguous(
        buckets["contentBarBuilderClass"],
        lambda p: "DefaultGenreItem" in read_text(p),
    )
    content_bar_path, _ = require_unique_file(
        "contentBarBuilderClass",
        content_bar_candidates,
        '"contentMenu" + "games" + "new&Hot" (+ DefaultGenreItem)',
    )
    if content_bar_path is not None:
        cb_txt = read_text(content_bar_path)
        cb_methods: list[str] = []
        for method_pat in (
            r"^\s*public\s+static\s+(?:final\s+)?[A-Za-z0-9_$.<>]+\s+([A-Za-z0-9_$]+)\s*\([^)]*\)\s*\{",
            r"^\s*public\s+(?:final\s+)?[A-Za-z0-9_$.<>]+\s+([A-Za-z0-9_$]+)\s*\([^)]*\)\s*\{",
        ):
            cb_decls = list(re.finditer(method_pat, cb_txt, re.MULTILINE))
            for decl in cb_decls:
                bal = _extract_balanced_delims(cb_txt, decl.end() - 1, "{", "}")
                body = bal[0] if bal else cb_txt[decl.start() :]
                if (
                    '"contentMenu"' in body
                    and '"games"' in body
                    and '"new&Hot"' in body
                ):
                    cb_methods.append(decl.group(1))
            if cb_methods:
                break
        set_member(
            "contentBarBuilderMethod",
            cb_methods,
            f'chip builder method emitting "contentMenu"/"games"/"new&Hot" in {content_bar_path.name}',
        )
    else:
        errors.append("contentBarBuilderMethod: skipped because contentBarBuilderClass unresolved")

    user_marks_path = (
        root
        / "sources"
        / "com"
        / "netflix"
        / "mediaclient"
        / "ui"
        / "moments"
        / "impl"
        / "UserMarksEpoxyController.java"
    )
    moments_path: Path | None = None
    moments_enabled_method: str | None = None
    if user_marks_path.is_file():
        um_txt = read_text(user_marks_path)
        mf_refs = list(
            dict.fromkeys(
                re.findall(r"\bprivate\s+final\s+([A-Za-z0-9_$]+)\s+momentsFeatures\s*;", um_txt)
            )
        )
        mf_paths = [java_name_to_path[c] for c in mf_refs if c in java_name_to_path]
        moments_path, _ = require_unique_file(
            "momentsFeaturesClass",
            mf_paths,
            "UserMarksEpoxyController.momentsFeatures field type",
        )
        if moments_path is not None:
            mf_txt = read_text(moments_path)
            mf_methods = re.findall(
                r"public\s+(?:final\s+)?boolean\s+([A-Za-z0-9_$]+)\s*\(\s*\)",
                mf_txt,
            )
            if len(mf_methods) > 1:
                mf_methods = [m for m in mf_methods if f"this.momentsFeatures.{m}()" in um_txt]
            moments_enabled_method = set_member(
                "momentsFeaturesEnabledMethod",
                mf_methods,
                f"sole public boolean() method in {moments_path.name} (MomentsFeatures)",
            )
        else:
            errors.append(
                "momentsFeaturesEnabledMethod: skipped because momentsFeaturesClass unresolved"
            )
    else:
        errors.append(f"momentsFeaturesClass: {user_marks_path} not found")
        errors.append("momentsFeaturesEnabledMethod: skipped because momentsFeaturesClass unresolved")

    pff_path, _ = require_unique_file(
        "playerFeatureFlagsClass",
        buckets["playerFeatureFlagsClass"],
        '"PlayerFeatureFlags(brightnessControlsSupported=" + ", momentsEnabled=" + ", isMomentsForAdsPlanEnabled="',
    )
    if pff_path is not None:
        pff_java = pff_path.stem
        pff_txt = read_text(pff_path)
        new_pff_needle = f"new {pff_java}(".encode("utf-8")
        pff_builder_candidates: list[Path] = []
        with os.scandir(p000o_dir) as it:
            for entry in it:
                if not entry.name.endswith(".java") or not entry.is_file():
                    continue
                cand = Path(entry.path)
                if cand == pff_path:
                    continue
                with open(entry.path, "rb") as fh:
                    raw = fh.read()
                if new_pff_needle in raw:
                    pff_builder_candidates.append(cand)
        pff_builder_candidates = _narrow_if_ambiguous(
            pff_builder_candidates,
            lambda p: bool(
                re.search(
                    rf"public\s+(?:final\s+)?{re.escape(pff_java)}\s+[A-Za-z0-9_$]+\s*\(\s*\)",
                    read_text(p),
                )
            ),
        )
        if moments_path is not None:
            pff_builder_candidates = _narrow_if_ambiguous(
                pff_builder_candidates,
                lambda p: moments_path.stem in read_text(p),
            )
        pff_builder_candidates = _narrow_if_ambiguous(
            pff_builder_candidates,
            lambda p: "FeatureExperience.AD_SUPPORTED" in read_text(p),
        )
        pff_builder_path, _ = require_unique_file(
            "playerFeatureFlagsBuilderClass",
            pff_builder_candidates,
            f"sole builder class instantiating new {pff_java}(...)",
        )
        pff_builder_method: str | None = None
        if pff_builder_path is not None:
            pff_builder_txt = read_text(pff_builder_path)
            pff_builder_method = set_member(
                "playerFeatureFlagsBuilderMethod",
                re.findall(
                    rf"public\s+(?:final\s+)?{re.escape(pff_java)}\s+([A-Za-z0-9_$]+)\s*\(\s*\)",
                    pff_builder_txt,
                ),
                f"public {pff_java}() builder method in {pff_builder_path.name}",
            )
        else:
            errors.append(
                "playerFeatureFlagsBuilderMethod: skipped because playerFeatureFlagsBuilderClass unresolved"
            )

        # Resolve PlayerFeatureFlags momentsEnabled & isMomentsForAdsPlanEnabled fields via BOTH
        # (a) builder->constructor argument flow and (b) toString() label-to-field parser.
        ctor_moments: list[str] = []
        ctor_ads_moments: list[str] = []
        if pff_builder_path is not None and pff_builder_method is not None:
            pff_builder_txt = read_text(pff_builder_path)
            bm_full = _extract_method_body(
                pff_builder_txt,
                rf"public\s+(?:final\s+)?{re.escape(pff_java)}\s+{re.escape(pff_builder_method)}\s*\(\s*\)\s*\{{",
            )
            new_args_raw: str | None = None
            bm_body: str = ""
            if bm_full is not None:
                m_new = re.search(rf"\bnew\s+{re.escape(pff_java)}\s*\(", bm_full)
                if m_new:
                    bal = _extract_balanced_delims(bm_full, m_new.end() - 1, "(", ")")
                    if bal is not None:
                        bm_body = bm_full[: m_new.start()]
                        new_args_raw = bal[0]

            if new_args_raw is not None:
                new_args = _split_top_level_args(new_args_raw)
                # Find the constructor matching len(new_args), falling back to the constructor with most field assigns.
                best_ctor: tuple[list[str], str] | None = None
                for cm in re.finditer(
                    rf"public\s+{re.escape(pff_java)}\s*\(([^)]*)\)\s*\{{",
                    pff_txt,
                ):
                    c_bal = _extract_balanced_delims(pff_txt, cm.end() - 1, "{", "}")
                    if c_bal is None:
                        continue
                    c_params = [
                        p.strip().split()[-1]
                        for p in _split_top_level_args(cm.group(1))
                        if p.strip()
                    ]
                    if len(c_params) == len(new_args):
                        best_ctor = (c_params, c_bal[0])
                        break
                    if best_ctor is None or len(c_params) > len(best_ctor[0]):
                        best_ctor = (c_params, c_bal[0])

                if best_ctor is not None:
                    ctor_params, ctor_body = best_ctor
                    param_to_field = {
                        param: _resolve_runtime_field_name(pff_txt, field)
                        for field, param in re.findall(
                            r"this\.([A-Za-z0-9_$]+)\s*=\s*([A-Za-z0-9_$]+)\s*;",
                            ctor_body,
                        )
                    }

                    # Trace momentsFeatures receivers (typed fields on builder + local vars in bm_body)
                    recv_alts: list[str] = []
                    if moments_path is not None:
                        mf_stem = moments_path.stem
                        mf_fields = re.findall(
                            rf"\b(?:private|public|protected)\s+(?:final\s+)?{re.escape(mf_stem)}\s+([A-Za-z0-9_$]+)\s*;",
                            pff_builder_txt,
                        )
                        mf_local_vars = re.findall(
                            rf"\b{re.escape(mf_stem)}\s+(\w+)\s*=\s*this\.[A-Za-z0-9_$]+\s*;",
                            bm_body,
                        )
                        for v in mf_local_vars:
                            recv_alts.append(re.escape(v))
                        for fld in mf_fields:
                            recv_alts.append(rf"this\.{re.escape(fld)}")
                    if not recv_alts:
                        recv_alts = [r"this\.[A-Za-z0-9_$]+"]
                    recv_union = "|".join(dict.fromkeys(recv_alts))

                    moments_vars: list[str] = []
                    if moments_path is not None and moments_enabled_method is not None:
                        moments_vars = re.findall(
                            rf"\bboolean\s+(\w+)\s*=\s*(?:{recv_union})\.{re.escape(moments_enabled_method)}\(\s*\)\s*;",
                            bm_body,
                        )
                        inline_moments_re = re.compile(
                            rf"(?:{recv_union})\.{re.escape(moments_enabled_method)}\(\s*\)"
                        )
                        for arg_idx, arg_expr in enumerate(new_args):
                            if inline_moments_re.search(arg_expr) and arg_idx < len(ctor_params):
                                fld = param_to_field.get(ctor_params[arg_idx])
                                if fld:
                                    ctor_moments.append(fld)

                    # Trace adsMoments via FeatureExperience.AD_SUPPORTED OR momentsVar.<field>.get()
                    ads_moments_vars = re.findall(
                        r"\bboolean\s+(\w+)\s*=\s*[^;]*FeatureExperience\.AD_SUPPORTED[^;]*;",
                        bm_body,
                    )
                    if not ads_moments_vars and moments_path is not None:
                        ads_moments_vars = re.findall(
                            rf"\bboolean\s+(\w+)\s*=\s*[^;]*(?:{recv_union})\.[A-Za-z0-9_$]+\.get\(\s*\)[^;]*;",
                            bm_body,
                        )
                    if not ads_moments_vars and moments_path is not None:
                        # 2-step Provider<Boolean>.get(): Object obj = momentsVar.f.get(); boolean z = ((Boolean) obj).booleanValue();
                        prov_obj_vars = re.findall(
                            rf"\b(?:Object|Boolean)\s+(\w+)\s*=\s*(?:\(Boolean\)\s*)?(?:{recv_union})\.[A-Za-z0-9_$]+\.get\(\s*\)\s*;",
                            bm_body,
                        )
                        for ov in prov_obj_vars:
                            ads_moments_vars.extend(
                                re.findall(
                                    rf"\bboolean\s+(\w+)\s*=\s*[^;]*\b{re.escape(ov)}\b[^;]*;",
                                    bm_body,
                                )
                            )
                    if moments_path is not None:
                        inline_ads_re = re.compile(
                            rf"(?:{recv_union})\.[A-Za-z0-9_$]+\.get\(\s*\)"
                        )
                        for arg_idx, arg_expr in enumerate(new_args):
                            if inline_ads_re.search(arg_expr) and arg_idx < len(ctor_params):
                                fld = param_to_field.get(ctor_params[arg_idx])
                                if fld:
                                    ctor_ads_moments.append(fld)

                    for mv in moments_vars:
                        for arg_idx, arg_expr in enumerate(new_args):
                            if arg_expr == mv and arg_idx < len(ctor_params):
                                fld = param_to_field.get(ctor_params[arg_idx])
                                if fld:
                                    ctor_moments.append(fld)
                    for av in ads_moments_vars:
                        for arg_idx, arg_expr in enumerate(new_args):
                            if arg_expr == av and arg_idx < len(ctor_params):
                                fld = param_to_field.get(ctor_params[arg_idx])
                                if fld:
                                    ctor_ads_moments.append(fld)

        # Cross-check with toString() label/field sequence (handles D8 outlined helpers, hoisted locals, constant folding).
        ts_moments: list[str] = []
        ts_ads_moments: list[str] = []
        ts_label_map = _extract_tostring_label_fields(pff_txt, java_name_to_path, read_text)
        if "momentsEnabled" in ts_label_map:
            ts_moments.append(ts_label_map["momentsEnabled"])
        if "isMomentsForAdsPlanEnabled" in ts_label_map:
            ts_ads_moments.append(ts_label_map["isMomentsForAdsPlanEnabled"])

        ctor_m_unique = list(dict.fromkeys(ctor_moments))
        ts_m_unique = list(dict.fromkeys(ts_moments))
        if ctor_m_unique and ts_m_unique:
            moments_overlap = [f for f in ctor_m_unique if f in ts_m_unique]
            if not moments_overlap:
                errors.append(
                    f"playerFeatureFlagsMomentsField: constructor flow ({ctor_m_unique}) "
                    f"disagrees with toString() ({ts_m_unique}) in {pff_path.name}"
                )
                moments_agreed: list[str] = []
            else:
                moments_agreed = moments_overlap
        else:
            moments_agreed = ctor_m_unique or ts_m_unique

        ctor_a_unique = list(dict.fromkeys(ctor_ads_moments))
        ts_a_unique = list(dict.fromkeys(ts_ads_moments))
        if ctor_a_unique and ts_a_unique:
            ads_overlap = [f for f in ctor_a_unique if f in ts_a_unique]
            if not ads_overlap:
                errors.append(
                    f"playerFeatureFlagsAdsMomentsField: constructor flow ({ctor_a_unique}) "
                    f"disagrees with toString() ({ts_a_unique}) in {pff_path.name}"
                )
                ads_moments_agreed: list[str] = []
            else:
                ads_moments_agreed = ads_overlap
        else:
            ads_moments_agreed = ctor_a_unique or ts_a_unique

        if moments_agreed or not (ctor_m_unique and ts_m_unique):
            set_member(
                "playerFeatureFlagsMomentsField",
                moments_agreed,
                f"momentsEnabled boolean field in {pff_path.name} (builder->ctor + toString cross-check)",
            )
        if ads_moments_agreed or not (ctor_a_unique and ts_a_unique):
            set_member(
                "playerFeatureFlagsAdsMomentsField",
                ads_moments_agreed,
                f"isMomentsForAdsPlanEnabled boolean field in {pff_path.name} (builder->ctor + toString cross-check)",
            )
    else:
        for missing_k in (
            "playerFeatureFlagsBuilderClass",
            "playerFeatureFlagsBuilderMethod",
            "playerFeatureFlagsMomentsField",
            "playerFeatureFlagsAdsMomentsField",
        ):
            errors.append(f"{missing_k}: skipped because playerFeatureFlagsClass unresolved")

    # ---- Group 8: Player QoL Compose State & Event Classes (Netflix 9.94.0+; brace-aware & cross-validated) ----
    def _references_type_direct_or_1hop(
        own_body: str,
        simple_name: str,
        target_java_stem: str,
        target_runtime: str,
    ) -> bool:
        if _class_references_type(own_body, simple_name, target_java_stem, target_runtime):
            return True
        for ftype in _extract_declared_field_types(own_body):
            f_stem = ftype.rsplit(".", 1)[-1]
            fpath = java_name_to_path.get(f_stem)
            if fpath is not None and fpath.is_file():
                ftxt = read_text(fpath)
                if _class_references_type(ftxt, f_stem, target_java_stem, target_runtime):
                    return True
        return False

    def _resolve_qol_symbol(
        qkey: str,
        bucket_key: str,
        anchor1: str,
        anchor2: str,
        *,
        expect_inner: bool,
        strict_tostring: bool = False,
        struct_pred=None,
        narrow_preds: tuple = (),
    ) -> tuple[Path, dict[str, Any], str, str] | None:
        raw_files = buckets[bucket_key]
        if not raw_files:
            return None
        matches: list[tuple[Path, dict[str, Any], str, str]] = []
        for cand in raw_files:
            txt = read_text(cand)
            outer_rt, all_spans = _get_file_spans(cand)
            for sp in all_spans:
                if expect_inner and sp["depth"] < 1:
                    continue
                if not expect_inner and sp["depth"] != 0:
                    continue
                own_body = _class_own_body(txt, sp, all_spans)
                ts_body = _extract_method_body(
                    own_body,
                    r"public\s+(?:final\s+)?String\s+toString\s*\(\s*\)\s*\{",
                )
                if strict_tostring:
                    if ts_body is None or anchor1 not in ts_body:
                        continue
                else:
                    if ts_body is not None:
                        if anchor1 not in ts_body or (anchor2 and anchor2 not in ts_body):
                            continue
                    else:
                        if (
                            "toString(" not in own_body
                            or anchor1 not in own_body
                            or (anchor2 and anchor2 not in own_body)
                        ):
                            continue
                if struct_pred is not None:
                    ctors = _extract_class_constructors(own_body, sp["simple"])
                    if not struct_pred(own_body, sp, ctors):
                        continue
                matches.append((cand, sp, own_body, outer_rt))

        for npred in narrow_preds:
            if len(matches) <= 1:
                break
            filtered = [m for m in matches if npred(m)]
            if filtered:
                matches = filtered

        if len(matches) == 1:
            cand, sp, own_body, outer_rt = matches[0]
            symbols[qkey] = sp["runtime"]
            resolved_paths[qkey] = cand
            kind_label = f"inner(depth={sp['depth']})" if expect_inner else "top-level"
            anchors[qkey] = f"toString {anchor1!r} [{kind_label}] ({cand.name})"
            return matches[0]
        if len(matches) == 0:
            names = ", ".join(sorted(p.name for p in raw_files[:6]))
            errors.append(
                f"{qkey}: {len(raw_files)} file(s) ({names}) contained {anchor1!r} "
                f"but 0 passed {'inner' if expect_inner else 'top-level'} toString & structural checks"
            )
            return None
        cand_desc = ", ".join(sorted(f"{m[1]['runtime']}@{m[0].name}" for m in matches[:8]))
        errors.append(
            f"{qkey}: ambiguous ({len(matches)} candidates: {cand_desc}) for toString anchor {anchor1!r}"
        )
        return None

    qol_resolved: dict[str, tuple[Path, dict[str, Any], str, str]] = {}

    def _record_qol(qkey: str, res: tuple[Path, dict[str, Any], str, str] | None) -> None:
        if res is not None:
            qol_resolved[qkey] = res

    # 1. ThumbsButtonsInput (referenced by PlayerTopBarState & NextEpisodeSeamless)
    _record_qol(
        "playerThumbsInputClass",
        _resolve_qol_symbol(
            "playerThumbsInputClass",
            "qolPlayerThumbsInput",
            "ThumbsButtonsInput(topLevelVideoId=",
            "",
            expect_inner=False,
        ),
    )

    thumbs_entry = qol_resolved.get("playerThumbsInputClass")
    thumbs_narrow = (
        (
            lambda m: _class_references_type(
                m[2], m[1]["simple"], thumbs_entry[0].stem, thumbs_entry[1]["runtime"]
            ),
        )
        if thumbs_entry is not None
        else ()
    )

    # 2. PlayerTopBarState
    _record_qol(
        "playerTopBarStateClass",
        _resolve_qol_symbol(
            "playerTopBarStateClass",
            "qolPlayerTopBarState",
            "PlayerTopBarState(isVisible=",
            ", thumbsButtonsInput=",
            expect_inner=False,
            narrow_preds=thumbs_narrow,
        ),
    )

    # 3. ContentAdvisoryState (>=4-arg ctor with Map + boolean)
    _record_qol(
        "playerContentAdvisoryStateClass",
        _resolve_qol_symbol(
            "playerContentAdvisoryStateClass",
            "qolPlayerContentAdvisoryState",
            "ContentAdvisoryState(videoId=",
            ", isAdvisoryDisabled=",
            expect_inner=False,
            struct_pred=lambda body, sp, ctors: any(
                len(ptypes) >= 4
                and "boolean" in ptypes
                and any(pt == "Map" or pt.endswith(".Map") for pt in ptypes)
                for ptypes in ctors
            ),
        ),
    )

    # 4. PlayerBrightnessSliderState (ctor starting with float)
    _record_qol(
        "playerBrightnessSliderStateClass",
        _resolve_qol_symbol(
            "playerBrightnessSliderStateClass",
            "qolPlayerBrightnessSliderState",
            "PlayerBrightnessSliderState(value=",
            "",
            expect_inner=False,
            struct_pred=lambda body, sp, ctors: any(
                len(ptypes) >= 1 and ptypes[0] == "float" for ptypes in ctors
            ),
        ),
    )

    # 5 & 6. PlayerBrightnessChangedEvent & PlayerStarted (inner subclasses of PlayerEvent / pauseAdEventClass outer)
    pe_narrow = ((lambda m: m[0] == pe_path,),) if pe_path is not None else ()
    _record_qol(
        "playerBrightnessChangedEventClass",
        _resolve_qol_symbol(
            "playerBrightnessChangedEventClass",
            "qolPlayerBrightnessChangedEvent",
            "PlayerBrightnessChangedEvent(newBrightnessValue=",
            "",
            expect_inner=True,
            struct_pred=lambda body, sp, ctors: any(
                len(ptypes) == 1 and ptypes[0] == "float" for ptypes in ctors
            ),
            narrow_preds=pe_narrow,
        ),
    )
    _record_qol(
        "playerStartedEventClass",
        _resolve_qol_symbol(
            "playerStartedEventClass",
            "qolPlayerStartedEvent",
            "PlayerStarted(playbackItem=",
            ", brightnessValue=",
            expect_inner=True,
            struct_pred=lambda body, sp, ctors: any("float" in ptypes for ptypes in ctors),
            narrow_preds=pe_narrow,
        ),
    )

    # 7, 8, 9. Experience inner classes (Svod, Interrupter, NextEpisodeSeamless)
    _record_qol(
        "playerSvodExperienceClass",
        _resolve_qol_symbol(
            "playerSvodExperienceClass",
            "qolPlayerSvodExperience",
            "Svod(skipCreditsType=",
            ", isSkipCreditsVisible=",
            expect_inner=True,
        ),
    )
    svod_entry = qol_resolved.get("playerSvodExperienceClass")
    exp_outer_narrow = ((lambda m: m[0] == svod_entry[0],),) if svod_entry is not None else ()
    _record_qol(
        "playerInterrupterExperienceClass",
        _resolve_qol_symbol(
            "playerInterrupterExperienceClass",
            "qolPlayerInterrupterExperience",
            "Interrupter(isPlayFromBeginningButtonVisible=",
            "",
            expect_inner=True,
            narrow_preds=exp_outer_narrow,
        ),
    )
    _record_qol(
        "playerNextEpisodeSeamlessClass",
        _resolve_qol_symbol(
            "playerNextEpisodeSeamlessClass",
            "qolPlayerNextEpisodeSeamless",
            "NextEpisodeSeamless(backgroundImageUrl=",
            ", thumbsButtonsInput=",
            expect_inner=True,
            narrow_preds=exp_outer_narrow + thumbs_narrow,
        ),
    )

    # 10-13. Click event inner classes (OnSkipCreditsButtonClick + 3 singleton click events)
    _record_qol(
        "playerSkipCreditsClickEventClass",
        _resolve_qol_symbol(
            "playerSkipCreditsClickEventClass",
            "qolPlayerSkipCreditsClickEvent",
            "OnSkipCreditsButtonClick(skipCreditsType=",
            "",
            expect_inner=True,
            struct_pred=lambda body, sp, ctors: any(len(ptypes) == 1 for ptypes in ctors),
        ),
    )
    skip_click_entry = qol_resolved.get("playerSkipCreditsClickEventClass")
    click_outer_narrow = (
        ((lambda m: m[0] == skip_click_entry[0],),) if skip_click_entry is not None else ()
    )
    for click_key, click_bucket, click_lit in (
        ("playerContinueWatchingClickEventClass", "qolPlayerContinueWatchingClickEvent", '"OnContinueWatchingClick"'),
        ("playerNextEpisodeClickEventClass", "qolPlayerNextEpisodeClickEvent", '"OnNextEpisodeButtonClick"'),
        ("playerWatchCreditsClickEventClass", "qolPlayerWatchCreditsClickEvent", '"OnWatchCreditsButtonClick"'),
    ):
        _record_qol(
            click_key,
            _resolve_qol_symbol(
                click_key,
                click_bucket,
                click_lit,
                "",
                expect_inner=True,
                strict_tostring=True,
                narrow_preds=click_outer_narrow,
            ),
        )

    # 14. PlayerUiState (>=10-arg ctor, references PlayerTopBarState)
    top_bar_entry = qol_resolved.get("playerTopBarStateClass")
    ui_narrow = (
        (
            lambda m: _class_references_type(
                m[2], m[1]["simple"], top_bar_entry[0].stem, top_bar_entry[1]["runtime"]
            ),
        )
        if top_bar_entry is not None
        else ()
    )
    _record_qol(
        "playerUiStateClass",
        _resolve_qol_symbol(
            "playerUiStateClass",
            "qolPlayerUiState",
            "PlayerUiState(topBarState=",
            ", eventSink=",
            expect_inner=False,
            struct_pred=lambda body, sp, ctors: any(len(ptypes) >= 10 for ptypes in ctors),
            narrow_preds=ui_narrow,
        ),
    )

    # ---- Structural Cross-Validation across QoL symbols ----
    if "playerTopBarStateClass" in qol_resolved:
        tb_path, tb_sp, tb_body, _ = qol_resolved["playerTopBarStateClass"]
        if "playerThumbsInputClass" not in qol_resolved:
            errors.append(
                f"cross-check[playerTopBarStateClass->playerThumbsInputClass]: "
                f"playerTopBarStateClass ({tb_sp['runtime']}) resolved without playerThumbsInputClass"
            )
        else:
            th_path, th_sp, _, _ = qol_resolved["playerThumbsInputClass"]
            if _class_references_type(tb_body, tb_sp["simple"], th_path.stem, th_sp["runtime"]):
                cross_checks.append(
                    f"OK playerTopBarStateClass ({tb_sp['runtime']}) references playerThumbsInputClass ({th_sp['runtime']})"
                )
            else:
                errors.append(
                    f"cross-check[playerTopBarStateClass->playerThumbsInputClass]: "
                    f"{tb_sp['runtime']} ({tb_path.name}) does not declare a field or constructor param "
                    f"of type {th_sp['runtime']} ({th_path.stem})"
                )

    if "playerNextEpisodeSeamlessClass" in qol_resolved:
        ns_path, ns_sp, ns_body, _ = qol_resolved["playerNextEpisodeSeamlessClass"]
        if "playerThumbsInputClass" not in qol_resolved:
            errors.append(
                f"cross-check[playerNextEpisodeSeamlessClass->playerThumbsInputClass]: "
                f"playerNextEpisodeSeamlessClass ({ns_sp['runtime']}) resolved without playerThumbsInputClass"
            )
        else:
            th_path, th_sp, _, _ = qol_resolved["playerThumbsInputClass"]
            if _class_references_type(ns_body, ns_sp["simple"], th_path.stem, th_sp["runtime"]):
                cross_checks.append(
                    f"OK playerNextEpisodeSeamlessClass ({ns_sp['runtime']}) references playerThumbsInputClass ({th_sp['runtime']})"
                )
            else:
                errors.append(
                    f"cross-check[playerNextEpisodeSeamlessClass->playerThumbsInputClass]: "
                    f"{ns_sp['runtime']} ({ns_path.name}) does not declare a field or constructor param "
                    f"of type {th_sp['runtime']} ({th_path.stem})"
                )

    if "playerUiStateClass" in qol_resolved:
        ui_path, ui_sp, ui_body, _ = qol_resolved["playerUiStateClass"]
        if "playerTopBarStateClass" in qol_resolved:
            tb_path, tb_sp, _, _ = qol_resolved["playerTopBarStateClass"]
            if _class_references_type(ui_body, ui_sp["simple"], tb_path.stem, tb_sp["runtime"]):
                cross_checks.append(
                    f"OK playerUiStateClass ({ui_sp['runtime']}) references playerTopBarStateClass ({tb_sp['runtime']})"
                )
            else:
                errors.append(
                    f"cross-check[playerUiStateClass->playerTopBarStateClass]: "
                    f"{ui_sp['runtime']} ({ui_path.name}) does not reference {tb_sp['runtime']} ({tb_path.stem})"
                )

        if "playerContentAdvisoryStateClass" in qol_resolved:
            adv_path, adv_sp, adv_body, _ = qol_resolved["playerContentAdvisoryStateClass"]
            adv_model_types = [
                ft
                for ft in _extract_declared_field_types(adv_body)
                if ft not in _JAVA_PRIMITIVES
                and ft != "String"
                and not ft.endswith(".String")
                and ft != "Map"
                and not ft.endswith(".Map")
            ]
            adv_linked = _references_type_direct_or_1hop(
                ui_body, ui_sp["simple"], adv_path.stem, adv_sp["runtime"]
            ) or any(
                _class_references_type(ui_body, ui_sp["simple"], mt.rsplit(".", 1)[-1], mt)
                for mt in adv_model_types
            )
            if adv_linked:
                cross_checks.append(
                    f"OK playerUiStateClass ({ui_sp['runtime']}) links to playerContentAdvisoryStateClass ({adv_sp['runtime']})"
                )
            else:
                errors.append(
                    f"cross-check[playerUiStateClass->playerContentAdvisoryStateClass]: "
                    f"{ui_sp['runtime']} ({ui_path.name}) does not reference {adv_sp['runtime']} "
                    f"or its advisory model types {adv_model_types}"
                )

        if "playerBrightnessSliderStateClass" in qol_resolved:
            bs_path, bs_sp, _, _ = qol_resolved["playerBrightnessSliderStateClass"]
            if _references_type_direct_or_1hop(
                ui_body, ui_sp["simple"], bs_path.stem, bs_sp["runtime"]
            ):
                cross_checks.append(
                    f"OK playerUiStateClass ({ui_sp['runtime']}) links to playerBrightnessSliderStateClass ({bs_sp['runtime']})"
                )
            else:
                errors.append(
                    f"cross-check[playerUiStateClass->playerBrightnessSliderStateClass]: "
                    f"{ui_sp['runtime']} ({ui_path.name}) does not reference {bs_sp['runtime']} ({bs_path.stem}) directly or via 1-hop state field"
                )

        exp_present = [
            qol_resolved[k]
            for k in (
                "playerSvodExperienceClass",
                "playerInterrupterExperienceClass",
                "playerNextEpisodeSeamlessClass",
            )
            if k in qol_resolved
        ]
        if exp_present:
            exp_path, _, _, exp_outer_rt = exp_present[0]
            if _class_references_type(ui_body, ui_sp["simple"], exp_path.stem, exp_outer_rt):
                cross_checks.append(
                    f"OK playerUiStateClass ({ui_sp['runtime']}) references PlayerExperience outer ({exp_outer_rt})"
                )
            else:
                errors.append(
                    f"cross-check[playerUiStateClass->PlayerExperience]: "
                    f"{ui_sp['runtime']} ({ui_path.name}) does not reference experience outer {exp_outer_rt} ({exp_path.stem})"
                )

    # Completeness: when ANY QoL symbol is present (Netflix 9.94+), all 14 QoL symbols must resolve.
    if qol_resolved:
        already_errored_keys = {e.split(":", 1)[0].strip() for e in errors}
        anchor_qol_key = (
            "playerUiStateClass"
            if "playerUiStateClass" in symbols
            else next(iter(qol_resolved))
        )
        for qkey in QOL_SYMBOL_KEYS:
            if qkey not in symbols and qkey not in already_errored_keys:
                errors.append(
                    f"{qkey}: unresolved while {anchor_qol_key} ({symbols[anchor_qol_key]}) is present"
                )

    # Shared outer-class invariants for inner QoL event/experience groups
    def _check_shared_outer(group_label: str, keys: tuple[str, ...]) -> None:
        present = [(k, symbols[k]) for k in keys if k in symbols and "$" in symbols[k]]
        if len(present) < 2:
            return
        outers = {val.split("$", 1)[0] for _, val in present}
        if len(outers) == 1:
            cross_checks.append(
                f"OK {group_label} share outer class {next(iter(outers))} ({len(present)} classes)"
            )
        else:
            details = ", ".join(f"{k}={v}" for k, v in present)
            errors.append(
                f"cross-check[{group_label}]: expected shared outer class, got multiple ({details})"
            )

    _check_shared_outer(
        "PlayerEvent",
        ("pauseAdEventClass", "playerBrightnessChangedEventClass", "playerStartedEventClass"),
    )
    _check_shared_outer(
        "PlayerExperience",
        (
            "playerSvodExperienceClass",
            "playerInterrupterExperienceClass",
            "playerNextEpisodeSeamlessClass",
        ),
    )
    _check_shared_outer(
        "PlayerClickEvents",
        (
            "playerSkipCreditsClickEventClass",
            "playerContinueWatchingClickEventClass",
            "playerNextEpisodeClickEventClass",
            "playerWatchCreditsClickEventClass",
        ),
    )

    # ---- Global Structural Member-Existence & BottomTab Cross-Validation (ALL 32/32 member keys) ----
    for bt_key in ("bottomTabGamesClass", "bottomTabClipsClass", "bottomTabUpNextClass"):
        bt_path = resolved_paths.get(bt_key)
        if bt_path is None:
            continue
        bt_txt = read_text(bt_path)
        if not bt_impl_class_re.search(bt_txt):
            errors.append(
                f"cross-check[{bt_key}->BottomTab]: {symbols[bt_key]} ({bt_path.name}) does not implement BottomTab"
            )
        elif bt_path in protected_bt_paths:
            errors.append(
                f"cross-check[{bt_key}->BottomTab]: {symbols[bt_key]} ({bt_path.name}) is a protected system tab ({protected_bt_paths[bt_path]})"
            )
        else:
            cross_checks.append(
                f"OK {bt_key} ({symbols[bt_key]}) implements BottomTab and is non-protected"
            )

    if (
        "playerFeatureFlagsMomentsField" in symbols
        and "playerFeatureFlagsAdsMomentsField" in symbols
        and symbols["playerFeatureFlagsMomentsField"] == symbols["playerFeatureFlagsAdsMomentsField"]
    ):
        errors.append(
            f"cross-check[playerFeatureFlagsFields]: momentsEnabled and isMomentsForAdsPlanEnabled collided on "
            f"{symbols['playerFeatureFlagsMomentsField']!r}"
        )

    def _member_declared_in_body(body: str, mem_val: str, mem_kind: str) -> bool:
        renamed_pat = (
            rf"/\*\s*JADX INFO:\s*renamed from:\s*{re.escape(mem_val)}\b[^*]*\*/\s*"
            r"(?:/\*[^*]*\*/\s*)*"
            r"(?:(?:public|private|protected|static|final|abstract|volatile|transient|synchronized|default)\s+)*"
            r"(?:/\*\s*synthetic\s*\*/\s*)?[A-Za-z0-9_$.<>]+\s+[A-Za-z0-9_$]+\s*"
            + (r"\(" if mem_kind == "method" else r"(?:=|;)")
        )
        if mem_kind == "method":
            decl_pat = (
                r"^\s*(?:(?:public|private|protected|static|final|abstract|synchronized|default)\s+|/\*[^*]*\*/\s*)*"
                rf"[A-Za-z0-9_$.<>]+\s+{re.escape(mem_val)}\s*\("
            )
        else:
            decl_pat = (
                r"^\s*(?:(?:public|private|protected|static|final|volatile|transient)\s+|/\*[^*]*\*/\s*)*"
                rf"[A-Za-z0-9_$.<>]+\s+{re.escape(mem_val)}\s*(?:=|;)"
            )
        return bool(
            re.search(decl_pat, body, re.MULTILINE) or re.search(renamed_pat, body)
        )

    member_to_class_specs: tuple[tuple[str, str, str], ...] = (
        ("vodAdBlockerClass", "vodAdBlockerMethod", "method"),
        ("hawkinsColorClass", "hawkinsColorMethod", "method"),
        ("hawkinsColorMapClass", "hawkinsColorMapMethod", "method"),
        ("hawkinsViewColorClass", "hawkinsViewColorMethodSingle", "method"),
        ("hawkinsViewColorClass", "hawkinsViewColorMethodMulti", "method"),
        ("hawkinsDimenClass", "hawkinsDimenComposeMethod", "method"),
        ("hawkinsDimenClass", "hawkinsDimenViewMethod", "method"),
        ("hawkinsTypographyClass", "hawkinsTypographyMethod", "method"),
        ("hawkinsViewTypographyClass", "hawkinsViewTypographyMethod", "method"),
        ("composeTextStyleClass", "composeTextStyleSpanField", "field"),
        ("composeTextStyleClass", "composeTextStyleParaField", "field"),
        ("composeTextStyleClass", "composeTextStyleCopyMethod", "method"),
        ("composeFontWeightClass", "composeFontWeightValueField", "field"),
        ("composeSnapshotFactoryClass", "composeSnapshotFactoryMethod", "method"),
        ("composeSnapshotStateClass", "composeSnapshotStateMethod", "method"),
        ("composeSnapshotStateClass", "composeSnapshotStateSetMethod", "method"),
        ("composeCornerClass", "composeCornerMethod", "method"),
        ("composeCornerClass", "composeCornerDpField", "field"),
        ("viewOutlineProviderClass", "viewOutlineRadiusField", "field"),
        ("viewOutlineProviderClass", "viewOutlineTopOnlyField", "field"),
        ("viewOutlineProviderClass", "viewOutlineBottomOnlyField", "field"),
        ("deppElementBaseClass", "deppElementTypeMethod", "method"),
        ("deppElementBaseClass", "deppElementDataMethod", "method"),
        ("deppContainerInterface", "deppContainerChildrenMethod", "method"),
        ("deppFilterRegistryClass", "deppFilterSkipMethod", "method"),
        ("pinotSectionDataClass", "pinotSectionLoggingField", "field"),
        ("pinotSectionDataClass", "pinotLoggingFeatureField", "field"),
        ("contentBarBuilderClass", "contentBarBuilderMethod", "method"),
        ("momentsFeaturesClass", "momentsFeaturesEnabledMethod", "method"),
        ("playerFeatureFlagsBuilderClass", "playerFeatureFlagsBuilderMethod", "method"),
        ("playerFeatureFlagsClass", "playerFeatureFlagsMomentsField", "field"),
        ("playerFeatureFlagsClass", "playerFeatureFlagsAdsMomentsField", "field"),
    )
    verified_member_count = 0
    for cls_key, mem_key, mem_kind in member_to_class_specs:
        cls_path = resolved_paths.get(cls_key)
        mem_val = symbols.get(mem_key)
        if cls_path is None or not mem_val:
            continue
        if mem_key == "pinotLoggingFeatureField" and pinot_logging_inner_body is not None:
            target_body = pinot_logging_inner_body
        else:
            _, target_body = _get_outer_span_and_body(cls_path)
        if _member_declared_in_body(target_body, mem_val, mem_kind):
            verified_member_count += 1
        else:
            errors.append(
                f"cross-check[{cls_key}.{mem_key}]: {mem_kind} {mem_val!r} not declared on "
                f"{symbols.get(cls_key)} ({cls_path.name})"
            )
    # 32nd member key: bottomTabVisibleMethod on BottomTab.java
    if "bottomTabVisibleMethod" in symbols and bottom_tab_path.is_file():
        bt_vis_m = symbols["bottomTabVisibleMethod"]
        if _member_declared_in_body(bt_iface_txt, bt_vis_m, "method"):
            verified_member_count += 1
        else:
            errors.append(
                f"cross-check[BottomTab.bottomTabVisibleMethod]: method {bt_vis_m!r} not declared on BottomTab.java"
            )
    if verified_member_count > 0:
        cross_checks.append(
            f"OK member-existence verified {verified_member_count}/{len(MEMBER_SYMBOL_KEYS)} member declarations on exact class bodies"
        )

    # ---- Resources: playerRootViewId, colors.xml ----
    player_root_id, player_root_anchor = _resolve_player_root_view_id(
        root,
        java_name_to_path,
        public_map,
        player_video_surface_class=symbols.get("playerVideoSurfaceClass"),
    )
    if not player_root_id:
        errors.append(f"resources.playerRootViewId: {player_root_anchor}")
    else:
        public_id_vals = {
            rid.lower() for (rtype, _), rid in public_map.items() if rtype == "id"
        }
        if public_id_vals and player_root_id not in public_id_vals:
            errors.append(
                f"cross-check[resources.playerRootViewId]: {player_root_id} not found among public.xml id resources"
            )
        elif public_id_vals:
            cross_checks.append(
                f"OK resources.playerRootViewId ({player_root_id}) verified in public.xml id resources"
            )

    resolved_colors, color_role_counts = _resolve_color_resources(resources_dir, public_map)
    if not resolved_colors:
        errors.append("resources.colors: 0 color resources resolved")

    ordered_symbols = {k: symbols[k] for k in ALL_KNOWN_SYMBOL_KEYS if k in symbols}
    for sym_err in _validate_symbol_values(ordered_symbols):
        if sym_err not in errors:
            errors.append(sym_err)

    mapping: dict[str, Any] = {
        "schemaVersion": SCHEMA_VERSION,
        "versionName": version_name,
        "versionCode": version_code,
        "classes4Sha256": resolved_sha256,
        "symbols": ordered_symbols,
        "resources": {
            "playerRootViewId": player_root_id or "",
            "colors": resolved_colors,
        },
    }

    elapsed = time.monotonic() - t0
    report: dict[str, Any] = {
        "decompiledDir": str(root),
        "rawVersionName": raw_version_name,
        "sha256Source": sha_source,
        "scannedObfuscatedFiles": len(java_name_to_path),
        "resolvedSymbolCount": len(ordered_symbols),
        "requiredSymbolCount": len(REQUIRED_SYMBOL_KEYS),
        "qolResolvedCount": sum(1 for k in QOL_SYMBOL_KEYS if k in ordered_symbols),
        "qolTotalCount": len(QOL_SYMBOL_KEYS),
        "symbolAnchors": anchors,
        "crossChecks": cross_checks,
        "playerRootViewIdAnchor": player_root_anchor,
        "colorCount": len(resolved_colors),
        "colorRoleCounts": color_role_counts,
        "elapsedSeconds": round(elapsed, 3),
        "errors": errors,
    }
    return mapping, report


def discover_mapping(
    decompiled_dir: str | Path,
    *,
    apk_path: str | Path | None = None,
    classes4_sha256: str | None = None,
) -> dict[str, Any]:
    """Discover a Schema v1 mapping dict, raising RuntimeError if any anchor fails."""
    mapping, report = discover_mapping_with_report(
        decompiled_dir,
        apk_path=apk_path,
        classes4_sha256=classes4_sha256,
    )
    if report["errors"]:
        joined = "\n  - ".join(report["errors"])
        raise RuntimeError(f"Mapping discovery failed:\n  - {joined}")
    return mapping


def _validate_symbol_values(syms: dict[str, Any]) -> list[str]:
    """Validate format, runtime DEX class normalization, inner-$ nesting, and sibling uniqueness."""
    errs: list[str] = []
    for key, val in syms.items():
        if key not in ALL_KNOWN_SYMBOL_KEYS:
            continue
        if not isinstance(val, str) or not val.strip() or val != val.strip():
            errs.append(f"symbols.{key} must be a non-empty trimmed string, got {val!r}")
            continue
        if key in CLASS_SYMBOL_KEYS:
            if "." not in val or not RUNTIME_CLASS_RE.match(val):
                errs.append(
                    f"symbols.{key} must be a fully-qualified runtime DEX class name (e.g. 'o.abc'), got {val!r}"
                )
            if OBFUSCATED_PKG_PREFIX_RE.match(val):
                errs.append(
                    f"symbols.{key} uses JADX synthetic package prefix (expected 'o.'): {val!r}"
                )
            if JADX_SYNTHETIC_CLASS_SEG_RE.search(val):
                errs.append(
                    f"symbols.{key} uses JADX case-insensitive-FS synthetic class name: {val!r}"
                )
            if key in INNER_CLASS_SYMBOL_KEYS:
                if "$" not in val or any(not seg for seg in val.split("$")):
                    errs.append(
                        f"symbols.{key} must be a nested inner runtime class containing '$', got {val!r}"
                    )
        elif key in MEMBER_SYMBOL_KEYS:
            if not JAVA_IDENT_RE.match(val):
                errs.append(
                    f"symbols.{key} must be a valid Java identifier, got {val!r}"
                )

    for group in DISTINCT_SIBLING_CLASS_GROUPS:
        seen: dict[str, str] = {}
        for key in group:
            val = syms.get(key)
            if not isinstance(val, str) or not val:
                continue
            prev = seen.get(val)
            if prev is not None:
                errs.append(
                    f"symbols.{key} duplicates sibling symbols.{prev} ({val!r})"
                )
            else:
                seen[val] = key

    for fgroup in DISTINCT_SAME_CLASS_FIELD_GROUPS:
        seen_f: dict[str, str] = {}
        for key in fgroup:
            val = syms.get(key)
            if not isinstance(val, str) or not val:
                continue
            prev = seen_f.get(val)
            if prev is not None:
                errs.append(
                    f"symbols.{key} duplicates same-class field symbols.{prev} ({val!r})"
                )
            else:
                seen_f[val] = key
    return errs


def validate_mapping(mapping: dict[str, Any], *, require_sha256: bool = True) -> list[str]:
    """Validate a Schema v1 mapping dict. Returns a list of error strings (empty = valid)."""
    errs: list[str] = []
    if not isinstance(mapping, dict):
        return ["mapping must be a JSON object"]

    if mapping.get("schemaVersion") != SCHEMA_VERSION:
        errs.append(
            f"schemaVersion must be {SCHEMA_VERSION}, got {mapping.get('schemaVersion')!r}"
        )

    vname = mapping.get("versionName")
    if not isinstance(vname, str) or not vname.strip():
        errs.append("versionName must be a non-empty string")

    vcode = mapping.get("versionCode")
    if not isinstance(vcode, int) or isinstance(vcode, bool) or vcode <= 0:
        errs.append("versionCode must be a positive integer")

    sha = mapping.get("classes4Sha256")
    if not isinstance(sha, str):
        errs.append("classes4Sha256 must be a string")
    elif require_sha256 and not SHA256_RE.match(sha):
        errs.append("classes4Sha256 must be a 64-character lowercase hex SHA-256 digest")
    elif sha and not SHA256_RE.match(sha):
        errs.append("classes4Sha256 must be a 64-character lowercase hex SHA-256 digest when set")

    syms = mapping.get("symbols")
    if not isinstance(syms, dict):
        errs.append("symbols must be an object")
    else:
        for key in REQUIRED_SYMBOL_KEYS:
            val = syms.get(key)
            if val is None and key in OPTIONAL_ABSENT_SYMBOL_KEYS:
                continue
            if not isinstance(val, str) or not val.strip():
                errs.append(f"symbols.{key} is missing or empty")
        unknown_syms = sorted(set(syms.keys()) - set(ALL_KNOWN_SYMBOL_KEYS))
        if unknown_syms:
            errs.append(f"symbols contains unknown keys: {', '.join(unknown_syms)}")
        errs.extend(_validate_symbol_values(syms))

    res = mapping.get("resources")
    if not isinstance(res, dict):
        errs.append("resources must be an object")
    else:
        prid = res.get("playerRootViewId")
        if not isinstance(prid, str) or not VIEW_ID_RE.match(prid):
            errs.append(
                f"resources.playerRootViewId must match 0x7fXXXXXX, got {prid!r}"
            )
        colors = res.get("colors")
        if not isinstance(colors, dict) or not colors:
            errs.append("resources.colors must be a non-empty object")
        else:
            for cid, role in colors.items():
                if not isinstance(cid, str) or not COLOR_ID_RE.match(cid):
                    errs.append(f"resources.colors has invalid color ID key: {cid!r}")
                if not isinstance(role, str) or role not in VALID_COLOR_ROLES:
                    errs.append(
                        f"resources.colors[{cid!r}] has invalid role {role!r}"
                    )

    return errs


def diff_mappings(actual: dict[str, Any], expected: dict[str, Any]) -> list[str]:
    """Compare two Schema v1 mapping dicts and return human-readable differences."""
    diffs: list[str] = []
    for top_key in ("schemaVersion", "versionName", "versionCode", "classes4Sha256"):
        if actual.get(top_key) != expected.get(top_key):
            diffs.append(
                f"{top_key}: actual={actual.get(top_key)!r} != expected={expected.get(top_key)!r}"
            )

    a_syms = actual.get("symbols") or {}
    e_syms = expected.get("symbols") or {}
    for key in sorted(set(a_syms.keys()) | set(e_syms.keys())):
        if a_syms.get(key) != e_syms.get(key):
            diffs.append(
                f"symbols.{key}: actual={a_syms.get(key)!r} != expected={e_syms.get(key)!r}"
            )

    a_res = actual.get("resources") or {}
    e_res = expected.get("resources") or {}
    if a_res.get("playerRootViewId") != e_res.get("playerRootViewId"):
        diffs.append(
            f"resources.playerRootViewId: actual={a_res.get('playerRootViewId')!r}"
            f" != expected={e_res.get('playerRootViewId')!r}"
        )

    a_cols = a_res.get("colors") or {}
    e_cols = e_res.get("colors") or {}
    for cid in sorted(set(a_cols.keys()) | set(e_cols.keys())):
        if a_cols.get(cid) != e_cols.get(cid):
            diffs.append(
                f"resources.colors[{cid}]: actual={a_cols.get(cid)!r}"
                f" != expected={e_cols.get(cid)!r}"
            )
    return diffs


def _print_report(mapping: dict[str, Any], report: dict[str, Any]) -> None:
    print("=== Project Scarlet Netflix Mapping Discovery Report ===")
    print(f"Decompiled dir : {report['decompiledDir']}")
    print(
        f"Version        : {mapping['versionName']} (code={mapping['versionCode']}, "
        f"manifest={report['rawVersionName']!r})"
    )
    print(
        f"classes4Sha256 : {mapping['classes4Sha256'] or '<unset>'} "
        f"({report['sha256Source']})"
    )
    print(
        f"Scanned files  : {report['scannedObfuscatedFiles']} in "
        f"{report['elapsedSeconds']:.3f}s"
    )
    print(
        f"\nSymbols ({report['resolvedSymbolCount']}/{report['requiredSymbolCount']}):"
    )
    syms = mapping["symbols"]
    anchors = report["symbolAnchors"]
    for key in REQUIRED_SYMBOL_KEYS:
        val = syms.get(key)
        if val is not None:
            print(f"  [OK]   {key:36s} = {val:46s} | {anchors.get(key, '')}")
        elif key in OPTIONAL_ABSENT_SYMBOL_KEYS and key in anchors:
            print(f"  [SKIP] {key:36s} = <absent>                                       | {anchors.get(key, '')}")
        else:
            print(f"  [FAIL] {key:36s} = <unresolved>")

    qol_resolved_count = report.get(
        "qolResolvedCount", sum(1 for k in QOL_SYMBOL_KEYS if k in syms)
    )
    print(f"\nQoL Symbols ({qol_resolved_count}/{len(QOL_SYMBOL_KEYS)}):")
    for key in QOL_SYMBOL_KEYS:
        val = syms.get(key)
        if val is not None:
            print(f"  [OK]   {key:36s} = {val:46s} | {anchors.get(key, '')}")
        else:
            print(f"  [SKIP] {key:36s} = <absent>")

    if report.get("crossChecks"):
        print(f"\nCross-Checks ({len(report['crossChecks'])}):")
        for chk in report["crossChecks"]:
            print(f"  * {chk}")

    res = mapping["resources"]
    print("\nResources:")
    print(
        f"  playerRootViewId = {res['playerRootViewId'] or '<unresolved>'} "
        f"| {report['playerRootViewIdAnchor']}"
    )
    print(f"  colors total     = {report['colorCount']}")
    for role, count in report["colorRoleCounts"].items():
        print(f"    - {role:18s}: {count}")

    if report["errors"]:
        print(f"\nErrors ({len(report['errors'])}):")
        for err in report["errors"]:
            print(f"  ! {err}")


def _load_sync_registry_module() -> Any:
    existing = sys.modules.get("sync_netflix_registry")
    if existing is not None and hasattr(existing, "sync_registry"):
        return existing
    sync_path = Path(__file__).resolve().with_name("sync_netflix_registry.py")
    spec = importlib.util.spec_from_file_location("sync_netflix_registry", sync_path)
    if spec is None or spec.loader is None:
        raise ImportError(f"Could not load sync_netflix_registry from {sync_path}")
    module = importlib.util.module_from_spec(spec)
    sys.modules["sync_netflix_registry"] = module
    spec.loader.exec_module(module)
    return module


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Discover and verify Project Scarlet Netflix version mappings "
            "from a JADX-decompiled APK directory."
        )
    )
    parser.add_argument(
        "decompiled_dir",
        help="Path to JADX-decompiled Netflix directory (containing sources/ and resources/)",
    )
    parser.add_argument(
        "--apk",
        dest="apk_path",
        default=None,
        help="Optional Netflix APK, split bundle (.xapk/.apks), or split-APK directory to compute classes4.dex SHA-256",
    )
    parser.add_argument(
        "--classes4-sha256",
        dest="classes4_sha256",
        default=None,
        help="Explicit 64-char hex SHA-256 for classes4.dex when APK is unavailable",
    )
    parser.add_argument(
        "--output",
        dest="output_path",
        default=None,
        help="Write generated Schema v1 mapping JSON to this exact path",
    )
    parser.add_argument(
        "--output-dir",
        dest="output_dir",
        default=None,
        help="Write generated Schema v1 mapping JSON as netflix-<versionName>-<versionCode>.json inside this directory",
    )
    parser.add_argument(
        "--sync-registry",
        dest="sync_registry",
        action="store_true",
        help="Regenerate mappings/index.json and NetflixBuildRegistry.java after writing the mapping profile",
    )
    parser.add_argument(
        "--verify",
        dest="verify_path",
        default=None,
        help="Verify discovered mapping matches an existing expected JSON file 100%%",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Run full discovery, validation, and verification without writing --output/--output-dir or syncing registry",
    )
    args = parser.parse_args(argv)

    if args.output_path and args.output_dir:
        print("ERROR: --output and --output-dir cannot be used together.", file=sys.stderr)
        return 1

    expected_mapping: dict[str, Any] | None = None
    if args.verify_path:
        with open(args.verify_path, "r", encoding="utf-8") as fh:
            expected_mapping = json.load(fh)

    sha_override = args.classes4_sha256
    sha_fallback_used = False
    if not args.apk_path and not sha_override and expected_mapping:
        fallback_sha = expected_mapping.get("classes4Sha256")
        if isinstance(fallback_sha, str) and fallback_sha:
            sha_override = fallback_sha
            sha_fallback_used = True

    try:
        mapping, report = discover_mapping_with_report(
            args.decompiled_dir,
            apk_path=args.apk_path,
            classes4_sha256=sha_override,
        )
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    if sha_fallback_used:
        report["sha256Source"] = f"verify-fallback:{args.verify_path}"

    _print_report(mapping, report)

    if report["errors"]:
        return 1

    require_sha = bool(
        args.apk_path
        or sha_override
        or args.output_path
        or args.output_dir
        or args.verify_path
        or args.sync_registry
    )
    validation_errors = validate_mapping(mapping, require_sha256=require_sha)
    if validation_errors:
        print("\nValidation FAILED:")
        for err in validation_errors:
            print(f"  ! {err}")
        return 1

    if expected_mapping is not None:
        diffs = diff_mappings(mapping, expected_mapping)
        if diffs:
            print(f"\nVerification FAILED against {args.verify_path} ({len(diffs)} diffs):")
            for diff in diffs[:40]:
                print(f"  ! {diff}")
            if len(diffs) > 40:
                print(f"  ... and {len(diffs) - 40} more diffs")
            return 1
        print(f"\nVerification PASSED: 100% exact match against {args.verify_path}")

    resolved_output: Path | None = None
    if args.output_path:
        resolved_output = Path(args.output_path)
    elif args.output_dir:
        filename = f"netflix-{mapping['versionName']}-{mapping['versionCode']}.json"
        resolved_output = Path(args.output_dir) / filename

    if resolved_output and not args.dry_run:
        resolved_output.parent.mkdir(parents=True, exist_ok=True)
        resolved_output.write_text(
            json.dumps(mapping, indent=2) + "\n",
            encoding="utf-8",
        )
        print(f"\nWrote mapping profile: {resolved_output}")
    elif resolved_output and args.dry_run:
        print(f"\nDry-run enabled; skipped writing {resolved_output}")

    if args.sync_registry:
        if args.dry_run:
            print("Dry-run enabled; skipped syncing registry")
        else:
            try:
                sync_mod = _load_sync_registry_module()
                sync_kwargs: dict[str, Any] = {}
                if args.output_dir:
                    sync_kwargs["mappings_dir"] = Path(args.output_dir)
                result = sync_mod.sync_registry(**sync_kwargs)
                print(
                    f"Synced registry ({result['profileCount']} profile(s), "
                    f"latest={result['latestVersionName']} ({result['latestVersionCode']}))"
                )
            except Exception as exc:
                print(f"ERROR syncing registry: {exc}", file=sys.stderr)
                return 1

    return 0


if __name__ == "__main__":
    sys.exit(main())
