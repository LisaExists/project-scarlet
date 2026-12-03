#!/usr/bin/env python3
"""Create a compact method/call-reference index from selected JADX sources."""
from __future__ import annotations
import argparse, csv, re
from collections import Counter
from pathlib import Path

TOKENS = [
    "IAdControl", "IPlaylistControl", "AdStateAndPlayerAction",
    "AdBreakUiState", "AdInterstitialType", "AdBreakPresentationType",
    "PlaylistMap", "PlaylistTimestamp", "AdBreakRequestResultCallbackWithSink",
    "AD_BREAK_START", "AD_BREAK_END", "AD_BREAK_ENUMERATED_ADS",
    "adImpressionMetadataId", "restrictPlaybackControls", "UxIndication",
    "onAdBreakStart", "onAdBreakEnd", "AdBreak", "adBreak",
    "onBind", "onStartCommand", "IBinder", "IInterface", "ServiceConnection",
    "bindService", "unbindService", "PLAY_PREFETCH_LIVE_ADS",
    "PLAY_ADBREAK_HYDRATION", "prefetchLiveAds", "adbreakhydration",
    "NetworkRequestType",
]
CONTROL_WORDS = {"if","for","while","switch","catch","synchronized","return","new","super","this","throw","assert","try","do","else"}
CLASS_RE = re.compile(r"^\s*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed|strictfp)\s+)*(class|interface|enum|record)\s+([A-Za-z_$][\w$]*)(?:\s*<[^;{]+>)?(?:\s+extends\s+([^{]+?))?(?:\s+implements\s+([^{]+?))?\s*\{?\s*$")
METHOD_RE = re.compile(r"^\s*(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp)\s+)+(.+?)\s+([A-Za-z_$][\w$]*)\s*\((.*)\)\s*(?:throws\s+[\w$., ]+)?\s*(\{)?\s*$")
CALL_RE = re.compile(r"\b([A-Za-z_$][\w$]*)\s*\(")
PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)\s*;")

def strip_literals(line):
    line = re.sub(r'"(?:\\.|[^"\\])*"', '""', line)
    return re.sub(r"'(?:\\.|[^'\\])*'", "''", line)

def method_end(lines, start):
    balance, opened = 0, False
    for i in range(start, len(lines)):
        clean = strip_literals(lines[i]).split("//", 1)[0]
        if "{" in clean:
            opened = True
        balance += clean.count("{") - clean.count("}")
        if opened and balance <= 0:
            return i
    return min(start + 80, len(lines) - 1)

def parse_methods(path, root):
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    package, owner = "", path.stem
    class_rows, methods = [], []
    i = 0
    while i < len(lines):
        line = lines[i]
        pm = PACKAGE_RE.match(line)
        if pm:
            package = pm.group(1)
        cm = CLASS_RE.match(line)
        if cm:
            kind, cname, parent, interfaces = cm.groups()
            owner = cname
            class_rows.append({
                "package": package, "class": owner, "kind": kind,
                "extends": (parent or "").strip(),
                "implements": (interfaces or "").strip(),
                "source_path": path.relative_to(root).as_posix(), "line": i + 1,
            })
        mm = METHOD_RE.match(line)
        if mm and not line.lstrip().startswith(("return ", "throw ", "new ")):
            return_type, name, params, has_brace = mm.groups()
            if name in CONTROL_WORDS or return_type.strip().endswith("="):
                i += 1
                continue
            sig = f"{return_type.strip()} {name}({params.strip()})"
            body_start = i
            if not has_brace:
                nxt = i + 1
                while nxt < min(i + 4, len(lines)) and "{" not in lines[nxt] and ";" not in lines[nxt]:
                    nxt += 1
                if nxt < len(lines) and "{" in lines[nxt]:
                    body_start = nxt
            end = method_end(lines, body_start) if (has_brace or body_start != i) else min(i + 1, len(lines) - 1)
            body = "\n".join(lines[i:end + 1])
            counts = Counter({token: body.count(token) for token in TOKENS if body.count(token)})
            if counts:
                calls = sorted({c for c in CALL_RE.findall(body) if c not in CONTROL_WORDS and c != name})
                methods.append({
                    "package": package, "class": owner, "method": name,
                    "signature": sig, "source_path": path.relative_to(root).as_posix(),
                    "start_line": i + 1, "end_line": end + 1,
                    "symbols": ";".join(f"{k}:{v}" for k, v in sorted(counts.items())),
                    "calls": ";".join(calls[:60]),
                })
            i = max(i, end)
        i += 1
    return class_rows, methods

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sources", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    args = ap.parse_args()
    if not args.sources.is_dir():
        raise SystemExit("JADX sources directory does not exist")
    args.out.mkdir(parents=True, exist_ok=True)
    class_rows, method_rows = [], []
    java_files = sorted(args.sources.rglob("*.java"))
    for path in java_files:
        try:
            c, m = parse_methods(path, args.sources)
        except OSError:
            continue
        class_rows.extend(c)
        method_rows.extend(m)
    for name, rows, fields in [
        ("focused-class-hierarchy.tsv", class_rows, ["package","class","kind","extends","implements","source_path","line"]),
        ("focused-method-index.tsv", method_rows, ["package","class","method","signature","source_path","start_line","end_line","symbols","calls"]),
    ]:
        with (args.out / name).open("w", encoding="utf-8", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=fields, delimiter="\t")
            writer.writeheader()
            writer.writerows(rows)
    summary = [
        "# Focused player/ad method index", "",
        f"- Java source files scanned: {len(java_files):,}",
        f"- Class/interface declarations found: {len(class_rows):,}",
        f"- Methods containing relevant ad/playlist symbols: {len(method_rows):,}", "",
        "This index contains signatures, symbol counts, and call identifiers only.",
        "It does not reproduce method bodies or establish runtime execution.", "",
    ]
    for row in method_rows:
        summary.append(
            f"- \`{row['package']}.{row['class']}.{row['method']}\` "
            f"({row['source_path']}:{row['start_line']}) "
            f"symbols=[{row['symbols']}] calls=[{row['calls']}]"
        )
    (args.out / "focused-method-index.md").write_text("\n".join(summary) + "\n", encoding="utf-8")

if __name__ == "__main__":
    main()
