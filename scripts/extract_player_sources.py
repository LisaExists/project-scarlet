#!/usr/bin/env python3
"""Preserve a small, auditable set of JADX source files for ad-break tracing."""
from __future__ import annotations
import argparse, csv, hashlib
from pathlib import Path

FOCUS_FILES = {
    # Current Play Store APK (9.96.1) ad/ingest graph classes from DEX evidence.
    "C0105kPg.java", "C0112kPo.java", "C0114kPq.java", "kIR.java", "kII.java",
    "kPE.java", "kPJ.java", "kVs.java", "C0169kUk.java", "EnumC0167kUh.java", "kWN.java",
    "C0262jIl.java", "C0267jIq.java", "C0310jMp.java",
    "C0331jNr.java", "C0365jPp.java", "C0388jQr.java",
    "C5603nhk.java", "ngW.java",
    "C0141jDd.java", "InterfaceC0354jPb.java", "jHW.java",
    "C21589jDd.java", "C21722jIb.java", "C21732jIl.java",
    "C21737jIq.java", "C21738jIr.java", "C21592jDg.java",
    "RunnableC11772fR.java", "C21564jCf.java", "C0345jOq.java",
    "jEE.java", "jEY.java", "C21621jEi.java", "C21620jEh.java",
    "xs.java", "C0253jIb.java", "C0264jIn.java", "C0347jOt.java",
    "RunnableC36979xs.java", "C21722jIb.java",
    "jHU.java", "jHA.java", "jHZ.java", "jHB.java", "jHY.java", "jHD.java",
    "jHE.java", "jHF.java", "jHJ.java", "jIc.java", "jCU.java", "jPH.java",
    "jPD.java", "C0259jIi.java", "C0270jIt.java", "C0272jIv.java",
    "C0255jIe.java", "C0252jIa.java", "C0251jHz.java", "C0116jCc.java",
    "C0121jCh.java", "C0273jIw.java", "jMJ.java", "C0312jMr.java",
    "C0265jIo.java", "C0266jIp.java", "C0271jIu.java",
    "C21584jCz.java", "jCA.java", "AbstractC21637jEy.java", "InterfaceC21631jEs.java",
    # Home/DEPP model hierarchy, bottom-tab implementations, and current genre pipeline.
    "lEN.java", "lGG.java", "C0423lGl.java", "C0426lGo.java", "C0427lGr.java",
    "C0418lGg.java", "C0515lTm.java", "C4086nht.java", "C4138njT.java",
    "C5845oiS.java", "C1946mSt.java", "C5857oik.java", "plZ.java",
    "C4078nhj.java", "C4705nxl.java", "C4066nhX.java", "C3855ndK.java",
    "GenreItem.java", "DefaultGenreItem.java", "BottomTab.java",
    "C4024ngh.java", "C5204oPe.java", "C5201oPb.java", "C5220oPx.java",
    # Process services and Binder/service-connection classes observed in the cold-start log.
    "dQb.java", "dQc.java", "dQh.java", "dQe.java", "dQi.java", "dQj.java",
}
FOCUS_TERMS = (
    "HydrationRequestObservation(locationMs=", "AD_BREAK_UNAVAILABLE", "AdsPlaygraphBroker", "PlayerPaused(pauseAdsPlayerData=", "bookmarkMs", "AdBreakRequestResult(status=", "Could not find base color values", "Could not find dark color values for base theme", "Could not find base dimension values", " typography values", "Typography token must have a value for the base theme", "TextStyle(color=", "Font weight can be in range [1, 1000]. Current value: ", "FontWeight(weight=", "FontFamily.SansSerif", "FontFamily.Serif", "FontFamily.Monospace", "FontFamily.Cursive", "Cannot perform operation for Unspecified type.", "MutableState(value=", "CornerSize(size = ", "BorderModifierNodeElement(width=", "BorderStroke(width=", "Arrangement#spacedAligned(", "Padding must be non-negative", "PaddingValues(start=", "NetflixButtonAttributes(strokeColor=", "radius should be non negative", "PlaylistVideoView", "SimpleVideoView", "setSubtitleTrackById", "PinotSectionData(__typename=", "ComposeLolomoBackgroundControllerImpl", "billboard dominantBackgroundColor was invalid", "LolomoUiBackground", "server dominantBackgroundColor was invalid", "contentMenu", "PlayerFeatureFlags(brightnessControlsSupported=", "PlayerUiState(topBarState=", "PlayerTopBarState(isVisible=", "ThumbsButtonsInput(topLevelVideoId=", "ContentAdvisoryState(videoId=", "PlayerBrightnessSliderState(value=", "PlayerBrightnessChangedEvent(newBrightnessValue=", "PlayerStarted(playbackItem=", "Svod(skipCreditsType=", "Interrupter(isPlayFromBeginningButtonVisible=", "NextEpisodeSeamless(backgroundImageUrl=", "OnSkipCreditsButtonClick(skipCreditsType=", "OnContinueWatchingClick", "OnNextEpisodeButtonClick", "OnWatchCreditsButtonClick", "DEPP", "DeppElement", "deppElement", "BottomTab.Name.Games", "BottomTab.Name.Clips", "MomentsFeatures", "momentsEnabled", "isMomentsForAdsPlanEnabled","AdBreakRequestResultCallbackWithSink", "AD_BREAK_START", "AD_BREAK_END", "InterfaceC0354jPb", "AdBreakHydrationRequest", "PLAY_ADBREAK_HYDRATION", "/playapi/android/adbreakhydration", "HYDRATION_COMPLETE", "ManifestRequestFlavor.AD", "C0119jCf", "C0144jDg", "C0267jIq", "C0268jIr", "C0345jOq", "AdBreakHydrationException", "AdBreakPresentationType", "AD_BREAK_UNAVAILABLE", "HydrationRequestObservation", "adBreaks", "PLAY_PREFETCH_LIVE_ADS",
    "PLAY_ADBREAK_HYDRATION", "/msl/playapi/android/prefetchLiveAds",
    "/playapi/android/adbreakhydration", "dQb", "dQc", "dQh")
