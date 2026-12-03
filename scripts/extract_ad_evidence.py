#!/usr/bin/env python3
"""Extract structural metadata from JADX output; do not export APK or source files."""
from __future__ import annotations
import argparse, hashlib, re, zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
CLASS_RE = re.compile(r"^\s*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed|strictfp)\s+)*(?:class|interface|enum|record)\s+([A-Za-z_$][\w$]*)")
METHOD_RE = re.compile(r"^\s*(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp)\s+)+[\w$<>?,.@\[\] ]+\s+([A-Za-z_$][\w$]*)\s*\([^;]*\)\s*(?:throws\s+[\w$., ]+)?\s*\{?\s*$")
TERMS = [
    "InterfaceC1217kaW", "InterfaceC1224kaW", "IAdControl", "IPlaylistControl", "AdBreakUiState",
    "AdInterstitialType", "AdBreakPresentationType", "AdStateAndPlayerAction",
    "PlaylistMap", "PlaylistTimestamp", "AD_BREAK_START", "AD_BREAK_END",
    "AD_BREAK_ENUMERATED_ADS", "onAdBreakStart", "onAdBreakEnd",
    "adImpressionMetadataId", "restrictPlaybackControls", "AdManifest",
    "AdBreak", "adBreak", "OnPauseClicked", "OnPauseButtonClick",
]

def sha256(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()

def apk_facts(apk):
    facts = [f"- APK file: {apk.name}", f"- APK size: {apk.stat().st_size:,} bytes",
             f"- APK SHA-256: {sha256(apk)}"]
    with zipfile.ZipFile(apk) as zf:
        dexes = sorted(n for n in zf.namelist() if re.fullmatch(r"classes(?:\d+)?\.dex", n))
        facts.append(f"- DEX count: {len(dexes)}")
        for name in dexes:
            facts.append(f"  - {name}: {hashlib.sha256(zf.read(name)).hexdigest()}")
    return facts

def manifest_facts(resources):
    manifests = list(resources.rglob("AndroidManifest.xml"))
    if not manifests:
        return ["- JADX AndroidManifest.xml: not found"]
    try:
        root = ET.parse(manifests[0]).getroot()
        return [
            f"- Package: {root.attrib.get('package', 'unknown')}",
            f"- Version name: {root.attrib.get(ANDROID_NS + 'versionName', 'unknown')}",
            f"- Version code: {root.attrib.get(ANDROID_NS + 'versionCode', 'unknown')}",
        ]
    except Exception as exc:
        return [f"- Manifest parse failed: {type(exc).__name__}: {exc}"]

def scan_sources(source_root):
    files = sorted(source_root.rglob("*.java"))
    counts = {term: 0 for term in TERMS}
    refs, implementors, signatures = [], [], []
    for path in files:
        try:
            lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        except OSError:
            continue
        cls, method, package = path.stem, "(class scope)", ""
        for line_no, line in enumerate(lines, 1):
            stripped = line.strip()
            if stripped.startswith("package ") and stripped.endswith(";"):
                package = stripped[len("package "):-1]
            cm = CLASS_RE.match(line)
            if cm:
                cls = cm.group(1)
            mm = METHOD_RE.match(line)
            if mm:
                method = mm.group(1)
            if "implements" in line and ("InterfaceC1217kaW" in line or "InterfaceC1224kaW" in line):
                implementors.append(f"{package}.{cls} ({path.relative_to(source_root)})")
            if path.stem in ("InterfaceC1217kaW", "InterfaceC1224kaW") and mm:
                signatures.append(stripped)
            for term in TERMS:
                n = line.count(term)
                if n:
                    counts[term] += n
                    refs.append((term, package + "." + cls, method, line_no,
                                 path.relative_to(source_root).as_posix()))
    key_terms = {"InterfaceC1217kaW", "InterfaceC1224kaW", "IAdControl", "IPlaylistControl"}
    api_refs = sorted({(term, owner, method, p) for term, owner, method, _, p in refs if term in key_terms})
    return files, counts, refs, sorted(set(implementors)), sorted(set(signatures)), api_refs

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True, type=Path)
    ap.add_argument("--sources", required=True, type=Path)
    ap.add_argument("--resources", required=True, type=Path)
    ap.add_argument("--jadx-version", required=True)
    ap.add_argument("--release-url", required=True)
    ap.add_argument("--out", required=True, type=Path)
    args = ap.parse_args()
    if not args.apk.is_file() or not args.sources.is_dir():
        raise SystemExit("APK or JADX sources directory is missing")
    args.out.mkdir(parents=True, exist_ok=True)
    files, counts, refs, implementors, signatures, api_refs = scan_sources(args.sources)
    report = [
        "# Project Scarlet — Netflix APK static-analysis index", "",
        "This artifact contains derived structural metadata only. It excludes the APK and full decompiled source tree.", "",
        "## Reproducibility", f"- APKMirror release URL: {args.release_url}",
        f"- JADX version: {args.jadx_version}", *apk_facts(args.apk), "",
        "## JADX output", f"- Decompiled Java files: {len(files):,}", "",
        "## Android manifest", *manifest_facts(args.resources), "",
        "## Ad-related symbol frequency", "| Symbol | Occurrences |", "|---|---:|",
    ]
    report += [f"| {term} | {counts[term]} |" for term in TERMS]
    report += ["", "## PlayerAdsListener interface implementors"]
    report += ([f"- {x}" for x in implementors] if implementors else ["- No direct textual implementor declaration found."])
    report += ["", "## Listener interface declared method signatures"]
    report += ([f"- {x}" for x in signatures] if signatures else ["- Interface source/declarations not found."])
    report += ["", "## API reference owners and methods"]
    report += ([f"- {term}: {owner} / {method}() ({p})" for term, owner, method, p in api_refs[:300]]
               if api_refs else ["- No references found."])
    report += [
        "", "## Interpretation constraints",
        "- Textual references establish static symbol relationships, not runtime execution.",
        "- Obfuscated identifiers are retained exactly as JADX emitted them.",
        "- Occurrence counts are search-index counts, not invocation counts.",
        "- Reflection, dynamic dispatch, native code and unresolved output may be absent.",
        "- No hook is recommended by this index alone.", "",
    ]
    (args.out / "report.md").write_text("\n".join(report), encoding="utf-8")
    with (args.out / "symbol-references.tsv").open("w", encoding="utf-8") as f:
        f.write("symbol\tclass\tmethod\tline\tsource_path\n")
        for term, owner, method, line_no, p in sorted(refs):
            f.write(f"{term}\t{owner}\t{method}\t{line_no}\t{p}\n")
    (args.out / "interface-methods.txt").write_text("\n".join(signatures) + ("\n" if signatures else ""), encoding="utf-8")

if __name__ == "__main__":
    main()
