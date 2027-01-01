plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

val pmclVersion = providers.gradleProperty("pmcl.version").orElse("2.2a")

/** Compose native packages only accept numeric x.y.z. Letter suffixes step the patch: 2.1.11a → 2.1.12, 2.1.11b → 2.1.13, 2.2a → 2.2.1. */
fun nativePackageVersion(raw: String): String {
    val trimmed = raw.trim()
    val match = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?""").find(trimmed)
        ?: return "1.0.0"
    val major = match.groupValues[1]
    val minor = match.groupValues[2]
    val patch = match.groupValues[3].toIntOrNull() ?: 0
    val suffix = trimmed.substring(match.range.last + 1)
    val letter = suffix.firstOrNull()
    val bump = when {
        letter == null || letter == '+' -> 0
        letter in 'a'..'z' -> letter - 'a' + 1
        letter in 'A'..'Z' -> letter - 'A' + 1
        else -> 1
    }
    return "$major.$minor.${patch + bump}"
}

val materialIconsFull: Configuration by configurations.creating {
    isCanBeResolved = true
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    add(
        "materialIconsFull",
        "org.jetbrains.compose.material:material-icons-extended-desktop:${libs.versions.compose.multiplatform.get()}"
    )
}

// 完整图标集约 36MB、一万多个图标。发行包只保留界面和自带插件用到的那些。
val materialIconsSubset = tasks.register<Jar>("materialIconsSubset") {
    group = "build"
    description = "Packs only the Material icons referenced by the desktop UI and bundled plugins."
    archiveBaseName.set("material-icons-extended-subset")
    destinationDirectory.set(layout.buildDirectory.dir("icons"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    val sourceDirs = listOf(
        projectDir.resolve("src"),
        rootProject.file("custom-downloader-plugin/src"),
        rootProject.file("hmcl-plugin/src"),
        rootProject.file("mario-plugin/src"),
        rootProject.file("theme-plugin/src"),
        rootProject.file("test-plugin/src"),
        rootProject.file("test-plugin-package/src")
    ).filter { it.isDirectory }
    val iconSources = files(sourceDirs.map { dir ->
        fileTree(dir) { include("**/*.kt", "**/*.java") }
    })
    inputs.files(iconSources).withPropertyName("iconSources")
    inputs.files(materialIconsFull).withPropertyName("materialIconsFull")

    exclude("META-INF/MANIFEST.MF")
    from({
        val keep = linkedSetOf<String>()
        val member = Regex(
            """Icons\.(AutoMirrored\.)?(Default|Filled|Outlined|Rounded|Sharp|TwoTone)\.([A-Za-z0-9_]+)"""
        )
        val qualified = Regex(
            """androidx\.compose\.material\.icons\.(automirrored\.)?(filled|outlined|rounded|sharp|twotone)\.([A-Za-z0-9_]+)"""
        )
        fun styleFolder(style: String): String = when (style.lowercase()) {
            "default", "filled" -> "filled"
            "twotone" -> "twotone"
            else -> style.lowercase()
        }
        fun classEntry(autoMirrored: Boolean, style: String, name: String): String {
            val folder = styleFolder(style)
            val mid = if (autoMirrored) "automirrored/$folder" else folder
            return "androidx/compose/material/icons/$mid/${name}Kt.class"
        }
        iconSources.files.filter { it.isFile }.forEach { source ->
            val text = source.readText()
            member.findAll(text).forEach { match ->
                keep += classEntry(match.groupValues[1].isNotEmpty(), match.groupValues[2], match.groupValues[3])
            }
            qualified.findAll(text).forEach { match ->
                keep += classEntry(match.groupValues[1].isNotEmpty(), match.groupValues[2], match.groupValues[3])
            }
        }
        zipTree(materialIconsFull.singleFile).matching {
            include("META-INF/**")
            keep.forEach { include(it) }
        }
    })

    doLast {
        val out = archiveFile.get().asFile
        val classCount = project.zipTree(out).matching { include("**/*.class") }.files.size
        if (classCount < 30) {
            throw GradleException("图标子集只有 $classCount 个类，源码扫描没有对上图标类")
        }
        if (out.length() > 3L * 1024 * 1024) {
            throw GradleException("图标子集仍有 ${out.length()} 字节，超过预期")
        }
        logger.lifecycle("Material icons subset: $classCount classes, ${out.length() / 1024} KB")
    }
}

kotlin {
    jvm("desktop") {
        // 强制编译为 Java 21 字节码（版本 65），确保 Windows 上 Java 21 可运行
        // 否则用 JDK 24 编译时 Kotlin 会 fallback 到 JVM_22，Java 21 运行时报 UnsupportedClassVersionError
        compilations.all {
            kotlinOptions.jvmTarget = "21"
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(files(materialIconsSubset.flatMap { it.archiveFile }))
            implementation(compose.components.resources)
            implementation(libs.kotlin.coroutines.core)
        }

        val desktopMain by getting {

            dependencies {
                // 安装包只带当前系统的 Skiko。其余系统由 fatJarExtraNatives 打进 fat jar。
                implementation(compose.desktop.currentOs)

                implementation(project(":core"))
                implementation(project(":cli"))
                implementation(project(":video"))
                implementation(project(":music"))
                implementation("com.github.PCML-Z:ECXP-LSN:v1.0.0")

                // WebSocket 服务宿主（伴随模式）
                implementation(libs.ktor.server.core)
                implementation(libs.ktor.server.cio)
                implementation(libs.ktor.server.websockets)
                implementation(libs.ktor.server.content.negotiation)
                implementation(libs.ktor.serialization.gson)

                // 条码/二维码生成（配对码展示）
                implementation(libs.zxing.core)
                implementation(libs.zxing.javase)

                // 自定义背景视频解码（FFmpeg 原生库由 :video 模块的 runtime 依赖提供）
                implementation(libs.javacv)

                // JavaFX 只留给 HMCL 和插件的界面嵌入。Wiki 与 embed=web 改走系统浏览器，
                // 不再打包 javafx-web（WebKit，约 32MB）。
                // openjfx 必须显式指定 OS+架构 classifier，否则：
                // 1. 无 classifier 只拉到空壳 pom，编译报 unresolved javafx.*
                // 2. mac classifier 默认 x86_64，Apple Silicon 会加载失败
                //    (libprism_es2.dylib: incompatible architecture have x86_64 need arm64)
                //    导致 QuantumRenderer 初始化失败 → 整个窗口卡死
                // 3. 每个模块的 classifier jar 独立，传递依赖不带 classifier，需全部显式声明
                val fxVer = libs.versions.javafx.get()
                val osName = System.getProperty("os.name").lowercase()
                val osArch = System.getProperty("os.arch").lowercase()
                val fxClassifier = when {
                    osName.contains("mac") && osArch.contains("aarch64") -> "mac-aarch64"
                    osName.contains("mac") -> "mac"
                    osName.contains("windows") -> "win"
                    osName.contains("linux") && osArch.contains("aarch64") -> "linux-aarch64"
                    osName.contains("linux") -> "linux"
                    else -> "linux"
                }
                listOf("javafx-base", "javafx-graphics", "javafx-controls", "javafx-swing", "javafx-media").forEach {
                    implementation("org.openjfx:$it:$fxVer:$fxClassifier")
                }
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.pmcl.ui.MainKt"
        // 悬浮窗要读 AWT 的 NSWindow，才能出现在 macOS 全屏 Space 上
        jvmArgs(
            "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
            "--add-exports=java.desktop/sun.lwawt=ALL-UNNAMED",
            "--add-exports=java.desktop/sun.lwawt.macosx=ALL-UNNAMED"
        )

        // Compose 1.7 默认 ProGuard 7.2.2 最高只到 classfile 62（Java 18）。
        // 本项目 jvmTarget=21，packageRelease* 会在 :ui:proguardReleaseJars 失败。
        // 先关掉 release ProGuard，保证安装包能打出来；版本钉到 7.6.1 方便以后再开。
        buildTypes.release.proguard {
            version.set("7.6.1")
            isEnabled.set(false)
        }

        nativeDistributions {
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Pkg,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Exe,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Rpm
            )
            packageName = "pmcl"
            packageVersion = nativePackageVersion(pmclVersion.get())

            // jlink 默认仅按显式 module 依赖打包，反射/运行时加载的模块需手动声明
            // 缺失会导致 NoClassDefFoundError: java/lang/management/ManagementFactory 等
            modules(
                "java.management",      // ManagementFactory（Ktor/JavaFX 运行时检测）
                "java.net.http",        // Ktor CIO engine / HTTP 客户端
                "java.naming",          // JNDI（部分库初始化引用）
                "java.sql",             // JDBC（如未来扩展）
                "java.transaction.xa",  // 事务（部分库引用）
                "java.scripting",       // Nashorn/ScriptEngine
                "java.desktop",         // AWT/Swing（FileDialog、JFXPanel 宿主）
                "java.instrument",      // agent 支持（部分启动器场景）
                "java.compiler",        // 自动化命令编译 Java 源码
                "jdk.compiler",         // javac，发行版里编译自动化 Java
                "jdk.crypto.cryptoki",  // 加密 provider（HTTPS 握手需要）
                "jdk.crypto.ec",        // EC 曲线（TLS 1.3 / Xbox 认证）
                "jdk.management",       // jdk.management.* 子包
                "jdk.unsupported",      // sun.misc.Unsafe（部分 native / Netty 直接使用）
                "jdk.security.auth",    // JAAS（部分认证流程）
                "jdk.httpserver"        // 本机 Cursor MCP
            )

            windows {
                menuGroup = "PMCL"
                upgradeUuid = "7f5e9c8a-3b2d-4e1f-9a8c-1b6d5e4f7a2c"
                iconFile.set(project.file("src/commonMain/resources/pmcl_icon.ico"))
            }
            macOS {
                bundleID = "com.pmcl.ui"
                iconFile.set(project.file("src/commonMain/resources/pmcl.icns"))
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDisplayName</key>
                        <string>PMCL</string>
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>PMCL 需要访问本地网络，以检测 Minecraft 局域网世界并使用陶瓦联机创建或加入房间。</string>
                    """.trimIndent()
                }
            }
            linux {
                packageName = "pmcl"
                iconFile.set(project.file("src/commonMain/resources/pmcl_icon.png"))
            }
        }
    }
}

