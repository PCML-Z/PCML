plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm) apply false
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

dependencies {
    // 依赖 core 模块（传递 Gson）
    api(project(":core"))

    // HTTP 客户端（core 的 okhttp 是 implementation 不传递，music 模块独立依赖）
    implementation(libs.okhttp)

    // JavaCV：FFmpeg 编解码（自带原生库）
    api(libs.javacv)
    // 与 video 模块相同：安装包只要当前系统，跨平台 jar 由 :ui:fatJar 补齐。
    val ffmpegClassifier = gradle.extra["pmclFfmpegClassifier"] as String
    implementation("org.bytedeco:ffmpeg:${libs.versions.ffmpeg.get()}:$ffmpegClassifier")

    // 测试
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
