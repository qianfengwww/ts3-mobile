import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
}

val audioComparison = providers.gradleProperty("audioComparison").orNull?.toBooleanStrict() ?: false
val performanceQa = providers.gradleProperty("performanceQa").orNull?.toBooleanStrict() ?: false
val releaseVersionCode =
    providers.gradleProperty("releaseVersionCode").orNull?.takeIf { it.isNotBlank() }?.let { raw ->
        requireNotNull(raw.toIntOrNull()?.takeIf { it > 0 }) {
            "releaseVersionCode must be a positive integer."
        }
    } ?: 20
val releaseVersionName =
    providers.gradleProperty("releaseVersionName").orNull?.trim()?.takeIf { it.isNotEmpty() } ?: "1.5.0"
val updateRepository =
    providers.gradleProperty("updateRepository").orNull?.trim()?.takeIf { it.isNotEmpty() }?.also { repo ->
        require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
            "updateRepository must match owner/repo."
        }
    } ?: "monet4070/ts3-mobile"
val localProperties =
    Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.isFile) {
            file.inputStream().use(::load)
        }
    }
val configuredSdkPath =
    localProperties.getProperty("sdk.dir")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: System.getenv("ANDROID_HOME")
val resolvedSdkDir = configuredSdkPath?.takeIf { it.isNotBlank() }?.let(::file)
val containerDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.ts3mobile.app"
    compileSdk = 35
    if (resolvedSdkDir != null &&
        !resolvedSdkDir.resolve("platforms/android-35").isDirectory &&
        resolvedSdkDir.resolve("platforms/android-36").isDirectory
    ) {
        compileSdkVersion(36)
    }

    defaultConfig {
        applicationId = "io.github.ts3mobile.app"
        minSdk = 26
        targetSdk = 35
        versionCode = releaseVersionCode
        versionName = releaseVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        resValue("bool", "channel_files_probe_enabled", "true")
        manifestPlaceholders["appLabel"] = "@string/app_name"
        manifestPlaceholders["inviteScheme"] = "ts3server"
        buildConfigField("boolean", "AUDIO_COMPARISON", "false")
        buildConfigField("String", "UPDATE_REPOSITORY", "\"$updateRepository\"")
    }

    signingConfigs {
        if (containerDebugKeystore.isFile) {
            create("debugConfig") {
                storeFile = containerDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            if (containerDebugKeystore.isFile) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
            resValue("bool", "desktop_identity_import_enabled", "true")
            if (audioComparison) {
                applicationIdSuffix = ".audioqa"
                versionNameSuffix = "-audioqa"
                manifestPlaceholders["appLabel"] = "TS3 Mobile Audio QA"
                manifestPlaceholders["inviteScheme"] = "ts3server-audioqa"
                buildConfigField("boolean", "AUDIO_COMPARISON", "true")
            }
            if (performanceQa) {
                applicationIdSuffix = ".perfqa"
                versionNameSuffix = "-perfqa"
                manifestPlaceholders["appLabel"] = "TS3 Mobile Performance QA"
                manifestPlaceholders["inviteScheme"] = "ts3server-perfqa"
            }
        }
        release {
            val desktopImport = providers.gradleProperty("desktopIdentityImportExperiment").getOrElse("false").toBoolean()
            resValue("bool", "desktop_identity_import_enabled", desktopImport.toString())
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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

    packaging {
        resources.excludes +=
            setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
            )
    }

    // Shared synthetic crypto vectors belong only to JVM/Android tests, never the application APK.
    sourceSets {
        getByName("test").resources.srcDir("src/testFixtures/resources")
        getByName("androidTest").assets.srcDir("src/testFixtures/resources")
    }
}

// Lock the resolved dependency graph of every configuration to the committed
// gradle.lockfile. The dependencyLocking block only sets policy;
// resolutionStrategy.activateDependencyLocking() is what attaches the lock
// state to each configuration. See docs/decisions/0004-take-ownership-of-ts3j-dependency.md.
dependencyLocking {
    lockMode.set(LockMode.STRICT)
}

configurations.all {
    resolutionStrategy.activateDependencyLocking()
}

dependencies {
    implementation(project(":ts3-protocol"))
    implementation(project(":audio-opus"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.markwon.core)
    implementation(libs.markwon.tables)
    implementation(libs.markwon.tasklist)
    implementation(libs.markwon.strikethrough)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
