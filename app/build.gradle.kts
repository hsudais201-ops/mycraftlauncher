import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Which phones this build is for. Pass it to Gradle as a system property:
//   gradle -Darch=arm64 assembleRelease     64-bit ARM phones (most phones since about 2016)
//   gradle -Darch=arm assembleRelease       32-bit ARM phones (many cheap Android Go phones)
//   gradle assembleRelease                  both in one (larger) file
// The engine files for these phones must have been copied in first: scripts/sync-engine.sh --abis <the same list>.
val archProperty: String = System.getProperty("arch", "all")
val targetAbis: List<String> = when (archProperty) {
    "arm64" -> listOf("arm64-v8a")
    "arm" -> listOf("armeabi-v7a")
    "all" -> listOf("arm64-v8a", "armeabi-v7a")
    else -> throw GradleException("Unknown -Darch value '$archProperty': use arm64, arm or all")
}

android {
    namespace = "com.mf.minecraftlauncher"
    compileSdk = 35
    ndkVersion = "25.2.9519653"

    defaultConfig {
        applicationId = "com.mf.minecraftlauncher"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.3.0"
        ndk {
            abiFilters += targetAbis
        }
    }

    // One fixed key for every build, so a new build can be installed over the old one without losing the player's worlds.
    // The key is public (it is in this repository): see README.md, "About the signing key".
    signingConfigs {
        create("sideload") {
            storeFile = file("sideload.jks")
            storePassword = "mycraft-sideload"
            keyAlias = "mycraft"
            keyPassword = "mycraft-sideload"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("sideload")
        }
        debug {
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/jni/Android.mk")
        }
    }

    buildFeatures {
        buildConfig = true
        prefab = true
    }

    packaging {
        jniLibs {
            // The engine starts the helper program libunpack200.so from the app's native library folder, so the libraries
            // have to be unpacked on install instead of being mapped out of the APK.
            useLegacyPackaging = true
            pickFirsts += "**/libbytehook.so"
        }
    }

    // The engine files are already compressed archives; storing them as they are makes installing and first start faster.
    androidResources {
        noCompress += listOf("xz", "zip", "jar", "so")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.8.2")
    implementation("com.bytedance:bytehook:1.0.10")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.apache.commons:commons-compress:1.26.1")
    implementation("org.tukaani:xz:1.10")

    testImplementation("junit:junit:4.13.2")
}

// Stops a build that would produce an app without its game engine, with a message that says what to do.
val verifyEngineFiles = tasks.register("verifyEngineFiles") {
    group = "verification"
    description = "Checks that scripts/sync-engine.sh has copied the game engine's files for the chosen phones."
    val main = layout.projectDirectory.dir("src/main")
    val abis = targetAbis
    doLast {
        val missing = ArrayList<String>()
        fun need(path: String) {
            val file = main.file(path).asFile
            if (!file.isFile || file.length() == 0L) missing.add(path)
        }
        need("jni/Android.mk")
        need("jni/Application.mk")
        need("assets/engine-source.txt")
        need("assets/runtimes/jna/jna-arm64.zip")
        for (jre in listOf(8, 17, 21)) {
            need("assets/runtimes/jre-$jre/version")
            need("assets/runtimes/jre-$jre/universal.tar.xz")
        }
        for (lwjgl in listOf("3.3.3", "3.4.1")) need("assets/app_runtime/lwjgl/$lwjgl/version")
        for (component in listOf("launcher", "caciocavallo", "caciocavallo17")) need("assets/components/$component/version")
        for (abi in abis) {
            val cpu = if (abi == "arm64-v8a") "arm64" else "arm"
            for (jre in listOf(8, 17, 21)) need("assets/runtimes/jre-$jre/bin-$cpu.tar.xz")
            for (lwjgl in listOf("3.3.3", "3.4.1")) need("assets/app_runtime/lwjgl/$lwjgl/natives/$abi/liblwjgl.so")
            for (lib in listOf("libgl4es_114.so", "libng_gl4es.so", "libopenal.so", "libunpack200.so", "libjnidispatch.so")) {
                need("jniLibs/$abi/$lib")
            }
        }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "The game engine files are missing (" + missing.size + ", the first is " + missing.first() + "). " +
                    "Run   bash scripts/sync-engine.sh --abis " + abis.joinToString(",") + "   and build again."
            )
        }
    }
}

// Only builds that make an app need the engine; running the unit tests alone does not. The task names are read now, at
// configuration time, so that the check does not look at the project again when it runs.
val requestedTasks: List<String> = gradle.startParameter.taskNames
verifyEngineFiles.configure {
    onlyIf {
        requestedTasks.any { name ->
            name == "build" || name.endsWith(":build") ||
                name.contains("assemble", ignoreCase = true) || name.contains("install", ignoreCase = true) ||
                name.contains("bundle", ignoreCase = true) || name.contains("package", ignoreCase = true)
        }
    }
}

// "preBuild" is made by the Android plugin; matching by name works whether or not it exists yet at this point.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(verifyEngineFiles)
}
