#!/usr/bin/env python3
"""Unit and workflow-contract tests for tools/generate_release_notes.py."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT / "tools") not in sys.path:
    sys.path.insert(0, str(REPO_ROOT / "tools"))

import generate_release_notes as grn  # noqa: E402


class ReleaseVersionAndNotesTests(unittest.TestCase):
    def test_resolve_version_normalizes_and_derives_code(self) -> None:
        self.assertEqual(("1.0.0", 10000, "v1.0.0"), grn.resolve_version("1.0.0"))
        self.assertEqual(("1.2.3", 10203, "v1.2.3"), grn.resolve_version("v1.2.3"))
        self.assertEqual(
            ("1.0.0-dev", 10000, "v1.0.0-dev"),
            grn.resolve_version("1.0.0-dev"),
        )
        self.assertEqual(
            ("2.4.1-beta.2", 20401, "v2.4.1-beta.2"),
            grn.resolve_version("V2.4.1-beta.2"),
        )
        self.assertEqual(
            ("1.0.0", 10500, "v1.0.0"),
            grn.resolve_version("1.0.0", "10500"),
        )

    def test_resolve_version_rejects_invalid_inputs(self) -> None:
        for bad in ("", "latest", "1.0", "../1.0.0", "1.0.0;rm -rf /", "0.0.0"):
            with self.subTest(bad_version=bad):
                with self.assertRaises(ValueError):
                    grn.resolve_version(bad)

        for bad_code in ("abc", "0", "-5", "9999999999"):
            with self.subTest(bad_code=bad_code):
                with self.assertRaises(ValueError):
                    grn.resolve_version("1.0.0", bad_code)

    def test_classify_commit_categorizes_added_fixed_removed_changed_mappings_maintenance(
        self,
    ) -> None:
        cases = (
            ("feat(player): hide thumbs rating buttons", "added", "**player**: Hide thumbs rating buttons"),
            ("Add Hide Player Thumbs & Rating toggle", "added", "Add Hide Player Thumbs & Rating toggle"),
            ("fix: prevent live preview resurrection on relaunch", "fixed", "Prevent live preview resurrection on relaunch"),
            ("Fix cold-start black screen in SimpleVideoView", "fixed", "Fix cold-start black screen in SimpleVideoView"),
            ("remove: drop legacy accessibility poller", "removed", "Drop legacy accessibility poller"),
            ("Remove decompiled Netflix sources from repo", "removed", "Remove decompiled Netflix sources from repo"),
            ("Point mapping updater to github.com/lisaexists/project-scarlet", "mappings", "Point mapping updater to github.com/lisaexists/project-scarlet"),
            ("Update Netflix 9.94.0 mappings for build 74897", "mappings", "Update Netflix 9.94.0 mappings for build 74897"),
            ("Rewrite README for readability", "maintenance", "Rewrite README for readability"),
            ("docs: update installation guide", "maintenance", "Update installation guide"),
            ("Use native Netflix 9.94.0 Compose hooks in QoL engine", "changed", "Use native Netflix 9.94.0 Compose hooks in QoL engine"),
        )
        for subject, expected_cat, expected_text in cases:
            with self.subTest(subject=subject):
                cat, text = grn.classify_commit(subject)
                self.assertEqual(expected_cat, cat)
                self.assertEqual(expected_text, text)

    def test_load_supported_netflix_builds_from_repo_index(self) -> None:
        builds = grn.load_supported_netflix_builds(REPO_ROOT / "mappings" / "index.json")
        self.assertTrue(any("9.94.0" in b and "74897" in b for b in builds), builds)
        self.assertTrue(any("9.93.0" in b and "74889" in b for b in builds), builds)

    def test_extract_changelog_section(self) -> None:
        sample = (
            "# Changelog\n\n"
            "## [1.1.0] - 2026-12-10\n"
            "- Brand new highlight.\n\n"
            "## [1.0.0] - 2026-12-03\n"
            "- First stable release.\n"
            "- Verified on Netflix 9.94.0.\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            changelog = Path(tmp) / "CHANGELOG.md"
            changelog.write_text(sample, encoding="utf-8")
            section = grn.extract_changelog_section(changelog, "1.0.0")
            self.assertIn("First stable release.", section)
            self.assertIn("Verified on Netflix 9.94.0.", section)
            self.assertNotIn("Brand new highlight.", section)

    def test_render_release_notes_formats_all_sections_cleanly(self) -> None:
        notes = grn.render_release_notes(
            version_name="1.0.0",
            version_code=10000,
            tag="v1.0.0",
            commits=[
                ("aaaa111", "Add Hide Player Thumbs & Rating"),
                ("bbbb222", "Fix cold-start black screen"),
                ("cccc333", "Remove legacy TextView polling"),
                ("dddd444", "Use native Compose QoL hooks"),
                ("eeee555", "Update Netflix 9.94.0 mappings"),
                ("ffff666", "Rewrite README for readability"),
            ],
            supported_builds=["Netflix `9.94.0` (builds `74897`, `74816`)"],
            repo="LisaExists/project-scarlet",
            commit_sha="1234567890abcdef1234567890abcdef12345678",
            previous_tag="v0.9.0",
            apk_name="project-scarlet-v1.0.0.apk",
            apk_sha256="abcdef0123456789",
            summary="First stable release for Netflix 9.94.0.",
            prerelease=False,
        )
        for expected in (
            "## Project Scarlet v1.0.0",
            "First stable release for Netflix 9.94.0.",
            "**Version:** `v1.0.0` (versionCode `10000`)",
            "Netflix `9.94.0` (builds `74897`, `74816`)",
            "`project-scarlet-v1.0.0.apk`",
            "`abcdef0123456789`",
            "https://github.com/LisaExists/project-scarlet/compare/v0.9.0...v1.0.0",
            "### ✨ Added",
            "- Add Hide Player Thumbs & Rating (`aaaa111`)",
            "### 🐛 Fixed",
            "- Fix cold-start black screen (`bbbb222`)",
            "### 🗑️ Removed",
            "- Remove legacy TextView polling (`cccc333`)",
            "### 🔄 Changed & Improved",
            "- Use native Compose QoL hooks (`dddd444`)",
            "### 🗂️ Netflix Mappings & Compatibility",
            "- Update Netflix 9.94.0 mappings (`eeee555`)",
            "Maintenance, Tests &amp; Docs (1)",
        ):
            self.assertIn(expected, notes)

    def test_workflows_and_gradle_wire_version_and_release_notes(self) -> None:
        build_gradle = (REPO_ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("scarletVersionName", build_gradle)
        self.assertIn("scarletVersionCode", build_gradle)
        self.assertIn("SCARLET_VERSION_NAME", build_gradle)

        android_yml = (
            REPO_ROOT / ".github" / "workflows" / "android-build.yml"
        ).read_text(encoding="utf-8")
        for snippet in (
            "APP_VERSION_NAME:",
            "version_name:",
            "tools/generate_release_notes.py resolve-version",
            "tools/generate_release_notes.py generate",
            "-PscarletVersionName=",
            "-PscarletVersionCode=",
        ):
            self.assertIn(snippet, android_yml)

        release_yml = (
            REPO_ROOT / ".github" / "workflows" / "release.yml"
        ).read_text(encoding="utf-8")
        for snippet in (
            'tags:\n      - "v*.*.*"',
            "workflow_dispatch:",
            "fetch-depth: 0",
            "tools/generate_release_notes.py resolve-version",
            "tools/generate_release_notes.py generate",
            "-PscarletVersionName=",
            "-PscarletVersionCode=",
            "gh release create",
        ):
            self.assertIn(snippet, release_yml)


if __name__ == "__main__":
    unittest.main(verbosity=2)
