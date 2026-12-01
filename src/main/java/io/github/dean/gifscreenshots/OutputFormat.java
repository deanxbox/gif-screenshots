package io.github.dean.gifscreenshots;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public enum OutputFormat {
	GIF, WEBP, AVIF, BOTH;

	public List<OutputFormat> formats() {
		return this == BOTH ? List.of(GIF, WEBP) : List.of(this);
	}

	public String extension() {
		return name().toLowerCase(Locale.ROOT);
	}

	public List<String> conversionCommand(String ffmpeg, Path input, Path output, EncodingMode mode) {
		return conversionCommand(ffmpeg, input, output, mode, -1);
	}

	public List<String> conversionCommand(String ffmpeg, Path input, Path output, EncodingMode mode, int nvencDevice) {
		if (this == BOTH) throw new IllegalArgumentException("Convert GIF and WebP separately");
		var command = new ArrayList<>(List.of(ffmpeg, "-y", "-loglevel", "error", "-i", input.toString()));
		if (this == WEBP) {
			// Explicit RGB input avoids an unnecessary YUV420 conversion before lossless encoding.
			command.addAll(List.of("-c:v", "libwebp_anim", "-lossless", mode == EncodingMode.LOSSLESS ? "1" : "0",
				"-pix_fmt", mode == EncodingMode.LOSSLESS ? "bgra" : "yuv420p"));
			if (mode != EncodingMode.LOSSLESS) command.addAll(List.of("-quality", Integer.toString(mode.webpQuality)));
		} else if (this == AVIF) {
			if (nvencDevice >= 0 && mode != EncodingMode.LOSSLESS) {
				// CQ is a preset starting point, not perceptually equivalent to libaom CRF.
				command.addAll(List.of("-c:v", "av1_nvenc", "-gpu", Integer.toString(nvencDevice),
					"-preset", "p5", "-tune", "hq", "-rc", "vbr", "-cq", Integer.toString(mode.avifCrf),
					"-b:v", "0", "-vf", "format=yuv420p", "-pix_fmt", "yuv420p", "-f", "avif"));
			} else {
				// Alt-ref filtering can alter pixels even with libaom lossless enabled.
				command.addAll(List.of("-c:v", "libaom-av1", "-cpu-used", "6", "-row-mt", "1", "-threads", "2",
					"-aom-params", mode == EncodingMode.LOSSLESS ? "lossless=1" : "lossless=0",
					"-crf", Integer.toString(mode.avifCrf), "-b:v", "0", "-auto-alt-ref", "0",
					"-vf", mode == EncodingMode.LOSSLESS ? "format=bgra" : "format=yuv420p",
					"-pix_fmt", mode == EncodingMode.LOSSLESS ? "gbrp" : "yuv420p", "-still-picture", "0", "-f", "avif"));
			}
		} else {
			command.addAll(List.of("-vf",
				"split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=sierra2_4a:diff_mode=rectangle"));
		}
		command.addAll(List.of("-loop", "0", output.toString()));
		return command;
	}
}
