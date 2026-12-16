# Changelog

All notable changes to **PixelWatch — Free Debug Image & Tensor Viewer** will be documented in this file.

This project adheres to [Semantic Versioning](https://semver.org/) (`MAJOR.MINOR.PATCH`).

## [1.2.3] - 2026-12-16

### Improved
- **IDE-Specific Empty State & Prompts**: Automatically detects the running IDE (`PyCharm` vs `CLion`) and tailors the welcome screen, empty canvas text, expression bar placeholder, inspect dialog prompt, and notifications so PyCharm mentions only PyCharm (`numpy.ndarray` / `torch.Tensor`) and CLion mentions only CLion (`cv::Mat`).
- **Strict PyCharm & CLion Compatibility**: Added explicit `<incompatible-with>` exclusions in `plugin.xml` for all other JetBrains IDEs (IntelliJ IDEA, WebStorm, GoLand, Rider, PhpStorm, RubyMine, DataGrip, DataSpell, RustRover, Android Studio, Aqua, AppCode, MPS, Writerside) so PixelWatch can only be installed in PyCharm and CLion.

## [1.2.2] - 2026-12-16

### Fixed & Improved
- **Responsive Wrapping Toolbar**: Replaced standard `FlowLayout` with `ResponsiveWrapLayout` and grouped `(Label + Control)` pairs atomically so narrow tool windows wrap toolbar controls across multiple rows without ever clipping action buttons.
- **Live Auto-Fit on Window Resize**: Upgraded **Fit (自适应)** to a toggle mode (on by default) that continuously re-fits the image in real time whenever the tool window width or height changes; manual zoom, drag pan, or `1:1` automatically turns Auto-Fit off, while clicking Fit or double-clicking the canvas turns it back on.

## [1.2.1] - 2026-12-16

### Fixed
- **Plugin Description Display**: Removed HTML named entities (`&amp;` / `&harr;`) from `<description>` and `<change-notes>` CDATA so IDE Plugin Manager renders `&` and `↔` cleanly without garbled characters.

## [1.2.0] - 2026-12-16

### Changed
- **Plugin Rebrand**: Renamed plugin to **PixelWatch — Free Debug Image & Tensor Viewer** (`com.yyyreal.pixelwatch`), unifying Tool Window, context menus, notifications, settings, documentation, and distribution archive naming (`PixelWatch-1.2.0.zip`).

## [1.1.1] - 2026-12-15

### Improved
- **Stable Bottom Inspector Layout & Native IDE Fonts**: Fixed the pixel inspector and statistics cards to locked 50/50 widths (`GridLayout` + fixed card preferred size) so hovering pixels never causes dynamic width jitter, and unified all UI text rendering to native IntelliJ fonts (`JBUI.Fonts` + `UISettings.setupAntialiasing`).
- **Optional Performance Telemetry**: Extraction & render timing in the bottom bar is now hidden by default and can be toggled on/off in `Settings → Tools → Vision Debug` (applied immediately to open tabs).

## [1.1.0] - 2026-12-15

### Added
- **Chinese & English Localization (中英文双语支持)**: Full Simplified Chinese and English `ResourceBundle` localization across actions, toolbars, dropdowns, dialogs, bottom inspector, and settings. Automatically follows the IDE language (`DynamicBundle.getLocale()`) and supports manual override in `Settings → Tools → Vision Debug`.

### Changed
- **Adaptive-Width Variable Cards (移除 Pin，改为自适应卡片排布)**: Removed the Pin mechanism so every variable selected in the debugger opens sequentially as its own compact rounded card whose width adapts cleanly to the variable name length, with an icon-only close button and middle-click close.
- **Redesigned Bottom Info Bar (重构底部信息栏)**: Replaced plain stacked text lines with structured source/dtype/view pill badges, a dedicated live pixel inspector card (with rendered color swatch preview), a 2×2 statistics card (with clean integer formatting), and a matched histogram card.

## [1.0.1] - 2026-12-15

### Fixed
- **CLion `const cv::Mat &` Support**: Fixed extraction failures on `const cv::Mat &` (and `cv::Mat const &`, `cv::Mat_<T>`, smart pointers) by using native `DebuggerDriver` type resolution, LLDB-friendly unparenthesized member expressions, and a direct DWARF/PDB `LLValue` children fallback.
- **CLion Native Binary Memory Transfer**: Fixed `CidrDebugProcess.postCommand` proxy handling and switched to native `DebuggerDriver.dumpMemory(AddressRange)` with zero-copy `ByteList.getByteArray()` extraction, matching CLion's built-in Debug Image Viewer speed on 4K images.
- **Speckle Artifacts & Channel Shift**: Fixed fallback array parsing so leading addresses/type prefixes are stripped, GDB `<repeats N times>` syntax is expanded accurately, and truncated outputs never shift BGR/RGB pixel channels.

### Performance
- Added an exact single-pass 256-bucket fast path in `StatsCalculator` for `UINT8` / `INT8` images, specialized `BGR24` / `RGB24` loops in `ImageRenderer`, and cached stats in `TensorViewerPanel` for instant BGR/RGB and colormap toggling.

## [1.0.0] - 2026-12-15

### Added
- **Focused Multi-Language Support**:
  - Python (PyCharm): `numpy.ndarray` (`bool`, `uint8`, `int8`, `uint16`, `int16`, `int32`, `int64`, `float16`, `float32`, `float64`) and `torch.Tensor` (CPU & CUDA, detached automatically, `bfloat16` auto-cast).
  - C++ (CLion): OpenCV `cv::Mat` (`CV_8U`, `CV_8S`, `CV_16U`, `CV_16S`, `CV_32S`, `CV_32F`, `CV_64F`, `CV_16F`, 1–4 channels, plus references, raw pointers, `std::shared_ptr<cv::Mat>`, and `std::unique_ptr<cv::Mat>`).
- **High-Speed Dual-Path Memory Extraction**:
  - Python local fast path via direct binary dump (`arr.tobytes()` → temp binary file) with automatic `zlib + base64` fallback for remote SSH / Docker / WSL interpreters.
  - C++ fast path via CLion Cidr native binary memory read and GDB/LLDB binary dump (`dump binary memory` / `memory read --binary --outfile`), with universal `XDebuggerEvaluator` fallback.
  - Zero debugger round-trips when switching visualization controls (all re-rendering runs asynchronously from in-memory cache).
- **Color Channel & Dimension Transformations**:
  - Channel order switching (`RGB/RGBA`, `BGR/BGRA`, `Reverse`), single-channel inspection, `HWC ↔ CHW` auto-detection and manual transposition, and 4D batch (`NCHW/NHWC`) slider browsing.
- **Bit-Depth Conversion & Visual Enhancement**:
  - Raw 8-bit, Auto Min-Max stretch, Float `[0.0, 1.0] → [0, 255]`, manual Bit-Shift (10/12/14/16-bit presets & custom shift), Custom Window/Level `[min, max]`, and 8 colormaps (`Gray`, `Jet`, `Viridis`, `Turbo`, `Inferno`, `Plasma`, `Hot`, `Bone`).
- **Interactive Tool Window**:
  - Dedicated `Vision Debug` Tool Window with multi-tab pinning, custom expression bar, Auto-Refresh on step/breakpoint, side-by-side & `|A - B|` diff comparison (with Max/Mean/RMSE), floating pop-out window, cursor `(x, y)` decimal/hex readout, pixel grid & value overlay on zoom, min/max/mean/std stats, log/linear histogram, and PNG/BMP export + clipboard copy.
