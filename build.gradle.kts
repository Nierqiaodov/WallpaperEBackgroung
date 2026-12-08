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
            Bring Steam Wallpaper Engine wallpapers into your JetBrains IDE, filling the whole window background.<br>
            Video wallpapers are decoded natively by the bundled FFmpeg and composited on the GPU; scene wallpapers
            unpack <b>scene.pkg</b> to extract embedded video and background textures; picture wallpapers use the
            real images from the project folder. Includes a wallpaper library, live preview, opacity, dim, fill,
            frame-rate controls and experimental image filters.
        """.trimIndent()
        changeNotes = """
            1.0.0 First release: wallpaper library, FFmpeg video decoding, scene.pkg extraction,
            GPU-composited background, and experimental image filters.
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
