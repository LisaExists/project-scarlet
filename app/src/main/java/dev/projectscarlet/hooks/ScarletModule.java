package dev.projectscarlet.hooks;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import dev.projectscarlet.ScarletConfig;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public final class ScarletModule extends XposedModule {
    private static final String TAG = "ProjectScarlet";
    private static final String LOCAL_DISCOVERY_CACHE_FILE = "scarlet_runtime_discovery.json";
    private static final long MAX_LOCAL_CACHE_BYTES = 512L * 1024L;
    private AdBreakCallbackProbe probe;
    private AdPlaygraphProbe playgraphProbe;
    private VodAdBreakBlocker vodAdBreakBlocker;
    private PauseAdBlocker pauseAdBlocker;
    private NetflixThemeEngine themeEngine;
    private NetflixUiDeclutter uiDeclutter;
    private NetflixQolEngine qolEngine;
    private String detectedApkPath;
    private String targetDataDir;
    private ClassLoader targetClassLoader;
    private String discoveryError;
    private NetflixRuntimeTargets activeTargets;
    private boolean unsupportedLogged;
    private SharedPreferences remotePreferences;
    private SharedPreferences.OnSharedPreferenceChangeListener preferenceListener;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        String processName = param.getProcessName();
        if (!ScarletConfig.TARGET_PACKAGE.equals(processName)) {
            return;
        }
        if (getApiVersion() < XposedInterface.API_102) {
            log(Log.WARN, TAG, "API 102 required; no hooks will be installed.");
        }
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (!ScarletConfig.TARGET_PACKAGE.equals(param.getPackageName())) {
            return;
        }
        if (getApiVersion() < XposedInterface.API_102) {
            log(Log.WARN, TAG, "Refusing target package: API 102 is required.");
            return;
        }
        if ((getFrameworkProperties() & XposedInterface.PROP_CAP_REMOTE) == 0L) {
            log(Log.WARN, TAG, "Remote Preferences capability unavailable; all hooks stay disabled.");
            return;
        }

        try {
            remotePreferences = getRemotePreferences(ScarletConfig.REMOTE_PREFS_GROUP);
            ClassLoader classLoader = param.getClassLoader();
            targetClassLoader = classLoader;
            ApplicationInfo targetAppInfo = param.getApplicationInfo();
            String apkPath = targetAppInfo != null ? targetAppInfo.sourceDir : null;
            detectedApkPath = apkPath;
            targetDataDir = targetAppInfo != null ? targetAppInfo.dataDir : null;
            probe = new AdBreakCallbackProbe(this, classLoader, apkPath);
            playgraphProbe = new AdPlaygraphProbe(this);
            vodAdBreakBlocker = new VodAdBreakBlocker(this);
            pauseAdBlocker = new PauseAdBlocker(this);
            themeEngine = new NetflixThemeEngine(this);
            uiDeclutter = new NetflixUiDeclutter(this, classLoader, apkPath);
            qolEngine = new NetflixQolEngine(this, classLoader, apkPath);
            preferenceListener = (preferences, key) -> {
                if (key == null
                        || ScarletConfig.PREF_DEBUG_LOGGING.equals(key)
                        || ScarletConfig.PREF_OBSERVE_AD_BREAK_CALLBACKS.equals(key)
                        || ScarletConfig.PREF_OBSERVE_AD_PLAYGRAPH.equals(key)
                        || ScarletConfig.PREF_BLOCK_VIDEO_ADS.equals(key)
                        || ScarletConfig.PREF_BLOCK_PAUSE_ADS.equals(key)
                        || ScarletConfig.PREF_ENABLE_CUSTOM_THEME.equals(key)
                        || ScarletConfig.PREF_CUSTOM_THEME_CSS.equals(key)
                        || ScarletConfig.PREF_PREVIEW_ACTIVE.equals(key)
                        || ScarletConfig.PREF_PREVIEW_THEME_CSS.equals(key)
                        || ScarletConfig.PREF_PREVIEW_NONCE.equals(key)
                        || ScarletConfig.PREF_PREVIEW_TOKEN.equals(key)
                        || ScarletConfig.PREF_HIDE_GAMES.equals(key)
                        || ScarletConfig.PREF_HIDE_CLIPS.equals(key)
                        || ScarletConfig.PREF_HIDE_BILLBOARD.equals(key)
                        || ScarletConfig.PREF_HIDE_NEW_AND_HOT.equals(key)
                        || ScarletConfig.PREF_HIDE_PROMO_ROWS.equals(key)
                        || ScarletConfig.PREF_HIDE_TOP_TEN_ROWS.equals(key)
                        || ScarletConfig.PREF_AUTO_SKIP_INTRO.equals(key)
                        || ScarletConfig.PREF_AUTO_SKIP_RECAP.equals(key)
                        || ScarletConfig.PREF_AUTO_CONTINUE_WATCHING.equals(key)
                        || ScarletConfig.PREF_POST_PLAY_MODE.equals(key)
                        || ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS.equals(key)
                        || ScarletConfig.PREF_HIDE_CONTENT_ADVISORY.equals(key)
                        || ScarletConfig.PREF_HIDE_PLAYER_THUMBS.equals(key)
                        || ScarletConfig.PREF_FORCE_HIGHEST_BITRATE.equals(key)
                        || ScarletConfig.PREF_PLAYER_QUALITY_PICKER.equals(key)
                        || ScarletConfig.PREF_STATS_FOR_NERDS.equals(key)
                        || ScarletConfig.PREF_DISABLE_FORCED_SUBTITLES.equals(key)
                        || ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED.equals(key)
                        || ScarletConfig.PREF_SUBTITLE_SCALE.equals(key)
                        || ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP.equals(key)
                        || ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST.equals(key)
                        || ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS.equals(key)
                        || ScarletConfig.PREF_DEFAULT_LAUNCH_TAB.equals(key)) {
                    reconcilePreference(preferences);
                }
            };
            remotePreferences.registerOnSharedPreferenceChangeListener(preferenceListener);
            if (remotePreferences.getBoolean(ScarletConfig.PREF_DEBUG_LOGGING, false)) {
                log(Log.INFO, TAG, "Loaded in " + param.getPackageName()
                        + " with Xposed API " + getApiVersion());
            }
            reconcilePreference(remotePreferences);
        } catch (Throwable error) {
            String message = error.getMessage();
            log(Log.WARN, TAG, "Could not initialize Scarlet hooks: "
                    + error.getClass().getSimpleName()
                    + (message != null && !message.isEmpty() ? ": " + message : ""));
            disableAllHooks();
        }
    }

    private synchronized void reconcilePreference(SharedPreferences preferences) {
        boolean debugLogging = preferences.getBoolean(ScarletConfig.PREF_DEBUG_LOGGING, false);
        if (vodAdBreakBlocker != null) {
            vodAdBreakBlocker.setDebugLogging(debugLogging);
        }
        if (pauseAdBlocker != null) {
            pauseAdBlocker.setDebugLogging(debugLogging);
        }
        if (themeEngine != null) {
            themeEngine.setDebugLogging(debugLogging);
        }
        if (uiDeclutter != null) {
            uiDeclutter.setDebugLogging(debugLogging);
        }
        if (qolEngine != null) {
            qolEngine.setDebugLogging(debugLogging);
        }

        NetflixRuntimeTargets resolvedTargets = activeTargets;
        if (resolvedTargets == null) {
            File[] localCacheFiles = resolveLocalCacheFiles(targetDataDir);
            String[] localCache = readLocalDiscoveryCache(localCacheFiles);
            String cachedFingerprint = localCache != null
                    ? localCache[0]
                    : preferences.getString(ScarletConfig.PREF_RUNTIME_DISCOVERY_FINGERPRINT, "");
            String cachedJson = localCache != null
                    ? localCache[1]
                    : preferences.getString(ScarletConfig.PREF_RUNTIME_DISCOVERY_CACHE, "");
            NetflixRuntimeDiscovery.Result discovery = NetflixRuntimeDiscovery.resolve(
                    detectedApkPath,
                    targetClassLoader,
                    cachedFingerprint,
                    cachedJson,
                    resolveModuleNativeLibDir()
            );
            discoveryError = discovery.error;
            if (discovery.isUsable()) {
                resolvedTargets = discovery.targets;
                activeTargets = resolvedTargets;
                if (vodAdBreakBlocker != null) {
                    vodAdBreakBlocker.setRuntimeTargets(discovery.targets);
                }
                if (pauseAdBlocker != null) {
                    pauseAdBlocker.setRuntimeTargets(discovery.targets);
                }
                if (playgraphProbe != null) {
                    playgraphProbe.setRuntimeTargets(discovery.targets);
                }
                if (themeEngine != null) {
                    themeEngine.setRuntimeTargets(discovery.targets);
                }
                setRuntimeTargetsOnAllHooks(resolvedTargets);
                boolean cacheWriteOk = false;
                if (!discovery.fromCache && discovery.apkFingerprint != null
                        && discovery.cacheJson != null) {
                    // Remote preferences are read-only in libxposed API 102 target processes;
                    // persist the verified cache inside Netflix's own writable app cache dir.
                    cacheWriteOk = writeLocalDiscoveryCache(
                            localCacheFiles,
                            discovery.apkFingerprint,
                            discovery.cacheJson
                    );
                }
                unsupportedLogged = false;
                if (debugLogging) {
                    log(Log.INFO, TAG, "DexKit discovery ok ("
                            + (discovery.fromCache ? "cache" : "fresh")
                            + "): symbols=" + resolvedTargets.getSymbols().size()
                            + " vod=" + (resolvedTargets.hasMethod(
                                    NetflixRuntimeSymbols.SYM_VOD_AD_BLOCKER_METHOD) ? 1 : 0)
                            + " pause=" + (resolvedTargets.hasConstructor(
                                    "pauseAdEventConstructor") ? 1 : 0)
                            + " theme=" + (resolvedTargets.hasMethod(
                                    NetflixRuntimeSymbols.SYM_HAWKINS_COLOR_METHOD) ? 1 : 0)
                            + " declutter=" + (resolvedTargets.hasDeclutterSymbols() ? 1 : 0)
                            + " qol=" + (resolvedTargets.hasClass(
                                    NetflixRuntimeSymbols.SYM_PLAYER_UI_STATE_CLASS) ? 1 : 0)
                            + " abr=" + (resolvedTargets.hasClass(
                                    NetflixRuntimeSymbols.SYM_DASH_CHUNK_SOURCE_CLASS) ? 1 : 0)
                            + " forcedSubs=" + (resolvedTargets.hasMethod(
                                    NetflixRuntimeSymbols.SYM_NETFLIX_TRACK_SELECTOR_SELECT_TRACKS_METHOD)
                                    ? 1 : 0)
                            + " colors=" + resolvedTargets.getResourceColorRoles().size()
                            + (discovery.fromCache ? "" : " cacheWriteOk=" + cacheWriteOk));
                }
            } else {
                activeTargets = null;
                setRuntimeTargetsOnAllHooks(null);
                disableAllHooks();
                if (!unsupportedLogged) {
                    unsupportedLogged = true;
                    log(Log.WARN, TAG, "Runtime discovery did not find safe hook targets: "
                            + (discoveryError == null ? "unknown reason" : discoveryError));
                }
                return;
            }
        }

        if (probe != null) {
            if (preferences.getBoolean(ScarletConfig.PREF_OBSERVE_AD_BREAK_CALLBACKS, false)) {
                probe.enable();
            } else {
                probe.disable();
            }
        }
        if (playgraphProbe != null) {
            if (preferences.getBoolean(ScarletConfig.PREF_OBSERVE_AD_PLAYGRAPH, false)) {
                playgraphProbe.enable();
            } else {
                playgraphProbe.disable();
            }
        }
        if (vodAdBreakBlocker != null) {
            if (preferences.getBoolean(ScarletConfig.PREF_BLOCK_VIDEO_ADS, false)) {
                vodAdBreakBlocker.enable();
            } else {
                vodAdBreakBlocker.disable();
            }
        }
        if (pauseAdBlocker != null) {
            if (preferences.getBoolean(ScarletConfig.PREF_BLOCK_PAUSE_ADS, false)) {
                pauseAdBlocker.enable();
            } else {
                pauseAdBlocker.disable();
            }
        }
        if (themeEngine != null) {
            boolean customThemeEnabled = preferences.getBoolean(
                    ScarletConfig.PREF_ENABLE_CUSTOM_THEME, false);
            String customThemeCss = preferences.getString(
                    ScarletConfig.PREF_CUSTOM_THEME_CSS, "");
            boolean previewActive = preferences.getBoolean(
                    ScarletConfig.PREF_PREVIEW_ACTIVE, false);
            String previewCss = preferences.getString(
                    ScarletConfig.PREF_PREVIEW_THEME_CSS, "");
            long previewNonce = preferences.getLong(
                    ScarletConfig.PREF_PREVIEW_NONCE, 0L);
            String previewToken = preferences.getString(
                    ScarletConfig.PREF_PREVIEW_TOKEN, "");

            themeEngine.setThemeCss(customThemeCss);
            themeEngine.setPreviewState(previewActive, previewCss, previewNonce, previewToken);
            if (customThemeEnabled || previewActive) {
                themeEngine.enable();
            } else {
                themeEngine.disable();
            }
        }
        if (uiDeclutter != null) {
            NetflixUiDeclutter.Config declutterConfig = new NetflixUiDeclutter.Config(
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_GAMES, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_CLIPS, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_BILLBOARD, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_NEW_AND_HOT, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_PROMO_ROWS, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_TOP_TEN_ROWS, false)
            );
            uiDeclutter.setConfig(declutterConfig);
            if (declutterConfig.anyEnabled()) {
                uiDeclutter.enable();
            } else {
                uiDeclutter.disable();
            }
        }
        if (qolEngine != null) {
            NetflixQolEngine.Config qolConfig = new NetflixQolEngine.Config(
                    preferences.getBoolean(ScarletConfig.PREF_AUTO_SKIP_INTRO, false),
                    preferences.getBoolean(ScarletConfig.PREF_AUTO_SKIP_RECAP, false),
                    preferences.getBoolean(ScarletConfig.PREF_AUTO_CONTINUE_WATCHING, false),
                    preferences.getString(
                            ScarletConfig.PREF_POST_PLAY_MODE, ScarletConfig.POST_PLAY_DEFAULT),
                    preferences.getBoolean(ScarletConfig.PREF_REMEMBER_PLAYER_BRIGHTNESS, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_CONTENT_ADVISORY, false),
                    preferences.getBoolean(ScarletConfig.PREF_HIDE_PLAYER_THUMBS, false),
                    preferences.getBoolean(ScarletConfig.PREF_FORCE_HIGHEST_BITRATE, false),
                    preferences.getBoolean(ScarletConfig.PREF_PLAYER_QUALITY_PICKER, false),
                    preferences.getBoolean(ScarletConfig.PREF_STATS_FOR_NERDS, false),
                    preferences.getBoolean(ScarletConfig.PREF_DISABLE_FORCED_SUBTITLES, false),
                    preferences.getBoolean(ScarletConfig.PREF_SUBTITLE_OVERRIDE_ENABLED, false),
                    preferences.getFloat(
                            ScarletConfig.PREF_SUBTITLE_SCALE,
                            NetflixQolEngine.DEFAULT_SUBTITLE_SCALE),
                    preferences.getInt(
                            ScarletConfig.PREF_SUBTITLE_BOTTOM_OFFSET_DP,
                            NetflixQolEngine.DEFAULT_SUBTITLE_OFFSET_DP),
                    preferences.getBoolean(ScarletConfig.PREF_SUBTITLE_HIGH_CONTRAST, false),
                    preferences.getBoolean(ScarletConfig.PREF_DISABLE_AUTOPLAY_PREVIEWS, false),
                    preferences.getString(
                            ScarletConfig.PREF_DEFAULT_LAUNCH_TAB,
                            ScarletConfig.LAUNCH_TAB_DEFAULT)
            );
            qolEngine.updateConfig(qolConfig);
        }
    }

    private String resolveModuleNativeLibDir() {
        try {
            ApplicationInfo moduleInfo = getModuleApplicationInfo();
            return moduleInfo != null ? moduleInfo.nativeLibraryDir : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static File[] resolveLocalCacheFiles(String dataDir) {
        return NetflixRuntimeDiscovery.resolveLocalCacheFiles(dataDir, ScarletConfig.TARGET_PACKAGE);
    }

    static String[] readLocalDiscoveryCache(File[] cacheFiles) {
        return NetflixRuntimeDiscovery.readLocalDiscoveryCache(cacheFiles);
    }

    static boolean writeLocalDiscoveryCache(File[] cacheFiles, String fingerprint, String cacheJson) {
        return NetflixRuntimeDiscovery.writeLocalDiscoveryCache(cacheFiles, fingerprint, cacheJson);
    }

    private void setRuntimeTargetsOnAllHooks(NetflixRuntimeTargets targets) {
        if (probe != null) {
            probe.setRuntimeTargets(targets);
        }
        if (playgraphProbe != null) {
            playgraphProbe.setRuntimeTargets(targets);
        }
        if (vodAdBreakBlocker != null) {
            vodAdBreakBlocker.setRuntimeTargets(targets);
        }
        if (pauseAdBlocker != null) {
            pauseAdBlocker.setRuntimeTargets(targets);
        }
        if (themeEngine != null) {
            themeEngine.setRuntimeTargets(targets);
        }
        if (uiDeclutter != null) {
            uiDeclutter.setRuntimeTargets(targets);
        }
        if (qolEngine != null) {
            qolEngine.setRuntimeTargets(targets);
        }
    }

    private void disableAllHooks() {
        if (probe != null) {
            probe.disable();
        }
        if (playgraphProbe != null) {
            playgraphProbe.disable();
        }
        if (vodAdBreakBlocker != null) {
            vodAdBreakBlocker.disable();
        }
        if (pauseAdBlocker != null) {
            pauseAdBlocker.disable();
        }
        if (themeEngine != null) {
            themeEngine.disable();
        }
        if (uiDeclutter != null) {
            uiDeclutter.disable();
        }
        if (qolEngine != null) {
            qolEngine.disable();
        }
    }
}
