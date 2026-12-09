package com.comedymonkey.aetheris.trace;

import static com.comedymonkey.aetheris.terrain.SunTracer.FAR_HIDDEN;
import static com.comedymonkey.aetheris.terrain.SunTracer.FAR_PARTLY_COVERED;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkAccelerationStructureTrianglesOpacityMicromapEXT;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCopyAccelerationStructureInfoKHR;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMicromapUsageEXT;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.gfx.vk.AccelerationStructure;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ComputePipeline;
import com.comedymonkey.aetheris.gfx.vk.QueryPool;
import com.comedymonkey.aetheris.gfx.vk.ShippedSpirv;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.comedymonkey.aetheris.terrain.SpinningParts;
import com.comedymonkey.aetheris.terrain.StructureBook;

/**
 * What is in the ray tracer's acceleration structures, and where (TracedSun's ray scene): the sections' bottom-level
 * structures built from the terrain where it lies, the moving structures, far terrain's patches and the three sets of
 * shapes, the slabs of memory they are in, their compaction, and how each frame's top-level structure places them. It
 * records the building into the frame's commands it is given; TracedSun owns those commands, the frame's rays and the
 * pictures they answer in, and the hand-over with OpenGL.
 * <p>
 * The terrain's solid meshes are not copied. While this is set, the geometry arena's buffers are memory allocated here
 * and shared with OpenGL ({@link #meshBuffers}): OpenGL draws from them, and a bottom-level acceleration structure is
 * built for each section from its mesh where it lies, a few sections a frame as they are meshed, and the ray shader
 * reads what it needs of a quad (its place in the block atlas, tint, flags and light levels) from there too. The mesher
 * puts a section's quads with holes (leaves, plants, torches) after its others, and they are a geometry of their own
 * in its structure: a ray that meets one reads the atlas there and goes on through a hole. Only a section's stained
 * glass is copied, being in the blended meshes, which are put in a new order as the camera moves: a third geometry.
 * Every frame a top-level structure is built over all sections, placed relative to the camera, with the entities and
 * the moving structures (placeAll, buildWorld), or refitted where nothing has been given another place in it (review
 * RT-A2: worldRefits), or kept as it is where nothing it is built from has changed (tlasKeep).
 * <p>
 * Moving structures (Create's contraptions, Sable's sub-levels) are meshes in the terrain's vertex form, copied here,
 * built once and placed each frame by a transform of their own (terrain.StructureBook keeps account of them and of the
 * sections).
 * <p>
 * Block entities (chests, signs, beds) are given as the entities are, as bare corners, in a structure and a bit of the
 * mask of their own, built again only when they change (integration.BlockEntityCapture); those drawn otherwise lately in a
 * second structure in the same bit, so that the still ones are not built again with them (blockEntitiesSplit). What Flywheel turns and moves on
 * the GPU comes back from there as bare corners too (setParts, terrain.ShapeCapture) and is a third such set, in a bit of
 * its own; Create's contraptions and Sable's sub-levels are moving structures, in the terrain's bit. Each of these three
 * sets may be given with how each of its quads looks (terrain.ShapeLooks: a colour, the light it is drawn in, which way
 * it faces), and mirrored rays meet them by it: creatures, the player, chests and turning cogs seen in water and glass
 * (docs/phases/14-entities-in-reflections.md).
 * <p>
 * A section's bottom-level structure is compacted three frames after it is built, without anything waiting for it
 * (compact); blocks of the structures' memory that empty out go back to the card.
 * <p>
 * Far terrain's patches, when given (farStored; docs/phases/14-far-terrain-in-the-ray-scene.md), are structures of their own,
 * built from a copy of their undersides and sides (far.render.FarRayMesh) and compacted as sections' are, placed by a
 * transform that scales the packed places back into blocks, in a bit of the mask of their own. They are in a small
 * top-level structure of their own (farWorld; review RT-A4), which only far terrain's three queries go through, and the
 * main one no longer holds them; their table entries are where they were, after the sections' (at the limit they go
 * before any section). Only the sun's and moon's rays and the mirrored rays meet them, with back faces passed by, and
 * where the game's own terrain is drawn they are passed by, as far terrain is not drawn there. Windows only.
 */
final class RayScene {
	/** A vertex, here as in the arena: mesh.TerrainVertex's 20 bytes (the quads' records, kept apart, are not needed here). */
	private static final int VERTEX_BYTES = TerrainVertex.BYTES;
	/**
	 * How the structures read a vertex's position: its first four unsigned 16-bit numbers, of which the fourth (the
	 * material) is not used, 20 bytes apart. The card must say it can build from this; see the constructor.
	 */
	private static final int VERTEX_FORMAT = VK_FORMAT_R16G16B16A16_UNORM;
	/**
	 * What a structure's geometry is, in two bits for each geometry in a table entry (the shader has the same numbers): a
	 * patch of far terrain is one geometry of its own kind, its vertices far.render.FarRayMesh's.
	 */
	private static final int KIND_SOLID = 0, KIND_HOLED = 1, KIND_TINTS = 2, KIND_FAR = 3;
	/**
	 * The most triangles of far terrain built in one frame (after the first patch, which is always built): about a tenth of
	 * a millisecond on the card. A patch is a few thousand quads; at the start some 500 come in a few dozen frames.
	 */
	private static final int FAR_TRIANGLES_A_FRAME = 131_072;
	/**
	 * What far terrain's rays are told each frame, in a region of their own for each frame in flight (the shader's FarFrame):
	 * three vec4s, the camera and the far numbers, then the cover's 512 words.
	 */
	static final int FAR_FRAME_BYTES = 48 + 2048;
	/**
	 * How far a ray into far terrain goes, in blocks: past the end of the farthest far terrain there is (128 chunks). A ray
	 * that meets nothing costs little the farther it goes, there being nothing out there to look at.
	 */
	private static final float FAR_REACH = 4096;
	/**
	 * The staging memory, a third of it for each frame in flight, and the scratch the frame's structures are built in. They
	 * were three times this and held for good, though after a world has loaded they carry a section's stained glass now and
	 * then; the build loop stops at a frame's share and carries on in the next, so a smaller share only spreads a loading
	 * burst over more frames (review RT-A8). A structure too large for either alone is built alone, with memory of its own
	 * (room, outsized).
	 */
	private static final long SLAB_BYTES = 128L << 20, STAGING_BYTES = 32L << 20, SCRATCH_BYTES = 16L << 20;
	/**
	 * The blocks of the slabs that hold sections' structures (see builtStructures): small, so that what compaction saves is
	 * given back in whole blocks. A section's structure is about 60 kB (237 MB over 4,039 in the owner's world); one whose
	 * structure would not fit a block goes in the large slab, and one whose compacted copy would not is not compacted.
	 */
	static final long STRUCTURE_BLOCK_BYTES = 16L << 20;
	/**
	 * The slabs of the tracer's own copies of vertices (stained glass, moving structures), which are small now that the
	 * terrain is read where it lies: large enough for the most quads one structure may have (see indexedQuads).
	 */
	private static final long COPY_SLAB_BYTES = 32L << 20;
	/** The blocks of far terrain's slabs (farVertices): the vertices of the most quads a patch may have, 2^18, fit one. */
	static final long FAR_SLAB_BYTES = 8L << 20;
	// (65,536 instances: a 32-chunk view holds some 28,000 sections with geometry, which at the 16,384 this first was left
	// the farther ones casting no traced shadow; the instance and table memory for it is about 16 MB over the three frames.
	// At the limit the shapes and the moving structures keep their places and the farthest sections are left out:
	// sectionsLeftOut)
	static final int MOST_INSTANCES = 65536, MOST_BUILDS_A_FRAME = 96, FRAMES = 3;
	/**
	 * How long a frame's recording of builds may go on after its first, in nanoseconds ({@code -Daetheris.tracerBuildMillis},
	 * 1 ms): what is left waits for the next frame. Chunks arriving as the player moves brought dozens of sections at once,
	 * recorded in one frame (asking the driver each one's sizes, making each), and were among the hitches as chunks load
	 * (the owner, 2026-12-04). New sections' structures come a few frames later; the sun's rays meanwhile pass through
	 * them, far out at the edge of the loaded world.
	 */
	static final long BUILD_NANOS = (long) (Double.parseDouble(System.getProperty("aetheris.tracerBuildMillis", "1.0")) * 1.0e6);
	static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	/**
	 * What the geometry arena's shared buffers are for, on the Vulkan side: built from and read by address here; drawn
	 * from and copied into and out of by OpenGL.
	 */
	static final int USE_ARENA = USE_BUILD_INPUT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT
		| VK_BUFFER_USAGE_TRANSFER_DST_BIT;
	static final int TABLE_ENTRY_BYTES = 32;
	/** The entities' quads, and the block entities': no more than this many of each, twelve bytes a corner. */
	private static final int MOST_SHAPE_QUADS = 60_000, SHAPE_VERTEX_BYTES = 12;
	/**
	 * The bits of the mask each kind of thing is in, by which a ray chooses what it may meet: the terrain and the moving
	 * structures (whose vertices say what they look like, so mirrored and bounced rays meet them), the entities, the
	 * block entities, and what other renderers move on the GPU (setParts: Flywheel's parts as they turn). Mirrored rays
	 * meet the last three too, by the looks given with them (Shapes); bounced light does not.
	 */
	private static final int MASK_TERRAIN = 0x01, MASK_ENTITIES = 0x02, MASK_BLOCK_ENTITIES = 0x04, MASK_PARTS = 0x08;
	/** Far terrain's bit, in no other ray's mask: only the rays that ask for it by itself meet it. */
	private static final int MASK_FAR = 0x20;
	/**
	 * The most of far terrain's patches its own top-level structure holds (farWorld): some 260 to 480 are shown in a far
	 * view (docs/phases/14-far-terrain-in-the-ray-scene.md), so this is many times more than is ever placed, and a
	 * structure for it is a few megabytes. Past it the farthest are left out, as they are at the limit of the main one.
	 */
	static final int MOST_FAR_INSTANCES = 16384;
	/**
	 * Whether far terrain's patches have a top-level structure of their own (review RT-A4), which the three far queries go
	 * through, or are in the main one under their bit of the mask, as they were. No ray ever asks for far terrain and
	 * anything else at once, so a far query need not find its way through the thousands of sections it never meets, nor a
	 * near ray past the patches' large boxes, which overlap the near world wherever a patch is partly covered. The same
	 * structures with the same transforms are met by the same rays, so the answers are the same. Read once, when the
	 * tracer is made: {@code -Daetheris.farTopLevel=false}, or the dev remote's {@code prop aetheris.farTopLevel false} and
	 * ray tracing switched off and on, puts them back in the main one, to compare.
	 */
	private final boolean farTopLevel = Boolean.parseBoolean(System.getProperty("aetheris.farTopLevel", "true"));
	/**
	 * The bit of the mask the entities are in when they are given to be seen in mirrors and not to stop light (entity
	 * shadows off, traced reflections on): only mirrored rays ask it.
	 */
	private static final int MASK_MIRRORED_ONLY = 0x10;
	/**
	 * Marks a table entry as that of a set of shapes (Shapes: the entities, the block entities, Flywheel's parts), whose
	 * entry says where their looks are, not their vertices: in the top bit of its fourth number, which a structure's kinds
	 * (two bits a geometry, three geometries at most) never reach.
	 */
	private static final int SHAPE_ENTRY = 0x80000000;
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");

	/**
	 * Memory handed out in pieces from large buffers: a first-fit free list in each. Every piece is a multiple of 256 bytes.
	 * (Static, with its buffers made by whoever owns it, so that its accounting can be tested without a GPU.)
	 * <p>
	 * A block that has come to hold nothing is given back by trim, all but as many such as are to be kept for what comes
	 * next; its number is then free for a block made later. (Pieces are let go of only once no frame in flight can be using them, so a
	 * block with nothing in it is in no frame's use either.)
	 */
	static final class Slab {
		private final long blockBytes;
		private final java.util.function.Supplier<Buffer> newBlock;
		private final java.util.function.Consumer<Buffer> giveBack;
		private final List<Buffer> blocks = new ArrayList<>();
		/** Each block's gaps, offset to size; null for a number whose block has been given back. */
		private final List<TreeMap<Long, Long>> free = new ArrayList<>();
		long used;

		/** @param newBlock makes another buffer of {@code blockBytes}, when no gap in those made so far is large enough */
		Slab(long blockBytes, java.util.function.Supplier<Buffer> newBlock) {
			this(blockBytes, newBlock, block -> {});
		}

		/** @param giveBack lets go of a block's buffer, when trim gives one back */
		Slab(long blockBytes, java.util.function.Supplier<Buffer> newBlock, java.util.function.Consumer<Buffer> giveBack) {
			this.blockBytes = blockBytes;
			this.newBlock = newBlock;
			this.giveBack = giveBack;
		}

		/** @return {block, offset}, the bytes rounded up to a multiple of 256 */
		long[] allocate(long bytes) {
			long wanted = bytes + 255 & ~255L;
			if (wanted > blockBytes)
				throw new IllegalStateException("a piece of " + bytes + " bytes is larger than a slab");
			for (int block = 0; block < blocks.size(); block++) {
				TreeMap<Long, Long> gaps = free.get(block);
				if (gaps == null)
					continue;
				for (Map.Entry<Long, Long> gap : gaps.entrySet())
					if (gap.getValue() >= wanted) {
						long offset = gap.getKey(), size = gap.getValue();
						gaps.remove(offset);
						if (size > wanted)
							gaps.put(offset + wanted, size - wanted);
						used += wanted;
						return new long[] {block, offset};
					}
			}
			// (a number given back is used again before a new one is taken)
			int block = free.indexOf(null);
			TreeMap<Long, Long> gaps = new TreeMap<>();
			gaps.put(wanted, blockBytes - wanted);
			if (block < 0) {
				block = blocks.size();
				blocks.add(newBlock.get());
				free.add(gaps);
			} else {
				blocks.set(block, newBlock.get());
				free.set(block, gaps);
			}
			used += wanted;
			return new long[] {block, 0};
		}

		void free(int block, long offset, long bytes) {
			long size = bytes + 255 & ~255L;
			TreeMap<Long, Long> gaps = free.get(block);
			Map.Entry<Long, Long> before = gaps.floorEntry(offset), after = gaps.ceilingEntry(offset);
			if (after != null && after.getKey() == offset + size) {
				size += after.getValue();
				gaps.remove(after.getKey());
			}
			if (before != null && before.getKey() + before.getValue() == offset) {
				offset = before.getKey();
				size += before.getValue();
			}
			gaps.put(offset, size);
			used -= bytes + 255 & ~255L;
		}

		/**
		 * Gives back every block that holds nothing but the first {@code spares} such, which are kept for what comes next.
		 *
		 * @return how many were given back
		 */
		int trim(int spares) {
			int given = 0, kept = 0;
			for (int block = 0; block < blocks.size(); block++) {
				TreeMap<Long, Long> gaps = free.get(block);
				if (gaps == null || gaps.size() != 1 || gaps.firstEntry().getKey() != 0 || gaps.firstEntry().getValue() != blockBytes)
					continue;
				if (kept < spares) {
					kept++;
					continue;
				}
				giveBack.accept(blocks.get(block));
				blocks.set(block, null);
				free.set(block, null);
				given++;
			}
			return given;
		}

		/** How many bytes of blocks it holds, in use or not. */
		long held() {
			long held = 0;
			for (TreeMap<Long, Long> gaps : free)
				if (gaps != null)
					held += blockBytes;
			return held;
		}

		long bufferOf(int block) {
			return blocks.get(block).handle();
		}

		Buffer block(int block) {
			return blocks.get(block);
		}

		long addressOf(int block) {
			return blocks.get(block).deviceAddress();
		}
	}

	/** One structure here, a section's or a moving one's: its bottom-level structure and where its vertices are. */
	static final class Held {
		/** The section's or moving structure's key, by which compact asks whether this is still the one shown. */
		long key;
		int copyBlock, structureBlock;
		long copyOffset, copyBytes, structureOffset, structureBytes;
		/** The slab its bottom-level structure is in: see the three slabs of structures. */
		Slab structureSlab;
		/** How large its bottom-level structure was as first built, and whether a compacted copy has taken its place (compact). */
		long builtBytes;
		boolean compacted;
		AccelerationStructure structure;
		/** Its structure's address, as an instance refers to it: kept with {@link #structure} whenever that is set. */
		long structureAddress;
		/** Where its solid quads and those with holes are (the arena, or its copy), 0 for none; and its stained glass. */
		long meshAddress, tintAddress;
		/** The first vertex of its quads with holes at meshAddress, and the kind of each of its geometries, two bits each. */
		int holedFirst, kinds, quads;
		/** How many quads are at meshAddress (solid and with holes) and at tintAddress (LampKeeping marks them in its grid). */
		int meshQuads, tintedQuads;
		/**
		 * A patch of far terrain's: its copy (until it is built) is in the far slab, its vertices far.render.FarRayMesh's;
		 * and its records, where meshAddress then points, in the far records' slab.
		 */
		boolean far;
		int recordBlock;
		long recordOffset, recordBytes;
		/** The book it is kept in (sections, or far terrain's), by which compact asks whether it is still the one shown. */
		StructureBook<Source, Held> book;
		/** The opacity micromaps its quads with holes were built with (OpacityMicromaps), which it refers to while it lives; null for none. */
		MicromapArray micromaps;
	}

	/**
	 * What a structure is built from: quads already on the GPU where the geometry arena has them (none if
	 * {@code meshAddress} is 0), and quads to be copied there from ordinary memory; in the order solid, with holes,
	 * stained glass. When the solid quads and those with holes are not in the arena they are the first of the copy. A patch
	 * of far terrain's ({@code far}) is solid quads only, in far.render.FarRayMesh's vertices, followed in the copy by
	 * their records ({@code recordBytes} of the {@code bytes}).
	 */
	private record Source(long meshAddress, int solidQuads, int holedQuads, int tintedQuads, long bytesAt, int bytes, boolean far, int recordBytes) {}

	/** One of the geometry arena's buffers, on memory allocated here and shared with OpenGL. */
	private static final class ArenaBlock {
		final VulkanDevice.SharedBuffer memory;
		final long address;
		GpuBuffer engine;
		int freedAtFrame;

		ArenaBlock(VulkanDevice.SharedBuffer memory, long address) {
			this.memory = memory;
			this.address = address;
		}
	}