// 安装包不包含这些库。fat jar 带上各系统的 Skiko 和 FFmpeg，java -jar 仍可跨平台运行。
val fatJarExtraNatives: Configuration by configurations.creating {
    isCanBeResolved = true
    isCanBeConsumed = false
    // 与 desktopRuntimeClasspath 相同的属性，才能选中 Skiko 的桌面变体而不是 Android。
    attributes {
        attribute(
            org.gradle.api.attributes.Usage.USAGE_ATTRIBUTE,
            objects.named(
                org.gradle.api.attributes.Usage::class.java,
                org.gradle.api.attributes.Usage.JAVA_RUNTIME
            )
        )
        attribute(
            org.gradle.api.attributes.Category.CATEGORY_ATTRIBUTE,
            objects.named(
                org.gradle.api.attributes.Category::class.java,
                org.gradle.api.attributes.Category.LIBRARY
            )
        )
        attribute(
            org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(
                org.gradle.api.attributes.java.TargetJvmEnvironment::class.java,
                org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM
            )
        )
        attribute(
            org.gradle.api.attributes.Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java),
            "jvm"
        )
    }
}

dependencies {
    fatJarExtraNatives(compose.desktop.macos_arm64)
    fatJarExtraNatives(compose.desktop.macos_x64)
    fatJarExtraNatives(compose.desktop.windows_x64)
    fatJarExtraNatives(compose.desktop.linux_x64)
    fatJarExtraNatives(compose.desktop.linux_arm64)
    val ffmpegVersion = libs.versions.ffmpeg.get()
    @Suppress("UNCHECKED_CAST")
    val ffmpegClassifiers = gradle.extra["pmclFfmpegClassifiers"] as List<String>
    ffmpegClassifiers.forEach { classifier ->
        fatJarExtraNatives("org.bytedeco:ffmpeg:$ffmpegVersion:$classifier")
    }
}

