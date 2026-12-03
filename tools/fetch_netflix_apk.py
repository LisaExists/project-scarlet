#!/usr/bin/env python3
"""Fetch and normalize a Netflix base APK (com.netflix.mediaclient) for Project Scarlet.

Supports five documented, non-bypass sources:
  - auto        : Selects google-play when GOOGLE_PLAY_EMAIL + GOOGLE_PLAY_AAS_TOKEN are set, else aurora
  - aurora      : Aurora Store token dispenser + EFF apkeep (google-play)
  - google-play : User-supplied Google Play email + AAS token + EFF apkeep
  - direct-url  : Direct HTTP(S) download of a Netflix .apk/.xapk/.apks bundle
  - local       : Normalize a local .apk, .xapk, .apks, .zip, or split-APK directory

Never implements CAPTCHA solving or anti-bot bypasses; if an upstream endpoint
returns HTTP non-200, a rate limit, or an interstitial challenge, fails closed
with a clear actionable error message.
"""

from __future__ import annotations

import argparse
from collections.abc import Mapping
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from typing import Any
import urllib.error
import urllib.request
import zipfile

PACKAGE_NAME = "com.netflix.mediaclient"
DEFAULT_DISPENSER_URL = "https://auroraoss.com/api/auth"
DEFAULT_USER_AGENT = "ProjectScarlet-Updater/1.0 (+https://github.com/lisaexists/project-scarlet)"
REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_INDEX_PATH = REPO_ROOT / "mappings" / "index.json"

# Standard arm64 Android device profile metadata expected by Aurora Store dispensers.
AURORA_DEVICE_PROPERTIES: dict[str, str] = {
    "UserReadableName": "Google Pixel 7",
    "Build.HARDWARE": "cheetah",
    "Build.RADIO": "unknown",
    "Build.BOOTLOADER": "unknown",
    "Build.FINGERPRINT": "google/cheetah/cheetah:14/AP2A.240805.005/12025142:user/release-keys",
    "Build.BRAND": "google",
    "Build.DEVICE": "cheetah",
    "Build.VERSION.SDK_INT": "34",
    "Build.VERSION.RELEASE": "14",
    "Build.MODEL": "Pixel 7",
    "Build.MANUFACTURER": "Google",
    "Build.PRODUCT": "cheetah",
    "Build.ID": "AP2A.240805.005",
    "Platforms": "arm64-v8a,armeabi-v7a,armeabi",
    "Locales": "en_US",
    "GSF.version": "242632037",
    "Vending.version": "84162400",
    "Vending.versionString": "41.6.24-31 [0] [PR] 644985200",
}

CHALLENGE_MARKERS: tuple[str, ...] = (
    "<html",
    "<!doctype html",
    "cf-browser-verification",
    "just a moment...",
    "attention required! | cloudflare",
    "captcha",
    "challenge-platform",
)


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while True:
            chunk = fh.read(65536)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def _sha256_zip_entry(zf: zipfile.ZipFile, entry_name: str) -> str | None:
    try:
        info = zf.getinfo(entry_name)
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


def _is_base_netflix_apk_zip(zf: zipfile.ZipFile) -> bool:
    names = set(zf.namelist())
    return "classes4.dex" in names and "AndroidManifest.xml" in names


def _is_base_netflix_apk_file(path: Path) -> bool:
    if not path.is_file():
        return False
    try:
        with zipfile.ZipFile(path, "r") as zf:
            return _is_base_netflix_apk_zip(zf)
    except (zipfile.BadZipFile, OSError):
        return False


def _rank_nested_apk_name(name: str) -> tuple[int, str]:
    lower = Path(name).name.lower()
    if lower == "base.apk":
        return (0, lower)
    if lower == f"{PACKAGE_NAME}.apk":
        return (1, lower)
    if "base" in lower and not lower.startswith(("config.", "split_config.")):
        return (2, lower)
    if not lower.startswith(("config.", "split_config.")):
        return (3, lower)
    return (4, lower)


def _copy_to_dest(src: Path, dest: Path) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if src.resolve() == dest.resolve():
        return dest
    tmp_fd, tmp_name = tempfile.mkstemp(prefix=".netflix-base-", suffix=".tmp", dir=dest.parent)
    os.close(tmp_fd)
    tmp_path = Path(tmp_name)
    try:
        shutil.copyfile(src, tmp_path)
        tmp_path.replace(dest)
    except Exception:
        tmp_path.unlink(missing_ok=True)
        raise
    return dest


