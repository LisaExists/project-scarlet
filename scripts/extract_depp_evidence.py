#!/usr/bin/env python3
"""Extract bounded evidence for the current Netflix DEPP/Pinot element pipeline."""
from __future__ import annotations

import argparse
import re
from pathlib import Path

CLASS_RE = re.compile(
    r"^\s*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed)\s+)*"
    r"(?:class|interface|enum|record)\s+([A-Za-z_$][\w$]*)"
)
PACKAGE_RE = re.compile(r"^\s*package\s+([\w.$]+)\s*;")
METHOD_RE = re.compile(
    r"^\s*(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp)\s+)*"
    r"(?P<return>[\w.$<>?,@ \[\]]+?)\s+(?P<name>[A-Za-z_$][\w$]*)\s*"
    r"\((?P<params>[^;]*)\)\s*(?:throws\s+[\w$., ]+)?\s*\{?\s*$"
)
INTERESTING = re.compile(
    r"(?i)(depp|pinot|skip|filter|section|games|new&hot|billboard|element|children|page)"
)
MAX_METHOD_LINES = 90


def method_block(lines: list[str], start: int) -> list[str]:
    out: list[str] = []
    depth = 0
    opened = False
    for line in lines[start:]:
        out.append(line)
        depth += line.count("{") - line.count("}")
        if "{" in line:
            opened = True
        if opened and depth <= 0:
            break
        if len(out) >= MAX_METHOD_LINES:
            out.append("// [truncated at 90 lines]")
            break
    return out


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sources", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    if not args.sources.is_dir():
        raise SystemExit(f"JADX source directory does not exist: {args.sources}")
    args.out.mkdir(parents=True, exist_ok=True)

    files = sorted(args.sources.rglob("*.java"))
    class_rows: list[tuple[str, str, str, str]] = []
    candidates: list[tuple[str, str, str, str, list[str]]] = []
    for path in files:
        try:
            lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        except OSError:
            continue
        package = ""
        current_class = path.stem
        for i, line in enumerate(lines):
            package_match = PACKAGE_RE.match(line)
            if package_match:
                package = package_match.group(1)
            class_match = CLASS_RE.match(line)
            if class_match:
                current_class = class_match.group(1)
                if re.search(r"\blEN(?:<|\b)", line):
                    class_rows.append((
                        package, current_class, path.relative_to(args.sources).as_posix(), line.strip()
                    ))
            method_match = METHOD_RE.match(line)
            if not method_match:
                continue
            params = method_match.group("params")
            return_type = method_match.group("return").strip()
            if "lEN" not in params and "lEN" not in return_type:
                continue
            block = method_block(lines, i)
            relevance = "\n".join(x for x in block if INTERESTING.search(x))
            score = (
                ("boolean" in return_type) * 4
                + ("lEN" in params) * 2
                + bool(INTERESTING.search(method_match.group("name"))) * 3
                + bool(INTERESTING.search(relevance)) * 2
            )
            signature = f"{return_type} {method_match.group('name')}({params.strip()})"
            candidates.append((
                package, current_class, path.relative_to(args.sources).as_posix(),
                f"line {i + 1}; score={score}; {signature}", block
            ))

    class_rows = sorted(set(class_rows))
    candidates.sort(key=lambda row: (
        -int(re.search(r"score=(\d+)", row[3]).group(1)),
        row[0], row[1], row[3]
    ))
    with (args.out / "depp-class-hierarchy.tsv").open("w", encoding="utf-8") as stream:
        stream.write("package\tclass\tsource_path\tdeclaration\n")
        for row in class_rows:
            stream.write("\t".join(row) + "\n")

    report = [
        "# DEPP / Pinot target evidence", "",
        f"- JADX Java files scanned: {len(files):,}",
        f"- Class declarations involving lEN/Pinot container interfaces: {len(class_rows):,}",
        f"- Methods mentioning lEN in parameters or return type: {len(candidates):,}",
        "",
        "## Candidate methods (higher structural relevance first)", "",
        "A candidate is not a hook target until its implementation and callers establish the required semantics.",
    ]
    for package, clazz, source, summary, block in candidates[:160]:
        report.extend(["", f"### {package}.{clazz} — {source} ({summary})", "", "~~~java", *block, "~~~"])
    (args.out / "depp-evidence.md").write_text("\n".join(report) + "\n", encoding="utf-8")

    selected = args.out / "selected-java"
    selected.mkdir(parents=True, exist_ok=True)
    # Keep every file containing a method whose signature exposes lEN, even when the
    # interface/class declaration itself has no obfuscated type in its header.
    names = {Path(row[2]).name for row in class_rows}
    names.update(Path(row[2]).name for row in candidates)
    for path in files:
        if path.name not in names:
            continue
        target = selected / path.relative_to(args.sources)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(path.read_bytes())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
