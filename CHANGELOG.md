# Changelog

All notable changes to **Vision Debug** will be documented in this file.

This project adheres to [Semantic Versioning](https://semver.org/) (`MAJOR.MINOR.PATCH`).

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