def extract_base_apk(path: str | Path, out_dir: str | Path) -> Path:
    """Normalize a standalone APK, split bundle (.xapk/.apks/.zip), or directory into <out_dir>/netflix-base.apk.

    Selects the APK containing both ``classes4.dex`` and ``AndroidManifest.xml``.
    Raises FileNotFoundError or ValueError with a descriptive message if no valid base APK is found.
    """
    src = Path(path)
    target_dir = Path(out_dir)
    target_dir.mkdir(parents=True, exist_ok=True)
    dest = target_dir / "netflix-base.apk"

    if not src.exists():
        raise FileNotFoundError(f"APK input path does not exist: {src}")

    if src.is_dir():
        apk_candidates: list[Path] = []
        bundle_candidates: list[Path] = []
        dest_resolved = dest.resolve()
        for child in sorted(src.rglob("*")):
            if not child.is_file():
                continue
            if child.resolve() == dest_resolved:
                continue
            suffix = child.suffix.lower()
            if suffix == ".apk":
                apk_candidates.append(child)
            elif suffix in (".xapk", ".apks", ".zip"):
                bundle_candidates.append(child)

        apk_candidates.sort(key=lambda p: _rank_nested_apk_name(p.name))
        for apk_file in apk_candidates:
            if _is_base_netflix_apk_file(apk_file):
                return _copy_to_dest(apk_file, dest)

        for bundle in bundle_candidates:
            try:
                return extract_base_apk(bundle, target_dir)
            except ValueError:
                continue

        if dest.is_file() and _is_base_netflix_apk_file(dest):
            return dest

        raise ValueError(
            f"No base APK containing classes4.dex and AndroidManifest.xml found under directory: {src}"
        )

    # File input: either a standalone APK or a bundle archive (.xapk/.apks/.zip).
    try:
        with zipfile.ZipFile(src, "r") as zf:
            if _is_base_netflix_apk_zip(zf):
                return _copy_to_dest(src, dest)

            nested_apks = [
                info
                for info in zf.infolist()
                if not info.is_dir() and info.filename.lower().endswith(".apk")
            ]
            nested_apks.sort(key=lambda info: _rank_nested_apk_name(info.filename))

            for info in nested_apks:
                tmp_fd, tmp_name = tempfile.mkstemp(
                    prefix=".nested-apk-", suffix=".apk", dir=target_dir
                )
                os.close(tmp_fd)
                tmp_path = Path(tmp_name)
                try:
                    with zf.open(info, "r") as src_fh, tmp_path.open("wb") as dst_fh:
                        shutil.copyfileobj(src_fh, dst_fh, length=65536)
                    if _is_base_netflix_apk_file(tmp_path):
                        tmp_path.replace(dest)
                        return dest
                finally:
                    if tmp_path.exists():
                        tmp_path.unlink(missing_ok=True)
    except zipfile.BadZipFile as exc:
        raise ValueError(f"Input file is not a valid APK/ZIP archive: {src}") from exc

    raise ValueError(
        f"Archive {src.name} does not contain a base APK with both classes4.dex and AndroidManifest.xml"
    )


def parse_dispenser_response(raw_text: str | bytes) -> dict[str, str]:
    """Parse an Aurora Store token dispenser JSON response into email + token credentials.

    Raises ValueError cleanly if the response is HTML, a Cloudflare/CAPTCHA interstitial,
    malformed JSON, or missing required credential fields.
    """
    if isinstance(raw_text, bytes):
        text = raw_text.decode("utf-8", errors="replace")
    elif isinstance(raw_text, str):
        text = raw_text
    else:
        raise ValueError("Dispenser response must be text or bytes")

    stripped = text.strip()
    if not stripped:
        raise ValueError("Aurora dispenser returned an empty response body")

    lowered = stripped.lower()
    if any(marker in lowered for marker in CHALLENGE_MARKERS):
        raise ValueError(
            "Aurora dispenser returned an HTML/challenge page (possible Cloudflare or rate-limit "
            "interstitial). Refusing to bypass; configure GOOGLE_PLAY_EMAIL + "
            "GOOGLE_PLAY_AAS_TOKEN or use --source direct-url instead."
        )

    try:
        payload = json.loads(stripped)
    except json.JSONDecodeError as exc:
        raise ValueError(f"Aurora dispenser returned invalid JSON: {exc}") from exc

    if not isinstance(payload, dict):
        raise ValueError("Aurora dispenser JSON response must be an object")

    email_raw = payload.get("email")
    email = email_raw.strip() if isinstance(email_raw, str) else ""
    if not email:
        raise ValueError("Aurora dispenser response is missing a non-empty 'email' field")

    for key in ("aasToken", "aas_token"):
        val = payload.get(key)
        if isinstance(val, str) and val.strip():
            token = val.strip()
            return {
                "email": email,
                "token": token,
                "tokenType": "aas",
                "aasToken": token,
            }

    for key in ("authToken", "auth_token", "auth"):
        val = payload.get(key)
        if isinstance(val, str) and val.strip():
            token = val.strip()
            return {
                "email": email,
                "token": token,
                "tokenType": "auth",
                "authToken": token,
            }

    raise ValueError(
        "Aurora dispenser response is missing a token field "
        "(expected aasToken, aas_token, authToken, auth_token, or auth)"
    )


