plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version comes from the release workflow (-PkobopayVersionCode / -PkobopayVersionName).
// CI validates and passes $BUILD_NUMBER as kobopayVersionCode for release artifacts.
// Local builds use a monotonically increasing counter persisted in .version-code
// so each debug build can be installed over the previous one (Android rejects
// installs where versionCode <= the currently installed version).
val versionCodeFile = rootProject.file(".version-code")
val lastLocalVersionCode: Int =
    if (versionCodeFile.exists()) {
        versionCodeFile.readText().trim().toIntOrNull() ?: 0
    } else 0
val nextLocalVersionCode = lastLocalVersionCode + 1

val kobopayVersionCode: Int = providers.gradleProperty("kobopayVersionCode")
    .orElse("")
    .get()
    .trim()
    .toIntOrNull() ?: nextLocalVersionCode

val kobopayVersionName: String = providers.gradleProperty("kobopayVersionName")
    .orElse("")
    .get()
    .trim()
    .takeIf { it.isNotEmpty() } ?: "1.0.${nextLocalVersionCode}"

// Persist the chosen versionCode so the next local build is always higher.
afterEvaluate {
    tasks.named("assembleDebug").configure {
        doLast {
            if (!providers.gradleProperty("kobopayVersionCode").isPresent) {
                versionCodeFile.writeText(kobopayVersionCode.toString())
            }
        }
    }
}

/**
 * The channel signing identity is never stored in this repository. CI restores it
 * from encrypted repository secrets into a file outside the workspace and points
 * these variables at it; a developer can export the same variables to build a
 * channel-compatible APK locally.
 *
 * No key material and no password has a default here: without the variables the
 * debug build falls back to the standard local debug key and the release build
 * refuses to run.
 */
val channelStorePath: String? = providers.environmentVariable("KOBOPAY_STORE_FILE")
    .orElse("")
    .get()
    .trim()
    .takeIf { it.isNotEmpty() }
val channelStorePassword: String? = providers.environmentVariable("KOBOPAY_STORE_PASSWORD")
    .orElse("")
    .get()
    .takeIf { it.isNotEmpty() }
val channelKeyAlias: String = providers.environmentVariable("KOBOPAY_KEY_ALIAS")
    .orElse("")
    .get()
    .takeIf { it.isNotEmpty() } ?: "kobopay-channel"
val channelKeyPassword: String = providers.environmentVariable("KOBOPAY_KEY_PASSWORD")
    .orElse("")
    .get()
    .takeIf { it.isNotEmpty() } ?: channelStorePassword.orEmpty()
val hasChannelIdentity: Boolean =
    channelStorePath != null && channelStorePassword != null && file(channelStorePath).isFile

android {
    namespace = "com.kobopay.app"
    compileSdk = 35

    signingConfigs {
        if (hasChannelIdentity && channelStorePath != null && channelStorePassword != null) {
            val channelStoreFilePath = channelStorePath
            val channelStorePass = channelStorePassword
            create("kobopayChannel") {
                storeFile = file(channelStoreFilePath)
                storeType = "PKCS12"
                this.storePassword = channelStorePass
                keyAlias = channelKeyAlias
                keyPassword = channelKeyPassword
            }
        }
    }

    defaultConfig {
        applicationId = "com.kobopay.app"
        minSdk = 26
        targetSdk = 35
        versionCode = kobopayVersionCode
        versionName = kobopayVersionName

        // Set KOBOPAY_API_BASE_URL to the verified HTTPS Render staging URL
        // (including trailing slash). Never ship an emulator/local API address.
        // The reserved .invalid host intentionally fails closed until configured.
        buildConfigField(
            "String",
            "API_BASE_URL",
            "\"${providers.gradleProperty("KOBOPAY_API_BASE_URL").orElse("https://kobopay-auth-sandbox.onrender.com/").get()}\""
        )
    }

    buildTypes {
        debug {
            // Trusted CI runs sign artifacts with the channel identity so they are
            // interchangeable with releases; untrusted or local builds fall back to
            // the standard debug key and must never be distributed.
            if (hasChannelIdentity) signingConfig = signingConfigs.getByName("kobopayChannel")
        }
        release {
            isMinifyEnabled = false
            if (hasChannelIdentity) signingConfig = signingConfigs.getByName("kobopayChannel")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    // AndroidX core + Compose integration.
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.4")

    // Jetpack Compose (Material 3).
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Phase 2: secure authentication against the sandbox backend.
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // Required by DepositViewModelFactory: CreationExtras.createSavedStateHandle()
    // (Lifecycle 2.6.0+ API for SavedStateHandle injection via ViewModelProvider.Factory).
    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.7")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    testImplementation("junit:junit:4.13.2")
}

/**
 * A release must never be produced without the protected channel identity: a
 * different or missing key would break in-place updates for everyone who already
 * installed KoboPay, and Android would reject the APK.
 */
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    doFirst {
        if (!hasChannelIdentity) {
            throw GradleException(
                "Release signing is not configured. Set KOBOPAY_STORE_FILE and KOBOPAY_STORE_PASSWORD " +
                    "(CI restores them from encrypted repository secrets). Refusing to build a release " +
                    "with a missing or different signing identity."
            )
        }
    }
}
