package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCopyAccelerationStructureInfoKHR;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkSubmitInfo;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.GeometryArena;
import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.comedymonkey.aetheris.terrain.StructureBook;
import com.comedymonkey.aetheris.terrain.SunTracer;

/**
 * Shadows by hardware ray tracing, of the sun and of the light sources: Vulkan beside the game's OpenGL
 * (docs/architecture/10-phase-plan.md, Vulkan track; docs/phases/07-traced-sun-shadows-step1.md, 08 and 09).
 * <p>
 * The terrain's solid meshes are not copied. While this is set, the geometry arena's buffers are memory allocated here
 * and shared with OpenGL ({@link #meshBuffers}): OpenGL draws from them, and a bottom-level acceleration structure is
 * built for each section from its mesh where it lies, a few sections a frame as they are meshed, and the ray shader
 * reads what it needs of a quad (its place in the block atlas, tint, flags and light levels) from there too. The mesher
 * puts a section's quads with holes (leaves, plants, torches) after its others, and they are a geometry of their own
 * in its structure: a ray that meets one reads the atlas there and goes on through a hole. Only a section's stained
 * glass is copied, being in the blended meshes, which are put in a new order as the camera moves: a third geometry.
 * Every frame a top-level structure is built over all sections, placed relative to the camera, with the entities and
 * the moving structures, and a compute shader sends rays from every pixel: towards the sun or moon, and from each light
 * source in reach to the pixel. The same shader, in the same submission, traces the sun's maps (sunMaps): the shadow
 * maps' two pictures made by rays, into a buffer OpenGL reads. Later in the frame, once the entities are drawn and before
 * the water and glass are, it sends the late rays (traceLate): towards the sun from each pixel of what the game drew over
 * the terrain and of the nearest water or glass, through the structure the frame's rays went through, in the first shared
 * image again (its own answers read by then) and a submission of its own, handed over and back as the first, over as
 * much of the image as OpenGL found starts in: all of it, or none.
 * <p>
 * Moving structures (Create's contraptions, Sable's sub-levels) are meshes in the terrain's vertex form, copied here,
 * built once and placed each frame by a transform of their own (terrain.StructureBook keeps account of them and of the
 * sections).
 * <p>
 * One image is shared with OpenGL and both read and write it. OpenGL stores where each pixel's rays are to start and
 * which way its surface faces; the answers come back in the same pixel. Nothing here may depend on which pixel of the
 * picture a piece of that image is: the two APIs lay the image's memory out differently (shaders/trace/depth.comp).
 * The colours glass gave each lamp's light go into a fourth image, of eight bytes a pixel, written at the pixel the
 * start was read from in the first: that it is the same pixel for OpenGL rests on the two APIs agreeing which pixel is
 * where in a shared image, as they have since the cure of docs/phases/09-vulkan-device-compute.md; the lighting pass
 * believes an entry only for a lamp the first image says reached the pixel (docs/phases/14-light-through-glass.md).
 * <p>
 * Block entities (chests, signs, beds) are given as the entities are, as bare corners, in a structure and a bit of the
 * mask of their own, built again only when they change (integration.BlockEntityCapture). What Flywheel turns and moves on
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
 * transform that scales the packed places back into blocks, last in the top-level structure (at the limit they go before
 * any section), in a bit of the mask of their own. Only the sun's and moon's rays and the mirrored rays meet them, with
 * back faces passed by, and where the game's own terrain is drawn they are passed by, as far terrain is not drawn there.
 * Windows only.
 */