def find_mapped_profile(
    classes4_sha256: str,
    index: str | Path | dict[str, Any] = DEFAULT_INDEX_PATH,
) -> dict[str, Any] | None:
    """Return the matching profile entry from mappings/index.json, or None if unmapped."""
    target = (classes4_sha256 or "").strip().lower()
    if not target:
        return None

    data: Any
    if isinstance(index, dict):
        data = index
    else:
        index_path = Path(index)
        if not index_path.is_file():
            return None
        try:
            data = json.loads(index_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return None

    if not isinstance(data, dict):
        return None

    profiles = data.get("profiles")
    if isinstance(profiles, list):
        for entry in profiles:
            if not isinstance(entry, dict):
                continue
            entry_sha = str(entry.get("classes4Sha256", "")).strip().lower()
            if entry_sha == target:
                return entry

    latest_sha = str(data.get("latestClasses4Sha256", "")).strip().lower()
    if latest_sha and latest_sha == target:
        return {
            "versionName": data.get("latestVersionName"),
            "versionCode": data.get("latestVersionCode"),
            "classes4Sha256": latest_sha,
        }
    return None


def is_already_mapped(
    classes4_sha256: str,
    index: str | Path | dict[str, Any] = DEFAULT_INDEX_PATH,
) -> bool:
    """Return True if classes4_sha256 is already recorded in mappings/index.json."""
    return find_mapped_profile(classes4_sha256, index=index) is not None


def _request_aurora_dispenser(
    dispenser_url: str,
    *,
    timeout: int = 30,
    user_agent: str = DEFAULT_USER_AGENT,
) -> dict[str, str]:
    """Query an Aurora Store dispenser using standard HTTP POST (with GET fallback on 405)."""
    url = dispenser_url.strip()
    if not url.startswith(("https://", "http://")):
        raise ValueError(f"Invalid Aurora dispenser URL: {url!r}")

    post_body = json.dumps(AURORA_DEVICE_PROPERTIES).encode("utf-8")
    headers = {
        "User-Agent": user_agent,
        "Accept": "application/json",
        "Content-Type": "application/json",
    }

    def do_request(method: str) -> bytes:
        req = urllib.request.Request(
            url,
            data=post_body if method == "POST" else None,
            headers=headers if method == "POST" else {
                "User-Agent": user_agent,
                "Accept": "application/json",
            },
            method=method,
        )
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = getattr(resp, "status", 200)
            if status != 200:
                raise RuntimeError(
                    f"Aurora dispenser returned unexpected HTTP {status} from {url}"
                )
            return resp.read()

    try:
        raw = do_request("POST")
    except urllib.error.HTTPError as exc:
        if exc.code == 405:
            try:
                raw = do_request("GET")
            except urllib.error.HTTPError as get_exc:
                raise RuntimeError(
                    f"Aurora dispenser GET failed with HTTP {get_exc.code} ({get_exc.reason}). "
                    "If rate-limited or unavailable, configure GOOGLE_PLAY_EMAIL + "
                    "GOOGLE_PLAY_AAS_TOKEN or use --source direct-url."
                ) from get_exc
        else:
            hint = ""
            if exc.code in (403, 429, 503):
                hint = (
                    " (rate-limited, unavailable, or protected by an interstitial — "
                    "configure GOOGLE_PLAY_EMAIL + GOOGLE_PLAY_AAS_TOKEN or use --source direct-url)"
                )
            raise RuntimeError(
                f"Aurora dispenser request failed with HTTP {exc.code} ({exc.reason}){hint}"
            ) from exc
    except urllib.error.URLError as exc:
        raise RuntimeError(f"Could not reach Aurora dispenser {url}: {exc.reason}") from exc

    return parse_dispenser_response(raw)


def _run_apkeep(
    *,
    apkeep_bin: str,
    email: str,
    token: str,
    token_type: str,
    download_dir: Path,
    package_name: str = PACKAGE_NAME,
    timeout: int = 300,
) -> None:
    resolved_bin = shutil.which(apkeep_bin)
    if not resolved_bin:
        raise RuntimeError(
            f"apkeep binary not found ({apkeep_bin!r}). Install EFForg/apkeep and ensure it is on PATH."
        )

    download_dir.mkdir(parents=True, exist_ok=True)
    token_flag = "-t" if token_type == "aas" else "--auth-token"
    cmd = [
        resolved_bin,
        "-a",
        package_name,
        "-d",
        "google-play",
        "-e",
        email,
        token_flag,
        token,
        "--accept-tos",
        str(download_dir),
    ]

    # Never log email or token values.
    print(
        f"Running apkeep for {package_name} via google-play ({token_type} token)...",
        file=sys.stderr,
    )
    proc = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        timeout=timeout,
        check=False,
    )
    if proc.returncode != 0:
        err_tail = (proc.stderr or proc.stdout or "").strip().splitlines()[-10:]
        sanitized = "\n".join(err_tail)
        if token and token in sanitized:
            sanitized = sanitized.replace(token, "<redacted>")
        if email and email in sanitized:
            sanitized = sanitized.replace(email, "<redacted>")
        raise RuntimeError(
            f"apkeep exited with code {proc.returncode}:\n{sanitized or '<no output>'}"
        )


