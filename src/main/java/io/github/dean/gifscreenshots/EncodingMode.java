package io.github.dean.gifscreenshots;

public enum EncodingMode {
	COMPACT(70, 34), BALANCED(80, 28), HIGH_QUALITY(90, 20), LOSSLESS(100, 0);

	public final int webpQuality, avifCrf;

	EncodingMode(int webpQuality, int avifCrf) {
		this.webpQuality = webpQuality;
		this.avifCrf = avifCrf;
	}

	public int webpQuality(int rank) {
		return this == LOSSLESS && rank < 100 ? 15 + 85 * rank / 99
			: 15 + (webpQuality - 15) * rank / 100;
	}

	public int avifCrf(int rank) {
		return this == LOSSLESS && rank < 100 ? 1 + 49 * (99 - rank) / 99
			: avifCrf + (50 - avifCrf) * (100 - rank) / 100;
	}
}
