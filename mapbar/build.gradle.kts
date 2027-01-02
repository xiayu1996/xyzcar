import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingProps = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// 播放条组件：比亚迪地图播放条只认名单里的包名，由它用小宇宙的包名转达播放信息。
// 不单独发布，打进适配检测（以后是正式版）的安装包里
android {
    namespace = "com.ryan.xyzcar.mapbar"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.podcast.cosmos"
        minSdk = 24
        targetSdk = 35
        // 改了组件就加一，并同步 MapBarProtocol.VERSION。从 1000 起，才能盖过同包名的「适配检测 B」
        versionCode = 1000
        versionName = "1.0"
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
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (signingProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }

    sourceSets["main"].java.srcDir("src/shared/java")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += setOf("META-INF/**", "kotlin/**", "DebugProbesKt.bin") }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        error += setOf("NewApi", "InlinedApi")
        disable += setOf("GradleDependency", "OldTargetApi", "HardcodedText", "MissingApplicationIcon")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
