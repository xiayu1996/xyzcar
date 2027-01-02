import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("app.cash.paparazzi")
}

val signingProps = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// 换包名的版本只给「换包名测试」用：内容相同，只有包名和名称不同。
// 用法：./gradlew :probe:assembleRelease -Pidentity=cosmos；名单和 Identity.kt 一致，由单元测试核对
val identities = mapOf(
    "netease" to ("com.netease.cloudmusic.iot" to "适配检测 A"),
    "cosmos" to ("app.podcast.cosmos" to "适配检测 B"),
    "lunacar" to ("com.luna.music.car" to "适配检测 C"),
    "luna" to ("com.luna.music" to "适配检测 D"),
)
val identity = providers.gradleProperty("identity").orNull?.takeIf { it.isNotEmpty() }
val identityApp = identity?.let { checkNotNull(identities[it]) { "不认识的 identity：$it" } }

android {
    namespace = "com.ryan.xyzcar.probe"
    compileSdk = 35

    defaultConfig {
        applicationId = identityApp?.first ?: "com.ryan.xyzcar.probe"
        minSdk = 24
        targetSdk = 35
        versionCode = 5
        versionName = "0.1.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("string", "app_name", identityApp?.second ?: "XYZCar 适配检测")
        buildConfigField("String", "IDENTITY", "\"${identity.orEmpty()}\"")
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    sourceSets["main"].java.srcDir("../mapbar/src/shared/java")
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging { resources.excludes += setOf("META-INF/**", "kotlin/**", "DebugProbesKt.bin") }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        error += setOf("NewApi", "InlinedApi")
        disable += setOf("GradleDependency", "OldTargetApi", "SetTextI18n", "HardcodedText", "MonochromeLauncherIcon", "IconLocation")
    }
}

abstract class BundleApk : DefaultTask() {
    @get:InputFile abstract val apk: RegularFileProperty
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction fun run() { apk.get().asFile.copyTo(out.file("mapbar.apk").get().asFile, overwrite = true) }
}

// 主工具自带播放条组件；换包名的版本用不上
androidComponents {
    onVariants { v ->
        if (identity != null) return@onVariants
        val name = v.name.replaceFirstChar(Char::uppercase)
        val suffix = if (v.name == "release" && signingProps.isEmpty()) "-unsigned" else ""
        val task = tasks.register<BundleApk>("bundleMapBar$name") {
            dependsOn(":mapbar:assemble$name")
            apk.set(project(":mapbar").layout.buildDirectory.file("outputs/apk/${v.name}/mapbar-${v.name}$suffix.apk"))
        }
        v.sources.assets?.addGeneratedSourceDirectory(task, BundleApk::out)
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // 只用其中的二维码编码器，发布包里其余部分会被裁掉
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

tasks.withType<Test>().configureEach {
    if (providers.gradleProperty("pureUnitTests").isPresent) {
        filter { excludeTestsMatching("com.ryan.xyzcar.probe.ProbeSnapshots*") }
    }
}
