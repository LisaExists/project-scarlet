#!/usr/bin/env python3
"""Version resolver and categorized GitHub release-notes generator for Project Scarlet.

Supports two subcommands:
  1. ``resolve-version`` — validates/normalizes an app version string (e.g. ``1.0.0`` or
     ``v1.2.3-beta.1``), derives ``versionCode`` (``major*10000 + minor*100 + patch``) when
     not explicitly overridden, and optionally writes outputs to ``$GITHUB_OUTPUT``.
  2. ``generate`` — inspects git commits since the previous release tag, reads supported
     Netflix builds from ``mappings/index.json`` (and optional curated entries from
     ``CHANGELOG.md``), and emits structured Markdown release notes grouped into Added,
     Fixed, Removed, Changed & Improved, Netflix Mappings, and Maintenance.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from collections import OrderedDict
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Sequence, Tuple

SEMVER_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)(?:[-+][0-9A-Za-z.-]+)?$")
STABLE_TAG_RE = re.compile(r"^v\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.-]+)?$")
CONVENTIONAL_RE = re.compile(
    r"^(?P<type>[A-Za-z]+)(?:\((?P<scope>[^)]+)\))?(?P<breaking>!)?:\s*(?P<desc>.+)$"
)

CATEGORY_ORDER = (
    ("added", "✨ Added"),
    ("fixed", "🐛 Fixed"),
    ("removed", "🗑️ Removed"),
    ("changed", "🔄 Changed & Improved"),
    ("mappings", "🗂️ Netflix Mappings & Compatibility"),
)


def normalize_version_name(raw: str) -> str:
    """Strip whitespace and any leading 'v'/'V', validating semantic version format."""
    cleaned = (raw or "").strip()
    if cleaned.startswith(("v", "V")):
        cleaned = cleaned[1:]
    if not cleaned or not SEMVER_RE.match(cleaned):
        raise ValueError(
            f"Invalid version '{raw}'. Expected semantic version like '1.0.0' or '1.2.0-beta.1'."
        )
    return cleaned


def derive_version_code(version_name: str) -> int:
    """Derive a monotonically increasing Android versionCode from X.Y.Z."""
    normalized = normalize_version_name(version_name)
    match = SEMVER_RE.match(normalized)
    assert match is not None
    major, minor, patch = int(match.group(1)), int(match.group(2)), int(match.group(3))
    code = major * 10000 + minor * 100 + patch
    if code <= 0:
        raise ValueError(
            f"Derived versionCode for '{version_name}' is {code}; pass --version-code explicitly."
        )
    return code


def resolve_version(raw_version: str, raw_code: str = "") -> Tuple[str, int, str]:
    """Return ``(version_name, version_code, git_tag)``."""
    version_name = normalize_version_name(raw_version)
    code_str = (raw_code or "").strip()
    if code_str:
        try:
            version_code = int(code_str)
        except ValueError as exc:
            raise ValueError(f"Invalid versionCode '{raw_code}': must be a positive integer.") from exc
        if version_code <= 0 or version_code > 2_100_000_000:
            raise ValueError(
                f"Invalid versionCode '{version_code}': must be between 1 and 2100000000."
            )
    else:
        version_code = derive_version_code(version_name)
    return version_name, version_code, f"v{version_name}"


def _clean_description(desc: str, scope: Optional[str] = None) -> str:
    text = desc.strip()
    if text:
        text = text[0].upper() + text[1:]
    if scope:
        return f"**{scope.strip()}**: {text}"
    return text


def classify_commit(subject: str) -> Tuple[str, str]:
    """Classify a git commit subject into a release-notes category and formatted text.

    Returns ``(category_key, formatted_subject)`` where ``category_key`` is one of:
    ``added``, ``fixed``, ``removed``, ``changed``, ``mappings``, or ``maintenance``.
    """
    raw = (subject or "").strip()
    if not raw:
        return "maintenance", ""

    conv = CONVENTIONAL_RE.match(raw)
    if conv:
        ctype = conv.group("type").lower()
        scope = conv.group("scope")
        desc = conv.group("desc").strip()
        formatted = _clean_description(desc, scope)
        if ctype in ("remove", "removed", "deprecate"):
            return "removed", formatted
        if ctype in ("fix", "bugfix", "hotfix"):
            return "fixed", formatted
        if ctype in ("feat", "feature", "add"):
            return "added", formatted
        if ctype in ("chore", "ci", "docs", "doc", "test", "tests", "style", "build"):
            return "maintenance", formatted
        if ctype in ("mapping", "mappings"):
            return "mappings", formatted
        return "changed", formatted

    lower = raw.lower()
    first_word = lower.split()[0].rstrip(":,;-") if lower.split() else ""
    formatted = _clean_description(raw)

    # Explicit removal commits
    if first_word in ("remove", "removed", "drop", "dropped", "delete", "deleted", "strip", "deprecate"):
        return "removed", formatted

    # Explicit bug/crash fixes
    if first_word in ("fix", "fixed", "resolve", "resolved", "prevent", "patch", "repair"):
        return "fixed", formatted
    if any(
        needle in lower
        for needle in (
            "black screen",
            "crash",
            "compile error",
            "persistence fix",
            "hotfix",
            "bugfix",
        )
    ):
        return "fixed", formatted

    # Explicit feature additions
    if first_word in ("add", "added", "implement", "implemented", "introduce", "introduced", "support", "create"):
        return "added", formatted

    # Netflix mapping & compatibility updates
    if any(
        needle in lower
        for needle in (
            "mapping",
            "mappings",
            "netflixbuildregistry",
            "sync_netflix_registry",
            "classes4.dex",
        )
    ):
        return "mappings", formatted

    # Docs / CI / tests / repo housekeeping
    if (
        first_word in ("docs", "doc", "test", "tests", "ci", "chore")
        or any(
            needle in lower
            for needle in (
                "readme",
                "github workflow",
                "contract test",
                "unit test",
                "gitignore",
                "documentation",
            )
        )
    ):
        return "maintenance", formatted

    return "changed", formatted


def load_supported_netflix_builds(index_path: Path) -> List[str]:
    """Read supported Netflix versions grouped by versionName from ``mappings/index.json``."""
    if not index_path.is_file():
        return []
    try:
        data = json.loads(index_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return []
    profiles = data.get("profiles")
    if not isinstance(profiles, list):
        return []

    grouped: "OrderedDict[str, List[str]]" = OrderedDict()
    for entry in profiles:
        if not isinstance(entry, dict):
            continue
        ver = str(entry.get("versionName", "")).strip()
        code = entry.get("versionCode")
        if not ver:
            continue
        bucket = grouped.setdefault(ver, [])
        if code is not None:
            code_str = str(code)
            if code_str not in bucket:
                bucket.append(code_str)

    result: List[str] = []
    for ver, codes in grouped.items():
        if not codes:
            result.append(f"Netflix `{ver}`")
        elif len(codes) == 1:
            result.append(f"Netflix `{ver}` (build `{codes[0]}`)")
        else:
            joined = ", ".join(f"`{c}`" for c in codes)
            result.append(f"Netflix `{ver}` (builds {joined})")
    return result


def extract_changelog_section(changelog_path: Path, version_name: str) -> str:
    """Return curated notes for ``version_name`` from ``CHANGELOG.md`` if present."""
    if not changelog_path.is_file():
        return ""
    lines = changelog_path.read_text(encoding="utf-8").splitlines()
    target_re = re.compile(
        rf"^##\s+\[?v?{re.escape(version_name)}\]?(?:\s|$|-)", re.IGNORECASE
    )
    collecting = False
    collected: List[str] = []
    for line in lines:
        if line.startswith("## "):
            if collecting:
                break
            if target_re.match(line):
                collecting = True
            continue
        if collecting:
            collected.append(line)
    return "\n".join(collected).strip()


def _run_git(args: Sequence[str], cwd: Path) -> str:
    proc = subprocess.run(
        ["git", *args],
        cwd=str(cwd),
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return ""
    return proc.stdout.strip()


def find_previous_tag(
    cwd: Path,
    current_tag: str = "",
    include_dev_tags: bool = False,
) -> Optional[str]:
    """Find the most recent tag reachable from HEAD (preferring ``v*.*.*`` tags)."""
    raw = _run_git(["tag", "--merged", "HEAD", "--sort=-creatordate"], cwd)
    if not raw:
        return None
    tags = [line.strip() for line in raw.splitlines() if line.strip() and line.strip() != current_tag]
    for tag in tags:
        if STABLE_TAG_RE.match(tag):
            return tag
    if include_dev_tags:
        for tag in tags:
            if tag.startswith("dev-build-"):
                return tag
    return None


def collect_commits(
    cwd: Path,
    previous_tag: Optional[str],
    max_fallback_commits: Optional[int] = None,
) -> List[Tuple[str, str]]:
    """Collect ``(short_sha, subject)`` pairs since ``previous_tag`` (or all commits)."""
    cmd = ["log", "--no-merges", "--format=%h%x1f%s%x1e"]
    if previous_tag:
        cmd.append(f"{previous_tag}..HEAD")
    else:
        if max_fallback_commits is not None and max_fallback_commits > 0:
            cmd.extend(["-n", str(max_fallback_commits)])
        cmd.append("HEAD")
    output = _run_git(cmd, cwd)
    if not output:
        return []
    commits: List[Tuple[str, str]] = []
    for record in output.split("\x1e"):
        record = record.strip()
        if not record or "\x1f" not in record:
            continue
        short_sha, subject = record.split("\x1f", 1)
        subject = subject.strip()
        if subject:
            commits.append((short_sha.strip(), subject))
    return commits


def render_release_notes(
    *,
    version_name: str,
    version_code: int,
    tag: str,
    commits: Iterable[Tuple[str, str]],
    supported_builds: Sequence[str] = (),
    repo: str = "",
    commit_sha: str = "",
    previous_tag: Optional[str] = None,
    apk_name: str = "",
    apk_sha256: str = "",
    summary: str = "",
    curated_highlights: str = "",
    prerelease: bool = False,
) -> str:
    """Render categorized Markdown release notes."""
    lines: List[str] = []

    heading_suffix = " (Pre-release)" if prerelease else ""
    lines.append(f"## Project Scarlet v{version_name}{heading_suffix}")
    lines.append("")

    if summary.strip():
        lines.append(summary.strip())
        lines.append("")

    # Release info block
    lines.append("### Release Info")
    lines.append(f"- **Version:** `v{version_name}` (versionCode `{version_code}`)")
    if supported_builds:
        lines.append(f"- **Verified Netflix Builds:** {', '.join(supported_builds)}")
    if apk_name:
        lines.append(f"- **APK:** `{apk_name}`")
    if apk_sha256:
        lines.append(f"- **SHA-256:** `{apk_sha256}`")
    if commit_sha:
        short = commit_sha[:8]
        if repo:
            lines.append(f"- **Commit:** [`{short}`](https://github.com/{repo}/commit/{commit_sha})")
        else:
            lines.append(f"- **Commit:** `{short}`")
    if repo and previous_tag and tag:
        lines.append(
            f"- **Full Changelog:** [`{previous_tag}...{tag}`]"
            f"(https://github.com/{repo}/compare/{previous_tag}...{tag})"
        )
    lines.append("")

    if curated_highlights.strip():
        lines.append("### Highlights")
        lines.append(curated_highlights.strip())
        lines.append("")

    buckets: Dict[str, List[str]] = {
        "added": [],
        "fixed": [],
        "removed": [],
        "changed": [],
        "mappings": [],
        "maintenance": [],
    }
    seen: set[str] = set()
    for short_sha, subject in commits:
        category, formatted = classify_commit(subject)
        if not formatted:
            continue
        dedupe_key = formatted.lower()
        if dedupe_key in seen:
            continue
        seen.add(dedupe_key)
        sha_suffix = f" (`{short_sha}`)" if short_sha else ""
        buckets[category].append(f"- {formatted}{sha_suffix}")

    any_user_facing = False
    for key, title in CATEGORY_ORDER:
        items = buckets[key]
        if not items:
            continue
        any_user_facing = True
        lines.append(f"### {title}")
        lines.extend(items)
        lines.append("")

    if not any_user_facing and not buckets["maintenance"] and not curated_highlights.strip():
        lines.append("### What Changed")
        lines.append("- Maintenance build with no new commits since the previous release.")
        lines.append("")

    if buckets["maintenance"]:
        count = len(buckets["maintenance"])
        lines.append("<details>")
        lines.append(f"<summary><strong>🔧 Maintenance, Tests &amp; Docs ({count})</strong></summary>")
        lines.append("")
        lines.extend(buckets["maintenance"])
        lines.append("")
        lines.append("</details>")
        lines.append("")

    lines.append("### Installing / Upgrading")
    lines.append(
        "1. Install the attached APK over your existing Project Scarlet installation.\n"
        "2. Confirm **Project Scarlet** is enabled in **LSPosed / Vector** with **only Netflix** (`com.netflix.mediaclient`) selected in Scope.\n"
        "3. Force-stop and reopen Netflix to apply changes."
    )
    lines.append("")

    return "\n".join(lines)


def _cmd_resolve_version(args: argparse.Namespace) -> int:
    version_name, version_code, tag = resolve_version(args.version, args.version_code)
    pairs = (
        ("version_name", version_name),
        ("version_code", str(version_code)),
        ("tag", tag),
    )
    for key, value in pairs:
        print(f"{key}={value}")
    if args.github_output:
        out_path = Path(args.github_output)
        with out_path.open("a", encoding="utf-8") as fh:
            for key, value in pairs:
                fh.write(f"{key}={value}\n")
    return 0


def _cmd_generate(args: argparse.Namespace) -> int:
    repo_root = Path(args.repo_root).resolve()
    version_name, version_code, default_tag = resolve_version(
        args.version, args.version_code or ""
    )
    tag = (args.tag or default_tag).strip()
    previous_tag = (args.previous_tag or "").strip() or find_previous_tag(
        repo_root,
        current_tag=tag,
        include_dev_tags=args.prerelease,
    )
    commit_sha = (args.commit or "").strip() or _run_git(["rev-parse", "HEAD"], repo_root)
    commits = collect_commits(
        repo_root,
        previous_tag=previous_tag,
        max_fallback_commits=15 if args.prerelease and not previous_tag else None,
    )
    supported_builds = load_supported_netflix_builds(repo_root / args.mappings_index)
    curated_highlights = extract_changelog_section(repo_root / args.changelog, version_name)

    notes = render_release_notes(
        version_name=version_name,
        version_code=version_code,
        tag=tag,
        commits=commits,
        supported_builds=supported_builds,
        repo=(args.repo or "").strip(),
        commit_sha=commit_sha,
        previous_tag=previous_tag,
        apk_name=(args.apk_name or "").strip(),
        apk_sha256=(args.apk_sha256 or "").strip(),
        summary=args.summary or "",
        curated_highlights=curated_highlights,
        prerelease=bool(args.prerelease),
    )
    if args.output:
        out_path = Path(args.output)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(notes, encoding="utf-8")
    else:
        sys.stdout.write(notes)
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Project Scarlet release version & notes tool.")
    sub = parser.add_subparsers(dest="command", required=True)

    p_ver = sub.add_parser("resolve-version", help="Validate and resolve app versionName/versionCode.")
    p_ver.add_argument("--version", required=True, help="Semantic version (e.g. 1.0.0 or v1.0.0-dev).")
    p_ver.add_argument("--version-code", default="", help="Optional integer versionCode override.")
    p_ver.add_argument("--github-output", default="", help="Optional path to $GITHUB_OUTPUT file.")
    p_ver.set_defaults(func=_cmd_resolve_version)

    p_gen = sub.add_parser("generate", help="Generate categorized Markdown release notes.")
    p_gen.add_argument("--version", required=True, help="Release version (e.g. 1.0.0 or v1.0.0).")
    p_gen.add_argument("--version-code", default="", help="Optional integer versionCode.")
    p_gen.add_argument("--tag", default="", help="Git tag for this release (defaults to v<version>).")
    p_gen.add_argument("--previous-tag", default="", help="Previous tag to diff commits against.")
    p_gen.add_argument("--repo", default="", help="GitHub repository slug (owner/name).")
    p_gen.add_argument("--commit", default="", help="Full commit SHA.")
    p_gen.add_argument("--apk-name", default="", help="Published APK filename.")
    p_gen.add_argument("--apk-sha256", default="", help="SHA-256 checksum of the APK.")
    p_gen.add_argument("--summary", default="", help="Optional highlight blurb shown at the top.")
    p_gen.add_argument("--prerelease", action="store_true", help="Format notes as a pre-release.")
    p_gen.add_argument("--repo-root", default=".", help="Path to git repository root.")
    p_gen.add_argument("--mappings-index", default="mappings/index.json", help="Path to mappings/index.json.")
    p_gen.add_argument("--changelog", default="CHANGELOG.md", help="Optional path to CHANGELOG.md.")
    p_gen.add_argument("--output", default="", help="Write Markdown notes to this file instead of stdout.")
    p_gen.set_defaults(func=_cmd_generate)

    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
