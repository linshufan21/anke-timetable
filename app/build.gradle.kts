import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * 从 `local.properties` 读本地配置（该文件不入库；CI 用环境变量替代）。
 *
 * 只在这里读一次：明文口令、SDK 路径这类"因机器而异"的东西绝不写进 build 脚本。
 */
val localProps: Map<String, String> = rootProject.file("local.properties").let { f ->
    if (!f.exists()) {
        emptyMap()
    } else {
        val p = Properties()
        f.inputStream().use { p.load(it) }
        val out = mutableMapOf<String, String>()
        p.forEach { (k, v) -> out[k.toString()] = v.toString() }
        out
    }
}

fun secret(envName: String, propName: String): String? =
    System.getenv(envName)?.takeIf { it.isNotBlank() }
        ?: localProps[propName]?.takeIf { it.isNotBlank() }

val releaseStoreFile = secret("CHRONOTABLE_STORE_FILE", "chronotable.storeFile")
val releaseStorePassword = secret("CHRONOTABLE_STORE_PASSWORD", "chronotable.storePassword")
val releaseKeyAlias = secret("CHRONOTABLE_KEY_ALIAS", "chronotable.keyAlias")
val releaseKeyPassword = secret("CHRONOTABLE_KEY_PASSWORD", "chronotable.keyPassword")

android {
    namespace = "dev.chronotable"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "dev.chronotable"
        minSdk = 26
        // 目标 SDK 36：Android 17 (API 37) 的新行为尚未真机验证，暂时保持 36
        @Suppress("ExpiredTargetSdkVersion", "OldTargetApi")
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.1"
    }

    signingConfigs {
        // 自签名证书：用于正式安装包。
        // 口令**不落源码**：优先读环境变量，其次 `local.properties`（本机私有，已 .gitignore）。
        // 两者都没有时下面的 signingConfig 不会被创建 —— release 构建会明确失败，
        // 而不是带着默认调试签名打出一个"看起来能发"的包。
        if (releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // debug 与 release 同应用 ID：手机上只装一个图标，避免两个包互相混淆
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")

            // 签名配置缺失时**明确失败**，而不是静默产出一个 `app-release-unsigned.apk`。
            // 评审结论 A-01 的根因之一就是"构建能过，但产物不是能发的那个"。
            if (signingConfig == null) {
                val msg = """
                    缺少 release 签名配置，拒绝构建可分发产物。
                    请设置下面任一来源（两者都没有时不会静默使用调试签名）：
                      环境变量：CHRONOTABLE_STORE_FILE / CHRONOTABLE_STORE_PASSWORD /
                                CHRONOTABLE_KEY_ALIAS / CHRONOTABLE_KEY_PASSWORD
                      local.properties：chronotable.storeFile / .storePassword / .keyAlias / .keyPassword
                    参考 local.properties.sample。
                """.trimIndent()
                if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }) {
                    throw GradleException(msg)
                } else {
                    logger.warn(msg)
                }
            }
        }
    }

    // 只发 ARM 手机：x86/x86_64 的 native 库对真机分发毫无意义（能省一份体积，也少一条攻击面）
    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // 崩溃日志里要记录当前版本号；也让 H-12 的"接口环境从 BuildConfig 注入"成为可能
        buildConfig = true
    }

    lint {
        lintConfig = file("lint.xml")
        // 工程规范要求：lint 报错就不能出包
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    // 单元测试里用真实实现替换 android.jar 里只会抛异常的 org.json
    testImplementation("org.json:json:20240303")
}