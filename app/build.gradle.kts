plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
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
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.activity.compose)
    implementation(libs.constraintlayout)
    implementation(libs.lifecycle.process)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.media)
    implementation(libs.palette.ktx)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    implementation(libs.play.services.code.scanner)
    implementation(libs.zxing.core)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)

    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}
// ---- 5.1 Surround native library (SPEC §17.3; additive) ----
val rustJniOut = layout.buildDirectory.dir("rustJniLibs")
android { sourceSets["main"].jniLibs.srcDir(rustJniOut) }   // do NOT set android.ndkVersion
val cargoNdkBuild by tasks.registering(Exec::class) {
    val homeDir = System.getProperty("user.home")
    val cargoHome = System.getenv("CARGO_HOME")?.let { file(it) } ?: file("$homeDir/.cargo")
    val cargoBinDir = file("${cargoHome.absolutePath}/bin")
    val cargoExe = file("${cargoBinDir.absolutePath}/cargo").takeIf { it.canExecute() }?.absolutePath ?: "cargo"

    val localPropsFile = rootProject.file("local.properties")
    val localSdkDir = if (localPropsFile.isFile) {
        localPropsFile.readLines()
            .firstOrNull { it.trim().startsWith("sdk.dir=") }
            ?.substringAfter("sdk.dir=")
            ?.trim()
            ?.replace("\\:", ":")
    } else null
    val sdkRoot = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: localSdkDir
    val envNdk = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_ROOT")
    val detectedNdk = envNdk?.takeIf { file(it).isDirectory } ?: run {
        val ndkParent = sdkRoot?.let { file("$it/ndk") }
        val preferred = ndkParent?.let { file("${it.absolutePath}/28.2.13676358") }
        when {
            preferred != null && preferred.isDirectory -> preferred.absolutePath
            ndkParent != null && ndkParent.isDirectory ->
                ndkParent.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }?.absolutePath
            else -> null
        }
    }

    val pathSep = System.getProperty("path.separator") ?: ":"
    val currentPath = System.getenv("PATH") ?: ""
    val mergedPath = if (cargoBinDir.isDirectory && !currentPath.split(pathSep).contains(cargoBinDir.absolutePath)) {
        "${cargoBinDir.absolutePath}$pathSep$currentPath"
    } else currentPath

    workingDir = rootProject.file("rust")
    environment("PATH", mergedPath)
    if (detectedNdk != null) environment("ANDROID_NDK_HOME", detectedNdk)
    commandLine(cargoExe, "ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64",
        "--platform", "31", "-o", rustJniOut.get().asFile.absolutePath,
        "build", "--release", "-p", "soundshare-jni")
    onlyIf {   // graceful skip: the APK then ships without the .so and isAvailable() == false
        val skip = (project.findProperty("surround.skipRust") as String?) == "true"
        val hasCargoNdk = runCatching {
            ProcessBuilder(cargoExe, "ndk", "--version").apply {
                environment()["PATH"] = mergedPath
            }.start().waitFor() == 0
        }.getOrDefault(false)
        (!skip && detectedNdk != null && file(detectedNdk).isDirectory && hasCargoNdk).also {
            if (!it) logger.warn("surround: skipping Rust build (cargo-ndk/NDK missing or surround.skipRust=true)")
        }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }
     .configureEach { dependsOn(cargoNdkBuild) }    // NOT preBuild: unit tests never build Rust
