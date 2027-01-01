plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}
android {
    namespace = "studio.nativeapp"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.novelai.lanstudio.nativeapp"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.1.2"
    }
    flavorDimensions += "library"
    productFlavors {
        create("device") {
            dimension = "library"
            manifestPlaceholders["studioTitle"]="랜스튜디오 Native"
        }
        create("standard") {
            dimension = "library"
            // This ID is the update path for phones that installed the original 0.3 preview.
            applicationIdSuffix = ".preview"
            manifestPlaceholders["studioTitle"]="랜스튜디오"
        }
    }
    val mobileFonts = providers.gradleProperty("mobileFonts").isPresent
    if (mobileFonts) {
        val reduced = rootProject.file("build/mobile-res")
        check(reduced.resolve("font").listFiles { f -> f.extension=="ttf" }?.size==8) {
            "Run python tools/compact_fonts.py before using -PmobileFonts"
        }
        sourceSets.getByName("main").res.setSrcDirs(listOf(reduced))
    }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            if (mobileFonts) {
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "compact.pro")
            }
            // Local distribution must retain the certificate used for the installed APK.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2048m"
            if (providers.gradleProperty("studioScreens").isPresent) {
                it.systemProperty("studio.screens", rootProject.layout.buildDirectory.dir("screens").get().asFile.absolutePath)
            }
            it.systemProperty("studio.pcPath", rootProject.file("..").absolutePath)
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.work:work-runtime-ktx:2.10.2")
    implementation("androidx.core:core-ktx:1.16.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
