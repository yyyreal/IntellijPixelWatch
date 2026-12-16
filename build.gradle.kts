import java.net.URI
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

    // Workaround for intellij-platform-gradle-plugin on Windows:
    // By default, localPlatformArtifacts() registers Ivy artifact patterns for ALL 52 drive letters (A-Z, a-z).
    // During dependency resolution, Gradle calls File.isDirectory() on every drive letter; any disconnected mapped
    // network drive (e.g. Reconnecting Z:\) stalls GetFileAttributesEx0 for 20-30s per configuration (~10+ min total).
    // Restrict patterns strictly to the local drives actually used by this build.
    if (System.getProperty("os.name").lowercase().contains("win")) {
        val localArtifactsPath = providers.gradleProperty("org.jetbrains.intellij.platform.localPlatformArtifacts")
            .orNull
            ?.let { file(it) }
            ?: rootDir.resolve(".intellijPlatform/localPlatformArtifacts")
        val safeArtifactsUriPath = localArtifactsPath.toURI().path.trimEnd('/')

        val activeDrives = linkedSetOf<Char>().apply {
            listOfNotNull(
                rootDir.absolutePath,
                gradle.gradleUserHomeDir.absolutePath,
                providers.gradleProperty("localPlatformPath").orNull,
                System.getProperty("java.home"),
                System.getenv("SystemDrive")
            ).forEach { p ->
                val trimmed = p.trim()
                if (trimmed.length >= 2 && trimmed[1] == ':' && trimmed[0].isLetter()) {
                    add(trimmed[0].uppercaseChar())
                    add(trimmed[0].lowercaseChar())
                }
            }
        }

        // Remove the plugin's default local Ivy repository (which has 52 A-Z/a-z additionalPatterns)
        // and replace it with an identical local Ivy repository covering ONLY active local drives.
        val localIvyRepos = filterIsInstance<IvyArtifactRepository>()
            .filter { it.name.contains("Local", ignoreCase = true) }
        val repoName = localIvyRepos.firstOrNull()?.name ?: "Local IntelliJ Platform Artifacts Repository"
        removeAll(localIvyRepos.toSet())

        ivy {
            name = repoName
            url = URI("file:///")
            patternLayout {
                ivy("$safeArtifactsUriPath/[revision]/[organization]-[module]-[revision].[ext]")
                artifact("/[artifact]")
                activeDrives.forEach { drive ->
                    artifact("/$drive:/[artifact]")
                }
            }
            metadataSources {
                ivyDescriptor()
                artifact()
            }
            content {
                includeGroup("bundledModule")
                includeGroup("bundledPlugin")
                includeGroup("localIde")
                includeGroup("localPlugin")
                includeGroup("localJetBrainsRuntime")
            }
        }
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
            <p><b>PixelWatch — Free Debug Image & Tensor Viewer</b> is a 100% free, open-source (MIT) high-speed image and tensor debugger visualization plugin for <b>PyCharm</b> and <b>CLion</b>, built for computer vision engineers and algorithm researchers.</p>
            <p><b>PixelWatch — Free Debug Image & Tensor Viewer</b> 是一款完全免费、开源（MIT）的高速图像与张量调试可视化插件，专为 <b>PyCharm</b> 与 <b>CLion</b> 算法工程师打造，开箱即用支持中英文双语。</p>
            <h3>Key Features / 核心特性</h3>
            <ul>
              <li><b>Focused Native Support / 精准数据类型支持</b>: Python <code>numpy.ndarray</code>, <code>torch.Tensor</code> (CPU/CUDA), and C++ OpenCV <code>cv::Mat</code> (values, <code>const cv::Mat & </code> references, pointers, smart pointers).</li>
              <li><b>Ultra-Fast Extraction / 极速内存提取</b>: Zero-text local binary transfer and native CLion <code>dumpMemory</code> (milliseconds for 1080p/4K images) with automatic zlib+base64 fallback for SSH/Docker/WSL remote debuggers.</li>
              <li><b>Channel & Dimension Control / 通道与维度转换</b>: BGR ↔ RGB, BGRA ↔ RGBA, single-channel inspection, HWC ↔ CHW transpose, and 4D batch browsing.</li>
              <li><b>Bit-Depth & Normalization / 位深转换与可视化增强</b>: Raw 8-bit, Auto Min-Max, Float [0, 1], manual Bit-Shift (10/12/14/16-bit), custom Window/Level [min, max], and 8 colormaps.</li>
              <li><b>Interactive Analysis / 交互式分析面板</b>: Dedicated <b>PixelWatch</b> Tool Window with adaptive-width variable cards, bilingual UI (English / 简体中文), auto-refresh on step, side-by-side & diff comparison, pixel grid value overlay, color swatch inspector, stats, histogram, and export.</li>
            </ul>
            <h3>Getting Started / 快速开始</h3>
            <ol>
              <li><b>Start Debugging / 启动调试</b>: Launch a Python or C++ debug session in <b>PyCharm</b> or <b>CLion</b> (2024.3+) and pause at any breakpoint. / 在 <b>PyCharm</b> 或 <b>CLion</b>（2024.3+）中启动 Python 或 C++ Debug 会话并停在断点处。</li>
              <li><b>Open in PixelWatch / 一键打开可视化</b>: Right-click any <code>numpy.ndarray</code>, <code>torch.Tensor</code>, or <code>cv::Mat</code> in the <b>Debug Variables</b> tree (or highlight an expression in the editor) and select <b>View in PixelWatch</b> (shortcut: <code>Alt+I</code>). You can also enter custom expressions such as <code>batch[0]</code> or <code>*mat_ptr</code> directly in the <b>PixelWatch</b> tool window bar (<code>Ctrl+Alt+Shift+I</code>). / 在 <b>Debug 变量面板</b>右键任意 <code>numpy.ndarray</code>、<code>torch.Tensor</code> 或 <code>cv::Mat</code>（或在编辑器中选中表达式），选择 <b>View in PixelWatch / 在 PixelWatch 中查看</b>（快捷键 <code>Alt+I</code>），也可在右侧 <b>PixelWatch</b> 面板顶部直接输入自定义表达式（如 <code>batch[0]</code>、<code>*mat_ptr</code>）。</li>
              <li><b>Transform in Real Time / 实时交互调整</b>: Switch <code>BGR ↔ RGB</code>, <code>HWC ↔ CHW</code>, single-channel view, bit-shift/normalization, colormaps, or 4D batch slices directly from the toolbar—every change re-renders instantaneously from in-memory cache with zero debugger round-trips. / 在工具栏实时切换通道顺序、<code>HWC ↔ CHW</code> 布局、位深右移/归一化、8 种伪彩色或 4D Batch 切片，纯内存毫秒级重绘，无需重新读取调试器。</li>
              <li><b>Compare & Auto-Refresh / 差异对比与自动刷新</b>: Open two variable cards and click <b>Compare...</b> for synchronized pan/zoom and an <code>|A - B|</code> diff heatmap (Max / Mean / RMSE), or check <b>Auto-Refresh</b> to watch images and tensors update automatically as you step through code. / 打开两个变量卡片后点击 <b>Compare... / 对比...</b> 开启同步并排与 <code>|A - B|</code> 差异热力图（含 Max / Mean / RMSE）；勾选 <b>Auto-Refresh / 自动刷新</b> 即可在单步调试时自动刷新画面。</li>
            </ol>
        """.trimIndent()

        changeNotes = """
            <h3>1.2.3</h3>
            <ul>
              <li>Tailored the empty welcome screen, expression placeholder, and prompts to the current host IDE: PyCharm shows only PyCharm and Python types (<code>numpy.ndarray</code> / <code>torch.Tensor</code>), while CLion shows only CLion and C++ <code>cv::Mat</code>.</li>
              <li>Strictly restricted plugin installation to <b>PyCharm</b> and <b>CLion</b> via explicit <code>incompatible-with</code> product exclusions in <code>plugin.xml</code>.</li>
            </ul>
            <h3>1.2.2</h3>
            <ul>
              <li>Replaced single-row toolbar layout with a responsive multi-row wrapping layout (<code>ResponsiveWrapLayout</code>) so all buttons and controls stay visible and cleanly wrapped even in narrow tool windows.</li>
              <li>Upgraded <b>Fit / 自适应</b> to a live toggle mode (enabled by default): the displayed image now smoothly resizes in real time as the tool window width or height changes, and automatically yields to manual zoom/pan.</li>
            </ul>
            <h3>1.2.1</h3>
            <ul>
              <li>Fixed HTML entity garbling in the plugin description and changelog inside IDE Plugin Manager.</li>
            </ul>
            <h3>1.2.0</h3>
            <ul>
              <li>Rebranded plugin to <b>PixelWatch — Free Debug Image & Tensor Viewer</b> (ID: <code>com.yyyreal.pixelwatch</code>) with unified <b>PixelWatch</b> Tool Window, menus, settings, and bilingual Marketplace copy.</li>
            </ul>
            <h3>1.1.1</h3>
            <ul>
              <li>Locked the bottom pixel inspector and statistics cards to stable 50/50 widths so hovering pixels never causes layout shifting.</li>
              <li>Unified all bottom bar, histogram, comparison, and pixel overlay text rendering to use native IDE fonts (<code>JBUI.Fonts</code> + <code>UISettings.setupAntialiasing</code>).</li>
              <li>Hid extraction & render timing telemetry by default and added a setting toggle (<code>Show extraction & render timing in the bottom info bar</code>) with live apply.</li>
            </ul>
            <h3>1.1.0</h3>
            <ul>
              <li>Added full Simplified Chinese (简体中文) & English i18n support (auto-follows IDE language, with manual language override in Settings).</li>
              <li>Removed the Pin workflow: every inspected debugger variable now opens directly as an adaptive-width card chip sized cleanly to the variable name, with hover close icon and middle-click close.</li>
              <li>Redesigned the bottom info bar into structured metadata pill badges, a live pixel inspector card with color swatch preview, a 2×2 tabular statistics card, and a matching histogram card.</li>
            </ul>
            <h3>1.0.1</h3>
            <ul>
              <li>Fixed C++ <code>const cv::Mat & </code> inspection in CLion (GDB & LLDB / MSVC PDB) via native <code>DebuggerDriver</code> type detection, unparenthesized member evaluation, and direct DWARF/PDB child inspection fallback.</li>
              <li>Switched CLion memory extraction to native <code>DebuggerDriver.dumpMemory(AddressRange)</code> with zero-copy <code>ByteList</code> transfer (matching CLion's built-in image viewer speed for 4K images) and fixed <code>postCommand</code> proxy handling.</li>
              <li>Fixed periodic speckle artifacts and BGR/RGB byte-shift corruption in the universal evaluator fallback parser.</li>
              <li>Added fast single-pass 256-bucket statistics for 8-bit images, specialized BGR24/RGB24 render loops, and cached statistics across option switches.</li>
            </ul>
            <h3>1.0.0</h3>
            <ul>
              <li>Initial open-source release (MIT License).</li>
              <li>Fast binary extraction for Python <code>numpy.ndarray</code>, <code>torch.Tensor</code> (CPU/CUDA), and C++ <code>cv::Mat</code>, with automatic remote debugger fallback.</li>
              <li>Color channel reordering (BGR/RGB/BGRA/RGBA), single-channel view, HWC ↔ CHW transposition, and 4D batch navigation.</li>
              <li>Bit-depth conversion (raw 8-bit, bit-shift for 10/12/14/16-bit, auto min-max, float [0,1], custom window/level) and 8 pseudo-color colormaps.</li>
              <li>Interactive Tool Window with multi-tab pinning, auto-refresh on debug pause, side-by-side & diff comparison, pixel grid overlay, stats, histogram, and PNG/BMP export.</li>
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