	private final GfxDevice gfx;
	private final VulkanDevice vulkan;
	private final VkDevice device;
	/**
	 * Opacity micromaps (OpacityMicromaps; review LMP7 and RT-A6), where the card builds
	 * them: the atlas's as last given (setAtlas), null for none; those of atlases given before, kept while a structure
	 * built with them lives (MicromapArray.users); the shader that gives each triangle of a structure's quads with holes
	 * its micromap (vk/micromap_indices.comp), null with the switch off, where the card cannot, or where it could not be
	 * made; and, for each frame in flight, MICROMAP_INDEX_BYTES where it
	 * writes the indices for the frame's builds to read.
	 */
	private MicromapArray micromaps;
	private final List<MicromapArray> oldMicromaps = new ArrayList<>();
	private final ComputePipeline micromapIndexer;
	private final Buffer micromapIndices;
	private final long micromapIndicesAddress;
	/** The finest subdivision level of micromap the card builds (VulkanDevice.opacityMicromapLevels). */
	private final int micromapLevels;
	/**
	 * The room for a frame's triangles' micromap indices, four bytes each: a million triangles of quads with holes. A
	 * structure whose would not fit what is left is built without micromaps, its quads with holes asked of the shader as
	 * without them.
	 */
	static final long MICROMAP_INDEX_BYTES = 4L << 20;
	/**
	 * -Daetheris.omm.debug=count (the one switch left of those the device-loss fault was looked for with, work list item
	 * 16): which micromap the triangles of quads with holes were given by the indices' shader,
	 * read back a frame slot later (the indices' memory is then made for the CPU to read) and logged as it grows.
	 */
	private static final boolean COUNT = System.getProperty("aetheris.omm.debug", "").contains("count");
	private final long[][] countJobs = new long[FRAMES][];
	private long countUnknown, countSolid, countClear, countMapped, countNoRoom, countStructures, countLogged, countLoggedAt;
	/** Makes the scene's buffers, which close with the tracer's (TracedSun.buffer, nearBuffer), and gives one back early. */
	private final LampKeeping.BufferMaker buffers, near;
	private final Consumer<Buffer> giveBack;
	/** Whether no frame of the tracer's is still in the GPU's hands (TracedSun's fences), for an arena buffer let go of. */
	private final BooleanSupplier noFrameInFlight;
	/** Told of each section built anew, stored again or let go of: the lamps' keeping (LampKeeping.sectionChanged). */
	private final LongConsumer sectionChanged;
	/** The tracer's own copies: stained glass, and moving structures' meshes. */
	private final Slab vertices = new Slab(COPY_SLAB_BYTES,
		() -> buffer("traced light: slab", COPY_SLAB_BYTES, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false));
	/**
	 * The bottom-level structures, in three slabs. Sections' structures as first built, in small blocks, there only until
	 * their compacted copies take their place (compact); the compacted copies, in small blocks too, packed closely; and the
	 * moving structures' and any section's too large for a small block, in large ones. With one slab of large blocks, as it
	 * was, the copies and the first builds they replace shared blocks, which held memory in whole large blocks however
	 * little was in them, and compaction gave nothing back. Blocks that empty out are given back (Slab.trim): all but one
	 * of the small slabs' (kept for what comes next), every one of the large slab's (it is seldom used).
	 */
	private final Slab builtStructures = new Slab(STRUCTURE_BLOCK_BYTES, () -> structureBlock("traced light: structures as built", STRUCTURE_BLOCK_BYTES),
		this::giveBack);
	private final Slab compactedStructures = new Slab(STRUCTURE_BLOCK_BYTES, () -> structureBlock("traced light: compacted structures", STRUCTURE_BLOCK_BYTES),
		this::giveBack);
	private final Slab largeStructures = new Slab(SLAB_BYTES, () -> structureBlock("traced light: large and moving structures", SLAB_BYTES), this::giveBack);
	private final StructureBook<Source, Held> sections = StructureBook.inPlace(FRAMES, RayScene::free, this::destroy);
	private final StructureBook<Source, Held> moving = StructureBook.moving(FRAMES, RayScene::free, this::destroy);
	/**
	 * Far terrain's patches (farStored): placed once, where they lie, and shown as farShown says. A new mesh does not make a
	 * patch blink out: the old structure is shown until the new one is built.
	 */
	private final StructureBook<Source, Held> far = StructureBook.moving(FRAMES, RayScene::free, this::destroy);
	/** How each patch of far terrain is shown (SunTracer.FAR_*), and how many blocks each is across, by its number. */
	private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap farHow = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(),
		farSize = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
	/**
	 * Far terrain's memory, apart from the others' so that what far terrain holds can be told, in blocks of
	 * {@link #FAR_SLAB_BYTES}. A patch's vertices are there only until its structure has been built (they are let go of
	 * when its frame comes round again, in compact): nothing reads them after, a built structure not referring to them.
	 * What its rays read of a quad is kept for the patch's life in its records (far.render.FarRayMesh.records), a quarter
	 * of the vertices' size (review RT-A7). Blocks that empty out are given back, but one of each.
	 */
	private final Slab farVertices = new Slab(FAR_SLAB_BYTES,
		() -> buffer("traced light: far terrain's vertices", FAR_SLAB_BYTES, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false), this::giveBack);
	private final Slab farRecords = new Slab(FAR_SLAB_BYTES,
		() -> buffer("traced light: far terrain's records", FAR_SLAB_BYTES, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false),
		this::giveBack);
	/** The cover far terrain was last given (farCover), and the numbers given with it; whether far terrain is given now. */
	private final long farCover = MemoryUtil.nmemCalloc(1, 2048);
	private float farCoverBlocks, farClearBlocks, farTopY;
	private boolean farCovered;
	/** How many of far terrain's patches were placed this frame. */
	private int farPlaced;
	/**
	 * The sections' instances and far terrain's, kept from frame to frame and written into a frame's region only where
	 * they have changed since it was last written (PlacedRun; RT25, docs/phases/15-placing-the-top-level.md).
	 */
	private final PlacedRun sectionRun = new PlacedRun(true, MOST_INSTANCES, TABLE_ENTRY_BYTES, FRAMES),
		farRun = new PlacedRun(false, MOST_INSTANCES, TABLE_ENTRY_BYTES, FRAMES);
	/**
	 * The sections and far terrain's patches stored, let go of, built, compacted or shown otherwise since their runs were
	 * last brought up to date (bringUpToDate, bringFarUpToDate); and the sections left out at the limit that the sections'
	 * run was last brought up to date with.
	 */
	private final it.unimi.dsi.fastutil.longs.LongOpenHashSet sectionsTouched = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(),
		farTouched = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
	private it.unimi.dsi.fastutil.longs.LongOpenHashSet leftOutApplied;
	/** The geometry arena's buffers made here, by the engine's buffer each is; and those closed, waiting for the GPU to finish with them. */
	private final IdentityHashMap<GpuBuffer, ArenaBlock> arenaBlocks = new IdentityHashMap<>();
	private final ArrayDeque<ArenaBlock> retiredBlocks = new ArrayDeque<>();
	/**
	 * Staging or scratch memory made for one structure too large for the frame's share (room), and the frame it was used
	 * in: closed once no frame in flight can be using it.
	 */
	private record Outsized(Buffer buffer, long frame) {}
	private final ArrayDeque<Outsized> outsized = new ArrayDeque<>();
	private boolean arenaFallbackLogged, unsharedMeshLogged;

