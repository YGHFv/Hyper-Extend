import org.gradle.api.tasks.Sync
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 本机配置不入库；CI 从同一组固定密钥的 Secrets 注入，Release 绝不回退到 debug。
val releaseSigningProperties = Properties().apply {
    rootProject.file("signing.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
fun releaseSigningValue(name: String, environment: String): String? =
    providers.environmentVariable(environment).orNull?.takeIf { it.isNotBlank() }
        ?: releaseSigningProperties.getProperty(name)?.takeIf { it.isNotBlank() }

val releaseStorePath = releaseSigningValue("storeFile", "HYPEREXTEND_KEYSTORE_PATH")
val releaseStorePassword = releaseSigningValue("storePassword", "HYPEREXTEND_STORE_PASSWORD")
val releaseKeyAlias = releaseSigningValue("keyAlias", "HYPEREXTEND_KEY_ALIAS")
val releaseKeyPassword = releaseSigningValue("keyPassword", "HYPEREXTEND_KEY_PASSWORD")
val releaseCertificateSha256 = releaseSigningValue("certificateSha256", "HYPEREXTEND_CERTIFICATE_SHA256")
val fixedCertificateSha256 = rootProject.file("signing-certificate.sha256").readText().trim()

val validateFixedReleaseSigning = tasks.register("validateFixedReleaseSigning") {
    group = "verification"
    description = "核对固定 Release 密钥及证书指纹，缺失或不匹配时中止构建"
    doLast {
        check(listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword,
            releaseCertificateSha256).all { !it.isNullOrBlank() }) {
            "缺少固定 Release 签名配置：请填写 signing.properties 或 HYPEREXTEND_* 环境变量；禁止回退到 debug 签名"
        }
        val expected = requireNotNull(releaseCertificateSha256).replace(":", "").lowercase()
        check(expected.matches(Regex("[0-9a-f]{64}"))) { "固定签名 certificateSha256 必须是完整 SHA-256 指纹" }
        check(expected == fixedCertificateSha256) { "签名配置与仓库固定证书不一致，拒绝更换发布身份" }
        val signingFile = rootProject.file(requireNotNull(releaseStorePath))
        check(signingFile.isFile) { "固定 Release 密钥文件不存在" }
        val keyStore = KeyStore.getInstance(signingFile, requireNotNull(releaseStorePassword).toCharArray())
        val alias = requireNotNull(releaseKeyAlias)
        check(keyStore.isKeyEntry(alias)) { "固定 Release 密钥别名不存在或没有私钥" }
        val certificate = requireNotNull(keyStore.getCertificate(alias)) { "固定 Release 签名证书不存在" }
        val actual = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        check(actual == expected) { "Release 密钥证书与指定的固定 SHA-256 指纹不一致，拒绝构建" }
        check(keyStore.getKey(alias, requireNotNull(releaseKeyPassword).toCharArray()) is java.security.PrivateKey) {
            "固定 Release 签名条目不是私钥"
        }
        logger.lifecycle("固定 Release 签名校验通过，证书 SHA-256：$actual")
    }
}

// 原生载体尚未通过宿主验收，只在显式请求的本地原型构建中打包。
val launcherNativePrototype = providers.gradleProperty("launcherNativePrototype")
    .map { it.toBooleanStrict() }.getOrElse(false)
val launcherNativeExperimentalInstall = providers.gradleProperty("launcherNativeExperimentalInstall")
    .map { it.toBooleanStrict() }.getOrElse(false)

check(!launcherNativeExperimentalInstall || launcherNativePrototype) {
    "launcherNativeExperimentalInstall 只能与 launcherNativePrototype 一起启用"
}

val mergedLauncherNativeResources = layout.buildDirectory.dir("generated/launcherNativeResources")
val mergeLauncherNativeResources = if (launcherNativePrototype) {
    tasks.register<Sync>("mergeLauncherNativeResources") {
        from("src/main/resources")
        from("src/launcherNative/resources") {
            // 这个文件只描述原生身份；最终 APK 需要同时保留 Java 宿主作用域。
            exclude("META-INF/xposed/scope.list")
        }
        into(mergedLauncherNativeResources)
        doLast {
            val mainScope = file("src/main/resources/META-INF/xposed/scope.list")
                .readLines().map(String::trim).filter(String::isNotEmpty)
            val nativeScope = file("src/launcherNative/resources/META-INF/xposed/scope.list")
                .readLines().map(String::trim).filter(String::isNotEmpty)
            val mergedScope = (mainScope + nativeScope).distinct().joinToString("\n", postfix = "\n")
            file(mergedLauncherNativeResources.get().asFile.resolve("META-INF/xposed/scope.list"))
                .apply { parentFile.mkdirs(); writeText(mergedScope) }
        }
    }
} else null

android {
    namespace = "io.github.YGHFv.HyperExtend"
    // miuix 0.9.4 → Compose 这套栈要求 compileSdk 37（允许高于 targetSdk，不影响运行时行为）。
    compileSdk = 37

    if (launcherNativePrototype) {
        ndkVersion = "29.0.14206865"
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
        sourceSets.getByName("main") {
            kotlin.directories += "src/launcherNative/java"

            // 同名 scope.list 不能依赖资源目录覆盖：覆盖会把 Java 宿主作用域裁成桌面和 system，
            // 结果是原生库能被发现，但 SystemUI/MiSound 的 Java 入口根本不会进入。
            // 原型只把 launcherNative 的原生清单合入主资源，并显式生成两侧作用域的并集。
            resources.srcDir(mergedLauncherNativeResources.get().asFile)
        }
        sourceSets.getByName("test") {
            kotlin.directories += "src/launcherNativeTest/java"
        }
    }

    defaultConfig {
        applicationId = "io.github.YGHFv.HyperExtend"
        // libxposed api 102 的 AAR 自己声明 minSdkVersion 26，低于它 Gradle 会拒绝合并。
        minSdk = 26
        // 基准平台是澎湃 OS 4（Android 16），targetSdk 停在 35 是刻意的：
        // 模块本体没有需要 36/37 行为变更的功能，抬上去只会多引入一层前台服务与通知的限制。
        targetSdk = 35
        versionCode = 10
        versionName = "0.2.2"
        if (launcherNativePrototype) {
            ndk { abiFilters += "arm64-v8a" }
            externalNativeBuild {
                cmake {
                    arguments += "-DANDROID_STL=none"
                    arguments += "-DLAUNCHER_NATIVE_EXPERIMENTAL_INSTALL=$launcherNativeExperimentalInstall"
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        // 模块主界面（ui/SettingsActivity）用 miuix（Compose Multiplatform 库）绘制；
        // 注入宿主进程的部分不参与 Compose。
        compose = true
    }

    // DexKit 从模块 APK 直接映射原生库，不在宿主目录提取文件。
    packaging { jniLibs { useLegacyPackaging = false } }

    // 正式构建使用固定私钥；debug 仅供本地调试，签名与压缩配置均与 Release 分离。
    signingConfigs {
        create("release") {
            storeFile = releaseStorePath?.let { rootProject.file(it) }
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }
    buildTypes {
        debug {
            // 只用于本地排查（断点、未混淆的堆栈）。**不要把它装到设备上日常使用**：
            // 没有 R8，注入宿主进程的是一份几十 MB 的未压缩 dex（实测未压缩 13 个 dex 合计约 31 MB，
            // release 压完只剩 2.4 MB），而宿主是 SystemUI / system_server ——
            // 这就是「启用模块之后整机发卡」的直接原因。日常装 app-release.apk，见下面 release 的注释。
        }
        release {
            isMinifyEnabled = true
            // 资源不压缩：真正拖慢宿主的是 dex，而资源里有一批只被 XML / manifest 引用的条目，
            // 为省几百 KB 去冒「某个资源被误删」的风险不划算。
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildTypes.configureEach {
        buildConfigField("long", "BUILD_TIME", "${System.currentTimeMillis()}L")
        buildConfigField("boolean", "LAUNCHER_NATIVE_PROTOTYPE", launcherNativePrototype.toString())
    }
}

// 配置阶段不阻挡单测和 debug；所有正式构建必须先核对固定签名。
tasks.matching { it.name == "preReleaseBuild" || it.name == "validateSigningRelease" }
    .configureEach { dependsOn(validateFixedReleaseSigning) }

if (launcherNativePrototype) {
    // AGP 不会为自定义生成目录自动推导 Sync 任务依赖，显式接入 Java 资源处理任务。
    val mergeTask = requireNotNull(mergeLauncherNativeResources)
    tasks.matching { it.name == "processReleaseJavaRes" || it.name == "processDebugJavaRes" }
        .configureEach { dependsOn(mergeTask) }
}

dependencies {
    implementation("org.luckypray:dexkit:2.3.0")
    testImplementation("junit:junit:4.13.2")
    // 模块主界面：miuix（HyperOS 风格 Compose UI 库）+ activity-compose 提供的 setContent。
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.4")
    // 顶栏/底栏毛玻璃。用 miuix 官方 blur 库，与 miuix-ui 同版本、同一家发布，不引入第三套图形栈。
    // 它声明 minSdk 33，低版本走运行时门禁，manifest 里放行合并。
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.4")

    // XposedService / RemotePreferences：这个 AAR 自带一个 <provider>，要让 manifest 合并进模块 APK，
    // 框架才能在模块 App 进程里把 XposedService 的 binder 递过来（设置读写就靠它）。
    implementation("io.github.libxposed:service:102.0.0")

    // ANIP（Android Notification Icon Project）：通知图标库的资源来源与缓存。
    // 与上游 MIUINativeNotifyIcon 同一套 SDK：模块进程与被注入的 SystemUI 进程各自实例化，
    // 各自有私有缓存（跨 uid 不共享，见 core/NotifyIconLibrary 的注释）。
    implementation("com.highcapable.anip:anip-sdk:1.0.0")

    // 只存在于被注入的进程，绝不能打进模块 APK —— compileOnly 是硬要求，
    // 打成 implementation 会让模块进程加载到一份假的 API 实现。
    // ⚠️ 宿主的其他类同样不能编译依赖：模块类加载器在宿主进程里解析不到它们，
    // 直接引用会 NoClassDefFoundError —— 只能反射 / 鸭子类型。
    compileOnly("io.github.libxposed:api:102.0.0")
}
