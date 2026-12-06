plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val sherpaOnnxVersion = "1.12.23"
val aarFile = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar").asFile

// Match Robolectric 4.17 and the SDKs exercised by @Config (28, 29, 31, 36).
// Resolve before the test JVM starts so CI's existing Gradle cache also covers these JARs.
val robolectricSdks = mapOf(
    28 to "9-robolectric-4913185-2-i7",
    29 to "10-robolectric-5803371-i7",
    31 to "12-robolectric-7732740-i7",
    36 to "16-robolectric-13921718-i7"
).map { (sdk, version) ->
    // Separate configurations prevent Gradle selecting only the newest version of the same module.
    configurations.create("robolectricSdk$sdk") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
    }.also { dependencies.add(it.name, "org.robolectric:android-all-instrumented:$version") }
}
val robolectricSdkDirectory = layout.buildDirectory.dir("robolectric-sdks")
val prepareRobolectricSdks = tasks.register<Sync>("prepareRobolectricSdks") {
    from(robolectricSdks)
    into(robolectricSdkDirectory)
}

abstract class CopyCrispNotices : Sync() {
    // A task-owned output keeps the producer attached to AGP's generated assets.
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty
}

val copyCrispNotices = tasks.register<CopyCrispNotices>("copyCrispNotices") {
    val source = rootProject.file(".native-cache/crispasr")
    outputDirectory.set(layout.buildDirectory.dir("generated/crispNotices"))
    from(source) {
        include("LICENSE", "THIRD_PARTY_NOTICES.txt")
        into("crispasr")
    }
    into(outputDirectory)
    doFirst { check(source.resolve("THIRD_PARTY_NOTICES.txt").isFile) { "Run python tools/prepare_native.py first" } }
}

tasks.register("checkSherpaOnnxAar") {
    doLast {
        if (!aarFile.exists()) {
            throw GradleException(
                "sherpa-onnx AAR not found at: $aarFile\n" +
                "Run python tools/build_sherpa.py first to build it from source."
            )
        }
    }
}

tasks.named("preBuild") {
    dependsOn("checkSherpaOnnxAar")
}

android {
    ndkVersion = "28.2.13676358"
    namespace = "io.github.lrq3000.utterlane"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.lrq3000.utterlane"
        minSdk = 26
        targetSdk = 36
        versionCode = 241
        versionName = "2.6.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Only include arm64-v8a for modern phones (~50% smaller APK)
        // Remove this filter if you need to support older 32-bit devices or emulators
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake { targets += "utterlane_crisp"; arguments += "-DANDROID_STL=c++_static" }
        }
    }

    // F-Droid supplies its own signature. Local/CI release signing is opt-in;
    // partial credentials must fail rather than silently produce an unsigned APK.
    val signingNames = listOf("UTTERLANE_KEYSTORE", "UTTERLANE_STORE_PASSWORD", "UTTERLANE_KEY_ALIAS", "UTTERLANE_KEY_PASSWORD")
    val signingValues = signingNames.associateWith { System.getenv(it) }
    val hasSigning = signingValues.values.any { !it.isNullOrBlank() }
    if (hasSigning) {
        require(signingValues.values.all { !it.isNullOrBlank() }) {
            "Release signing requires all four UTTERLANE_* signing environment variables"
        }
        signingConfigs.create("release") {
            storeFile = file(signingValues.getValue("UTTERLANE_KEYSTORE")!!)
            storePassword = signingValues.getValue("UTTERLANE_STORE_PASSWORD")
            keyAlias = signingValues.getValue("UTTERLANE_KEY_ALIAS")
            keyPassword = signingValues.getValue("UTTERLANE_KEY_PASSWORD")
        }
    }

    buildTypes {
        debug {
            // Optional local QA identity prevents parallel emulator runs replacing
            // each other's data. A persisted QA property cannot rename releases.
            applicationIdSuffix = providers.gradleProperty("qaApplicationIdSuffix").getOrElse("")
        }
        release {
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        viewBinding = true
    }
    // JVM Android tests execute routing adapters on several SDK levels without
    // booting an emulator or initializing the app's native recognition models.
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "1g"
            it.dependsOn(prepareRobolectricSdks)
            it.inputs.dir(robolectricSdkDirectory).withPropertyName("robolectricSdks")
            // A local directory disables Robolectric's separate runtime Maven downloader, which received HTTP 429 on CI.
            it.systemProperty("robolectric.dependency.dir", robolectricSdkDirectory.get().asFile.absolutePath)
            // Android 16's simulated shared-memory setup uses this JDK access
            // bridge. These flags affect the test JVM only, never the APK.
            it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "-XX:+EnableDynamicAgentLoading")
        }
    }
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

androidComponents {
    onVariants { variant ->
        // AGP 9 distinguishes generated assets and carries their producer dependency.
        variant.sources.assets?.addGeneratedSourceDirectory(copyCrispNotices) { it.outputDirectory }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21
    }
}

dependencies {
    implementation(project(":transcribe-native"))
    // Source-built sherpa JNI/bindings + official Maven Central ONNX Runtime.
    implementation(files(aarFile))

    // AndroidX Core
    // Align direct dependencies with SimpleStorage's AndroidX requirements.
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.paging:paging-runtime-ktx:3.3.6")
    implementation("androidx.paging:paging-compose:3.3.6")

    // Storage Access Framework helpers (also brings fragment-ktx 1.8.9).
    implementation("com.anggrayudi:storage:3.1.0")

    // Jetpack DataStore
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // OkHttp for model download
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("io.mockk:mockk:1.13.13")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
