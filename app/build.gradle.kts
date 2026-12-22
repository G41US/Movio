import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.g41us.movio"
    compileSdk = 36

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        applicationId = "com.g41us.movio"
        minSdk = 23
        targetSdk = 36
        // Bump version.properties on main to publish a new release.
        val version = Properties().apply { rootProject.file("version.properties").inputStream().use(::load) }
        versionCode = version.getProperty("versionCode").toInt()
        versionName = version.getProperty("versionName")
        // TMDB key: CI secret TMDB_API_KEY, or tmdb.key in local.properties for local builds.
        val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }
        val tmdb = System.getenv("TMDB_API_KEY") ?: local.getProperty("tmdb.key") ?: ""
        buildConfigField("String", "TMDB_KEY", "\"$tmdb\"")
        val wyzie = System.getenv("WYZIE_API_KEY") ?: local.getProperty("wyzie.key") ?: ""
        buildConfigField("String", "WYZIE_KEY", "\"$wyzie\"")
    }

    // One fixed key for every release so updates install over each other.
    // Supplied by CI from repository secrets; never committed.
    val keystorePath = System.getenv("MOVIO_KEYSTORE_PATH")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("MOVIO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MOVIO_KEY_ALIAS")
                keyPassword = System.getenv("MOVIO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8: Compose is several times slower unoptimized, which TV boxes feel as lag.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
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
    androidTestImplementation("androidx.media3:media3-datasource-okhttp:1.8.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.media3:media3-database:1.8.0")
    implementation("androidx.media3:media3-datasource:1.8.0")
    // Chrome's network engine (from Google Play services) for streams caught from a page: connects exactly like the browser.
    implementation("androidx.media3:media3-datasource-cronet:1.8.0")
    implementation("com.google.android.gms:play-services-cronet:18.1.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Installs the libraries' ready-made speed profiles, so screens are smooth from the first run.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
