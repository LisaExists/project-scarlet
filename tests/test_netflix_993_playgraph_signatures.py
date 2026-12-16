from __future__ import annotations

import os
import re
import unittest
from pathlib import Path

SOURCES = Path(os.environ.get(
    "SCARLET_DECOMPILED_SOURCES",
    "decompiled/netflix-9.93.0/sources/p000o",
))
PROBE = Path("app/src/main/java/dev/projectscarlet/hooks/AdPlaygraphProbe.java")


class AdPlaygraphSignatureTests(unittest.TestCase):
    """Static contract between AdPlaygraphProbe and decompiled 9.93.0 sources.

    These tests do not claim runtime behavior; they only guard against the
    probe drifting from the signatures it was written against.
    """

    @classmethod
    def setUpClass(cls) -> None:
        cls.broker_path = SOURCES / "jHP.java"
        cls.break_path = SOURCES / "jHA.java"
        for path in (cls.broker_path, cls.break_path, PROBE):
            if not path.is_file():
                raise unittest.SkipTest(f"missing {path}; set SCARLET_DECOMPILED_SOURCES")
        cls.broker = cls.broker_path.read_text(encoding="utf-8")
        cls.brk = cls.break_path.read_text(encoding="utf-8")
        cls.probe = PROBE.read_text(encoding="utf-8")

    def test_broker_self_identifies(self) -> None:
        self.assertIn('new a("AdsPlaygraphBroker")', self.broker)

    def test_hooked_broker_methods_exist_with_expected_signatures(self) -> None:
        expected = [
            r"public final void c\(long j, List list\)",
            r"public final void b\(long j, ArrayList arrayList\)",
            r"public final void b\(int i, long j, long j2\)",
            r"public final void e\(long j, long j2\)",
        ]
        for pattern in expected:
            with self.subTest(pattern=pattern):
                self.assertRegex(self.broker, pattern)

    def test_probe_uses_live_broker_class_and_signature_only_resolution(self) -> None:
        self.assertIn("runtimeBrokerClass", self.probe)
        self.assertIn("findUniqueVoidMethod(broker, long.class, List.class)", self.probe)
        self.assertNotIn('findVoidMethod(broker, "c"', self.probe)
        self.assertNotIn('findVoidMethod(broker, "b"', self.probe)
        self.assertNotIn('findVoidMethod(broker, "e"', self.probe)

    def test_break_fields_used_by_probe_exist(self) -> None:
        expected = {
            "m": "public final long m;",
            "d": "public final AdBreakPresentationType d;",
            "c": "public List c;",
            "g": "public boolean g;",
            "p": "public boolean p;",
            "l": "public final boolean l;",
        }
        for name, declaration in expected.items():
            with self.subTest(field=name):
                self.assertIn(declaration, self.brk)

    def test_skip_marks_break_consumed(self) -> None:
        self.assertRegex(self.broker, r"jha\.p = true;")

    def test_probe_is_passive(self) -> None:
        # Every intercept must return chain.proceed() unchanged.
        intercepts = self.probe.count(".intercept(")
        proceeds = len(re.findall(r"return chain\.proceed\(\);", self.probe))
        self.assertEqual(intercepts, proceeds)
        self.assertNotIn("chain.proceed(", self.probe.replace("return chain.proceed();", ""))

    def test_probe_logs_no_sensitive_fields(self) -> None:
        for forbidden in ("auditPingUrl", "adBreakToken", "playbackContextId", "getUrl"):
            self.assertNotIn(forbidden, self.probe)


if __name__ == "__main__":
    unittest.main(verbosity=2)
