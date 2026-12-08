#!/usr/bin/env python3
"""Sync Netflix mapping JSON files into mappings/index.json and NetflixBuildRegistry.java.

Scans mappings/netflix-*.json, validates every Schema v1 profile with
update_netflix_mappings.validate_mapping, sorts profiles descending by
(versionCode, versionName) so the newest Netflix build is always first
(getDefaultBuiltInProfile()), and regenerates:

  1. mappings/index.json
  2. The generated section between // BEGIN GENERATED BUILT-IN PROFILES and
     // END GENERATED BUILT-IN PROFILES in NetflixBuildRegistry.java

Supports --check mode for CI and unit tests (exits 0 if in sync, 1 if stale).
"""

from __future__ import annotations

import argparse
import difflib
import importlib.util
import json
from pathlib import Path
import re
import sys
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_MAPPINGS_DIR = REPO_ROOT / "mappings"
DEFAULT_INDEX_PATH = DEFAULT_MAPPINGS_DIR / "index.json"
DEFAULT_REGISTRY_JAVA_PATH = (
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

BEGIN_MARKER = "// BEGIN GENERATED BUILT-IN PROFILES"
END_MARKER = "// END GENERATED BUILT-IN PROFILES"

ROLE_ORDER: tuple[str, ...] = (
    "accent",
    "accent_pressed",
    "background_black",
    "background",
    "nav_bar",
    "surface_low",
    "surface",
    "surface_high",
    "border",
    "text_primary",
    "text_secondary",
    "text_muted",
)

ROLE_TO_JAVA_CONST: dict[str, str] = {
    "accent": "NetflixMappingProfile.ROLE_ACCENT",
    "accent_pressed": "NetflixMappingProfile.ROLE_ACCENT_PRESSED",
    "background_black": "NetflixMappingProfile.ROLE_BACKGROUND_BLACK",
    "background": "NetflixMappingProfile.ROLE_BACKGROUND",
    "nav_bar": "NetflixMappingProfile.ROLE_NAV_BAR",
    "surface_low": "NetflixMappingProfile.ROLE_SURFACE_LOW",
    "surface": "NetflixMappingProfile.ROLE_SURFACE",
    "surface_high": "NetflixMappingProfile.ROLE_SURFACE_HIGH",
    "border": "NetflixMappingProfile.ROLE_BORDER",
    "text_primary": "NetflixMappingProfile.ROLE_TEXT_PRIMARY",
    "text_secondary": "NetflixMappingProfile.ROLE_TEXT_SECONDARY",
    "text_muted": "NetflixMappingProfile.ROLE_TEXT_MUTED",
}

SYMBOL_KEY_TO_JAVA_CONST: dict[str, str] = {
    # Adblock & probes
    "vodAdBlockerClass": "NetflixMappingProfile.SYM_VOD_AD_BLOCKER_CLASS",
    "vodAdBlockerMethod": "NetflixMappingProfile.SYM_VOD_AD_BLOCKER_METHOD",
    "vodAdSegmentClass": "NetflixMappingProfile.SYM_VOD_AD_SEGMENT_CLASS",
    "vodAdPlaygraphClass": "NetflixMappingProfile.SYM_VOD_AD_PLAYGRAPH_CLASS",
    "pauseAdEventClass": "NetflixMappingProfile.SYM_PAUSE_AD_EVENT_CLASS",
    "pauseAdMetadataClass": "NetflixMappingProfile.SYM_PAUSE_AD_METADATA_CLASS",
    "adBreakCallbackClass": "NetflixMappingProfile.SYM_AD_BREAK_CALLBACK_CLASS",
    "adPlaygraphBrokerClass": "NetflixMappingProfile.SYM_AD_PLAYGRAPH_BROKER_CLASS",
    # Hawkins resolvers
    "hawkinsColorClass": "NetflixMappingProfile.SYM_HAWKINS_COLOR_CLASS",
    "hawkinsColorMethod": "NetflixMappingProfile.SYM_HAWKINS_COLOR_METHOD",
    "hawkinsColorMapClass": "NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_CLASS",
    "hawkinsColorMapMethod": "NetflixMappingProfile.SYM_HAWKINS_COLOR_MAP_METHOD",
    "hawkinsViewColorClass": "NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_CLASS",
    "hawkinsViewColorMethodSingle": "NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE",
    "hawkinsViewColorMethodMulti": "NetflixMappingProfile.SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI",
    "hawkinsDimenClass": "NetflixMappingProfile.SYM_HAWKINS_DIMEN_CLASS",
    "hawkinsDimenComposeMethod": "NetflixMappingProfile.SYM_HAWKINS_DIMEN_COMPOSE_METHOD",
    "hawkinsDimenViewMethod": "NetflixMappingProfile.SYM_HAWKINS_DIMEN_VIEW_METHOD",
    "hawkinsTypographyClass": "NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_CLASS",
    "hawkinsTypographyMethod": "NetflixMappingProfile.SYM_HAWKINS_TYPOGRAPHY_METHOD",
    "hawkinsViewTypographyClass": "NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS",
    "hawkinsViewTypographyMethod": "NetflixMappingProfile.SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD",
    # Compose TextStyle & Snapshot state
    "composeTextStyleClass": "NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_CLASS",
    "composeTextStyleSpanField": "NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD",
    "composeTextStyleParaField": "NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_PARA_FIELD",
    "composeTextStyleCopyMethod": "NetflixMappingProfile.SYM_COMPOSE_TEXT_STYLE_COPY_METHOD",
    "composeFontWeightClass": "NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_CLASS",
    "composeFontWeightValueField": "NetflixMappingProfile.SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD",
    "composeFontFamilyClass": "NetflixMappingProfile.SYM_COMPOSE_FONT_FAMILY_CLASS",
    "composeTextUnitClass": "NetflixMappingProfile.SYM_COMPOSE_TEXT_UNIT_CLASS",
    "composeSnapshotFactoryClass": "NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS",
    "composeSnapshotFactoryMethod": "NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD",
    "composeSnapshotStateClass": "NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_CLASS",
    "composeSnapshotStateMethod": "NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_METHOD",
    "composeSnapshotStateSetMethod": "NetflixMappingProfile.SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD",
    # Compose shapes, borders, and spacing
    "composeCornerClass": "NetflixMappingProfile.SYM_COMPOSE_CORNER_CLASS",
    "composeCornerMethod": "NetflixMappingProfile.SYM_COMPOSE_CORNER_METHOD",
    "composeCornerDpField": "NetflixMappingProfile.SYM_COMPOSE_CORNER_DP_FIELD",
    "composeShapeFactoryClass": "NetflixMappingProfile.SYM_COMPOSE_SHAPE_FACTORY_CLASS",
    "composeBorderNodeClass": "NetflixMappingProfile.SYM_COMPOSE_BORDER_NODE_CLASS",
    "composeBorderModClass": "NetflixMappingProfile.SYM_COMPOSE_BORDER_MOD_CLASS",
    "composeBorderStrokeFactoryClass": "NetflixMappingProfile.SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS",
    "composeSpacedByClass": "NetflixMappingProfile.SYM_COMPOSE_SPACED_BY_CLASS",
    "composePaddingElementClass": "NetflixMappingProfile.SYM_COMPOSE_PADDING_ELEMENT_CLASS",
    "composePaddingValuesClass": "NetflixMappingProfile.SYM_COMPOSE_PADDING_VALUES_CLASS",
    # Epoxy & Android Views
    "epoxySpacingDecoratorClass": "NetflixMappingProfile.SYM_EPOXY_SPACING_DECORATOR_CLASS",
    "viewOutlineHelperClass": "NetflixMappingProfile.SYM_VIEW_OUTLINE_HELPER_CLASS",
    "viewOutlineProviderClass": "NetflixMappingProfile.SYM_VIEW_OUTLINE_PROVIDER_CLASS",
    "viewOutlineRadiusField": "NetflixMappingProfile.SYM_VIEW_OUTLINE_RADIUS_FIELD",
    "viewOutlineTopOnlyField": "NetflixMappingProfile.SYM_VIEW_OUTLINE_TOP_ONLY_FIELD",
    "viewOutlineBottomOnlyField": "NetflixMappingProfile.SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD",
    "netflixButtonOutlineClass": "NetflixMappingProfile.SYM_NETFLIX_BUTTON_OUTLINE_CLASS",
    "netflixButtonViewClass": "NetflixMappingProfile.SYM_NETFLIX_BUTTON_VIEW_CLASS",
    "netflixButtonAttrsClass": "NetflixMappingProfile.SYM_NETFLIX_BUTTON_ATTRS_CLASS",
    "netflixButtonDrawableClass": "NetflixMappingProfile.SYM_NETFLIX_BUTTON_DRAWABLE_CLASS",
    "netflixCardOutlineClass": "NetflixMappingProfile.SYM_NETFLIX_CARD_OUTLINE_CLASS",
    "netflixImageBorderClass": "NetflixMappingProfile.SYM_NETFLIX_IMAGE_BORDER_CLASS",
    "netflixTextViewClass": "NetflixMappingProfile.SYM_NETFLIX_TEXT_VIEW_CLASS",
    # Player & letterboxing
    "playerActivityClass": "NetflixMappingProfile.SYM_PLAYER_ACTIVITY_CLASS",
    "playerOverlayHostClass": "NetflixMappingProfile.SYM_PLAYER_OVERLAY_HOST_CLASS",
    "playerAuxHostClass": "NetflixMappingProfile.SYM_PLAYER_AUX_HOST_CLASS",
    "playerVideoSurfaceClass": "NetflixMappingProfile.SYM_PLAYER_VIDEO_SURFACE_CLASS",
    "playerVideoCanvasClass": "NetflixMappingProfile.SYM_PLAYER_VIDEO_CANVAS_CLASS",
    # UI Declutter
    "deppElementBaseClass": "NetflixMappingProfile.SYM_DEPP_ELEMENT_BASE_CLASS",
    "deppElementTypeMethod": "NetflixMappingProfile.SYM_DEPP_ELEMENT_TYPE_METHOD",
    "deppElementDataMethod": "NetflixMappingProfile.SYM_DEPP_ELEMENT_DATA_METHOD",
    "deppContainerInterface": "NetflixMappingProfile.SYM_DEPP_CONTAINER_INTERFACE",
    "deppContainerChildrenMethod": "NetflixMappingProfile.SYM_DEPP_CONTAINER_CHILDREN_METHOD",
    "deppFilterRegistryClass": "NetflixMappingProfile.SYM_DEPP_FILTER_REGISTRY_CLASS",
    "deppFilterSkipMethod": "NetflixMappingProfile.SYM_DEPP_FILTER_SKIP_METHOD",
    "pinotSectionDataClass": "NetflixMappingProfile.SYM_PINOT_SECTION_DATA_CLASS",
    "pinotSectionLoggingField": "NetflixMappingProfile.SYM_PINOT_SECTION_LOGGING_FIELD",
    "pinotLoggingFeatureField": "NetflixMappingProfile.SYM_PINOT_LOGGING_FEATURE_FIELD",
    "billboardBgControllerClass": "NetflixMappingProfile.SYM_BILLBOARD_BG_CONTROLLER_CLASS",
    "billboardUiBgClass": "NetflixMappingProfile.SYM_BILLBOARD_UI_BG_CLASS",
    "bottomTabGamesClass": "NetflixMappingProfile.SYM_BOTTOM_TAB_GAMES_CLASS",
    "bottomTabClipsClass": "NetflixMappingProfile.SYM_BOTTOM_TAB_CLIPS_CLASS",
    "bottomTabUpNextClass": "NetflixMappingProfile.SYM_BOTTOM_TAB_UP_NEXT_CLASS",
    "bottomTabVisibleMethod": "NetflixMappingProfile.SYM_BOTTOM_TAB_VISIBLE_METHOD",
    "contentBarBuilderClass": "NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_CLASS",
    "contentBarBuilderMethod": "NetflixMappingProfile.SYM_CONTENT_BAR_BUILDER_METHOD",
    "momentsFeaturesClass": "NetflixMappingProfile.SYM_MOMENTS_FEATURES_CLASS",
    "momentsFeaturesEnabledMethod": "NetflixMappingProfile.SYM_MOMENTS_FEATURES_ENABLED_METHOD",
    "playerFeatureFlagsBuilderClass": "NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS",
    "playerFeatureFlagsBuilderMethod": "NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD",
    "playerFeatureFlagsClass": "NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_CLASS",
    "playerFeatureFlagsMomentsField": "NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD",
    "playerFeatureFlagsAdsMomentsField": "NetflixMappingProfile.SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD",
    # Player QoL Compose state & event classes
    "playerUiStateClass": "NetflixMappingProfile.SYM_PLAYER_UI_STATE_CLASS",
    "playerTopBarStateClass": "NetflixMappingProfile.SYM_PLAYER_TOP_BAR_STATE_CLASS",
    "playerThumbsInputClass": "NetflixMappingProfile.SYM_PLAYER_THUMBS_INPUT_CLASS",
    "playerContentAdvisoryStateClass": "NetflixMappingProfile.SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS",
    "playerBrightnessSliderStateClass": "NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS",
    "playerBrightnessChangedEventClass": "NetflixMappingProfile.SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS",
    "playerStartedEventClass": "NetflixMappingProfile.SYM_PLAYER_STARTED_EVENT_CLASS",
    "playerSvodExperienceClass": "NetflixMappingProfile.SYM_PLAYER_SVOD_EXPERIENCE_CLASS",
    "playerInterrupterExperienceClass": "NetflixMappingProfile.SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS",
    "playerNextEpisodeSeamlessClass": "NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS",
    "playerSkipCreditsClickEventClass": "NetflixMappingProfile.SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS",
    "playerContinueWatchingClickEventClass": "NetflixMappingProfile.SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS",
    "playerNextEpisodeClickEventClass": "NetflixMappingProfile.SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS",
    "playerWatchCreditsClickEventClass": "NetflixMappingProfile.SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS",
}


def _load_update_module() -> Any:
    """Import sibling tools/update_netflix_mappings.py cleanly without relying on sys.path."""
    existing = sys.modules.get("update_netflix_mappings")
    if existing is not None and hasattr(existing, "validate_mapping"):
        return existing
    module_path = Path(__file__).resolve().with_name("update_netflix_mappings.py")
    spec = importlib.util.spec_from_file_location("update_netflix_mappings", module_path)
    if spec is None or spec.loader is None:
        raise ImportError(f"Could not load update_netflix_mappings from {module_path}")
    module = importlib.util.module_from_spec(spec)
    sys.modules["update_netflix_mappings"] = module
    spec.loader.exec_module(module)
    return module


def _java_string_literal(value: str) -> str:
    escaped = (
        value.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")
    )
    return f'"{escaped}"'


def _profile_method_suffix(version_name: str, version_code: int) -> str:
    sanitized = re.sub(r"[^A-Za-z0-9]+", "_", version_name).strip("_")
    if not sanitized:
        sanitized = "Unknown"
    return f"Netflix_{sanitized}_{version_code}"


def load_validated_profiles(mappings_dir: str | Path) -> list[tuple[Path, dict[str, Any]]]:
    """Scan mappings/netflix-*.json, validate every profile, and sort newest first."""
    directory = Path(mappings_dir)
    if not directory.is_dir():
        raise FileNotFoundError(f"Mappings directory not found: {directory}")

    update_mod = _load_update_module()
    candidate_paths = sorted(directory.glob("netflix-*.json"))
    if not candidate_paths:
        raise ValueError(f"No netflix-*.json mapping files found in {directory}")

    loaded: list[tuple[Path, dict[str, Any]]] = []
    seen_hashes: dict[str, str] = {}
    for path in candidate_paths:
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise ValueError(f"Failed to parse {path.name}: {exc}") from exc

        errors = update_mod.validate_mapping(data, require_sha256=True)
        if errors:
            details = "; ".join(errors)
            raise ValueError(f"Invalid mapping file {path.name}: {details}")

        sha256 = str(data["classes4Sha256"]).lower()
        if sha256 in seen_hashes:
            raise ValueError(
                f"Duplicate classes4Sha256 {sha256} in {path.name} and {seen_hashes[sha256]}"
            )
        seen_hashes[sha256] = path.name
        loaded.append((path, data))

    def _version_sort_key(item: tuple[Path, dict[str, Any]]) -> tuple[tuple[int, ...], int, str]:
        vname = str(item[1]["versionName"])
        nums = tuple(int(part) for part in re.findall(r"\d+", vname))
        return (nums, int(item[1]["versionCode"]), vname)

    loaded.sort(key=_version_sort_key, reverse=True)
    return loaded


def build_index_document(profiles: list[tuple[Path, dict[str, Any]]]) -> dict[str, Any]:
    """Build canonical mappings/index.json payload from sorted profiles."""
    if not profiles:
        raise ValueError("Cannot build index from empty profile list")

    _, latest = profiles[0]
    entries: list[dict[str, Any]] = []
    for path, mapping in profiles:
        entries.append(
            {
                "versionName": mapping["versionName"],
                "versionCode": int(mapping["versionCode"]),
                "classes4Sha256": mapping["classes4Sha256"],
                "file": path.name,
                "symbolCount": len(mapping["symbols"]),
                "colorCount": len(mapping["resources"]["colors"]),
            }
        )

    return {
        "schemaVersion": 1,
        "latestVersionName": latest["versionName"],
        "latestVersionCode": int(latest["versionCode"]),
        "latestClasses4Sha256": latest["classes4Sha256"],
        "profiles": entries,
    }


def render_index_json(profiles: list[tuple[Path, dict[str, Any]]]) -> str:
    """Render formatted mappings/index.json text."""
    return json.dumps(build_index_document(profiles), indent=2) + "\n"


def render_generated_java_block(profiles: list[tuple[Path, dict[str, Any]]]) -> str:
    """Render the Java source placed strictly between the GENERATED markers."""
    update_mod = _load_update_module()
    ordered_symbol_keys: tuple[str, ...] = tuple(update_mod.ALL_KNOWN_SYMBOL_KEYS)

    lines: list[str] = []
    lines.append("    private static List<NetflixMappingProfile> buildBuiltInProfiles() {")
    lines.append(f"        List<NetflixMappingProfile> profiles = new ArrayList<>({len(profiles)});")
    for _, mapping in profiles:
        suffix = _profile_method_suffix(mapping["versionName"], int(mapping["versionCode"]))
        lines.append(f"        profiles.add(build{suffix}Profile());")
    lines.append("        return Collections.unmodifiableList(profiles);")
    lines.append("    }")

    for path, mapping in profiles:
        vname = str(mapping["versionName"])
        vcode = int(mapping["versionCode"])
        sha256 = str(mapping["classes4Sha256"])
        player_root_id = str(mapping["resources"]["playerRootViewId"]).lower()
        suffix = _profile_method_suffix(vname, vcode)

        lines.append("")
        lines.append(f"    // Generated from mappings/{path.name}")
        lines.append(f"    private static NetflixMappingProfile build{suffix}Profile() {{")
        lines.append("        Map<String, String> symbols = new LinkedHashMap<>();")

        symbols: dict[str, str] = mapping["symbols"]
        emitted_keys: set[str] = set()
        for key in ordered_symbol_keys:
            if key in symbols:
                emitted_keys.add(key)
                key_expr = SYMBOL_KEY_TO_JAVA_CONST.get(key, _java_string_literal(key))
                lines.append(
                    f"        symbols.put({key_expr}, {_java_string_literal(symbols[key])});"
                )
        for key in sorted(symbols.keys()):
            if key not in emitted_keys:
                key_expr = SYMBOL_KEY_TO_JAVA_CONST.get(key, _java_string_literal(key))
                lines.append(
                    f"        symbols.put({key_expr}, {_java_string_literal(symbols[key])});"
                )

        lines.append("")
        lines.append(f"        Map<Integer, String> colors = build{suffix}ColorRoles();")
        lines.append("")
        lines.append("        return new NetflixMappingProfile(")
        lines.append("                NetflixMappingProfile.CURRENT_SCHEMA_VERSION,")
        lines.append(f"                {_java_string_literal(vname)},")
        lines.append(f"                {vcode}L,")
        lines.append(f"                {_java_string_literal(sha256)},")
        lines.append("                symbols,")
        lines.append(f"                {player_root_id},")
        lines.append("                colors,")
        lines.append("                true")
        lines.append("        );")
        lines.append("    }")

        lines.append("")
        lines.append(f"    private static Map<Integer, String> build{suffix}ColorRoles() {{")
        lines.append("        Map<Integer, String> colors = new LinkedHashMap<>();")

        by_role: dict[str, list[str]] = {}
        for cid, role in mapping["resources"]["colors"].items():
            by_role.setdefault(str(role), []).append(str(cid).lower())

        roles_to_emit = [r for r in ROLE_ORDER if r in by_role] + [
            r for r in sorted(by_role.keys()) if r not in ROLE_ORDER
        ]
        for role in roles_to_emit:
            ids = sorted(by_role[role], key=lambda item: int(item, 16))
            role_expr = ROLE_TO_JAVA_CONST.get(role, _java_string_literal(role))
            lines.append(f"        putColors(colors, {role_expr},")
            chunk_size = 6
            for idx in range(0, len(ids), chunk_size):
                chunk = ids[idx : idx + chunk_size]
                is_last = idx + chunk_size >= len(ids)
                suffix_comma = "" if is_last else ","
                lines.append("                " + ", ".join(chunk) + suffix_comma)
            lines.append("        );")

        lines.append("        return colors;")
        lines.append("    }")

    return "\n".join(lines) + "\n"


def splice_registry_java(existing_source: str, generated_block: str) -> str:
    """Replace the content strictly between BEGIN_MARKER and END_MARKER."""
    pattern = re.compile(
        r"(^[ \t]*"
        + re.escape(BEGIN_MARKER)
        + r"[ \t]*\n)(.*?)(^[ \t]*"
        + re.escape(END_MARKER)
        + r"[ \t]*$)",
        re.MULTILINE | re.DOTALL,
    )
    matches = list(pattern.finditer(existing_source))
    if len(matches) != 1:
        raise ValueError(
            f"Expected exactly one {BEGIN_MARKER} ... {END_MARKER} block in "
            f"NetflixBuildRegistry.java, found {len(matches)}"
        )
    match = matches[0]
    return (
        existing_source[: match.start(2)]
        + generated_block
        + existing_source[match.end(2) :]
    )


def _format_diff(path: Path, current: str, expected: str, max_lines: int = 80) -> str:
    diff_lines = list(
        difflib.unified_diff(
            current.splitlines(keepends=True),
            expected.splitlines(keepends=True),
            fromfile=f"{path} (current)",
            tofile=f"{path} (expected)",
            n=2,
        )
    )
    if len(diff_lines) > max_lines:
        return "".join(diff_lines[:max_lines]) + f"... ({len(diff_lines) - max_lines} more diff lines)\n"
    return "".join(diff_lines)


def sync_registry(
    *,
    mappings_dir: str | Path = DEFAULT_MAPPINGS_DIR,
    index_path: str | Path | None = None,
    registry_java_path: str | Path = DEFAULT_REGISTRY_JAVA_PATH,
    check: bool = False,
) -> dict[str, Any]:
    """Synchronize mappings/index.json and NetflixBuildRegistry.java from mappings/netflix-*.json.

    When check=True, makes no file writes and returns ``inSync=False`` plus diffs if stale.
    """
    m_dir = Path(mappings_dir)
    idx_path = Path(index_path) if index_path is not None else (m_dir / "index.json")
    java_path = Path(registry_java_path)

    if not java_path.is_file():
        raise FileNotFoundError(f"NetflixBuildRegistry.java not found: {java_path}")

    profiles = load_validated_profiles(m_dir)
    expected_index = render_index_json(profiles)

    current_java = java_path.read_text(encoding="utf-8")
    generated_block = render_generated_java_block(profiles)
    expected_java = splice_registry_java(current_java, generated_block)

    current_index = idx_path.read_text(encoding="utf-8") if idx_path.is_file() else ""
    index_changed = current_index != expected_index
    java_changed = current_java != expected_java

    diffs: dict[str, str] = {}
    if index_changed:
        diffs[str(idx_path)] = _format_diff(idx_path, current_index, expected_index)
    if java_changed:
        diffs[str(java_path)] = _format_diff(java_path, current_java, expected_java)

    if not check:
        if index_changed or not idx_path.is_file():
            idx_path.parent.mkdir(parents=True, exist_ok=True)
            idx_path.write_text(expected_index, encoding="utf-8")
        if java_changed:
            java_path.write_text(expected_java, encoding="utf-8")

    return {
        "profileCount": len(profiles),
        "latestVersionName": profiles[0][1]["versionName"],
        "latestVersionCode": int(profiles[0][1]["versionCode"]),
        "latestClasses4Sha256": profiles[0][1]["classes4Sha256"],
        "indexPath": str(idx_path),
        "registryJavaPath": str(java_path),
        "indexChanged": index_changed,
        "javaChanged": java_changed,
        "inSync": not (index_changed or java_changed),
        "diffs": diffs,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Sync mappings/netflix-*.json into mappings/index.json and "
            "NetflixBuildRegistry.java."
        )
    )
    parser.add_argument(
        "--mappings-dir",
        default=str(DEFAULT_MAPPINGS_DIR),
        help="Directory containing netflix-*.json mapping profiles (default: mappings/)",
    )
    parser.add_argument(
        "--index",
        default=None,
        help="Output path for index.json (default: <mappings-dir>/index.json)",
    )
    parser.add_argument(
        "--registry-java",
        default=str(DEFAULT_REGISTRY_JAVA_PATH),
        help="Path to NetflixBuildRegistry.java",
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="Verify index.json and NetflixBuildRegistry.java are in sync without writing",
    )
    args = parser.parse_args(argv)

    try:
        result = sync_registry(
            mappings_dir=args.mappings_dir,
            index_path=args.index,
            registry_java_path=args.registry_java,
            check=args.check,
        )
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    if args.check:
        if result["inSync"]:
            print(
                f"Registry is in sync: {result['profileCount']} profile(s), "
                f"latest={result['latestVersionName']} ({result['latestVersionCode']}, "
                f"{result['latestClasses4Sha256'][:12]})"
            )
            return 0
        print("Registry is OUT OF SYNC! Run: python3 tools/sync_netflix_registry.py", file=sys.stderr)
        for path_str, diff_text in result["diffs"].items():
            print(f"\n--- Stale file: {path_str} ---", file=sys.stderr)
            print(diff_text, file=sys.stderr)
        return 1

    status_bits: list[str] = []
    status_bits.append("index.json updated" if result["indexChanged"] else "index.json unchanged")
    status_bits.append(
        "NetflixBuildRegistry.java updated"
        if result["javaChanged"]
        else "NetflixBuildRegistry.java unchanged"
    )
    print(
        f"Synced {result['profileCount']} Netflix profile(s) "
        f"[latest={result['latestVersionName']} ({result['latestVersionCode']})]: "
        + ", ".join(status_bits)
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
