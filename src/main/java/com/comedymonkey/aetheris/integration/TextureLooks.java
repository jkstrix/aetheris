package com.comedymonkey.aetheris.integration;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.mixin.CompositeRenderTypeAccessor;
import com.comedymonkey.aetheris.mixin.CompositeStateAccessor;
import com.comedymonkey.aetheris.mixin.TextureAtlasAccessor;
import com.comedymonkey.aetheris.mixin.TextureStateShardAccessor;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;

/**
 * The colours of the textures creatures and block entities are drawn with, for the ray tracer to know how their quads
 * look (ShapeWriter, TextureMeans): which texture a render type binds, and that texture's texels, read once and kept as a
 * table of means.
 * <p>
 * A texture is read once (again only if it is made anew: a player's skin arriving, resources loaded again), and no more
 * than {@link #NEW_A_FRAME} begin to be read a frame. Nothing waits for a read (TextureReads): a texture the game fills
 * from an image of its own (a DynamicTexture) is summed from a copy of that image on a worker; any other is copied by the
 * GPU into a buffer the CPU reads once a fence has passed, a frame or so later, and summed on the worker. The read was
 * made there and then, the CPU waiting for the GPU a millisecond or so a texture, and tens of milliseconds for a large
 * one, with the sums on the render thread. Reads come back at the start of a frame ({@link #frame}).
 * <p>
 * A texture already read is known again by the game's own object for it and its name on the GPU, which asks nothing of
 * the GPU; only for a while after resources are loaded again ({@link #RECHECK_AFTER_RELOAD_NANOS}), when the game may
 * fill a texture anew at another size under the same name, is its size asked of the GPU as well, once a second, as it
 * always was before (each asking waits for the driver: docs/phases/15-cost-of-entities-in-the-ray-scene.md). Until a
 * texture has been read, the quads drawn with it are given as a mid grey and kept whole, and the capture is taken again
 * once it has (one read again is given as it was known before until then). A texture larger than
 * {@link TextureMeans#MASK_MOST_SIDE} a side is read at a smaller level where it has one (the block atlas, halved by the
 * game), else read whole; it is averaged down to {@link TextureMeans#MOST_SIDE} for its means, and which of its texels are
 * covered is kept at the size read, for the outlines of things drawn with it (ShapeWriter). One with more than
 * {@link #MOST_TEXELS} texels to read is not read at all.
 * <p>
 * Render thread only.
 */
final class TextureLooks {
	/** The textures ShapeWriter's lanes look up their means in. */
	static final ShapeWriter.Textures SOURCE = TextureLooks::means;
	/** What a render type that binds no texture at all is known by: its quads are their vertices' colour. */
	static final Object UNTEXTURED = new Object();
	/** No more textures than this begin to be read in one frame. */
	private static final int NEW_A_FRAME = 2;
	/** How often, for a while after resources are loaded again, a texture already read is asked its size on the GPU. */
	private static final long CHECK_NANOS = 1_000_000_000L;
	/**
	 * How long after resources are loaded again a texture's size is asked of the GPU (its atlas stitched anew, a resource
	 * pack's larger texture filled in under the same name: the game does this in the frames after the reload begins).
	 */
	static final long RECHECK_AFTER_RELOAD_NANOS = 30_000_000_000L;
	/** The most texels read back for one texture: a level larger than this is not read (64 MB). */
	private static final long MOST_TEXELS = 4096L * 4096;
	/** No more render types' textures are remembered than this; past it they are forgotten and found again. */
	private static final int MOST_TYPES = 4096;

	/** A texture as it was read: the game's object for it, its name on the GPU and its size then, its means, and when it was last checked. */
	private static final class Known {
		final AbstractTexture texture;
		final int id, width, height;
		final TextureMeans means;
		long checked;

		Known(AbstractTexture texture, int id, int width, int height, TextureMeans means, long checked) {
			this.texture = texture;
			this.id = id;
			this.width = width;
			this.height = height;
			this.means = means;
			this.checked = checked;
		}
	}

	private static final Map<ResourceLocation, Known> KNOWN = new HashMap<>();
	/** Reads under way, by the texture's name; each tagged with the texture as it was when its read began (a {@link Known} without its means). */
	private static final TextureReads READS = new TextureReads();
	private static final Map<RenderType, Object> TEXTURES = new IdentityHashMap<>();
	private static final Object UNKNOWN = new Object();
	private static GfxDevice device;
	private static int budget;
	private static boolean accessorsMissing;
	/** Counts the times means already given out may have changed (a texture read again, all forgotten): see {@link #generation}. */
	private static int generation;
	/** Whether sizes are asked of the GPU (for a while after resources were loaded again; not at first), and until when. */
	private static boolean rechecking;
	private static long recheckUntil;

