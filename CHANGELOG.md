# Changelog

## 1.2.0`n- Add Minecraft 26.4 support (Fabric Loader 0.20.1, Fabric API 0.169.3).`n- Complete GPU discovery and FFmpeg launch in the background before capture starts, so preparation does not consume recording time.
- Cancel pending preparation on world change, shutdown, or window resize, and snapshot recording settings to preserve the requested duration and configuration. GPU selection now loads asynchronously and preserves the saved device choice.
- Export recordings as GIF, animated WebP, AVIF, or multiple selected formats.
- Choose Compact, Balanced, High Quality, or Lossless encoding for WebP and AVIF.
- Optionally target a best-effort file size per output; exports may reduce quality, dimensions, or frame rate, and the target is not guaranteed.
- Resolve the selected NVIDIA GPU against FFmpeg’s NVENC device list; use CPU encoding when the mapping is unavailable or ambiguous.
- Use AV1 NVENC for supported non-lossless AVIF exports, with CPU fallback when hardware encoding fails or is unsupported. Lossless AVIF uses the CPU.
- Keep working files in the system temporary directory and retain the recovery video if conversion fails.
- Stack processing and export status beneath the recording indicator.

## 1.1.0
- Smoother recording: frames are piped to ffmpeg and converted to a GIF afterwards, so the game stalls far less.
- Better quality: per-clip colour palette and real-time playback speed. Default width is now 1280 px.
- Choose the encoding device (NVIDIA GPU or CPU) in settings. Requires ffmpeg on PATH, or set its path in the config file.
- Optional recording indicator with a position setting.

## 1.0.0
- Record a short GIF screenshot with a dedicated keybind.
- Configure recording length, FPS and width in Mod Menu.