CONTEXT_TERMS = (
    "HydrationRequestObservation(locationMs=", "AD_BREAK_UNAVAILABLE", "AdsPlaygraphBroker", "PlayerPaused(pauseAdsPlayerData=", "bookmarkMs", "AdBreakRequestResult(status=", "Could not find base color values", "Could not find dark color values for base theme", "Could not find base dimension values", " typography values", "Typography token must have a value for the base theme", "TextStyle(color=", "Font weight can be in range [1, 1000]. Current value: ", "FontWeight(weight=", "FontFamily.SansSerif", "FontFamily.Serif", "FontFamily.Monospace", "FontFamily.Cursive", "Cannot perform operation for Unspecified type.", "MutableState(value=", "CornerSize(size = ", "BorderModifierNodeElement(width=", "BorderStroke(width=", "Arrangement#spacedAligned(", "Padding must be non-negative", "PaddingValues(start=", "NetflixButtonAttributes(strokeColor=", "radius should be non negative", "PlaylistVideoView", "SimpleVideoView", "setSubtitleTrackById", "PinotSectionData(__typename=", "ComposeLolomoBackgroundControllerImpl", "billboard dominantBackgroundColor was invalid", "LolomoUiBackground", "server dominantBackgroundColor was invalid", "contentMenu", "PlayerFeatureFlags(brightnessControlsSupported=", "PlayerUiState(topBarState=", "PlayerTopBarState(isVisible=", "ThumbsButtonsInput(topLevelVideoId=", "ContentAdvisoryState(videoId=", "PlayerBrightnessSliderState(value=", "PlayerBrightnessChangedEvent(newBrightnessValue=", "PlayerStarted(playbackItem=", "Svod(skipCreditsType=", "Interrupter(isPlayFromBeginningButtonVisible=", "NextEpisodeSeamless(backgroundImageUrl=", "OnSkipCreditsButtonClick(skipCreditsType=", "OnContinueWatchingClick", "OnNextEpisodeButtonClick", "OnWatchCreditsButtonClick", "DEPP", "DeppElement", "deppElement", "BottomTab.Name.Games", "BottomTab.Name.Clips", "MomentsFeatures", "momentsEnabled", "isMomentsForAdsPlanEnabled",
    "AdBreakRequestResultCallbackWithSink", "AD_BREAK_START", "AD_BREAK_END",
    "jCA", "C21584jCz", "AbstractC21637jEy",
    "IAdControl", "IPlaylistControl", "AdBreakMissReason", "LiveAdBreakPrepJson",
    "InterfaceC0354jPb", "AdBreakHydrationRequest", "PLAY_ADBREAK_HYDRATION",
    "/playapi/android/adbreakhydration", "HYDRATION_COMPLETE", "ManifestRequestFlavor.AD", "C0119jCf", "C0144jDg", "C0267jIq", "C0268jIr", "C0345jOq",
    "dQb", "dQc", "dQh", "dQe", "dQi", "dQj",
    "PLAY_PREFETCH_LIVE_ADS", "PLAY_ADBREAK_HYDRATION",
    "/msl/playapi/android/prefetchLiveAds", "/playapi/android/adbreakhydration",
    "onBind", "onStartCommand", "bindService", "unbindService",
)

