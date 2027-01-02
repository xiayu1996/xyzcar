import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("app.cash.paparazzi")
}

val signingProps = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.ryan.xyzcar"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ryan.xyzcar"
        minSdk = 24
        targetSdk = 35
        versionCode = 18
        versionName = "0.1.10"
    }

    signingConfigs {
        create("release") {
            enableV1Signing = true
            enableV2Signing = true
            if (signingProps.isNotEmpty()) {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (signingProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        error += setOf("NewApi", "InlinedApi")
        disable += setOf(
            "GradleDependency",
            "OldTargetApi",
            "UnusedResources",
            "MonochromeLauncherIcon",
            "VectorPath",
            "IconLocation",
            "SetTextI18n",
            "HardcodedText",
            "ProduceStateDoesNotAssignValue", // Compose 1.7 + Kotlin 2.0 存在 K2 UAST 误报
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.9.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.zxing:core:3.5.3") // 登录二维码（纯 Java）

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

// 供 scripts/login-check.sh 把环境变量传给 LoginCheck
tasks.withType<Test>().configureEach {
    val step = providers.environmentVariable("XYZ_STEP").orNull
    if (providers.gradleProperty("pureUnitTests").isPresent) {
        filter {
            excludeTestsMatching("com.ryan.xyzcar.UiSnapshots")
            excludeTestsMatching("com.ryan.xyzcar.UiSnapshots.*")
            excludeTestsMatching("com.ryan.xyzcar.CoverTransitionTest*")
            excludeTestsMatching("com.ryan.xyzcar.LoginCheck")
            excludeTestsMatching("com.ryan.xyzcar.LoginCheck.*")
        }
    }
    listOf("XYZ_STEP", "XYZ_APP_VERSION", "XYZ_APP_BUILD", "XYZ_NO_OPEN", "XYZ_SHAPE", "XYZ_SHOW_N", "XYZ_PROBE").forEach { k ->
        providers.environmentVariable(k).orNull?.let { environment(k, it) }
    }
    environment("XYZ_STATE_DIR", rootProject.file(".logincheck").absolutePath)
    if (step != null) {
        outputs.upToDateWhen { false }
        testLogging {
            showStandardStreams = true
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

val syncScreenshots by tasks.registering {
    doLast {
        val srcDir = file("src/test/snapshots/images")
        val dstDir = rootProject.file("docs/screenshots")
        val thirdPartyDir = File(dstDir, "third-party")
        if (!srcDir.isDirectory) return@doLast
        dstDir.mkdirs()
        thirdPartyDir.mkdirs()
        val prefix = "com.ryan.xyzcar_UiSnapshots_"
        val thirdPartyFiles = setOf("xpengP7Split.png", "car3kUpdates.png", "playerUltrawide.png", "playerSquare.png")
        val keptMain = mutableSetOf<String>()
        val keptThirdParty = mutableSetOf<String>()
        srcDir.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".png") }?.forEach { f ->
            val outName = f.name.removePrefix(prefix)
            if (outName in thirdPartyFiles) {
                f.copyTo(File(thirdPartyDir, outName), overwrite = true)
                keptThirdParty += outName
            } else {
                f.copyTo(File(dstDir, outName), overwrite = true)
                keptMain += outName
            }
        }
        dstDir.listFiles { f -> f.isFile && f.name.endsWith(".png") && f.name !in keptMain }?.forEach { it.delete() }
        thirdPartyDir.listFiles { f -> f.isFile && f.name.endsWith(".png") && f.name !in keptThirdParty }?.forEach { it.delete() }
    }
}
tasks.matching { it.name == "recordPaparazziDebug" }.configureEach { finalizedBy(syncScreenshots) }
