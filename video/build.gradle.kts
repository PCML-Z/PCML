plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm) apply false
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

dependencies {
    // 依赖 core 模块的好友系统（FriendManager、FriendProtocol、信令）
    api(project(":core"))

    // 测试
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")

    // ice4j：ICE/STUN/TURN NAT 穿透
    implementation(libs.ice4j)

    // JavaCV：摄像头采集 + FFmpeg 编解码（自带原生库）
    implementation(libs.javacv)
    // 只带当前系统的 FFmpeg。Bytedeco 无 windows-arm64 制品。
    // 其余系统的库由 :ui:fatJar 打进跨平台 jar，不进安装包。
    val ffmpegClassifier = gradle.extra["pmclFfmpegClassifier"] as String
    implementation("org.bytedeco:ffmpeg:${libs.versions.ffmpeg.get()}:$ffmpegClassifier")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