listOf("desktopCompileClasspath", "desktopRuntimeClasspath").forEach { name ->
    configurations.named(name).configure {
        exclude(group = "org.jetbrains.compose.material", module = "material-icons-extended")
        exclude(group = "org.jetbrains.compose.material", module = "material-icons-extended-desktop")
    }
}

// 跨平台 fat jar：包含所有依赖。安装包只用当前系统的原生库，这里再补上其余系统。
tasks.register<Jar>("fatJar") {
    dependsOn("desktopJar")
    archiveBaseName.set("pmcl")
    archiveClassifier.set("all")
    // 文件名不能用发行标题。Windows 不允许冒号，标题仍写在清单的 Implementation-Version 里。
    archiveVersion.set(nativePackageVersion(pmclVersion.get()))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    // 合并后的条目可能超过 65535，需要 Zip64。
    isZip64 = true

    manifest {
        attributes(
            "Main-Class" to "com.pmcl.ui.MainKt",
            "Implementation-Version" to pmclVersion.get()
        )
    }

    // 合入 desktop 主类输出
    from(tasks.named<Jar>("desktopJar").get().archiveFile.map { zipTree(it) })

    // 合入运行时所有依赖 jar
    from({
        configurations.named("desktopRuntimeClasspath").get()
            .filter { it.name.endsWith("jar") }
            .map { zipTree(it) }
    })

    // 其余系统的 Skiko 与 FFmpeg。同名类由上面的运行时副本保留。
    from({
        configurations.named("fatJarExtraNatives").get()
            .filter { it.name.endsWith("jar") }
            .map { zipTree(it) }
    })

    // 排除签名文件冲突
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    // 排除所有 module-info.class（fat jar 作为 unnamed module 运行，否则 Java 9+ 启动时报 JNI 错误）
    exclude("module-info.class")
    exclude("META-INF/versions/*/module-info.class")

    // M3 合规修复：保留开源协议元数据，满足 Apache 2.0 / MIT / BSD 等协议的归属要求
    // - META-INF/maven/** 包含 groupId/artifactId/version 的 POM 元数据（各依赖路径不同，不冲突，自动合并）
    // - META-INF/LICENSE* / META-INF/NOTICE* 文件由 duplicatesStrategy = EXCLUDE 自动保留第一份副本
    // - 不排除 LICENSE / NOTICE / pom.properties / pom.xml，确保协议合规
}

