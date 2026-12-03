# Initial Netflix advertisement-path investigation

Date: 2026-11-24 (updated 2026-11-28)  
Status: full static request-to-playback trace complete for Netflix 9.93.0 build 74889 (`classes4.dex` and `classes6.dex`), isolated child processes resolved, and default-disabled build-pinned hooks implemented under package `dev.projectscarlet` (`VodAdBreakBlocker`, `PauseAdBlocker`, plus passive `AdBreakCallbackProbe` and `AdPlaygraphProbe`) with a Material 3 / Material You Manager UI and fixed Netflix-only LSPosed static scope (`com.netflix.mediaclient`). Prior log captures cover passive `AdBreakCallbackProbe`; on 2026-11-28 the user reported on-device verification confirming that adblock functionality works on Netflix 9.93.0 build 74889.

## Scope and safety boundary

- Target package: `com.netflix.mediaclient`.
- Investigation uses supplied APKs only. The APKs were not modified or executed.
- Project Scarlet must not touch authentication, account sessions, DRM/Widevine, entitlement, integrity, or anti-tamper logic.
- Any eventual runtime change must be LSPosed-scoped to Netflix and disabled unless its exact target build has a verified hook plan.

## Artifacts examined

| Version | File SHA-256 | Size |
| --- | --- | --- |
| 9.92.0 build 9 / 74853 | `8f6c406546c3b1d7d6d959c2d0b7af4a9dd7c9c60abf7cefe1112f20fb2327e6` | 265,561,947 bytes |
| 9.93.0 build 8 / 74889 | `42f0c3f7c30d815b4070b3dfc1a548051353da9a40140d72b195330e2bd4a014` | 266,719,630 bytes |

The 9.93 APK identifies package `com.netflix.mediaclient`, has ten DEX files, and includes native libraries for arm64-v8a, armeabi-v7a, x86, and x86_64.

## Verified static findings (9.93.0 build 74889)

### Ad-break listener exists

The following concrete, non-obfuscated class was decompiled:

`com.netflix.mediaclient.ui.player.v2.AdBreakUiState`

It represents UI-facing ad-break state, including:

- segmentation categories: `Ad`, `Break`, `Promo`, and `Default`;
- an ad key, ad index/count, remaining time, UX indication, and player-control state.

Its constructors are called by the obfuscated class `o.ngW`, whose decompiled code identifies it in log messages as **PlayerAdsListenerImpl**.

### PlayerAdsListenerImpl behavior

`o.ngW` maintains an ad-break cache and has the following observed methods:

- `c(long)`: validates an ad-break location, then emits a UI event containing a new `AdBreakUiState`. Its diagnostic string is `onAdBreakStart() called with invalid adBreakLocationMs`.
- `d(long, InterfaceC1257kba, long, ...)`: resolves an ad within a break and emits a populated `AdBreakUiState` for progress/update handling.
- `b(long)`: processes an ad-break end and emits a corresponding event. Its diagnostic string is `onAdBreakEnd() called with invalid adBreakLocationMs`.
- `b(AdInterstitialType, long)`: branches on `AdInterstitialBefore` and `AdInterstitialAfter`.
- `e(long, List)`: accepts ad-break metadata, filters entries, caches them, and publishes ad-break-related event data.

The same class uses `AdBreakPresentationType` values `REGULAR`, `EMBEDDED_REMOVE`, `EMBEDDED_SHOW`, and `EMBEDDED_REPLACE`. This establishes that the supplied build has an explicit ad-break state pipeline with pre/post interstitial categories and UI/event propagation.

### What this does *not* establish

This listener is downstream UI/state handling. Static analysis has not yet established a safe interception point that prevents a pre-roll, mid-roll, or post-roll request/playback while preserving normal content playback. It must not be hooked merely because it is ad-related: suppressing these events could desynchronize player state, UI, or reporting.

## OnPause hypothesis

The supplied observation that preventing an “OnPause” function may prevent OnPause advertisements is **not verified**.

The current static evidence resolves the observed `OnPause` objects to normal player controls:

- `o.nqw$d` stringifies as `OnPauseButtonClick`.
- `o.kZm$d` and `o.lTS$d` stringify as `OnPauseClicked`.
- `o.kZW.invoke()` dispatches `o.kZm$d` to a callback when the play/pause control is in its pause branch.
- `o.nnd.a(...)` renders the Compose play/pause button. When its state is `Playing`, it builds the pause click callback and uses a `pauseButtonTestTag`.

This is evidence of normal pause-button input/telemetry flow, not evidence that the objects initiate advertising. Blocking it would likely prevent users from pausing playback, violating Project Scarlet’s playback-preservation requirement. No OnPause hook is approved.

## Follow-up analysis: listener ownership and data flow

This section records a continuation of the static trace using the decompiler and DEX-disassembly output preserved in the investigation transcript. The original APK bytes are not attached to the current session, so these are transcript-backed observations rather than a fresh local re-run. The identity of the examined 9.93 artifact is recorded above; conclusions below apply only to that build.

### Construction and ownership

- The exact DEX scan recorded one direct construction site for `o.ngW`: `o.nhk.onCreate(Bundle)` in `classes4.dex`. The scan of `classes5.dex` through `classes10.dex` found no additional `new-instance o.ngW` site.
- JADX rendered the owner as `C5527nhk` (obfuscated descriptor `o.nhk`). It stores the instance in its `by` field.
- The constructor call is `new ngW(this.au, r0, r1, r2)`. The first argument is a `dVJ` dispatcher; the remaining three arguments are Boolean values read from `this.bK.e`, `this.bK.c`, and `this.bK.b`.
- `ngW` implements `InterfaceC1217kaW`. Its constructor stores the dispatcher and those Boolean values, creates two `LruCache(4)` instances, and initializes its active long key to `-1`.

The semantic names of the three Boolean configuration values are not present in the observed decompilation. They should not be renamed or assigned product meaning based only on their use.

### Observed consumers and callback relationships

The recorded DEX reference scan found these direct relationships in `classes4.dex`:

- `o.nhi` reads the owner’s `by` field and writes a long value into `ngW.d`. This is consistent with updating the listener’s active timeline/key context; the source does not establish the semantic unit or exact lifecycle of that value.
- `o.nhk$9` calls `ngW.e(long)` to resolve cached ad-break data.
- The report-data path in `o.nhk` also calls `this.by.e(...)` while building `ReportAProblemAdBreakData`. This shows that the listener’s cached manifest data is reused by the player’s “report a problem” data path.
- `o.ngX` captures an `ngW` instance and is launched from the `AdInterstitialAfter` branch. The recorded output shows it accesses the listener’s dispatcher; its complete coroutine body was not retained, so its eventual side effects remain unknown.
- `o.nhz` casts a captured object to `ngW` and reads its dispatcher. The scan also found references from `o.nhr`, but did not preserve enough method context to assign a reliable role to that reference.

These references support that the listener is owned by a player UI component and participates in ad-break UI/reporting state. They do not identify the upstream component that invokes the listener interface.

### What the listener actually transforms

The decompiled methods provide more detail about the boundary of this class:

1. `e(long, List)` filters the supplied break list by dropping entries for which `InterfaceC1260kbd.i()` is true, caches the remaining entries by long key, and—when the key matches its active key—publishes the remaining break timestamps through an `AbstractC5609nkh.C` event. It then builds a map of break entries to per-ad metadata and publishes an `njo.g` event through `dVJ.e(...)`.
2. `c(long)` resolves a cached break and constructs an `AdBreakUiState` with its segmentation, ad count, UX indication, and control-related metadata. A missing break produces a diagnostic log instead of a valid state.
3. `b(long)` publishes the break-end event when the location resolves; otherwise it logs an invalid break location.
4. `b(AdInterstitialType, long)` immediately publishes an event for `AdInterstitialBefore`; for `AdInterstitialAfter`, it starts the `ngX` coroutine. This is evidence that the before/after distinction is propagated into the UI-state pipeline, not evidence that this class starts or suppresses the interstitial playback.
5. The private update routine matches an ad callback against the cached ads in a break. It accounts for the `AD_BREAK_ENUMERATED_ADS` UX indication when one constructor-supplied Boolean is enabled, then creates an `AdBreakUiState` and invokes the supplied callback.
6. Its metadata helper translates fields from a manifest `UiComponent`—including `adImpressionMetadataId`, `uiToken`, `uiLoadDelayMaxMs`, `restrictPlaybackControls`, and `criticality`—into an internal UI metadata object. This is packaging of UI policy/state; the observed helper does not itself issue a playback-control or entitlement call.
7. Its presentation helper returns precomputed metadata when present, otherwise only creates the special `C1266kbj` value for `EMBEDDED_REPLACE`. The meanings of the two Boolean fields passed into that value are not identified by the available names.

### Hook assessment

The evidence makes `o.ngW` a particularly poor first hook target:

