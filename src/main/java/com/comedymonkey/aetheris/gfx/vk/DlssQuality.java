package com.comedymonkey.aetheris.gfx.vk;

/**
 * DLSS's quality modes: how much smaller than the output the world is drawn. NGX is asked for the render size of each
 * mode on this card and output size ({@link Dlss#optimalSettings}), and its answer is the one to use; the scale here is
 * the ratio the DLSS programming guide gives for each mode (section 3.7.1.1), for naming the mode and for sizing
 * before NGX has been asked. Ultra quality is left out: the guide lists it but no current DLSS offers it.
 */
public enum DlssQuality {
	/** A third of the output's width and height. */
	ULTRA_PERFORMANCE(3, 3.0),
	/** Half the output's width and height. */
	PERFORMANCE(0, 2.0),
	BALANCED(1, 1.724),
	QUALITY(2, 1.5),
	/** Deep-learning anti-aliasing: drawn at the output size itself. */
	DLAA(5, 1.0);

	private final int ngxValue;
	private final double ratio;

	DlssQuality(int ngxValue, double ratio) {
		this.ngxValue = ngxValue;
		this.ratio = ratio;
	}

	/** The mode's NVSDK_NGX_PerfQuality_Value. */
	int ngxValue() {
		return ngxValue;
	}

	/** Output size over render size, along each side. */
	public double ratio() {
		return ratio;
	}

	/** Render size over output size, along each side: 0.5 for performance, 1 for DLAA. */
	public double scale() {
		return 1.0 / ratio;
	}

	/** The render size this mode's ratio gives for an output size, rounded to the nearest pixel and never below 1. */
	public int nominalRenderSize(int outputSize) {
		return Math.max(1, (int) Math.round(outputSize / ratio));
	}
}
