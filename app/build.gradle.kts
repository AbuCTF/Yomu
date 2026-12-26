import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.roborazzi)
}

// The only place with the version. The code is the same three numbers: 0.1.31 is 100031.
val version = "0.1.34"
val code = version.split('.').map(String::toInt).let { (a, b, c) -> a * 10_000_000 + b * 100_000 + c * 1 }

// The key of the releases is never in the repo. Without it a release is built all the same, and nobody has signed it.
val signing = rootProject.file("signing/keystore.properties")

android {
    namespace = "io.github.abuctf.yomu"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.abuctf.yomu"
        minSdk = 26
        targetSdk = 37
        versionName = version
        versionCode = code
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signing.exists()) create("release") {
            val key = Properties().apply { signing.reader().use(::load) }
            storeFile = signing.resolveSibling(key.getProperty("file"))
            storePassword = key.getProperty("password")
            keyAlias = key.getProperty("alias")
            keyPassword = key.getProperty("password")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // To try on a phone: as small and as fast as a release, and it goes over a debug build with everything that is in it.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    // Android puts these beside a release, so they have another name there.
    sourceSets.named("trial") { res.directories.add("src/debug/res") }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Stay English only until there are translations, and keep the library texts of other languages out.
    androidResources { localeFilters += "en" }

    packaging { resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            it.maxParallelForks = 3
            // GitHub shares them between several machines: -Ppart=2/6 takes every sixth class. The first part gets the shorter ones, because it does more than that.
            providers.gradleProperty("part").orNull?.let { part ->
                val (number, of) = part.split('/').map(String::toInt)
                val classes = fileTree("src/test") { include("**/*Test.kt") }.files.sortedWith(compareBy({ file -> -file.length() }, { file -> file.name })).map { file -> file.nameWithoutExtension }
                it.filter { classes.filterIndexed { i, _ -> i % of == of - number }.forEach { name -> includeTestsMatching("*.$name") } }
            }
            it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            it.systemProperty("roborazzi.test.record", "true")
            it.testLogging {
                // On GitHub every test says that it starts. If the whole program ends, the last ones are who did it.
                if (System.getenv("CI") != null) events("failed", "started") else events("failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        optIn.addAll(
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.ui.text.ExperimentalTextApi",
        )
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":comic"))
    implementation(project(":engine"))
    implementation(project(":sources"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.core.splashscreen)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.okhttp)
    implementation(libs.profileinstaller)
    implementation(libs.room.runtime)
    implementation(libs.serialization.json)
    implementation(libs.work.runtime)
    ksp(libs.room.compiler)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.test.ext.junit)
    testImplementation(libs.truth)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.work.testing)
}
