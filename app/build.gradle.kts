import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing: keystore.properties (never committed) or SNOOPLOG_KEYSTORE_* env vars.
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun ks(name: String): String? = ksProps.getProperty(name) ?: System.getenv("SNOOPLOG_KEYSTORE_" + name.uppercase())

android {
    namespace = "com.greywolf.snooplog"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.greywolf.snooplog"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        resourceConfigurations += listOf("en")
        // Uplink (in-app updates): manifest on Daniel's Drive + the release key's certificate SHA-256 (uplink-ids.txt)
        buildConfigField("String", "UPLINK_MANIFEST_ID", "\"1SWPnVB2wA_2lGq6FjgEhQz57Aih6Mefr\"")
        buildConfigField("String", "UPLINK_SIGNER", "\"fb32e3d1aaf9e8e7b99a731e1c264bf0474b5ab1915a549cb9c3d90dfecdc48e\"")
    }

    signingConfigs {
        create("release") {
            val path = ks("file")
            if (path != null) {
                storeFile = rootProject.file(path)
                storePassword = ks("password")
                keyAlias = ks("alias") ?: "snooplog"
                keyPassword = ks("keyPassword") ?: ks("password")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ks("file") != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    lint { abortOnError = false; checkReleaseBuilds = false }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "768m"
                it.jvmArgs("-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1")
                it.testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
                providers.gradleProperty("torque.robolectricDir").orNull?.let { dir ->
                    it.systemProperty("robolectric.offline", "true")
                    it.systemProperty("robolectric.dependency.dir", dir)
                }
                it.systemProperty("snooplog.shots", rootProject.file("screenshots").absolutePath)
                it.systemProperty("snooplog.out", rootProject.file("build-test-out").absolutePath)
            }
        }
    }
    packaging {
        resources.excludes += setOf("/META-INF/**", "kotlin/**", "DebugProbesKt.bin")
    }
}

dependencies {
    implementation(project(":uplink"))
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
