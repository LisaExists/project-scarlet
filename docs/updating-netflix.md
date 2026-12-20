# Netflix Runtime Discovery

Project Scarlet resolves Netflix implementation targets from the installed APK at runtime with DexKit. There is no release-specific mapping JSON, built-in obfuscated-name registry, or classes4.dex compatibility gate. The resolver is intentionally conservative: features whose full target contract cannot be uniquely established remain disabled rather than falling back to an old profile.

## Runtime lifecycle

1. **Process entry.** ScarletModule receives the Netflix package's installed APK path and ClassLoader.
2. **Fingerprint.** The resolver computes SHA-256 over the complete installed APK. A cached symbolic result is considered only when its fingerprint matches.
3. **Semantic discovery.** On a cache miss, DexKit searches DEX data using stable strings, class relationships, and structural method/field matchers.
4. **Structural validation.** Candidates must be unique, loadable through Netflix's current class loader, and match the expected parameter, return, constructor, or field shape. Ambiguous results are rejected.
5. **Live target handoff.** The resolver passes Class, Method, Field, and Constructor objects to feature engines. Executable objects are never persisted; cache names are rebound through the current class loader at process startup.
6. **Fail closed.** Missing or changed targets leave only the dependent feature unavailable. Hook installation is transactional: partially installed sets are rolled back.

An APK update changes the fingerprint and forces a fresh discovery pass. Netflix version names and version codes are informational only; they are not compatibility gates.

## Discovery coverage

The resolver contains semantic anchors for these target families:

- **Ad handling:** VOD ad-ingest, pause-ad event and metadata, VOD segment, and playgraph broker.
- **Hawkins theming:** color, dimension, typography, and view-token resolvers.
- **Compose theming:** text styles, font weight/family, text units, snapshot state, corner/shape, border, spacing, and padding primitives.
- **Android Views and Epoxy:** outline providers, Netflix button and image-border components, text views, and item decorations.
- **UI declutter:** Pinot/DEPP element accessors, generic child-list interface, section/logging data fields, the paired DEPP skip registry predicate, Billboard controllers, the Home content-menu builder, BottomTab implementations, and the PlayerFeatureFlags Moments constructor. The 9.96.1 APK's skip predicate is identified structurally by its element-type `Set` and paired filter-interface resolver; runtime behavior still needs device validation.
- **Playback QoL:** player UI/top-bar state, content advisory, brightness state/events, post-play experience, and action-event models.

Discovery stores symbolic keys owned by Project Scarlet. NetflixRuntimeTargets holds the current process's live objects and semantic symbol map. Consumers receive this object directly; no hook component resolves a target by looking up a version-specific profile.

## Structural checks and ambiguity policy

A semantic string is only a candidate generator, not sufficient proof by itself. Each resolver applies additional checks:

- unique candidate count;
- expected superclass/interface where applicable;
- method arity, parameter types, and return type;
- field type and collection element shape where applicable;
- current class-loader rebinding;
- executable target accessibility and declaring class.

If a candidate set contains zero or multiple valid matches, that symbol is omitted. Each feature engine verifies the complete target set it needs before installing hooks. This prevents a partial or guessed match from enabling a feature.

The VOD ingest target is handed to VodAdBreakBlocker as a live Method. Pause-event and playgraph broker classes are handed to their respective components as live Class objects. Playgraph methods and VOD manifest fields are resolved structurally rather than by obfuscated member letters.

## Cache format

The cache is a JSON object containing a numeric resolver-schema marker and Scarlet semantic keys mapped to discovered class/member names. The current schema is version 9; increment it whenever target resolution or rebinding semantics change. A separate preference stores the complete APK fingerprint. At process startup:

- fingerprint the installed APK again;
- reject the cache if the fingerprint or resolver-schema marker differs;
- load cached classes with the current Netflix ClassLoader;
- rebind methods, fields, and constructors;
- rerun structural validation before exposing the target set;
- perform a cold DexKit scan if the cache is stale or incomplete.

Callback implementations are discovered from concrete, non-static methods accepting the semantically resolved ad-break result envelope. The former release-specific callback base-class name is not required.

The DEPP skip predicate is selected from boolean element methods only when its declaring class also owns a non-static `Set` of element types and a paired element-to-filter-interface resolver. This excludes unrelated type classifiers, logging adapters, and feature-specific predicates.

Never persist reflected runtime objects. They are scoped to the current process and class loader.

## Theme resource roles

Android resource IDs are not treated as stable across APK releases. The theme engine resolves resource roles from the currently loaded Netflix resources and their semantic entry names. Unknown resources are left unchanged. Color-state-list handling also rejects stateful selectors and non-app color resource types. Video player letterboxing remains pure black.

## Manager and backup behavior

The Manager displays runtime-discovery cache state and the last APK fingerprint. It no longer offers mapping import, paste, reset, or remote mapping update actions.

Older .scarlet.json backups may contain a customMappingJson field. That field is ignored during import; executable targets are always rediscovered from the installed Netflix APK. New backups do not export custom mappings.

## Adding a resolver

1. Identify a stable semantic string, annotation, interface relationship, superclass, or structural signature.
2. Use DexKit to generate candidates. Never select the first result.
3. Require a unique candidate after applying all structural checks.
4. Resolve the candidate with the installed Netflix class loader.
5. Add a Scarlet-owned symbolic key and store the live reflected object in NetflixRuntimeTargets.
6. Pass the live target to the feature engine. Do not re-look it up by an obfuscated name.
7. Add tests for the semantic anchor, structural checks, ambiguous matches, cache rebinding, and fail-closed behavior.

A new Netflix version must never require adding a version/hash mapping entry. If the evidence is not strong enough to distinguish one target safely, omit the symbol and keep the dependent feature disabled.

## Play Store analysis workflow

The three Netflix analysis workflows acquire the current base APK from Google Play using the same EFF `apkeep` and AAS-token path used by the former mapping updater:

- `.github/workflows/netflix-apk-analysis.yml`
- `.github/workflows/netflix-targeted-dex-analysis.yml`
- `.github/workflows/netflix-callback-source-extraction.yml`

They call `tools/fetch_netflix_apk.py --source google-play` and use the repository Actions secrets `GOOGLE_PLAY_EMAIL` and `GOOGLE_PLAY_AAS_TOKEN`. APKMirror is not used as a fallback. The workflow records the downloaded APK SHA-256, version, and DEX evidence so resolver changes can be traced to the exact Play Store artifact.

The runtime resolvers have been checked against Netflix 9.96.1 (build 74920), APK SHA-256 `f0511d591cec4b6662aaf171505997027a39c5f4e9204e840b3695b455f1fb56`. The VOD hydration anchor is in a nested class, the playgraph skip-break overload is disambiguated by its broker-to-ingest field reference, the Home chip identifier is resolved through the content-menu builder call graph, and Moments flags are cleared at the matching PlayerFeatureFlags constructor.

## Verification

The pull-request Android workflow runs Python source-contract tests and JVM unit tests, assembles the debug APK, and uploads the APK as a PR artifact. Static APK-analysis workflows are supplemental and do not publish or install builds.

A successful CI build proves compilation and the tested contracts only. It does not replace runtime validation against a newly updated Netflix APK on a device.
