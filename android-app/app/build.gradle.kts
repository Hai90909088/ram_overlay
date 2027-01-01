import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ramdaemonSrcDir = (if (rootProject.projectDir.resolve("src").exists()) {
    rootProject.projectDir.resolve("src")
} else {
    rootProject.projectDir.parentFile.resolve("src")
}).absolutePath
val generatedJniLibsDir = layout.buildDirectory.dir("generated/jniLibs").get().asFile

android {
    namespace = "com.ramdaemon.overlay"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    defaultConfig {
        applicationId = "com.ramdaemon.overlay"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DRAMDAEMON_SRC_DIR=$ramdaemonSrcDir",
                    "-DOUTPUT_JNILIBS_DIR=${generatedJniLibsDir.absolutePath}"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            excludes += setOf(
                "**/libsys_sync.so",
                "**/libtime_sync.so",
                "**/libramdaemon.so",
                "**/libspeedhack.so"
            )
        }
    }

    val releaseKsPath = System.getenv("ANDROID_KEYSTORE_PATH")
        ?: (project.findProperty("ANDROID_KEYSTORE_PATH") as? String)
    val releaseKsPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
        ?: (project.findProperty("ANDROID_KEYSTORE_PASSWORD") as? String)
    val releaseKeyAlias = System.getenv("ANDROID_KEY_ALIAS")
        ?: (project.findProperty("ANDROID_KEY_ALIAS") as? String)
    val releaseKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
        ?: (project.findProperty("ANDROID_KEY_PASSWORD") as? String)
        ?: releaseKsPassword

    val hasReleaseKeystore = !releaseKsPath.isNullOrBlank() &&
        File(releaseKsPath).exists() &&
        !releaseKsPassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank()

    signingConfigs {
        create("debugConfig") {
            val ks = file("${rootDir}/debug.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = File(releaseKsPath!!)
                storePassword = releaseKsPassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debugConfig")
        }
        release {
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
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
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

tasks.register<Zip>("packageModuleZip") {
    dependsOn("externalNativeBuildRelease")

    val modDir = if (rootProject.projectDir.resolve("module").exists()) {
        rootProject.projectDir.resolve("module")
    } else {
        rootProject.projectDir.parentFile.resolve("module")
    }
    val targetZipFile = if (rootProject.projectDir.resolve("module").exists()) {
        rootProject.projectDir.resolve("sys_sync_module_apatch.zip")
    } else {
        rootProject.projectDir.parentFile.resolve("sys_sync_module_apatch.zip")
    }

    archiveFileName.set("sys_sync_module_apatch.zip")
    destinationDirectory.set(targetZipFile.parentFile)

    from(modDir) {
        exclude("system/bin/**", "system/lib64/**")
    }
    from(generatedJniLibsDir.resolve("arm64-v8a")) {
        include("libsys_sync.so")
        into("system/bin")
        rename { "sys_sync" }
    }
    from(generatedJniLibsDir.resolve("arm64-v8a")) {
        include("libtime_sync.so")
        into("system/lib64")
    }

    doLast {
        val outDir = layout.buildDirectory.dir("outputs/module").get().asFile
        outDir.mkdirs()
        if (targetZipFile.exists()) {
            targetZipFile.copyTo(outDir.resolve("sys_sync_module_apatch.zip"), overwrite = true)
        }
    }
}

afterEvaluate {
    tasks.findByName("assembleRelease")?.finalizedBy("packageModuleZip")
    tasks.findByName("assembleDebug")?.finalizedBy("packageModuleZip")
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")
    implementation("com.google.android.material:material:1.12.0")
    // implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Jetpack Compose
    implementation("androidx.compose.ui:ui:1.6.8")
    implementation("androidx.compose.ui:ui-graphics:1.6.8")
    implementation("androidx.compose.foundation:foundation:1.6.8")
    implementation("androidx.compose.material3:material3:1.2.1")
    implementation("androidx.compose.material:material-icons-extended:1.6.8")
}