public final class TracedSun implements SunTracer {
	/** A vertex, here as in the arena: mesh.TerrainVertex's 28 bytes. */
	private static final int VERTEX_BYTES = TerrainVertex.BYTES;
	/**
	 * How the structures read a vertex's position: its first four unsigned 16-bit numbers, of which the fourth (the
	 * material) is not used, 28 bytes apart. The card must say it can build from this; see the constructor.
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
	private static final int MOST_INSTANCES = 65536, MOST_BUILDS_A_FRAME = 96, FRAMES = 3, MOST_LIGHTS = 63;
	private static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	/**
	 * What the geometry arena's shared buffers are for, on the Vulkan side: built from and read by address here; drawn
	 * from and copied into and out of by OpenGL.
	 */
	private static final int USE_ARENA = USE_BUILD_INPUT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT
		| VK_BUFFER_USAGE_TRANSFER_DST_BIT;
	private static final int TABLE_ENTRY_BYTES = 32, PUSH_BYTES = 80;
	/**
	 * The late rays' groups (traceLate): three 32-bit numbers, in a buffer of this many bytes, shared with OpenGL, which
	 * writes them and the dispatch reads them.
	 */
	static final int LATE_GROUPS_BYTES = 256;
	private static final int USE_LATE_GROUPS = USE_ARENA | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
	/**
	 * What a dispatch of the ray shader does, in the fourth of its numbers (the shader has the same): the frame's rays, with
	 * 1 for mirrored rays and 2 for bounced light added; the late rays (traceLate); the sun's maps (sunMaps). MODE_BENT is
	 * added to the frame's and the late rays while light through glass is to be bent (setBentLight).
	 */
	private static final int MODE_LATE = 4, MODE_MAPS = 8, MODE_BENT = 16;
	/**
	 * Which part of the frame's rays a pipeline of the ray shader sends (the shader's PART; inSeveralParts): all of them
	 * in one dispatch; all but the mirrored and bounced rays, with the late rays and the sun's maps; the mirrored and
	 * bounced rays alone.
	 */
	static final int PART_WHOLE = 0, PART_FIRST = 1, PART_SECOND = 2, PARTS = 3;
	private static final String[] PART_NAMES = {"traced light", "traced light: sun, lamps, late rays and maps", "traced light: mirrored and bounced rays"};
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
	/**
	 * What the ray shader binds, and what the descriptor set is written with: the top-level structure, the rays' image,
	 * the block atlas, the table of structures, the lights, the mirrored rays' image, the late rays' image, the buffer
	 * the sun's maps are traced into, their views, the lamps' colours' image, what far terrain's rays are told each
	 * frame, and what they are told of the lamps kept (LampKeeping).
	 */
	static final List<DescriptorBinding> BINDINGS = List.of(
		new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
		new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(2, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
		new DescriptorBinding(3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(5, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(6, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(7, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(8, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(9, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(10, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(11, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
	/**
	 * The lamps' colours' image (lampColourImage): two 32-bit whole numbers a pixel, as both APIs name the format. Eight
	 * bytes a pixel, where the rays' images are sixteen.
	 */
	private static final int LAMPS_FORMAT = VK_FORMAT_R32G32_UINT, LAMPS_GL_FORMAT = 0x823C;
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
		private final java.util.function.Supplier<VulkanDevice.Buffer> newBlock;
		private final java.util.function.Consumer<VulkanDevice.Buffer> giveBack;
		private final List<VulkanDevice.Buffer> blocks = new ArrayList<>();
		/** Each block's gaps, offset to size; null for a number whose block has been given back. */
		private final List<TreeMap<Long, Long>> free = new ArrayList<>();
		long used;

		/** @param newBlock makes another buffer of {@code blockBytes}, when no gap in those made so far is large enough */
		Slab(long blockBytes, java.util.function.Supplier<VulkanDevice.Buffer> newBlock) {
			this(blockBytes, newBlock, block -> {});
		}

		/** @param giveBack lets go of a block's buffer, when trim gives one back */
		Slab(long blockBytes, java.util.function.Supplier<VulkanDevice.Buffer> newBlock, java.util.function.Consumer<VulkanDevice.Buffer> giveBack) {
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

		VulkanDevice.Buffer block(int block) {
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
		VulkanDevice.AccelerationStructure structure;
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
	private final StructureBook<Source, Held> sections = StructureBook.inPlace(FRAMES, TracedSun::free, this::destroy);
	private final StructureBook<Source, Held> moving = StructureBook.moving(FRAMES, TracedSun::free, this::destroy);
	/**
	 * Far terrain's patches (farStored): placed once, where they lie, and shown as farShown says. A new mesh does not make a
	 * patch blink out: the old structure is shown until the new one is built.
	 */
	private final StructureBook<Source, Held> far = StructureBook.moving(FRAMES, TracedSun::free, this::destroy);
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
	private record Outsized(VulkanDevice.Buffer buffer, long frame) {}
	private final ArrayDeque<Outsized> outsized = new ArrayDeque<>();
	private boolean arenaFallbackLogged, unsharedMeshLogged;

	/**
	 * Compaction (compact): for each frame in flight, the sections' structures built in it, each to be asked its compacted
	 * size in the query of the same number in that frame's share of the pool; read back and acted on when the same frame
	 * slot comes round again, by when that frame has finished on the GPU.
	 */
	private final VulkanDevice.QueryPool compactedSizes;
	/**
	 * Readings of the GPU's clock through each frame's Vulkan work, for the whole frame's ledger (diag.WholeFrame):
	 * {@link #RAY_STAMPS} through the frame's rays and {@link #LATE_STAMPS} round the late rays, in each frame's slot;
	 * null where the card cannot time its compute work. Taken only while the ledger is running, and read when the slot's
	 * fence has been waited for, so reading never waits.
	 */
	private final VulkanDevice.QueryPool stampPool;
	private static final int RAY_STAMPS = 7, LATE_STAMPS = 2, SLOT_STAMPS = RAY_STAMPS + LATE_STAMPS;
	/** Nanoseconds in one tick of the GPU's clock. */
	private final float stampNanos;
	/** The ledger's frame each slot's rays, and late rays, were submitted in; 0 for not timed. */
	private final long[] stampedFrame = new long[FRAMES], lateStampedFrame = new long[FRAMES];
	/** The parts of the frame's Vulkan work, one for each stretch between two of its readings. */
	private static final int[] RAY_PARTS = {WholeFrame.VK_RAYS_COMPACTION, WholeFrame.VK_RAYS_BUILDS, WholeFrame.VK_RAYS_SHAPES, WholeFrame.VK_RAYS_TOP,
		WholeFrame.VK_RAYS_TRACE, WholeFrame.VK_RAYS_MAPS};
	private final List<List<Held>> toCompact = new ArrayList<>();
	private long compactedTotal;
	private final VulkanDevice.Buffer staging, scratch, instances, indices, table, lights, farFrames;
	private final long stagingAt, instancesAt, tableAt, lightsAt, farFramesAt, scratchAddress, instancesAddress, indicesAddress;
	private final long instancesScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
	private final long tableScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * TABLE_ENTRY_BYTES);
	private final int indexedQuads;
	private final VulkanDevice.AccelerationStructure world;
	private final long worldScratchAddress;
	private final VulkanDevice.Buffer worldStorage, worldScratch;
	private final VkCommandBuffer[] commands, lateCommands;
	/** For each frame in flight: whether the GPU has done with its main work, and with its late rays (traceLate). */
	private final VulkanDevice.Fence[] fences = new VulkanDevice.Fence[FRAMES], lateFences = new VulkanDevice.Fence[FRAMES];
	private final boolean[] fenceInUse = new boolean[FRAMES], lateFenceInUse = new boolean[FRAMES];
	private final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
	private final Gl46Sharing.Semaphore glToVulkan, glToOpenGl;
	/**
	 * The ray shader's pipelines, one for each part of the frame's rays it may be compiled to send (PART_WHOLE,
	 * PART_FIRST, PART_SECOND: the shader's PART), each made when first wanted; and the layout they are made with.
	 */
	private final VulkanDevice.ComputePipeline[][] pipelines = new VulkanDevice.ComputePipeline[PARTS][VARIANTS];
	private final VulkanDevice.DescriptorLayout layout;
	private final VulkanDevice.DescriptorSet set;
	/** The lamps' rays kept where they can be: their pictures, the grids, and what the ray shader is told of them. */
	private final LampKeeping keeping;
	private final VulkanDevice.Sampler sampler;
	private final List<VulkanDevice.Buffer> buffers = new ArrayList<>();
	private final List<GpuBuffer> handed = new ArrayList<>();

	// the entities and the block entities, each as bare corners in a structure of its own (Shapes)
	private final Shapes entities, blockEntities, parts;
	private VulkanDevice.Image atlasImage;
	private VulkanDevice.ImageView atlasView;
	private int width, height, paddedWidth, paddedHeight;
	/**
	 * The size the shared images were made at: the largest padded size asked for since. A smaller size is answered in
	 * their corner (paddedWidth by paddedHeight) and nothing is made again: NVIDIA's OpenGL keeps about the whole of each
	 * texture made on shared memory after it is deleted (driver 621.40), so every image made again at a change of render
	 * scale or window size was memory lost for the session (review VK8).
	 */
	private int madeWidth, madeHeight;
	private VulkanDevice.SharedImage raysImage, mirrorImage, lampsImage;
	private VulkanDevice.ImageView raysView, mirrorView, lampsView;
	private Gl46Sharing.Texture glRays, glMirror, glLamps;
	private GpuTexture raysTexture, mirrorTexture, lampsTexture;
	/**
	 * The mirror image and the lamps' colours' image are made when first wanted (mirrorImage, with traced reflections or
	 * bounced light on; trace, with a lamp to ask about), not with the rays' image: at native 4K they are 142 and 71 MB
	 * (review RT-A8). Until then the shader's bindings for them hold these, of a pixel each, which it never reaches: it
	 * reads and stores the mirror image only when told to mirror or bounce, and stores the lamps' only for a lamp listed.
	 */
	private final VulkanDevice.Image noMirror, noLamps;
	private final VulkanDevice.ImageView noMirrorView, noLampsView;
	/** The shared images made so far, which change hands with OpenGL each frame. */
	private Gl46Sharing.Texture[] handedImages = {};
	/**
	 * How many groups the late rays are sent in (traceLate), three numbers written by OpenGL as it stores their starts
	 * (shaders/trace/late.comp: the image's size in groups once it has stored a start, nothing otherwise) and put back to
	 * nothing here once read; memory shared with OpenGL. Null if it could not be shared: the late rays are then sent over
	 * the whole image every time.
	 */
	private final VulkanDevice.SharedBuffer lateGroupsMemory;
	private final GpuBuffer lateGroups;
	private final List<GpuBuffer> lateHanded;
	/** Whether this frame's top-level structure has been built and late rays may be sent through it (traceLate). */
	private boolean lateAllowed;
	/** Whether light through glass is bent (setBentLight). */
	private boolean bentLight;
	/**
	 * How many of the frame's rays are sent (setRayShares): 0 for every lamp at every pixel, or 1 and 2 for half of them in
	 * turn; and one pixel in how many is sent a bounced ray. Given to the shader in the push constants' two spare numbers,
	 * the sky's colours' fourth (frame.overhead.w and frame.horizon.w).
	 */
	private int lampTurn, bounceShare = 1;
	private float lateTowardsX, lateTowardsY, lateTowardsZ;

	// the sun's maps (sunMaps): where they are traced to, shared with OpenGL, and where each frame's two views go
	private final VulkanDevice.SharedBuffer mapsMemory;
	private final GpuBuffer mapsBuffer;
	private final VulkanDevice.Buffer mapViews;
	private final long mapViewsAt;
	/** The two maps' views for this frame, given by sunMaps; null for no maps this frame. */
	private float[] mapsWanted;
	private float mapsDepthRange;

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
	/** Time spent on the CPU in each part of a frame's work, in nanoseconds, since stats() was last asked. */
	private final long[] spent = new long[5];
	private int spentFrames;
	/** And in sending the late rays (traceLate), and in how many frames they were sent. */
	private long spentLate;
	private int lateFrames;
	private long builtTotal;
	private boolean closed, tooManyLogged, tooManyFarLogged;
	/** Whether the pipeline cache has been written since the tracer started: after its first frame's rays. */
	private boolean pipelineCacheSaved;

	/**
	 * @param pipelineCache where to keep the driver's compiled pipeline between runs, or null for nowhere
	 * @throws IllegalStateException when the machine cannot do it, saying why
	 * @throws LinkageError          when Vulkan or its binding is missing
	 */
	public static TracedSun create(GfxDevice gfx, Path pipelineCache) {
		VulkanDevice vulkan = VulkanDevice.create(pipelineCache);
		try {
			if (!vulkan.rayTracing())
				throw new IllegalStateException("the graphics card has no hardware ray tracing");
			return new TracedSun(gfx, vulkan);
		} catch (RuntimeException | Error e) {
			// (what was made before the failure goes with the device)
			vulkan.closeAfterFailedSetUp();
			throw e;
		}
	}

	private TracedSun(GfxDevice gfx, VulkanDevice vulkan) {
		this.gfx = gfx;
		this.vulkan = vulkan;
		this.device = vulkan.device();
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
		long lightBytes = (long) (MOST_LIGHTS + 1) * 16 * FRAMES;
		lights = nearBuffer("traced light: lights", lightBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		lightsAt = lights.mappedAddress();
		farFrames = nearBuffer("traced light: far terrain's frame", (long) FAR_FRAME_BYTES * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		farFramesAt = farFrames.mappedAddress();
		MemoryUtil.memSet(farFramesAt, 0, (long) FAR_FRAME_BYTES * FRAMES);

		// Every section's quads are indexed the same way (0 1 2, 0 2 3, then the next four), so one list of indices serves all.
		indexedQuads = 1 << 18;
		long indexBytes = (long) indexedQuads * 6 * Integer.BYTES;
		VulkanDevice.Buffer indexStage = buffer("traced light: index upload", indexBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		quadIndices(indexStage.mappedAddress(), indexedQuads);
		indices = buffer("traced light: indices", indexBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commandBuffer, indexStage.handle(), indices.handle(), VkBufferCopy.calloc(1, stack).size(indexBytes));
			}
		});
		// (the copy has been waited for: the upload is not needed again)
		buffers.remove(indexStage);
		indexStage.close();
		indicesAddress = indices.deviceAddress();

		try (MemoryStack stack = MemoryStack.stackPush()) {
			// the top-level structure: made once, large enough for the most sections there may be, and built again every frame
			VkAccelerationStructureGeometryKHR.Buffer geometry = worldGeometry(stack, 0);
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = worldBuild(stack, geometry);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_INSTANCES), sizes);
			worldStorage = buffer("traced light: top-level structure", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			worldScratch = buffer("traced light: top-level build scratch", sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
				false);
			worldScratchAddress = worldScratch.deviceAddress() + 255 & ~255L;
			world = vulkan.createAccelerationStructure("traced light: top-level structure", worldStorage, 0, sizes.accelerationStructureSize(), true);

			compactedSizes = vulkan.createQueryPool("traced light: compacted sizes", VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR, FRAMES * MOST_BUILDS_A_FRAME);
			// (timestamps on every queue that computes, or none: then the ledger has no Vulkan figures for the rays)
			org.lwjgl.vulkan.VkPhysicalDeviceProperties properties = org.lwjgl.vulkan.VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(vulkan.physical(), properties);
			boolean timestamps = properties.limits().timestampComputeAndGraphics();
			stampNanos = properties.limits().timestampPeriod();
			stampPool = timestamps ? vulkan.createQueryPool("traced light: timestamps", VK_QUERY_TYPE_TIMESTAMP, FRAMES * SLOT_STAMPS) : null;
			for (int i = 0; i < FRAMES; i++)
				toCompact.add(new ArrayList<>());
			commands = vulkan.allocateCommandBuffers(FRAMES);
			lateCommands = vulkan.allocateCommandBuffers(FRAMES);
			for (int i = 0; i < FRAMES; i++) {
				fences[i] = vulkan.createFence("traced light: frame in flight " + i);
				lateFences[i] = vulkan.createFence("traced light: late rays in flight " + i);
			}
			toVulkan = vulkan.createSharedSemaphore("traced light: OpenGL to Vulkan");
			toOpenGl = vulkan.createSharedSemaphore("traced light: Vulkan to OpenGL");
			glToVulkan = Gl46Sharing.importSemaphore(toVulkan.windowsHandle());
			glToOpenGl = Gl46Sharing.importSemaphore(toOpenGl.windowsHandle());

			sampler = vulkan.createSampler(new SamplerDesc("traced light: atlas", false, SamplerDesc.Mips.NONE));

			layout = vulkan.descriptorLayout(BINDINGS.toArray(new DescriptorBinding[0]));
			// The pipelines the first traced frame sends its rays with, built now and not in the middle of that frame: the
			// frame's rays in the variant they are sent in (variant) and the late rays' (variant 0), for the parts wanted
			// now (inSeveralParts). Their SPIR-V is built with the mod (ShippedSpirv) and the driver's half is kept in the
			// pipeline cache, so this is quick after the first run on a card. Others, should a switch be thrown, are built
			// when first wanted.
			int variant = variant();
			if (inSeveralParts()) {
				pipeline(PART_FIRST, variant);
				pipeline(PART_SECOND, variant);
				pipeline(PART_FIRST);
			} else {
				pipeline(PART_WHOLE, variant);
				pipeline(PART_WHOLE);
			}
			set = vulkan.createDescriptorSet("traced light", layout);
			set.writeAccelerationStructure(0, world);
			noMirror = placeholder("traced light: no mirrored rays", VK_FORMAT_R32G32B32A32_SFLOAT);
			noMirrorView = vulkan.createImageView("traced light: no mirrored rays", noMirror);
			noLamps = placeholder("traced light: no lamps' colours", LAMPS_FORMAT);
			noLampsView = vulkan.createImageView("traced light: no lamps' colours", noLamps);
			set.writeBuffer(3, table);
			set.writeBuffer(4, lights);
			// The sun's maps: traced here into memory OpenGL reads (a buffer: bytes in order for both APIs, so that which
			// texel is which needs no agreeing on, as it would in a shared image), and the two views they are traced from.
			long mapBytes = (long) SUN_MAP_SIZE * SUN_MAP_SIZE * 2 * Float.BYTES;
			mapsMemory = vulkan.createSharedBuffer(new BufferDesc("traced light: the sun's maps", mapBytes, BufferUsage.GPU_ONLY, MemoryCategory.FRAME), USE_ARENA);
			try {
				mapsBuffer = Gl46Sharing.importEngineBuffer(gfx, "traced light: the sun's maps", mapsMemory.memoryHandle(), mapsMemory.memoryBytes(), mapBytes,
					MemoryCategory.FRAME, () -> {});
			} catch (RuntimeException e) {
				mapsMemory.close();
				throw e;
			}
			mapViews = nearBuffer("traced light: the sun's maps' views", 2L * 64 * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
			mapViewsAt = mapViews.mappedAddress();
			set.writeBuffer(7, mapsMemory);
			set.writeBuffer(8, mapViews);
			set.writeBuffer(10, farFrames);
			keeping = new LampKeeping(vulkan, this::buffer, this::nearBuffer, layout);
			set.writeBuffer(11, keeping.frames());
		}
		// The late rays' groups: memory OpenGL writes and the late rays' dispatch reads its size from (traceLate), put to
		// nothing to begin with. If the card cannot share such memory, the late rays go over the whole image every time.
		VulkanDevice.SharedBuffer groupsMemory = null;
		GpuBuffer groups = null;
		if (vulkan.canShareBuffers(USE_LATE_GROUPS)) {
			try {
				groupsMemory = vulkan.createSharedBuffer(new BufferDesc("traced light: the late rays' groups", LATE_GROUPS_BYTES, BufferUsage.GPU_ONLY, MemoryCategory.FRAME),
					USE_LATE_GROUPS);
				VulkanDevice.SharedBuffer zeroed = groupsMemory;
				vulkan.runAndWait(commandBuffer -> vkCmdFillBuffer(commandBuffer, zeroed.handle(), 0, LATE_GROUPS_BYTES, 0));
				groups = Gl46Sharing.importEngineBuffer(gfx, "traced light: the late rays' groups", groupsMemory.memoryHandle(), groupsMemory.memoryBytes(),
					LATE_GROUPS_BYTES, MemoryCategory.FRAME, () -> {});
			} catch (RuntimeException e) {
				if (groupsMemory != null)
					groupsMemory.close();
				groupsMemory = null;
				groups = null;
				LOGGER.warn("Traced shadows: the late rays' size could not be shared with OpenGL; they are sent over the whole picture every frame", e);
			}
		}
		lateGroupsMemory = groupsMemory;
		lateGroups = groups;
		lateHanded = groups == null ? List.of() : List.of(groups);
		entities = new Shapes("entities'", MASK_ENTITIES, true);
		// (a block entity's faces are wound as the game draws them, outwards, as the terrain's are)
		blockEntities = new Shapes("block entities'", MASK_BLOCK_ENTITIES, false);
		// (what Flywheel turns and moves: closed models whose every face stops light, as an entity's do)
		parts = new Shapes("Flywheel's parts'", MASK_PARTS, true);
		// until the block atlas is given: one white texel, which has no holes
		ByteBuffer white = MemoryUtil.memAlloc(4);
		white.putInt(0, -1);
		setAtlas(white, 1, 1);
		MemoryUtil.memFree(white);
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
		VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
			.geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
		geometry.geometry().instances().sType$Default().arrayOfPointers(false);
		geometry.geometry().instances().data().deviceAddress(instancesAddress + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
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

	private VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry) {
		return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
			.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
			.flags(worldBuildFlags)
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
	private VulkanDevice.Buffer shapesScratch;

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
	 * Shapes given as bare corners (setEntities, setBlockEntities): one bottom-level structure, built again whenever they
	 * are given anew, from a region of GPU memory for each frame in flight; placed where they were taken relative to where
	 * the camera is now, in a bit of the mask of their own. Rays that only ask whether the light is stopped meet them.
	 * Their vertices are positions and nothing more; how each quad looks, when it is given (terrain.ShapeLooks), is kept
	 * beside them and copied each frame into that frame's region of a buffer the ray shader reads by address, which their
	 * table entry gives: mirrored rays meet them by it (meet in the shader). Bounced light passes them by.
	 */
	private final class Shapes {
		final int mask;
		/** How each quad looks, as last given, until they are built: and whether any were given with them. */
		final long lookScratch = MemoryUtil.nmemAlloc((long) MOST_SHAPE_QUADS * ShapeLooks.BYTES);
		final VulkanDevice.Buffer looks;
		final long looksAt, looksAddress;
		boolean looksGiven, looksBuilt;
		/** Where this frame's rays find the looks (in this frame's region: shareLooks), 0 for none. */
		long looksThisFrame;
		/** The bit of the mask they were last given in, and the one they are built in: their own, or MASK_MIRRORED_ONLY. */
		int maskGiven, maskBuilt;
		/** Whether every face stops a ray whichever way it is wound, or only as the terrain's faces do (see the constructor). */
		final boolean twoSided;
		/** Their corners as last given, in ordinary memory, until they are built. */
		final long scratch = MemoryUtil.nmemAlloc((long) MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES);
		final VulkanDevice.Buffer vertices, storage;
		final VulkanDevice.AccelerationStructure structure;
		final long verticesAt, verticesAddress, structureAddress;
		int quads, quadsBuilt;
		/** The frame region their corners were last built from, where they stay until they are built again. */
		int builtSlot;
		boolean changed;
		double anchorX, anchorY, anchorZ;

		/**
		 * @param twoSided whether every face stops every ray, whichever way it is wound. If not, rays that leave by the
		 *                 backs of faces (a lamp's, which start inside its own fitting) pass them, as they pass the
		 *                 terrain's: a lamp whose head a block entity renderer draws then still gives its light, where with
		 *                 every face counted its own head stopped all of it. Rays from the sun count every face either way.
		 */
		Shapes(String label, int mask, boolean twoSided) {
			this.mask = mask;
			this.twoSided = twoSided;
			long bytes = (long) MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES;
			// (read by the lamps' keeping too, by address: LampKeeping marks the shapes' quads in its grid)
			vertices = buffer("traced light: " + label + " corners", bytes * FRAMES, USE_BUILD_INPUT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
			verticesAt = vertices.mappedAddress();
			verticesAddress = vertices.deviceAddress();
			looks = buffer("traced light: " + label + " looks", (long) MOST_SHAPE_QUADS * ShapeLooks.BYTES * FRAMES,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, true);
			looksAt = looks.mappedAddress();
			looksAddress = looks.deviceAddress();
			maskGiven = maskBuilt = mask;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = buildInfo(stack, geometry(stack, 0, MOST_SHAPE_QUADS));
				VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
				vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_SHAPE_QUADS * 2), sizes);
				storage = buffer("traced light: " + label + " structure", sizes.accelerationStructureSize(),
					VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
				shapesScratchFor(sizes.buildScratchSize());
				structure = vulkan.createAccelerationStructure("traced light: " + label + " structure", storage, 0, sizes.accelerationStructureSize(), false);
				structureAddress = structure.address();
			}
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
			geometry.geometry().triangles().vertexData().deviceAddress(verticesAddress + (long) slot * MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES);
			geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
			return geometry;
		}

		private VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry) {
			return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
				.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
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
			quads = corners == null ? 0 : Math.min(Math.max(quadCount, 0), MOST_SHAPE_QUADS);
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

		/** Builds the structure again from what was last given, if they have been given anew since it was last built. */
		void build(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
			if (!changed)
				return;
			changed = false;
			quadsBuilt = quads;
			looksBuilt = looksGiven;
			maskBuilt = maskGiven;
			if (quads == 0)
				return;
			MemoryUtil.memCopy(scratch, verticesAt + (long) slot * MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES, (long) quads * 4 * SHAPE_VERTEX_BYTES);
			builtSlot = slot;
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = buildInfo(stack, geometry(stack, slot, quads));
			build.get(0).dstAccelerationStructure(structure.handle());
			build.get(0).scratchData().deviceAddress(shapesScratchAddress);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(quads * 2);
			vkCmdBuildAccelerationStructuresKHR(commandBuffer, build, stack.pointers(range.address()));
			// (and the next set's build, which writes the same scratch, waits for this one's writing of it)
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR),
				null, null);
		}

		/** Whether they have a structure to be placed this frame (asked once they have been built for it: see trace). */
		boolean placeable() {
			return quadsBuilt > 0;
		}

		/**
		 * As the lamps' keeping reads them (LampKeeping.ShapeSet): where the corners they were last built from are, how many
		 * quads, where they are anchored, and whether they stop lamps' light (not when given to be seen in mirrors alone).
		 */
		LampKeeping.ShapeSet forLamps() {
			return new LampKeeping.ShapeSet(verticesAddress + (long) builtSlot * MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES, quadsBuilt, anchorX, anchorY, anchorZ,
				maskBuilt != MASK_MIRRORED_ONLY, maskBuilt == MASK_ENTITIES);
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
			long region = (long) slot * MOST_SHAPE_QUADS * ShapeLooks.BYTES;
			MemoryUtil.memCopy(lookScratch, looksAt + region, (long) quadsBuilt * ShapeLooks.BYTES);
			looksThisFrame = looksAddress + region;
		}

		/**
		 * Puts them in this frame's top-level structure as instance {@code count}, with their entry in the table beside
		 * them: marked as shapes (SHAPE_ENTRY), and where this frame's rays find how they look (0 where that is not known).
		 * Rays that ask only whether the light is stopped never read it: their geometry is opaque and never asked about.
		 *
		 * @return whether they were put there
		 */
		boolean place(VkAccelerationStructureInstanceKHR.Buffer placed, int count, double cameraX, double cameraY, double cameraZ) {
			if (quadsBuilt == 0 || count >= MOST_INSTANCES)
				return false;
			shapeEntry(tableScratch + (long) count * TABLE_ENTRY_BYTES, looksThisFrame);
			VkAccelerationStructureInstanceKHR instance = placed.get(count);
			MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
			instance.transform()
				.matrix(0, 1).matrix(3, (float) (anchorX - cameraX))
				.matrix(5, 1).matrix(7, (float) (anchorY - cameraY))
				.matrix(10, 1).matrix(11, (float) (anchorZ - cameraZ));
			instance.instanceCustomIndex(count).mask(maskBuilt).flags(twoSided ? VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR : 0).accelerationStructureReference(structureAddress);
			return true;
		}

		void close() {
			// (the buffers are closed with the rest of the tracer's)
			structure.close();
			MemoryUtil.nmemFree(scratch);
			MemoryUtil.nmemFree(lookScratch);
		}
	}

	@Override
	public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			entities.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setBlockEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			blockEntities.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			parts.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, boolean castShadows, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			entities.set(corners, looks, quadCount, castShadows ? MASK_ENTITIES : MASK_MIRRORED_ONLY, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setBlockEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			blockEntities.set(corners, looks, quadCount, MASK_BLOCK_ENTITIES, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setParts(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			parts.set(corners, looks, quadCount, MASK_PARTS, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setAtlas(ByteBuffer pixels, int atlasWidth, int atlasHeight) {
		if (closed)
			return;
		long bytes = (long) atlasWidth * atlasHeight * 4;
		waitForAll();
		VulkanDevice.Buffer stage = buffer("traced light: atlas upload", bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), stage.mappedAddress(), bytes);
		VulkanDevice.Image image = vulkan.createImage("traced light: atlas", atlasWidth, atlasHeight, VK_FORMAT_R8G8B8A8_UNORM,
			VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, MemoryCategory.TEXTURE);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack inner = MemoryStack.stackPush()) {
				VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, inner).sType$Default()
					.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(image.handle());
				barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
				VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, inner);
				region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
				region.imageExtent().set(atlasWidth, atlasHeight, 1);
				vkCmdCopyBufferToImage(commandBuffer, stage.handle(), image.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
				barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
					.newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, barrier);
			}
		});
		VulkanDevice.ImageView view = vulkan.createImageView("traced light: atlas", image);
		set.writeSampledImage(2, view, sampler);
		destroyAtlas();
		atlasImage = image;
		atlasView = view;
		buffers.remove(stage);
		stage.close();
	}

	private void destroyAtlas() {
		if (atlasImage == null)
			return;
		atlasView.close();
		atlasImage.close();
		atlasImage = null;
	}

	@Override
	public GeometryArena.BufferSource meshBuffers() {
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
		if (noFrameInFlight()) {
			destroyBlock(block);
		} else {
			block.freedAtFrame = frame;
			retiredBlocks.add(block);
		}
	}

	private boolean noFrameInFlight() {
		for (int i = 0; i < FRAMES; i++)
			if (fenceInUse[i] && vkGetFenceStatus(device, fences[i].handle()) != VK_SUCCESS
				|| lateFenceInUse[i] && vkGetFenceStatus(device, lateFences[i].handle()) != VK_SUCCESS)
				return false;
		return true;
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

	/** Copies those of these blended quads that colour light to {@code to}, as they are. */
	static void copyTinted(long from, int quads, long to) {
		for (int quad = 0; quad < quads; quad++) {
			long first = from + (long) quad * 4 * VERTEX_BYTES;
			if (tints(first)) {
				MemoryUtil.memCopy(first, to, 4L * VERTEX_BYTES);
				to += 4L * VERTEX_BYTES;
			}
		}
	}

	@Override
	public void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {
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
		keeping.sectionChanged(section);
		if (quads == 0 || quads > indexedQuads) {
			sections.release(section);
			return;
		}
		int bytes = tinted * 4 * VERTEX_BYTES;
		long bytesAt = bytes == 0 ? 0 : MemoryUtil.nmemAlloc(bytes);
		copyTinted(blendedFrom, blendedQuads, bytesAt);
		sections.store(section, new Source(meshAddress, solid, holed, tinted, bytesAt, bytes, false, 0));
	}

	@Override
	public void sectionReleased(long section) {
		if (closed)
			return;
		sectionsVersion++;
		sectionsTouched.add(section);
		sections.release(section);
		keeping.sectionChanged(section);
	}

	@Override
	public void structureStored(long structure, ByteBuffer mesh, int vertexCount, ByteBuffer blended, int blendedCount) {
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

	@Override
	public void farStored(long patch, ByteBuffer mesh, int quadCount, int level, long originX, long originZ) {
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

	@Override
	public void farShown(long patch, int how) {
		if (!closed && farHow.put(patch, how) != how)
			farTouched.add(patch);
	}

	@Override
	public void farReleased(long patch) {
		if (closed)
			return;
		far.release(patch);
		farHow.remove(patch);
		farSize.remove(patch);
		farTouched.add(patch);
	}

	@Override
	public void farCover(ByteBuffer cover, float coverBlocks, float clearBlocks, float topY) {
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

	@Override
	public void structurePlaced(long structure, float[] rotation, double x, double y, double z) {
		if (!closed)
			moving.place(structure, new StructureBook.Placement(rotation, x, y, z));
	}

	@Override
	public void structureReleased(long structure) {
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
	}

	@Override
	public GpuTexture depthImage(int wantedWidth, int wantedHeight) {
		if (closed || wantedWidth <= 0 || wantedHeight <= 0)
			return null;
		if ((wantedWidth != width || wantedHeight != height) && raysImage != null && (wantedWidth + 255 & ~255) <= madeWidth && (wantedHeight + 255 & ~255) <= madeHeight) {
			// fits in the images as they are: answered in their corner, nothing made again (madeWidth)
			width = wantedWidth;
			height = wantedHeight;
			paddedWidth = width + 255 & ~255;
			paddedHeight = height + 255 & ~255;
		} else if (wantedWidth != width || wantedHeight != height) {
			int keepWidth = madeWidth, keepHeight = madeHeight;
			releaseImages();
			width = wantedWidth;
			height = wantedHeight;
			// The images are made a whole number of 256 pixels each way. The two APIs lay an image's memory out in tiles in
			// different orders, and what one stores at a pixel the other finds at some pixel: but only among whole tiles.
			// In the part-tiles along the last rows of an image that was the frame's own size, some pixels one API wrote
			// were ones the other never visited, and the picture had a row of pale rectangles along its top.
			paddedWidth = width + 255 & ~255;
			paddedHeight = height + 255 & ~255;
			// (made large enough for any size asked for so far, each way, so that going back to one makes nothing again)
			madeWidth = Math.max(paddedWidth, keepWidth);
			madeHeight = Math.max(paddedHeight, keepHeight);
			// one image, read and written by both: the rays' starts go in, the answers come back in their places
			raysImage = vulkan.createSharedColourImage("traced light: rays", madeWidth, madeHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
			// (the fill leaves the image in the layout in which it changes hands)
			vulkan.fill(raysImage, 0, 0, 0, 0, null, null);
			raysView = vulkan.createImageView("traced light: rays", raysImage);
			// (the mirror image and the lamps' colours' image are made when first wanted: makeMirrorImage, makeLampsImage)
			set.writeStorageImage(1, raysView);
			set.writeStorageImage(5, noMirrorView);
			// The late rays (traceLate) go in the first image again: by the time they are sent, the frame's own answers have
			// been read (the lighting pass and the steadying of the sun's answer, both in the solid pass), and nothing reads
			// them after; the next frame stores its starts over all of it. That is one image the size of the frame fewer
			// than with a third of their own (142 MB at native 4K).
			set.writeStorageImage(6, raysView);
			set.writeStorageImage(9, noLampsView);
			// 0x8814 is GL_RGBA32F: the same format as OpenGL names it
			glRays = Gl46Sharing.importColourTexture(raysImage.memoryHandle(), raysImage.memoryBytes(), raysImage.dedicated(), madeWidth, madeHeight, 0x8814);
			raysTexture = gfx.importTexture("traced light: rays", glRays.id());
			handImages();
		}
		return raysTexture;
	}

	/**
	 * Makes the mirrored rays' image, exactly as the rays' image is made and at its size, the first time it is wanted. The
	 * descriptor set is written, which no frame in flight may be using, so the GPU is waited for once, as at a change of
	 * size. (Kept from then on with the rays' image: an image made again on shared memory is memory lost on NVIDIA, madeWidth.)
	 */
	private void makeMirrorImage() {
		waitForAll();
		mirrorImage = vulkan.createSharedColourImage("traced light: mirrored rays", madeWidth, madeHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
		vulkan.fill(mirrorImage, 0, 0, 0, 0, null, null);
		mirrorView = vulkan.createImageView("traced light: mirrored rays", mirrorImage);
		set.writeStorageImage(5, mirrorView);
		glMirror = Gl46Sharing.importColourTexture(mirrorImage.memoryHandle(), mirrorImage.memoryBytes(), mirrorImage.dedicated(), madeWidth, madeHeight, 0x8814);
		mirrorTexture = gfx.importTexture("traced light: mirrored rays", glMirror.id());
		handImages();
	}

	/**
	 * Makes the image of the colours stained glass gave each lamp's light (lampColourImage), of half the rays' image's size
	 * a pixel, the first frame there is a lamp to ask about; as makeMirrorImage.
	 */
	private void makeLampsImage() {
		waitForAll();
		lampsImage = vulkan.createSharedColourImage("traced light: lamps' colours", madeWidth, madeHeight, LAMPS_FORMAT);
		vulkan.fill(lampsImage, 0, 0, 0, 0, null, null);
		lampsView = vulkan.createImageView("traced light: lamps' colours", lampsImage);
		set.writeStorageImage(9, lampsView);
		glLamps = Gl46Sharing.importColourTexture(lampsImage.memoryHandle(), lampsImage.memoryBytes(), lampsImage.dedicated(), madeWidth, madeHeight, LAMPS_GL_FORMAT);
		lampsTexture = gfx.importTexture("traced light: lamps' colours", glLamps.id());
		handImages();
	}

	/** Notes which shared images there are, to change hands with OpenGL each frame (handedImages). */
	private void handImages() {
		List<Gl46Sharing.Texture> made = new ArrayList<>(3);
		for (Gl46Sharing.Texture one : new Gl46Sharing.Texture[] {glRays, glMirror, glLamps})
			if (one != null)
				made.add(one);
		handedImages = made.toArray(new Gl46Sharing.Texture[0]);
	}

	/** An image of one pixel in the general layout, for a storage binding whose image is not made yet (noMirror). */
	private VulkanDevice.Image placeholder(String label, int format) {
		VulkanDevice.Image image = vulkan.createImage(label, 1, 1, format, VK_IMAGE_USAGE_STORAGE_BIT, MemoryCategory.FRAME);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack inner = MemoryStack.stackPush()) {
				VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, inner).sType$Default()
					.dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(image.handle());
				barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, barrier);
			}
		});
		return image;
	}

	@Override
	public int[] imageExtent(GpuTexture image) {
		return new int[] {paddedWidth, paddedHeight};
	}

	@Override
	public GpuTexture mirrorImage() {
		if (closed || raysImage == null)
			return null;
		if (mirrorImage == null)
			makeMirrorImage();
		return mirrorTexture;
	}

	@Override
	public GpuTexture lampColourImage() {
		return closed ? null : lampsTexture;
	}

	@Override
	public void setBentLight(boolean on) {
		bentLight = on;
	}

	@Override
	public void setFaintLamps(float share) {
		keeping.faintSetting = Math.max(0, Math.min(1, share));
	}

	@Override
	public void setRayShares(int lampTurn, int bounceShare) {
		this.lampTurn = Math.max(0, Math.min(2, lampTurn));
		this.bounceShare = Math.max(1, Math.min(4, bounceShare));
	}

	/**
	 * Whether the frame's rays are sent in two dispatches, each by a pipeline of its own: the mirrored and bounced rays
	 * (PART_SECOND), then the rest (PART_FIRST), which also sends the late rays and traces the sun's maps. They were one
	 * dispatch of one shader that did everything, and a GPU gives every thread of a shader as many registers as its
	 * deepest path needs, here the mirrored ray's (a meeting, the way through glass face by face, far terrain, the sun
	 * at what it met): every lamp's and sun's ray was sent by threads sized for that, so fewer of them could be in
	 * flight at once to hide how long a ray takes (docs/phases/15-cost-of-the-frames-rays.md). The same answers either
	 * way. Read every frame: {@code -Daetheris.raysOnePass=true}, or the dev remote's {@code prop aetheris.raysOnePass
	 * true}, sends them in one dispatch as before, to compare.
	 */
	static boolean inSeveralParts() {
		return !Boolean.getBoolean("aetheris.raysOnePass");
	}

	/**
	 * The ray shader's text for one part of the frame's rays (the shader's PART) and one variant: with the lamps' walk for
	 * every kept lamp's ray, or without it (VARIANT_NO_WALK, as by default: LampKeeping.WALK).
	 */
	static String shaderSource(int part, int variant) {
		return shaderSource(part, variant, Boolean.getBoolean("aetheris.devMirrorDebug"));
	}

	/** The same, with the mirror's debug picture on or off (-Daetheris.devMirrorDebug, a dev run's: it is not shipped). */
	static String shaderSource(int part, int variant, boolean debugMirror) {
		return SHADER.replace("%DEBUG_MIRROR%", debugMirror ? "true" : "false").replace("%PART%", Integer.toString(part))
			.replace("%WALK%", (variant & VARIANT_NO_WALK) != 0 ? "0" : "1");
	}

	/** The variants of the ray shader: with the walk (0) or without it (shaderSource). */
	static final int VARIANT_NO_WALK = 1, VARIANTS = 2;

	/** The variant the frame's rays are sent by this frame: without the walk unless it is asked for. */
	static int variant() {
		return LampKeeping.walkOn() ? 0 : VARIANT_NO_WALK;
	}

	/**
	 * The pipeline for one part of the frame's rays in variant 0, with the walk compiled in: the late rays' (which ask
	 * nothing of the lamps kept, so that the walk in it is never run).
	 */
	private VulkanDevice.ComputePipeline pipeline(int part) {
		return pipeline(part, 0);
	}

	/** The pipeline for one part of the frame's rays and one variant, made when first wanted. */
	private VulkanDevice.ComputePipeline pipeline(int part, int variant) {
		if (pipelines[part][variant] == null) {
			// (built with the mod: ShippedSpirv; compiled here only for a dev variant, in a dev run)
			ByteBuffer spirv = ShippedSpirv.compute("traced light", shaderSource(part, variant));
			try {
				pipelines[part][variant] = vulkan.computePipeline(PART_NAMES[part], spirv, layout, PUSH_BYTES);
			} finally {
				MemoryUtil.memFree(spirv);
			}
		}
		return pipelines[part][variant];
	}

	private void releaseImages() {
		if (raysImage == null)
			return;
		waitForAll();
		glRays.close();
		raysView.close();
		raysImage.close();
		if (mirrorImage != null) {
			glMirror.close();
			mirrorView.close();
			mirrorImage.close();
		}
		if (lampsImage != null) {
			glLamps.close();
			lampsView.close();
			lampsImage.close();
		}
		raysImage = mirrorImage = lampsImage = null;
		raysView = mirrorView = lampsView = null;
		glRays = glMirror = glLamps = null;
		raysTexture = mirrorTexture = lampsTexture = null;
		handedImages = new Gl46Sharing.Texture[0];
		width = height = 0;
	}

	private void waitForAll() {
		// (while closing, an error here is not raised: a device that has been lost must still be let go of)
		int waited = vkQueueWaitIdle(vulkan.queue());
		if (!closed)
			check(waited, "waiting for the GPU");
		for (int i = 0; i < FRAMES; i++)
			fenceInUse[i] = lateFenceInUse[i] = false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer all = stack.mallocLong(FRAMES * 2);
			for (int i = 0; i < FRAMES; i++) {
				all.put(i, fences[i].handle());
				all.put(FRAMES + i, lateFences[i].handle());
			}
			int reset = vkResetFences(device, all);
			if (!closed)
				check(reset, "resetting fences");
		}
	}

	@Override
	public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY, float cameraFractionZ,
		float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount, float[] mirrorLight) {
		if (closed || raysImage == null)
			return null;
		// (before anything of this frame's is recorded: the descriptor set is written)
		if (lightCount > 0 && lampsImage == null)
			makeLampsImage();
		frame++;
		int slot = frame % FRAMES;
		long t0 = System.nanoTime();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (fenceInUse[slot]) {
				WholeFrame.enter(WholeFrame.WAIT_TRACER_FRAME);
				check(vkWaitForFences(device, stack.longs(fences[slot].handle()), true, 2_000_000_000L), "waiting for an earlier frame");
				WholeFrame.leave(WholeFrame.WAIT_TRACER_FRAME);
				check(vkResetFences(device, stack.longs(fences[slot].handle())), "resetting a fence");
				fenceInUse[slot] = false;
				// (that frame's work is finished: its readings of the GPU's clock are there)
				readStamps(stack, slot * SLOT_STAMPS, RAY_STAMPS, stampedFrame[slot], RAY_PARTS);
			}
			// (and for that frame's late rays, which read the same structures and the same region of the table)
			if (lateFenceInUse[slot]) {
				WholeFrame.enter(WholeFrame.WAIT_TRACER_LATE);
				check(vkWaitForFences(device, stack.longs(lateFences[slot].handle()), true, 2_000_000_000L), "waiting for an earlier frame's late rays");
				WholeFrame.leave(WholeFrame.WAIT_TRACER_LATE);
				check(vkResetFences(device, stack.longs(lateFences[slot].handle())), "resetting a fence");
				lateFenceInUse[slot] = false;
				readStamps(stack, slot * SLOT_STAMPS + RAY_STAMPS, LATE_STAMPS, lateStampedFrame[slot], LATE_PARTS);
			}
			WholeFrame.enter(WholeFrame.TRACER_FREEING);
			lateAllowed = false;
			// what was let go three frames ago is in no frame the GPU still has
			sections.frame(frame);
			moving.frame(frame);
			far.frame(frame);
			while (!retiredBlocks.isEmpty() && frame - retiredBlocks.peekFirst().freedAtFrame >= FRAMES)
				destroyBlock(retiredBlocks.pollFirst());
			while (!outsized.isEmpty() && frame - outsized.peekFirst().frame() >= FRAMES)
				giveBack(outsized.pollFirst().buffer());
			// (blocks of structures that have emptied, as compacted copies take the first builds' places, go back to the card)
			builtStructures.trim(1);
			compactedStructures.trim(1);
			largeStructures.trim(0);
			farVertices.trim(1);
			farRecords.trim(1);
			WholeFrame.leave(WholeFrame.TRACER_FREEING);

			WholeFrame.enter(WholeFrame.TRACER_BUILDING);
			long t1 = System.nanoTime();
			VkCommandBuffer commandBuffer = commands[slot];
			check(vkResetCommandBuffer(commandBuffer, 0), "resetting a command buffer");
			check(vkBeginCommandBuffer(commandBuffer, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning a command buffer");
			// Nothing of this frame's may begin until everything of the last frame's has finished: the top-level structure,
			// the scratch memory and the slabs are written again by this frame.
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT),
				null, null);
			// (the GPU's clock through the frame's work, while the whole frame is being told: at its start and after each part)
			boolean stamping = stampPool != null && WholeFrame.on();
			stampedFrame[slot] = stamping ? WholeFrame.frame() : 0;
			int stampAt = slot * SLOT_STAMPS;
			if (stamping) {
				vkCmdResetQueryPool(commandBuffer, stampPool.handle(), stampAt, RAY_STAMPS);
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt);
			}
			compact(commandBuffer, stack, slot);
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 1);
			boolean fromArena = build(commandBuffer, slot);
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 2);
			entities.build(commandBuffer, stack, slot);
			blockEntities.build(commandBuffer, stack, slot);
			parts.build(commandBuffer, stack, slot);
			// (and how they look, where this frame's mirrored rays read it)
			entities.shareLooks(slot);
			blockEntities.shareLooks(slot);
			parts.shareLooks(slot);
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 3);
			WholeFrame.leave(WholeFrame.TRACER_BUILDING);

			WholeFrame.enter(WholeFrame.TRACER_PLACING);
			long t2 = System.nanoTime();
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
			int shapes = (entities.placeable() ? 1 : 0) + (blockEntities.placeable() ? 1 : 0) + (parts.placeable() ? 1 : 0);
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
			// over in one go (written field by field into the memory the GPU reads, four thousand instances took 1.6 ms)
			int movingFrom = count;
			placedCount = count;
			VkAccelerationStructureInstanceKHR.Buffer placed = VkAccelerationStructureInstanceKHR.create(instancesScratch, MOST_INSTANCES);
			moving.forEachShown((structure, one, where) -> {
				VkAccelerationStructureInstanceKHR instance = place(placed, one);
				if (instance != null)
					placeMoving(instance.transform().address(), where, cameraX, cameraY, cameraZ);
			});
			count = placedCount;
			// the entities, the block entities and Flywheel's parts, placed where they were taken relative to where the camera is now
			if (entities.place(placed, count, cameraX, cameraY, cameraZ))
				count++;
			if (blockEntities.place(placed, count, cameraX, cameraY, cameraZ))
				count++;
			if (parts.place(placed, count, cameraX, cameraY, cameraZ))
				count++;
			writeFarFrame(slot, cameraY, cameraBlockX, cameraBlockY, cameraBlockZ, cameraFractionX, cameraFractionY, cameraFractionZ);
			MemoryUtil.memCopy(instancesScratch + (long) movingFrom * VkAccelerationStructureInstanceKHR.SIZEOF,
				instancesRegion + (long) movingFrom * VkAccelerationStructureInstanceKHR.SIZEOF, (long) (count - movingFrom) * VkAccelerationStructureInstanceKHR.SIZEOF);
			MemoryUtil.memCopy(tableScratch + (long) movingFrom * TABLE_ENTRY_BYTES, tableRegion + (long) movingFrom * TABLE_ENTRY_BYTES,
				(long) (count - movingFrom) * TABLE_ENTRY_BYTES);
			int lit = Math.min(lightCount, MOST_LIGHTS);
			long lightsTo = lightsAt + (long) slot * (MOST_LIGHTS + 1) * 16;
			for (int i = 0; i < lit * 4; i++)
				MemoryUtil.memPutFloat(lightsTo + i * 4L, lightPlaces[i]);
			boolean tracing = count > 0;
			// A frame that builds a section's structure reads the arena, which OpenGL writes: it waits for OpenGL as a frame
			// that traces does, so that it finds there what OpenGL wrote, and OpenGL waits for it before writing there
			// again. (One that builds a section has that section to place, so traces too; this says it outright.)
			boolean handOver = tracing || fromArena;
			WholeFrame.leave(WholeFrame.TRACER_PLACING);
			WholeFrame.enter(WholeFrame.TRACER_RECORDING);
			long t3 = System.nanoTime();
			if (tracing) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild = worldBuild(stack, worldGeometry(stack, slot));
				worldBuild.get(0).dstAccelerationStructure(world.handle());
				worldBuild.get(0).scratchData().deviceAddress(worldScratchAddress);
				VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(count);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, worldBuild, stack.pointers(range.address()));
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
					null, null);
				if (stamping)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 4);
				ByteBuffer push = stack.malloc(PUSH_BYTES);
				push.putFloat(0, towardsLightX).putFloat(4, towardsLightY).putFloat(8, towardsLightZ).putFloat(12, frame & 255);
				push.putInt(16, slot * MOST_INSTANCES).putInt(20, slot * (MOST_LIGHTS + 1)).putInt(24, lit)
					.putInt(28, (mirrorLight != null ? (int) mirrorLight[10] : 0) | (bentLight ? MODE_BENT : 0));
				for (int i = 0; i < 9; i++)
					push.putFloat(32 + (i / 3) * 16 + (i % 3) * 4, mirrorLight != null ? mirrorLight[i] : 0);
				push.putFloat(44, mirrorLight != null ? mirrorLight[9] : 0);
				// (the two spare numbers: how many lamps' and bounced rays are sent, setRayShares)
				push.putFloat(60, lampTurn).putFloat(76, bounceShare);
				// (in two parts, inSeveralParts: the mirrored and bounced rays first, where there are any to send, and the rest
				// once they have read the starts the rest write their answers over; or all in one, as before)
				boolean several = inSeveralParts();
				int variant = variant();
				VulkanDevice.ComputePipeline frameRays = pipeline(several ? PART_FIRST : PART_WHOLE, variant);
				// The lamps' rays kept (LampKeeping; docs/phases/15-the-lamps-rays.md): the sections' bits made again, the
				// shapes' grid, the lamps' pictures to make; all of it before the frame's rays that read it, and within the
				// stretch the report gives as the frame's rays, so that it is counted with them.
				List<LampKeeping.ShapeSet> shapeSets = List.of(entities.forLamps(), blockEntities.forLamps(), parts.forLamps());
				if (keeping.record(commandBuffer, stack, new LampKeeping.Frame(slot, frame, LampKeeping.on(), cameraBlockX, cameraBlockY, cameraBlockZ, cameraX, cameraY,
					cameraZ, lightPlaces, lit), set, sections, moving, shapeSets, frameRays, push))
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
						VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
				if (several && mirrorLight != null && ((int) mirrorLight[10] & 3) != 0) {
					VulkanDevice.ComputePipeline second = pipeline(PART_SECOND, variant);
					vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, second.handle());
					vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, second.layout(), 0, stack.longs(set.handle()), null);
					vkCmdPushConstants(commandBuffer, second.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
					vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, null);
				}
				vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, frameRays.handle());
				vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, frameRays.layout(), 0, stack.longs(set.handle()), null);
				vkCmdPushConstants(commandBuffer, frameRays.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
				// (what the rays counted of each lamp's reach, for the CPU: LampKeeping)
				keeping.afterRays(commandBuffer, stack, slot);
				if (stamping)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 5);
				// The sun's maps, when they were asked for: a ray from each texel of each, from the map's sunward side away
				// from the sun, and how far it went before it met something, as the map's depth (sunMaps).
				if (mapsWanted != null) {
					long viewsTo = mapViewsAt + (long) slot * 2 * 64;
					for (int i = 0; i < 32; i++)
						MemoryUtil.memPutFloat(viewsTo + i * 4L, mapsWanted[i]);
					push.putInt(20, slot * 2).putInt(24, SUN_MAP_SIZE).putInt(28, MODE_MAPS).putFloat(32, mapsDepthRange);
					vkCmdPushConstants(commandBuffer, frameRays.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
					vkCmdDispatch(commandBuffer, SUN_MAP_SIZE / 8, SUN_MAP_SIZE * 2 / 8, 1);
				}
				lateAllowed = true;
				lateTowardsX = towardsLightX;
				lateTowardsY = towardsLightY;
				lateTowardsZ = towardsLightZ;
			}
			mapsWanted = null;
			if (stamping) {
				// (a frame with nothing to trace has its last three readings together: no top level, no rays, no maps)
				for (int at = tracing ? 6 : 4; at < RAY_STAMPS; at++)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + at);
			}
			check(vkEndCommandBuffer(commandBuffer), "ending a command buffer");
			WholeFrame.leave(WholeFrame.TRACER_RECORDING);

			VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commandBuffer));
			if (handOver) {
				// OpenGL says it has finished storing the rays' starts, and writing the meshes the arena holds; Vulkan starts
				// when the GPU has; and says when it is done
				WholeFrame.enter(WholeFrame.HAND_RAYS_OUT);
				glToVulkan.signal(handedBuffers(), handedImages);
				WholeFrame.leave(WholeFrame.HAND_RAYS_OUT);
				submit.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(toVulkan.semaphore()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
					.pSignalSemaphores(stack.longs(toOpenGl.semaphore()));
			}
			WholeFrame.enter(WholeFrame.TRACER_SUBMITTING);
			check(vkQueueSubmit(vulkan.queue(), submit, fences[slot].handle()), "submitting the frame's rays");
			WholeFrame.leave(WholeFrame.TRACER_SUBMITTING);
			fenceInUse[slot] = true;
			// (the pipelines built for it are written to the cache's file now, and not only when the device closes, which a
			// game that crashes or is killed never reaches)
			if (!pipelineCacheSaved) {
				pipelineCacheSaved = true;
				vulkan.savePipelineCacheNow();
			}
			long t4 = System.nanoTime();
			if (handOver) {
				WholeFrame.enter(WholeFrame.HAND_RAYS_BACK);
				glToOpenGl.waitFor(handedBuffers(), handedImages);
				WholeFrame.leave(WholeFrame.HAND_RAYS_BACK);
			}
			long t5 = System.nanoTime();
			spent[0] += t1 - t0;
			spent[1] += t2 - t1;
			spent[2] += t3 - t2;
			spent[3] += t4 - t3;
			spent[4] += t5 - t4;
			spentFrames++;
			return tracing ? raysTexture : null;
		}
	}

	private static final int[] LATE_PARTS = {WholeFrame.VK_LATE};

	/**
	 * Gives the ledger the GPU's time for each part of work submitted in {@code frameNumber}, from {@code count} readings
	 * starting at {@code first}: the stretch between each two belongs to the next of {@code parts}. Only once the work's
	 * fence has been waited for, so the readings are there; should one not be (Vulkan says so, never waiting), none is given.
	 */
	private void readStamps(MemoryStack stack, int first, int count, long frameNumber, int[] parts) {
		if (stampPool == null || frameNumber <= 0)
			return;
		try (MemoryStack inner = stack.push()) {
			LongBuffer stamps = inner.mallocLong(count);
			if (vkGetQueryPoolResults(device, stampPool.handle(), first, count, stamps, Long.BYTES, VK_QUERY_RESULT_64_BIT) != VK_SUCCESS)
				return;
			for (int i = 1; i < count; i++) {
				long ticks = stamps.get(i) - stamps.get(i - 1);
				if (ticks >= 0)
					WholeFrame.vulkan(frameNumber, parts[i - 1], (long) (ticks * (double) stampNanos));
			}
		}
	}

	/** The buffers that change hands between the APIs with each frame's work: the arena's, and the sun's maps. */
	private List<GpuBuffer> handedBuffers() {
		handed.clear();
		handed.addAll(arenaBlocks.keySet());
		handed.add(mapsBuffer);
		return handed;
	}

	@Override
	public GpuBuffer sunMaps(float[] fromMaps, float depthRange) {
		if (closed)
			return null;
		mapsWanted = fromMaps;
		mapsDepthRange = depthRange;
		return mapsBuffer;
	}

	/** The first image again: see depthImage. */
	@Override
	public GpuTexture lateImage() {
		return closed ? null : raysTexture;
	}

	@Override
	public GpuBuffer lateGroups() {
		return closed ? null : lateGroups;
	}

	@Override
	public GpuTexture traceLate() {
		if (closed || !lateAllowed || raysImage == null)
			return null;
		long started = System.nanoTime();
		lateAllowed = false;
		int slot = frame % FRAMES;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			WholeFrame.enter(WholeFrame.TRACER_LATE_RECORDING);
			VkCommandBuffer commandBuffer = lateCommands[slot];
			check(vkResetCommandBuffer(commandBuffer, 0), "resetting a command buffer");
			check(vkBeginCommandBuffer(commandBuffer, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning a command buffer");
			boolean stamping = stampPool != null && WholeFrame.on();
			lateStampedFrame[slot] = stamping ? WholeFrame.frame() : 0;
			int stampAt = slot * SLOT_STAMPS + RAY_STAMPS;
			if (stamping)
				vkCmdResetQueryPool(commandBuffer, stampPool.handle(), stampAt, LATE_STAMPS);
			// (after everything of this frame's main work: the top-level structure it built is what these rays go through; and
			// after the last frame's late groups were put back to nothing, though OpenGL has written them since)
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT),
				null, null);
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt);
			ByteBuffer push = stack.calloc(PUSH_BYTES);
			push.putFloat(0, lateTowardsX).putFloat(4, lateTowardsY).putFloat(8, lateTowardsZ).putFloat(12, frame & 255);
			push.putInt(16, slot * MOST_INSTANCES).putInt(28, MODE_LATE | (bentLight ? MODE_BENT : 0));
			// (sent by the pipeline that sends the frame's sun and lamps' rays, which has the late rays in it)
			VulkanDevice.ComputePipeline lateRays = pipeline(inSeveralParts() ? PART_FIRST : PART_WHOLE);
			vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, lateRays.handle());
			vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, lateRays.layout(), 0, stack.longs(set.handle()), null);
			vkCmdPushConstants(commandBuffer, lateRays.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
			if (lateGroupsMemory != null) {
				// As many groups as OpenGL said: the whole image once it stored a start, none in a frame with nothing to send
				// a late ray from (no water or glass in sight, nothing drawn over the terrain), which then costs no pass over
				// the image. The count is put back to nothing for the next frame once it has been read.
				vkCmdDispatchIndirect(commandBuffer, lateGroupsMemory.handle(), 0);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, null);
				vkCmdFillBuffer(commandBuffer, lateGroupsMemory.handle(), 0, LATE_GROUPS_BYTES, 0);
			} else {
				vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
			}
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 1);
			check(vkEndCommandBuffer(commandBuffer), "ending a command buffer");
			WholeFrame.leave(WholeFrame.TRACER_LATE_RECORDING);
			// OpenGL has stored the late rays' starts and their groups; Vulkan answers in the same image and hands both back
			WholeFrame.enter(WholeFrame.HAND_LATE_OUT);
			glToVulkan.signal(glRays, lateHanded);
			WholeFrame.leave(WholeFrame.HAND_LATE_OUT);
			VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commandBuffer)).waitSemaphoreCount(1)
				.pWaitSemaphores(stack.longs(toVulkan.semaphore())).pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
				.pSignalSemaphores(stack.longs(toOpenGl.semaphore()));
			WholeFrame.enter(WholeFrame.TRACER_LATE_SUBMITTING);
			check(vkQueueSubmit(vulkan.queue(), submit, lateFences[slot].handle()), "submitting the late rays");
			WholeFrame.leave(WholeFrame.TRACER_LATE_SUBMITTING);
			lateFenceInUse[slot] = true;
			WholeFrame.enter(WholeFrame.HAND_LATE_BACK);
			glToOpenGl.waitFor(glRays, lateHanded);
			WholeFrame.leave(WholeFrame.HAND_LATE_BACK);
			spentLate += System.nanoTime() - started;
			lateFrames++;
			return raysTexture;
		}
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
	 * How many instances of a top-level structure are left for sections once the shapes (the entities, the block entities
	 * and Flywheel's parts, one instance each when they have any) and the moving structures placed have theirs.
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
	 * Puts far terrain's patches into this frame's top-level structure from instance {@code count} on, those hidden left
	 * out, as many as there is room for (bringFarUpToDate says how each is put there). When there is not room for all of
	 * them, those nearest the camera over the ground have it: the run is put in that order first.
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
		int fits = farCovered ? Math.max(Math.min(farRun.count(), room - count), 0) : 0;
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
		farRun.writeTo(slot, fits, instancesRegion, tableRegion);
		farPlaced = fits;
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
	private void compact(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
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
				VulkanDevice.AccelerationStructure smaller = vulkan.createAccelerationStructure("traced light: a structure, compacted",
					compactedStructures.block((int) at[0]), at[1], compactedBytes, false);
				vkCmdCopyAccelerationStructureKHR(commandBuffer, copy.src(one.structure.handle()).dst(smaller.handle()));
				// the first build goes when no frame can be reading it; the section is the copy from this frame on
				Held first = new Held();
				first.structure = one.structure;
				first.structureSlab = one.structureSlab;
				first.structureBlock = one.structureBlock;
				first.structureOffset = one.structureOffset;
				first.structureBytes = one.structureBytes;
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
	private VulkanDevice.Buffer structureBlock(String label, long bytes) {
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
	private VulkanDevice.Buffer outsized(String label, long bytes, int usage, boolean hostVisible) {
		VulkanDevice.Buffer made = buffer(label, bytes, usage, hostVisible);
		outsized.add(new Outsized(made, frame));
		return made;
	}

	/**
	 * Builds the structures waiting, sections' first and then moving ones', as many as this frame has room for; what is
	 * to be copied (stained glass, moving structures' meshes) goes to the GPU first.
	 *
	 * @return whether any was built from the geometry arena's memory
	 */
	private boolean build(VkCommandBuffer commandBuffer, int slot) {
		if (sections.nextPending() == null && moving.nextPending() == null && far.nextPending() == null)
			return false;
		long stagingSlot = STAGING_BYTES / FRAMES, stagingFrom = slot * stagingSlot;
		int most = MOST_BUILDS_A_FRAME;
		// (three geometries a structure at most: its solid quads, those with holes, and its stained glass)
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(most * 3);
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds = VkAccelerationStructureBuildGeometryInfoKHR.calloc(most);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(most * 3);
		PointerBuffer rangePointers = MemoryUtil.memAllocPointer(most);
		boolean fromArena = false;
		List<Held> compacting = toCompact.get(slot);
		compacting.clear();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			long staged = 0, scratched = 0;
			int count = 0, farTriangles = 0;
			building:
			// (far terrain's patches last, and no more of them a frame than FAR_TRIANGLES_A_FRAME, but always one)
			for (StructureBook<Source, Held> book : List.of(sections, moving, far)) {
				StructureBook.Pending<Source> next;
				while (count < most && (next = book.nextPending()) != null) {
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
								VulkanDevice.Buffer own = outsized("traced light: staging for one large structure", source.bytes(), VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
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
						build.dstAccelerationStructure(made.structure.handle());
						if (scratchRoom == ROOM_OWN) {
							VulkanDevice.Buffer own = outsized("traced light: build scratch for one large structure", scratchNeeded + 256,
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
						// (in the top-level structure from this very frame: the build is in the same commands, before it)
						book.built(next, made);
						touched(made);
						// (and in the lamps' grid, and the lamps near it to be pictured again: LampKeeping)
						if (book == sections)
							keeping.sectionChanged(made.key);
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
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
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
		}
		return fromArena;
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

	@Override
	public String stats() {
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
		double frames = Math.max(spentFrames, 1) * 1.0e6;
		String said = String.format(Locale.ROOT,
			"traced light: %,d sections and %,d moving structures (%,d triangles) held, %,d waiting, %,d built in all; terrain read where it lies in %d MB of shared "
				+ "buffers (%d of them), %d MB copied (stained glass and moving structures); structures %d MB as built, %d MB now (%,d of %,d sections compacted, "
				+ "%,d compacted in all), %d MB in use of %d MB held; CPU ms a frame: %.3f waiting for an earlier frame, "
				+ "%.3f building, %.3f placing structures, %.3f recording and submitting, %.3f handing back to OpenGL; late rays in %d of %d frames, "
				+ "%.3f ms a frame they were sent (recording, submitting and both hand-overs)",
			sections.builtCount(), moving.builtCount(), quads * 2, sections.waitingCount() + moving.waitingCount(), builtTotal, shared >> 20, arenaBlocks.size(),
			vertices.used >> 20, built >> 20, now >> 20, compacted, sections.builtCount(), compactedTotal,
			builtStructures.used + compactedStructures.used + largeStructures.used >> 20, builtStructures.held() + compactedStructures.held() + largeStructures.held() >> 20,
			spent[0] / frames, spent[1] / frames, spent[2] / frames, spent[3] / frames, spent[4] / frames, lateFrames, spentFrames,
			spentLate / (Math.max(lateFrames, 1) * 1.0e6));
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
				"; far terrain: %,d patches (%,d triangles) held, %d placed last frame, %,d waiting; %d MB of their records, %d MB of vertices being built from, structures %d MB as built, %d MB now (%,d compacted)",
				far.builtCount(), farQuads * 2, farPlaced, far.waitingCount(), farRecords.used >> 20, farVertices.used >> 20, farBuilt >> 20, farNow >> 20, farCompacted);
		}
		said += "; " + keeping.stats();
		java.util.Arrays.fill(spent, 0);
		spentFrames = 0;
		spentLate = 0;
		lateFrames = 0;
		return said;
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		// OpenGL may still be copying the terrain's meshes out of the shared buffers (the renderer moves them back into the
		// device's own before closing this): it finishes first, and then so does Vulkan.
		Gl46Sharing.finish();
		vkQueueWaitIdle(vulkan.queue());
		releaseImages();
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
		compactedSizes.close();
		if (stampPool != null)
			stampPool.close();
		// (OpenGL lets go of its share of the maps' memory first)
		mapsBuffer.close();
		mapsMemory.close();
		if (lateGroups != null) {
			lateGroups.close();
			lateGroupsMemory.close();
		}
		entities.close();
		blockEntities.close();
		parts.close();
		// (the pipeline and its layouts are the device's, and go with it)
		set.close();
		sampler.close();
		destroyAtlas();
		noMirrorView.close();
		noMirror.close();
		noLampsView.close();
		noLamps.close();
		for (VulkanDevice.Fence fence : fences)
			fence.close();
		for (VulkanDevice.Fence fence : lateFences)
			fence.close();
		glToVulkan.close();
		glToOpenGl.close();
		toVulkan.close();
		toOpenGl.close();
		MemoryUtil.nmemFree(instancesScratch);
		MemoryUtil.nmemFree(tableScratch);
		sectionRun.close();
		farRun.close();
		for (VulkanDevice.Buffer made : buffers)
			made.close();
		buffers.clear();
		// anything not closed above is let go of by the device too, and named in the log as forgotten
		vulkan.close();
	}

	/**
	 * A buffer with memory of its own, closed when this is. One the CPU writes is mapped for its life and counted as
	 * staging; one in the card's own memory is counted as mesh (vertices, structures and the scratch to build them).
	 */
	private VulkanDevice.Buffer buffer(String label, long bytes, int usage, boolean hostVisible) {
		VulkanDevice.Buffer made = vulkan.createBuffer(new BufferDesc(label, bytes, hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY,
			hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage);
		buffers.add(made);
		return made;
	}

	/**
	 * A buffer the CPU writes and the ray shader reads often, never read back: in the card's own memory where the CPU can
	 * write that (VulkanDevice.createNearBuffer; review LMP13). The hostVisible argument is there to fit BufferMaker.
	 */
	private VulkanDevice.Buffer nearBuffer(String label, long bytes, int usage, boolean hostVisible) {
		VulkanDevice.Buffer made = vulkan.createNearBuffer(new BufferDesc(label, bytes, BufferUsage.CPU_WRITE_PERSISTENT, MemoryCategory.STAGING), usage);
		buffers.add(made);
		return made;
	}

	/** A block of the structures' slab that holds nothing any more, given back (Slab.trim). */
	private void giveBack(VulkanDevice.Buffer block) {
		buffers.remove(block);
		block.close();
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing);
	}

	/**
	 * For each pixel the image holds a start for: rays towards the sun or moon, and a ray from each light source in
	 * reach. The answers go back into the same pixel: in red, green and blue a bit for each light that reaches the place
	 * (twenty-one lights a channel, as whole numbers), and above red's how many lamps are listed in the lamps' colours'
	 * image, which is written in the same pixel (lampColourImage); and in alpha how much of the sun's light arrives, with
	 * the colours glass gave it and the rest of the lamps' light.
	 * <p>
	 * The text is the file shaders/vk/traced_light.comp, with LampKeeping's part of it (LampKeeping.RAY_SOURCE) put in
	 * the place marked %LAMP_RAYS%: held as a file it can be read and edited as GLSL, which a Java string could not be.
	 * Before it is compiled, shaderSource fills in the part of the frame's rays and the variant; the variants a game
	 * without dev switches uses are compiled when the mod is built (ShippedSpirv).
	 */
	private static final String SHADER =VulkanShaderFiles.read("traced_light.comp").replace("%LAMP_RAYS%\n", LampKeeping.RAY_SOURCE);
}
