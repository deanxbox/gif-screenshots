# GIF Screenshots

A client-side Fabric mod that records a short animated GIF, WebP or AVIF of your gameplay with a single keypress. Recording length, FPS and size are configured through [Mod Menu](https://modrinth.com/mod/modmenu).

## Features

- Dedicated keybind, **Record GIF Screenshot** (F9 by default, rebindable in Controls).
- Mod Menu settings screen:
  - Recording time: 1-30 seconds
  - FPS: 1-30
  - Width: 160-1920 px (height follows the window aspect ratio)
  - Encoder: a single-choice dropdown for detected NVIDIA GPUs or CPU
  - Formats: a checkbox dropdown for GIF (default), WebP and AVIF; select any combination from the same recording
  - Encoding mode for WebP/AVIF: Compact, Balanced (default), High Quality, or Lossless
  - Smart File Size Target: off by default; optional 1-100 MB target **per file** (1 MB = 1,000,000 bytes)
- GPU discovery and FFmpeg process launch run in the background before recording starts. A “Preparing recording...” message may appear first; the full recording duration starts with REC. Resizing the window while preparing cancels that request; press the recording key again.
- Encoding runs on a background thread; if it falls behind, frames are dropped instead of stalling the game.
- Recordings are saved to `screenshots/gif_<date>_<time>.gif` or `screenshots/webp_<date>_<time>.webp` (AVIF uses `avif_<date>_<time>.avif`; combinations use `recording_<date>_<time>` with each selected extension). Settings live in `config/gif-screenshots.json`.
- With the smart target off, WebP and AVIF use the selected encoding mode. Lossless mode preserves decoded RGB frames without further losses. GIF and WebP conversion runs on the CPU after the temporary video is recorded. Non-lossless AVIF uses the selected NVIDIA GPU when supported; CPU selection and Lossless AVIF use the CPU. WebP and AVIF avoid GIF's palette limit, but the temporary video is still near-lossless, not pixel-exact to the game.
- The red **REC** badge stays visible while earlier recordings export. Up to four numbered amber **Processing / Exporting GIF, WebP or AVIF** rows stack beneath it, with **Exporting (X) more...** for additional jobs. Export rows show frame-based progress, with a pass number for Smart File Size Target retries. The percentage describes the current pass, not remaining time or the whole size search; encoder finalization can pause near the end. Completed jobs disappear automatically. The stack uses the configured indicator corner (top right by default) and stays out of recorded frames.
- Vanilla F2 screenshots and render-thread screenshots taken through Minecraft's main-framebuffer screenshot API exclude the REC/export labels too. When labels are present, capture waits for the next clean GUI pass, normally one frame, without hiding the live indicators. OS screenshots and mods using their own framebuffer readback are not covered.
- Working videos and compression candidates use Windows' temporary directory (or the platform JVM temp directory), not `screenshots`. Successful exports remove their working files. If conversion fails, the recovery MKV is kept there and its full path is shown; check the log for FFmpeg diagnostics.

Defaults: 5 seconds, 15 FPS, 1280 px wide. Long, large or high-FPS recordings produce big files, and GIFs are limited to 256 colours per frame. Lossless WebP avoids that restriction, but smaller files are not guaranteed and some apps do not support animated WebP.

AVIF supports animated sequences, but viewer and sharing-service support varies; some apps display only the cover frame. The same applies to animated WebP in unsupported viewers. Non-lossless AVIF can use AV1 NVENC on the selected NVIDIA GPU. Unsupported hardware, encoder failures or frame dimensions below NVENC's minimum are logged and retried on the CPU. Lossless AVIF stays on the CPU and can be substantially slower than WebP; smaller files are not guaranteed, especially in lossless mode.

The capture-encoder selector keeps its PCI-ordered GPU list, but resolves the chosen name against the configured FFmpeg's own NVENC indices instead of assuming both index orders match. Each recording logs the resolved named GPU and NVENC index. Missing or ambiguous mappings (including two identical model names) use CPU rather than silently choosing another GPU. This setting controls intermediate capture and non-lossless AVIF export. GIF, WebP and Lossless AVIF conversion stay on the CPU.

## Encoding modes

WebP and AVIF share an encoding-mode selector; GIF keeps its existing palette settings.

| Mode | WebP | AVIF |
|------|------|------|
| Compact | Quality 70 | CRF 34 |
| Balanced (default) | Quality 80 | CRF 28 |
| High Quality | Quality 90 | CRF 20 |
| Lossless | Lossless RGB | Lossless RGB (CRF 0) |

Missing or null mode settings default to Balanced, including older configs. Choose **Lossless** and leave **Smart File Size Target off** to retain the decoded intermediate's pixels, resolution and FPS. The other modes use lossy compression; higher WebP quality and lower AVIF CRF/CQ favor quality over size. AVIF uses CRF on CPU or CQ on NVENC (34/28/20 for Compact/Balanced/High Quality), with NVENC preset p5 and HQ tuning. Equal CRF and CQ numbers are starting presets, not a guarantee of equal perceptual quality or file size.

## Smart File Size Target

This is a best-effort export setting, not a guaranteed size cap. It tries the selected mode at full resolution and FPS first (including stronger compression for Lossless WebP). It never raises quality above the selected mode. If needed, it searches a bounded fidelity ladder starting from that mode: lower GIF palette sizes or lossy WebP/AVIF quality, then smaller dimensions and fewer frames per second. It refines the first fitting bracket and keeps the highest-fidelity **tested** fit. If nothing tested fits, it saves the smallest tested output and reports that the target was exceeded.

The search uses a heuristic, not a perceptual-quality measurement or proof of the globally best result. It may change colours, sharpness, resolution and smoothness. These changes affect exported files only, not capture settings. Frame-rate conversion resamples the clip rather than speeding it up, with normal frame-duration rounding. Re-encoding can take substantially longer; no in-game FPS improvement is implied. Selecting multiple formats applies the budget independently to each file and can choose different settings for them.

Lossless WebP can be larger than GIF: it preserves full-colour detail that GIF's palette discards. Smaller lossless files are not guaranteed, especially for noisy or detailed gameplay. The lossy encoding modes, or enabling the smart target even in Lossless mode, allow a different quality/size trade-off.

## Requirements

- Fabric Loader and [Fabric API](https://modrinth.com/mod/fabric-api)
- [Mod Menu](https://modrinth.com/mod/modmenu) (optional, for the settings screen)
- Java 25
- FFmpeg on PATH (or set its executable path in the config); WebP output requires the `libwebp_anim` encoder; AVIF requires `libaom-av1` and the `avif` muxer, plus `av1_nvenc` and a compatible NVIDIA GPU/driver for hardware export

## Supported versions

Each Minecraft version lives on its own branch; `main` is the latest.

| Branch | Minecraft |
|--------|-----------|
| `main` | 26.3 |
| `26.2` | 26.2 |
| `26.1` | 26.1 - 26.1.2 |

## Building

```
./gradlew build
```

The jar is written to `build/libs/`. Check out the branch for the Minecraft version you want first.

## Releasing

Releases are published to Modrinth with [Minotaur](https://github.com/modrinth/minotaur) by a GitHub Actions workflow that runs on tags named `v<mod_version>+<minecraft_version>` (for example `v1.0.0+26.3`). The tag must match `gradle.properties` on the tagged branch, and the `MODRINTH_KEY` repository secret must be set.

## License

[MIT](LICENSE)
