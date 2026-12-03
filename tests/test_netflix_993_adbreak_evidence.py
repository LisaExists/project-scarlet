from __future__ import annotations

import csv
import os
import unittest
from pathlib import Path

EVIDENCE_DIR = Path(os.environ.get("SCARLET_EVIDENCE_DIR", "analysis-report"))
EXPECTED_DEX_SHA256 = "46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76"
CALLBACK_FQCN = (
    "com.netflix.mediaclient.service.player.streamingplayback.exostreaming"
    ".AdBreakRequestResultCallbackWithSink"
)


def read_tsv(path: Path) -> list[dict[str, str]]:
    with path.open("r", encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream, delimiter="\t"))


class Netflix993AdBreakEvidenceTests(unittest.TestCase):
    """Static evidence contract; these tests do not claim runtime playback behavior."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.dex_fingerprint = EVIDENCE_DIR / "classes4.sha256"
        cls.hierarchy_path = EVIDENCE_DIR / "focused-class-hierarchy.tsv"
        cls.methods_path = EVIDENCE_DIR / "focused-method-index.tsv"
        cls.dex_defs_path = EVIDENCE_DIR / "dex-class-defs" / "relevant-class-defs.tsv"
        cls.duplicates_path = EVIDENCE_DIR / "dex-class-defs" / "duplicate-class-defs.tsv"
        for path in (cls.dex_fingerprint, cls.hierarchy_path, cls.methods_path, cls.dex_defs_path, cls.duplicates_path):
            if not path.is_file():
                raise unittest.SkipTest(
                    f"Missing evidence file: {path}. Set SCARLET_EVIDENCE_DIR to the extracted report directory."
                )
        cls.hierarchy = read_tsv(cls.hierarchy_path)
        cls.methods = read_tsv(cls.methods_path)

    def test_exact_player_dex_fingerprint(self) -> None:
        digest = self.dex_fingerprint.read_text(encoding="utf-8").split()[0]
        self.assertEqual(EXPECTED_DEX_SHA256, digest)

    def test_callback_base_and_interface_are_present(self) -> None:
        rows = [
            row for row in self.hierarchy
            if row["package"] + "." + row["class"] == CALLBACK_FQCN
        ]
        self.assertEqual(1, len(rows))
        self.assertEqual("class", rows[0]["kind"])
        self.assertEqual("InterfaceC0348jOu", rows[0]["implements"])

    def test_three_obfuscated_callback_subclasses_are_present(self) -> None:
        rows = {
            row["class"]: row for row in self.hierarchy
            if row["package"] == "o"
            and row["extends"] == "AdBreakRequestResultCallbackWithSink"
        }
        self.assertEqual({"C0144jDg", "C0267jIq", "C0268jIr"}, set(rows))

    def test_request_builder_has_both_callback_overloads(self) -> None:
        rows = [
            row for row in self.methods
            if row["source_path"] == "o/C0262jIl.java"
            and row["method"] == "d"
            and "AdBreakRequestResultCallbackWithSink" in row["symbols"]
            and "LiveAdBreakPrepJson" in row["calls"]
        ]
        self.assertEqual(2, len(rows))
        calls = " ".join(row["calls"] for row in rows)
        self.assertIn("C0267jIq", calls)
        self.assertIn("C0268jIr", calls)

    def test_no_duplicate_class_definitions_exist_in_apk(self) -> None:
        duplicates = read_tsv(self.duplicates_path)
        self.assertEqual([], duplicates)

    def test_callback_path_classes_are_defined_once_in_classes4(self) -> None:
        rows = read_tsv(self.dex_defs_path)
        definitions = {row["descriptor"]: row for row in rows}
        expected = {
            "Lcom/netflix/mediaclient/service/player/streamingplayback/exostreaming/AdBreakRequestResultCallbackWithSink;":
                "classes4.dex",
            "Lo/jCf;": "classes4.dex",
            "Lo/jIl;": "classes4.dex",
            "Lo/jIq;": "classes4.dex",
            "Lo/jIr;": "classes4.dex",
            "Lo/jDg;": "classes4.dex",
            "Lo/jDd;": "classes4.dex",
            "Lo/jHW;": "classes4.dex",
            "Lo/jPb;": "classes4.dex",
            "Lo/jOu;": "classes4.dex",
            "Lo/jEE;": "classes4.dex",
            "Lo/jEY;": "classes4.dex",
        }
        for descriptor, dex_name in expected.items():
            with self.subTest(descriptor=descriptor):
                self.assertIn(descriptor, definitions)
                self.assertEqual("1", definitions[descriptor]["definition_count"])
                self.assertEqual(dex_name, definitions[descriptor]["dex_files"])

    def test_player_ads_listener_uses_current_interface_name(self) -> None:
        rows = [
            row for row in self.hierarchy
            if row["package"] == "o" and row["class"] == "ngW"
        ]
        self.assertEqual(1, len(rows))
        self.assertIn("InterfaceC1224kaW", rows[0]["implements"])
        self.assertNotIn("InterfaceC1217kaW", rows[0]["implements"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
