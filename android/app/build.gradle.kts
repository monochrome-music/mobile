plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val monoCoreDir = rootProject.file("../core")
val monoCoreOut = layout.buildDirectory.dir("generated/monocore")

android {
    namespace = "st.monochrome.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "st.monochrome.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 2046
        versionName = "0.2.46"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    val signingDir = File(System.getProperty("user.home"), ".monochrome-signing")
    val releasePass = File(signingDir, "release.pass").takeIf { it.exists() }?.readText()?.trim()
    signingConfigs {
        if (releasePass != null) create("release") {
            storeFile = File(signingDir, "release.jks")
            storePassword = releasePass
            keyAlias = "monochrome"
            keyPassword = releasePass
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        disable += "UnsafeOptInUsageError"
    }

    androidResources {
        generateLocaleConfig = true
    }

    bundle {
        language { enableSplit = false }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

androidComponents.onVariants { variant ->
    variant.sources.java?.addStaticSourceDirectory(monoCoreOut.get().dir("kotlin").asFile.path)
    variant.sources.jniLibs?.addStaticSourceDirectory(monoCoreOut.get().dir("jniLibs").asFile.path)
}

val buildMonoCore by tasks.registering(Exec::class) {
    workingDir = monoCoreDir
    commandLine("bash", File(monoCoreDir, "build-android.sh").path, monoCoreOut.get().asFile.path)
    inputs.dir(File(monoCoreDir, "src"))
    inputs.files(
        File(monoCoreDir, "Cargo.toml"),
        File(monoCoreDir, "Cargo.lock"),
        File(monoCoreDir, "uniffi.toml"),
        File(monoCoreDir, "build-android.sh"),
    )
    outputs.dir(monoCoreOut)
}

tasks.named("preBuild") { dependsOn(buildMonoCore) }

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.splash)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    debugImplementation(libs.compose.tooling)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.guava)
    implementation(libs.palette)
    implementation(libs.webkit)
    implementation(libs.androidx.browser)
    implementation(libs.jna) { artifact { type = "aar" } }
}