	private TextureLooks() {}

	/** A frame begins: textures may be read back with this device, so many of them; reads whose copies are done are summed. */
	static void frame(GfxDevice gfx) {
		// (a new engine's device: reads begun with the last one are given up, and begun again when asked for)
		if (gfx != device)
			READS.forget();
		device = gfx;
		budget = NEW_A_FRAME;
		READS.poll();
		READS.takeDone((key, done) -> settle((ResourceLocation) key, (Begun) done.tag(), done.means()));
	}

	/** What a texture was when its read began: the game's object for it, its name on the GPU and its size. */
	private record Begun(AbstractTexture texture, int id, int width, int height) {}

	/**
	 * A read has come back: its means are the texture's, if the game's texture under that name is still the one read (one
	 * made anew meanwhile is read again when next asked for). Settled at the start of a frame, before the captures, so a
	 * capture that changed nothing itself still takes it in: a texture read for the first time makes what was written
	 * grey known (ShapeWriter.texturesNowKnown), and one read again changes the generation.
	 */
	private static void settle(ResourceLocation location, Begun begun, TextureMeans means) {
		AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(location, null);
		if (texture != begun.texture() || texture.getId() != begun.id())
			return;
		Known before = KNOWN.put(location, new Known(texture, begun.id(), begun.width(), begun.height(), means, System.nanoTime()));
		// (quads kept with what was known of it before are not to be kept: ReusedShapes)
		if (before != null)
			generation++;
	}

	/** Resources were loaded again: every texture may be another now, and is read again when next asked for. */
	static void forget() {
		READS.forget();
		KNOWN.clear();
		TEXTURES.clear();
		generation++;
		rechecking = true;
		recheckUntil = System.nanoTime() + RECHECK_AFTER_RELOAD_NANOS;
	}

	/**
	 * A number that changes whenever the means given out for a texture may no longer be its means: it was read again (made
	 * anew), or everything was forgotten. Quads written down with the means of a texture known at the time and kept since
	 * (ReusedShapes) are good while it has not changed. A texture read for the first time does not change it: quads written
	 * while it was not known were written as not known (ShapeWriter.unknown).
	 */
	static int generation() {
		return generation;
	}

	/**
	 * Whether a texture read before is, by what the game says of it (asking nothing of the GPU), as it was then: the same
	 * object under its name, with the same name on the GPU (a texture made anew, a skin arriving, is another object, and
	 * has another name), and for a texture the game fills from an image of its own, an image of the same size.
	 */
	private static boolean sameAsRead(Known known, AbstractTexture texture, int id) {
		if (known.texture != texture || known.id != id)
			return false;
		if (texture instanceof net.minecraft.client.renderer.texture.DynamicTexture dynamic) {
			com.mojang.blaze3d.platform.NativeImage pixels = dynamic.getPixels();
			// (one that has no image now cannot be filled from one)
			return pixels == null || pixels.getWidth() == known.width && pixels.getHeight() == known.height;
		}
		return true;
	}

	/**
	 * What a render type's texture is known by: the texture's name, {@link #UNTEXTURED} for a render type that binds
	 * none, or null where that cannot be found out (a render type of a kind other than the game's usual one).
	 */
	static Object textureOf(RenderType type) {
		Object known = TEXTURES.get(type);
		if (known == null) {
			known = UNKNOWN;
			if (!accessorsMissing) {
				try {
					if ((Object) type instanceof CompositeRenderTypeAccessor composite) {
						RenderStateShard.EmptyTextureStateShard shard = ((CompositeStateAccessor) (Object) composite.aetheris$state()).aetheris$textureState();
						Optional<ResourceLocation> texture = ((TextureStateShardAccessor) shard).aetheris$cutoutTexture();
						known = texture.isPresent() ? texture.get() : UNTEXTURED;
					}
				} catch (RuntimeException | Error e) {
					// The accessors were not applied (Mixin refuses to load one that was not, with an error of its own: so in
					// the unit tests, and in a game whose engine would not switch on for want of them). No colour is known.
					if (e instanceof VirtualMachineError serious)
						throw serious;
					accessorsMissing = true;
				}
			}
			if (TEXTURES.size() >= MOST_TYPES)
				TEXTURES.clear();
			TEXTURES.put(type, known);
		}
		return known == UNKNOWN ? null : known;
	}

