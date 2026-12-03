package com.comedymonkey.aetheris.terrain;

import java.util.ArrayList;

import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;

/**
 * The texture bindings the terrain renderer's passes are given, kept from frame to frame, and the one list each pass puts
 * its textures in. A pass binds the same textures frame after frame until one is remade, so a binding is kept, sixteen
 * texture units to each user of them (FOR_...), and made anew only when its texture or sampler differs.
 */
final class PassBindings {
	/** The users of kept bindings: each has sixteen units of its own. */
	static final int FOR_RESOLVE = 0, FOR_FORWARD = 1, FOR_FOREIGN = 2, FOR_GBUFFER = 3, FOR_CULL = 4, FOR_SHAFTS = 5, FOR_BLIT = 6, FOR_CLOUD_DEPTH = 7,
		FOR_CLOUDS = 8, FOR_FRAME_COPY = 9, FOR_PYRAMID = 10, FOR_MOTION = 11, FOR_FIT = 12;
	private final TextureBinding[] kept = new TextureBinding[13 * 16];
	private final ArrayList<TextureBinding> list = new ArrayList<>();

	/** The binding of a texture to a unit for one user of bindings (FOR_...), the same object as last time when nothing differs. */
	TextureBinding bound(int user, int unit, GpuTexture texture, GpuSampler sampler) {
		TextureBinding binding = kept[user * 16 + unit];
		if (binding == null || binding.texture() != texture || binding.sampler() != sampler)
			binding = kept[user * 16 + unit] = new TextureBinding(unit, texture, sampler);
		return binding;
	}

	/** The list a pass's textures are put in: one list, emptied here, so a pass must have drawn with it before the next asks. */
	ArrayList<TextureBinding> textures() {
		list.clear();
		return list;
	}
}
