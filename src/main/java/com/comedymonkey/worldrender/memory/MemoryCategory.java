package com.comedymonkey.worldrender.memory;

/**
 * What a GPU allocation is for. Every allocation made through the device is charged to one of these, so memory use
 * can be reported and limited per purpose (docs/architecture/02-resource-management.md, section 2).
 */
public enum MemoryCategory {
	/** Section geometry, the shared index buffer and section metadata. */
	MESH(0.30),
	/** Material atlases, probe textures and lookup tables. */
	TEXTURE(0.20),
	/** Shadow cascade depth and colour. */
	SHADOW(0.10),
	/** Reflection probes, the planar target and reflection history. */
	REFLECTION(0.06),
	/** Sky lookup tables, cloud and fog volumes. */
	ATMOSPHERE(0.06),
	/** The G-buffer, the HDR scene, the depth pyramid and temporal histories. */
	FRAME(0.14),
	/** Voxel occupancy and radiance volumes. */
	VOLUME(0.10),
	/** Persistently mapped upload buffers. */
	STAGING(0.04);

	private final double defaultShare;

	MemoryCategory(double defaultShare) {
		this.defaultShare = defaultShare;
	}

	/** The fraction of the total budget this category gets unless configured otherwise. The shares add up to 1. */
	public double defaultShare() {
		return defaultShare;
	}
}
