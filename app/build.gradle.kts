plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.soundshare"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.soundshare"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.lifecycle.process)
    implementation(libs.media)
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}
// ---- 5.1 Surround native library (SPEC §17.3; additive) ----
val rustJniOut = layout.buildDirectory.dir("rustJniLibs")
android { sourceSets["main"].jniLibs.srcDir(rustJniOut) }   // do NOT set android.ndkVersion
val cargoNdkBuild by tasks.registering(Exec::class) {
    workingDir = rootProject.file("rust")
    commandLine("cargo", "ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64",
        "--platform", "31", "-o", rustJniOut.get().asFile.absolutePath,
        "build", "--release", "-p", "soundshare-jni")
    onlyIf {   // graceful skip: the APK then ships without the .so and isAvailable() == false
        val skip = (project.findProperty("surround.skipRust") as String?) == "true"
        val ndk = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_ROOT")
        val hasCargoNdk = runCatching { ProcessBuilder("cargo", "ndk", "--version").start().waitFor() == 0 }.getOrDefault(false)
        (!skip && ndk != null && file(ndk).isDirectory && hasCargoNdk).also { if (!it) logger.warn("surround: skipping Rust build (cargo-ndk/NDK missing or surround.skipRust=true)") }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }
     .configureEach { dependsOn(cargoNdkBuild) }    // NOT preBuild: unit tests never build Rust
