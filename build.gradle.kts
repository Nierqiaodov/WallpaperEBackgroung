plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.1.0"
    id("org.jetbrains.intellij.platform") version "2.7.1"
}

group = "top.nierqiaodov.wallpaper"
version = "1.0.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    // FFmpeg (via JavaCV) is the primary video decoder: native H.264/HEVC/VP9 at hundreds of fps.
    // JCodec stays as a pure-Java fallback when the native libraries cannot be loaded.
    implementation(
        files(
            "libs/javacv-1.5.10.jar",
            "libs/ffmpeg-6.1.1-1.5.10.jar",
            "libs/ffmpeg-6.1.1-1.5.10-windows-x86_64.jar",
            "libs/javacpp-1.5.10.jar",
            "libs/javacpp-1.5.10-windows-x86_64.jar",
            "libs/jcodec-0.2.5.jar",
            "libs/jcodec-javase-0.2.5.jar",
        )
    )

    intellijPlatform {
        create("IC", "2025.1.4.1")
        testFramework(org.jetbrains.intellij.platform.gradle.TestFrameworkType.Platform)
    }
}

intellijPlatform {
    pluginConfiguration {
        name = "Steam Wallpaper Engine"
        version = "1.0.0"
        ideaVersion {
            sinceBuild = "251"
        }
        vendor {
            name = "Nierqiaodov"
            url = "https://github.com/Nierqiaodov/WallpaperEBackgroung"
        }
        description = """
            把 Steam 创意工坊里的 <b>Wallpaper Engine</b> 壁纸带进 JetBrains IDE，动态铺满整个窗口背景。<br>
            视频壁纸由内置 FFmpeg 原生解码并 GPU 合成；场景壁纸直接解包 <b>scene.pkg</b> 提取内嵌视频与背景纹理；
            图片壁纸读取项目目录里的真实大图。壁纸库、实时预览、透明度、暗色遮罩、填充方式、帧率都可以调。
        """.trimIndent()
        changeNotes = """
            1.0.0 首个版本：壁纸库、FFmpeg 视频解码、场景解包、GPU 合成背景、图像滤镜（实验性）。
        """.trimIndent()
    }
}

tasks {
    // Headless settings index building fails with "Locale must be default" on non-English systems
    // and is not needed for the plugin to work.
    named("buildSearchableOptions") {
        enabled = false
    }

    // Stop the dev IDE from detecting the rewritten plugin jar and restarting itself mid-run.
    named<org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask>("runIde") {
        jvmArgs(
            "-Didea.auto.reload.plugins=false",
            "-Dsun.java2d.d3d=true",
            "-Dsun.java2d.opengl=false",
        )
    }

    withType<JavaCompile> {
        sourceCompatibility = "21"
        targetCompatibility = "21"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}