	/**
	 * Compaction (compact): for each frame in flight, the sections' structures built in it, each to be asked its compacted
	 * size in the query of the same number in that frame's share of the pool; read back and acted on when the same frame
	 * slot comes round again, by when that frame has finished on the GPU.
	 */
	private final QueryPool compactedSizes;
	private final List<List<Held>> toCompact = new ArrayList<>();
	private long compactedTotal;
	private final Buffer staging, scratch, instances, indices, table, farFrames;
	private final long stagingAt, instancesAt, tableAt, farFramesAt, scratchAddress, instancesAddress, indicesAddress;
	private final long instancesScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
	private final long tableScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * TABLE_ENTRY_BYTES);
	private final int indexedQuads;
	private final AccelerationStructure world;
	private final long worldScratchAddress;
	private final Buffer worldStorage, worldScratch;
	/**
	 * Far terrain's own top-level structure (farTopLevel), and the instances it is built from, a region for each frame in
	 * flight; null when the patches are in the main one.
	 */
	private final AccelerationStructure farWorld;
	private final Buffer farInstances, farWorldStorage, farWorldScratch;
	private final long farInstancesAt, farInstancesAddress, farWorldScratchAddress;
	/** How many instances this frame's main top-level structure has: all placed, less far terrain's when it has its own. */
	private int worldCount;

	// the entities and the block entities, each as bare corners in a structure of its own (Shapes)
	private final Shapes entities, blockEntities, parts;
	/**
	 * Whether the block entities are in two structures (work list INT-4; docs/analysis/2026-12-09-extra-fps-same-picture.md,
	 * section 4 item 4): those the capture says were drawn otherwise lately (a banner swaying, a lid lifting) in one, the
	 * still ones in the other (blockEntities), each built again only when what it holds changes; so a banner builds again
	 * its own few quads and not the street's chests and signs. The same quads, in the same bit of the mask, wound the same
	 * way: every quad is in one of the two. Read once, when the tracer is made: {@code -Daetheris.blockEntitiesSplit=false},
	 * or the dev remote's {@code prop aetheris.blockEntitiesSplit false} and ray tracing switched off and on, keeps them in
	 * one structure built again whenever any of them changes, as before, to compare.
	 */
	private final boolean blockEntitiesSplit = Boolean.parseBoolean(System.getProperty("aetheris.blockEntitiesSplit", "true"));
	/** The block entities drawn otherwise lately, where they are kept apart (blockEntitiesSplit); null where they are not. */
	private final Shapes blockEntitiesDrawn;
	/**
	 * The most quads of block entities drawn otherwise lately kept apart: a few hundred banners' worth. Runs past it stay
	 * with the still ones (ShapeRuns.apart), so nothing is left out, only built with them.
	 */
	static final int MOST_DRAWN_QUADS = 16_384;
	/** The runs of block entities kept apart, as last given (ShapeRuns.apart), grown as needed. */
	private int[] drawnRuns = new int[64];
	/**
	 * Flywheel's parts found spinning fast (LMP20, terrain.SpinningParts; made only with -Daetheris.blurredSpinners, null
	 * otherwise): a fourth set of shapes, in the bit of the mask only mirrored rays ask (MASK_MIRRORED_ONLY), so they are
	 * seen in mirrors as they are and stop neither the sun's light nor a lamp's; and for each, the cylinder it sweeps, a
	 * region of them for each frame in flight placed relative to the camera (placeAll), which the ray shader reads by the
	 * address in its push constants (TracedSun.withSpinners) and is stopped by with the chance the part covers it. Not in
	 * the structures: a ray crosses a few dozen cylinders in a loop of plain arithmetic, the same within a lamp's kept
	 * sphere as beyond it (where a lamp's ray is answered by its kept picture, which a chance drawn once would leave
	 * standing).
	 */
	private final Shapes fastParts;
	private final Buffer spinnerProxies;
	private final long spinnerProxiesAt, spinnerProxiesAddress;
	/** The cylinders as last given (SpinningParts.PROXY_FLOATS each), how many, where relative to; and how many were placed in each frame's region. */
	private final float[] proxiesGiven = new float[SpinningParts.MOST_PROXIES * SpinningParts.PROXY_FLOATS];
	private int proxyCount;
	private double proxyAnchorX, proxyAnchorY, proxyAnchorZ;
	private final int[] proxiesPlaced = new int[FRAMES];
	/** The tracer's frame now, as TracedSun counts them (frameBegins). */
	private int frame;
	/** How many instances this frame's top-level structure has so far, while it is being put together; and how many sections and moving structures it has room for. */
	private int placedCount, placeRoom;
	/**
	 * The sections left out this frame because there were more than there was room for (sectionsLeftOut), and what that
	 * was worked out for: the count of changes to the sections (sectionsVersion), the room and the camera's section.
	 */
	private it.unimi.dsi.fastutil.longs.LongOpenHashSet leftOut;
	private int sectionsVersion, leftOutVersion, leftOutRoom, leftOutX, leftOutY, leftOutZ;
	private boolean sectionsLeftOutLogged;
	private long builtTotal;
	private boolean closed, tooManyLogged, tooManyFarLogged;

	/**
	 * Makes the scene's memory and the top-level structure, once it has checked that the card can build it from the
	 * terrain where it lies.
	 *
	 * @param buffers         makes a buffer with memory of its own (TracedSun.buffer)
	 * @param near            makes a buffer the CPU writes and the rays read often (TracedSun.nearBuffer)
	 * @param giveBack        lets go of one of those before the tracer closes (TracedSun.giveBack)
	 * @param noFrameInFlight whether the GPU has finished every frame of the tracer's it was given
	 * @param sectionChanged  told of each section built anew, stored again or let go of
	 * @throws IllegalStateException when the card cannot, saying why
	 */
	RayScene(GfxDevice gfx, VulkanDevice vulkan, LampKeeping.BufferMaker buffers, LampKeeping.BufferMaker near, Consumer<Buffer> giveBack,
		BooleanSupplier noFrameInFlight, LongConsumer sectionChanged) {
		this.gfx = gfx;
		this.vulkan = vulkan;
		this.device = vulkan.device();
		this.buffers = buffers;
		this.near = near;
		this.giveBack = giveBack;
		this.noFrameInFlight = noFrameInFlight;
		this.sectionChanged = sectionChanged;
		// The terrain's meshes are built from where they lie, in memory OpenGL draws from: the card must be able to share
		// such memory, and to build structures from the vertices as they are packed. Without either, nothing is traced.
		// (A refusal goes back through create, which lets the device go as a set-up that failed.)
		if (!vulkan.canShareBuffers(USE_ARENA))
			throw new IllegalStateException("the card cannot share the terrain's vertex memory between OpenGL and Vulkan for ray tracing");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties format = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(vulkan.physical(), VERTEX_FORMAT, format);
			if ((format.bufferFeatures() & VK_FORMAT_FEATURE_ACCELERATION_STRUCTURE_VERTEX_BUFFER_BIT_KHR) == 0)
				throw new IllegalStateException("the card cannot build ray tracing structures from the terrain's packed vertex positions");
			if (!instanceLayoutAgrees(stack))
				throw new IllegalStateException("LWJGL lays a ray tracing instance out otherwise than the tracer writes it");
		}
		staging = buffer("traced light: staging", STAGING_BYTES, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		stagingAt = staging.mappedAddress();
		scratch = buffer("traced light: build scratch", SCRATCH_BYTES + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
		scratchAddress = scratch.deviceAddress() + 255 & ~255L;
		// A region for each frame that may be in the GPU's hands at once, in every buffer the CPU writes each frame. The CPU
		// runs up to three frames ahead of the GPU; with one region, a frame's numbers were overwritten by the next frame's
		// before the GPU had read them, and after half a minute the device was lost.
		long instanceBytes = (long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF * FRAMES;
		instances = buffer("traced light: instances", instanceBytes, USE_BUILD_INPUT, true);
		instancesAt = instances.mappedAddress();
		instancesAddress = instances.deviceAddress();
		long tableBytes = (long) MOST_INSTANCES * TABLE_ENTRY_BYTES * FRAMES;
		table = nearBuffer("traced light: section table", tableBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		tableAt = table.mappedAddress();
		farFrames = nearBuffer("traced light: far terrain's frame", (long) FAR_FRAME_BYTES * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		farFramesAt = farFrames.mappedAddress();
		MemoryUtil.memSet(farFramesAt, 0, (long) FAR_FRAME_BYTES * FRAMES);

		// Every section's quads are indexed the same way (0 1 2, 0 2 3, then the next four), so one list of indices serves all.
		indexedQuads = 1 << 18;
		long indexBytes = (long) indexedQuads * 6 * Integer.BYTES;
		Buffer indexStage = buffer("traced light: index upload", indexBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		quadIndices(indexStage.mappedAddress(), indexedQuads);
		indices = buffer("traced light: indices", indexBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commandBuffer, indexStage.handle(), indices.handle(), VkBufferCopy.calloc(1, stack).size(indexBytes));
			}
		});
		// (the copy has been waited for: the upload is not needed again)
		giveBack(indexStage);
		indicesAddress = indices.deviceAddress();

		try (MemoryStack stack = MemoryStack.stackPush()) {
			// the top-level structure: made once, large enough for the most sections there may be, and built again (or
			// refitted) every frame
			VkAccelerationStructureGeometryKHR.Buffer geometry = worldGeometry(stack, 0);
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = worldBuild(stack, geometry, worldFlags);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_INSTANCES), sizes);
			worldStorage = buffer("traced light: top-level structure", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			// (a refit needs scratch of its own size, as a full build does: the larger of the two serves both)
			worldScratch = buffer("traced light: top-level build scratch", Math.max(sizes.buildScratchSize(), sizes.updateScratchSize()) + 256,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			worldScratchAddress = worldScratch.deviceAddress() + 255 & ~255L;
			world = vulkan.createAccelerationStructure("traced light: top-level structure", worldStorage, 0, sizes.accelerationStructureSize(), true);
			if (farTopLevel) {
				farInstances = buffer("traced light: far terrain's instances", (long) MOST_FAR_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF * FRAMES, USE_BUILD_INPUT,
					true);
				farInstancesAt = farInstances.mappedAddress();
				farInstancesAddress = farInstances.deviceAddress();
				// (asked with the flags it is built with: allowing updates where it may be refitted, farRefits)
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer farBuild = worldBuild(stack, topGeometry(stack, farInstancesAddress), farFlags);
				vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, farBuild.get(0), stack.ints(MOST_FAR_INSTANCES), sizes);
				farWorldStorage = buffer("traced light: far terrain's top-level structure", sizes.accelerationStructureSize(),
					VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
				// (a refit needs scratch of its own size, as a full build does: the larger of the two serves both)
				farWorldScratch = buffer("traced light: far terrain's top-level build scratch",
					Math.max(sizes.buildScratchSize(), farRefits.on() ? sizes.updateScratchSize() : 0) + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
				farWorldScratchAddress = farWorldScratch.deviceAddress() + 255 & ~255L;
				farWorld = vulkan.createAccelerationStructure("traced light: far terrain's top-level structure", farWorldStorage, 0, sizes.accelerationStructureSize(),
					true);
			} else {
				farInstances = farWorldStorage = farWorldScratch = null;
				farInstancesAt = farInstancesAddress = farWorldScratchAddress = 0;
				farWorld = null;
			}

			compactedSizes = vulkan.createQueryPool("traced light: compacted sizes", VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR, FRAMES * MOST_BUILDS_A_FRAME);
		}
		for (int i = 0; i < FRAMES; i++)
			toCompact.add(new ArrayList<>());
		// (each split by cells where they are: shapeCells)
		entities = new Shapes("entities'", MASK_ENTITIES, true, MOST_SHAPE_QUADS, false, shapeCells);
		// (a block entity's faces are wound as the game draws them, outwards, as the terrain's are; and those drawn otherwise
		// lately apart from the still ones, where they are kept apart: blockEntitiesSplit)
		blockEntities = new Shapes("block entities'", MASK_BLOCK_ENTITIES, false, MOST_SHAPE_QUADS, blockEntitiesSplit, shapeCells);
		blockEntitiesDrawn = blockEntitiesSplit ? new Shapes("drawn block entities'", MASK_BLOCK_ENTITIES, false, MOST_DRAWN_QUADS, true, shapeCells) : null;
		// (what Flywheel turns and moves: closed models whose every face stops light, as an entity's do)
		parts = new Shapes("Flywheel's parts'", MASK_PARTS, true, MOST_SHAPE_QUADS, false, shapeCells);
		// (the cells' structures, in blocks that hold the largest a set's most quads make; the fast parts below stay in one)
		long pieceBlock = Math.max(STRUCTURE_BLOCK_BYTES, largestPiece + 255 & ~255L);
		pieceStructures = shapeCells ? new Slab(pieceBlock, () -> structureBlock("traced light: shapes' cells", pieceBlock), this::giveBack) : null;
		// (and those of them spinning fast, apart, with their cylinders: LMP20)
		if (SpinningParts.ON) {
			fastParts = new Shapes("Flywheel's fast parts'", MASK_MIRRORED_ONLY, true);
			spinnerProxies = buffer("traced light: fast parts' cylinders", (long) SpinningParts.MOST_PROXIES * SpinningParts.PROXY_BYTES * FRAMES,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, true);
			spinnerProxiesAt = spinnerProxies.mappedAddress();
			spinnerProxiesAddress = spinnerProxies.deviceAddress();
		} else {
			fastParts = null;
			spinnerProxies = null;
			spinnerProxiesAt = spinnerProxiesAddress = 0;
		}
		// (opacity micromaps, with the switch on where the card builds them: their indices' shader is compiled here, which only
		// a dev run can do; without it the quads with holes are asked of the ray shader as before)
		ComputePipeline indexer = null;
		Buffer indexMemory = null;
		micromapLevels = OpacityMicromaps.ON ? vulkan.opacityMicromapLevels() : 0;
		if (micromapLevels > 0) {
			try {
				ByteBuffer spirv = ShippedSpirv.compute("traced light: micromap indices", OpacityMicromaps.indexShaderSource());
				try {
					indexer = vulkan.computePipeline("traced light: micromap indices", spirv, vulkan.descriptorLayout(), OpacityMicromaps.INDEX_PUSH_BYTES);
				} finally {
					MemoryUtil.memFree(spirv);
				}
				indexMemory = buffer("traced light: micromap indices", MICROMAP_INDEX_BYTES * FRAMES, USE_BUILD_INPUT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, COUNT);
			} catch (RuntimeException | LinkageError e) {
				indexer = null;
				LOGGER.warn("Opacity micromaps: their shader could not be made; quads with holes are tested in the ray shader as before. {}",
					e.toString());
			}
		}
		micromapIndexer = indexer;
		micromapIndices = indexer == null ? null : indexMemory;
		micromapIndicesAddress = micromapIndices == null ? 0 : micromapIndices.deviceAddress();
	}

	/**
	 * Whether the structures' quads with holes are given opacity micromaps (OpacityMicromaps): the switch is on, the card
	 * builds them, and their shader was made. The ray shader is then compiled with TracedSun.withMicromaps.
	 */
	boolean usesMicromaps() {
		return micromapIndexer != null;
	}

	/**
	 * The block atlas the ray shader reads has been given (TracedSun.setAtlas, with every frame of the tracer's finished):
	 * its opacity micromaps are built, from the same texels, over its regions ({@code regions}: x, y, width and height of
	 * each, the game's sprites; null for none known), and structures built from now on are given them. Those of the atlas
	 * before are kept while a structure built with them lives. Nothing with micromaps not in use.
	 */
	void setAtlas(ByteBuffer pixels, int width, int height, int[] regions) {
		if (micromapIndexer == null || closed)
			return;
		MicromapArray made = null;
		long start = System.nanoTime();
		OpacityMicromaps.Plan plan = OpacityMicromaps.plan(pixels, width, height, regions, micromapLevels);
		if (plan != null) {
			try {
				made = MicromapArray.build(vulkan, buffers, giveBack, plan);
				LOGGER.info("Opacity micromaps built in {} ms: {} of the atlas's {} regions mapped, {} micromaps at subdivision level {}, {} kB",
					(System.nanoTime() - start) / 1_000_000, plan.regionsMapped(), plan.regions(), plan.micromaps(), plan.level(), plan.data().capacity() / 1024);
			} catch (RuntimeException e) {
				LOGGER.warn("Opacity micromaps could not be built; quads with holes are tested in the ray shader as before. {}", e.toString());
			} finally {
				plan.free();
			}
		}
		if (micromaps != null) {
			micromaps.current = false;
			if (micromaps.unused())
				micromaps.close();
			else
				oldMicromaps.add(micromaps);
		}
		micromaps = made;
	}

	/** A structure built with these micromaps has gone: they go too once no other refers to them and they are not the atlas's. */
	private void micromapsLetGo(MicromapArray array) {
		array.users--;
		if (array.unused()) {
			array.close();
			oldMicromaps.remove(array);
		}
	}

	/**
	 * Whether LWJGL lays an instance out as PlacedRun writes one, by its offsets: where each field is, and how the number,
	 * mask and flags are packed into their two words (written through LWJGL and read back as PlacedRun writes them).
	 */
	private static boolean instanceLayoutAgrees(MemoryStack stack) {
		if (VkAccelerationStructureInstanceKHR.SIZEOF != PlacedRun.INSTANCE_BYTES || VkAccelerationStructureInstanceKHR.TRANSFORM != 0
			|| VkAccelerationStructureInstanceKHR.BITFIELD0 != PlacedRun.NUMBER_AND_MASK || VkAccelerationStructureInstanceKHR.BITFIELD1 != PlacedRun.FLAGS
			|| VkAccelerationStructureInstanceKHR.ACCELERATIONSTRUCTUREREFERENCE != PlacedRun.STRUCTURE)
			return false;
		VkAccelerationStructureInstanceKHR instance = VkAccelerationStructureInstanceKHR.calloc(stack);
		instance.instanceCustomIndex(0x123456).mask(0xA5).flags(VK_GEOMETRY_INSTANCE_FORCE_NO_OPAQUE_BIT_KHR).accelerationStructureReference(0x1122334455667788L);
		long at = instance.address();
		return MemoryUtil.memGetInt(at + PlacedRun.NUMBER_AND_MASK) == (0x123456 | 0xA5 << 24)
			&& MemoryUtil.memGetInt(at + PlacedRun.FLAGS) == VK_GEOMETRY_INSTANCE_FORCE_NO_OPAQUE_BIT_KHR << 24
			&& MemoryUtil.memGetLong(at + PlacedRun.STRUCTURE) == 0x1122334455667788L;
	}

	private VkAccelerationStructureGeometryKHR.Buffer worldGeometry(MemoryStack stack, int slot) {
		return topGeometry(stack, instancesAddress + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
	}

	/** A top-level structure's one geometry: the instances from {@code instancesFrom} on. */
	private static VkAccelerationStructureGeometryKHR.Buffer topGeometry(MemoryStack stack, long instancesFrom) {
		VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
			.geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
		geometry.geometry().instances().sType$Default().arrayOfPointers(false);
		geometry.geometry().instances().data().deviceAddress(instancesFrom);
		return geometry;
	}

	/**
	 * How the top-level structure is built every frame. It was built for a fast build; it is now built for fast tracing,
	 * which is what NVIDIA advises for a top level built anew each frame and traced by many rays: every one of the frame's
	 * rays (at native 3840 by 2160, tens of millions of queries a frame) begins by finding its way down it, and the build
	 * was 0.17 ms a frame where the rays were 10.5 (docs/phases/15-cost-of-the-frames-rays.md). Read once, when the tracer
	 * is made (the structure's size is asked for with the same flag): {@code -Daetheris.tlasFastBuild=true}, or the dev
	 * remote's {@code prop aetheris.tlasFastBuild true} and ray tracing switched off and on, builds it as it was, to compare.
	 */
	private final int worldBuildFlags = Boolean.getBoolean("aetheris.tlasFastBuild") ? VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR
		: VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR;

	/**
	 * Whether a top-level structure that would be refitted from just what its last build or refit was given is kept as it
	 * is, not built at all (docs/analysis/2026-12-09-extra-fps-same-picture.md, section 4 item 1; Refits.decide): the same
	 * instances, byte for byte (worldInputs), and no bottom-level structure built, refitted or compacted since, which would
	 * change the boxes the top level holds round them. The structure kept is the one built from those very bytes. The full
	 * builds still come every FULL_BUILD_EVERY frames. Only where refitting is on. Read once, when the tracer is made:
	 * {@code -Daetheris.tlasKeep=false}, or the dev remote's {@code prop aetheris.tlasKeep false} and ray tracing switched
	 * off and on, refits it every frame as before, to compare.
	 */
	private final boolean tlasKeep = Boolean.parseBoolean(System.getProperty("aetheris.tlasKeep", "true"));

	/**
	 * Whether the main top-level structure may be refitted (review RT-A2): built in update mode from itself, on a frame
	 * where every instance holds what it held at the last full build (placeAll says what is where: worldLayout), and in
	 * full otherwise, at least every {@link #FULL_BUILD_EVERY} frames. Every instance's place is relative to the camera,
	 * so a moving camera moves them all alike, which a refit follows exactly. It is then built allowing updates, which
	 * may make it somewhat larger and slower to trace: judge it by the frame's rays, not the top level's line (2% of the
	 * rays' 4 to 9 ms is more than a refit saves). Read once, when the tracer is made: {@code -Daetheris.tlasRefit=false},
	 * or the dev remote's {@code prop aetheris.tlasRefit false} and ray tracing switched off and on, builds it in full
	 * every frame and without allowing updates, as before, to compare. Far terrain's own top level (farTopLevel) has a
	 * switch of its own (farRefits).
	 */
	private final Refits worldRefits = new Refits(Boolean.parseBoolean(System.getProperty("aetheris.tlasRefit", "true")), FULL_BUILD_EVERY, tlasKeep);
	/** At the most, how many frames in a row a structure is refitted before it is built in full again. */
	static final int FULL_BUILD_EVERY = 60;
	/** The flags the main top-level structure is built with: worldBuildFlags, allowing updates when it may be refitted. */
	private final int worldFlags = worldBuildFlags | (worldRefits.on() ? VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR : 0);
	/**
	 * Whether far terrain's own top-level structure (farTopLevel) may be refitted (the plan of 2026-12-09 in docs/analysis,
	 * section 4 item 2), as the main one is: in update mode from itself while the same patches are in the same slots and
	 * as many are placed (farLayout), so a refit meets what a full build meets; in full when a patch is added, dropped or
	 * put in another order, and at least every FULL_BUILD_EVERY frames. Kept as it is where nothing it is built
	 * from has changed (tlasKeep; farInputs). It is then built allowing updates, which may make far terrain's rays a little
	 * slower: judge it by the far rays' line, not the top level's. Read once, when the tracer is made: {@code
	 * -Daetheris.farTlasRefit=false}, or the dev remote's {@code prop aetheris.farTlasRefit false} and ray tracing switched
	 * off and on, builds it in full every frame and without allowing updates, as before, to compare.
	 */
	private final Refits farRefits = new Refits(Boolean.parseBoolean(System.getProperty("aetheris.farTlasRefit", "true")), FULL_BUILD_EVERY, tlasKeep);
	/** The flags far terrain's own top-level structure is built with: worldBuildFlags, allowing updates when it may be refitted. */
	private final int farFlags = worldBuildFlags | (farRefits.on() ? VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR : 0);
	/**
	 * What is where in far terrain's own top-level structure, and what it is built from, as farRefits is told them
	 * (placeFar): how many patches are placed and far terrain's run's entries; the run's edits and the count of far
	 * terrain's builds.
	 */
	private final long[] farLayout = new long[2], farInputs = new long[2];
	/**
	 * What is where in this frame's main top-level structure, as worldRefits is told it (placeAll): how many instances,
	 * the sections' run's layout, far terrain's run's and how many of its patches are placed when they are in it, which
	 * of the three sets of shapes are placed, and the key of each moving structure placed, in order. The sections and far
	 * terrain's patches stay in their slots until one is made or let go of (PlacedRun.layout); the moving structures and
	 * the shapes are placed anew every frame, in the order the book has them, which these record.
	 */
	private long[] worldLayout = new long[64];
	private int worldLayoutLength;
	/**
	 * What this frame's main top-level structure is built from, as worldRefits is told it (placeAll; tlasKeep): the
	 * sections' run's edits, far terrain's when its patches are in the main one, the count of builds of the bottom-level
	 * structures it may place (nearBuilds, and farBuilds when far terrain is in it), and then the moving structures' and the
	 * shapes' instances themselves, eight numbers each, as they are copied into this frame's region. With the layout the
	 * same, these the same say every instance's bytes are the same, and every structure they place is as it was.
	 */
	private long[] worldInputs = new long[64];
	private int worldInputsLength;
	/**
	 * How many times a bottom-level structure has been built, refitted or compacted, recorded into a frame's commands: a
	 * section's, a moving structure's or a set of shapes' (near), or a patch of far terrain's (far). A top level holds a
	 * box round each instance worked out from its structure, so one placing a structure built again in place, at the same
	 * address (the shapes' always are), must be built or refitted again even with every instance's bytes the same.
	 */
	private long nearBuilds, farBuilds;
	/**
	 * Whether the entities', block entities' and Flywheel parts' structures may be refitted (review RT-A2): built in
	 * update mode from themselves when given anew with as many quads as at their last full build, which is most frames
	 * (the player and the creatures in view move, and are given again every frame), and in full otherwise, at least every
	 * {@link #FULL_BUILD_EVERY} times. They are then built allowing updates. Read once, when the tracer is made:
	 * {@code -Daetheris.shapesRefit=false} builds them in full every time and without allowing updates, as before.
	 */
	private final boolean shapesRefit = Boolean.parseBoolean(System.getProperty("aetheris.shapesRefit", "true"));

	private VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry, int flags) {
		return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
			.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
			.flags(flags)
			.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
			.pGeometries(geometry)
			.geometryCount(1);
	}

	/**
	 * Where the shapes' structures are built (Shapes.build): the sections' build scratch when it is large enough, or else one
	 * buffer shared by the three sets. Their builds are one after another in the frame's commands, after the sections',
	 * each followed by a barrier, so one scratch serves them all; each set had one of its own, sized for 60,000 quads.
	 */
	private long shapesScratchAddress, shapesScratchBytes;
	private Buffer shapesScratch;

	/** Makes sure the shapes' scratch holds a build that needs {@code needed} bytes (while the tracer is made, nothing in flight). */
	private void shapesScratchFor(long needed) {
		if (needed <= shapesScratchBytes)
			return;
		if (needed <= SCRATCH_BYTES) {
			shapesScratchAddress = scratchAddress;
			shapesScratchBytes = SCRATCH_BYTES;
			return;
		}
		if (shapesScratch != null)
			giveBack(shapesScratch);
		shapesScratch = buffer("traced light: shapes' build scratch", needed + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
		shapesScratchAddress = shapesScratch.deviceAddress() + 255 & ~255L;
		shapesScratchBytes = needed;
	}

	/**
	 * Whether the entities', block entities' and Flywheel parts' structures are split by cells of the world (the plan of
	 * 2026-12-09 in docs/analysis, section 4 item 3): each set's quads put in order by the 16-block cell their first corner
	 * is in (ShapeCells), and each cell's quads a structure and an instance of their own, built again only where the cell's
	 * corners are not those it was built from. With one structure a set, boxed round everything within 256 blocks, every
	 * sun or lamp ray that starts anywhere in that ball went down into all three; tight boxes let the top level pass them
	 * by. The same vertices, wound the same way, under the same transform, mask and flags; each instance's table entry is a
	 * set of shapes' and points at its own quads' looks; the lamps' keeping is given the whole set as before. Read once,
	 * when the tracer is made: {@code -Daetheris.shapeCells=false}, or the dev remote's {@code prop aetheris.shapeCells
	 * false} and ray tracing switched off and on, keeps one structure a set, as before, to compare.
	 */
	private final boolean shapeCells = Boolean.parseBoolean(System.getProperty("aetheris.shapeCells", "true"));
	/**
	 * Where the cells' structures are (shapeCells): blocks large enough for any one of them (made with the shapes, in the
	 * constructor), those that empty out given back but one; null with the switch off.
	 */
	private Slab pieceStructures;
	/**
	 * How large a cell's structure, its build scratch and its refit scratch are, for each number of quads it is made with
	 * room for (pieceRoom: powers of two, or a set's most): asked of the card once each.
	 */
	private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]> pieceSizes = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
	/** The most bytes a cell's structure may take: that of a set's most quads. */
	private long largestPiece;
	/** A cell's structure let go of, and the frame it was let go of in: destroyed once no frame in flight can be using it. */
	private record RetiredPiece(AccelerationStructure structure, int block, long offset, long bytes, int frame) {}
	private final ArrayDeque<RetiredPiece> retiredPieces = new ArrayDeque<>();
	/** How many cells' structures are built in one call (each with its own stretch of the shapes' scratch). */
	private static final int PIECES_A_CALL = 32;

	/** One cell's quads of a set of shapes, in a structure of their own (shapeCells). */
	private static final class Piece {
		final long key;
		/** Where its quads are in the set's order by cells, as last put in order, and how many. */
		int first, quads;
		/** How many quads its structure has room for, and where the structure is in pieceStructures. */
		int room, block;
		long offset, bytes;
		AccelerationStructure structure;
		long address;
		/** Whether its next build may be a refit (what is where is told by how many quads it has). */
		final Refits refits;
		/** The putting in order it was last found in. */
		long seen;

		Piece(long key, boolean refit) {
			this.key = key;
			refits = new Refits(refit, FULL_BUILD_EVERY);
		}
	}

	/**
	 * How many quads a cell's structure is made with room for, to hold {@code quads}: the next power of two from 64, no
	 * more than {@code most}. A structure built for that many holds any build of fewer (the card's sizes are for at most
	 * so many), so a cell that grows a little is built again in place.
	 */
	static int pieceRoom(int quads, int most) {
		return Math.min(Math.max(Integer.highestOneBit(Math.max(quads, 64) - 1) << 1, 64), most);
	}

	/**
	 * The most cells each of {@code sets} sets of shapes may be put in, with {@code spare} instances of the top level that
	 * nothing else would use (buildShapes): a share each, no more than ShapeCells.MOST_CELLS, and never less than one.
	 */
	static int cellRoom(int spare, int sets) {
		return Math.min(Math.max(spare / sets, 1), ShapeCells.MOST_CELLS);
	}

	/** Whether a cell's structure with room for {@code room} quads is to be made again for {@code quads}: too small, or four times too large. */
	static boolean pieceRemade(int room, int quads, int most) {
		return room < quads || room > 4 * pieceRoom(quads, most);
	}

	/** A cell's structure let go of: destroyed FRAMES frames on (frameBegins), when no frame in flight can be using it. */
	private void retire(Piece piece) {
		if (piece.structure != null)
			retiredPieces.add(new RetiredPiece(piece.structure, piece.block, piece.offset, piece.bytes, frame));
		piece.structure = null;
		piece.address = 0;
	}

	/**
	 * Shapes given as bare corners (setEntities, setBlockEntities): one bottom-level structure, built again whenever they
	 * are given anew, from a region of GPU memory for each frame in flight; placed where they were taken relative to where
	 * the camera is now, in a bit of the mask of their own. Rays that only ask whether the light is stopped meet them.
	 * Their vertices are positions and nothing more; how each quad looks, when it is given (terrain.ShapeLooks), is kept
	 * beside them and copied each frame into that frame's region of a buffer the ray shader reads by address, which their
	 * table entry gives: mirrored rays meet them by it (meet in the shader). Bounced light passes them by.
	 * <p>
	 * Given anew with as many quads as when last built, they are refitted rather than built in full (review RT-A2:
	 * shapesRefit), but every {@link #FULL_BUILD_EVERY}th time.
	 * <p>
	 * Split by cells (shapeCells), the one structure is one a cell instead (Piece), each refitted or built in full by the
	 * same rule, and only where its cell's corners have changed.
	 */
	private final class Shapes {
		final int mask;
		/** The most quads they may have (MOST_SHAPE_QUADS, or fewer for the block entities drawn lately: MOST_DRAWN_QUADS). */
		final int mostQuads;
		/**
		 * Whether, given anew, they are built again only if their corners, their place or their bit of the mask are not what
		 * they were last given (the block entities in two sets, setBlockEntities): their corners are then compared with those
		 * last given, which {@link #spare} holds for the time.
		 */
		final boolean keepsSame;
		/** Whether this build may be a refit of the last (Refits: what is where is told by how many quads there are). */
		final Refits refits = new Refits(shapesRefit, FULL_BUILD_EVERY);
		final long[] layout = new long[1];
		/** How each quad looks, as last given, until they are built: and whether any were given with them. */
		final long lookScratch;
		final Buffer looks;
		final long looksAt, looksAddress;
		boolean looksGiven, looksBuilt;
		/** Where this frame's rays find the looks (in this frame's region: shareLooks), 0 for none. */
		long looksThisFrame;
		/** The bit of the mask they were last given in, and the one they are built in: their own, or MASK_MIRRORED_ONLY. */
		int maskGiven, maskBuilt;
		/** Whether every face stops a ray whichever way it is wound, or only as the terrain's faces do (see the constructor). */
		final boolean twoSided;
		/** Their corners as last given, in ordinary memory, until they are built; and where the next are put first, where they keep the same. */
		long scratch, spare;
		/** Their one structure and its memory; null where they are split by cells (cells). */
		final Buffer vertices, storage;
		final AccelerationStructure structure;
		final long verticesAt, verticesAddress, structureAddress;
		int quads, quadsBuilt;
		/** The frame region their corners were last built from, where they stay until they are built again. */
		int builtSlot;
		boolean changed;
		double anchorX, anchorY, anchorZ;
		/** How many times they were given anew as they were, and not built again (keepsSame), since this was last asked. */
		int givenSame;
		/**
		 * Whether they are split by cells (shapeCells): their quads put in order by cells (ShapeCells), that order being the
		 * one in their frame regions and their looks, and each cell a structure and an instance of its own (Piece).
		 */
		final boolean cells;
		final String label;
		final ShapeCells bucketing;
		/** Their corners in the cells' order as last put in order, and as put in order the time before (to compare each cell with). */
		long ordered, lastOrdered;
		/** Each cell's structure, by its key; and this frame's, in the cells' order, which is the order they are placed in. */
		final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Piece> pieces;
		Piece[] placedPieces = new Piece[0];
		int pieceCount;
		long bucketings;
		/** Since this was last asked (refitStats): cells' structures built in full, refitted, and left as they were though the set was put in order again. */
		int piecesFull, piecesRefit, piecesKept;
		/** The most cells they may be put in this frame (cellRoom in buildShapes): one where the top level has no room to spare. */
		int cellRoom = ShapeCells.MOST_CELLS;

		/**
		 * @param twoSided whether every face stops every ray, whichever way it is wound. If not, rays that leave by the
		 *                 backs of faces (a lamp's, which start inside its own fitting) pass them, as they pass the
		 *                 terrain's: a lamp whose head a block entity renderer draws then still gives its light, where with
		 *                 every face counted its own head stopped all of it. Rays from the sun count every face either way.
		 */
		Shapes(String label, int mask, boolean twoSided) {
			this(label, mask, twoSided, MOST_SHAPE_QUADS, false, false);
		}

		/**
		 * @param mostQuads the most quads they may have
		 * @param keepsSame whether given anew as they were they are not built again (see {@link #keepsSame})
		 * @param cells     whether they are split by cells (see {@link #cells})
		 */
		Shapes(String label, int mask, boolean twoSided, int mostQuads, boolean keepsSame, boolean cells) {
			this.mask = mask;
			this.twoSided = twoSided;
			this.mostQuads = mostQuads;
			this.keepsSame = keepsSame;
			this.cells = cells;
			this.label = label;
			long bytes = (long) mostQuads * 4 * SHAPE_VERTEX_BYTES;
			scratch = MemoryUtil.nmemAlloc(bytes);
			spare = keepsSame ? MemoryUtil.nmemAlloc(bytes) : 0;
			lookScratch = MemoryUtil.nmemAlloc((long) mostQuads * ShapeLooks.BYTES);
			bucketing = cells ? new ShapeCells() : null;
			pieces = cells ? new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>() : null;
			ordered = cells ? MemoryUtil.nmemAlloc(bytes) : 0;
			lastOrdered = cells ? MemoryUtil.nmemAlloc(bytes) : 0;
			// (read by the lamps' keeping too, by address: LampKeeping marks the shapes' quads in its grid)
			vertices = buffer("traced light: " + label + " corners", bytes * FRAMES, USE_BUILD_INPUT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
			verticesAt = vertices.mappedAddress();
			verticesAddress = vertices.deviceAddress();
			looks = buffer("traced light: " + label + " looks", (long) mostQuads * ShapeLooks.BYTES * FRAMES,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, true);
			looksAt = looks.mappedAddress();
			looksAddress = looks.deviceAddress();
			maskGiven = maskBuilt = mask;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = buildInfo(stack, geometry(stack, 0, mostQuads));
				VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
				vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(mostQuads * 2), sizes);
				// (a refit's scratch as well as a full build's: a cell's, for no more quads, needs no more)
				shapesScratchFor(Math.max(sizes.buildScratchSize(), sizes.updateScratchSize()));
				if (cells) {
					// (their cells' structures are made as they come, in pieceStructures, whose blocks hold the largest: the sizes
					// for every room a cell's structure may be made with asked of the card now, and the scratch made to hold any)
					for (int room = 64; room <= mostQuads; room = room < mostQuads ? Math.min(room * 2, mostQuads) : room + 1) {
						if (pieceSizes.containsKey(room))
							continue;
						VkAccelerationStructureBuildSizesInfoKHR piece = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
						vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, buildInfo(stack, geometry(stack, 0, room)).get(0),
							stack.ints(room * 2), piece);
						pieceSizes.put(room, new long[] {piece.accelerationStructureSize(), piece.buildScratchSize(), piece.updateScratchSize()});
						largestPiece = Math.max(largestPiece, piece.accelerationStructureSize());
						shapesScratchFor(Math.max(piece.buildScratchSize(), piece.updateScratchSize()));
					}
					storage = null;
					structure = null;
					structureAddress = 0;
				} else {
					storage = buffer("traced light: " + label + " structure", sizes.accelerationStructureSize(),
						VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
					structure = vulkan.createAccelerationStructure("traced light: " + label + " structure", storage, 0, sizes.accelerationStructureSize(), false);
					structureAddress = structure.address();
				}
			}
		}

		/** The flags their structures are built with: for a fast build, allowing refits where they may be refitted. */
		private int buildFlags() {
			return VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR | (refits.on() ? VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR : 0);
		}

		private VkAccelerationStructureGeometryKHR.Buffer geometry(MemoryStack stack, int slot, int quadCount) {
			VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
				.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
				.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
			geometry.geometry().triangles().sType$Default()
				.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
				.vertexStride(SHAPE_VERTEX_BYTES)
				.maxVertex(Math.max(quadCount * 4 - 1, 0))
				.indexType(VK_INDEX_TYPE_UINT32);
			geometry.geometry().triangles().vertexData().deviceAddress(verticesAddress + (long) slot * mostQuads * 4 * SHAPE_VERTEX_BYTES);
			geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
			return geometry;
		}

		private VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry) {
			return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
				.flags(buildFlags())
				.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
				.pGeometries(geometry)
				.geometryCount(1);
		}

		void set(ByteBuffer corners, int quadCount, double x, double y, double z) {
			set(corners, null, quadCount, mask, x, y, z);
		}

		/**
		 * @param given how each quad looks (terrain.ShapeLooks), null for not known
		 * @param inMask the bit of the mask they are to be in: their own, or MASK_MIRRORED_ONLY to be seen in mirrors alone
		 */
		void set(ByteBuffer corners, ByteBuffer given, int quadCount, int inMask, double x, double y, double z) {
			quads = corners == null ? 0 : Math.min(Math.max(quadCount, 0), mostQuads);
			if (quads > 0)
				MemoryUtil.memCopy(MemoryUtil.memAddress(corners), scratch, (long) quads * 4 * SHAPE_VERTEX_BYTES);
			looksGiven = given != null && quads > 0;
			if (looksGiven)
				MemoryUtil.memCopy(MemoryUtil.memAddress(given), lookScratch, (long) quads * ShapeLooks.BYTES);
			maskGiven = inMask;
			anchorX = x;
			anchorY = y;
			anchorZ = z;
			changed = true;
		}

		/**
		 * Given anew as those of {@code quadCount} quads at {@code cornersFrom} (and their looks at {@code looksFrom}, 0 for
		 * none) that are in the runs ({@code inside}) or not in them (ShapeRuns), in order. Only where they keep the same
		 * ({@link #keepsSame}): built again only if their corners, their place or their bit of the mask are not what they
		 * were last given; their looks are taken either way, being copied for the rays every frame (shareLooks).
		 *
		 * @param runs as ShapeRuns.apart wrote them, within the quads there are and within the room of the set that takes
		 *             the runs; the quads given here are no more than this set's room
		 */
		void setRuns(long cornersFrom, long looksFrom, int quadCount, int[] runs, int runCount, boolean inside, int inMask, double x, double y, double z) {
			int given = quadCount == 0 ? 0 : ShapeRuns.gather(cornersFrom, quadCount, 4 * SHAPE_VERTEX_BYTES, runs, runCount, inside, spare);
			boolean same = given == quads && inMask == maskGiven && x == anchorX && y == anchorY && z == anchorZ
				&& ShapeRuns.same(spare, scratch, (long) given * 4 * SHAPE_VERTEX_BYTES);
			long was = scratch;
			scratch = spare;
			spare = was;
			quads = given;
			looksGiven = looksFrom != 0 && quads > 0;
			if (looksGiven)
				ShapeRuns.gather(looksFrom, quadCount, ShapeLooks.BYTES, runs, runCount, inside, lookScratch);
			maskGiven = inMask;
			anchorX = x;
			anchorY = y;
			anchorZ = z;
			if (same)
				givenSame++;
			else
				changed = true;
		}

		/**
		 * Where they are split by cells: the most cells they may be in this frame. With more than that now, they are put in
		 * order again from the corners last given (the same quads), in fewer and larger cells, or one.
		 */
		void cellRoom(int most) {
			cellRoom = most;
			if (cells && pieceCount > most)
				changed = true;
		}

		/** Builds the structure again from what was last given, if they have been given anew since it was last built. */
		void build(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
			if (!changed) {
				// (given as they were since, where they keep the same: their looks are the last given, the quads the same)
				looksBuilt = looksGiven;
				return;
			}
			changed = false;
			quadsBuilt = quads;
			looksBuilt = looksGiven;
			maskBuilt = maskGiven;
			if (cells) {
				buildCells(commandBuffer, stack, slot);
				return;
			}
			if (quads == 0) {
				// (not built, and not placed: whatever comes next is built in full)
				refits.forget();
				return;
			}
			MemoryUtil.memCopy(scratch, verticesAt + (long) slot * mostQuads * 4 * SHAPE_VERTEX_BYTES, (long) quads * 4 * SHAPE_VERTEX_BYTES);
			builtSlot = slot;
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = buildInfo(stack, geometry(stack, slot, quads));
			// As many quads as at the last full build: a refit, from the structure as the last frame left it (in place, that
			// frame having finished with it) to the corners in this frame's region. The quads are given in the same order
			// each time (a creature's, then the next's), so each triangle is mostly the same thing's as before.
			layout[0] = quads;
			if (refits.mayRefit(layout, 1))
				build.get(0).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR).srcAccelerationStructure(structure.handle());
			build.get(0).dstAccelerationStructure(structure.handle());
			build.get(0).scratchData().deviceAddress(shapesScratchAddress);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(quads * 2);
			vkCmdBuildAccelerationStructuresKHR(commandBuffer, build, stack.pointers(range.address()));
			// (built again in place: the top level's box round it is out of date, tlasKeep)
			nearBuilds++;
			// (and the next set's build, which writes the same scratch, waits for this one's writing of it)
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR),
				null, null);
		}

		/**
		 * Split by cells (cells): the quads put in order by cells (ShapeCells), that order copied whole into this frame's
		 * region (where the builds read it, and the lamps' keeping after), and each cell's structure built again where the
		 * cell's corners are not those its structure was built from, the rest left as they are: a structure holds no
		 * reference to the vertices it was built from, and its quads in the region are the same bytes. A cell no longer
		 * there has its structure let go of; one that does not fit its structure, or rattles about in one far too large, is
		 * given another (retire). The builds go a few dozen to a call, each with a stretch of the shapes' scratch of its own,
		 * and the next call, which may use the same stretches, waits for the one before.
		 */
		private void buildCells(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
			bucketings++;
			bucketing.bucket(scratch, quads, cellRoom);
			bucketing.gather(scratch, ordered, ShapeCells.QUAD_BYTES);
			long region = (long) slot * mostQuads * 4 * SHAPE_VERTEX_BYTES;
			if (quads > 0)
				MemoryUtil.memCopy(ordered, verticesAt + region, (long) quads * ShapeCells.QUAD_BYTES);
			builtSlot = slot;
			int cellCount = bucketing.cells;
			if (placedPieces.length < cellCount)
				placedPieces = new Piece[Math.max(cellCount, placedPieces.length * 2)];
			int[] building = new int[cellCount];
			int toBuild = 0;
			for (int cell = 0; cell < cellCount; cell++) {
				long key = bucketing.keys[cell];
				int first = bucketing.firsts[cell], count = bucketing.quads[cell];
				Piece piece = pieces.get(key);
				// (the very bytes its structure was built from, at its place in the last order: left as it is)
				boolean same = piece != null && piece.structure != null && piece.quads == count
					&& ShapeRuns.same(lastOrdered + (long) piece.first * ShapeCells.QUAD_BYTES, ordered + (long) first * ShapeCells.QUAD_BYTES, (long) count * ShapeCells.QUAD_BYTES);
				if (piece == null) {
					piece = new Piece(key, refits.on());
					pieces.put(key, piece);
				}
				piece.first = first;
				piece.quads = count;
				piece.seen = bucketings;
				placedPieces[cell] = piece;
				if (same)
					piecesKept++;
				else
					building[toBuild++] = cell;
			}
			for (int i = cellCount; i < pieceCount; i++)
				placedPieces[i] = null;
			pieceCount = cellCount;
			// (cells no longer there: their structures let go of)
			for (var each = pieces.values().iterator(); each.hasNext();) {
				Piece piece = each.next();
				if (piece.seen != bucketings) {
					retire(piece);
					each.remove();
				}
			}
			long was = lastOrdered;
			lastOrdered = ordered;
			ordered = was;
			if (toBuild == 0)
				return;
			try (MemoryStack inner = stack.push()) {
				VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(PIECES_A_CALL, inner);
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(PIECES_A_CALL, inner);
				VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(PIECES_A_CALL, inner);
				PointerBuffer rangePointers = inner.mallocPointer(PIECES_A_CALL);
				int inCall = 0;
				long scratchUsed = 0;
				for (int i = 0; i < toBuild; i++) {
					Piece piece = placedPieces[building[i]];
					if (piece.structure == null || pieceRemade(piece.room, piece.quads, mostQuads)) {
						retire(piece);
						piece.room = pieceRoom(piece.quads, mostQuads);
						long[] sizes = pieceSizes.get(piece.room);
						long[] at = pieceStructures.allocate(sizes[0]);
						piece.block = (int) at[0];
						piece.offset = at[1];
						piece.bytes = sizes[0];
						piece.structure = vulkan.createAccelerationStructure("traced light: a cell of " + label, pieceStructures.block(piece.block), piece.offset, piece.bytes,
							false);
						piece.address = piece.structure.address();
						// (a structure made anew is built in full)
						piece.refits.forget();
					}
					layout[0] = piece.quads;
					boolean refit = piece.refits.mayRefit(layout, 1);
					long[] sizes = pieceSizes.get(piece.room);
					long need = (refit ? sizes[2] : sizes[1]) + 255 & ~255L;
					if (inCall == PIECES_A_CALL || inCall > 0 && scratchUsed + need > shapesScratchBytes) {
						buildPieces(commandBuffer, inner, infos, rangePointers, inCall);
						inCall = 0;
						scratchUsed = 0;
					}
					VkAccelerationStructureGeometryKHR geometry = geometries.get(inCall).sType$Default()
						.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
						.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
					geometry.geometry().triangles().sType$Default()
						.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
						.vertexStride(SHAPE_VERTEX_BYTES)
						.maxVertex(piece.quads * 4 - 1)
						.indexType(VK_INDEX_TYPE_UINT32);
					geometry.geometry().triangles().vertexData().deviceAddress(verticesAddress + region + (long) piece.first * ShapeCells.QUAD_BYTES);
					geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
					VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(inCall).sType$Default()
						.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
						.flags(buildFlags())
						.mode(refit ? VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR : VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
						.srcAccelerationStructure(refit ? piece.structure.handle() : VK_NULL_HANDLE)
						.dstAccelerationStructure(piece.structure.handle())
						.pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(inCall), 1))
						.geometryCount(1);
					info.scratchData().deviceAddress(shapesScratchAddress + scratchUsed);
					ranges.get(inCall).primitiveCount(piece.quads * 2).primitiveOffset(0).firstVertex(0).transformOffset(0);
					rangePointers.put(inCall, ranges.address(inCall));
					inCall++;
					scratchUsed += need;
					if (refit)
						piecesRefit++;
					else
						piecesFull++;
					// (built again in place, or another: the top level's box round it is out of date, tlasKeep)
					nearBuilds++;
				}
				buildPieces(commandBuffer, inner, infos, rangePointers, inCall);
			}
		}

		/** Records one call of cells' builds, and has what comes after (the next call, the next set, the top level) wait for it. */
		private void buildPieces(VkCommandBuffer commandBuffer, MemoryStack stack, VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos, PointerBuffer rangePointers,
			int count) {
			if (count == 0)
				return;
			vkCmdBuildAccelerationStructuresKHR(commandBuffer, VkAccelerationStructureBuildGeometryInfoKHR.create(infos.address(), count),
				MemoryUtil.memPointerBuffer(rangePointers.address(), count));
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR),
				null, null);
		}

		/** Whether they have a structure to be placed this frame (asked once they have been built for it: see trace). */
		boolean placeable() {
			return cells ? pieceCount > 0 : quadsBuilt > 0;
		}

		/** How many instances they take this frame: one, or one a cell where they are split by cells; none with nothing built. */
		int instances() {
			return cells ? pieceCount : quadsBuilt > 0 ? 1 : 0;
		}

		/**
		 * As the lamps' keeping reads them (LampKeeping.ShapeSet): where the corners they were last built from are, how many
		 * quads, where they are anchored, whether they stop lamps' light (not when given to be seen in mirrors alone), and
		 * whether they are the creatures or Flywheel's parts (LMP19: these do not cast a light's shadow near it).
		 */
		LampKeeping.ShapeSet forLamps() {
			return new LampKeeping.ShapeSet(verticesAddress + (long) builtSlot * mostQuads * 4 * SHAPE_VERTEX_BYTES, quadsBuilt, anchorX, anchorY, anchorZ,
				maskBuilt != MASK_MIRRORED_ONLY, maskBuilt == MASK_ENTITIES, maskBuilt == MASK_PARTS);
		}

		/**
		 * Copies how the quads built look into this frame's region, where this frame's rays read it: every frame, not only
		 * when they are given anew, because a region is written again only once the frame that last used it is done, and
		 * looks left standing in one region would be overwritten while a later frame still read them. A few hundred
		 * kilobytes at the very most (60,000 quads of eight bytes).
		 */
		void shareLooks(int slot) {
			looksThisFrame = 0;
			if (quadsBuilt == 0 || !looksBuilt)
				return;
			long region = (long) slot * mostQuads * ShapeLooks.BYTES;
			// (split by cells, in the cells' order, as the corners are: the quads given since, if any, are the same quads)
			if (cells)
				bucketing.gather(lookScratch, looksAt + region, ShapeLooks.BYTES);
			else
				MemoryUtil.memCopy(lookScratch, looksAt + region, (long) quadsBuilt * ShapeLooks.BYTES);
			looksThisFrame = looksAddress + region;
		}

		/**
		 * Puts them in this frame's top-level structure as instance {@code count}, with their entry in the table beside
		 * them: marked as shapes (SHAPE_ENTRY), and where this frame's rays find how they look (0 where that is not known).
		 * Rays that ask only whether the light is stopped never read it: their geometry is opaque and never asked about.
		 * <p>
		 * Split by cells, each cell is an instance, from {@code count} on in the cells' order, under the same transform,
		 * mask and flags, its entry pointing at its own quads' looks (a ray's primitive is counted from the cell's first
		 * quad); and what is where in the top level (worldLayout) is told how many there are and which cells.
		 *
		 * @return how many instances they were put in
		 */
		int place(VkAccelerationStructureInstanceKHR.Buffer placed, int count, double cameraX, double cameraY, double cameraZ) {
			if (!cells) {
				if (quadsBuilt == 0 || count >= MOST_INSTANCES)
					return 0;
				placeOne(placed, count, looksThisFrame, structureAddress, cameraX, cameraY, cameraZ);
				return 1;
			}
			int n = 0;
			for (; n < pieceCount && count + n < MOST_INSTANCES; n++) {
				Piece piece = placedPieces[n];
				placeOne(placed, count + n, looksThisFrame == 0 ? 0 : looksThisFrame + (long) piece.first * ShapeLooks.BYTES, piece.address, cameraX, cameraY, cameraZ);
			}
			layoutPut(n);
			for (int i = 0; i < n; i++)
				layoutPut(placedPieces[i].key);
			return n;
		}

		private void placeOne(VkAccelerationStructureInstanceKHR.Buffer placed, int count, long looksAt, long reference, double cameraX, double cameraY, double cameraZ) {
			shapeEntry(tableScratch + (long) count * TABLE_ENTRY_BYTES, looksAt);
			VkAccelerationStructureInstanceKHR instance = placed.get(count);
			MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
			instance.transform()
				.matrix(0, 1).matrix(3, (float) (anchorX - cameraX))
				.matrix(5, 1).matrix(7, (float) (anchorY - cameraY))
				.matrix(10, 1).matrix(11, (float) (anchorZ - cameraZ));
			instance.instanceCustomIndex(count).mask(maskBuilt).flags(twoSided ? VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR : 0).accelerationStructureReference(reference);
		}

		/** How many bytes of pieceStructures their cells' structures take. */
		long piecesHeld() {
			long held = 0;
			if (cells)
				for (Piece piece : pieces.values())
					if (piece.structure != null)
						held += piece.bytes + 255 & ~255L;
			return held;
		}

		void close() {
			// (the buffers are closed with the rest of the tracer's, pieceStructures' blocks too)
			if (structure != null)
				structure.close();
			if (cells) {
				for (Piece piece : pieces.values())
					if (piece.structure != null)
						piece.structure.close();
				pieces.clear();
				MemoryUtil.nmemFree(ordered);
				MemoryUtil.nmemFree(lastOrdered);
			}
			MemoryUtil.nmemFree(scratch);
			if (spare != 0)
				MemoryUtil.nmemFree(spare);
			MemoryUtil.nmemFree(lookScratch);
		}
	}

	void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			entities.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	void setBlockEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		setBlockEntities(corners, null, quadCount, null, 0, anchorX, anchorY, anchorZ);
	}

	void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			parts.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	void setEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, boolean castShadows, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			entities.set(corners, looks, quadCount, castShadows ? MASK_ENTITIES : MASK_MIRRORED_ONLY, anchorX, anchorY, anchorZ);
	}

	void setBlockEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		setBlockEntities(corners, looks, quadCount, null, 0, anchorX, anchorY, anchorZ);
	}

	/**
	 * The block entities, with the runs of those drawn otherwise lately (SunTracer.setBlockEntities): where they are kept
	 * apart (blockEntitiesSplit), the quads in those runs go to the one structure and the rest to the other, each in the
	 * order given, and each structure is built again only where what it holds is not what it held (Shapes.setRuns).
	 * Otherwise all of them go to the one structure, as before, and the runs are not read.
	 */
	void setBlockEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, int[] runs, int runCount, double anchorX, double anchorY, double anchorZ) {
		if (closed)
			return;
		if (blockEntitiesDrawn == null) {
			if (looks == null)
				blockEntities.set(corners, quadCount, anchorX, anchorY, anchorZ);
			else
				blockEntities.set(corners, looks, quadCount, MASK_BLOCK_ENTITIES, anchorX, anchorY, anchorZ);
			return;
		}
		int count = corners == null ? 0 : Math.min(Math.max(quadCount, 0), MOST_SHAPE_QUADS);
		if (drawnRuns.length < runCount * 2)
			drawnRuns = new int[Math.max(runCount * 2, drawnRuns.length * 2)];
		int apart = ShapeRuns.apart(runs, runCount, count, MOST_DRAWN_QUADS, drawnRuns);
		long from = count == 0 ? 0 : MemoryUtil.memAddress(corners), looksFrom = count == 0 || looks == null ? 0 : MemoryUtil.memAddress(looks);
		blockEntities.setRuns(from, looksFrom, count, drawnRuns, apart, false, MASK_BLOCK_ENTITIES, anchorX, anchorY, anchorZ);
		blockEntitiesDrawn.setRuns(from, looksFrom, count, drawnRuns, apart, true, MASK_BLOCK_ENTITIES, anchorX, anchorY, anchorZ);
	}

	void setParts(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			parts.set(corners, looks, quadCount, MASK_PARTS, anchorX, anchorY, anchorZ);
	}

	/** Whether the parts found spinning fast are taken apart (LMP20: made with -Daetheris.blurredSpinners). */
	boolean takesSpinners() {
		return fastParts != null;
	}

	/** The parts found spinning fast and their cylinders, as SunTracer.setSpinners takes them (only where takesSpinners). */
	void setSpinners(ByteBuffer corners, ByteBuffer looks, int quadCount, ByteBuffer proxies, int count, double anchorX, double anchorY, double anchorZ) {
		if (closed || fastParts == null)
			return;
		fastParts.set(corners, looks, quadCount, MASK_MIRRORED_ONLY, anchorX, anchorY, anchorZ);
		proxyCount = proxies == null ? 0 : Math.clamp(count, 0, SpinningParts.MOST_PROXIES);
		if (proxyCount > 0)
			proxies.duplicate().clear().order(proxies.order()).asFloatBuffer().get(0, proxiesGiven, 0, proxyCount * SpinningParts.PROXY_FLOATS);
		proxyAnchorX = anchorX;
		proxyAnchorY = anchorY;
		proxyAnchorZ = anchorZ;
	}

	/** Where this frame's region of the fast parts' cylinders is, for the ray shader (0 where they are not taken apart). */
	long spinnersAddress(int slot) {
		return spinnerProxies == null ? 0 : spinnerProxiesAddress + (long) slot * SpinningParts.MOST_PROXIES * SpinningParts.PROXY_BYTES;
	}

	/** How many cylinders were placed in this frame's region (placeAll). */
	int spinnersPlaced(int slot) {
		return proxiesPlaced[slot];
	}

	/**
	 * Puts the fast parts' cylinders in this frame's region, relative to the camera as everything placed is: their pivots
	 * moved from where they were given relative to, the rest as given.
	 */
	private void placeSpinners(int slot, double cameraX, double cameraY, double cameraZ) {
		if (spinnerProxies == null)
			return;
		long region = spinnerProxiesAt + (long) slot * SpinningParts.MOST_PROXIES * SpinningParts.PROXY_BYTES;
		float shiftX = (float) (proxyAnchorX - cameraX), shiftY = (float) (proxyAnchorY - cameraY), shiftZ = (float) (proxyAnchorZ - cameraZ);
		for (int i = 0; i < proxyCount; i++) {
			int from = i * SpinningParts.PROXY_FLOATS;
			long to = region + (long) i * SpinningParts.PROXY_BYTES;
			for (int k = 0; k < SpinningParts.PROXY_FLOATS; k++)
				MemoryUtil.memPutFloat(to + k * 4L, proxiesGiven[from + k] + (k == 4 ? shiftX : k == 5 ? shiftY : k == 6 ? shiftZ : 0));
		}
		proxiesPlaced[slot] = proxyCount;
	}

	GeometryArena.BufferSource meshBuffers() {
		return this::arenaBuffer;
	}

	/**
	 * A buffer for the geometry arena: memory allocated here, exported, and imported by OpenGL as one of the engine's
	 * own buffers. Should that fail, the device's own buffer, which OpenGL draws from as well but rays do not see: the
	 * sections in it cast nothing, which is said once in the log, and nothing else is the worse.
	 */
	private GpuBuffer arenaBuffer(String label, long bytes) {
		if (!closed) {
			try {
				VulkanDevice.SharedBuffer memory = vulkan.createSharedBuffer(new BufferDesc("traced light: " + label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH),
					USE_ARENA);
				ArenaBlock block = new ArenaBlock(memory, memory.deviceAddress());
				try {
					block.engine = Gl46Sharing.importEngineBuffer(gfx, label, memory.memoryHandle(), memory.memoryBytes(), bytes, MemoryCategory.MESH,
						() -> arenaBufferClosed(block));
				} catch (RuntimeException e) {
					destroyBlock(block);
					throw e;
				}
				arenaBlocks.put(block.engine, block);
				return block.engine;
			} catch (RuntimeException e) {
				if (!arenaFallbackLogged) {
					arenaFallbackLogged = true;
					LOGGER.warn("Traced shadows: a terrain buffer could not be shared with Vulkan; the sections in it cast no traced shadow. Logged once.", e);
				}
			}
		}
		return gfx.createBuffer(new BufferDesc(label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
	}

	/**
	 * OpenGL has let go of one of the arena's buffers. Its memory is freed when no frame still in the GPU's hands can be
	 * reading it: at once if there is none, else as many frames on as there may be frames in flight. (OpenGL's own use
	 * of it, in what it has been asked to draw, keeps OpenGL's share of the memory alive until it is done.)
	 */
	private void arenaBufferClosed(ArenaBlock block) {
		arenaBlocks.remove(block.engine);
		if (closed)
			return;
		if (noFrameInFlight.getAsBoolean()) {
			destroyBlock(block);
		} else {
			block.freedAtFrame = frame;
			retiredBlocks.add(block);
		}
	}

	/** Lets go of an arena buffer's memory on the Vulkan side, and of its Windows handle (VulkanDevice.createSharedBuffer). */
	private static void destroyBlock(ArenaBlock block) {
		block.memory.close();
	}

	/** Whether a blended quad colours light: not water, which is dealt with by itself, nor a portal. */
	static boolean tints(long first) {
		return (MemoryUtil.memGetByte(first + 19) & (TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_RIFT)) == 0;
	}

	/** How many of these blended quads colour light. */
	static int tintedQuads(long from, int quads) {
		int tinted = 0;
		for (int quad = 0; quad < quads; quad++)
			if (tints(from + (long) quad * 4 * VERTEX_BYTES))
				tinted++;
		return tinted;
	}

	/**
	 * Copies those of these blended quads that colour light to {@code to}: their vertices as they are, from the start of
	 * the mesh (mesh.TerrainVertex; the records that follow the vertices in the mesh are not wanted here).
	 */
	static void copyTinted(long from, int quads, long to) {
		for (int quad = 0; quad < quads; quad++) {
			long first = from + (long) quad * 4 * VERTEX_BYTES;
			if (tints(first)) {
				MemoryUtil.memCopy(first, to, 4L * VERTEX_BYTES);
				to += 4L * VERTEX_BYTES;
			}
		}
	}

	void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {
		if (closed)
			return;
		// The section's solid quads and those with holes are read where the arena has them. (Clear glass that joins up
		// with more of the same, which casts no frame lines, is among those with holes, and rays pass it there: see the
		// shader.) What is there is not changed until the section is stored again or released, and the renderer tells
		// of either before anything else can be put in its place.
		long meshAddress = 0;
		int solid = solidVertices / 4, holed = holedVertices / 4;
		ArenaBlock block = meshBuffer == null ? null : arenaBlocks.get(meshBuffer);
		if (block != null && solid + holed > 0) {
			meshAddress = block.address + meshOffset;
		} else {
			if (meshBuffer != null && solid + holed > 0 && !unsharedMeshLogged) {
				unsharedMeshLogged = true;
				LOGGER.warn("Traced shadows: a section's mesh is in a buffer not shared with Vulkan; it casts no traced shadow. Logged once.");
			}
			solid = holed = 0;
		}
		// Its stained glass is copied: the blended meshes are put in a new order as the camera moves.
		long blendedFrom = blended == null ? 0 : MemoryUtil.memAddress0(blended);
		int blendedQuads = blended == null ? 0 : blendedCount / 4, tinted = tintedQuads(blendedFrom, blendedQuads);
		int quads = solid + holed + tinted;
		sectionsVersion++;
		// (stored again, its structure stops being shown at once: StructureBook.inPlace)
		sectionsTouched.add(section);
		sectionChanged.accept(section);
		if (quads == 0 || quads > indexedQuads) {
			sections.release(section);
			return;
		}
		int bytes = tinted * 4 * VERTEX_BYTES;
		long bytesAt = bytes == 0 ? 0 : MemoryUtil.nmemAlloc(bytes);
		copyTinted(blendedFrom, blendedQuads, bytesAt);
		sections.store(section, new Source(meshAddress, solid, holed, tinted, bytesAt, bytes, false, 0));
	}

	void sectionReleased(long section) {
		if (closed)
			return;
		sectionsVersion++;
		sectionsTouched.add(section);
		sections.release(section);
		sectionChanged.accept(section);
	}

	void structureStored(long structure, ByteBuffer mesh, int vertexCount, ByteBuffer blended, int blendedCount) {
		if (closed)
			return;
		long from = mesh == null ? 0 : MemoryUtil.memAddress0(mesh);
		int given = mesh == null ? 0 : vertexCount / 4, holed = holedQuads(from, given);
		long blendedFrom = blended == null ? 0 : MemoryUtil.memAddress0(blended);
		int blendedQuads = blended == null ? 0 : blendedCount / 4, tinted = tintedQuads(blendedFrom, blendedQuads);
		int quads = given + tinted;
		if (quads == 0 || quads > indexedQuads) {
			moving.release(structure);
			return;
		}
		// copied as they are: the quads with no holes first, then those with, then the stained glass
		int bytes = quads * 4 * VERTEX_BYTES;
		long bytesAt = MemoryUtil.nmemAlloc(bytes);
		copyTinted(blendedFrom, blendedQuads, copyHoledLast(from, given, bytesAt));
		moving.store(structure, new Source(0, given - holed, holed, tinted, bytesAt, bytes, false, 0));
	}

	void farStored(long patch, ByteBuffer mesh, int quadCount, int level, long originX, long originZ) {
		if (closed)
			return;
		if (mesh == null || quadCount <= 0 || quadCount > indexedQuads) {
			farReleased(patch);
			return;
		}
		// (the vertices, which the build reads, and then the quads' records, which the rays read: FarRayMesh.records)
		int vertexBytes = quadCount * com.comedymonkey.aetheris.far.render.FarRayMesh.QUAD_BYTES;
		int recordBytes = quadCount * com.comedymonkey.aetheris.far.render.FarRayMesh.RECORD_BYTES;
		long bytesAt = MemoryUtil.nmemAlloc(vertexBytes + recordBytes);
		MemoryUtil.memCopy(MemoryUtil.memAddress0(mesh), bytesAt, vertexBytes);
		com.comedymonkey.aetheris.far.render.FarRayMesh.records(mesh, quadCount, MemoryUtil.memByteBuffer(bytesAt + vertexBytes, recordBytes));
		far.store(patch, new Source(0, quadCount, 0, 0, bytesAt, vertexBytes + recordBytes, true, recordBytes));
		far.place(patch, farPlacement(level, originX, originZ));
		farSize.put(patch, com.comedymonkey.aetheris.far.render.FarMesher.COLUMNS << level);
		farTouched.add(patch);
	}

	/**
	 * Where a patch of far terrain lies: its packed places (far.render.FarRayMesh, read as 0 to 1) scaled back into blocks
	 * of the world. As a placement whose turn is only a scale along each axis.
	 */
	static StructureBook.Placement farPlacement(int level, long originX, long originZ) {
		float across = 65535f / com.comedymonkey.aetheris.far.render.FarRayMesh.COLUMN_STEP * (1 << level);
		float up = 65535f / com.comedymonkey.aetheris.far.render.FarRayMesh.Y_STEP;
		return new StructureBook.Placement(new float[] {across, 0, 0, 0, up, 0, 0, 0, across}, originX, -com.comedymonkey.aetheris.far.FarTile.Y_BIAS, originZ);
	}

	void farShown(long patch, int how) {
		if (!closed && farHow.put(patch, how) != how)
			farTouched.add(patch);
	}

	void farReleased(long patch) {
		if (closed)
			return;
		far.release(patch);
		farHow.remove(patch);
		farSize.remove(patch);
		farTouched.add(patch);
	}

	void farCover(ByteBuffer cover, float coverBlocks, float clearBlocks, float topY) {
		if (closed)
			return;
		if (cover != null)
			MemoryUtil.memCopy(MemoryUtil.memAddress0(cover), farCover, Math.min(cover.capacity(), 2048));
		farCovered = cover != null;
		farCoverBlocks = coverBlocks;
		farClearBlocks = clearBlocks;
		farTopY = topY;
	}

	/** How many of these quads have holes (mesh.TerrainVertex.FLAG_CUTOUT on their first vertex). */
	static int holedQuads(long from, int quads) {
		int holed = 0;
		for (int quad = 0; quad < quads; quad++)
			if ((MemoryUtil.memGetByte(from + (long) quad * 4 * VERTEX_BYTES + 19) & TerrainVertex.FLAG_CUTOUT) != 0)
				holed++;
		return holed;
	}

	/**
	 * Copies these quads to {@code to} as they are, those with no holes first and then those with, each run in the order
	 * given: the order a structure's two geometries are built in.
	 *
	 * @return where the copy ends
	 */
	static long copyHoledLast(long from, int quads, long to) {
		for (int pass = 0; pass < 2; pass++)
			for (int quad = 0; quad < quads; quad++) {
				long first = from + (long) quad * 4 * VERTEX_BYTES;
				if (((MemoryUtil.memGetByte(first + 19) & TerrainVertex.FLAG_CUTOUT) != 0) == (pass == 1)) {
					MemoryUtil.memCopy(first, to, 4L * VERTEX_BYTES);
					to += 4L * VERTEX_BYTES;
				}
			}
		return to;
	}

	void structurePlaced(long structure, float[] rotation, double x, double y, double z) {
		if (!closed)
			moving.place(structure, new StructureBook.Placement(rotation, x, y, z));
	}

	void structureReleased(long structure) {
		if (!closed)
			moving.release(structure);
	}

	/** A structure that no frame in the GPU's hands can be using any more (terrain.StructureBook says when). */
	private void destroy(Held old) {
		if (old.structure != null) {
			old.structure.close();
			old.structureSlab.free(old.structureBlock, old.structureOffset, old.structureBytes);
		}
		if (old.copyBytes > 0)
			(old.far ? farVertices : vertices).free(old.copyBlock, old.copyOffset, old.copyBytes);
		if (old.recordBytes > 0)
			farRecords.free(old.recordBlock, old.recordOffset, old.recordBytes);
		// (a far patch's vertices may have been let go of already, in compact: nothing is freed twice)
		old.copyBytes = old.recordBytes = 0;
		if (old.micromaps != null) {
			micromapsLetGo(old.micromaps);
			old.micromaps = null;
		}
	}

	/**
	 * A frame begins (its number as TracedSun counts them; that frame slot's earlier work is finished on the GPU): what was
	 * let go of three frames ago is in no frame the GPU still has, and goes.
	 */
	void frameBegins(int frame) {
		this.frame = frame;
		// what was let go three frames ago is in no frame the GPU still has
		sections.frame(frame);
		moving.frame(frame);
		far.frame(frame);
		while (!retiredBlocks.isEmpty() && frame - retiredBlocks.peekFirst().freedAtFrame >= FRAMES)
			destroyBlock(retiredBlocks.pollFirst());
		while (!outsized.isEmpty() && frame - outsized.peekFirst().frame() >= FRAMES)
			giveBack(outsized.pollFirst().buffer());
		// (and the shapes' cells' structures let go of, and their room in pieceStructures: shapeCells)
		while (!retiredPieces.isEmpty() && frame - retiredPieces.peekFirst().frame() >= FRAMES) {
			RetiredPiece piece = retiredPieces.pollFirst();
			piece.structure().close();
			pieceStructures.free(piece.block(), piece.offset(), piece.bytes());
		}
		if (pieceStructures != null)
			pieceStructures.trim(1);
		// (blocks of structures that have emptied, as compacted copies take the first builds' places, go back to the card)
		builtStructures.trim(1);
		compactedStructures.trim(1);
		largeStructures.trim(0);
		farVertices.trim(1);
		farRecords.trim(1);
	}

	/** The sections', moving structures' and far terrain's books, as the lamps' keeping reads them (LampKeeping.record). */
	StructureBook<?, Held> sections() {
		return sections;
	}

	StructureBook<?, Held> moving() {
		return moving;
	}

	/** The geometry arena's buffers made here, which change hands with OpenGL with each frame's work. */
	Collection<GpuBuffer> arenaBuffers() {
		return arenaBlocks.keySet();
	}

	/** The top-level structure the frame's rays go through (the ray shader's binding 0). */
	AccelerationStructure world() {
		return world;
	}

	/**
	 * The top-level structure far terrain's three queries go through (the ray shader's binding 12): its own, or the main
	 * one when the patches are in that (farTopLevel).
	 */
	AccelerationStructure farWorld() {
		return farTopLevel ? farWorld : world;
	}

	/** The table of structures the ray shader reads (its binding 3), a region for each frame in flight. */
	Buffer table() {
		return table;
	}

	/** What far terrain's rays are told each frame (the ray shader's binding 10), a region for each frame in flight. */
	Buffer farFrames() {
		return farFrames;
	}

	/** Builds the shapes' structures given anew since they were last built, into this frame's region (Shapes.build). */
	void buildShapes(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
		if (shapeCells) {
			// Split by cells, the sets take no room in the top level that the sections, far terrain's patches and the moving
			// structures would have had with one instance a set: what they may take is shared between them, and where that is
			// less than one each they are one each, as they were. The books are as this frame places them (their builds are
			// recorded before this), and each is counted at the most it may place.
			int sets = blockEntitiesDrawn != null ? 4 : 3;
			int spare = MOST_INSTANCES - sections.builtCount() - moving.builtCount() - Math.max(far.builtCount(), farRun.count()) - (fastParts != null ? 1 : 0);
			int each = cellRoom(spare, sets);
			entities.cellRoom(each);
			blockEntities.cellRoom(each);
			if (blockEntitiesDrawn != null)
				blockEntitiesDrawn.cellRoom(each);
			parts.cellRoom(each);
		}
		entities.build(commandBuffer, stack, slot);
		blockEntities.build(commandBuffer, stack, slot);
		if (blockEntitiesDrawn != null)
			blockEntitiesDrawn.build(commandBuffer, stack, slot);
		parts.build(commandBuffer, stack, slot);
		if (fastParts != null)
			fastParts.build(commandBuffer, stack, slot);
		// (and how they look, where this frame's mirrored rays read it)
		entities.shareLooks(slot);
		blockEntities.shareLooks(slot);
		if (blockEntitiesDrawn != null)
			blockEntitiesDrawn.shareLooks(slot);
		parts.shareLooks(slot);
		if (fastParts != null)
			fastParts.shareLooks(slot);
	}

	/**
	 * The three sets of shapes as the lamps' keeping reads them (LampKeeping.ShapeSet): the block entities in two where
	 * they are kept apart (blockEntitiesSplit), the same quads at the same anchor, so every one is marked and hashed as
	 * before (a light's hash is a sum over its quads, whatever their order).
	 */
	List<LampKeeping.ShapeSet> shapeSets() {
		if (blockEntitiesDrawn != null)
			return List.of(entities.forLamps(), blockEntities.forLamps(), blockEntitiesDrawn.forLamps(), parts.forLamps());
		return List.of(entities.forLamps(), blockEntities.forLamps(), parts.forLamps());
	}

	/**
	 * Puts this frame's top-level structure together in this frame's region of the instances and the table.
	 *
	 * @return how many instances it has
	 */
	int placeAll(int slot, double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
		float cameraFractionY, float cameraFractionZ) {
		// The top-level structure: every section that has a structure, placed relative to the camera, far terrain's
		// patches, every moving structure that has been placed, and the shapes; and beside them, for each, where its
		// vertices are, for a ray that needs to know what it has met. The sections and far terrain's patches, which
		// seldom change, are kept from frame to frame (PlacedRun) and only what has changed since this frame's region
		// was last written is written there (RT25: all of them every frame took half a millisecond); the moving
		// structures and the shapes, a handful that move, are written every frame after them.
		long instancesRegion = instancesAt + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF,
			tableRegion = tableAt + (long) slot * MOST_INSTANCES * TABLE_ENTRY_BYTES;
		// At the limit, what has to give is the farthest sections. The entities, the block entities and Flywheel's parts
		// (one instance each) and the moving structures have their places first; the sections share what is left, and
		// if there are more of them than that, those farthest from the camera are left out (sectionsLeftOut); far
		// terrain's patches, nearest first, have whatever room the sections leave: at the limit they are farther than any
		// section, and go first. They used to be placed in the order of a hash map, the shapes last, so the entities' one
		// instance was the one that went. (Which comes first in the instance buffer has nothing to do with which has room.)
		// (one a cell where they are split by cells: shapeCells, which takes no room the rest would have had)
		int shapes = entities.instances() + blockEntities.instances() + (blockEntitiesDrawn != null ? blockEntitiesDrawn.instances() : 0) + parts.instances()
			+ (fastParts != null ? fastParts.instances() : 0);
		placeRoom = roomForSections(shapes, 0);
		int movingPlaced = Math.min(movingShown(), placeRoom);
		it.unimi.dsi.fastutil.longs.LongOpenHashSet out = sectionsLeftOut(roomForSections(shapes, movingPlaced), cameraBlockX >> 4, cameraBlockY >> 4,
			cameraBlockZ >> 4);
		sectionRun.camera(cameraBlockX, cameraBlockY, cameraBlockZ, cameraFractionX, cameraFractionY, cameraFractionZ, cameraX, cameraY, cameraZ);
		leftOutApplied = bringUpToDate(sectionRun, sections, sectionsTouched, out, leftOutApplied, MASK_TERRAIN);
		int count = sectionRun.count();
		sectionRun.writeTo(slot, count, instancesRegion, tableRegion);
		count = placeFar(slot, count, roomForSections(shapes, movingPlaced), cameraX, cameraY, cameraZ, instancesRegion, tableRegion);
		// then the moving structures and the shapes, written in ordinary memory at their own instance numbers and copied
		// over in one go (written field by field into the memory the GPU reads, four thousand instances took 1.6 ms). Their
		// numbers and table entries follow far terrain's; in the main structure their instances follow the sections' when
		// far terrain's are in a structure of their own (farTopLevel), and far terrain's otherwise.
		int movingFrom = count, movingTo = farTopLevel ? count - farPlaced : count;
		placedCount = count;
		// (what is where, for worldRefits: the moving structures' keys from the fifth number on, the rest filled in below)
		worldLayoutLength = 5;
		VkAccelerationStructureInstanceKHR.Buffer placed = VkAccelerationStructureInstanceKHR.create(instancesScratch, MOST_INSTANCES);
		moving.forEachShown((structure, one, where) -> {
			VkAccelerationStructureInstanceKHR instance = place(placed, one);
			if (instance != null) {
				placeMoving(instance.transform().address(), where, cameraX, cameraY, cameraZ);
				layoutPut(structure);
			}
		});
		count = placedCount;
		// the entities, the block entities and Flywheel's parts, placed where they were taken relative to where the camera is now
		// (split by cells, each set's cells are told to worldLayout after the moving structures' keys, as they are placed)
		int shapesPlaced = 0, n;
		if ((n = entities.place(placed, count, cameraX, cameraY, cameraZ)) > 0) {
			count += n;
			shapesPlaced |= 1;
		}
		if ((n = blockEntities.place(placed, count, cameraX, cameraY, cameraZ)) > 0) {
			count += n;
			shapesPlaced |= 2;
		}
		// (the block entities drawn lately, where they are kept apart: right after the still ones)
		if (blockEntitiesDrawn != null && (n = blockEntitiesDrawn.place(placed, count, cameraX, cameraY, cameraZ)) > 0) {
			count += n;
			shapesPlaced |= 16;
		}
		if ((n = parts.place(placed, count, cameraX, cameraY, cameraZ)) > 0) {
			count += n;
			shapesPlaced |= 4;
		}
		// (and the parts spinning fast, seen in mirrors alone, with their cylinders: LMP20)
		if (fastParts != null && (n = fastParts.place(placed, count, cameraX, cameraY, cameraZ)) > 0) {
			count += n;
			shapesPlaced |= 8;
		}
		placeSpinners(slot, cameraX, cameraY, cameraZ);
		writeFarFrame(slot, cameraY, cameraBlockX, cameraBlockY, cameraBlockZ, cameraFractionX, cameraFractionY, cameraFractionZ);
		MemoryUtil.memCopy(instancesScratch + (long) movingFrom * VkAccelerationStructureInstanceKHR.SIZEOF,
			instancesRegion + (long) movingTo * VkAccelerationStructureInstanceKHR.SIZEOF, (long) (count - movingFrom) * VkAccelerationStructureInstanceKHR.SIZEOF);
		worldCount = movingTo + count - movingFrom;
		worldLayout[0] = worldCount;
		worldLayout[1] = sectionRun.layout();
		worldLayout[2] = farTopLevel ? 0 : farRun.layout();
		worldLayout[3] = farTopLevel ? 0 : farPlaced;
		worldLayout[4] = shapesPlaced;
		// (what it is built from, for worldRefits: the runs' edits, the structures' builds, and the moving structures' and
		// shapes' instances as copied)
		worldInputsLength = 0;
		inputPut(sectionRun.edits());
		inputPut(farTopLevel ? 0 : farRun.edits());
		inputPut(nearBuilds);
		inputPut(farTopLevel ? 0 : farBuilds);
		for (long at = instancesScratch + (long) movingFrom * VkAccelerationStructureInstanceKHR.SIZEOF,
			end = instancesScratch + (long) count * VkAccelerationStructureInstanceKHR.SIZEOF; at < end; at += Long.BYTES)
			inputPut(MemoryUtil.memGetLong(at));
		MemoryUtil.memCopy(tableScratch + (long) movingFrom * TABLE_ENTRY_BYTES, tableRegion + (long) movingFrom * TABLE_ENTRY_BYTES,
			(long) (count - movingFrom) * TABLE_ENTRY_BYTES);
		return count;
	}

	/**
	 * Builds this frame's top-level structure over the instances placeAll put in this frame's region, and far terrain's
	 * own over those it put in its region when it has one (farTopLevel): a few hundred instances, refitted or kept where
	 * they may be (farRefits). The two builds write different structures with different scratch, so nothing need order
	 * one after the other; the one barrier after them has both done before the rays read either. The main one is refitted where it may
	 * be (worldRefits), and kept as it is where nothing it is built from has changed (tlasKeep).
	 */
	void buildWorld(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild = worldBuild(stack, worldGeometry(stack, slot), worldFlags);
		// (a refit is from the structure as the last frame left it, in place: that frame has finished with it, TracedSun's
		// barrier at the start of each frame waiting for all of the last frame's work. One with no instances is built in
		// full, and so is the next after it. One that would be refitted from what its last build or refit was given is kept
		// as it is, not built: tlasKeep. A frame whose recording failed before it was sent turns the tracer off, so what was
		// last recorded is what the structure holds.)
		int how = Refits.FULL;
		if (worldCount == 0)
			worldRefits.forget();
		else
			how = worldRefits.decide(worldLayout, worldLayoutLength, worldInputs, worldInputsLength);
		if (how != Refits.KEEP) {
			if (how == Refits.REFIT)
				worldBuild.get(0).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR).srcAccelerationStructure(world.handle());
			worldBuild.get(0).dstAccelerationStructure(world.handle());
			worldBuild.get(0).scratchData().deviceAddress(worldScratchAddress);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(worldCount);
			vkCmdBuildAccelerationStructuresKHR(commandBuffer, worldBuild, stack.pointers(range.address()));
		}
		if (farTopLevel) {
			// (built even with nothing in it, so that the structure the far queries are bound to is always one that was built;
			// in full then, and the next after it. Refitted, or kept as it is, as the main one: farRefits.)
			int farHow = Refits.FULL;
			if (farPlaced == 0)
				farRefits.forget();
			else
				farHow = farRefits.decide(farLayout, farLayout.length, farInputs, farInputs.length);
			if (farHow != Refits.KEEP) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer farBuild = worldBuild(stack,
					topGeometry(stack, farInstancesAddress + (long) slot * MOST_FAR_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF), farFlags);
				if (farHow == Refits.REFIT)
					farBuild.get(0).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR).srcAccelerationStructure(farWorld.handle());
				farBuild.get(0).dstAccelerationStructure(farWorld.handle());
				farBuild.get(0).scratchData().deviceAddress(farWorldScratchAddress);
				VkAccelerationStructureBuildRangeInfoKHR.Buffer farRange = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(farPlaced);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, farBuild, stack.pointers(farRange.address()));
			}
		}
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
				.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
			null, null);
	}

	/** Adds a number to this frame's worldLayout. */
	private void layoutPut(long number) {
		if (worldLayoutLength == worldLayout.length)
			worldLayout = java.util.Arrays.copyOf(worldLayout, worldLayout.length * 2);
		worldLayout[worldLayoutLength++] = number;
	}

	/** Adds a number to this frame's worldInputs. */
	private void inputPut(long number) {
		if (worldInputsLength == worldInputs.length)
			worldInputs = java.util.Arrays.copyOf(worldInputs, worldInputs.length * 2);
		worldInputs[worldInputsLength++] = number;
	}

	/**
	 * The next instance of this frame's top-level structure, given to a structure, with its entry in the table beside it
	 * written; null, said once in the log, when there is no room for more.
	 */
	private VkAccelerationStructureInstanceKHR place(VkAccelerationStructureInstanceKHR.Buffer placed, Held one) {
		if (placedCount >= placeRoom) {
			if (!tooManyLogged) {
				tooManyLogged = true;
				LOGGER.warn("Traced shadows: more than {} moving structures have geometry; the rest cast no traced shadow. Logged once.", placeRoom);
			}
			return null;
		}
		tableEntry(tableScratch + (long) placedCount * TABLE_ENTRY_BYTES, one.meshAddress, one.holedFirst, one.kinds, one.tintAddress);
		VkAccelerationStructureInstanceKHR instance = placed.get(placedCount);
		MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
		instance.instanceCustomIndex(placedCount).mask(MASK_TERRAIN).flags(0).accelerationStructureReference(one.structureAddress);
		placedCount++;
		return instance;
	}

	/**
	 * The sections to leave out of this frame's top-level structure, when there are more shown than {@code room}: the
	 * farthest (see farthest). Null when all of them fit. Worked out again only when the sections built or let go of, the
	 * camera's section or the room have changed since it was last worked out; otherwise the same answer is given again.
	 */
	private it.unimi.dsi.fastutil.longs.LongOpenHashSet sectionsLeftOut(int room, int cameraSectionX, int cameraSectionY, int cameraSectionZ) {
		int shown = sections.builtCount();
		if (shown <= room) {
			leftOut = null;
			return null;
		}
		if (leftOut != null && leftOutVersion == sectionsVersion && leftOutRoom == room && leftOutX == cameraSectionX && leftOutY == cameraSectionY
			&& leftOutZ == cameraSectionZ)
			return leftOut;
		long[] keys = new long[shown];
		int[] at = {0};
		sections.forEachShown((section, one, unplaced) -> keys[at[0]++] = section);
		long[] out = farthest(keys, at[0], room, cameraSectionX, cameraSectionY, cameraSectionZ);
		leftOut = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(out);
		leftOutVersion = sectionsVersion;
		leftOutRoom = room;
		leftOutX = cameraSectionX;
		leftOutY = cameraSectionY;
		leftOutZ = cameraSectionZ;
		if (!sectionsLeftOutLogged) {
			sectionsLeftOutLogged = true;
			LOGGER.warn("Traced shadows: {} sections have geometry and the ray scene has room for {} of them; the farthest cast no traced shadow. Logged once.", shown,
				Math.max(room, 0));
		}
		return leftOut;
	}

	/**
	 * How many instances of a top-level structure are left for sections once the shapes (the entities, the block entities,
	 * in two where they are kept apart, and Flywheel's parts, one instance each when they have any, or one a cell where
	 * they are split by cells) and the moving structures placed have theirs.
	 */
	static int roomForSections(int shapes, int movingPlaced) {
		return Math.max(MOST_INSTANCES - shapes - movingPlaced, 0);
	}

	/**
	 * Which sections to leave out of a top-level structure that has room for only {@code keep} of these: the farthest from
	 * the camera's section, measured from section to section, and of two as far the one with the larger key. So the same
	 * sections and the same camera give the same answer, whatever order the sections come in (a hash map's).
	 *
	 * @return the keys left out, nearest first; none if all fit
	 */
	static long[] farthest(long[] keys, int count, int keep, int cameraSectionX, int cameraSectionY, int cameraSectionZ) {
		if (count <= keep)
			return new long[0];
		long[] sorted = java.util.Arrays.copyOf(keys, count);
		java.util.Arrays.sort(sorted);
		// each section's distance (squared, held to what 31 bits can say) above its place in key order: one sort of these
		// puts them nearest first, and of two as far the smaller key first
		long[] packed = new long[count];
		for (int i = 0; i < count; i++) {
			long dx = SectionKey.x(sorted[i]) - cameraSectionX, dy = SectionKey.y(sorted[i]) - cameraSectionY, dz = SectionKey.z(sorted[i]) - cameraSectionZ;
			packed[i] = Math.min(dx * dx + dy * dy + dz * dz, Integer.MAX_VALUE) << 32 | i;
		}
		java.util.Arrays.sort(packed);
		long[] out = new long[count - keep];
		for (int i = keep; i < count; i++)
			out[i - keep] = sorted[(int) packed[i]];
		return out;
	}

	/** How many moving structures are to be shown this frame (built and placed). */
	private int movingShown() {
		int[] shown = {0};
		moving.forEachShown((structure, one, where) -> shown[0]++);
		return shown[0];
	}

	/**
	 * Brings the sections' run up to date with the book (RT25): each section stored, let go of, built or compacted since it
	 * was last brought up to date ({@code touched}, emptied here), and each left out at the limit since then or no longer,
	 * is put in the run as it is now or taken out of it. The run must have been told where the camera is this frame first,
	 * so that a section put in is placed for this frame.
	 *
	 * @param out     the sections left out this frame (sectionsLeftOut), null for none
	 * @param applied the set of those left out the run was last brought up to date with
	 * @return the set it has now been brought up to date with: {@code out}
	 */
	static it.unimi.dsi.fastutil.longs.LongOpenHashSet bringUpToDate(PlacedRun run, StructureBook<?, Held> book, it.unimi.dsi.fastutil.longs.LongOpenHashSet touched,
		it.unimi.dsi.fastutil.longs.LongOpenHashSet out, it.unimi.dsi.fastutil.longs.LongOpenHashSet applied, int mask) {
		// (sectionsLeftOut gives the same set again until it is worked out anew)
		if (out != applied) {
			if (applied != null)
				for (it.unimi.dsi.fastutil.longs.LongIterator keys = applied.iterator(); keys.hasNext();) {
					long key = keys.nextLong();
					if (out == null || !out.contains(key))
						touched.add(key);
				}
			if (out != null)
				for (it.unimi.dsi.fastutil.longs.LongIterator keys = out.iterator(); keys.hasNext();) {
					long key = keys.nextLong();
					if (applied == null || !applied.contains(key))
						touched.add(key);
				}
		}
		if (touched.isEmpty())
			return out;
		for (it.unimi.dsi.fastutil.longs.LongIterator keys = touched.iterator(); keys.hasNext();) {
			long key = keys.nextLong();
			Held one = book.builtFor(key);
			if (one == null || out != null && out.contains(key))
				run.remove(key);
			else
				run.putSection(key, mask, one.structureAddress, one.meshAddress, one.holedFirst, one.kinds, one.tintAddress);
		}
		empty(touched);
		return out;
	}

	/**
	 * Brings far terrain's run up to date (RT25): each patch stored, placed, shown otherwise, let go of, built or compacted
	 * since it was last brought up to date ({@code touched}, emptied here) is put in the run as it is now, if it is built,
	 * placed and not hidden, and otherwise taken out of it: in far terrain's bit of the mask, opaque when the game draws none
	 * of it and otherwise not, so that a ray that meets it where the game's terrain is drawn is asked about and passes (the
	 * shader's farPassedBy). The run must have been told where the camera is this frame first.
	 *
	 * @return whether every one to be in the run is; not if it is full
	 */
	static boolean bringFarUpToDate(PlacedRun run, StructureBook<?, Held> book, it.unimi.dsi.fastutil.longs.Long2IntMap how,
		it.unimi.dsi.fastutil.longs.LongOpenHashSet touched) {
		boolean all = true;
		if (touched.isEmpty())
			return true;
		for (it.unimi.dsi.fastutil.longs.LongIterator keys = touched.iterator(); keys.hasNext();) {
			long key = keys.nextLong();
			Held one = book.builtFor(key);
			StructureBook.Placement where = book.placementFor(key);
			int shown = how.get(key);
			if (one == null || where == null || shown == FAR_HIDDEN)
				run.remove(key);
			else
				all &= run.putPlaced(key, where, MASK_FAR, shown == FAR_PARTLY_COVERED ? VK_GEOMETRY_INSTANCE_FORCE_NO_OPAQUE_BIT_KHR : VK_GEOMETRY_INSTANCE_FORCE_OPAQUE_BIT_KHR,
					one.structureAddress, one.meshAddress, 0, one.kinds, 0);
		}
		empty(touched);
		return all;
	}

	/**
	 * Empties a set of keys touched, giving back the room a burst of them took: a set once grown to thousands (every
	 * section, as the world loads) has its whole table cleared each time it is emptied, some microseconds a frame.
	 */
	private static void empty(it.unimi.dsi.fastutil.longs.LongOpenHashSet touched) {
		touched.clear();
		touched.trim(64);
	}

	/**
	 * Puts far terrain's patches into this frame's top-level structures from instance number {@code count} on, those
	 * hidden left out, as many as there is room for (bringFarUpToDate says how each is put there): their table entries
	 * after the sections', and their instances in far terrain's own structure when it has one (farTopLevel), else after
	 * the sections' in the main one. When there is not room for all of them, those nearest the camera over the ground
	 * have it: the run is put in that order first.
	 *
	 * @param room how many instances the sections and far terrain may have between them
	 * @return how many instances there are now
	 */
	private int placeFar(int slot, int count, int room, double cameraX, double cameraY, double cameraZ, long instancesRegion, long tableRegion) {
		farRun.camera(0, 0, 0, 0, 0, 0, cameraX, cameraY, cameraZ);
		farRun.moveTo(count);
		if (!bringFarUpToDate(farRun, far, farHow, farTouched) && !tooManyFarLogged) {
			tooManyFarLogged = true;
			LOGGER.warn("Traced shadows: no room for all of far terrain's patches among {} instances; the farthest cast no traced shadow. Logged once.", MOST_INSTANCES);
		}
		int fits = farCovered ? Math.max(Math.min(Math.min(farRun.count(), room - count), farTopLevel ? MOST_FAR_INSTANCES : MOST_INSTANCES), 0) : 0;
		if (farCovered && fits < farRun.count()) {
			if (!tooManyFarLogged) {
				tooManyFarLogged = true;
				LOGGER.warn("Traced shadows: no room for all of far terrain's {} patches among {} instances; the farthest cast no traced shadow. Logged once.",
					farRun.count(), MOST_INSTANCES);
			}
			int[] order = nearestFirst(farRun, far, farSize, cameraX, cameraZ);
			if (order != null)
				farRun.reorder(order);
		}
		// (into far terrain's own region when it has a structure of its own; its table entries go in the one table either way)
		if (farTopLevel)
			farRun.writeApart(slot, fits, farInstancesAt + (long) slot * MOST_FAR_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF, tableRegion);
		else
			farRun.writeTo(slot, fits, instancesRegion, tableRegion);
		farPlaced = fits;
		// (what is where in its own top level, and what that is built from, for farRefits: its instances are the run's first
		// fits, from the first of its region, so the run's first instance number is not what is where, only in the bytes)
		farLayout[0] = fits;
		farLayout[1] = farRun.entries();
		farInputs[0] = farRun.edits();
		farInputs[1] = farBuilds;
		return count + fits;
	}

	/**
	 * The order that puts a run of far terrain's patches nearest the camera first, measured over the ground from the
	 * camera to the nearest edge of each; of two as near, the one first now stays first. Null when they are in that order
	 * already.
	 */
	static int[] nearestFirst(PlacedRun run, StructureBook<?, Held> book, it.unimi.dsi.fastutil.longs.Long2IntMap size, double cameraX, double cameraZ) {
		int count = run.count();
		double[] distance = new double[count];
		Integer[] order = new Integer[count];
		for (int i = 0; i < count; i++) {
			long key = run.key(i);
			StructureBook.Placement where = book.placementFor(key);
			double across = size.get(key), dx = Math.max(Math.max(where.x() - cameraX, cameraX - where.x() - across), 0),
				dz = Math.max(Math.max(where.z() - cameraZ, cameraZ - where.z() - across), 0);
			distance[i] = dx * dx + dz * dz;
			order[i] = i;
		}
		// (a stable sort: ties keep the order they have)
		java.util.Arrays.sort(order, (a, b) -> Double.compare(distance[a], distance[b]));
		int[] sorted = new int[count];
		boolean same = true;
		for (int i = 0; i < count; i++) {
			sorted[i] = order[i];
			same &= sorted[i] == i;
		}
		return same ? null : sorted;
	}

	/**
	 * Writes what far terrain's rays are told this frame (the shader's FarFrame) into this frame's region: the block the
	 * camera is in and whether far terrain is in the rays' world, where in that block the camera is and how near the cover
	 * reaches, how near the camera there is no far terrain to meet, the highest far terrain relative to the camera and how
	 * far its rays go, and the cover.
	 */
	private void writeFarFrame(int slot, double cameraY, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY,
		float cameraFractionZ) {
		long at = farFramesAt + (long) slot * FAR_FRAME_BYTES;
		MemoryUtil.memPutInt(at, cameraBlockX);
		MemoryUtil.memPutInt(at + 4, cameraBlockY);
		MemoryUtil.memPutInt(at + 8, cameraBlockZ);
		MemoryUtil.memPutInt(at + 12, farPlaced > 0 ? 1 : 0);
		MemoryUtil.memPutFloat(at + 16, cameraFractionX);
		MemoryUtil.memPutFloat(at + 20, cameraFractionY);
		MemoryUtil.memPutFloat(at + 24, cameraFractionZ);
		MemoryUtil.memPutFloat(at + 28, farCoverBlocks);
		MemoryUtil.memPutFloat(at + 32, farClearBlocks);
		MemoryUtil.memPutFloat(at + 36, (float) (farTopY - cameraY));
		MemoryUtil.memPutFloat(at + 40, FAR_REACH);
		MemoryUtil.memPutFloat(at + 44, 0);
		MemoryUtil.memCopy(farCover, at + 48, 2048);
	}

	/**
	 * Where a structure placed by a scale (or a turn) and a place of its own is this frame, as an instance's transform
	 * (VkTransformMatrixKHR: three rows of four floats, at {@code matrix}): its vertex as the structure reads it goes to
	 * the placement's rows times it, plus where it was placed, relative to the camera.
	 */
	static void placeScaled(long matrix, StructureBook.Placement where, double cameraX, double cameraY, double cameraZ) {
		float[] rows = where.rotation();
		double[] origin = {where.x() - cameraX, where.y() - cameraY, where.z() - cameraZ};
		for (int row = 0; row < 3; row++) {
			for (int column = 0; column < 3; column++)
				MemoryUtil.memPutFloat(matrix + (row * 4 + column) * 4L, rows[row * 3 + column]);
			MemoryUtil.memPutFloat(matrix + (row * 4 + 3) * 4L, (float) origin[row]);
		}
	}

	/**
	 * A structure's entry in the table the ray shader reads (its Table, two uvec4 a structure): where its solid quads and
	 * those with holes are, the first vertex of those with holes there, the kind of each of its geometries, and where its
	 * stained glass is.
	 */
	static void tableEntry(long at, long meshAddress, int holedFirst, int kinds, long tintAddress) {
		MemoryUtil.memPutLong(at, meshAddress);
		MemoryUtil.memPutInt(at + 8, holedFirst);
		MemoryUtil.memPutInt(at + 12, kinds);
		MemoryUtil.memPutLong(at + 16, tintAddress);
		MemoryUtil.memPutLong(at + 24, 0);
	}

	/**
	 * A set of shapes' entry in the table (Shapes.place): where this frame's rays find how its quads look (0 for not
	 * known), in the place a structure has its vertices' address, and SHAPE_ENTRY where a structure has its kinds; the rest
	 * nothing.
	 */
	static void shapeEntry(long at, long looksAddress) {
		tableEntry(at, looksAddress, 0, SHAPE_ENTRY, 0);
	}

	/**
	 * The kind of each geometry a structure is built with, two bits each, the first geometry's lowest: solid, with holes
	 * and stained glass in that order, those it has none of left out (so the geometries' numbers close up).
	 */
	static int kinds(int solidQuads, int holedQuads, int tintedQuads) {
		int[] quadsOf = {solidQuads, holedQuads, tintedQuads};
		int kinds = 0, parts = 0;
		for (int kind = KIND_SOLID; kind <= KIND_TINTS; kind++)
			if (quadsOf[kind] > 0)
				kinds |= kind << 2 * parts++;
		return kinds;
	}

	/**
	 * Where a section's structure is this frame, as an instance's transform (VkTransformMatrixKHR: three rows of four
	 * floats, at {@code matrix}): a packed position (0 to 1 over -2 to 18 blocks of its section, as the structure reads
	 * it) goes to where that place is relative to the camera. Writes only what is not 0; the rest must be 0 already.
	 */
	static void placeSection(long matrix, long section, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY,
		float cameraFractionZ) {
		float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
		MemoryUtil.memPutFloat(matrix, scale);
		MemoryUtil.memPutFloat(matrix + 3 * 4, SectionKey.x(section) * 16 - cameraBlockX + TerrainVertex.POSITION_MIN - cameraFractionX);
		MemoryUtil.memPutFloat(matrix + 5 * 4, scale);
		MemoryUtil.memPutFloat(matrix + 7 * 4, SectionKey.y(section) * 16 - cameraBlockY + TerrainVertex.POSITION_MIN - cameraFractionY);
		MemoryUtil.memPutFloat(matrix + 10 * 4, scale);
		MemoryUtil.memPutFloat(matrix + 11 * 4, SectionKey.z(section) * 16 - cameraBlockZ + TerrainVertex.POSITION_MIN - cameraFractionZ);
	}

	/**
	 * Where a moving structure is this frame, as an instance's transform (see {@link #placeSection}). Its vertex at local
	 * place p (in blocks: the scale times its packed position, plus the least a position can be) is at rotation times p
	 * plus where it was placed, which is taken relative to the camera here.
	 */
	static void placeMoving(long matrix, StructureBook.Placement where, double cameraX, double cameraY, double cameraZ) {
		float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
		float[] rotation = where.rotation();
		double[] origin = {where.x() - cameraX, where.y() - cameraY, where.z() - cameraZ};
		for (int row = 0; row < 3; row++) {
			for (int column = 0; column < 3; column++)
				MemoryUtil.memPutFloat(matrix + (row * 4 + column) * 4L, rotation[row * 3 + column] * scale);
			MemoryUtil.memPutFloat(matrix + (row * 4 + 3) * 4L,
				(float) (origin[row] + TerrainVertex.POSITION_MIN * (rotation[row * 3] + rotation[row * 3 + 1] + rotation[row * 3 + 2])));
		}
	}

	/**
	 * Indices for quads of four vertices each, as every structure here is built with them: quad q's two triangles are its
	 * corners 0 1 2 and 0 2 3 (the ray shader works out a triangle's corners the same way).
	 */
	static void quadIndices(long at, int quads) {
		for (int quad = 0; quad < quads; quad++) {
			long to = at + quad * 24L;
			int first = quad * 4;
			MemoryUtil.memPutInt(to, first);
			MemoryUtil.memPutInt(to + 4, first + 1);
			MemoryUtil.memPutInt(to + 8, first + 2);
			MemoryUtil.memPutInt(to + 12, first);
			MemoryUtil.memPutInt(to + 16, first + 2);
			MemoryUtil.memPutInt(to + 20, first + 3);
		}
	}

	/**
	 * Compaction (RT19). A bottom-level structure as built takes room for the worst its build could need; once built, the
	 * card can say how much it really needs and copy it into a structure of that size, usually about half. So each
	 * section's structure is built allowing it, asked its compacted size straight after its build (in build), and when its
	 * frame slot comes round again, three frames on, by when the answer is in (this frame has waited for that frame's
	 * fence), a structure of that size is made and the first copied into it, in this frame's commands, before this frame's
	 * top-level structure is built, which places the copy. Until then the section is traced from its first build; nothing
	 * waits for anything, and the copies are spread over the frames as the builds are (no more than a frame's builds in any
	 * one frame). The first build is given up as a retired structure is (StructureBook.replaced), destroyed three frames on,
	 * when no frame still in flight can be reading it, which every frame since the copy no longer does.
	 * <p>
	 * What is not compacted, and why: moving structures (Create's contraptions, Sable's sub-levels), which are few and
	 * small, their meshes the tracer's own copies, and given new meshes as their blocks change while they move, a saving of
	 * a few megabytes at most for a copy and a structure more each time; and the entities', block entities' and Flywheel
	 * parts' structures, which are one structure each, made once at the size of the most quads there may be and built again
	 * in place up to every frame: a compacted copy would be out of date by the next frame, and a structure cannot be built
	 * into one of its compacted size.
	 * <p>
	 * A section whose structure was let go of or replaced since is passed over (it is no longer the one built for its key),
	 * as is one whose compacted size would save nothing.
	 * <p>
	 * Far terrain's patches are compacted as sections are: each is built once for each mesh it is given and then stands
	 * still, and they are most of a ray-traced far view's structures (docs/phases/14-far-terrain-in-the-ray-scene.md).
	 */
	void compact(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
		List<Held> waiting = toCompact.get(slot);
		if (waiting.isEmpty())
			return;
		// The frame that built these has finished: far terrain's patches' vertices are not read again (their structures do
		// not refer to them, and their rays read the records), and go. (One let go of since has had them freed already.)
		for (Held one : waiting)
			if (one.far && one.copyBytes > 0) {
				farVertices.free(one.copyBlock, one.copyOffset, one.copyBytes);
				one.copyBytes = 0;
			}
		try (MemoryStack inner = stack.push()) {
			LongBuffer sizes = inner.mallocLong(waiting.size());
			// (the frame that asked has finished, so the answers are there; without the wait flag a query not answered
			// would say so rather than hold the CPU, and its structure stays as it was built)
			int asked = vkGetQueryPoolResults(device, compactedSizes.handle(), slot * MOST_BUILDS_A_FRAME, waiting.size(), sizes, Long.BYTES,
				VK_QUERY_RESULT_64_BIT);
			if (asked == VK_NOT_READY) {
				waiting.clear();
				return;
			}
			check(asked, "reading the structures' compacted sizes");
			VkCopyAccelerationStructureInfoKHR copy = VkCopyAccelerationStructureInfoKHR.calloc(inner).sType$Default().mode(VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR);
			int copied = 0;
			for (int i = 0; i < waiting.size(); i++) {
				Held one = waiting.get(i);
				long compactedBytes = sizes.get(i);
				if (one.book.builtFor(one.key) != one || !worthCompacting(one.structureBytes, compactedBytes) || compactedBytes > STRUCTURE_BLOCK_BYTES)
					continue;
				long[] at = compactedStructures.allocate(compactedBytes);
				AccelerationStructure smaller = vulkan.createAccelerationStructure("traced light: a structure, compacted",
					compactedStructures.block((int) at[0]), at[1], compactedBytes, false);
				vkCmdCopyAccelerationStructureKHR(commandBuffer, copy.src(one.structure.handle()).dst(smaller.handle()));
				// (a structure the top levels place is another from this frame on: tlasKeep)
				if (one.far)
					farBuilds++;
				else
					nearBuilds++;
				// the first build goes when no frame can be reading it; the section is the copy from this frame on
				Held first = new Held();
				first.structure = one.structure;
				first.structureSlab = one.structureSlab;
				first.structureBlock = one.structureBlock;
				first.structureOffset = one.structureOffset;
				first.structureBytes = one.structureBytes;
				// (the first build refers to the micromaps too, until it goes)
				first.micromaps = one.micromaps;
				if (first.micromaps != null)
					first.micromaps.users++;
				one.book.replaced(first);
				one.structure = smaller;
				one.structureAddress = smaller.address();
				// (its instance in the top-level structure refers to the copy from this frame on)
				touched(one);
				one.structureSlab = compactedStructures;
				one.structureBlock = (int) at[0];
				one.structureOffset = at[1];
				one.structureBytes = compactedBytes;
				one.compacted = true;
				copied++;
			}
			waiting.clear();
			if (copied > 0) {
				compactedTotal += copied;
				// (the copies are written in the build stage; the top-level structure's build and the rays read them)
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
					VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, inner).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
					null, null);
			}
		}
	}

	/**
	 * Whether a structure as built goes in the slab of large blocks: a moving structure's always, a section's when it would
	 * not fit a small block (see builtStructures).
	 */
	static boolean inLargeSlab(boolean moving, long builtBytes) {
		return moving || (builtBytes + 255 & ~255L) > STRUCTURE_BLOCK_BYTES;
	}

	/** A block of one of the structures' slabs: memory structures are made in, in the card's own memory. */
	private Buffer structureBlock(String label, long bytes) {
		return buffer(label, bytes, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
	}

	/**
	 * Whether a structure of {@code builtBytes} is worth copying into one of {@code compactedBytes}: the card gave a size,
	 * and in the slab's pieces of 256 bytes it is smaller.
	 */
	static boolean worthCompacting(long builtBytes, long compactedBytes) {
		return compactedBytes > 0 && (compactedBytes + 255 & ~255L) < (builtBytes + 255 & ~255L);
	}

	/** How a build's need of staging or scratch memory is met (room): from the frame's share, by memory of its own, or not this frame. */
	static final int ROOM_SHARED = 0, ROOM_OWN = 1, ROOM_LATER = 2;

	/**
	 * How a build that needs {@code need} bytes of staging or scratch memory, with {@code used} of the frame's share of
	 * {@code share} taken, is given it. One that fits what is left takes it. One larger than the whole share would wait at
	 * the head of the line for room that never comes, and nothing after it would be built: it is built alone, first in its
	 * frame, with memory made for it. Any other waits for the next frame.
	 */
	static int room(long used, long need, long share, boolean first) {
		if (need > share)
			return first ? ROOM_OWN : ROOM_LATER;
		return used + need <= share ? ROOM_SHARED : ROOM_LATER;
	}

	/** Memory made for one build too large for the frame's share (room), closed once no frame in flight can be using it. */
	private Buffer outsized(String label, long bytes, int usage, boolean hostVisible) {
		Buffer made = buffer(label, bytes, usage, hostVisible);
		outsized.add(new Outsized(made, frame));
		return made;
	}

	/**
	 * Whether no structure waits to be built (build): with one waiting, a later frame's top level may hold what this one's
	 * does not, though nothing more is given (review RT-A3; TracedSun.sceneChanges).
	 */
	boolean settled() {
		return sections.nextPending() == null && moving.nextPending() == null && far.nextPending() == null;
	}

	/** -Daetheris.omm.debug=count: reads the indices this frame slot's last builds were given, now that they are written. */
	private void countGiven(int slot) {
		long[] jobs = countJobs[slot];
		if (jobs != null && micromapIndices != null) {
			countJobs[slot] = null;
			long at = micromapIndices.mappedAddress();
			for (int i = 0; i < jobs.length; i += 2) {
				countStructures++;
				for (long t = 0; t < jobs[i + 1]; t++) {
					int index = MemoryUtil.memGetInt(at + jobs[i] + t * 4);
					if (index == OpacityMicromaps.ALL_UNKNOWN)
						countUnknown++;
					else if (index == OpacityMicromaps.ALL_OPAQUE)
						countSolid++;
					else if (index == OpacityMicromaps.ALL_TRANSPARENT)
						countClear++;
					else
						countMapped++;
				}
			}
		}
		long all = countUnknown + countSolid + countClear + countMapped + countNoRoom, now = System.nanoTime();
		if (all != countLogged && now - countLoggedAt > 5_000_000_000L) {
			countLogged = all;
			countLoggedAt = now;
			LOGGER.info("Opacity micromaps given, so far: {} structures, {} triangles of quads with holes: a region's own {}, unknown all over {}, solid all over {}, clear all over {}; no room for indices {}",
				countStructures, all, countMapped, countUnknown, countSolid, countClear, countNoRoom);
		}
	}

	/**
	 * Builds the structures waiting, sections' first and then moving ones', as many as this frame has room for; what is
	 * to be copied (stained glass, moving structures' meshes) goes to the GPU first.
	 *
	 * @return whether any was built from the geometry arena's memory
	 */
	boolean build(VkCommandBuffer commandBuffer, int slot) {
		if (COUNT)
			countGiven(slot);
		if (sections.nextPending() == null && moving.nextPending() == null && far.nextPending() == null)
			return false;
		long stagingSlot = STAGING_BYTES / FRAMES, stagingFrom = slot * stagingSlot;
		int most = MOST_BUILDS_A_FRAME;
		// (three geometries a structure at most: its solid quads, those with holes, and its stained glass)
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(most * 3);
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds = VkAccelerationStructureBuildGeometryInfoKHR.calloc(most);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(most * 3);
		PointerBuffer rangePointers = MemoryUtil.memAllocPointer(most);
		// (with opacity micromaps, each structure's quads with holes given the atlas's: the micromap and its indices named in
		// the geometry, the indices worked out on the card before the builds, a job each: where its quads with holes are,
		// where their indices go, and how many triangles)
		MicromapArray maps = micromaps;
		VkAccelerationStructureTrianglesOpacityMicromapEXT.Buffer micromapGeometries = maps == null ? null : VkAccelerationStructureTrianglesOpacityMicromapEXT.calloc(most);
		VkMicromapUsageEXT.Buffer micromapUsages = maps == null ? null : VkMicromapUsageEXT.calloc(most);
		long[] micromapJobs = maps == null ? null : new long[most * 3];
		int jobCount = 0;
		long indicesUsed = 0;
		boolean fromArena = false;
		List<Held> compacting = toCompact.get(slot);
		compacting.clear();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			long staged = 0, scratched = 0;
			int count = 0, farTriangles = 0;
			long began = System.nanoTime();
			building:
			// (far terrain's patches last, and no more of them a frame than FAR_TRIANGLES_A_FRAME, but always one)
			for (StructureBook<Source, Held> book : List.of(sections, moving, far)) {
				StructureBook.Pending<Source> next;
				while (count < most && (next = book.nextPending()) != null) {
					// (the frame's time for recording builds spent: the rest next frame, but always one)
					if (count > 0 && System.nanoTime() - began > BUILD_NANOS)
						break building;
					Source source = next.payload();
					int stagingRoom = room(staged, source.bytes(), stagingSlot, count == 0);
					if (stagingRoom == ROOM_LATER)
						break building;
					if (source.far() && farTriangles > 0 && farTriangles + source.solidQuads() * 2 > FAR_TRIANGLES_A_FRAME)
						break building;
					try (MemoryStack each = stack.push()) {
						// The solid quads and those with holes share their vertices (the arena's, or the start of the copy),
						// those with holes beginning after the solid ones; the stained glass has its own, in the copy.
						int meshQuads = source.solidQuads() + source.holedQuads(), parts = 0;
						long holedIndices = 0;
						int[] quadsOf = {source.solidQuads(), source.holedQuads(), source.tintedQuads()}, primitives = new int[3];
						boolean[] ofTints = new boolean[3];
						for (int kind = KIND_SOLID; kind <= KIND_TINTS; kind++) {
							int quads = quadsOf[kind];
							if (quads == 0)
								continue;
							VkAccelerationStructureGeometryKHR geometry = geometries.get(count * 3 + parts).sType$Default()
								.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
								// (a quad that colours the light must be asked about once, not twice)
								.flags(kind == KIND_SOLID ? VK_GEOMETRY_OPAQUE_BIT_KHR : VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
							geometry.geometry().triangles().sType$Default()
								.vertexFormat(VERTEX_FORMAT)
								.vertexStride(source.far() ? com.comedymonkey.aetheris.far.render.FarRayMesh.VERTEX_BYTES : VERTEX_BYTES)
								.maxVertex((kind == KIND_TINTS ? quads : meshQuads) * 4 - 1)
								.indexType(VK_INDEX_TYPE_UINT32);
							geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
							if (kind == KIND_HOLED && maps != null && indicesUsed + quads * 8L <= MICROMAP_INDEX_BYTES) {
								// (each triangle's micromap, at its index in the frame's room: every one of them a micromap of the
								// one level, as the geometry must say before the indices are worked out: OpacityMicromaps.ALL_UNKNOWN)
								holedIndices = micromapIndicesAddress + slot * MICROMAP_INDEX_BYTES + indicesUsed;
								indicesUsed += quads * 8L;
								VkMicromapUsageEXT usage = micromapUsages.get(count).count(quads * 2).subdivisionLevel(maps.level).format(VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);
								VkAccelerationStructureTrianglesOpacityMicromapEXT attached = micromapGeometries.get(count).sType$Default().indexType(VK_INDEX_TYPE_UINT32)
									.indexStride(Integer.BYTES).baseTriangle(0).usageCountsCount(1).micromap(maps.handle)
									.pUsageCounts(VkMicromapUsageEXT.create(usage.address(), 1));
								attached.indexBuffer().deviceAddress(holedIndices);
								// (by address: LWJGL's pNext taking a struct would put it in front of what is there)
								geometry.geometry().triangles().pNext(attached.address());
							}
							ranges.get(count * 3 + parts).primitiveCount(quads * 2).primitiveOffset(0).firstVertex(kind == KIND_HOLED ? source.solidQuads() * 4 : 0)
								.transformOffset(0);
							primitives[parts] = quads * 2;
							ofTints[parts] = kind == KIND_TINTS;
							parts++;
						}
						// (a section's structure, and a patch of far terrain's, is built to be compacted later: see compact, and why
						// moving ones are not)
						boolean compactable = book == sections || book == far;
						VkAccelerationStructureBuildGeometryInfoKHR build = builds.get(count).sType$Default()
							.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
							.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR | (compactable ? VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR : 0))
							.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
							.pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(count * 3), parts))
							.geometryCount(parts);
						vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build,
							each.ints(java.util.Arrays.copyOf(primitives, parts)), sizes);
						long scratchNeeded = sizes.buildScratchSize() + 255 & ~255L;
						int scratchRoom = room(scratched, scratchNeeded, SCRATCH_BYTES, count == 0);
						if (scratchRoom == ROOM_LATER)
							break building;

						Held made = new Held();
						made.key = next.key();
						made.book = book;
						made.far = source.far();
						made.quads = meshQuads + source.tintedQuads();
						// (a far patch's records follow its vertices in the copy, and go to a slab of their own)
						long copied = source.bytes() - source.recordBytes();
						made.copyBytes = copied;
						Slab copies = made.far ? farVertices : vertices;
						long copyAddress = 0, recordAddress = 0;
						if (source.bytes() > 0) {
							long[] copyAt = copies.allocate(copied);
							made.copyBlock = (int) copyAt[0];
							made.copyOffset = copyAt[1];
							copyAddress = copies.addressOf(made.copyBlock) + made.copyOffset;
							long stagedIn, stagedFrom;
							if (stagingRoom == ROOM_OWN) {
								Buffer own = outsized("traced light: staging for one large structure", source.bytes(), VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
								MemoryUtil.memCopy(source.bytesAt(), own.mappedAddress(), source.bytes());
								stagedIn = own.handle();
								stagedFrom = 0;
							} else {
								MemoryUtil.memCopy(source.bytesAt(), stagingAt + stagingFrom + staged, source.bytes());
								stagedIn = staging.handle();
								stagedFrom = stagingFrom + staged;
							}
							vkCmdCopyBuffer(commandBuffer, stagedIn, copies.bufferOf(made.copyBlock),
								VkBufferCopy.calloc(1, each).srcOffset(stagedFrom).dstOffset(made.copyOffset).size(copied));
							if (source.recordBytes() > 0) {
								long[] recordAt = farRecords.allocate(source.recordBytes());
								made.recordBlock = (int) recordAt[0];
								made.recordOffset = recordAt[1];
								made.recordBytes = source.recordBytes();
								recordAddress = farRecords.addressOf(made.recordBlock) + made.recordOffset;
								vkCmdCopyBuffer(commandBuffer, stagedIn, farRecords.bufferOf(made.recordBlock),
									VkBufferCopy.calloc(1, each).srcOffset(stagedFrom + copied).dstOffset(made.recordOffset).size(source.recordBytes()));
							}
						}
						boolean inArena = source.meshAddress() != 0;
						long builtFrom = inArena ? source.meshAddress() : meshQuads > 0 ? copyAddress : 0;
						// (what the table gives the rays: a far patch's records, its vertices being let go of once it is built)
						made.meshAddress = made.far ? recordAddress : builtFrom;
						made.tintAddress = source.tintedQuads() == 0 ? 0 : inArena ? copyAddress : copyAddress + (long) meshQuads * 4 * VERTEX_BYTES;
						made.holedFirst = source.solidQuads() * 4;
						made.meshQuads = meshQuads;
						made.tintedQuads = source.tintedQuads();
						made.kinds = made.far ? KIND_FAR : kinds(source.solidQuads(), source.holedQuads(), source.tintedQuads());
						made.structureBytes = made.builtBytes = sizes.accelerationStructureSize();
						if (made.far)
							farTriangles += source.solidQuads() * 2;
						made.structureSlab = inLargeSlab(!compactable, made.structureBytes) ? largeStructures : builtStructures;
						long[] structureAt = made.structureSlab.allocate(made.structureBytes);
						made.structureBlock = (int) structureAt[0];
						made.structureOffset = structureAt[1];
						made.structure = vulkan.createAccelerationStructure("traced light: a structure", made.structureSlab.block(made.structureBlock), made.structureOffset,
							made.structureBytes, false);
						made.structureAddress = made.structure.address();

						for (int part = 0; part < parts; part++)
							geometries.get(count * 3 + part).geometry().triangles().vertexData().deviceAddress(ofTints[part] ? made.tintAddress : builtFrom);
						if (COUNT && maps != null && holedIndices == 0 && source.holedQuads() > 0)
							countNoRoom += source.holedQuads() * 2L;
						if (holedIndices != 0) {
							micromapJobs[jobCount * 3] = builtFrom + (long) source.solidQuads() * 4 * VERTEX_BYTES;
							micromapJobs[jobCount * 3 + 1] = holedIndices;
							micromapJobs[jobCount * 3 + 2] = source.holedQuads() * 2L;
							jobCount++;
							made.micromaps = maps;
							maps.users++;
						}
						build.dstAccelerationStructure(made.structure.handle());
						if (scratchRoom == ROOM_OWN) {
							Buffer own = outsized("traced light: build scratch for one large structure", scratchNeeded + 256,
								VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
							build.scratchData().deviceAddress(own.deviceAddress() + 255 & ~255L);
						} else {
							build.scratchData().deviceAddress(scratchAddress + scratched);
						}
						rangePointers.put(count, ranges.address(count * 3));

						// (one built with memory of its own is built alone: nothing else of this frame's shares can follow it)
						boolean alone = stagingRoom == ROOM_OWN || scratchRoom == ROOM_OWN;
						staged += alone ? stagingSlot : source.bytes();
						scratched += alone ? SCRATCH_BYTES : scratchNeeded;
						count++;
						fromArena |= inArena;
						// (a structure the top levels may place, new from this frame on: tlasKeep)
						if (made.far)
							farBuilds++;
						else
							nearBuilds++;
						// (in the top-level structure from this very frame: the build is in the same commands, before it)
						book.built(next, made);
						touched(made);
						// (and in the lamps' grid, and the lamps near it to be pictured again: LampKeeping)
						if (book == sections)
							sectionChanged.accept(made.key);
						if (compactable) {
							if (book == sections)
								sectionsVersion++;
							compacting.add(made);
						}
						free(source);
					}
				}
			}
			if (count > 0) {
				// (the micromaps' indices first, where there are any, and the builds then wait for them as for the copies)
				if (jobCount > 0)
					recordMicromapIndices(commandBuffer, stack, maps, micromapJobs, jobCount);
				if (COUNT && jobCount > 0) {
					long[] jobs = new long[jobCount * 2];
					for (int i = 0; i < jobCount; i++) {
						jobs[i * 2] = micromapJobs[i * 3 + 1] - micromapIndicesAddress;
						jobs[i * 2 + 1] = micromapJobs[i * 3 + 2];
					}
					countJobs[slot] = jobs;
				}
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT | (jobCount > 0 ? VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT : 0),
					VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0, VkMemoryBarrier.calloc(1, stack).sType$Default()
						.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT | (jobCount > 0 ? VK_ACCESS_SHADER_WRITE_BIT : 0)).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, VkAccelerationStructureBuildGeometryInfoKHR.create(builds.address(), count),
					MemoryUtil.memPointerBuffer(rangePointers.address(), count));
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
					VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_TRANSFER_WRITE_BIT)
						// (writes too: the shapes' builds that follow may write the same scratch, shapesScratchAddress)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT),
					null, null);
				builtTotal += count;
				// Each section's structure is asked how small it can be made, into this frame's share of the queries; the
				// answers are read when this frame slot comes round again (compact). The barrier above has the builds
				// finished before the asking, which reads the structures in the build stage. The queries are reset first:
				// a query must be reset before it is written, and the reset is ordered before the writing by Vulkan itself.
				if (!compacting.isEmpty()) {
					LongBuffer asked = stack.mallocLong(compacting.size());
					for (int i = 0; i < compacting.size(); i++)
						asked.put(i, compacting.get(i).structure.handle());
					vkCmdResetQueryPool(commandBuffer, compactedSizes.handle(), slot * MOST_BUILDS_A_FRAME, compacting.size());
					vkCmdWriteAccelerationStructuresPropertiesKHR(commandBuffer, asked, VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR,
						compactedSizes.handle(), slot * MOST_BUILDS_A_FRAME);
				}
			}
		} finally {
			MemoryUtil.memFree(rangePointers);
			ranges.free();
			builds.free();
			geometries.free();
			if (micromapGeometries != null) {
				micromapGeometries.free();
				micromapUsages.free();
			}
		}
		return fromArena;
	}

	/**
	 * Records the micromap indices' shader for each structure of this frame's builds whose quads with holes are given
	 * micromaps (vk/micromap_indices.comp; {@code jobs}: three numbers each, where its quads with holes are, where their
	 * indices go, and how many triangles), after the copies this frame made (a moving structure's quads are read from its
	 * copy).
	 */
	private void recordMicromapIndices(VkCommandBuffer commandBuffer, MemoryStack stack, MicromapArray maps, long[] jobs, int count) {
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
		vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, micromapIndexer.handle());
		ByteBuffer push = stack.malloc(OpacityMicromaps.INDEX_PUSH_BYTES);
		for (int i = 0; i < count; i++) {
			int triangles = (int) jobs[i * 3 + 2];
			push.putLong(0, jobs[i * 3]).putLong(8, jobs[i * 3 + 1]).putLong(16, maps.tableAddress).putInt(24, triangles).putInt(28, maps.shift)
				.putFloat(32, maps.atlasWidth).putFloat(36, maps.atlasHeight).putFloat(40, maps.tolerance).putInt(44, maps.probes);
			vkCmdPushConstants(commandBuffer, micromapIndexer.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
			vkCmdDispatch(commandBuffer, (triangles + 63) / 64, 1, 1);
		}
	}

	/**
	 * A section's or far patch's structure was built anew or compacted: its instance refers to another structure, and its
	 * run puts it as it is now when next brought up to date. (Moving structures are placed anew every frame.)
	 */
	private void touched(Held one) {
		if (one.book == sections)
			sectionsTouched.add(one.key);
		else if (one.book == far)
			farTouched.add(one.key);
	}

	/** The ordinary memory a structure's waiting copy was in, when there was a copy. */
	private static void free(Source source) {
		if (source.bytesAt() != 0)
			MemoryUtil.nmemFree(source.bytesAt());
	}

	/**
	 * What the scene holds, for TracedSun's stats: the sections and moving structures, the arena's shared buffers, the
	 * copies, and the structures' memory.
	 */
	String heldStats() {
		long quads = 0, shared = 0, built = 0, now = 0;
		int compacted = 0;
		for (Held one : sections.allBuilt()) {
			quads += one.quads;
			built += one.builtBytes;
			now += one.structureBytes;
			if (one.compacted)
				compacted++;
		}
		for (Held one : moving.allBuilt()) {
			quads += one.quads;
			built += one.builtBytes;
			now += one.structureBytes;
		}
		for (ArenaBlock block : arenaBlocks.values())
			shared += block.memory.sizeBytes();
		return String.format(Locale.ROOT,
			"traced light: %,d sections and %,d moving structures (%,d triangles) held, %,d waiting, %,d built in all; terrain read where it lies in %d MB of shared "
				+ "buffers (%d of them), %d MB copied (stained glass and moving structures); structures %d MB as built, %d MB now (%,d of %,d sections compacted, "
				+ "%,d compacted in all), %d MB in use of %d MB held",
			sections.builtCount(), moving.builtCount(), quads * 2, sections.waitingCount() + moving.waitingCount(), builtTotal, shared >> 20, arenaBlocks.size(),
			vertices.used >> 20, built >> 20, now >> 20, compacted, sections.builtCount(), compactedTotal,
			builtStructures.used + compactedStructures.used + largeStructures.used >> 20, builtStructures.held() + compactedStructures.held() + largeStructures.held() >> 20);
	}

	/**
	 * How the main top-level structure and the shapes' structures were built since this was last asked, for TracedSun's
	 * stats: in full, or refitted (worldRefits, Shapes.refits).
	 */
	String refitStats() {
		int[] world = worldRefits.takeCounts(), shapes = {0, 0};
		// (the block entities' two structures counted with the rest, and apart as well: blockEntitiesSplit)
		int[] still = {0, 0}, drawn = {0, 0};
		int stillSame = 0, drawnSame = 0;
		List<Shapes> sets = new ArrayList<>(List.of(entities, blockEntities, parts));
		if (blockEntitiesDrawn != null)
			sets.add(blockEntitiesDrawn);
		if (fastParts != null)
			sets.add(fastParts);
		// (split by cells, a set's builds are its cells': shapeCells)
		int cellsKept = 0;
		long cellsHeld = 0;
		for (Shapes set : sets) {
			int[] counts = set.refits.takeCounts();
			if (set.cells) {
				counts = new int[] {set.piecesFull, set.piecesRefit};
				cellsKept += set.piecesKept;
				cellsHeld += set.piecesHeld();
				set.piecesFull = set.piecesRefit = set.piecesKept = 0;
			}
			shapes[0] += counts[0];
			shapes[1] += counts[1];
			if (set == blockEntities)
				still = counts;
			else if (set == blockEntitiesDrawn)
				drawn = counts;
		}
		String cells = !shapeCells ? "; shapes in one structure a set (cells off)"
			: String.format(Locale.ROOT,
				"; shapes split by cells: %,d placed now (entities %,d, block entities %,d and %,d, Flywheel's parts %,d), %,d left as they were where a set was given anew, %,d KB of structures in %,d KB held",
				entities.instances() + blockEntities.instances() + (blockEntitiesDrawn != null ? blockEntitiesDrawn.instances() : 0) + parts.instances(), entities.instances(),
				blockEntities.instances(), blockEntitiesDrawn != null ? blockEntitiesDrawn.instances() : 0, parts.instances(), cellsKept, cellsHeld >> 10,
				pieceStructures.held() >> 10);
		if (blockEntitiesDrawn != null) {
			stillSame = blockEntities.givenSame;
			drawnSame = blockEntitiesDrawn.givenSame;
			blockEntities.givenSame = blockEntitiesDrawn.givenSame = 0;
		}
		String apart = blockEntitiesDrawn == null ? "; block entities in one structure (apart off)"
			: String.format(Locale.ROOT,
				"; block entities apart: the still ones built in full %d times, refitted %d times and given as they were %d times, those drawn lately (%,d quads now) built in full %d times, refitted %d times and given as they were %d times",
				still[0], still[1], stillSame, blockEntitiesDrawn.quadsBuilt, drawn[0], drawn[1], drawnSame);
		int worldKept = worldRefits.takeKept();
		int[] far = farRefits.takeCounts();
		int farKept = farRefits.takeKept();
		return String.format(Locale.ROOT,
			"; top level built in full %d times, refitted %d times and kept as it was %d times%s; shapes' structures built in full %d times and refitted %d times%s%s%s%s",
			world[0], world[1], worldKept, worldRefits.on() ? worldRefits.keeps() ? "" : " (keeping off)" : " (refitting off)", shapes[0], shapes[1],
			shapesRefit ? "" : " (refitting off)", cells, apart,
			farTopLevel ? String.format(Locale.ROOT, "; far terrain's top level built in full %d times, refitted %d times and kept as it was %d times%s", far[0], far[1],
				farKept, farRefits.on() ? farRefits.keeps() ? "" : " (keeping off)" : " (refitting off)") : "");
	}

	/** What far terrain holds, for TracedSun's stats: nothing when it has none. */
	String farStats() {
		String said = "";
		if (far.builtCount() > 0 || far.waitingCount() > 0) {
			// (the structures' memory above is the sections' and moving structures'; far terrain's is its own)
			long farQuads = 0, farBuilt = 0, farNow = 0;
			int farCompacted = 0;
			for (Held one : far.allBuilt()) {
				farQuads += one.quads;
				farBuilt += one.builtBytes;
				farNow += one.structureBytes;
				farCompacted += one.compacted ? 1 : 0;
			}
			said += String.format(Locale.ROOT,
				"; far terrain: %,d patches (%,d triangles) held, %d placed last frame%s, %,d waiting; %d MB of their records, %d MB of vertices being built from, structures %d MB as built, %d MB now (%,d compacted)",
				far.builtCount(), farQuads * 2, farPlaced, farTopLevel ? " in a top level of their own" : " in the main top level", far.waitingCount(), farRecords.used >> 20,
				farVertices.used >> 20, farBuilt >> 20, farNow >> 20, farCompacted);
		}
		return said;
	}

	/** Lets go of everything the scene holds but the buffers made through its makers, which close with the tracer's. */
	void close() {
		if (closed)
			return;
		closed = true;
		sections.clear();
		moving.clear();
		far.clear();
		MemoryUtil.nmemFree(farCover);
		for (ArenaBlock block : retiredBlocks)
			destroyBlock(block);
		retiredBlocks.clear();
		// (their buffers are closed with the rest)
		outsized.clear();
		if (!arenaBlocks.isEmpty()) {
			LOGGER.warn("Traced shadows: closed while OpenGL still had {} terrain buffers on its memory; they are let go of", arenaBlocks.size());
			for (ArenaBlock block : arenaBlocks.values())
				destroyBlock(block);
			arenaBlocks.clear();
		}
		world.close();
		if (farWorld != null)
			farWorld.close();
		compactedSizes.close();
		entities.close();
		blockEntities.close();
		if (blockEntitiesDrawn != null)
			blockEntitiesDrawn.close();
		parts.close();
		if (fastParts != null)
			fastParts.close();
		// (the cells' structures let go of and not yet destroyed: their blocks close with the rest of the buffers)
		for (RetiredPiece piece : retiredPieces)
			piece.structure().close();
		retiredPieces.clear();
		MemoryUtil.nmemFree(instancesScratch);
		MemoryUtil.nmemFree(tableScratch);
		sectionRun.close();
		farRun.close();
		// (the structures that referred to them are gone)
		for (MicromapArray old : oldMicromaps)
			old.close();
		oldMicromaps.clear();
		if (micromaps != null)
			micromaps.close();
		micromaps = null;
	}

	private Buffer buffer(String label, long bytes, int usage, boolean hostVisible) {
		return buffers.make(label, bytes, usage, hostVisible);
	}

	private Buffer nearBuffer(String label, long bytes, int usage, boolean hostVisible) {
		return near.make(label, bytes, usage, hostVisible);
	}

	/** A block of the structures' slab that holds nothing any more, given back (Slab.trim). */
	private void giveBack(Buffer block) {
		giveBack.accept(block);
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing);
	}
}