def _download_direct_url(
    url: str,
    download_dir: Path,
    *,
    timeout: int = 180,
    user_agent: str = DEFAULT_USER_AGENT,
) -> Path:
    clean_url = url.strip()
    if not clean_url.startswith(("https://", "http://")):
        raise ValueError(f"--url must be an http:// or https:// URL, got {url!r}")

    download_dir.mkdir(parents=True, exist_ok=True)
    dest = download_dir / "netflix-download.zip"
    req = urllib.request.Request(
        clean_url,
        headers={"User-Agent": user_agent},
        method="GET",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = getattr(resp, "status", 200)
            if status != 200:
                raise RuntimeError(f"Direct download failed with HTTP {status}")
            content_type = (resp.headers.get("Content-Type") or "").lower()
            if "text/html" in content_type:
                raise RuntimeError(
                    "Direct URL returned text/html instead of an APK/XAPK binary "
                    "(possible download gate or challenge page; refusing to bypass)."
                )
            with dest.open("wb") as fh:
                shutil.copyfileobj(resp, fh, length=65536)
    except urllib.error.HTTPError as exc:
        raise RuntimeError(
            f"Direct URL download failed with HTTP {exc.code} ({exc.reason})"
        ) from exc
    except urllib.error.URLError as exc:
        raise RuntimeError(f"Direct URL download failed: {exc.reason}") from exc

    if not dest.is_file() or dest.stat().st_size == 0:
        raise RuntimeError("Direct URL download produced an empty file")
    return dest


def resolve_auto_source(
    email: str | None = None,
    aas_token: str | None = None,
    *,
    environ: Mapping[str, str] | None = None,
) -> str:
    """Select 'google-play' when both Google Play credentials are non-empty, else 'aurora'."""
    env = os.environ if environ is None else environ
    resolved_email = (
        email if email is not None else env.get("GOOGLE_PLAY_EMAIL", "")
    ).strip()
    resolved_token = (
        aas_token if aas_token is not None else env.get("GOOGLE_PLAY_AAS_TOKEN", "")
    ).strip()
    if resolved_email and resolved_token:
        return "google-play"
    return "aurora"


def build_apk_metadata(
    base_apk: Path,
    *,
    index_path: str | Path | None = DEFAULT_INDEX_PATH,
    source: str | None = None,
) -> dict[str, Any]:
    """Compute SHA-256 metadata for a normalized netflix-base.apk."""
    with zipfile.ZipFile(base_apk, "r") as zf:
        classes4_sha = _sha256_zip_entry(zf, "classes4.dex")
    if not classes4_sha:
        raise ValueError(f"Normalized APK is missing classes4.dex: {base_apk}")

    apk_sha = _sha256_file(base_apk)
    size_bytes = base_apk.stat().st_size
    meta: dict[str, Any] = {
        "baseApk": str(base_apk.resolve()),
        "classes4Sha256": classes4_sha,
        "apkSha256": apk_sha,
        "sizeBytes": size_bytes,
    }
    if source is not None:
        meta["source"] = source
    if index_path is not None:
        meta["alreadyMapped"] = is_already_mapped(classes4_sha, index=index_path)
    return meta


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Fetch and normalize a Netflix base APK (com.netflix.mediaclient) "
            "from Aurora dispenser, Google Play (apkeep), direct URL, or local bundle."
        )
    )
    parser.add_argument(
        "--source",
        required=True,
        choices=("auto", "aurora", "google-play", "direct-url", "local"),
        help="APK acquisition source (auto selects google-play if credentials are set, else aurora)",
    )
    parser.add_argument(
        "--out-dir",
        required=True,
        help="Output directory where netflix-base.apk will be written",
    )
    parser.add_argument(
        "--dispenser-url",
        default=None,
        help=f"Aurora Store dispenser URL (env AURORA_DISPENSER_URL, default: {DEFAULT_DISPENSER_URL})",
    )
    parser.add_argument(
        "--email",
        default=None,
        help="Google Play account email for --source google-play (env GOOGLE_PLAY_EMAIL)",
    )
    parser.add_argument(
        "--aas-token",
        default=None,
        help="Google Play AAS token for --source google-play (env GOOGLE_PLAY_AAS_TOKEN)",
    )
    parser.add_argument(
        "--url",
        default=None,
        help="Direct APK/XAPK/APKS download URL for --source direct-url",
    )
    parser.add_argument(
        "--input",
        dest="local_input",
        default=None,
        help="Local .apk, .xapk, .apks, .zip, or directory path for --source local",
    )
    parser.add_argument(
        "--apkeep-bin",
        default="apkeep",
        help="Path or binary name for EFF apkeep (default: apkeep)",
    )
    parser.add_argument(
        "--index",
        default=str(DEFAULT_INDEX_PATH),
        help="Path to mappings/index.json for alreadyMapped check",
    )
    parser.add_argument(
        "--metadata-out",
        default=None,
        help="Optional path to write JSON metadata summary",
    )
    parser.add_argument(
        "--timeout",
        type=int,
        default=60,
        help="HTTP request timeout in seconds (default: 60)",
    )
    args = parser.parse_args(argv)

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    raw_dir = out_dir / "raw"

    try:
        effective_source = args.source
        if effective_source == "auto":
            effective_source = resolve_auto_source(args.email, args.aas_token)
            print(f"Auto-selected APK source: {effective_source}", file=sys.stderr)

        if effective_source == "aurora":
            dispenser_url = (
                args.dispenser_url
                or os.environ.get("AURORA_DISPENSER_URL")
                or DEFAULT_DISPENSER_URL
            )
            creds = _request_aurora_dispenser(dispenser_url, timeout=args.timeout)
            _run_apkeep(
                apkeep_bin=args.apkeep_bin,
                email=creds["email"],
                token=creds["token"],
                token_type=creds["tokenType"],
                download_dir=raw_dir,
            )
            base_apk = extract_base_apk(raw_dir, out_dir)

        elif effective_source == "google-play":
            email = (args.email or os.environ.get("GOOGLE_PLAY_EMAIL") or "").strip()
            aas_token = (
                args.aas_token or os.environ.get("GOOGLE_PLAY_AAS_TOKEN") or ""
            ).strip()
            if not email or not aas_token:
                raise ValueError(
                    "--source google-play requires both email (--email / GOOGLE_PLAY_EMAIL) "
                    "and AAS token (--aas-token / GOOGLE_PLAY_AAS_TOKEN)"
                )
            _run_apkeep(
                apkeep_bin=args.apkeep_bin,
                email=email,
                token=aas_token,
                token_type="aas",
                download_dir=raw_dir,
            )
            base_apk = extract_base_apk(raw_dir, out_dir)

        elif effective_source == "direct-url":
            if not args.url:
                raise ValueError("--source direct-url requires --url <apk-or-bundle-url>")
            downloaded = _download_direct_url(args.url, raw_dir, timeout=max(args.timeout, 120))
            base_apk = extract_base_apk(downloaded, out_dir)

        elif effective_source == "local":
            if not args.local_input:
                raise ValueError("--source local requires --input <path>")
            base_apk = extract_base_apk(args.local_input, out_dir)

        else:
            raise ValueError(f"Unsupported source: {effective_source}")

        metadata = build_apk_metadata(
            base_apk,
            index_path=args.index,
            source=effective_source,
        )
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    payload = json.dumps(metadata, indent=2) + "\n"
    if args.metadata_out:
        meta_path = Path(args.metadata_out)
        meta_path.parent.mkdir(parents=True, exist_ok=True)
        meta_path.write_text(payload, encoding="utf-8")
    sys.stdout.write(payload)
    return 0


if __name__ == "__main__":
    sys.exit(main())
