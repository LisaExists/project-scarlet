plugins {
    id("com.android.application")
}

fun resolveScarletVersionName(): String {
    val fromProp = providers.gradleProperty("scarletVersionName").orNull?.trim()
    if (!fromProp.isNullOrEmpty()) return fromProp.removePrefix("v")
    val fromEnv = System.getenv("SCARLET_VERSION_NAME")?.trim()
    if (!fromEnv.isNullOrEmpty()) return fromEnv.removePrefix("v")
    return "1.0.0"
}

fun deriveScarletVersionCode(versionName: String): Int? {
    val match = Regex("""^(\d+)\.(\d+)\.(\d+)""").find(versionName.trim().removePrefix("v"))
        ?: return null
    val major = match.groupValues[1].toIntOrNull() ?: return null
    val minor = match.groupValues[2].toIntOrNull() ?: return null
    val patch = match.groupValues[3].toIntOrNull() ?: return null
    val computed = major * 10000 + minor * 100 + patch
    return if (computed > 0) computed else null
}

fun resolveScarletVersionCode(resolvedName: String): Int {
    val fromProp = providers.gradleProperty("scarletVersionCode").orNull?.trim()?.toIntOrNull()
    if (fromProp != null && fromProp > 0) return fromProp
    val fromEnv = System.getenv("SCARLET_VERSION_CODE")?.trim()?.toIntOrNull()
    if (fromEnv != null && fromEnv > 0) return fromEnv
    return deriveScarletVersionCode(resolvedName) ?: 10000
}

val scarletVersionName = resolveScarletVersionName()
val scarletVersionCode = resolveScarletVersionCode(scarletVersionName)

android {
    namespace = "dev.projectscarlet"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.projectscarlet"
        minSdk = 26
        targetSdk = 35
        versionCode = scarletVersionCode
        versionName = scarletVersionName
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
        }
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core:1.15.0")
    implementation("androidx.activity:activity:1.10.0")
    // Runtime DEX semantic search; no version-specific obfuscated symbol tables.
    implementation("org.luckypray:dexkit:2.3.0")
    testImplementation("junit:junit:4.13.2")
}
