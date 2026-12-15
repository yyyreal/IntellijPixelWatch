import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.5.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localPlatformPath = providers.gradleProperty("localPlatformPath")
        if (localPlatformPath.isPresent) {
            local(localPlatformPath.get())
            bundledModule("intellij.platform.debugger")
            bundledModule("intellij.platform.debugger.impl")
            bundledModule("intellij.platform.debugger.impl.ui")
            bundledModule("intellij.platform.debugger.impl.shared")
        } else {
            pycharmCommunity(providers.gradleProperty("platformVersion")) {
                useInstaller = false
            }
        }
    }

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
    }
}

intellijPlatform {
    buildSearchableOptions = false

    pluginConfiguration {
        id = providers.gradleProperty("pluginId")
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        description = """
            <p><b>Vision Debug</b> is a high-speed, open-source (MIT) image and tensor visualization plugin for <b>PyCharm</b> and <b>CLion</b> debuggers, built for algorithm engineers and data scientists.</p>
            <p><b>Vision Debug</b> 是一款面向算法工程师与数据科学家的开源（MIT）高速图像/张量调试可视化插件，专为 <b>PyCharm</b> 与 <b>CLion</b> 打造。</p>
            <h3>Key Features / 核心特性</h3>
            <ul>
              <li><b>Focused Native Support / 精准数据类型支持</b>: Python <code>numpy.ndarray</code>, <code>torch.Tensor</code> (CPU/CUDA), and C++ OpenCV <code>cv::Mat</code> (values, references, pointers, smart pointers).</li>
              <li><b>Ultra-Fast Extraction / 极速内存提取</b>: Zero-text local binary direct transfer (milliseconds for 4K images) with automatic zlib+base64 fallback for SSH/Docker/WSL remote debuggers.</li>
              <li><b>Channel &amp; Dimension Control / 通道与维度转换</b>: BGR &harr; RGB, BGRA &harr; RGBA, single-channel inspection, HWC &harr; CHW transpose, and 4D batch browsing.</li>
              <li><b>Bit-Depth &amp; Normalization / 位深转换与可视化增强</b>: Raw 8-bit, Auto Min-Max, Float [0, 1], manual Bit-Shift (10/12/14/16-bit), custom Window/Level [min, max], and 8 colormaps.</li>
              <li><b>Interactive Analysis / 交互式分析面板</b>: Dedicated Tool Window with multi-tab pinning, auto-refresh on step, side-by-side &amp; diff comparison, pixel grid value overlay, decimal/hex readout, stats, histogram, and export.</li>
            </ul>
        """.trimIndent()

        changeNotes = """
            <h3>1.0.0</h3>
            <ul>
              <li>Initial open-source release (MIT License).</li>
              <li>Fast binary extraction for Python <code>numpy.ndarray</code>, <code>torch.Tensor</code> (CPU/CUDA), and C++ <code>cv::Mat</code>, with automatic remote debugger fallback.</li>
              <li>Color channel reordering (BGR/RGB/BGRA/RGBA), single-channel view, HWC &harr; CHW transposition, and 4D batch navigation.</li>
              <li>Bit-depth conversion (raw 8-bit, bit-shift for 10/12/14/16-bit, auto min-max, float [0,1], custom window/level) and 8 pseudo-color colormaps.</li>
              <li>Interactive Tool Window with multi-tab pinning, auto-refresh on debug pause, side-by-side &amp; diff comparison, pixel grid overlay, stats, histogram, and PNG/BMP export.</li>
            </ul>
        """.trimIndent()

        vendor {
            name = "Yangyang Real"
            email = "c070533@gmail.com"
            url = "https://github.com/yyyreal"
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }
}

tasks {
    test {
        useJUnitPlatform()
    }
}