- Its observable outputs are UI-state/event updates and cached metadata, not ad-request creation or entitlement decisions.
- Its cached values are consumed later by the player’s report-a-problem data path; suppressing callbacks could therefore damage diagnostics as well as the visible ad-break UI.
- Its `UiComponent` translation includes a `restrictPlaybackControls` flag, but that does not make this class the origin of the restriction or show that it can safely remove the ad. The flag is passed onward as metadata.
- Its handling of before/after interstitial types shows notification of those states, not the code that chooses, fetches, authorizes, or starts an ad.

No hook should be added to `ngW`, its interface callbacks, or the observed `OnPause` classes on this evidence.

## Required next evidence

1. Restore REA Android analysis compatibility: the earlier REA session expected a JADX bridge engine 0.7.1, while the configured bridge reported 0.8.0.
2. Trace the invokers/registration sites for `InterfaceC1217kaW` and identify the concrete manifest/playback component that calls its methods. The present evidence only traces the listener’s construction and downstream consumers.
3. Trace `IAdControl`, `IPlaylistControl`, and the manifest ad-break list producer only far enough to determine where break metadata is created and which component turns it into playback.
4. Identify separate request-to-playback transitions for pre-roll, mid-roll, post-roll, and pause-associated ads. Do not infer them from UI event names.
5. Verify candidate behavior with controlled device playback tests before writing a hook.
6. Add an artifact fingerprint and compatibility test for any accepted hook plan. Unknown builds must fail closed.

## Architecture decision

The future LSPosed API-102 module will use a feature registry with default-disabled settings and per-build compatibility gates. Configuration will use LSPosed remote preferences rather than Netflix private storage. The first feature does not need Rust: hook lifecycle and Android runtime integration belong in Kotlin; Rust will be considered only for a separately justified, measurable component.


## Fresh GitHub decompilation: targeted player DEX (2026-11-24)

This section is based on a new GitHub Actions run against the exact APK fingerprint recorded above, not only on the earlier pasted Codex transcript.

### Reproducibility and coverage

- Downloaded APK: Netflix 9.93.0 build 8 / 74889, 266,719,630 bytes.
- Verified APK SHA-256: 42f0c3f7c30d815b4070b3dfc1a548051353da9a40140d72b195330e2bd4a014.
- JADX: 1.5.7, checksum-verified release archive.
- The APK contains ten DEX files. The focused pass analyzed classes4.dex, SHA-256 46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76.
- JADX emitted 9,123 Java source files for the targeted DEX input. Its progress reached 5,345 of 5,350 (99%) and reported 1,905 individual decompilation errors. The workflow deliberately preserved and indexed the partial output; findings below are restricted to successfully emitted declarations and references.
- Because this was a DEX-only input, AndroidManifest.xml was not part of the targeted output. This is not evidence that the APK lacks a manifest.
- The full-APK JADX attempt also reached 99% but reported 1,068 errors; its indexing step was skipped. The focused classes4.dex run is the basis for the method-level findings below.

The compact, derived report and method index are attached to GitHub Actions run 45406432868. The full decompiled source tree and APK were not committed.

### Listener identity and methods in the fresh output

The fresh JADX output still identifies o.ngW as the PlayerAdsListenerImpl class. Its class declaration names InterfaceC1224kaW as its implemented interface. The earlier transcript recorded InterfaceC1217kaW instead; the targeted classes4.dex index found no occurrence of that older name. This discrepancy is preserved rather than treating the names as aliases. The method behavior below is taken from the fresh output.

The current method index confirms these boundaries:

- d(InterfaceC1268kbe) translates manifest UiComponent metadata into an internal njA value. The observed fields include adImpressionMetadataId and restrictPlaybackControls; this is metadata conversion, not a call that itself starts or authorizes playback.
- c(long) looks up an ad break and emits an AdBreakUiState start event.
- b(long) emits the corresponding break-end event when its location resolves.
- b(AdInterstitialType, long) distinguishes AdInterstitialBefore and AdInterstitialAfter. The after branch launches ngX; the method index does not establish that this coroutine starts, fetches, or suppresses an ad.
- d(long, InterfaceC1264kba, long, Function2, pbR, pbR) matches an ad callback against cached break data, builds AdBreakUiState, and invokes the supplied callback. Its conditions include AD_BREAK_ENUMERATED_ADS.

This further supports treating ngW as a manifest-driven UI-state and callback adapter, not as a verified ad-request or entitlement gate.

### Playlist and ad-control interface hierarchy

The fresh decompilation shows:

- IPlaylistControl extends IAdControl.
- o.C0365jPp extends jOA and directly implements IPlaylistControl.
- o.C0388jQr directly implements IPlaylistControl.

Thus these two classes are concrete playlist-control implementations and also satisfy the inherited IAdControl contract. Their indexed methods include playlist-map/timestamp access and updates, plus methods accepting IAdControl.SkipReason. The signatures indicate that this interface surface participates in playlist timing and ad-skip control; they do not establish that these methods decide whether an ad is requested, delivered, or entitled.

### Player-owner references

The fresh JADX alias for the earlier player owner o.nhk is o.C5603nhk. Its nested helper class d contains several relevant methods:

- b(InterfaceC1267kbd, int, IAdControl.SkipReason) delegates through an owner/controller reference.
- d(InterfaceC1267kbd, int, IAdControl.SkipReason) delegates through another controller method.
- b(niW) references IPlaylistControl.
- d(long) uses IPlaylistControl and PlaylistTimestamp.
- d(ArrayList) uses IPlaylistControl, PlaylistMap, and PlaylistTimestamp.
- the player's AnonymousClass2.ai() assembles ReportAProblemPlayerData and ReportAProblemAdBreakData using stored ad-break information.

These observations place playlist/skip operations and report-data generation inside the player owner. The current method index does not establish that the delegated skip methods authorize or initiate ad playback.

### Additional ad-break and reporting candidates

- o.C0331jNr.AnonymousClass5 includes a method accepting two C0278jJb values and two long values that references AdBreak, IAdControl, and LiveAdBreakJson. Other methods in the same nested class reference PlaybackAbortedJson, TransitionJson, IPlaylistControl, PlaylistMap, and PlaylistTimestamp. This is consistent with ad-break reporting/state processing, but does not prove playback control.
- o.C0310jMp contains a method that references the AD_BREAK_START event constant, and another that references IAdControl. The method index does not identify the source of its input events or prove that this class chooses an ad.
- com.netflix.mediaclient.service.player.streamingplayback.exostreaming.AdBreakRequestResultCallbackWithSink exists and contains AdBreak-related references. Its upstream registration and complete result-handling path remain untraced.

### Updated interception assessment

The new evidence reveals a broader ad-related control and reporting surface, but still does not identify a safe request-to-playback interception point.

In particular:
- IAdControl.SkipReason methods are part of player/playlist control APIs. Blocking them could interfere with expected player controls and is not equivalent to rejecting an ad request.
- IPlaylistControl implementations manage playlist and timeline data. Mutating those paths without proving their effects risks breaking normal content transitions, seeks, and playback state.
- ngW emits UI state and cached metadata. Suppressing those events risks stale player UI and degraded report-a-problem data.
- AD_BREAK_START and LiveAdBreakJson are evidence of event/reporting paths, not proof of the code that requests, authorizes, or plays an ad.

No hook is approved. In particular, no IAdControl, IPlaylistControl, ngW, or OnPause hook should be implemented from the current evidence.

### Targeted request/result callback hierarchy (classes4.dex)

The focused JADX class-hierarchy and method indexes add a more specific candidate, while still stopping short of identifying an ad-playback gate:

- The non-obfuscated class `com.netflix.mediaclient.service.player.streamingplayback.exostreaming.AdBreakRequestResultCallbackWithSink` is a class implementing `o.InterfaceC0348jOu`.
- Three obfuscated classes, `o.C0144jDg`, `o.C0267jIq`, and `o.C0268jIr`, directly extend that callback class.
- In `o.C0262jIl`, the indexed overload `d(long, C0273jIw)` (source lines 164–183) references `AdBreak` and `LiveAdBreakPrepJson`, and constructs/uses `C0267jIq`.
- The second overload `d(List, long, C0273jIw)` (source lines 185–205) also references `AdBreak` and `LiveAdBreakPrepJson`, and constructs/uses `C0268jIr`.

This is a stronger lead than the UI listener because it lies in an exostreaming request/result callback hierarchy and is connected to ad-break preparation data. It is not yet proof that these callbacks decide whether to play an ad. The source-level constructor arguments, callback completion methods, error behavior, and caller registration still need to be traced before choosing a hook.

The previous all-DEX string scan also found `AdBreakHydrationRequest`, `AdBreakRequestResult(status=)`, `PLAY_ADBREAK_HYDRATION`, `/playapi/android/adbreakhydration`, `/playapi/android/adbreakhydration/live`, and the nested `LivePrefetchType` symbol. These strings are consistent with hydration/prefetch plumbing, with explicit live-related paths; they do not establish that the same callback controls VOD, live, pre-roll, or mid-roll playback.

