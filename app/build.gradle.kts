import java.util.Base64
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

/**
 * 客户端访问常量在**构建期做可逆编码**后注入。
 *
 * 这不是加密 —— 客户端必须能还原端点，任何逆向者最终也能拿到。
 * 目的只是让 `strings` / jadx 不能一把扫出明文 URL 与访问凭证。
 * 真正的信任根是下面注入的 RSA 公钥：清单由离线私钥签名，
 * 即使端点与凭证全部泄露，攻击者也推不出能通过验签的更新。
 *
 * 私钥（update-rsa.key）只留在本机 `~/.chronotable/`，永不进入工程或 APK。
 */
fun obfuscate(s: String): String {
    val src = s.toByteArray(Charsets.UTF_8)
    val xored = ByteArray(src.size) { i -> (src[i].toInt() xor 0x5A).toByte() }
    return Base64.getEncoder().encodeToString(xored)
}

val keysDir = file(System.getProperty("user.home") + "/.chronotable")
val accessSecret = (
    System.getenv("CHRONOTABLE_ACCESS_SECRET")?.takeIf { it.isNotBlank() }
        ?: keysDir.resolve("access.secret").takeIf { it.exists() }?.readText()?.trim().orEmpty()
    )
val updatePublicKey = (
    System.getenv("CHRONOTABLE_UPDATE_PUBLIC_KEY")?.takeIf { it.isNotBlank() }
        ?: keysDir.resolve("update-rsa.pub").takeIf { it.exists() }?.readText()
            ?.lineSequence()?.filter { !it.startsWith("-----") && it.isNotBlank() }
            ?.joinToString("")?.trim().orEmpty()
    )
val endpointUrl = (
    System.getenv("CHRONOTABLE_UPDATE_URL")?.takeIf { it.isNotBlank() }
        ?: rootProject.file("tools/update-source.txt").takeIf { it.exists() }
            ?.readText()?.trim().orEmpty()
    )
/** 官方签名证书 SHA-256（公开值；价值不在保密，而在「别人签不出同样指纹」） */
val officialSignerSha256 = "5912daec7822afd950b3df4437deebc28da9f60bffa53f30d8d206cca7f3e594"

android {
    namespace = "dev.chronotable"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "dev.chronotable"
        minSdk = 26
        // 目标 SDK 36：Android 17 (API 37) 的新行为尚未真机验证，暂时保持 36
        @Suppress("ExpiredTargetSdkVersion", "OldTargetApi")
        targetSdk = 36
        versionCode = 22
        versionName = "1.4.4"
        buildConfigField("String", "CT_ENDPOINT_ENC", "\"${obfuscate(endpointUrl)}\"")
        buildConfigField("String", "CT_SIGNATURE_ENC", "\"${obfuscate(endpointUrl + ".sig")}\"")
        buildConfigField("String", "CT_ACCESS_ENC", "\"${obfuscate(accessSecret)}\"")
        buildConfigField("String", "CT_UPDATE_PUBKEY", "\"$updatePublicKey\"")
        buildConfigField("String", "CT_SIGNER_SHA256", "\"$officialSignerSha256\"")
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
                // 攻击报告 P1-3：显式签上 v3（AGP 默认只给这个工程签了 v2）。
                // v3 的 lineage 是日后做签名密钥轮换的前提；v2 保留以兼容旧系统。
                enableV2Signing = true
                enableV3Signing = true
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