	/** The means of the texture a lane was given ({@link #textureOf}); null while it is not yet known. */
	static TextureMeans means(Object key) {
		if (key == UNTEXTURED)
			return TextureMeans.WHITE;
		if (!(key instanceof ResourceLocation location))
			return TextureMeans.NONE;
		Known known = KNOWN.get(location);
		AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(location, null);
		// (not loaded yet: the game loads a texture the first time it draws with it)
		if (texture == null || device == null)
			return known != null ? known.means : null;
		// (being read: what was known of it before, if anything, until the read comes back at the start of a frame)
		if (READS.reading(location))
			return known != null ? known.means : null;
		long now = System.nanoTime();
		int id = texture.getId();
		if (rechecking && now - recheckUntil >= 0)
			rechecking = false;
		if (known != null && sameAsRead(known, texture, id) && (!rechecking || now - known.checked < CHECK_NANOS))
			return known.means;
		boolean sameObject = known != null && known.texture == texture && known.id == id;
		// A texture never read, or made anew since, is to be read whatever its size: with this frame's reads spent it waits
		// for a later frame before anything is asked of the GPU. (Each waiting texture was imported and asked its size every
		// frame before the budget was looked at.)
		if (!sameObject && budget <= 0)
			return known != null ? known.means : null;
		// A texture the game fills from an image of its own has its texels on the CPU: summed from a copy of them on a
		// worker, with nothing asked of the GPU.
		if (texture instanceof net.minecraft.client.renderer.texture.DynamicTexture dynamic && dynamic.getPixels() != null
			&& dynamic.getPixels().format() == com.mojang.blaze3d.platform.NativeImage.Format.RGBA) {
			com.mojang.blaze3d.platform.NativeImage pixels = dynamic.getPixels();
			int width = pixels.getWidth(), height = pixels.getHeight();
			if (sameObject && known.width == width && known.height == height) {
				known.checked = now;
				return known.means;
			}
			if (budget <= 0)
				return known != null ? known.means : null;
			budget--;
			if ((long) width * height > MOST_TEXELS)
				return readAsNone(location, known, texture, id, width, height, now);
			READS.readCpu(location, new Begun(texture, id, width, height), pixels.getPixelsRGBA(), width, height);
			return known != null ? known.means : null;
		}
		GpuTexture view;
		try {
			view = device.importTexture("aetheris: a texture read for the ray tracer", id);
		} catch (IllegalArgumentException e) {
			// (named, but nothing put in it yet: a player's skin still on its way)
			return known != null ? known.means : null;
		}
		try {
			int width = view.width(), height = view.height();
			if (width <= 0 || height <= 0)
				return known != null ? known.means : null;
			if (sameObject && known.width == width && known.height == height) {
				known.checked = now;
				return known.means;
			}
			if (budget <= 0)
				return known != null ? known.means : null;
			budget--;
			// at the smallest level of it that is not smaller than the mask wants
			int level = 0;
			if (texture instanceof TextureAtlas atlas) {
				// (no smaller than the mask wants: an item's outline is read from its texels)
				int halvings = 0;
				while (Math.max(width, height) >> halvings > TextureMeans.MASK_MOST_SIDE)
					halvings++;
				level = Math.max(0, Math.min(((TextureAtlasAccessor) atlas).aetheris$mipLevel(), halvings));
			}
			int levelWidth = Math.max(1, width >> level), levelHeight = Math.max(1, height >> level);
			if ((long) levelWidth * levelHeight > MOST_TEXELS)
				return readAsNone(location, known, texture, id, width, height, now);
			// copied by the GPU into a buffer the CPU reads a frame or so later, never waited for (TextureReads)
			READS.readGpu(location, new Begun(texture, id, width, height), device, view, level, levelWidth, levelHeight);
			return known != null ? known.means : null;
		} finally {
			view.close();
		}
	}

	/** A texture too large to read: known at once as one that cannot be read (a mid grey), as it always was. */
	private static TextureMeans readAsNone(ResourceLocation location, Known known, AbstractTexture texture, int id, int width, int height, long now) {
		KNOWN.put(location, new Known(texture, id, width, height, TextureMeans.NONE, now));
		// (quads kept with what was known of it before are not to be kept: ReusedShapes)
		if (known != null)
			generation++;
		return TextureMeans.NONE;
	}
}
