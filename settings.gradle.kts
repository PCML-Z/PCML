rootProject.name = "pmcl"

// 安装包只打入当前系统的 FFmpeg。fat jar 再用全部分类器补齐，供 java -jar 跨平台运行。
val pmclOs = System.getProperty("os.name").lowercase()
val pmclArch = System.getProperty("os.arch").lowercase()
gradle.extra["pmclFfmpegClassifier"] = when {
    pmclOs.contains("mac") && (pmclArch.contains("aarch64") || pmclArch.contains("arm")) -> "macosx-arm64"
    pmclOs.contains("mac") -> "macosx-x86_64"
    pmclOs.contains("windows") -> "windows-x86_64"
    pmclArch.contains("aarch64") || pmclArch.contains("arm") -> "linux-arm64"
    else -> "linux-x86_64"
}
gradle.extra["pmclFfmpegClassifiers"] = listOf(
    "macosx-arm64",
    "macosx-x86_64",
    "windows-x86_64",
    "linux-x86_64",
    "linux-arm64"
)

// M4 修复：通过 -Ppmcl.useAliyunMirror=false 或 ~/.gradle/gradle.properties 切换镜像顺序
// 默认 true（中国网络环境友好），国际用户设置为 false 切换为官方源优先
pluginManagement {
    val useAliyun = gradle.startParameter.projectProperties["pmcl.useAliyunMirror"]?.toBoolean() ?: true
    repositories {
        if (useAliyun) {
            // 中国网络环境：Aliyun 镜像优先，加速插件下载
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/public")
            google()
            mavenCentral()
            gradlePluginPortal()
        } else {
            // 国际用户：官方源优先
            google()
            mavenCentral()
            gradlePluginPortal()
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/public")
        }
    }
}

dependencyResolutionManagement {
    val useAliyun = gradle.startParameter.projectProperties["pmcl.useAliyunMirror"]?.toBoolean() ?: true
    repositories {
        if (useAliyun) {
            maven("https://maven.aliyun.com/repository/public")
            maven("https://maven.aliyun.com/repository/central")
            google()
            mavenCentral()
            maven("https://jitpack.io")
        } else {
            google()
            mavenCentral()
            maven("https://jitpack.io")
            maven("https://maven.aliyun.com/repository/public")
            maven("https://maven.aliyun.com/repository/central")
        }
    }
}

include(":core")
include(":ui")
include(":cli")
include(":plugin-api")
include(":test-plugin")
include(":test-plugin-package")
include(":custom-downloader-plugin")
include(":mario-plugin")
include(":hmcl-plugin")
include(":theme-plugin")
include(":video")
include(":music")

val lsnCheckout = listOf(file("third_party/ECXP-LSN"), file("../ECXP-LSN")).firstOrNull { it.isDirectory }
if (lsnCheckout != null) {
    includeBuild(lsnCheckout)
}