def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()

def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--sources", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--context-radius", type=int, default=12)
    ap.add_argument("--max-contexts", type=int, default=500)
    args = ap.parse_args()
    if not args.sources.is_dir():
        raise SystemExit(f"JADX source directory does not exist: {args.sources}")
    args.out.mkdir(parents=True, exist_ok=True)

    java_files = sorted(args.sources.rglob("*.java"))
    selected: dict[Path, set[str]] = {}
    contexts: list[tuple[str, str, int, str]] = []
    for path in java_files:
        try:
            raw = path.read_bytes()
            content = raw.decode("utf-8", errors="replace")
        except OSError:
            continue
        hits = {term for term in FOCUS_TERMS if term in content}
        if path.name in FOCUS_FILES:
            hits.add("named-focus-class")
        if hits:
            selected[path] = hits
        lines = content.splitlines()
        rel = path.relative_to(args.sources).as_posix()
        for n, line in enumerate(lines, 1):
            for term in CONTEXT_TERMS:
                if term in line and len(contexts) < args.max_contexts:
                    lo, hi = max(1, n - args.context_radius), min(len(lines), n + args.context_radius)
                    excerpt = "\n".join(f"{i}: {lines[i-1]}" for i in range(lo, hi + 1))
                    contexts.append((term, rel, n, excerpt))

    source_root = args.out / "selected-java"
    source_root.mkdir(parents=True, exist_ok=True)
    with (args.out / "source-inventory.tsv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter="\t")
        w.writerow(["source_path", "bytes", "sha256", "selection_reasons"])
        for path, reasons in sorted(selected.items(), key=lambda x: x[0].as_posix()):
            data = path.read_bytes()
            rel = path.relative_to(args.sources)
            target = source_root / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
            w.writerow([rel.as_posix(), len(data), digest(data), ";".join(sorted(reasons))])

    with (args.out / "cross-reference-context.md").open("w", encoding="utf-8") as f:
        f.write("# APK-wide ad-break source contexts\n\n")
        f.write(f"- Java files scanned: {len(java_files):,}\n")
        f.write(f"- Complete focused source files preserved: {len(selected):,}\n")
        f.write(f"- Context excerpts preserved: {len(contexts):,}\n")
        f.write("- Contexts are static source references, not proof of runtime execution.\n")
        for term, rel, n, excerpt in contexts:
            f.write(f"\n## {term} — {rel}:{n}\n\n")
            f.write("~~~java\n" + excerpt + "\n~~~\n")

    lines = [
        "# Source evidence bundle", "",
        f"- Decompiled Java files scanned: {len(java_files):,}",
        f"- Complete focused source files saved: {len(selected):,}",
        f"- Cross-reference excerpts saved: {len(contexts):,}", "",
        "Only selected source files and bounded context excerpts are included.",
        "The APK and complete decompiled source tree are excluded.",
        "JADX output can be partial or imperfect.", "", "## Selected files",
    ]
    lines.extend(
        f"- {p.relative_to(args.sources).as_posix()} — {', '.join(sorted(reasons))}"
        for p, reasons in sorted(selected.items(), key=lambda x: x[0].as_posix())
    )
    (args.out / "README.md").write_text("\n".join(lines) + "\n", encoding="utf-8")

if __name__ == "__main__":
    main()