One earlier interpretation also needs to remain conservative: `AD_BREAK_START` is a symbol referenced by `o.C0310jMp`, but the all-DEX string scan located the literal in `AuditPingOrigin.<clinit>`. Until the enum use and call site are read together, treat this as an audit/telemetry-related symbol, not proof of the player transition that starts ad playback.

### Source-level request adapter and callback behavior (9.93.0)

A focused source bundle was generated from classes4.dex and inspected directly. This moves the request trace beyond method-name indexing.

- `AdBreakRequestResultCallbackWithSink` is an abstract-in-practice callback base (a concrete class with a no-op `d(C0345jOq)`) implementing `InterfaceC0348jOu`. The actual handling is in subclasses.
- `C0345jOq` is the result envelope. Its fields are a `Status`, a list of ads-manifest results, an ad-break/adverts payload, and auxiliary UI responses. It is not itself a playback command.
- `C0267jIq` is constructed with `LivePrefetchType.LIVE_AD_BREAK`. Its `d(C0345jOq)` handler records result status and ordered trigger IDs in `LiveAdBreakPrepJson`; on a successful result for an active break, it updates the break's cached data and may schedule another prefetch operation through `C0262jIl`.
- `C0268jIr` is constructed with `LivePrefetchType.LIVE_ADS_MANIFEST`. Its handler records result status, stores returned ad-manifest objects against the live break, and updates the related ad cache. It returns on unsuccessful status.
- `InterfaceC0354jPb` is the request-adapter contract used by `C0262jIl`. Its methods carry the live-break, auxiliary-manifest, and per-break request operations. The only direct implementation found in classes4.dex is `C0141jDd`; it builds request context and posts handler work rather than directly starting playback.
- The `jHW` player-side state object receives an `InterfaceC0354jPb` in its constructor and exposes it as `k`. `C0262jIl` receives that object and calls its adapter methods. This ties the live prefetch callbacks to a specific player state/request adapter.
- `C0144jDg` is another subclass with a `HYDRATION_COMPLETE` constructor tag. Its result handler distinguishes the `AD_BREAK_UNAVAILABLE` error case and dispatches follow-up state work. A separate all-APK decompilation also found a hydration-complete callback being paired with an AD-flavored manifest request. Because whole-APK JADX renamed collision-prone obfuscated identifiers under a synthetic `p000o` namespace, those aliases are not yet treated as the same runtime class as the classes4.dex declarations.

The request wrappers identify the concrete network endpoints used by this subsystem:

- `jEY` sends live-ad prefetch work to `/msl/playapi/android/prefetchLiveAds` and reports `NetworkRequestType.PLAY_PREFETCH_LIVE_ADS`.
- `jEE` is explicitly named `AdBreakHydrationRequest`; it sends to `/playapi/android/adbreakhydration`, selecting `adbreakhydration/live` for its live form, and reports `NetworkRequestType.PLAY_ADBREAK_HYDRATION`.
- Both wrappers parse their JSON result arrays and forward the parsed status/result through `C0119jCf`, which retains the `AdBreakRequestResultCallbackWithSink` instance and posts response handling to a `Handler`.
- A separate `jEN` request class maps `ManifestRequestFlavor.AD` to a licensed-manifest route ending in `/ad`; it is not assumed to be the same request as the two hydration endpoints without a direct call-site proof.

**Interpretation:** these methods form a live ad-break hydration/prefetch and cache-population flow. They are request/result plumbing and do affect the availability of ad-break data, but the inspected methods do not decide entitlement, authorize an ad, or directly start the ad player. Altering their result, status, or callback completion could strand player state or misreport an unavailable break. They are suitable for passive observation, not suppression.

**First automated test:** added `tests/test_netflix_993_adbreak_evidence.py`. It checks the exact classes4.dex fingerprint, the callback base/interface relationship, its three direct subclasses, both indexed `C0262jIl` request-builder overloads, and the current `ngW` interface name. All 5 tests passed against the extracted targeted-Dex evidence from GitHub Actions run 45407020821. This is a static evidence/regression test, not a device playback test and not proof that an ad can be suppressed. Run it by setting `SCARLET_EVIDENCE_DIR` to the extracted artifact directory and invoking `python -m unittest discover -s tests -p 'test_*.py' -v`.

**Test decision:** no behavior-changing hook is justified. The first runtime test is implemented as a passive observer and its Android debug APK builds successfully. It records the two bridge response-queue entry points and any actual entry/return/error at the three verified callback handlers without reading JSON bodies or status details and without changing arguments, return values, or callback completion. On-device validation is still required to establish which scenarios invoke the callbacks, especially on the successful-response path. Do not return a fabricated success, drop the callback, or alter hydration responses as an exploratory test.

## Remaining investigation questions

1. Resolve the success-path behavior of `o.xs`/`RunnableC36979xs`: the decompiled success branch parses `o.jOq` but has no visible callback call, while the status/error branch does. Compare the DEX instructions and the first runtime logs before assuming callback delivery.
2. Identify which component consumes the parsed successful result and causes hydrated break state to progress toward playback.
3. Trace the producer of manifest ad-break lists into the playback/playlist subsystem, separating metadata preparation from the actual player transition.
4. Establish whether the observed callback types cover VOD pre-roll, mid-roll, post-roll, live ads, or only a subset; keep pause-button behavior out of scope unless independent evidence changes the current assessment.
5. Verify any future behavior-changing candidate with controlled device playback tests before implementing it.

The exact-build and per-DEX fingerprints must remain compatibility gates. Unknown builds must fail closed.


## Final callback dispatch trace and first runtime test prototype

A focused cross-DEX source inspection now resolves the missing callback-dispatch step for Netflix 9.93.0 build 74889:

1. The classes4.dex bridge class `o.jCf` retains the `AdBreakRequestResultCallbackWithSink` instance in field `b`.
2. Its `e(JSONObject, o.gON)` success path and `d(JSONObject, Status)` status/error path post Handler work; they do not invoke the callback synchronously.
3. The Handler runnable (JADX whole-APK alias `RunnableC36979xs`, runtime obfuscated name `o.xs`) parses the response into the result envelope `o.jOq`.
4. The current JADX output does **not** show the same behavior in both branches. In the success branch of the result handler, it parses the JSON into `o.jOq` and exits the switch branch without a visible call to `callback.d(o.jOq)`. In the status/error fallback branch, it visibly calls `callback.d(o.jOq)`. Because the all-APK JADX pass had 1,068 decompilation errors and this is a synthetic multi-purpose `Runnable`, treat successful callback delivery as unresolved until confirmed against DEX instructions or runtime logs. Do not infer that a successful HTTP response necessarily reaches one of the three callback overrides. The `jCA` dependency used by `o.jCf` declares JSON/array/stream parsing methods, not a callback method. The APK-wide class-hierarchy index identifies `C21584jCz` as a `jCA` implementation, but that class is outside the focused `classes4.dex` source bundle and its implementation has not yet been reviewed. That leaves open whether successful parsing causes a separate downstream state update.
5. The three direct callback implementations are:
   - `o.jDg` — `HYDRATION_COMPLETE`; follows hydration results, including the `AD_BREAK_UNAVAILABLE` case, into cache/timeline follow-up work.
   - `o.jIq` — `LIVE_AD_BREAK`; records result metadata and updates cached ad-break data, and may schedule further prefetch.
   - `o.jIr` — `LIVE_ADS_MANIFEST`; records the result and updates auxiliary manifest/cache data.
6. The corresponding `C0262jIl` methods set up `PREFETCH` and `AUX_MANIFEST` metadata and call the request adapter. These are manifest/prefetch and hydration paths, not proven playback start/stop decisions.

### Passive runtime probe

`AdBreakCallbackProbe` implements five read-only hook points on the exact verified build:

- `o.jCf.e(JSONObject, o.gON)` and `o.jCf.d(JSONObject, Status)`: record that a success/status response has been queued for Handler processing.
- `o.jDg.d(o.jOq)`, `o.jIq.d(o.jOq)`, and `o.jIr.d(o.jOq)`: record callback entry and whether the original callback returned normally or threw.

The bridge log and callback log include callback class name and an in-process identity hash so queued response work can be correlated with a callback invocation **when one occurs**. A queued bridge event without a subsequent callback event is a useful observation, not by itself proof of a dropped callback: the decompiled success branch is currently ambiguous. The probe does **not** log response JSON, ad payloads, status contents, account data, or URLs. Every interceptor calls `chain.proceed()` unchanged and rethrows callback exceptions unchanged. Diagnostic logging is non-throwing. The observer has a hard 200-log-event limit, an exact classes4.dex SHA-256 gate, and remote-preference default `false`. Unknown builds and partial hook installation fail closed.

