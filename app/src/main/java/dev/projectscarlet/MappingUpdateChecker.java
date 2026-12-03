package dev.projectscarlet;

import dev.projectscarlet.hooks.NetflixBuildRegistry;
import dev.projectscarlet.hooks.NetflixMappingProfile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Explicit user-triggered checker for newer Netflix mapping profiles published in
 * {@code lisaexists/project-scarlet/mappings/index.json}.
 *
 * <p>Never makes background requests automatically; validates downloaded Schema v1 JSON
 * strictly through {@link NetflixMappingProfile#parseJson(String)} before presenting it.
 */
public final class MappingUpdateChecker {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;

    public static final class RemoteProfileEntry {
        public final String file;
        public final String versionName;
        public final long versionCode;
        public final String classes4Sha256;
        public final int symbolCount;
        public final int colorCount;

        public RemoteProfileEntry(
                String file,
                String versionName,
                long versionCode,
                String classes4Sha256,
                int symbolCount,
                int colorCount
        ) {
            this.file = file;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.classes4Sha256 = classes4Sha256;
            this.symbolCount = symbolCount;
            this.colorCount = colorCount;
        }
    }

    public enum CheckStatus {
        UPDATE_AVAILABLE,
        ALREADY_UP_TO_DATE,
        NO_MATCH_FOR_INSTALLED_BUILD,
        ERROR
    }

    public static final class CheckResult {
        public final CheckStatus status;
        public final RemoteProfileEntry matchedEntry;
        public final NetflixMappingProfile downloadedProfile;
        public final String latestRemoteVersion;
        public final String error;

        private CheckResult(
                CheckStatus status,
                RemoteProfileEntry matchedEntry,
                NetflixMappingProfile downloadedProfile,
                String latestRemoteVersion,
                String error
        ) {
            this.status = status;
            this.matchedEntry = matchedEntry;
            this.downloadedProfile = downloadedProfile;
            this.latestRemoteVersion = latestRemoteVersion;
            this.error = error;
        }

        public static CheckResult updateAvailable(
                RemoteProfileEntry entry,
                NetflixMappingProfile profile
        ) {
            return new CheckResult(
                    CheckStatus.UPDATE_AVAILABLE, entry, profile, entry.versionName, null);
        }

        public static CheckResult alreadyUpToDate(String latestRemoteVersion) {
            return new CheckResult(
                    CheckStatus.ALREADY_UP_TO_DATE, null, null, latestRemoteVersion, null);
        }

        public static CheckResult noMatch(String latestRemoteVersion) {
            return new CheckResult(
                    CheckStatus.NO_MATCH_FOR_INSTALLED_BUILD,
                    null,
                    null,
                    latestRemoteVersion,
                    null
            );
        }

        public static CheckResult error(String message) {
            return new CheckResult(CheckStatus.ERROR, null, null, null, message);
        }
    }

    private MappingUpdateChecker() {
        throw new AssertionError("No instances");
    }

    /** Parses {@code mappings/index.json} using pure-Java JSON parsing (JVM-testable). */
    @SuppressWarnings("unchecked")
    public static List<RemoteProfileEntry> parseIndexJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        Object parsed = new ScarletBackup.SimpleJsonParser(json).parse();
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("index.json root must be an object");
        }
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object rawProfiles = root.get("profiles");
        if (!(rawProfiles instanceof List)) {
            return Collections.emptyList();
        }
        List<RemoteProfileEntry> out = new ArrayList<>();
        for (Object item : (List<?>) rawProfiles) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<String, Object> entry = (Map<String, Object>) item;
            String file = ScarletBackup.asString(entry.get("file"), "").trim();
            String versionName = ScarletBackup.asString(entry.get("versionName"), "").trim();
            Long versionCode = ScarletBackup.asLong(entry.get("versionCode"));
            String sha = ScarletBackup.asString(entry.get("classes4Sha256"), "")
                    .trim()
                    .toLowerCase(Locale.US);
            int symbolCount = ScarletBackup.asInt(entry.get("symbolCount"), 0);
            int colorCount = ScarletBackup.asInt(entry.get("colorCount"), 0);
            if (!isSafeMappingFilename(file) || versionName.isEmpty() || versionCode == null
                    || sha.length() != 64) {
                continue;
            }
            out.add(new RemoteProfileEntry(
                    file, versionName, versionCode, sha, symbolCount, colorCount));
        }
        return out;
    }

    /**
     * Selects a remote profile matching {@code installedClasses4Sha256} when it is not already
     * satisfied by a built-in profile (or currently installed custom profile).
     */
    public static RemoteProfileEntry findDownloadableMatch(
            List<RemoteProfileEntry> remoteEntries,
            String installedClasses4Sha256,
            List<NetflixMappingProfile> builtInProfiles,
            String currentCustomMappingJson
    ) {
        if (remoteEntries == null || remoteEntries.isEmpty()
                || installedClasses4Sha256 == null || installedClasses4Sha256.isEmpty()) {
            return null;
        }
        String targetSha = installedClasses4Sha256.trim().toLowerCase(Locale.US);
        RemoteProfileEntry remoteMatch = null;
        for (RemoteProfileEntry entry : remoteEntries) {
            if (targetSha.equals(entry.classes4Sha256)) {
                remoteMatch = entry;
                break;
            }
        }
        if (remoteMatch == null) {
            return null;
        }
        // Already satisfied by a built-in profile?
        if (builtInProfiles != null) {
            for (NetflixMappingProfile builtIn : builtInProfiles) {
                if (targetSha.equalsIgnoreCase(builtIn.classes4Sha256)) {
                    return null;
                }
            }
        }
        // Already satisfied by an installed valid custom mapping?
        if (currentCustomMappingJson != null && !currentCustomMappingJson.trim().isEmpty()) {
            NetflixMappingProfile.ParseResult custom =
                    NetflixMappingProfile.parseJson(currentCustomMappingJson);
            if (custom.isValid() && targetSha.equalsIgnoreCase(custom.profile.classes4Sha256)) {
                return null;
            }
        }
        return remoteMatch;
    }

    static boolean isSafeMappingFilename(String filename) {
        if (filename == null || filename.isEmpty() || !filename.endsWith(".json")) {
            return false;
        }
        if (filename.contains("/") || filename.contains("\\") || filename.contains("..")) {
            return false;
        }
        for (int i = 0; i < filename.length(); i++) {
            char c = filename.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '-'
                    || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Performs a synchronous HTTPS check against GitHub's {@code mappings/index.json} and
     * downloads + validates the matching mapping JSON if one is available for the installed build.
     * Must be called on a background thread.
     */
    public static CheckResult checkNow(
            String installedClasses4Sha256,
            String currentCustomMappingJson
    ) {
        try {
            String indexBody = fetchHttpsUtf8(ScarletConfig.MAPPINGS_INDEX_URL);
            List<RemoteProfileEntry> entries = parseIndexJson(indexBody);
            String latestVersion = entries.isEmpty()
                    ? "unknown"
                    : entries.get(0).versionName + " (" + entries.get(0).versionCode + ")";

            if (installedClasses4Sha256 == null || installedClasses4Sha256.isEmpty()) {
                return CheckResult.alreadyUpToDate(latestVersion);
            }
            String targetSha = installedClasses4Sha256.trim().toLowerCase(Locale.US);
            boolean remoteHasMatch = false;
            for (RemoteProfileEntry entry : entries) {
                if (targetSha.equals(entry.classes4Sha256)) {
                    remoteHasMatch = true;
                    break;
                }
            }
            if (!remoteHasMatch) {
                return CheckResult.noMatch(latestVersion);
            }

            RemoteProfileEntry toDownload = findDownloadableMatch(
                    entries,
                    targetSha,
                    NetflixBuildRegistry.getBuiltInProfiles(),
                    currentCustomMappingJson
            );
            if (toDownload == null) {
                return CheckResult.alreadyUpToDate(latestVersion);
            }

            String profileBody = fetchHttpsUtf8(
                    ScarletConfig.MAPPINGS_RAW_BASE_URL + toDownload.file);
            NetflixMappingProfile.ParseResult parsed =
                    NetflixMappingProfile.parseJson(profileBody);
            if (!parsed.isValid()) {
                return CheckResult.error("Remote mapping failed validation: " + parsed.error);
            }
            if (!targetSha.equalsIgnoreCase(parsed.profile.classes4Sha256)) {
                return CheckResult.error("Remote mapping SHA-256 mismatch.");
            }
            return CheckResult.updateAvailable(toDownload, parsed.profile);
        } catch (Throwable error) {
            return CheckResult.error(error.getMessage() != null
                    ? error.getMessage()
                    : error.getClass().getSimpleName());
        }
    }

    private static String fetchHttpsUtf8(String urlString) throws IOException {
        if (!urlString.startsWith("https://")) {
            throw new IOException("Only HTTPS URLs are permitted.");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "ProjectScarlet");
        try {
            int status = conn.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status);
            }
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int total = 0;
                int read;
                while ((read = in.read(buf)) != -1) {
                    total += read;
                    if (total > MAX_RESPONSE_BYTES) {
                        throw new IOException("Response exceeds 512 KB limit.");
                    }
                    out.write(buf, 0, read);
                }
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }
}
