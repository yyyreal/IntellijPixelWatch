# PixelWatch — Free Debug Image & Tensor Viewer

**100% free, open-source (MIT) high-speed image & tensor debugger visualization for PyCharm and CLion.**
**面向 PyCharm 与 CLion 的完全免费、开源（MIT）高速图像与张量调试可视化插件。**

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Version](https://img.shields.io/badge/Version-1.2.3-green.svg)](CHANGELOG.md)
[![IntelliJ Platform](https://img.shields.io/badge/IntelliJ%20Platform-2024.3%2B-orange.svg)](https://plugins.jetbrains.com/)

---

## Screenshots / 功能截图

### 1. Instant NumPy / RGB Inspection in PyCharm · PyCharm 实时图像查看
![PyCharm NumPy RGB Inspector](docs/screenshots/01_pycharm_rgb_inspector.png)

### 2. PyTorch CUDA 4D Batch & Pseudo-Color Colormaps · PyTorch CUDA 4D 批次与伪彩色映射
![PyTorch CUDA 4D Batch and Turbo Colormap](docs/screenshots/02_pytorch_cuda_colormap_batch.png)

### 3. Synchronized Side-by-Side & `|A - B|` Diff Heatmap · 同步并排对比与差异热力图
![Side-by-Side and Diff Heatmap Comparison](docs/screenshots/03_compare_diff_heatmap.png)

### 4. CLion C++ OpenCV `cv::Mat` 16-bit Bit-Shift & Pixel Grid · CLion `cv::Mat` 16 位右移与像素网格数值叠加
![CLion C++ cv::Mat 16-bit Bit-Shift and Pixel Grid](docs/screenshots/04_clion_cvmat_16bit_pixelgrid.png)

### 5. Bilingual Simplified Chinese UI & Custom `[Min, Max]` Windowing · 简体中文界面与自定义窗宽窗位
![Bilingual Simplified Chinese UI and Custom Windowing](docs/screenshots/05_bilingual_zh_cn_windowing.png)

---

## English

### Description
**PixelWatch — Free Debug Image & Tensor Viewer** provides fast, zero-paywall visual inspection of arrays, tensors, and OpenCV matrices directly inside **PyCharm** and **CLion** debug sessions—purpose-built for computer vision engineers, algorithm researchers, and data scientists.

Unlike slow text-based debugger visualizers, PixelWatch uses **direct binary memory transfer** for local Python debugging and **native CLion `DebuggerDriver.dumpMemory`** for C++ (with **automatic compressed fallback** for remote SSH / Docker / WSL interpreters), and caches raw data in memory so switching channels, bit-depth, layouts, or colormaps re-renders instantaneously with zero debugger round-trips.

### Supported Data Types
- **Python (PyCharm)**: `numpy.ndarray` (`bool`, `uint8/int8`, `uint16/int16`, `int32/int64`, `float16/32/64`), `torch.Tensor` (CPU & CUDA, automatic `.detach().cpu()`).
- **C++ (CLion)**: OpenCV `cv::Mat` (`CV_8U/8S`, `CV_16U/16S`, `CV_32S`, `CV_16F/32F/64F`, 1–4 channels, values, `const cv::Mat &`, raw pointers, `cv::Mat_<T>`, `std::shared_ptr<cv::Mat>`, `std::unique_ptr<cv::Mat>`).

### Core Features
- **Channel & Layout Transforms**: `BGR ↔ RGB` / `BGRA ↔ RGBA`, single-channel view, `HWC ↔ CHW` transpose, 4D batch (`NCHW/NHWC`) slider.
- **Bit-Depth & Value Mapping**: Raw 8-bit, Auto Min-Max, Float `[0, 1]`, manual **Bit-Shift** (`>> 4` for 12-bit, `>> 8` for 16-bit, or custom), custom `[Min, Max]` windowing, and 8 colormaps (`Gray`, `Jet`, `Viridis`, `Turbo`, `Inferno`, `Plasma`, `Hot`, `Bone`).
- **Interactive Tool Window**: Adaptive-width variable cards (every inspected variable opens side-by-side automatically), full English / 简体中文 UI, Auto-Refresh on step/breakpoint, side-by-side & `|A - B|` Diff Heatmap (with Max/Mean/RMSE), zoom/pan with pixel grid & value overlay, color swatch inspector, decimal/hex readout, stats (`min/max/mean/std`), log/linear histogram, pop-out window, PNG/BMP export, and clipboard copy.

### Getting Started
1. **Install**: Open `Settings / Preferences → Plugins → Marketplace`, search **PixelWatch**, and click **Install** (or install from disk using `PixelWatch-1.2.3.zip`).
2. **Debug**: Start a debug session in PyCharm or CLion and pause at a breakpoint.
3. **Visualize**:
   - Right-click any `numpy.ndarray`, `torch.Tensor`, or `cv::Mat` in the **Variables** tree and click **View in PixelWatch** (shortcut: `Alt+I`).
   - Or right-click a variable/expression in the **Editor** → **View in PixelWatch**.
   - Or enter any expression (e.g., `batch[0]`, `feat.mean(dim=1)`, `*mat_ptr`) directly in the **PixelWatch** tool window bar.
4. **Analyze**: Adjust `Layout`, `Order`, `Ch`, `Norm`, and `Colormap` live; open two variable cards and click **Compare...** to inspect differences.

---

## 中文说明

### 插件简介
**PixelWatch — Free Debug Image & Tensor Viewer** 是一款面向算法工程师与数据科学家的完全免费、开源（MIT 协议）高速调试可视化插件，专为 **PyCharm** 与 **CLion** 打造，聚焦 `numpy.ndarray`、`torch.Tensor` 与 C++ OpenCV `cv::Mat` 的极速内存可视化，内置**简体中文与英文双语界面**。

针对传统调试看图插件内存提取慢、卡顿且高级功能收费的问题，PixelWatch 在 Python 本地调试采用**二进制零文本直传**、在 CLion 采用**原生 `dumpMemory` 零拷贝读取**（远程 SSH / Docker / WSL 自动无缝切换为 **zlib 压缩回退通道**）；原始数据缓存在插件内存中，切换通道顺序、Bit 位数、归一化、伪彩色或 Batch 索引时**零次重访调试器**，实时重绘。

### 支持的数据类型
- **Python (PyCharm)**：`numpy.ndarray`（`bool`、`uint8/int8`、`uint16/int16`、`int32/int64`、`float16/32/64`）、`torch.Tensor`（自动处理 CPU / CUDA 与梯度张量）。
- **C++ (CLion)**：OpenCV `cv::Mat`（`CV_8U/8S`、`CV_16U/16S`、`CV_32S`、`CV_16F/32F/64F`，1–4 通道，支持值、`const cv::Mat &` 常量引用、指针、`cv::Mat_<T>` 及 `std::shared_ptr` / `std::unique_ptr`）。

### 核心功能
- **通道与维度转换**：`BGR ↔ RGB`、`BGRA ↔ RGBA`、单通道拆分查看、`HWC ↔ CHW` 自动识别与转置、4D Batch（`NCHW / NHWC`）翻页浏览。
- **Bit 位数与可视化映射**：原值 8-bit、自动 Min-Max 拉伸、浮点 `[0, 1]`、**手动 Bit-Shift 移位**（内置 12-bit `>>4` / 16-bit `>>8` 及自定义移位）、自定义 `[Min, Max]` 窗宽窗位裁剪，以及 8 种伪彩色 Colormap（`Gray`、`Jet`、`Viridis`、`Turbo`、`Inferno`、`Plasma`、`Hot`、`Bone`）。
- **交互式工具窗口**：专属 `PixelWatch` 面板支持自适应宽度变量卡片排布、中英文自动跟随 IDE 语言（可在设置中手动切换）、单步调试自动刷新、多图同步并排对比与 `|A - B|` 差异热力图（含 Max / Mean / RMSE）、像素级网格与数值叠加、颜色色块与十进制/十六进制像素读取、统计信息（`最小/最大/均值/标准差`）、对数/线性直方图、独立弹窗、PNG/BMP 导出与复制到剪贴板。

### 快速上手
1. **安装插件**：在 PyCharm 或 CLion 中打开 `Settings → Plugins → Marketplace`，搜索 **PixelWatch** 安装；或通过 `Install Plugin from Disk...` 安装 `PixelWatch-1.2.3.zip`。
2. **断点调试**：启动 Python 或 C++ Debug 会话并停在断点处。
3. **打开视图**：
   - 在 Debug 变量面板右键目标变量，选择 **在 PixelWatch 中查看**（快捷键 `Alt+I`）。
   - 或在代码编辑器中选中变量/表达式右键 → **在 PixelWatch 中查看**。
   - 或直接在右侧 **PixelWatch** 面板顶部输入任意表达式（如 `batch[0]`、`*mat_ptr`）回车查看。
4. **交互分析**：顶部工具栏实时切换通道、位深、归一化与伪彩色；打开两个变量卡片后点击 **对比...** 即可开启并排与误差热力图对比。

---

## Building from Source

Requires JDK 21+ (or bundled JetBrains Runtime).

```bash
./gradlew test buildPlugin
```

The Marketplace-ready plugin archive will be generated at:
`build/distributions/PixelWatch-1.2.3.zip`

## License

MIT License © 2026 Yangyang Real (`yyyreal`) — see [LICENSE](LICENSE).
