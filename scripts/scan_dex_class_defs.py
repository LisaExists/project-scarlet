#!/usr/bin/env python3
"""Report duplicate and ad-break-relevant class definitions across APK DEX files."""
from __future__ import annotations

import argparse
import csv
import struct
import zipfile
from collections import defaultdict
from pathlib import Path

RELEVANT = (
    "AdBreakRequestResultCallbackWithSink",
    "InterfaceC0348jOu",
    "InterfaceC0354jPb",
    "jIl", "jIq", "jIr", "jDg", "jDd", "jHW", "jPb", "jOu", "jCf", "jEE", "jEY",
    "C0262jIl", "C0267jIq", "C0268jIr", "C0144jDg", "C0141jDd",
)

def uleb128(data: bytes, offset: int) -> tuple[int, int]:
    value = 0
    shift = 0
    while True:
        if offset >= len(data) or shift > 35:
            raise ValueError("invalid ULEB128")
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift
        if (byte & 0x80) == 0:
            return value, offset
        shift += 7

def read_string(data: bytes, string_data_off: int) -> str:
    _, pos = uleb128(data, string_data_off)
    end = data.find(b"\0", pos)
    if end < 0:
        raise ValueError("unterminated DEX string")
    return data[pos:end].decode("utf-8", errors="replace")

def class_descriptors(data: bytes) -> list[str]:
    if len(data) < 0x70 or data[:4] != b"dex\n":
        raise ValueError("not a DEX file")
    string_size, string_off = struct.unpack_from("<II", data, 0x38)
    type_size, type_off = struct.unpack_from("<II", data, 0x40)
    class_size, class_off = struct.unpack_from("<II", data, 0x60)
    if string_off + string_size * 4 > len(data):
        raise ValueError("string_ids out of bounds")
    if type_off + type_size * 4 > len(data):
        raise ValueError("type_ids out of bounds")
    if class_off + class_size * 32 > len(data):
        raise ValueError("class_defs out of bounds")

    string_offsets = struct.unpack_from(f"<{string_size}I", data, string_off) if string_size else ()
    type_descriptor_ids = struct.unpack_from(f"<{type_size}I", data, type_off) if type_size else ()
    type_descriptors = []
    for string_idx in type_descriptor_ids:
        if string_idx >= string_size:
            raise ValueError("descriptor string index out of range")
        type_descriptors.append(read_string(data, string_offsets[string_idx]))

    out = []
    for i in range(class_size):
        class_idx = struct.unpack_from("<I", data, class_off + i * 32)[0]
        if class_idx >= len(type_descriptors):
            raise ValueError("class type index out of range")
        out.append(type_descriptors[class_idx])
    return out

def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    args = ap.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    definitions: dict[str, list[str]] = defaultdict(list)
    dex_summaries = []
    with zipfile.ZipFile(args.apk) as apk:
        dex_names = sorted(
            name for name in apk.namelist()
            if name == "classes.dex" or
            (name.startswith("classes") and name.endswith(".dex") and name[7:-4].isdigit())
        )
        for dex_name in dex_names:
            data = apk.read(dex_name)
            descriptors = class_descriptors(data)
            dex_summaries.append((dex_name, len(data), len(descriptors)))
            for descriptor in descriptors:
                definitions[descriptor].append(dex_name)

    duplicates = [(name, dexes) for name, dexes in definitions.items() if len(dexes) > 1]
    relevant = [
        (name, dexes) for name, dexes in definitions.items()
        if any(token in name for token in RELEVANT)
    ]
    with (args.out / "dex-summary.tsv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter="\t")
        w.writerow(["dex", "bytes", "defined_class_count"])
        w.writerows(dex_summaries)
    with (args.out / "duplicate-class-defs.tsv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter="\t")
        w.writerow(["descriptor", "definition_count", "dex_files"])
        for name, dexes in sorted(duplicates):
            w.writerow([name, len(dexes), ";".join(dexes)])
    with (args.out / "relevant-class-defs.tsv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter="\t")
        w.writerow(["descriptor", "definition_count", "dex_files"])
        for name, dexes in sorted(relevant):
            w.writerow([name, len(dexes), ";".join(dexes)])
    report = [
        "# DEX class-definition scan", "",
        f"- DEX files scanned: {len(dex_summaries)}",
        f"- Total class definitions: {sum(x[2] for x in dex_summaries):,}",
        f"- Duplicate descriptors: {len(duplicates):,}", "",
        "Duplicate descriptors are based on class_def items, not string-table references.",
        "This identifies duplicate definitions in the APK container; it does not by itself prove which definition a runtime ClassLoader resolves.",
        "", "## DEX summary",
    ]
    report.extend(f"- {name}: {count:,} definitions, {size:,} bytes" for name, size, count in dex_summaries)
    report.extend(["", "## Ad-break and request-path class definitions"])
    report.extend(
        f"- {name} — {', '.join(dexes)}"
        for name, dexes in sorted(relevant)
    )
    (args.out / "README.md").write_text("\n".join(report) + "\n", encoding="utf-8")

if __name__ == "__main__":
    main()
