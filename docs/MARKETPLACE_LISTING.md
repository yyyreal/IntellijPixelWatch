# JetBrains Marketplace Listing — Vision Debug (v1.0.0)

Ready-to-paste bilingual **Description** and **Getting Started** copy for publishing **Vision Debug** (`com.yyyreal.vision-debug`) on JetBrains Marketplace.

---

## English

### Short Summary (Tagline)
Ultra-fast, open-source debugger image & tensor visualizer for NumPy, PyTorch, and OpenCV `cv::Mat` in PyCharm & CLion.

### Description
**Vision Debug** is a lightweight, 100% open-source (MIT) plugin for **PyCharm** and **CLion** that turns debugging computer vision models and image pipelines into an instant visual workflow.

Built specifically for algorithm engineers and data scientists, Vision Debug focuses exclusively on the three core data structures you use every day—**`numpy.ndarray`**, **`torch.Tensor` (CPU/CUDA)**, and **C++ OpenCV `cv::Mat`**—and eliminates debugger lag via **direct binary memory extraction** (with automatic `zlib` fallback for remote SSH/Docker/WSL interpreters).

**Highlights:**
- **Blazing-Fast Extraction**: Direct binary transfer for local debugging + automatic compressed fallback for remote interpreters. All UI controls re-render instantaneously from in-memory cache with zero debugger round-trips.
- **Channel & Layout Control**: `BGR ↔ RGB`, `BGRA ↔ RGBA`, single-channel inspection, automatic & manual `HWC ↔ CHW` transpose, and 4D batch (`NCHW/NHWC`) browsing.
- **Bit-Depth & Mapping**: Raw 8-bit, Auto Min-Max stretch, Float `[0, 1]`, manual Bit-Shift (10/12/14/16-bit), Custom Window `[Min, Max]`, and 8 colormaps (`Gray`, `Jet`, `Viridis`, `Turbo`, `Inferno`, `Plasma`, `Hot`, `Bone`).
- **Interactive Tool Window**: Multi-tab pinning, Auto-Refresh on step/breakpoint, synchronized side-by-side & `|A - B|` diff heatmap (Max / Mean / RMSE), zoomable pixel grid with value overlay, decimal & hex pixel readout, stats (`min/max/mean/std`), histogram, pop-out window, and PNG/BMP export.

### Getting Started
1. Install **Vision Debug** in **PyCharm** or **CLion** (2024.3+).
2. Pause your Python or C++ debug session at any breakpoint.
3. Right-click a `numpy.ndarray`, `torch.Tensor`, or `cv::Mat` variable in the **Debug Variables** tree and select **View in Vision Debug** (or press `Alt+I`).
4. Use the toolbar inside the **Vision Debug** tool window to switch `BGR ↔ RGB`, `HWC ↔ CHW`, bit-shift/normalization, colormaps, or batch slices in real time.
5. Click **Pin** on two tabs and click **Compare...** to inspect side-by-side differences, or enable **Auto-Refresh** to watch tensors update live as you step through code.

---

## 中文

### 一句话简介
面向 PyCharm 与 CLion 的开源高速调试可视化插件，专注 NumPy、PyTorch 与 OpenCV `cv::Mat`。

### 插件描述（Description）
**Vision Debug** 是一款轻量、完全开源（MIT 协议）的 **PyCharm** / **CLion** 调试可视化插件，专为计算机视觉算法工程师与数据科学家打造。

插件聚焦工程实践中最核心的三大数据结构——**Python `numpy.ndarray`**、**`torch.Tensor`（支持 CPU/CUDA）** 以及 **C++ OpenCV `cv::Mat`（支持值/引用/指针/智能指针）**。针对传统插件提取内存缓慢的痛点，Vision Debug 本地调试采用**二进制直传**，远程调试（SSH / Docker / WSL）自动降级为 **zlib 压缩传输**；数据缓存在插件内存中，切换通道、位深、归一化或伪彩色时**无需再次读取调试器**，毫秒级实时重绘。

**核心亮点：**
- **极速提取与零重复取数**：本地二进制直传 + 远程自动压缩回退，交互操作纯内存异步重绘，流畅不卡顿。
- **通道与维度转换**：`BGR ↔ RGB`、`BGRA ↔ RGBA`、单通道拆分查看、`HWC ↔ CHW` 自动识别与转置、4D Batch（`NCHW / NHWC`）滑块浏览。
- **Bit 位数与可视化增强**：原值 8-bit、自动 Min-Max 拉伸、浮点 `[0, 1]`、手动 Bit-Shift 移位（支持 10/12/14/16-bit）、自定义 `[Min, Max]` 窗宽窗位裁剪，内置 8 种伪彩色 Colormap（`Gray`、`Jet`、`Viridis`、`Turbo`、`Inferno`、`Plasma`、`Hot`、`Bone`）。
- **交互式分析面板**：专属 Tool Window 支持多 Tab 固定（Pin）、单步调试自动刷新（Auto-Refresh）、同步并排对比与 `|A - B|` 差异热力图（含 Max / Mean / RMSE）、放大显示像素网格与数值叠加、十进制/十六进制坐标读数、统计值（`min/max/mean/std`）、直方图、独立弹窗及 PNG/BMP 导出。

### 快速开始（Getting Started）
1. 在 **PyCharm** 或 **CLion**（2024.3+）中安装 **Vision Debug**。
2. 启动 Python 或 C++ Debug 会话并停在断点处。
3. 在 **Debug 变量面板**右键任意 `numpy.ndarray`、`torch.Tensor` 或 `cv::Mat` 变量，选择 **View in Vision Debug**（快捷键 `Alt+I`）。
4. 在右侧 **Vision Debug** 面板工具栏中实时切换 `BGR ↔ RGB`、`HWC ↔ CHW`、Bit 移位/归一化、伪彩色或 Batch 切片。
5. 点击 **Pin** 固定两个 Tab 后点 **Compare...** 可开启并排与误差热力图对比；勾选 **Auto-Refresh** 可在单步调试时自动刷新画面。
