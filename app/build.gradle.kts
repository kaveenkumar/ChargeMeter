plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

/**
 * Single source of truth for the version, used both for `versionName` and for the stamped APK copy
 * dropped in the repo root. Declared before the `android` block because `onVariants` callbacks can
 * fire during configuration and a script-level `val` is only initialised where it is written.
 *
 * Still 0.x deliberately: nothing has been published, the release build is unsigned, and 1.0.0 is
 * reserved for the first signed Play release. Big changes take the minor number, small ones the patch;
 * `versionCode` below increments on every entry in CHANGELOG.md and must never be reused.
 */
val appVersionName = "0.15.0"

android {
    namespace = "com.chargemeter.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.chargemeter.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 21
        versionName = appVersionName

        testInstrumentationRunner = "com.chargemeter.app.HiltTestRunner"
        // Room schema export: keeps migration history reviewable in VCS.
        ksp { arg("room.schemaLocation", "$projectDir/schemas") }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/LICENSE.md",
            "/META-INF/LICENSE-notice.md",
        )
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

/**
 * Drops a version-stamped copy of every built APK in the repo root, so the artifact to sideload is
 * always `./ChargeMeter-v<versionName>.apk` and never a hunt through `app/build/outputs/apk/...`
 * followed by a rename.
 *
 * Wired through `androidComponents.onVariants` rather than the old `applicationVariants` API: the
 * output path is taken from the variant's own APK artifact provider, so it stays correct if the
 * output directory, splits, or signing config ever change. Registered as a `finalizedBy` on each
 * `assemble<Variant>` task, so it runs after a successful build and nothing else has to be typed.
 *
 * The debug variant gets the bare name because it is the installable one; release is unsigned until a
 * keystore exists, and an unsigned APK that looks like the shippable one is a trap worth labelling.
 */
androidComponents {
    onVariants { variant ->
        val capitalised = variant.name.replaceFirstChar { it.uppercaseChar() }
        val suffix = if (variant.buildType == "release") "-release-unsigned" else ""
        val target = "ChargeMeter-v$appVersionName$suffix.apk"

        val apkDir = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK)
        // Resolved to a plain File at configuration time so nothing captures the Project into the
        // execution graph, which the configuration cache forbids.
        val destination = rootProject.layout.projectDirectory.file(target).asFile

        // Deliberately not a `Copy` task. A Copy with `into(rootDir)` declares the entire project
        // directory as an output, which overlaps other tasks' declared locations and fails Gradle's
        // implicit-dependency validation (`createDebugApkListingFileRedirect` trips on it). Declaring
        // the single destination file keeps the output precise.
        val copyTask = tasks.register("copy${capitalised}ApkToRoot") {
            description = "Copies the $capitalised APK to the repo root as $target."
            inputs.dir(apkDir).withPropertyName("apkDirectory")
            outputs.file(destination).withPropertyName("stampedApk")
            // Stale-copy insurance: the destination lives outside the build directory, so a copy
            // deleted or overwritten by hand would otherwise leave the task falsely up to date.
            outputs.upToDateWhen { false }
            doLast {
                // One APK per variant here: no splits or ABI filters are configured. `single` rather
                // than `first` so that assumption fails loudly if that ever changes, instead of
                // silently stamping whichever file the filesystem happened to list first.
                val built = apkDir.get().asFile.listFiles()
                    ?.filter { it.isFile && it.extension == "apk" }
                    ?.singleOrNull()
                    ?: error("Expected exactly one APK in ${apkDir.get().asFile}")
                built.copyTo(destination, overwrite = true)
                logger.lifecycle("APK: ${destination.name} (${built.length() / 1024} KiB)")
            }
        }

        tasks.matching { it.name == "assemble$capitalised" }.configureEach {
            finalizedBy(copyTask)
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    // hiltViewModel() moved here from hilt-navigation-compose in 1.4.0.
    implementation(libs.hilt.lifecycle.viewmodel.compose)
    implementation(libs.hilt.work)
    ksp(libs.hilt.ext.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.hilt.android)
    kspAndroidTest(libs.hilt.compiler)
    androidTestImplementation("com.google.dagger:hilt-android-testing:${libs.versions.hilt.get()}")
}
