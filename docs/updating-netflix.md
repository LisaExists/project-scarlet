# Netflix Runtime Discovery

Project Scarlet resolves Netflix implementation targets from the installed APK at runtime. The Netflix process no longer depends on matching a release-specific `classes4.dex` SHA-256 against a built-in profile before any hooks can run.

This document describes the DexKit migration currently implemented in the `feat/dexkit-runtime-discovery` branch. It also distinguishes the hook areas already migrated from areas that still need resolvers.

## Runtime lifecycle

1. **Netflix starts.** `ScarletModule` receives the target app's `ClassLoader` and installed APK `sourceDir`.
2. **Fingerprint and cache check.** The resolver computes SHA-256 over the complete installed APK. The stored JSON cache is considered only when its fingerprint matches.
3. **Cold discovery.** On a cache miss, DexKit opens the installed APK and searches DEX data using semantic strings and structural matchers.
4. **Validation.** Candidate results must be unique, loadable through Netflix's class loader, and satisfy their expected parameter/field layout. Ambiguous or incomplete matches are rejected.
5. **Direct target handoff.** The resolver passes live `Method` and `Class<?>` objects to the hook components. It does not serialize executable objects; the cache stores symbol names and rebinds them on the next process start.
6. **Fail closed.** Missing targets, changed signatures, or ambiguous candidates leave the corresponding hook unavailable. Partially installed hook sets are rolled back.

An APK update changes the fingerprint and forces a new discovery pass. Netflix version names and version codes are displayed as informational metadata only; they are not compatibility gates.

## Targets currently resolved

| Target | Discovery evidence | Runtime use |
| --- | --- | --- |
| VOD ad-ingest method | `HydrationRequestObservation(locationMs=` plus a six-parameter signature check | The returned `Method` is passed directly to `VodAdBreakBlocker`. |
| Pause-ad event class | `PlayerPaused(pauseAdsPlayerData=` | The returned `Class<?>` is passed directly to `PauseAdBlocker`; the payload constructor is checked by type and uniqueness. |
| Playgraph broker class | `AdsPlaygraphBroker` | The returned `Class<?>` is passed directly to `AdPlaygraphProbe`. Its methods are resolved by unique parameter and return types, not obfuscated method letters. |
| Pause metadata class | `bookmarkMs` | Discovered and cached as a runtime class symbol; further feature-specific consumers can be added without a version map. |
| VOD segment class | `PlaylistTimestamp` | Discovered and cached as a runtime class symbol; not yet used as an independent hook target. |

The playgraph observer currently resolves these method shapes on the broker class: `void(long, List)`, `void(long, ArrayList)`, `void(int, long, long)`, and `void(long, long)`. Every shape must identify exactly one declared method. If Netflix changes a shape or introduces an ambiguous overload, the observer refuses to install.

## Cache format and validation

The cache contains a JSON map of symbolic keys to class/method names. A separate preference stores the full APK SHA-256. At process startup:

- the APK is fingerprinted again;
- cached class names are loaded with the current Netflix `ClassLoader`;
- the cached VOD method is rebound and its complete signature is rechecked;
- missing or unresolvable cache entries invalidate the cache and trigger a fresh DexKit scan.

Do not put `Class`, `Method`, or other runtime objects in preferences. They belong to the current process and class loader only.

## Manager status

The Manager's old mapping importer, paste flow, reset action, and remote mapping updater have been removed from the runtime-discovery branch. The status card now displays the last discovery cache count and APK fingerprint. The cache count is historical until Netflix starts and validates it against the currently installed APK.

The old `NetflixMappingProfile` type remains as a temporary compatibility adapter for hook components that have not yet been converted. Legacy registry/update tooling may still exist in the repository, but it is no longer consulted by the Netflix process bootstrap or active hook components.

## Areas not yet migrated

DexKit can find DEX classes and methods; it does not, by itself, resolve AAPT2 resource IDs. The following work is still required before those feature groups can be considered runtime-discovered:

- **Theme engine:** resolve Hawkins color/dimension methods and player activity/overlay classes semantically; resolve Android resource IDs separately.
- **UI declutter:** resolve row/presenter/feature classes and hook methods with feature-specific signature checks.
- **Playback QoL:** resolve skip-intro/recap, post-play, advisory, brightness, and subtitle targets independently.
- **Optional callback diagnostics:** discover the bridge, callback base, result-envelope, and implementations before enabling those hooks.

Until each feature has its own validated targets, it must remain unavailable rather than falling back to an old version map or hard-coded obfuscated name.

## Adding a new resolver

1. Identify a stable semantic string, annotation, interface relationship, or structural signature that survives obfuscation.
2. Use DexKit to obtain candidates and require a unique match. Do not select the first result.
3. Resolve the candidate with the installed Netflix class loader.
4. Validate the complete method/constructor/field shape needed by the hook, including uniqueness.
5. Add the symbolic name to the discovery cache and the live `Result` object.
6. Pass the live `Method`, `Constructor`, `Field`, or `Class<?>` directly to the hook component. Avoid re-looking it up by an obfuscated name.
7. Add contract tests for the semantic anchor, structural validation, cache rebinding, ambiguity handling, and fail-closed behavior.

A new feature must not require adding a Netflix version/hash entry. If the semantic evidence is not strong enough to distinguish one target safely, leave that feature disabled and improve the resolver rather than guessing.

## Verification

The pull-request Android workflow runs the Python source contracts and JVM tests, assembles the debug APK, and uploads the APK as an Actions artifact for PR testing. Static APK-analysis jobs are supplemental; they do not publish or install builds.

Before testing a new Netflix release on a device, verify the runtime-discovery logs and enable one migrated hook at a time. A successful build only proves the module compiles and its tests pass; it does not prove a semantic anchor still matches the current Netflix release.