// Compose 1.7 的 jlink 任务有压缩开关，但 DSL 没有暴露。ZIP 对应 --compress=2，模块都还在。
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask>().configureEach {
    val zip = Class.forName("org.jetbrains.compose.desktop.application.internal.RuntimeCompressionLevel")
        .enumConstants
        .first { (it as Enum<*>).name == "ZIP" }
    @Suppress("UNCHECKED_CAST")
        val property = javaClass.getMethod("getCompressionLevel\$compose").invoke(this)
            as org.gradle.api.provider.Property<Any>
        property.set(zip)
}

// 宣传片素材采集：离屏渲染真实 UI 成序列帧，不依赖屏幕录制权限。
// 用法：./gradlew :ui:promoCapture --args="promo/frames smoke"
tasks.register<JavaExec>("promoCapture") {
    group = "promo"
    description = "离屏渲染真实 PMCL UI 为宣传片序列帧"
    dependsOn("compileKotlinDesktop", "desktopProcessResources")
    val desktopMain = kotlin.targets.getByName("desktop").compilations.getByName("main")
    classpath = files(desktopMain.output.allOutputs, configurations.named("desktopRuntimeClasspath"))
    mainClass.set("com.pmcl.ui.PromoCaptureKt")
    jvmArgs(
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.lwawt=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.lwawt.macosx=ALL-UNNAMED",
        "-Djava.awt.headless=false"
    )
    workingDir = rootProject.projectDir
}