This test is intentionally diagnostic only. It does not block, skip, modify, or fake any request, response, ad, playlist item, or player event. It also does not prove that those callback paths cover all VOD or live ad types; controlled device playback scenarios are still needed to determine which callbacks fire in practice.

### Build and validation status

The source prototype and Android CI setup use compile SDK 37, Gradle 9.5.1, Java 17, and the Android SDK platform package `android-37.0`. The final source revision (`e5f4035d02e3cc1fbab9d7717d75e068faddb80a`) built successfully in GitHub Actions run [45416876404](https://github.com/ChatGPT-Fun/project-scarlet/actions/runs/45416876404). Its debug APK artifact is `project-scarlet-passive-observer-debug` (artifact ID `14930899514`, SHA-256 `1bebda708574b6d770d732bb47ec45a4242488c5df23c975fd564017b362463a`). The extracted APK is 906,961 bytes with SHA-256 `5c9057ee1f18be1c063b5d57ce2834611a9b35ef8d8ca695d5516a98a30b973b`. Its packaged metadata was inspected: min/target API 102, static scope `com.netflix.mediaclient`, and the expected `ScarletModule` entry point. The observer implementation and its target symbols are present in the built DEX files. This verifies compilation and packaging, not runtime compatibility: the module has not been installed into a device's LSPosed/Netflix process, and no on-device playback or log capture has been performed.

### Remaining unknowns

- Which player state transition consumes hydrated break data and actually enters ad playback.
- Whether the three callback types fire for VOD pre-roll, mid-roll, post-roll, live ads, or only subsets of those scenarios.
- Whether there are other callback subclasses outside the verified exact-build hierarchy in future Netflix versions.

No suppression hook should be selected from the current trace.

## First on-device passive-observer capture (2026-11-24)

The first user-supplied Android log capture covers approximately 15:57:10–15:59:25 local device time. It was filtered to Project Scarlet / LSPosed / Xposed-related tags, so it is not a complete Netflix process log.

### What the capture confirms

- Project Scarlet loaded in the main `com.netflix.mediaclient` process with Xposed API 102.
- All five observer hooks installed successfully: both `o.jCf` response-dispatch entry points and the three callback handlers.
- At 15:57:23.774, the success bridge hook recorded `phase=result_queued` for callback `o.jDg`, identity hash `175999519`.
- At 15:57:23.780, `o.jDg.d(o.jOq)` entered with the same callback identity and returned normally.
- The event is therefore runtime evidence that this particular success-response path did reach the hydration-completion callback, despite the unresolved-looking success branch in JADX. This resolves that uncertainty for one observed `o.jDg` result only; it does not prove the other callback types or all request variants behave identically.

### What the capture does not establish

- No `status_queued`, `o.jIq`, or `o.jIr` event appears in this capture. Only one result/callback triplet is present.
- There are no test-phase markers identifying when the seek, mid-roll, episode transition, or pre-roll occurred. The observed callback cannot be confidently attributed to the user's mid-roll or next-episode pre-roll.
- The framework explicitly skipped injection into two Netflix isolated processes, `com.netflix.mediaclient:c:o.dQb` and `com.netflix.mediaclient:a:o.dQc`. The probe was therefore active in the main process, not those isolated processes. This is a coverage gap, not proof that either child process handles ad requests.
- Because the capture was filtered, it cannot be used to rule out relevant Netflix events logged under other tags.

### Next runtime-test requirement

Repeat a short controlled playback test with a full, unfiltered `adb logcat -v threadtime` capture and explicit timestamp markers for playback start, seek toward the mid-roll, mid-roll ad start/end, next-episode selection, and pre-roll start. Then determine whether callback activity occurs in the main process or an isolated child process before expanding the hook scope. Do not add a behavior-changing hook based on this single event.

## Second on-device capture: mid-roll and next-episode pre-roll (2026-11-24)

A full, unfiltered `adb logcat -v threadtime` capture was supplied. It contains 28,720 log lines spanning approximately 16:03:45–16:06:49 device time (about 4.39 MB). This is a derived summary only; the raw log is not committed because it includes device/network identifiers and a Widevine DRM key-request payload.

### Runtime callback observation

Exactly one Project Scarlet observer triplet appears in this capture:

- 16:04:54.035 — `phase=result_queued`, callback `o.jDg`, identity `223116372`, result type `o.gOR`.
- 16:04:54.043 — `phase=callback_enter` for the same callback identity.
- 16:04:54.043 — `phase=callback_return` for the same callback identity.

No `status_queued`, `o.jIq`, or `o.jIr` event appears. The callback completed normally. The runtime result object is logged as class `o.gOR`; the bridge method's declared second-parameter type is `o.gON`. These names describe the declared parameter and the concrete runtime object respectively, so they are recorded separately rather than assumed to be aliases or a mismatch.

### Correlation with user-marked playback stages

The first episode-change attempt is explicitly corrected by the user marker `CORRECTION_PREROLL_NOT_STARTED`; do not count the earlier `PREROLL_STARTED` marker as a real pre-roll.

The observed hydration result is temporally associated with the later mid-roll sequence:

| Device time | User marker / observer event |
| --- | --- |
| 16:04:50.667 | `MIDROLL_SEEK` |
| 16:04:54.035 | Hydration result queued for `o.jDg` |
| 16:04:54.043 | Same `o.jDg` callback entered and returned |
| 16:05:13.684 | `MIDROLL_AD_STARTED` |
| 16:05:46.263 | `MIDROLL_AD_2_OF_3` |
| 16:05:54.633 | `MIDROLL_AD_3_OF_3` |
| 16:06:10.801 | `MIDROLL_AD_END` |
| 16:06:24.919 | Confirmed `NEXT_EPISODE_SELECTED` |
| 16:06:24.964 | Confirmed `PREROLL_STARTED` |
| 16:06:48.487 | `PREROLL_END` |

The `o.jDg` hydration callback completed about 19.6 seconds before the mid-roll-start marker. This is a strong temporal association with mid-roll preparation, but the log does not expose the response payload or a break identifier, so it does not prove that this callback supplied the exact ad pod that played.

No observer event occurs around the confirmed pre-roll interval (16:06:24.919–16:06:48.487). Therefore, this probe did not observe the pre-roll through the currently instrumented bridge/callback methods in this capture. This does not prove that pre-roll has no hydration/prefetch path: it may use another callback/request path, cached data, or a process not covered by this observer.

### Capture and process coverage caveats

- The full capture starts at 16:03:45, while Netflix main process PID 23894 and the passive observer were already running. The event counter resumes at `#4`, following `#1–#3` in the previous capture. Consequently, this file does not include fresh Netflix process initialization or the initial LSPosed hook-installation sequence.
- The log includes a UID-10455 process (PID 29867) being killed at 16:03:48, but does not identify its process name. Do not label it as an isolated Netflix process without additional evidence.
- The previous startup capture showed two Netflix isolated processes skipped by the Vector framework. This full capture cannot establish whether those processes existed, were active, or would carry the pre-roll request during the tested interval.
- The playback markers are shell-generated timestamps. The first `PREROLL_STARTED` marker was corrected by a later explicit `CORRECTION_PREROLL_NOT_STARTED`; the second pre-roll marker pair is the one to use for correlation.

### Next test

This requirement is addressed by the force-stop/relaunch capture documented in the next section. It confirms main-process injection and explicitly records Vector skipping two isolated Netflix child processes. The remaining work is to map those child services to their request responsibilities; do not expand hook scope until that relationship is established.

**Decision:** the passive probe now has on-device evidence of a successful hydration callback temporally associated with a mid-roll. It has no observed pre-roll callback yet. No behavior-changing hook is justified.


## Third on-device capture: force-stop/relaunch and cold-start playback (2026-11-24)

A full, unfiltered logcat capture was uploaded as two ordered Dropbox splits and reassembled as `part-00` followed by `part-01`. The combined capture contains approximately 49,030 lines and spans 16:12:20.912–16:15:27.786 local device time. It includes Netflix process startup, Vector/LSPosed diagnostics, the passive observer, and user-generated playback markers. The raw log is not committed because it contains device/peripheral identifiers and sensitive system/DRM-adjacent records.

### Main-process startup and observer installation

- At 16:12:26.066, ActivityManager force-stopped `com.netflix.mediaclient` and killed the pre-existing main process PID 2493.
- PID 3059 was started as the Netflix main process at 16:12:28.971. Vector marked `com.netflix.mediaclient` for injection, loaded its Xposed framework, and loaded Project Scarlet with Xposed API 102.
- At 16:12:29.299, PID 3059 logged successful installation of the passive ad-break observer (response dispatch plus the three callback handlers).
- At 16:12:30.242, ActivityManager reported that main process PID 3059 had died while foreground/top. PID 3233 was started as the replacement main process at 16:12:30.270; Vector again loaded the Xposed framework and Project Scarlet, and the observer installation completed at 16:12:30.506.
- The capture contains no corresponding `FATAL EXCEPTION`, native fatal-signal/tombstone entry, or explicit crash diagnostic explaining PID 3059's death. The cause is therefore unknown. The timing alone does not establish that Project Scarlet or its hooks caused the process to exit.
- PID 3233 remained the observed main process for the subsequent playback markers and callback event.

### Child-process and isolated-process coverage

The capture shows multiple child-service process launches in two waves:

| Netflix process | PIDs | Vector / Project Scarlet evidence |
| --- | --- | --- |
| `:c:o.dQb` | 3148, 3319 | Vector explicitly logged “Skipping injection” because each was an isolated process (UIDs 99103 and 99105). No Scarlet initialization in either process. |
| `:a:o.dQc` | 3211, 3388 | Vector explicitly logged “Skipping injection” because each was an isolated process (UIDs 99104 and 99106). No Scarlet initialization in either process. |
| `:e:o.dQh` | 3180, 3321 | Started with isolated-UID notation `u0ai100` / `u0ai101`. The capture contains neither a matching Vector skip/injection decision nor a Project Scarlet initialization line for these PIDs, so their injection state is unresolved. |

All of these child service processes were later killed by ActivityManager with the reason `isolated not needed`. Separately, Vector logged that it skipped the `com.netflix.mediaclient_zygote` process because it had no app data directory; that app-zygote message is not itself proof about the injection status of its service children.

This is direct evidence that the current observer does not cover at least the `:c:o.dQb` and `:a:o.dQc` processes. It does **not** establish that either process handles ad hydration or playback. The `:e:o.dQh` process is an additional process-coverage question, not a confirmed skip.

### Runtime callback and playback correlation

Exactly one observer triplet appears in the combined capture:

- 16:13:10.469 — PID 3233: `phase=result_queued`, callback `o.jDg`, callback identity `22032747`, runtime result type `o.gOR`.
- 16:13:10.476 — PID 3233 / callback thread 3740: `phase=callback_enter` for the same callback identity.
- 16:13:10.476 — same callback identity: `phase=callback_return`.

No `status_queued`, `o.jIq`, or `o.jIr` event appears in this capture.

The callback aligns with the marked mid-roll sequence:

| Device time | Marker / observer event |
| --- | --- |
| 16:13:07.331 | `MIDROLL_SEEK` |
| 16:13:10.469 | `o.jDg` result queued |
| 16:13:10.476 | Same `o.jDg` callback entered and returned |
| 16:13:31.741 | `MIDROLL_AD_STARTED` |
| 16:14:18.342 | `MIDROLL_AD_ENDED` |
| 16:14:37.321 | `PAUSE_AD_START` |
| 16:14:46.092 | `PAUSE_AD_END` |
| 16:15:08.078 | `PREROLL_AD_START` |
| 16:15:23.517 | `PREROLL_AD_END` |

The callback was queued about 3.1 seconds after the mid-roll seek and returned about 21.3 seconds before the mid-roll ad-start marker. This is a repeated, stronger temporal association between `o.jDg` hydration completion and mid-roll preparation. The log still does not expose a break ID or response payload, so it does not prove that this result supplied the exact ad pod that played.

No observer event occurs during the marked pause-ad or pre-roll intervals. The pre-roll is therefore not observed through the currently instrumented bridge/callback methods in this run. It may use another request/callback route, cached data, or an uncovered process. The capture alone cannot distinguish those possibilities.

### Updated conclusions and next analysis

1. The observer reliably installs in the Netflix main process following a force-stop/relaunch. The installation is observed twice because the first main process (PID 3059) exits and is replaced by PID 3233; the reason for that exit is not established.
2. The `:c:o.dQb` and `:a:o.dQc` child processes are explicitly excluded by Vector because they are isolated. The `:e:o.dQh` process has no recorded Scarlet initialization and no explicit Vector decision in this capture.
3. The `o.jDg` success-result callback is again observed in the main process shortly after a mid-roll seek and before the mid-roll ad begins.
4. The pause-ad and pre-roll markers still have no corresponding observer event.
5. No evidence yet identifies which child service performs `/playapi/android/adbreakhydration` or `/msl/playapi/android/prefetchLiveAds` work. The next useful step is static tracing of the service declarations/owners for `o.dQb`, `o.dQc`, and `o.dQh`, then mapping their request callers before deciding whether process-specific passive observation is needed.

**Decision:** keep the current observer unchanged and default-disabled. Do not expand LSPosed scope or implement suppression based on process names alone. The capture improves startup and process-coverage evidence, but it does not establish a safe ad-playback interception point.


## Full execution trace, pause-ad mechanism, isolated-process resolution, and blocker design (2026-11-28)

This section records findings verified directly against the full local JADX decompilation of Netflix `9.93.0` build `8 / 74889` (`decompiled/netflix-9.93.0/`, `classes4.dex` SHA-256 `46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76`, plus `classes6.dex` and `AndroidManifest.xml`), together with an additional passive-observer log capture (`scarlet_capture.log`) and the resulting LSPosed API 102 hook implementation.

### Fourth passive-observer capture (`scarlet_capture.log`)

A filtered passive-observer capture spanning `11-28 02:33:22.571–02:36:24.074` (Netflix main process PID `31453`, Xposed API `102`, `AdBreakCallbackProbe` only) repeats the exact pattern seen in the 2026-11-24 captures:

| Device time | Marker / observer event |
| --- | --- |
| 02:33:22.630 | Passive `AdBreakCallbackProbe` installed in `com.netflix.mediaclient` |
| 02:34:06.272 | `MIDROLL_SEEK` |
| 02:34:09.388 | `adbreak_probe#1 phase=result_queued callback=o.jDg callbackId=265251397 resultType=o.gOR` |
| 02:34:09.394–02:34:09.395 | `adbreak_probe#2` / `#3` `o.jDg` `callback_enter` and `callback_return` |
| 02:34:40.966–02:35:16.966 | `MIDROLL_AD_STARTED` → `MIDROLL_AD_ENDED` |
| 02:35:28.632–02:36:01.312 | `NEXT_EPISODE_SELECTED` → `PREROLL_STARTED` → `PREROLL_ENDED` (no `o.jDg` event) |
| 02:36:15.730–02:36:24.074 | `PAUSE_AD_START` → `PAUSE_AD_END` (no `o.jDg` event) |

Full static tracing now explains all three observations cleanly.

### Full VOD request-to-playback execution trace (9.93.0 build 74889)

#### Single shared VOD ingestion entry point: `o.jHW.a(...)`

Netflix 9.93.0 ships two player engines, both in `classes4.dex`, and both ingest VOD manifest ad breaks through one shared repository method on `o.jHW`:

```java
public final C21740jIt a(long j, C21566jCh c21566jCh, String str, String str2, jOV jov, List list)
```

(`jHW.java:232–240`, runtime descriptor `o.jHW.a(long, o.jCh, String, String, o.jOV, List) : o.jIt`, where `o.jCh` serializes `com.netflix.mediaclient.service.player.manifest.Adverts` and `o.jIt` / `C21740jIt` implements `o.jHU`.)

`o.jHW.a(...)` itself returns `null` whenever `c21566jCh == null` or `c21566jCh.adBreaks` is `null` or empty (`jHW.java:234–236`). Otherwise it instantiates `C21740jIt`, stores it in `this.e` keyed by playable ID `j`, and returns it.

Both player engines explicitly support a `null` return value as their native ad-free path:

1. **Legacy `ExoSessionPlayer` (`o.jPp` / `C21865jPp`) → `o.jHP` (`AdsPlaygraphBroker`) / `o.jFU` (`LivePlaygraph`)**:
   - At `C21865jPp.java:1443–1446`, VOD manifests call `c21865jPp2.ac.a(...)` and compute `listB = c21740jItA != null ? c21740jItA.b() : null`.
   - When `c21740jItA` is `null` (`listB == null`, `b3 == 0`), `o.jPp` skips ad-manifest parsing/registration (`C21865jPp.java:1453–1478`) and skips playgraph ad-break rewriting (`C21865jPp.java:1447–1498`), proceeding with normal content playback.
   - Downstream `o.jHP` (`AdsPlaygraphBroker`, `jHP.java:99, 166, 219, 295, 737, 807, 1013`) and `o.jFU` (`LivePlaygraph`, `jFU.java:82, 116, 412`) null-check `jhw.b(j)`.
2. **`PlaygraphPlaybackSession` (`o.jQr` / `C21894jQr`) → `o.jRG` (`ContentPlaygraphMediaSource`) / `o.jQT` / `o.jQX` (`NetflixAdsLoader`)**:
   - At `jRG.java:1834–1851`, VOD manifests call `jqt.e.a(...)` (via `jQT.e : jHW`).
   - When `jhu == null`, `jRG` assigns `jqxC = null` and `this.h = null` (`jRG.java:1837–1850`), skipping `o.jQX` (`NetflixAdsLoader`) construction, Media3 ad-group insertion (`C4921bvJ`), and hydration scheduling entirely.
   - `C21894jQr` (`jQr.java:267, 617`) and `jRG` (`jRG.java:247, 1851, 2048`) guard `jHU` / `jQX` references with null checks.

#### Unified coverage of pre-roll, mid-roll, post-roll, and multi-ad pods

Every VOD break type enters through `C21566jCh.adBreaks` (elements of `C21561jCc`, `com.netflix.mediaclient.service.player.manifest.AdBreak`) into `C21740jIt.<init>` (`C21740jIt.java:129–140`), which maps each break by `locationMs` into a `jHA` (`AdBreakData`):

- **Pre-roll**: `locationMs == 0` and/or `isPreroll == true` (`C21561jCc.java:26–27`).
- **Mid-roll**: `0 < locationMs < contentDurationMs`.
- **Post-roll**: `locationMs >= contentDurationMs`.
- **Multi-ad pods**: `C21561jCc.ads` (`List` of ad entries, converted into `jHF` segments via `jHJ.b.b(...)` at `C21740jIt.java:135` and `jHW.java:82`).

#### Why on-device captures saw `o.jDg` fire only for mid-rolls

The decompiled hydration state machine resolves the long-standing question from the 2026-11-24 and 2026-11-28 captures:

- **Pre-roll (pre-hydrated in manifest)**: VOD pre-roll entries arrive in the initial playback manifest with `C21561jCc.ads != null`. In `C21740jIt.<init>` (`C21740jIt.java:138`), `jHA.g` (`hydrated`) is initialized to `c21561jCc.ads != null || c21561jCc.embedded`, which evaluates to `true`. Because `jHA.b()` (`jHA.java:102–104`, "needs hydration") returns `!(l || g || p)`, a pre-hydrated pre-roll has `jHA.b() == false` and is scheduled directly into the playgraph without calling `/playapi/android/adbreakhydration` or `o.jDg`.
- **Mid-roll (hydrated on demand)**: VOD mid-rolls arrive in the manifest with `ads == null` (`jHA.g == false`, `jHA.b() == true`). Hydration (`o.jHW.b(long, long, InterfaceC21719jHz)` → `C21721jIa` → `C21589jDd.c(...)` → `/playapi/android/adbreakhydration` → `o.jDg.d(o.jOq)` → `C21722jIb` → `jHW.b.a(...)` / `jHB.c(...)`) is triggered in two places in `o.jHP`:
  1. **Scheduled 120 seconds before the break**: `jHP.a(...)` (`jHP.java:1055–1056`) computes `jLongValue2 - 120000` (clamped to `>= 3000ms`) and registers a timeline action using `C14988gqr` case `5` (`C14988gqr.java:132–138`), which checks `jha2.b()` and calls `jhw.b(this.c, jha2.m, null)`.
  2. **Seek across an unhydrated break**: `jHP.b(PlaylistTimestamp)` (`jHP.java:598–658`, specifically lines `644–655`) detects a seek landing on or crossing a `PRE_AD_PADDING` segment whose `jHA.b()` is `true`, snaps playback to `PRE_AD_PADDING`, and calls `jhw.b(lValueOf.longValue(), jLongValue2, jht)`. This directly matches the `MIDROLL_SEEK` → `o.jDg` sequence observed in all three mid-roll captures.
  (In the `PlaygraphPlaybackSession` engine, `jQX.c(long)` at `jQX.java:136–180` similarly calls `this.g.b(...)` when `jhaD != null && !jhaD.g && jhaD.b()`.)
- **Pause ads**: Pause ads do not use the `exostreaming` ad-break hydration pipeline (`o.jHW`/`o.jCf`/`o.jDg`) at all; they run on a separate UI/GraphQL-Pinot subsystem described below.

#### Live / DAI streams intentionally excluded (`o.jHW.b`)

Live and DAI playback ingest breaks through a separate 6-argument overload on `o.jHW`:

```java
public final jHU b(long j, jCU jcu, jOV jov, List list, boolean z, boolean z2)
```

(`jHW.java:242–252`, constructing `C21725jIe` when `daiSupported == true` or `C21742jIv`). Unlike `o.jHW.a(...)`, `o.jHW.b(...)` never returns `null`, and callers such as `C21865jPp.java:1432–1439` dereference `jhuB.k()`, `jhuB.l()`, and `jhuB.b()` unconditionally without null checks. Furthermore, live-edge embedded ad breaks cannot be time-skipped ahead of real time. Project Scarlet therefore **deliberately leaves `o.jHW.b(...)` unhooked**.

### On-Pause display ads mechanism (independent of normal pause controls)

The earlier static conclusion that `OnPauseButtonClick` / `OnPauseClicked` (`o.nqw$d`, `o.kZm$d`, `o.lTS$d`, `o.nnd`) are normal UI controls remains valid—those must not be hooked. The actual On-Pause ad trigger lives downstream of normal pause handling in `C30869nhk` (`PlayerFragment`, `classes4.dex`):

1. **Event creation in `C30869nhk` (`C30869nhk.java:575–678`)**:
   - After normal pause execution completes, `PlayerFragment` builds a nullable `PauseAdsPlayerData` (`com.netflix.mediaclient.ui.pauseads.api.screen.PauseAdsPlayerData`).
   - Netflix natively sets `pauseAdsPlayerData = null` for non-`AD_SUPPORTED` tiers (`bK.d.get() != FeatureExperience.AD_SUPPORTED`), during an active in-stream ad break (`by.e(...) != null`), on kids profiles (`BrowseExperience.e()`), live/special playback (`zAj`, `!c30850nhR.a`), Moments/bookmarks (`DiscretePlayType.MY_NETFLIX_BOOKMARKS`), or when required identifiers (`playbackContextId`, `Playable`, `videoId`, `unifiedEntityId`) are missing.
   - Only when eligible does it instantiate `new PauseAdsPlayerData(...)` (`C30869nhk.java:660`).
   - It then dispatches `dvj2.e(AbstractC31051nkh.class, new AbstractC31051nkh.V(pauseAdsPlayerData))` (`C30869nhk.java:677`), where `o.nkh$V` (`AbstractC31051nkh.V`, `AbstractC31051nkh.java:1532–1560`) is `PlayerPaused(pauseAdsPlayerData)` storing `public final PauseAdsPlayerData e`.
2. **Complete audit of `o.nkh$V` consumers in `classes4.dex`**:
   - `C30994nkC` (`C30994nkC.java:309–312`, partial-download / dialog handler) only checks `instanceof AbstractC31051nkh.V` and never accesses `V.e`.
   - `C31016nkY` (`PlayerPresenter`, `C31016nkY.java:1190–1193`) only checks `instanceof AbstractC31051nkh.V` and never accesses `V.e`.
   - **`C30978njn`** (`C30978njn.java:38–42`, the pause-ads flow adapter) is the **only** consumer that reads `((AbstractC31051nkh.V) abstractC31051nkh).e`. When non-null, it emits `new InterfaceC30666nds.e(pauseAdsPlayerData)` into `PauseAdsPrefetchPresenterImpl` (`C30642ndU`), which fetches pause-ad payloads via GraphQL/Pinot (`C30622ndA`), prefetches assets, and presents `PauseAdsScreen` / `ModularPauseAdsScreen` (`C30869nhk.java:4679–4690`). When `V.e` is `null`, `C30978njn` emits nothing, preventing both network fetches and overlay presentation while keeping normal pause/resume intact.

### Resolution of isolated child processes (`:c:o.dQb`, `:a:o.dQc`, `:e:o.dQh`)

Full-APK manifest and `classes6.dex` inspection resolves the isolated-process question raised in the 2026-11-24 captures:

- **Manifest declarations (`decompiled/netflix-9.93.0/resources/AndroidManifest.xml:1244–1262`)**:
  - `o.dQh` — `android:process=":e"`, `android:exported="false"`, `android:isolatedProcess="true"`, `android:useAppZygote="true"`
  - `o.dQb` — `android:process=":c"`, `android:exported="false"`, `android:isolatedProcess="true"`
  - `o.dQc` — `android:process=":a"`, `android:exported="false"`, `android:isolatedProcess="true"`
- **Implementation (`classes6.dex`, `o.dQ*` package)**:
  - `dQb` returns `new dQo()`; `dQc` decrypts an obfuscated byte array to reflectively instantiate an `IBinder`; `dQh` uses obfuscated byte-array string decryption and extensive reflection inside `onBind(Intent)`.
  - They are bound reflectively from `o.dQl` (`dQb`), `o.dQp` (`dQc`), and `o.dQQ` (`dQh`).
- **Assessment**: Android `isolatedProcess="true"` services run without network permissions and implement isolated integrity/anti-tamper probing. They have no involvement in ad hydration, playgraph assembly, or pause ads. Project Scarlet intentionally does not hook, reference, or interact with `o.dQb`, `o.dQc`, `o.dQh`, or any other `o.dQ*` class.

### Implementation decisions (LSPosed API 102)

Four independently configurable features are wired in `ScarletModule` (`app/src/main/java/dev/projectscarlet/hooks/ScarletModule.java`) and exposed in the Material 3 / Material You Manager `MainActivity` (`app/src/main/java/dev/projectscarlet/MainActivity.java`) via LSPosed Remote Preferences (`group = "project-scarlet"`):

| Feature | Preference key | Default | Hook target (`classes4.dex`) | Behavior |
| --- | --- | --- | --- | --- |
| `VodAdBreakBlocker` | `blockVideoAds` | `false` | `o.jHW.a(long, o.jCh, String, String, o.jOV, List) : o.jIt` | Returns `null` when `o.jCh.adBreaks` is non-empty, executing Netflix's native ad-free path in both `o.jPp` and `o.jQr`/`o.jRG`. Ad-free titles proceed unchanged; `o.jHW.b` (Live/DAI) is untouched. |
| `PauseAdBlocker` | `blockPauseAds` | `false` | `o.nkh$V.<init>(PauseAdsPlayerData)` | Forwards `null` via `chain.proceed(new Object[]{null})` when argument `0` is non-null, matching Netflix's native non-ad-tier `PlayerPaused(null)` event. |
| `AdBreakCallbackProbe` | `observeAdBreakCallbacks` | `false` | `o.jCf.{e,d}` and `o.{jDg,jIq,jIr}.d(o.jOq)` | Passive read-only observer; proceeds unchanged. |
| `AdPlaygraphProbe` | `observeAdPlaygraph` | `false` | `o.jHP.{c,b,b,e}` (`AdsPlaygraphBroker`) | Passive read-only observer of break insertion/removal/skip; proceeds unchanged. |

All four modules enforce the same safety invariants:

- **Default-disabled**: All preference keys default to `false`; `ScarletModule` refuses to install hooks if Xposed API `< 102` or `PROP_CAP_REMOTE` is unavailable.
- **Fixed Netflix-only scope (`dev.projectscarlet`)**: Module package is `dev.projectscarlet`, `META-INF/xposed/module.prop` enforces `minApiVersion=102`, `targetApiVersion=102`, and `staticScope=true`, `META-INF/xposed/scope.list` and `@array/xposed_scope` contain strictly `com.netflix.mediaclient`, and `ScarletModule` ignores non-`com.netflix.mediaclient` processes/packages in both `onModuleLoaded` and `onPackageReady`.
- **Exact build pinning & fail-closed**: Every module verifies the exact `classes4.dex` SHA-256 (`46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76` via `Netflix993Build.matches` / `AdBreakCallbackProbe`), validates expected classes/fields/signatures before hooking, and unhooks any partial handles on error.
- **Minimal, non-invasive scope**: No manifest mutation, no fabricated network responses, no dropped callbacks, no DRM/Widevine/authentication/entitlement changes, and no interaction with isolated integrity/anti-tamper processes.
- **Privacy-preserving bounded logging**: Logs are capped at `MAX_LOG_EVENTS = 200` per hook class and record only structural counts/flags/enum names, never tokens, URLs, JSON bodies, titles, or account identifiers.

### Verification status (strictly separated)

- **Static analysis (complete for 9.93.0 build 74889)**: All hooked and referenced classes, methods, constructors, fields, null-handling callers, pause-ad consumers, and isolated services were verified directly against the local JADX output of Netflix 9.93.0 build 74889.
- **Automated tests (static contracts & JVM unit tests)**: Static-contract regression tests (`tests/`) verify hook signatures, `dev.projectscarlet` packaging/static-scope locking, player-engine null safety, pause-ad consumer separation, and isolated-process non-interference against the decompiled sources; JUnit 4 unit tests (`app/src/test/`) verify `VodAdBreakBlocker` break summarization/suppression, `PauseAdBlocker` gating, and `Netflix993Build.matches` fail-closed behavior against synthetic APKs. These verify contracts and module logic, not live Netflix runtime execution.
- **Build verification**: The earlier passive-observer APK build passed in GitHub Actions (run `45416876404`); the updated `dev.projectscarlet` module with `VodAdBreakBlocker`, `PauseAdBlocker`, Material 3 / Material You Manager UI, and fixed Netflix-only scope is validated via Gradle (`:app:testDebugUnitTest` and `:app:assembleDebug`, automated in `.github/workflows/android-build.yml`).
- **Real device validation**: Prior on-device log captures (2026-11-24 and 2026-11-28 `scarlet_capture.log`) confirmed main-process injection and passive `AdBreakCallbackProbe` operation. On 2026-11-28, the user reported on-device verification confirming that adblock functionality works on Netflix `9.93.0` build `74889` (user-reported outcome; no raw blocker playback logcat capture is archived in the repo). Following this confirmation, the module was packaged under `dev.projectscarlet` with a Material 3 / Material You Manager UI, custom icon, and fixed Netflix-only static scope.

---

## Vector static-scope diagnosis, quiet default logging, and Netflix 9.93.0 theming architecture (2026-11-28)

### Vector static-scope findings (`JingMatrix/Vector` `main` @ `6f6b976e`)

Following a user report that Vector Manager did not automatically fix/lock scope onto Netflix, `JingMatrix/Vector`'s source code was inspected directly:

1. **Scarlet's `META-INF/xposed/*` metadata matches Vector's parser exactly**:
   - Vector's Manager (`ModuleDetection.kt:85–118`) and Daemon (`FileSystem.kt:273–305`) parse `META-INF/xposed/java_init.list` (`dev.projectscarlet.hooks.ScarletModule`), `META-INF/xposed/module.prop` (`minApiVersion=102`, `targetApiVersion=102`, `staticScope=true`), and `META-INF/xposed/scope.list` (`com.netflix.mediaclient`).
   - `AndroidManifest.xml`'s `xposedscope` meta-data is only read for legacy modules when `java_init.list` is absent (`ModuleDetection.kt:160`), so keeping `@array/xposed_scope` for legacy LSPosed forks does not conflict with Vector.
2. **Root cause of observed UX**:
   - In Vector (`ModuleDetection.kt:31–36`, `ScopeScreen.kt:450–458`, `ModuleDatabase.kt:226–278`), `staticScope=true` is intentionally an **upper-bound allowlist**, not an auto-selector: enabling a module leaves its scope empty until the user explicitly selects `com.netflix.mediaclient` and taps **Apply** (or approves a `requestScope` prompt). Once applied, Vector restricts the Scope picker to `scope.list` (`ScopeOrigin.Locked`) and the daemon (`ConfigCache.kt:282,331–336`, `ModuleDatabase.kt:293–299`, `ModuleAppService.kt:532–539`) prunes/refuses targets outside `scope.list`.
   - Older Vector builds did not enforce `staticScope=true` (`ConfigCache.kt:328`), allowing extra apps to appear or be checked in the picker.
3. **Mitigation**:
   - `ScarletModule` retains strict package checks in both `onModuleLoaded` and `onPackageReady` so non-`com.netflix.mediaclient` processes are always ignored even on older Vector builds.
   - `MainActivity` status hero copy now accurately instructs users to check Netflix and tap **Apply** in Vector Manager when scope is empty, and clarifies when extra apps are selected on older Vector builds.

### Quiet default logging and hidden Debug & Diagnostics settings

- Added `ScarletConfig.PREF_DEBUG_LOGGING` (`"debugLogging"`, default `false`).
- `VodAdBreakBlocker`, `PauseAdBlocker`, and `NetflixThemeEngine` gate all `Log.INFO` and `Log.WARN` diagnostics on `debugLogging` (capped at `MAX_LOG_EVENTS = 200` when enabled), keeping `Log.ERROR` for genuine unexpected hook-installation failures only. `ScarletModule` removes unconditional `Log.INFO` on process load and logs startup info only when `debugLogging` is enabled.
- `MainActivity` moves `debugLogging`, `AdBreakCallbackProbe`, and `AdPlaygraphProbe` into a hidden **Debug & Diagnostics** section (`section_debug_container`, `visibility="gone"` by default, persisted in local `SharedPreferences("scarlet_ui", MODE_PRIVATE)` key `"debug_settings_unlocked"` = `false`) unlocked by tapping `version_pill` 7 times and re-hideable via **Hide debug settings**.

### Netflix 9.93.0 UI theming investigation (`classes2.dex` + XML resources)

Full static analysis of `decompiled/netflix-9.93.0/` established how Netflix 9.93.0 resolves colors across both Jetpack Compose (Hawkins Design System) and legacy Android Views:

1. **Central Hawkins color resolvers (`classes2.dex`)**:
   - All 649 Hawkins color tokens implement `com.netflix.hawkins.consumer.tokens.Token$a` (extending `com.netflix.hawkins.consumer.tokens.Token`), exposing their unobfuscated semantic name via `Token.d() : String` and theme/appearance map via `Token$a.c() : Map<HawkinsTheme, Map<Appearance, Token$a$b>>` (`Appearance` enum `{Dark, Light}` in `classes2.dex`).
   - Only two classes in the entire APK read `Token$a$b`:
     - **Compose central resolver** — `o.fDg` (`C11401fDg.java`, `classes2.dex`): `public static final long e(Token.a, InterfaceC2835avO)` (1,395+ call sites; `o.avO` is Compose `Composer`). Returns Compose sRGB `Color` (`(colorLong & 63L) == 0L`, packed as `((long) argbInt) << 32`). Covers all Hawkins Compose components including player scrubber track/knob (`progress--surface-track`, `progress--surface-knob`), brand buttons/accents (`surface-product-brand`, `button--surface-brand*`, `tab-item--border-accent`), canvas/surfaces (`surface`, `surface-low`, `surface-mid`, `surface-high`, `dialog--surface`, `sheet--surface`), and foreground text/icons (`foreground`, `foreground-subtle`, `tab-item--foreground*`).
     - **Android View / `@ColorInt` Hawkins resolver** — `o.fRG` (`fRG.java`, `classes2.dex`): `public static final int a(Token.a)` (Base/Dark) and `public static int e(Token.a, Appearance, int)` (appearance-aware `@ColorInt`).
2. **Android Views & XML resources (`res/values/colors.xml`, `styles.xml`)**:
   - Verified 9.93.0 color resource IDs include `0x7f06003e` (`#e50914`, `colorAccent` and View player scrubber drawables), `0x7f0609d3` (pressed red), `0x7f060033` (`#000000`, window/toolbar/status bar), `0x7f06001c`/`0x7f060039` (`#121212`, bottom nav & system nav bar), `0x7f0604e4`/`0x7f0600ca` (low surfaces), `0x7f0602f4`/`0x7f0604e6`/`0x7f0600cb` (mid surfaces), `0x7f0600cc`/`0x7f0600cd` (high surfaces), `0x7f060a27`/`0x7f060985` (primary text/icons), and `0x7f06099a`/`0x7f0600d5` (secondary text/icons).
3. **Runtime architecture (`NetflixThemeEngine`, `ScarletTheme`, `ScarletThemeCss`, `ThemeEditorActivity`)**:
   - `ScarletTheme` & `ScarletThemeCss` (`dev.projectscarlet.theme`) are pure-Java (zero Android runtime dependencies), implementing 11 CSS custom-property tokens (`--accent`, `--accent-pressed`, `--on-accent`, `--scrubber`, `--background`, `--surface-low`, `--surface`, `--surface-high`, `--nav-bar`, `--text-primary`, `--text-secondary`), 7 curated presets, `:root` / bare CSS parsing with auto-derived secondary tokens, alpha-preserving `resolveHawkinsToken` (skipping transparent/scrim/overlay tokens), and `resolveResourceColor` (verified 9.93.0 IDs + Netflix-red fallback scoped strictly to app-package `0x7f06xxxx` IDs).
   - `NetflixThemeEngine` (`dev.projectscarlet.hooks`) gates on `Netflix993Build.matches(apkPath)`, validates `Token`, `Token$a`, `Appearance`, `o.fDg.e`, `o.fRG.a`, and `o.fRG.e` via reflection, fails closed with `pending` handle unhooking on error, hooks those three Hawkins methods plus both `Resources.getColor` overloads and `Activity.onResume` (tinting only opaque status/nav bars and dark window backgrounds), and never touches DRM, playback, or anti-tamper code.
   - `ThemeEditorActivity` + `NetflixPreviewView` provide a Material 3 Custom Theme Studio with presets, visual RGB/hex color picker, live CSS editor, and an interactive miniature Netflix preview.

### Updated verification status (strictly separated)

- **Static analysis**: Complete for Netflix `9.93.0` build `74889` (`classes2.dex`, `classes4.dex`, `classes6.dex`, `AndroidManifest.xml`, and XML color/style resources) and `JingMatrix/Vector` `main` (`6f6b976e`).
- **Automated tests (static contracts & JVM unit tests)**: Python static-contract tests (`tests/`) verify VOD blocker, pause-ad blocker, Hawkins theme-engine (`Token`, `Token$a`, `o.fDg.e`, `o.fRG.a/e`), isolated-process, quiet-logging, hidden-debug, and Vector scope invariants (both with and without local decompiled sources). JUnit 4 unit tests (`AdBlockerBehaviorTest` and `ScarletThemeTest`) verify blocker logic, fail-closed build gating, CSS parsing/formatting, 7 presets, Hawkins token mapping with alpha preservation, and 9.93.0 resource color mapping.
- **CI / build verification**: Validated via Gradle `:app:testDebugUnitTest` and `:app:assembleDebug` in `.github/workflows/android-build.yml`.
- **On-device validation**:
  - **Ad blocking**: User confirmed adblock functionality works on device on 2026-11-28 (Netflix `9.93.0` build `74889`).
  - **Custom Netflix Themes (`NetflixThemeEngine` & Theme Studio)**: Statically verified and JVM unit-tested only; **not yet tested on a real device**.

---

## Phase 2 theming expansion: video letterboxing lock, non-color Hawkins resolvers & Live Preview (2026-11-29)

Additional static reverse-engineering of Netflix `9.93.0` build `74889` resolved video letterboxing protection, non-color customization hooks, and real-app preview mechanics (see the full developer reference in **[docs/theming.md](../theming.md)**):

1. **Video letterboxing root cause & 3-layer `#FF000000` lock**:
   - In `PlayerActivity` (`classes4.dex`), `o.ngu` (`NonMemberPlayerActivity`, `classes6.dex`), and `o.mao` (`LightBoxActivity`, `classes4.dex`), every wrapper around the `SurfaceView` (`0x7f0b05f5` → `PlayerFragment` root `0x7f0b00a8` in `layout/0x7f0e0272` → `o.jfT` `PlaylistVideoView` in `classes3.dex` / `o.jfX` `SimpleVideoView` in `classes3.dex` → `o.jgo` `AspectRatioFrameLayout`) is transparent, so horizontal/vertical letterboxing and display-cutout bars fall through to `PhoneWindow`'s `DecorView` background. In addition, Moments Creation exit (`o.nkn:370`) paints `0x7f0b00a8` via `Resources.getColor(0x7f060033)`.
   - `NetflixThemeEngine` permanently locks player windows, system bars, `o.jfT.onAttachedToWindow()`, `o.jfX(Context)`, and `View.setBackgroundColor` on `0x7f0b00a8` to `#FF000000` under all themes (including light themes such as Catppuccin Latte `#EFF1F5`), while keeping player controls, scrubber (`progress--surface-track`/`knob`), and sheets/dialogs fully themeable.
2. **Verified non-color Hawkins & View hooks**:
   - `o.fDl.a(Token$c, o.avO):float` & `o.fDl.b(Token$c):float` (`classes2.dex`, 958 + 17 sites) for Compose corner radius (`border-radius`, skipping `>= 9999dp` circles, clamped `[0, 32]dp`), border width (`border-width`, keeping `0dp`, clamped `[0, 4]dp`), and spacing density (`space*`, never touching `viewport*`/`max-width` breakpoints).
   - `o.dSJ.c(View, int, boolean)` (`classes2.dex`) for View poster/boxart outline corner radius, `o.gTJ.<init>(o.gTG)` (`classes3.dex`) for legacy `NetflixTextButton` corner radius/stroke, `o.fDL.a(Token$d, o.avO):o.aXn` (`classes2.dex`) for Compose `TextStyle` (`o.aXn.c`), and `o.fRJ.e(View, Token$d)` (`classes2.dex`) for Hawkins View typography.
   - Elevation/drop shadows, bottom-nav height/pill shape, global `Resources.getDimension*`, animation duration/easing, and blind `RoundedCornerShape` hooking were verified as unreliable/unsuitable and intentionally excluded.
3. **In-Netflix Live Preview & Compose Snapshot recomposition**:
   - Cross-process Netflix UI inflation via `createPackageContext` is impossible (split APKs, Hilt DI, R8-obfuscated Compose). Instead, `NetflixThemeEngine` subscribes Hawkins Compose hooks to a single Compose `ParcelableSnapshotMutableState` (`o.ayz.d`/`o.ayw.a` in `classes.dex`) bumped on Remote Preferences updates and attaches a `PREF_PREVIEW_TOKEN`-authenticated Floating Preview HUD to non-player `DecorView`s, paired with the production-token `NetflixPreviewView` and 11 built-in presets (including the 4 official Catppuccin flavours) in `ThemeEditorActivity`.
   - **On-device status**: All Phase 2 theming, letterboxing, and Live Preview features are verified by Python static contracts and JVM JUnit 4 tests only; **not yet tested on a real device**.
