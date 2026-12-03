package dev.projectscarlet.hooks;

/**
 * Legacy exact-build helper for Netflix 9.93.0 ({@code classes4.dex} SHA-256).
 *
 * <p>Delegates fingerprint computation to {@link NetflixBuildRegistry} so build hashing
 * lives in a single place while existing callers and tests remain unbroken.
 */
final class Netflix993Build {
    static final String CLASSES4_SHA256 =
            "46240b89fcc0924457f4776784edc176b4c9f092d371e52f370734e573601d76";

    private Netflix993Build() {
        throw new AssertionError("No instances");
    }

    static boolean matches(String apkPath) {
        String sha256 = NetflixBuildRegistry.computeClasses4Sha256(apkPath);
        return CLASSES4_SHA256.equals(sha256);
    }
}
