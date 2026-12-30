import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Load dedicated release signing settings from an external properties file or environment
 * variables. Secrets are never committed to Git or logged during build.
 */
fun loadReleaseSigningProperties(): Properties? {
    val propsPath = System.getenv("YUACALL_RELEASE_SIGNING_PROPS")
        ?.takeIf { it.isNotBlank() }
    if (propsPath != null) {
        val file = File(propsPath)
        if (file.isFile) {
            return Properties().apply {
                file.inputStream().use(::load)
            }
        }
    }
    val envStoreFile = System.getenv("YUACALL_RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }
    val envStorePassword = System.getenv("YUACALL_RELEASE_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
    val envKeyAlias = System.getenv("YUACALL_RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() }
    val envKeyPassword = System.getenv("YUACALL_RELEASE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    if (envStoreFile != null && envStorePassword != null && envKeyAlias != null && envKeyPassword != null) {
        return Properties().apply {
            setProperty("storeFile", envStoreFile)
            setProperty("storePassword", envStorePassword)
            setProperty("keyAlias", envKeyAlias)
            setProperty("keyPassword", envKeyPassword)
        }
    }
    return null
}

val releaseSigningProps = loadReleaseSigningProperties()

// Public SHA-256 certificate fingerprint (DER, lowercase 64 hex) for official release signing key.
// Used as the compiled-in trust pin by UpdateVerifier (not a secret).
val pinnedReleaseSignerSha256 =
    "ec8ee8c672a231c49617b31076e0f287f7e0a44f421a3282bd07ca4c6bafd15d"

android {
    namespace = "com.hmy0901.yuacallrecorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hmy0901.yuacallrecorder"
        minSdk = 31
        targetSdk = 36
        versionCode = 10002
        versionName = "0.1.0-alpha.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GITHUB_REPO_OWNER", "\"hmy0901\"")
        buildConfigField("String", "GITHUB_REPO_NAME", "\"YuaCallRecorder\"")
        buildConfigField("String", "RELEASES_API_URL", "\"https://api.github.com/repos/hmy0901/YuaCallRecorder/releases\"")
        buildConfigField("String", "PINNED_RELEASE_SIGNER_SHA256", "\"$pinnedReleaseSignerSha256\"")
    }

    signingConfigs {
        if (releaseSigningProps != null) {
            create("release") {
                storeFile = File(releaseSigningProps.getProperty("storeFile"))
                storePassword = releaseSigningProps.getProperty("storePassword")
                keyAlias = releaseSigningProps.getProperty("keyAlias")
                keyPassword = releaseSigningProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField("boolean", "IS_RELEASE_SIGNING_BUILD", "true")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            isMinifyEnabled = false
            buildConfigField("boolean", "IS_RELEASE_SIGNING_BUILD", "false")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Fail closed if someone runs a release packaging task without external signing credentials.
gradle.taskGraph.whenReady {
    val wantsReleasePackage = allTasks.any {
        it.project == project && (it.name == "assembleRelease" || it.name == "bundleRelease" || it.name == "packageRelease")
    }
    if (wantsReleasePackage && releaseSigningProps == null) {
        throw GradleException(
            "Release signing is not configured. Provide YUACALL_RELEASE_SIGNING_PROPS or YUACALL_RELEASE_* environment variables."
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
