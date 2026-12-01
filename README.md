# GIF Screenshots

A client-side Fabric mod that records a short animated **GIF, WebP or AVIF** of your gameplay with one keypress. Pick any combination of formats from the same recording.

## Features

- **Record GIF Screenshot** keybind (F9 by default, rebindable in Controls).
- **GIF, WebP and AVIF** output, with Compact, Balanced, High Quality and Lossless modes for WebP/AVIF.
- **Smart File Size Target**: an optional best-effort size limit per file.
- **GPU encoding**: pick an NVIDIA GPU or the CPU. NVENC is used for recording and for non-lossless AVIF, with an automatic CPU fallback if the GPU rejects the job.
- **Export queue**: exports run in the background. Choose sequential (files finish in recording order) or all at once.
- **Clean captures**: the REC/export badges stay on screen but are left out of recordings and of F2 screenshots.
- **Safe by design**:
  - Existing files are never overwritten; a numbered suffix is added instead.
  - A hung FFmpeg is stopped by a watchdog.
  - Quitting the game ends capture, gives exports a few seconds, then stops leftover FFmpeg processes.
  - If an export fails or is cut off, the recovery video is kept and its path is shown.
  - A corrupt config is backed up to `.bak` and replaced with defaults.

## Settings (Mod Menu)

| Setting | Range / options |
|---|---|
| Recording time | 1-30 s (default 5) |
| FPS | 1-30 (default 15) |
| Width | 160-1920 px (default 1280); height follows the window |
| Encoder | detected NVIDIA GPUs or CPU |
| Formats | GIF (default), WebP, AVIF, or any combination |
| Encoding mode | Compact, Balanced (default), High Quality, Lossless (WebP/AVIF only) |
| Smart File Size Target | off by default; 1-100 MB per file |
| Export queue | Sequential or All at once |
| Indicator | on/off and corner |

Settings are stored in `config/gif-screenshots.json`. Recordings are saved to `screenshots/` as `gif_`, `webp_` or `avif_` plus date and time; several formats share a `recording_` name. The working video is kept in the system temp folder, not `screenshots`.

## Requirements

- Fabric Loader (0.19.5 or newer) and [Fabric API](https://modrinth.com/mod/fabric-api)
- [Mod Menu](https://modrinth.com/mod/modmenu) (optional, for the settings screen)
- Java 25
- **FFmpeg** on PATH, or set its path in the config. WebP needs `libwebp_anim`. AVIF needs `libaom-av1` and the `avif` muxer, plus `av1_nvenc` and a compatible NVIDIA GPU for hardware export.

## Encoding modes

| Mode | WebP | AVIF |
|---|---|---|
| Compact | Quality 70 | CRF 34 |
| Balanced (default) | Quality 80 | CRF 28 |
| High Quality | Quality 90 | CRF 20 |
| Lossless | Lossless RGB | Lossless RGB (CRF 0) |

Lossless keeps the pixels, size and FPS of the recorded video, but that video is itself near-lossless, not pixel-exact to the game. Lossless files can be large, and lossless AVIF is CPU-only and slow. GIF is limited to 256 colours per frame; WebP and AVIF are not.

Viewer support varies. Some apps and sharing sites show only the first frame of an animated WebP or AVIF.

## Smart File Size Target

A best-effort limit, not a guaranteed cap. It tries your chosen mode first, then searches lower quality, smaller dimensions and fewer frames per second, and keeps the best result that fits. If nothing fits, it saves the smallest result and says the target was missed. With several formats, each file is fitted separately. Retries make exports slower.

## GPU selection

Your chosen GPU is matched to FFmpeg's own NVENC device list rather than assuming the orderings agree. If the match is missing or ambiguous (for example two identical models), the CPU is used instead of a guess. The resolved GPU is logged for every recording.

## Supported versions

Each Minecraft version has its own branch; `main` is the latest.

| Branch | Minecraft |
|---|---|
| `main` | 26.3 |
| `26.2` | 26.2 |
| `26.1` | 26.1 - 26.1.2 |

## Building and testing

```
./gradlew build
./gradlew runClientGameTest
```

The jar is written to `build/libs/`. Check out the branch for the Minecraft version first. The client GameTest launches Minecraft and needs FFmpeg and `ffprobe` on PATH; the NVENC checks need NVIDIA GPUs.

## Releasing

A GitHub Actions workflow publishes to Modrinth with [Minotaur](https://github.com/modrinth/minotaur) on tags named `v<mod_version>+<minecraft_version>` (for example `v1.2.0+26.3`). The tag must match `gradle.properties` on the tagged branch, and the `MODRINTH_KEY` secret must be set.

## License

[MIT](LICENSE)
