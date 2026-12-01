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
	static final int PART_WHOLE = 0, PART_FIRST = 1, PART_SECOND = 2;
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
	private final VulkanDevice.ComputePipeline[][] pipelines = new VulkanDevice.ComputePipeline[3][VARIANTS];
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
			// (the parts wanted now; the others, should the switch be thrown, when first wanted: inSeveralParts)
			if (inSeveralParts()) {
				pipeline(PART_FIRST);
				pipeline(PART_SECOND);
			} else {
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
		return SHADER.replace("%DEBUG_MIRROR%", Boolean.getBoolean("aetheris.devMirrorDebug") ? "true" : "false").replace("%PART%", Integer.toString(part))
			.replace("%WALK%", (variant & VARIANT_NO_WALK) != 0 ? "0" : "1");
	}

	/** The variants of the ray shader: with the walk (0) or without it (shaderSource). */
	static final int VARIANT_NO_WALK = 1, VARIANTS = 2;

	/** The variant the frame's rays are sent by this frame: without the walk unless it is asked for. */
	static int variant() {
		return LampKeeping.walkOn() ? 0 : VARIANT_NO_WALK;
	}

	/**
	 * The pipeline for one part of the frame's rays in variant 0, with the walk compiled in: the first made, and the late
	 * rays' (which ask nothing of the lamps kept, so that the walk in it is never run).
	 */
	private VulkanDevice.ComputePipeline pipeline(int part) {
		return pipeline(part, 0);
	}

	/** The pipeline for one part of the frame's rays and one variant, made when first wanted. */
	private VulkanDevice.ComputePipeline pipeline(int part, int variant) {
		if (pipelines[part][variant] == null) {
			ByteBuffer spirv = VulkanShaderCompiler.compileCompute("traced light", shaderSource(part, variant));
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
	 */
	private static final String SHADER = String.join("", TracedSun.SHADER_BEGINNING, LampKeeping.RAY_SOURCE, TracedSun.SHADER_REST);

	/**
	 * The ray shader's text, in two text blocks and LampKeeping's between them: in one it would be longer than a class file
	 * lets a constant be (64 kB). Its beginning: the bindings, the numbers both sides spell out, and how a ray reads what it
	 * meets. (LampKeeping.RAY_SOURCE, after it: how the lamps' rays are kept, docs/phases/15-the-lamps-rays.md.)
	 */
	private static final String SHADER_BEGINNING = """
		#version 460
		#extension GL_EXT_ray_query : require
		#extension GL_EXT_buffer_reference : require
		#extension GL_EXT_buffer_reference_uvec2 : require
		layout(local_size_x = 8, local_size_y = 8) in;
		// Whether this pipeline is compiled with the lamps' walk through the grids of blocks for every kept lamp's ray
		// (TracedSun.pipeline's variants; open item RT28): not by default since the fourth round, when a faint lamp's ray alone
		// walks, by the setting (LampKeeping.WALK). Without it nothing of the walk for the other rays is in the shader: code
		// compiled in but not run made the frame's rays slower on the card (with the lamps' volumes and the rays' counts once
		// in it and neither used, the street's by 3.7 ms).
		#define LAMP_WALK %WALK%

		// Vertices as the engine keeps them (mesh.TerrainVertex), where the geometry arena has them or in a copy: seven words
		// each (x and y; z and the material; place in the atlas; tint; block light, sky light, occlusion and flags; normal and
		// tangent; the opposite corner's place in the atlas)
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Vertices {
			uint word[];
		};
		// How each quad of a set of shapes looks (terrain.ShapeLooks), two words a quad: its colour, red, green and blue a
		// byte each, and in the top byte the light it is drawn in (block light in the low four bits, sky light in the high);
		// and which way it faces, octahedral, two numbers of sixteen bits.
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Looks {
			uint look[];
		};

		layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
		layout(set = 0, binding = 1, rgba32f) uniform image2D rays;
		layout(set = 0, binding = 2) uniform sampler2D atlas;
		// For each structure placed this frame, two entries. In the first: xy the address of its solid quads and its quads with
		// holes, z the first vertex of those with holes there, w which kind each of its geometries is (two bits each, the
		// first geometry's lowest). In the second: xy the address of its stained glass.
		layout(set = 0, binding = 3, std430) readonly buffer Table {
			uvec4 section[];
		};
		// xyz: where each light source is, relative to the camera, w: how far its light reaches
		layout(set = 0, binding = 4, std430) readonly buffer Lights {
			vec4 light[];
		};
		// the mirrored rays: where each begins and which way it goes; and, written back, what it found
		layout(set = 0, binding = 5, rgba32f) uniform image2D mirror;
		// The late rays (TracedSun.traceLate): where each begins and what it begins on, stored by OpenGL (trace/late.comp);
		// and, written back, the sun's answer there.
		layout(set = 0, binding = 6, rgba32f) uniform image2D late;
		// The sun's two maps as traced (TracedSun.sunMaps): for each texel, how far from the map's sunward side a ray went
		// before it met something, as a share of the map's depth; one map after the other, row by row.
		layout(set = 0, binding = 7, std430) writeonly buffer Maps {
			float mapDepth[];
		};
		// for each frame in flight, the two maps' views: from a map's clip space to a place relative to the camera
		layout(set = 0, binding = 8, std430) readonly buffer MapViews {
			mat4 mapView[];
		};
		// The colours stained glass gave the light of the lamps listed at each pixel (SunTracer.lampColourImage), written in
		// the pixel the start was read from, as every answer is, and only where a lamp is listed: how many are is in the
		// bits of red above its lamps' in the rays' image (LAMPS_LISTED_SHIFT).
		layout(set = 0, binding = 9, rg32ui) uniform writeonly uimage2D lamps;
		// What far terrain's rays are told, for each frame in flight (TracedSun.writeFarFrame).
		struct FarFrame {
			ivec4 camera;   // xyz: the block the camera is in; w: 1 when far terrain is in the rays' world this frame
			vec4 within;    // xyz: where in that block the camera is; w: nearer than this many blocks over the ground, far terrain in a chunk the game draws is passed by
			vec4 reach;     // x: nearer than this over the ground there is no far terrain to meet; y: the highest far terrain, relative to the camera; z: how far its rays go
			uint cover[512];  // which chunks the game's own terrain is drawn for, a bit a chunk, 128 by 128 (far/terrain.frag's farCover)
		};
		layout(set = 0, binding = 10, std430) readonly buffer FarFrames {
			FarFrame farFrames[];
		};
		layout(push_constant) uniform Frame {
			vec4 towardsSun;   // w: the frame's number, for the grain
			ivec4 bases;       // x: this frame's first structure in the table, y: its first light (for the maps: their first view), z: how many lights (for the maps: their size), w: what to do (MODE_)
			vec4 sunLight;     // the sun's or moon's light, as the lighting pass has it (for the maps: x, their depth in blocks)
			vec4 overhead;     // the colour of the sky overhead, as the screen has it
			vec4 horizon;      // and of the horizon
		} frame;

		// What this dispatch is to do (TracedSun's MODE_ numbers): the frame's own rays, with 1 for mirrored rays and 2 for
		// bounced light added; the late rays; the sun's maps. With MODE_BENT added to the frame's or the late rays, light
		// that passes through glass is bent (TracedSun.setBentLight).
		const int MODE_LATE = 4, MODE_MAPS = 8, MODE_BENT = 16;
		// How much denser to light glass is than air (and so every see-through block: the tracer does not tell ice from
		// glass). Above the square root of two, light that goes into a block by one face cannot leave by a face beside it,
		// only by the opposite one, parallel to the first: so it leaves going the way it went in.
		const float GLASS_INDEX = 1.5;
		// The most faces of glass a bent ray is followed through (a block is two; a greenhouse's two walls four)
		const int MOST_GLASS_FACES = 8;
		// Which things a ray may meet, by the bits of the mask they are in (TracedSun's MASK_ numbers): terrain and moving
		// structures 1, entities 2, block entities 4, what Flywheel turns and moves 8. A ray from the surface of something the
		// game drew over the terrain (an entity or a block entity: the two are not told apart on the screen) meets the
		// terrain and Flywheel's parts alone (MASK_DRAWN_OVER): a thing read against its own shape, its start lifted off a
		// surface whose way is guessed from depth, would shade itself in patches, and its sides turned from the sun are given
		// some sun by the pass that lights it. (Flywheel's solid parts are drawn into the G-buffer, not over the terrain, so
		// they are not the surfaces such rays start from; a creature under a turning sail is shaded by it as by a block.) The
		// sun's maps leave out the entities for the same reason, being read for the hand and for entities a late ray did not
		// reach.
		const uint MASK_ALL = 0x0Fu, MASK_NOT_ENTITIES = 0x0Du, MASK_DRAWN_OVER = 0x09u, MASK_TERRAIN = 0x01u, MASK_ENTITIES = 0x02u;
		// What a mirrored ray may meet: everything, the entities given to be seen in mirrors alone among it (TracedSun's
		// MASK_MIRRORED_ONLY, 16: entity shadows off, traced reflections on).
		const uint MASK_MIRRORED = 0x1Fu;
		// A table entry with this in its fourth number is a set of shapes' (TracedSun.shapeEntry): in its first two, where
		// this frame's looks of their quads are, or nothing.
		const uint SHAPE = 0x80000000u;
		// Far terrain's bit, in none of those: only far terrain's own rays (farBlocked, farMeet, farExit) meet it, and they
		// pass back faces by (see far.render.FarRayMesh for why that is what is wanted).
		const uint MASK_FAR = 0x20u;
		// (the frame in flight is told by where its structures begin in the table: so many to a frame)
		const int MOST_INSTANCES = 65536;

		// A quad's marks, worked out from its first vertex (marksOf): the vertex's flags in the low byte; then
		//   MARK_OWN_LIGHT  it belongs to a thing that gives light, where that light is more than the sky's
		//   MARK_TINTS      it is of blended terrain (stained glass): it stops no light, and colours what passes through it
		//   MARK_EVEN       with MARK_TINTS: its colour is taken from its middle, all over
		// and for a quad that is not stained glass, its light levels from lamps and from the sky, three bits each, from bit 10.
		const uint MARK_OWN_LIGHT = 0x100u;
		const uint MARK_TINTS = 0x200u;
		const uint MARK_EVEN = 0x400u;
		// the kinds of geometry (TracedSun's KIND_ numbers), the words in a terrain vertex, and the words in a far quad's
		// record (far.render.FarRayMesh.records: what the quad says of itself, sixteen bits a corner, corners 0 and 1 in the
		// first word and 2 and 3 in the second), which is what the table gives for far terrain in place of its vertices
		const uint KIND_HOLED = 1u, KIND_TINTS = 2u, KIND_FAR = 3u;
		const uint WORDS = 7u;
		const uint FAR_RECORD_WORDS = 2u;
		// which way each face of far terrain's boxes faces, outwards (far.render.FarMesher.FACE_*)
		const vec3 FAR_NORMALS[6] = vec3[6](vec3(0.0, 1.0, 0.0), vec3(0.0, -1.0, 0.0), vec3(1.0, 0.0, 0.0), vec3(-1.0, 0.0, 0.0), vec3(0.0, 0.0, 1.0),
			vec3(0.0, 0.0, -1.0));
		// The lamps whose light came through stained glass, each listed with its own colour in the lamps' image (open item
		// RT18; lib/lighting.glsl has the same numbers): at most LAMPS_LISTED a pixel, each LAMP_ENTRY_BITS long (the lamp's
		// number in the low six bits, then how much of red, green and blue glass took out, 0 to LAMP_STEPS, five bits
		// each), lamp k's from bit LAMP_ENTRY_BITS * k of the sixty-four bits of the image's two numbers; how many there
		// are in red's bits from LAMPS_LISTED_SHIFT, above the twenty-one lights' a number holds.
		const uint LAMPS_LISTED = 3u, LAMP_ENTRY_BITS = 21u, LAMP_STEPS = 31u, LAMPS_LISTED_SHIFT = 21u;
		const bool DEBUG_MIRROR = %DEBUG_MIRROR%;

		float hash(vec3 p) {
			p = fract(p * vec3(0.1031, 0.1030, 0.0973));
			p += dot(p, p.yzx + 33.33);
			return fract((p.x + p.y) * p.z);
		}

		// What the stained glass a ray has passed through has made of its light, since this was last set to white.
		vec3 tintSeen = vec3(1.0);
		// Whether a ray has met a face of glass (stained, or the game's clear glass where it is clear), since this was last
		// set to false: such a ray's way is traced again, bent, where light is to be bent (bentToSun, meetThroughGlass).
		bool glassMet = false;

		// Where the quad a ray has met is, from the structure, geometry and triangle the query says it met: the address of
		// its vertices, which is returned, its first vertex there, and the kind of geometry it is in. (The query is asked
		// by the caller: whether it asks of the candidate or the committed meeting must be a constant there.)
		uvec2 quadAt(int structure, int geometry, int primitive, out uint first, out uint kind) {
			uint at = uint(frame.bases.x + structure) * 2u;
			uvec4 entry = section[at];
			kind = entry.w >> (2u * uint(geometry)) & 3u;
			first = (kind == KIND_HOLED ? entry.z : 0u) + uint(primitive >> 1) * 4u;
			return kind == KIND_TINTS ? section[at + 1u].xy : entry.xy;
		}

		// Whether a quad is of a block of the game's own glass (clear, stained or tinted; not a pane), as its material number
		// says: 16 and a bit for each side that joins up (shaders/lib/glass.glsl). Not a fluid, whose number is another thing.
		bool gameGlass(uint material, uint flags) {
			return (flags & 8u) == 0u && (material & 0xFFF0u) == 16u;
		}

		// Whether a quad is of the game's glass with the same glass beside it.
		bool joins(uint material, uint flags) {
			return gameGlass(material, flags) && (material & 15u) != 0u;
		}

		// A quad's marks (see MARK_OWN_LIGHT), from its first vertex.
		uint marksOf(Vertices vertices, uint first, uint kind) {
			uint lit = vertices.word[first * WORDS + 4u], flags = lit >> 24;
			// (stained glass that joins up colours the light evenly: its frame's darker line is not in it)
			if (kind == KIND_TINTS)
				return flags | MARK_TINTS | (joins(vertices.word[first * WORDS + 1u] >> 16, flags) ? MARK_EVEN : 0u);
			// A thing that gives light casts no shadow of the sun's where it is as bright as what is round it or brighter
			// (the owner: "torches wouldn't cast shadows, they are a light source", "only if they are lighter or the same
			// as the area around them"). The mesh does not say which quads are a light's own; they are known as quads with
			// holes (torches, lanterns, fires, lamps' models) lit by block light of thirteen or more, more than the sky
			// light there. Marked, not left out: the same quads shape the light that the thing itself gives.
			uint block = lit & 0xFFu, sky = lit >> 8 & 0xFFu;
			bool own = (flags & 1u) != 0u && block >= 208u && block > sky;
			return flags | (own ? MARK_OWN_LIGHT : 0u) | (block >> 5) << 10 | (sky >> 5) << 13;
		}

		// What a ray has met where it meets a quad: the structure, geometry, triangle and place on it that the query says,
		// asked by the caller of the candidate or of the committed meeting. 0 nothing, where the quad has a hole; 1 something
		// solid; 2 a face of glass, which stops nothing, and whose colour there is given in glass: stained glass by its own
		// colour, the game's clear glass where it is clear white. And the quad's marks (none for solid geometry, nor for
		// what has an empty entry in the table, the entities and the like, whose vertices are not read).
		uint metThere(int structure, int geometry, int primitive, vec2 across, out uint marks, out vec3 glass) {
			glass = vec3(1.0);
			marks = 0u;
			uint first, kind;
			uvec2 address = quadAt(structure, geometry, primitive, first, kind);
			if (kind != KIND_HOLED && kind != KIND_TINTS)
				return 1u;
			Vertices vertices = Vertices(address);
			marks = marksOf(vertices, first, kind);
			uint material = vertices.word[first * WORDS + 1u] >> 16;
			// (Clear glass that joins up with more of the same has no frame drawn along the join; nor does it cast the
			// frame's thin shadow: rays pass such quads as clear glass, glass with no join keeping its frame and the shadow
			// of it.)
			if (kind == KIND_HOLED && (marks & 1u) != 0u && joins(material, marks & 0xFFu))
				return 2u;
			uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);
			vec3 share = vec3(1.0 - across.x - across.y, across.x, across.y);
			vec2 place = vec2(0.0);
			for (int i = 0; i < 3; i++) {
				uint squeezed = vertices.word[(first + corner[i]) * WORDS + 2u];
				place += share[i] * vec2(squeezed & 0xFFFFu, squeezed >> 16);
			}
			// (stained glass that joins up: its colour from the middle of its texture, between two opposite corners)
			if ((marks & (MARK_TINTS | MARK_EVEN)) == (MARK_TINTS | MARK_EVEN)) {
				uint one = vertices.word[first * WORDS + 2u], other = vertices.word[(first + 2u) * WORDS + 2u];
				place = (vec2(one & 0xFFFFu, one >> 16) + vec2(other & 0xFFFFu, other >> 16)) * 0.5;
			}
			vec4 texel = texelFetch(atlas, ivec2(place / 65535.0 * vec2(textureSize(atlas, 0))), 0);
			// Stained glass stops nothing and colours what passes: by its own colour made strong, the more the less clear
			// it is there. (A block of it is met twice, going in and coming out.)
			if ((marks & MARK_TINTS) != 0u) {
				vec3 hue = texel.rgb / max(max(texel.r, max(texel.g, texel.b)), 0.05);
				glass = mix(vec3(1.0), hue * hue * hue * 0.95, clamp(texel.a * 2.0, 0.0, 0.97));
				return 2u;
			}
			if (texel.a > 0.3)
				return 1u;
			// (the game's clear glass where it is clear is a face of glass too, which bends what passes it; any other hole
			// is nothing)
			return kind == KIND_HOLED && gameGlass(material, marks & 0xFFu) ? 2u : 0u;
		}

		// Whether the quad a ray has met is solid where it met it, and the quad's marks. Only asked of quads with holes and
		// of stained glass. A face of glass stops nothing: what it made of the light is kept in tintSeen, and that it was
		// met in glassMet.
		bool solidThere(rayQueryEXT query, out uint marks) {
			vec3 glass;
			uint what = metThere(rayQueryGetIntersectionInstanceCustomIndexEXT(query, false), rayQueryGetIntersectionGeometryIndexEXT(query, false),
				rayQueryGetIntersectionPrimitiveIndexEXT(query, false), rayQueryGetIntersectionBarycentricsEXT(query, false), marks, glass);
			if (what == 2u) {
				tintSeen *= glass;
				glassMet = true;
			}
			return what == 1u;
		}

		// Whether anything stands in a ray's way.
		//   culling  only faces the ray goes in by count (for rays that begin inside a block: a light's own)
		//   sun      quads that belong to a light brighter than its surroundings do not count
		//   mask     what may stop it (MASK_ALL: terrain, entities and block entities alike)
		// While a lamp's ray is inside the lamp's own block (see where the lamps' rays are sent): quads with holes do not
		// count there. They count only from this far along the ray: 0 for every other ray, the end of the lamp's own block
		// for a lamp's ray that is not thrown down (one thrown down is asked by blockedThrownDown, which has the rule in it).
		float holesCountFrom = 0.0;
		// How far along the ray the query begins: 0 for every ray but a lamp's whose part within the lamp's sphere is answered
		// by the lamp's kept picture (LampKeeping's keptAnswer), which is asked from where it leaves the sphere.
		float queryFrom = 0.0;
		// Whether a ray towards the sun that meets glass is to stop there at once, unanswered: set only while the first of
		// a place's sun rays is asked straight with light to be bent, whose way is then traced again bent through the
		// glass whatever the straight ray found (sunRay).
		bool stopAtGlass = false;

		bool blocked(vec3 from, vec3 towards, float reach, bool culling, bool sun, uint mask) {
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | (culling ? gl_RayFlagsCullBackFacingTrianglesEXT : 0u), mask, from, queryFrom,
				towards, reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint marks;
					// (Nor does a fluid that gives light stand in a lamp's way, lava: its surface is drawn facing down as well
					// as up, so a ray from a light in the lava met the underside of the lava's own surface at once, and a
					// lake of lava lit nothing round it. The marks' low bits are the vertex's: 8 a fluid, 64 its own light.)
					if (rayQueryGetIntersectionTEXT(query, false) >= holesCountFrom && solidThere(query, marks) && !(sun && (marks & MARK_OWN_LIGHT) != 0u)
						&& !(!sun && (marks & 72u) == 72u))
						rayQueryConfirmIntersectionEXT(query);
					else if (stopAtGlass && glassMet)
						rayQueryTerminateEXT(query);
				}
			}
			return rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
		}

		// Whether anything stands in the way of a lamp's ray thrown down (see where the lamps' rays are sent), asked in one
		// query from the lamp: nearer than `clear` (the lamp's own block) only the terrain's quads without holes count, and
		// from there on everything does, quads with holes by what the atlas says there. It was two queries, everything beyond
		// the own block and the terrain alone within it, and a ray that got through paid for both (a query's cost is mostly
		// in finding its way down the structure to where the ray begins, before it meets anything). What tells the two
		// stretches apart is how far along the ray a thing is met, and what it is: things drawn apart from the terrain (the
		// entities, block entities and Flywheel's parts) have their faces marked opaque, and an opaque face counts as soon as
		// it is met, without the shader being asked. So this query is made with every face asked about (NoOpaque), and each
		// is counted or not by those same rules here. The same faces count as in the two queries, with the same culling;
		// a ray that is stopped is stopped at the first face that counts, as before.
		// (docs/phases/15-cost-of-the-frames-rays.md)
		bool blockedThrownDown(vec3 from, vec3 along, float reach, float clear, uint mask) {
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | gl_RayFlagsCullBackFacingTrianglesEXT | gl_RayFlagsNoOpaqueEXT, mask, from, 0.0,
				along, reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) != gl_RayQueryCandidateIntersectionTriangleEXT)
					continue;
				uvec4 entry = section[uint(frame.bases.x + rayQueryGetIntersectionInstanceCustomIndexEXT(query, false)) * 2u];
				uint kind = entry.w >> (2u * uint(rayQueryGetIntersectionGeometryIndexEXT(query, false))) & 3u;
				bool holed = (entry.w & SHAPE) == 0u && (kind == KIND_HOLED || kind == KIND_TINTS);
				if (rayQueryGetIntersectionTEXT(query, false) < clear) {
					// (within the lamp's own block: the terrain's and the moving structures' quads without holes, nothing else)
					if ((entry.w & SHAPE) == 0u && !holed)
						rayQueryConfirmIntersectionEXT(query);
				} else if (!holed) {
					// (beyond it, a face the structure says is solid counts as it did when it counted unasked)
					rayQueryConfirmIntersectionEXT(query);
				} else {
					uint marks;
					if (solidThere(query, marks) && (marks & 72u) != 72u)
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			return rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
		}

		""";

	/** And the rest: far terrain, glass, what mirrored and bounced rays see, the sun, the lamps, and main. */
	private static final String SHADER_REST = """
		// ---- far terrain (TracedSun.farStored; docs/phases/14-far-terrain-in-the-ray-scene.md)

		// This frame's region of what far terrain's rays are told.
		int farSlot() {
			return frame.bases.x / MOST_INSTANCES;
		}

		// Whether far terrain at a place (relative to the camera, just inside the box it belongs to) is in a chunk the game's
		// own terrain is drawn for, near enough for that to be asked: there far terrain is not drawn (far/terrain.frag's
		// covered, step for step), and rays pass it by, so that the game's ground is not shaded by far terrain's coarser copy
		// of itself.
		bool farCovered(vec3 place) {
			int slot = farSlot();
			if (length(place.xz) >= farFrames[slot].within.w)
				return false;
			ivec2 chunk = (ivec2(floor(place.xz + farFrames[slot].within.xz)) + farFrames[slot].camera.xz) >> 4 & 127;
			int bit = chunk.y * 128 + chunk.x;
			return (farFrames[slot].cover[bit >> 5] >> (bit & 31) & 1u) != 0u;
		}

		// Whether the far quad a ray has met (a candidate: only patches with the game's terrain drawn in part of them are
		// asked about) is passed by, being in a chunk the game draws.
		bool farPassedBy(rayQueryEXT query) {
			uint first, kind;
			Vertices vertices = Vertices(quadAt(rayQueryGetIntersectionInstanceCustomIndexEXT(query, false), rayQueryGetIntersectionGeometryIndexEXT(query, false),
				rayQueryGetIntersectionPrimitiveIndexEXT(query, false), first, kind));
			uint face = vertices.word[(first >> 2u) * FAR_RECORD_WORDS + 1u] >> 12 & 7u;
			vec3 met = rayQueryGetWorldRayOriginEXT(query) + rayQueryGetWorldRayDirectionEXT(query) * rayQueryGetIntersectionTEXT(query, false);
			return farCovered(met - FAR_NORMALS[min(face, 5u)] * 0.03);
		}

		// Whether far terrain stands in a ray's way: one going towards the sun or the moon. Back faces are passed by, so a ray
		// from inside a box (finer ground under a coarser level's copy of it) leaves it freely. Not asked at all where it
		// cannot meet any: from within the ground the game draws all round, on a line that has risen above the highest far
		// terrain before it leaves it.
		bool farBlocked(vec3 from, vec3 towards) {
			int slot = farSlot();
			if (farFrames[slot].camera.w == 0)
				return false;
			float clear = farFrames[slot].reach.x, top = farFrames[slot].reach.y, reach = farFrames[slot].reach.z;
			if (towards.y > 0.0) {
				if (from.y >= top)
					return false;
				vec2 end = from.xz + towards.xz * min((top - from.y) / towards.y, reach);
				if (dot(from.xz, from.xz) < clear * clear && dot(end, end) < clear * clear)
					return false;
			}
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | gl_RayFlagsCullBackFacingTrianglesEXT, MASK_FAR, from, 0.0, towards, reach);
			while (rayQueryProceedEXT(query))
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT && !farPassedBy(query))
					rayQueryConfirmIntersectionEXT(query);
			return rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
		}

		// How far along a ray going away from the sun (from a sun's map's sunward side) it first leaves far terrain, or less
		// than nothing where it does not: where a box is left is where the shadow behind it begins. Front faces are passed
		// by, the faces such a ray leaves by being those far terrain holds (undersides and sides turned from the sun).
		float farExit(vec3 from, vec3 way, float reach) {
			int slot = farSlot();
			if (farFrames[slot].camera.w == 0)
				return -1.0;
			// (a stretch wholly above the highest far terrain, or wholly within the ground the game draws all round, meets none)
			vec3 end = from + way * reach;
			float clear = farFrames[slot].reach.x;
			if (min(from.y, end.y) >= farFrames[slot].reach.y || dot(from.xz, from.xz) < clear * clear && dot(end.xz, end.xz) < clear * clear)
				return -1.0;
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsCullFrontFacingTrianglesEXT, MASK_FAR, from, 0.0, way, reach);
			while (rayQueryProceedEXT(query))
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT && !farPassedBy(query))
					rayQueryConfirmIntersectionEXT(query);
			return rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT ? rayQueryGetIntersectionTEXT(query, true) : -1.0;
		}

		// Which way a face of glass points out of the glass: from its quad's first three corners, which the terrain's quads
		// have wound outwards (counter-clockwise seen from the front, as the game draws them), turned as its structure is
		// placed.
		vec3 outwardOf(int structure, int geometry, int primitive, mat3 turn) {
			uint first, kind;
			Vertices vertices = Vertices(quadAt(structure, geometry, primitive, first, kind));
			vec3 at[3];
			for (int i = 0; i < 3; i++) {
				uint v = (first + uint(i)) * WORDS;
				uint xy = vertices.word[v], zm = vertices.word[v + 1u];
				at[i] = vec3(xy & 0xFFFFu, xy >> 16, zm & 0xFFFFu);
			}
			return normalize(turn * cross(at[1] - at[0], at[2] - at[0]));
		}

		// What a ray meets first, faces of glass counting: 0 nothing within reach, 1 something solid, 2 a face of glass;
		// how far along that is; and for glass, which way the face points out of the glass (worked out from its corners,
		// which the terrain's quads have wound outwards, counter-clockwise seen from the front, as the game draws them) and
		// the glass's colour there.
		//   sun  quads that belong to a light brighter than its surroundings do not count, as for the sun in blocked
		uint firstMet(vec3 from, vec3 way, float reach, uint mask, bool sun, out float far, out vec3 outward, out vec3 glass) {
			far = reach;
			outward = -way;
			glass = vec3(1.0);
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, 0u, mask, from, 0.0, way, reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint marks;
					vec3 colour;
					uint what = metThere(rayQueryGetIntersectionInstanceCustomIndexEXT(query, false), rayQueryGetIntersectionGeometryIndexEXT(query, false),
						rayQueryGetIntersectionPrimitiveIndexEXT(query, false), rayQueryGetIntersectionBarycentricsEXT(query, false), marks, colour);
					if (what == 2u || what == 1u && !(sun && (marks & MARK_OWN_LIGHT) != 0u))
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT)
				return 0u;
			far = rayQueryGetIntersectionTEXT(query, true);
			int structure = rayQueryGetIntersectionInstanceCustomIndexEXT(query, true), geometry = rayQueryGetIntersectionGeometryIndexEXT(query, true);
			int primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, true);
			uint marks;
			if (metThere(structure, geometry, primitive, rayQueryGetIntersectionBarycentricsEXT(query, true), marks, glass) != 2u)
				return 1u;
			outward = outwardOf(structure, geometry, primitive, mat3(rayQueryGetIntersectionObjectToWorldEXT(query, true)));
			return 2u;
		}

		// A ray's way through a face of glass that points `outward`, the ray having got to `at` on it: bent as light is
		// where it goes from air into glass or from glass out into air (Snell's law), or turned back where it meets the
		// face from within too slantwise to leave by it (total internal reflection); and carried just past the face, or
		// kept before it if turned back. `inside`: whether the ray is in glass, changed as it goes in or out. A face it
		// goes in by while already in glass, or out by while in air (two blocks of different glass back to back, or a face
		// passed edge on), it goes straight through: what matters is the way it has when it leaves the last glass. Returns
		// how much of the light the face lets through, by Schlick's approximation of Fresnel's equations (4% reflected
		// straight on, more the more slantwise, reckoned on the side of the air).
		float bendAt(vec3 outward, inout bool inside, inout vec3 way, inout vec3 at) {
			bool into = dot(way, outward) < 0.0;
			// (the face's direction against the ray, as refract and reflect want it)
			vec3 facing = into ? outward : -outward;
			if (into == inside) {
				at -= facing * 0.002;
				return 1.0;
			}
			vec3 bent = refract(way, facing, inside ? GLASS_INDEX : 1.0 / GLASS_INDEX);
			if (dot(bent, bent) < 1.0e-6) {
				way = reflect(way, facing);
				at += facing * 0.002;
				return 1.0;
			}
			float air = inside ? -dot(bent, facing) : -dot(way, facing);
			way = normalize(bent);
			inside = into;
			at -= facing * 0.002;
			float slant = 1.0 - clamp(air, 0.0, 1.0);
			return 1.0 - (0.04 + 0.96 * slant * slant * slant * slant * slant);
		}

		// Sunlight through glass, bent (open item RT3; MODE_BENT). The way from a place towards a point on the sun's disc
		// is traced again through the glass on it, face by face (bendAt), to whatever it meets beyond. Light from that
		// point arrives only if the way leaves the last glass going where it went in, as it does through a pane or a block,
		// whose far face is parallel to its near one; one turned back off a block's side goes off to another part of the
		// sky. So the coloured patch glass throws lies where the bent light falls: moved over by how thick the glass is and
		// how slantwise the light (a third of a block through a block of glass with the sun at 45 degrees, a twenty-fourth
		// through a pane), with a dark edge along a block's sides where they turn the light back, and a little darker where
		// the light comes in slantwise and more of it is reflected. Returns 1 or 0 as sunRay does, and the colour (each
		// face's, and what each lets through) in tint; less than nothing where there are more faces on the way than are
		// followed.
		float bentToSun(vec3 place, vec3 towards, uint mask, out vec3 tint) {
			vec3 from = place, way = towards;
			tint = vec3(1.0);
			bool inside = false;
			for (int face = 0; face < MOST_GLASS_FACES; face++) {
				float far;
				vec3 outward, glass;
				uint what = firstMet(from, way, 1024.0, mask, true, far, outward, glass);
				if (what == 0u)
					return dot(way, towards) > 0.9999 ? 1.0 : 0.0;
				if (what == 1u)
					return 0.0;
				tint *= glass;
				from += way * far;
				tint *= bendAt(outward, inside, way, from);
			}
			tint = vec3(1.0);
			return -1.0;
		}

		vec3 unpackNormal(vec2 encoded) {
			vec3 n = vec3(encoded, 1.0 - abs(encoded.x) - abs(encoded.y));
			if (n.z < 0.0)
				n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
			return normalize(n);
		}

		// The nearest face of glass a ray asked by nearest passed on its way, while trackGlass is set (meetThroughGlass's
		// first meeting): how far along it is (more than the ray's reach where it passed none), its colour there, and which
		// way it points out of the glass. Every face nearer than what the ray met is passed on the way, the query being made
		// to look at every candidate nearer than the nearest it has so far; so where this is nearer than what was met, it is
		// the nearest glass on the ray, the face firstMet would find first. (Which way it points is worked out as each nearer
		// face is passed, a few reads, rather than kept as the face and its structure's turn to be worked out after: seven
		// numbers to carry through the meeting, not sixteen, in the shader's deepest path, which sets how many registers
		// every thread of it is given.)
		bool trackGlass = false;
		float glassAhead;
		vec3 glassColour, glassOutward;

		// The nearest thing a ray meets that it may (mask), seen through the holes in quads with holes and stained glass:
		// which structure it is, which of its geometries and triangles, where on the triangle, and how far. False where it
		// meets nothing.
		bool nearest(vec3 from, vec3 way, float reach, uint mask, out int structure, out int geometry, out int primitive, out vec2 across, out mat3 turn, out float far) {
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, 0u, mask, from, 0.0, way, reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					// (as solidThere, with the face of glass kept where it is to be)
					uint marks;
					vec3 glass;
					int candidate = rayQueryGetIntersectionInstanceCustomIndexEXT(query, false), part = rayQueryGetIntersectionGeometryIndexEXT(query, false),
						triangle = rayQueryGetIntersectionPrimitiveIndexEXT(query, false);
					uint what = metThere(candidate, part, triangle, rayQueryGetIntersectionBarycentricsEXT(query, false), marks, glass);
					if (what == 1u)
						rayQueryConfirmIntersectionEXT(query);
					else if (what == 2u) {
						tintSeen *= glass;
						glassMet = true;
						float t = rayQueryGetIntersectionTEXT(query, false);
						if (trackGlass && t < glassAhead) {
							glassAhead = t;
							glassColour = glass;
							glassOutward = outwardOf(candidate, part, triangle, mat3(rayQueryGetIntersectionObjectToWorldEXT(query, false)));
						}
					}
				}
			}
			if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT)
				return false;
			structure = rayQueryGetIntersectionInstanceCustomIndexEXT(query, true);
			geometry = rayQueryGetIntersectionGeometryIndexEXT(query, true);
			primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, true);
			across = rayQueryGetIntersectionBarycentricsEXT(query, true);
			turn = mat3(rayQueryGetIntersectionObjectToWorldEXT(query, true));
			far = rayQueryGetIntersectionTEXT(query, true);
			return true;
		}

		// What a ray meets first, of what it may (mask): its own colour (linear), which way it faces, a place just off it,
		// its marks (for the light levels it is drawn in: see marksOf), and how far off it is. False where the ray meets
		// nothing. The terrain and moving structures say what they look like in their vertices; the entities, the block
		// entities and Flywheel's parts in the looks their capture gave (TracedSun.Shapes), a colour for each quad.
		// (whether the last meet met a set of shapes first, and asked the terrain again: see meetThroughGlass)
		bool shapeMet = false;

		bool meet(vec3 from, vec3 way, float reach, uint mask, out vec3 colour, out vec3 normal, out vec3 there, out uint marks, out float far) {
			int structure, geometry, primitive;
			vec2 across;
			mat3 turn;
			shapeMet = false;
			if (!nearest(from, way, reach, mask, structure, geometry, primitive, across, turn, far))
				return false;
			uvec4 entry = section[uint(frame.bases.x + structure) * 2u];
			if ((entry.w & SHAPE) != 0u) {
				shapeMet = true;
				// A thing that lies on the terrain or a moving structure (a contraption's blocks, which Flywheel draws and the
				// engine meshes, both of which are here; a creature's sole on the ground) is the terrain there: on the same
				// place to within two centimetres, the terrain is what the ray meets, whose look is in its own texels. Asked
				// only when a ray has met a shape, a few pixels of a mirror.
				int terrainStructure, terrainGeometry, terrainPrimitive;
				vec2 terrainAcross;
				mat3 terrainTurn;
				float terrainFar;
				if (nearest(from, way, far + 0.02, MASK_TERRAIN, terrainStructure, terrainGeometry, terrainPrimitive, terrainAcross, terrainTurn, terrainFar)) {
					structure = terrainStructure;
					geometry = terrainGeometry;
					primitive = terrainPrimitive;
					across = terrainAcross;
					turn = terrainTurn;
					far = terrainFar;
					entry = section[uint(frame.bases.x + structure) * 2u];
				}
			}
			if ((entry.w & SHAPE) != 0u) {
				uint quad = uint(primitive >> 1);
				uint look = 0x99999999u, facing = 0u;
				bool known = (entry.x | entry.y) != 0u;
				if (known) {
					Looks looks = Looks(entry.xy);
					look = looks.look[quad * 2u];
					facing = looks.look[quad * 2u + 1u];
				}
				colour = pow(vec3(look & 255u, look >> 8 & 255u, look >> 16 & 255u) / 255.0, vec3(2.2));
				// (where nothing was said of its looks: a mid grey, facing back along the ray, lit by the sky alone)
				normal = known ? unpackNormal(vec2(facing & 65535u, facing >> 16) / 65535.0 * 2.0 - 1.0) : -way;
				// its light levels as the terrain's marks carry them, three bits each: block light from bit 10, sky light from bit 13
				marks = known ? (look >> 24 & 15u) >> 1 << 10 | (look >> 28 & 15u) >> 1 << 13 : 7u << 13;
			} else {
				uint first, kind;
				Vertices vertices = Vertices(quadAt(structure, geometry, primitive, first, kind));
				uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);
				vec3 share = vec3(1.0 - across.x - across.y, across.x, across.y);
				vec2 place = vec2(0.0);
				vec3 at[3];
				for (int i = 0; i < 3; i++) {
					uint v = (first + corner[i]) * WORDS;
					uint xy = vertices.word[v], zm = vertices.word[v + 1u], uv = vertices.word[v + 2u];
					at[i] = vec3(xy & 0xFFFFu, xy >> 16, zm & 0xFFFFu);
					place += share[i] * vec2(uv & 0xFFFFu, uv >> 16);
				}
				marks = marksOf(vertices, first, kind);
				uint tint = vertices.word[first * WORDS + 3u];
				// (the corners are where the structure has them: turned as it is placed, for a moving one)
				normal = normalize(turn * cross(at[1] - at[0], at[2] - at[0]));
				colour = pow(texelFetch(atlas, ivec2(place / 65535.0 * vec2(textureSize(atlas, 0))), 0).rgb * vec3(tint & 255u, tint >> 8 & 255u, tint >> 16 & 255u) / 255.0, vec3(2.2));
			}
			// (a creature's faces are met from either side)
			if (dot(normal, way) > 0.0)
				normal = -normal;
			there = from + way * far + normal * 0.03;
			return true;
		}

		// What a mirrored ray meets first of far terrain, nearer than reach, as meet says it: the colour of the face it
		// meets (far.render.FarRayMesh spreads what the quad says of itself over its corners), which way it faces, a place
		// just off it, its light levels as marks, and how far off it is. Back faces are passed by.
		bool farMeet(vec3 from, vec3 way, float reach, out vec3 colour, out vec3 normal, out vec3 there, out uint marks, out float far) {
			if (farFrames[farSlot()].camera.w == 0 || reach <= 0.0)
				return false;
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsCullBackFacingTrianglesEXT, MASK_FAR, from, 0.0, way, reach);
			while (rayQueryProceedEXT(query))
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT && !farPassedBy(query))
					rayQueryConfirmIntersectionEXT(query);
			if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT)
				return false;
			uint first, kind;
			Vertices vertices = Vertices(quadAt(rayQueryGetIntersectionInstanceCustomIndexEXT(query, true), rayQueryGetIntersectionGeometryIndexEXT(query, true),
				rayQueryGetIntersectionPrimitiveIndexEXT(query, true), first, kind));
			uint quad = first >> 2u, low = vertices.word[quad * FAR_RECORD_WORDS] & 0xFFFFu, high = vertices.word[quad * FAR_RECORD_WORDS] >> 16,
				said = vertices.word[quad * FAR_RECORD_WORDS + 1u] & 0xFFFFu;
			colour = pow(vec3(high & 255u, low >> 8, low & 255u) / 255.0, vec3(2.2));
			// (its sky and block light, four bits each, as the three bits each a terrain quad's marks carry)
			marks = ((said >> 4 & 15u) >> 1) << 10 | ((said & 15u) >> 1) << 13;
			normal = FAR_NORMALS[min(said >> 12 & 7u, 5u)];
			far = rayQueryGetIntersectionTEXT(query, true);
			there = from + way * far + normal * 0.03;
			return true;
		}

		// What a mirrored or bounced ray sees, as meet has it, through the glass on its way (open item RT3). Where the ray
		// met glass and light is to be bent (MODE_BENT), its way is traced again face by face, bent at each as the sun's is
		// (bendAt), to what it meets beyond: so what is seen through a block of glass is moved over as it is seen through
		// one, more the more slantwise. What the glass made of the light that comes back along the way (each face's colour,
		// and what each lets through) is given in tint. With no glass on the way, or light not to be bent, it is meet's
		// answer and white, as it always was. What the ray may meet is meet's mask; the glass is the terrain's.
		// (What the first meeting passed is kept (trackGlass), and asks nothing more of the structure. It said only whether
		// the ray had met glass at all, and every such ray was traced again from its start face by face: where the glass it
		// passed lay beyond what it met (a window behind a wall the mirror shows) that was two queries more, which found the
		// same thing again; and where the glass lay before it, the first of those queries found the face of glass the
		// meeting had already passed. Now: glass only beyond what was met, and the answer is the meeting's, as it was;
		// glass before it, and the way is followed on from that face. Where the meeting met a creature or the like first,
		// and asked the terrain a second time (shapeMet), the faces are looked for from the start as before.)
		bool meetThroughGlass(vec3 from, vec3 way, float reach, uint mask, out vec3 colour, out vec3 normal, out vec3 there, out uint marks, out float far, out vec3 tint) {
			tint = vec3(1.0);
			glassMet = false;
			bool bent = (frame.bases.w & MODE_BENT) != 0;
			trackGlass = bent;
			glassAhead = reach + 1.0;
			bool met = meet(from, way, reach, mask, colour, normal, there, marks, far);
			trackGlass = false;
			if (!glassMet || !bent)
				return met;
			bool known = !shapeMet;
			if (known && !(glassAhead < (met ? far : reach)))
				return met;
			vec3 at = from, along = way;
			float gone = 0.0;
			bool inside = false;
			for (int face = 0; face < MOST_GLASS_FACES; face++) {
				float ahead;
				vec3 outward, glass;
				uint what;
				if (face == 0 && known) {
					what = 2u;
					ahead = glassAhead;
					glass = glassColour;
					outward = glassOutward;
				} else {
					what = firstMet(at, along, reach - gone, MASK_TERRAIN, false, ahead, outward, glass);
				}
				// (a creature or a block entity met before the first glass, which the faces are not looked for among, is
				// what is seen, as meet found it)
				if (face == 0 && met && far < ahead)
					return true;
				if (what == 0u)
					return false;
				if (what == 1u)
					break;
				tint *= glass;
				gone += ahead;
				at += along * ahead;
				tint *= bendAt(outward, inside, along, at);
				if (gone >= reach)
					return false;
			}
			met = meet(at, along, reach - gone, mask, colour, normal, there, marks, far);
			far += gone;
			return met;
		}

		// The sun's or moon's own light on a place, where it reaches it.
		vec3 sunOn(vec3 there, vec3 normal) {
			vec3 sun = frame.towardsSun.xyz;
			float facing = max(dot(normal, sun), 0.0);
			if (facing <= 0.0 || max(frame.sunLight.r, max(frame.sunLight.g, frame.sunLight.b)) <= 0.0 || blocked(there, sun, 1024.0, false, true, MASK_ALL)
				|| farBlocked(there, sun))
				return vec3(0.0);
			return frame.sunLight.rgb * facing;
		}

		// What a mirrored ray brings back: the nearest thing along it, terrain, moving structure, creature, the player, block
		// entity or Flywheel's part, lit by the sun where the sun reaches it and by the sky and the lamps as far as its own
		// light levels say; nothing (alpha 0) where the ray goes off into the sky.
		bool mirrored(ivec2 pixel) {
			vec4 start = imageLoad(mirror, pixel);
			if (start.w < 0.5)
				return false;
			uint squeezed = uint(start.w - 1.0 + 0.5);
			vec3 way = unpackNormal(vec2(squeezed & 2047u, squeezed >> 11 & 2047u) / 2047.0 * 2.0 - 1.0);
			vec3 colour, normal, there, tint;
			uint marks;
			float far;
			bool found = meetThroughGlass(start.xyz, way, 256.0, MASK_MIRRORED, colour, normal, there, marks, far, tint);
			// and far terrain, where it is nearer than what was met (it is mostly farther than the terrain's 256 blocks: the
			// mountains across a lake). (Not through glass: far terrain is seen from water, which is not glass.)
			vec3 farColour, farNormal, farThere;
			uint farMarks;
			float farAway;
			if (farMeet(start.xyz, way, found ? far : farFrames[farSlot()].reach.z, farColour, farNormal, farThere, farMarks, farAway)) {
				colour = farColour;
				normal = farNormal;
				there = farThere;
				marks = farMarks;
				far = farAway;
				tint = vec3(1.0);
				found = true;
			}
			if (!found) {
				imageStore(mirror, pixel, vec4(0.0));
				return true;
			}
			float brightness = 0.25 + max(frame.sunLight.r, max(frame.sunLight.g, frame.sunLight.b)) * 0.3;
			vec3 lit = sunOn(there, normal);
			// its own light levels, three bits each: from the sky, and from lamps
			float fromSky = float(marks >> 13 & 7u) / 7.0, fromLamps = float(marks >> 10 & 7u) / 7.0;
			// (the sky's light from all round is near white by day and dim and blue by night, as the game's light levels
			// have it: in the sky's own blue, as it first was, a shaded hillside came back from the water nearly black)
			lit += mix(vec3(0.09, 0.11, 0.17), vec3(0.92), frame.sunLight.w) * fromSky * fromSky;
			lit += vec3(1.0, 0.82, 0.6) * 0.8 * fromLamps * fromLamps;
			// far things go over into the horizon's colour, as they do seen straight
			// (seen through glass, in what the glass made of it: white where there was none, or light is not bent)
			vec3 back = mix(colour * lit * tint, pow(frame.horizon.rgb, vec3(2.2)) * brightness, 1.0 - exp(-far / 900.0));
			imageStore(mirror, pixel, vec4(back, 1.0));
			return true;
		}

		// Light that has bounced once: sunlight that fell on something near by and comes on from it, in that thing's
		// colour. One ray a pixel, in a direction chosen afresh each frame (more of them towards the way the surface
		// faces, as more light arrives from there); the answers are gathered over time by the lighting side
		// (shaders/trace/denoise.frag). Written into the mirror's image, with 2 in alpha, for pixels that mirror nothing.
		void bounced(ivec2 pixel, vec3 place, vec3 normal, float grain) {
			float turn = 6.2831853 * grain, out_ = hash(place * 113.0 + frame.towardsSun.w * 1.7);
			vec3 side = normalize(cross(normal, abs(normal.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0))), up = cross(normal, side);
			float wide = sqrt(out_);
			vec3 way = normalize(side * cos(turn) * wide + up * sin(turn) * wide + normal * sqrt(1.0 - out_));
			vec3 colour, hitNormal, there, tint;
			uint marks;
			float far;
			vec3 came = vec3(0.0);
			if (meetThroughGlass(place, way, 48.0, MASK_TERRAIN, colour, hitNormal, there, marks, far, tint))
				came = colour * sunOn(there, hitNormal) * tint;
			imageStore(mirror, pixel, vec4(came, 2.0));
		}

		// One ray towards a point on the sun's disc: 1 where the light from there arrives, 0 where it does not, and what
		// stained glass made of it on the way (tint). Where light is to be bent (MODE_BENT) and the ray met glass, the way is
		// traced again bent (bentToSun) and that is the answer; once one of a place's rays has met glass (viaGlass) the
		// rest are traced bent at once, which with no glass on the way gives what the straight ray would.
		float sunRay(vec3 place, vec3 towards, uint mask, inout bool viaGlass, out vec3 tint) {
			bool bent = (frame.bases.w & MODE_BENT) != 0;
			if (bent && viaGlass) {
				float arrives = bentToSun(place, towards, mask, tint);
				if (arrives >= 0.0)
					return arrives > 0.0 && farBlocked(place, towards) ? 0.0 : arrives;
			}
			tintSeen = vec3(1.0);
			glassMet = false;
			// (With light to be bent, a straight ray that meets glass is traced again bent, and the bent answer is the one
			// taken: so the straight one stops at the first glass it meets (stopAtGlass), where it went on to the end of its
			// reach for nothing, through the glass and out into the sky. Only where the bent way cannot be followed, through
			// more faces than are followed, is the straight answer wanted after all, and then it is asked again in full.)
			stopAtGlass = bent && !viaGlass;
			float arrives = blocked(place, towards, 1024.0, false, true, mask) ? 0.0 : 1.0;
			stopAtGlass = false;
			tint = tintSeen;
			if (bent && glassMet && !viaGlass) {
				viaGlass = true;
				vec3 bentTint;
				float bentArrives = bentToSun(place, towards, mask, bentTint);
				if (bentArrives >= 0.0) {
					arrives = bentArrives;
					tint = bentTint;
				} else {
					tintSeen = vec3(1.0);
					arrives = blocked(place, towards, 1024.0, false, true, mask) ? 0.0 : 1.0;
					tint = tintSeen;
				}
			}
			// and far terrain, beyond what the terrain's rays reach and the game draws: a light that got past the terrain may
			// yet be stopped by a mountain farther off (TracedSun.farStored)
			return arrives > 0.0 && farBlocked(place, towards) ? 0.0 : arrives;
		}

		// How much of the sun's light arrives at a place, 0 to 1 in quarters, and what stained glass made of it on the way
		// (tint). The sun's disc has a width, so a shadow's edge is soft, and wider the farther the thing that casts it: one
		// ray to the middle of the disc and one to a place on it; where the two disagree the place is on an edge, and two
		// more are sent. The edge of a coloured patch is soft in the same way (open item RT4): where the two rays agree on
		// the light but not on its colour, the place is on the edge of what glass throws, and the two more are sent too.
		// The colour given is that of the light that arrives: each ray's weighed by whether its light got here, and a
		// little for a ray stopped on the way, so a place in shadow under glass keeps the glass's colour for the light from
		// all round (lib/lighting.glsl).
		float sunArrives(vec3 place, float grain, uint mask, out vec3 tint) {
			vec3 sun = frame.towardsSun.xyz;
			vec3 side = normalize(cross(sun, abs(sun.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0))), up = cross(sun, side);
			float turn = grain * 6.2831853;
			const float WIDE = 0.018;
			vec3 middleTint, edgeTint, thirdTint, fourthTint;
			bool viaGlass = false;
			float middle = sunRay(place, sun, mask, viaGlass, middleTint);
			float edge = sunRay(place, normalize(sun + (side * cos(turn) + up * sin(turn)) * WIDE), mask, viaGlass, edgeTint);
			// (half a step of the colour as it is sent back, fifteen steps: closer than that the two are the same colour)
			if (middle == edge && all(lessThan(abs(middleTint - edgeTint), vec3(0.5 / 15.0)))) {
				tint = (middleTint + edgeTint) * 0.5;
				return middle;
			}
			float third = sunRay(place, normalize(sun + (side * cos(turn + 2.1) + up * sin(turn + 2.1)) * WIDE), mask, viaGlass, thirdTint);
			float fourth = sunRay(place, normalize(sun + (side * cos(turn + 4.2) + up * sin(turn + 4.2)) * WIDE * 0.5), mask, viaGlass, fourthTint);
			vec4 weight = vec4(middle, edge, third, fourth) + 0.02;
			tint = (middleTint * weight.x + edgeTint * weight.y + thirdTint * weight.z + fourthTint * weight.w) / (weight.x + weight.y + weight.z + weight.w);
			return (middle + edge + third + fourth) * 0.25;
		}

		// The late rays (TracedSun.traceLate), for what was not in the frame's depth when its own rays were sent: a pixel's
		// start, stored by OpenGL with 1 in w for a thing the game or another mod drew over the terrain (an entity, a block
		// entity) and 2 for the nearest see-through surface of the terrain (water, stained glass); 0 for none. The answer
		// goes back in the same pixel: x as the frame's own answer has the sun's (how much arrives, halved, and the colour
		// glass gave it as a whole number of 0 to 15 for each of red, green and blue), y what the start was on.
		void lateRays(ivec2 pixel) {
			vec4 start = imageLoad(late, pixel);
			uint kind = uint(start.w + 0.5);
			// (a pixel with no start was stored as all nothing, which is also the answer for it)
			if (kind == 0u || kind > 2u)
				return;
			vec3 tint;
			float arrives = sunArrives(start.xyz, hash(start.xyz * 37.0 + frame.towardsSun.w), kind == 1u ? MASK_DRAWN_OVER : MASK_ALL, tint);
			uvec3 taken = uvec3(clamp((1.0 - tint) * 15.0 + 0.5, 0.0, 15.0));
			imageStore(late, pixel, vec4(arrives * 0.5 + float(taken.r | taken.g << 4 | taken.b << 8), float(kind), 0.0, 0.0));
		}

		// The sun's maps (TracedSun.sunMaps): for each texel of each, a ray from the map's sunward side away from the sun,
		// and how far it went before it met something, as a share of the map's depth (1 where it met nothing). What it may
		// meet is what stops the sun's light elsewhere, but for the entities (see MASK_NOT_ENTITIES); and, as the frame's
		// own rays have it, a thing that gives light does not stand in the sun's way where it is brighter than what is round
		// it, and stained glass stops nothing.
		void sunMaps(ivec2 texel) {
			int size = frame.bases.z;
			if (texel.x >= size || texel.y >= size * 2)
				return;
			int which = texel.y / size;
			vec2 clip = (vec2(texel.x, texel.y - which * size) + 0.5) / float(size) * 2.0 - 1.0;
			vec4 from = mapView[frame.bases.y + which] * vec4(clip, -1.0, 1.0);
			float depth = frame.sunLight.x;
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, 0u, MASK_NOT_ENTITIES, from.xyz / from.w, 0.0, -frame.towardsSun.xyz, depth);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint marks;
					if (solidThere(query, marks) && (marks & MARK_OWN_LIGHT) == 0u)
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			bool met = rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
			float found = met ? min(rayQueryGetIntersectionTEXT(query, true) / depth, 1.0) : 1.0;
			// Far terrain: what stands sunward of the map's side shades the whole texel; what is within the map's depth, from
			// where the ray first leaves it (see farExit). Asked only where the texel is not in shade from the start, and only
			// where far terrain could be met at all.
			vec3 start = from.xyz / from.w;
			if (found > 0.0 && farBlocked(start, frame.towardsSun.xyz))
				found = 0.0;
			else if (found > 0.0) {
				float left = farExit(start, -frame.towardsSun.xyz, found * depth);
				if (left >= 0.0)
					found = min(found, left / depth);
			}
			mapDepth[texel.y * size + texel.x] = found;
		}

		// A pixel's bounced ray, or where one pixel in a few is sent one each frame and this one is not, that it was not asked
		// (one pixel in frame.horizon.w, chosen afresh each frame: 1, every pixel, by default; the others say so with 3 in
		// alpha, and trace/bounce.frag gathers the answers there are).
		void bouncedOrNot(ivec2 pixel, vec3 place, vec3 normal, float grain) {
			float share = frame.horizon.w;
			if (share <= 1.0 || hash(place * 211.0 + frame.towardsSun.w * 3.7 + 5.0) * share < 1.0)
				bounced(pixel, place, normal, grain);
			else
				imageStore(mirror, pixel, vec4(0.0, 0.0, 0.0, 3.0));
		}

		// The way a pixel's surface faces, as OpenGL squeezed it into its start's w: two numbers of ten bits.
		vec3 normalOf(vec4 start) {
			uint squeezed = uint(start.w - 1.0 + 0.5);
			return unpackNormal(vec2(squeezed & 1023u, squeezed >> 10 & 1023u) / 1023.0 * 2.0 - 1.0);
		}

		// Which part of the frame's rays this pipeline sends (TracedSun's PART_ numbers; the shader is compiled once for each
		// part used, and what a part does not send is not in it): 0 all of them in one dispatch, as they always were; 1 all
		// but the mirrored and bounced rays (and the late rays and the sun's maps); 2 the mirrored and bounced rays alone,
		// dispatched before part 1, which writes its answers over the starts the bounced rays begin from.
		const int PART = %PART%;

		// Part 2: the mirrored rays and the bounced light, as the whole does them.
		void mirroredAndBounced(ivec2 pixel) {
			bool mirrors = (frame.bases.w & 1) != 0 && mirrored(pixel);
			if ((frame.bases.w & 2) == 0 || mirrors)
				return;
			vec4 start = imageLoad(rays, pixel);
			if (start.w < 0.5) {
				imageStore(mirror, pixel, vec4(0.0));
				return;
			}
			bouncedOrNot(pixel, start.xyz, normalOf(start), hash(start.xyz * 37.0 + frame.towardsSun.w));
		}

		// ---- the lamps each group of pixels walks (open item RT28; docs/phases/15-culling-the-lights.md)
		//
		// Every pixel went through every lamp of the frame (up to 63) to find the dozen or so within whose reach it lies: in
		// the street of lights at native 3840 by 2160, eight million pixels walking 63 lamps each. Before a group of 8 by 8
		// pixels walks them, it works out together which lamps can reach any of its pixels: the box round the group's ray
		// starts, each lamp's reach against that box, one lamp to a thread. A pixel then walks those alone, in the same order
		// as before, and asks each the same question as before (in reach, and its surface facing it), so its answers are the
		// same, bit for bit: a lamp left off the group's list fails that question at every pixel of the group. (Which pixels
		// make a group matters only to how short the lists are, never to the answers: shaders/trace/depth.comp says why a
		// pixel's place on the screen must not be relied on here.) A lamp whose reach holds no surface on the screen at all,
		// out of view or wholly behind something, is on no group's list and walked by no pixel; and how many groups list each
		// lamp is counted for the CPU (LampKeeping's SEEN), which makes pictures only for lamps that light something to
		// be seen, those that light most of the screen first.
		shared int groupLow[3], groupHigh[3];
		shared uint groupLamps[2];

		// A lamp's light at a place if nothing stood in the way, as the lighting pass weighs it (lib/lighting.glsl's
		// directBlockLight: left cubed over 1 + 0.08 d squared, by its reach, and how the surface faces it as though the lamp
		// stood a little off it); nothing out of its reach or behind the surface (the lamps' loop's own test).
		float lampWeight(vec4 one, vec3 place, vec3 normal) {
			vec3 to = place - one.xyz;
			float away = length(to);
			if (away >= one.w || dot(normal, to - normal * 0.6) > 0.2 * away)
				return 0.0;
			float left = 1.0 - away / one.w;
			return left * left * left / (1.0 + 0.08 * away * away) * one.w * max(dot(normal, normalize(-to + normal * 0.6)), 0.0);
		}

		// A float as a whole number that sorts as the float does, and back.
		int sortable(float f) {
			int i = floatBitsToInt(f);
			return i >= 0 ? i : i ^ 0x7FFFFFFF;
		}

		float unsortable(int i) {
			return intBitsToFloat(i >= 0 ? i : i ^ 0x7FFFFFFF);
		}

		// The lamps of the frame that can reach any of this group's ray starts, a bit each (lamp i in bit i % 32 of number
		// i / 32). Every thread of the group comes here, whatever its pixel: it is where they wait for one another.
		uvec2 lampsOfGroup(ivec2 pixel, ivec2 size) {
			// (no lamp this frame, by day in open country most often: no list, and no waiting for one. The frame's number is
			// the same for every thread, so all leave together and no barrier is left half met: review RT-A10)
			if (frame.bases.z <= 0)
				return uvec2(0u);
			uint index = gl_LocalInvocationIndex;
			if (index == 0u) {
				for (int a = 0; a < 3; a++) {
					groupLow[a] = 0x7FFFFFFF;
					groupHigh[a] = -0x7FFFFFFF - 1;
				}
				groupLamps[0] = 0u;
				groupLamps[1] = 0u;
			}
			memoryBarrierShared();
			barrier();
			if (pixel.x < size.x && pixel.y < size.y) {
				vec4 start = imageLoad(rays, pixel);
				if (start.w >= 0.5)
					for (int a = 0; a < 3; a++) {
						atomicMin(groupLow[a], sortable(start[a]));
						atomicMax(groupHigh[a], sortable(start[a]));
					}
			}
			memoryBarrierShared();
			barrier();
			// (no ray starts in the group: the sky, or the rows the image is padded by. Every thread reads the same shared
			// number after the barrier, so again all leave together)
			if (groupLow[0] > groupHigh[0])
				return uvec2(0u);
			int at = keptFrameAt();
			if (int(index) < frame.bases.z) {
				vec4 one = light[frame.bases.y + int(index)];
				vec3 low, high;
				for (int a = 0; a < 3; a++) {
					low[a] = unsortable(groupLow[a]);
					high[a] = unsortable(groupHigh[a]);
				}
				vec3 off = max(max(low - one.xyz, one.xyz - high), vec3(0.0));
				// (a hundredth more than its reach, for the floats: a pixel's own test is of the length of its own way to the lamp)
				float reach = one.w + 0.01;
				if (one.w > 0.0 && dot(off, off) < reach * reach)
					atomicOr(groupLamps[index >> 5u], 1u << (index & 31u));
			}
			memoryBarrierShared();
			barrier();
			uvec2 list = uvec2(groupLamps[0], groupLamps[1]);
			uvec2 seen = kept[at].feedback.xy;
			if (int(index) < frame.bases.z && (seen.x | seen.y) != 0u && ((index < 32u ? list.x >> index : list.y >> (index - 32u)) & 1u) != 0u)
				atomicAdd(KeptWords(seen).word[index], 1u);
			return list;
		}

		void framePixel(ivec2 pixel, ivec2 size, uvec2 groupList);

		void main() {
			// (a lamp's picture of its own fitting: LampKeeping, made before the frame's rays that read it)
			if (PART != 2 && (frame.bases.w & MODE_NEAR) != 0) {
				makeNear(ivec2(gl_GlobalInvocationID.xy));
				return;
			}
			if (PART != 2 && (frame.bases.w & MODE_MAPS) != 0) {
				sunMaps(ivec2(gl_GlobalInvocationID.xy));
				return;
			}
			if (PART != 2 && (frame.bases.w & MODE_LATE) != 0) {
				ivec2 at = ivec2(gl_GlobalInvocationID.xy), whole = imageSize(late);
				if (at.x < whole.x && at.y < whole.y)
					lateRays(at);
				return;
			}
			ivec2 pixel = ivec2(gl_GlobalInvocationID.xy), size = imageSize(rays);
			if (PART == 2) {
				if (pixel.x < size.x && pixel.y < size.y)
					mirroredAndBounced(pixel);
				return;
			}
			// (the lamps this group can reach, worked out by all its threads together before any leaves)
			uvec2 groupList = lampsOfGroup(pixel, size);
			framePixel(pixel, size, groupList);
		}

		// One pixel's own rays: the sun, the lamps on its group's list, and in one dispatch the mirrored or bounced ray.
		void framePixel(ivec2 pixel, ivec2 size, uvec2 groupList) {
			if (pixel.x >= size.x || pixel.y >= size.y)
				return;
			bool mirrors = PART == 0 && (frame.bases.w & 1) != 0 && mirrored(pixel);
			// (which pixel of the picture this is, is not known here and must not be used for a place: shaders/trace/depth.comp;
			// the lamps' halves, below, go only by whether its column is even or odd)
			vec4 start = imageLoad(rays, pixel);
			if (start.w < 0.5) {
				imageStore(rays, pixel, vec4(0.0, 0.0, 0.0, 0.5));
				if (PART == 0 && (frame.bases.w & 2) != 0 && !mirrors)
					imageStore(mirror, pixel, vec4(0.0));
				return;
			}
			vec3 normal = normalOf(start);
			vec3 place = start.xyz;
			float grain = hash(place * 37.0 + frame.towardsSun.w);
			// (whether the surface's highlights cannot matter, as the pass that stores the starts found it: depth.comp's bit)
			bool rough = (uint(start.w - 1.0 + 0.5) >> 20 & 1u) != 0u;

			// The sun. Its disc has a width, so a shadow's edge is soft, and wider the farther the thing that casts it: one
			// ray to the middle of the disc and one to a place on it; where the two disagree the pixel is on an edge, and
			// two more are sent.
			vec3 sun = frame.towardsSun.xyz;
			// A surface turned from the sun is sent no ray, and gets none of its light: its answer is "none". (It was "all",
			// which did no harm at the pixel itself, where the lighting gives a surface turned away nothing; but the answers
			// are smoothed with their neighbours' (shaders/trace/denoise.frag), and a floor's last row before a wall that
			// faces away from the sun took a share of the wall's "all": a line of sunlight one pixel wide along every such
			// edge, in caves too, where it showed. The owner: "a white outline that gets worse when you move".)
			float arrives = 0.0;
			vec3 sunTint = vec3(1.0);
			if (dot(normal, sun) > -0.05)
				arrives = sunArrives(place, grain, MASK_ALL, sunTint);

			// The light sources. A ray from each one in reach to this place: from the light, because a light is inside its
			// own block or its own fitting, and a ray that begins there leaves by the faces' backs, which are not counted,
			// and is stopped only by what stands between: a wall, or the shade of the lamp itself.
			uvec3 reaches = uvec3(0u);
			// And what stained glass made of the lamps' light (open item RT18). A red window and a blue one lit by different
			// lamps must not make one purple light where both reach: the lamps whose light came here through glass are each
			// listed with their own colour, the LAMPS_LISTED of them that give this place the most light (as the lighting pass
			// weighs a lamp by its distance and reach, lib/lighting.glsl); for the rest that reach here, glass or none, the
			// mean of what glass made of their light, which is white where none of them came through glass.
			uint listed[LAMPS_LISTED];
			float listedStrength[LAMPS_LISTED];
			uint listedCount = 0u;
			vec3 lampTint = vec3(0.0);
			float lampsCounted = 0.0;
			// Half the lamps at each pixel, where that is asked for (TracedSun.setRayShares; a setting, off by default): those
			// whose number added to the pixel's column and to the turn is even, the turn changing every frame, so that the
			// pixels beside, in the next column, ask the other half. The passes that read the answers know the rule and take
			// each lamp's answer from the pixels that asked (trace/lamps.comp, lib/lighting.glsl). This is the one place the
			// tracer goes by which pixel it is at: it rests on the two APIs agreeing which pixel of a shared image is where,
			// as they have since docs/phases/09-vulkan-device-compute.md (and even the fault found there kept a pixel's
			// column even or odd: it moved whole blocks four pixels wide).
			// Lamps too faint here to matter, where the setting asks for it (tracedFaintLamps; LampKeeping.FAINT_SHARE; off by
			// default, the picture as approved): first the light the lamps on the group's list would give this place if nothing
			// stood in the way, as the lighting pass weighs it (directBlockLight: left cubed over 1 + 0.08 d squared, by its
			// reach, and how the surface faces it), then each lamp giving less than the share of that is faint, and is not
			// asked where its way is not proven clear (keptAnswer). Only on a rough surface (depth.comp's bit): a faint lamp's
			// highlight on polished gold is many times its light. (Another mod's light falls off more slowly than a block's; it
			// is weighed here as a block's, and may be taken as fainter than it is: one more reason this is a setting.)
			float faintShare = uintBitsToFloat(kept[keptFrameAt()].feedback.w), faintBelow = -1.0;
			if (faintShare > 0.0 && rough) {
				float all = 0.0;
				uvec2 weigh = groupList;
				while ((weigh.x | weigh.y) != 0u) {
					int i = weigh.x != 0u ? findLSB(weigh.x) : 32 + findLSB(weigh.y);
					if (i < 32)
						weigh.x &= weigh.x - 1u;
					else
						weigh.y &= weigh.y - 1u;
					all += lampWeight(light[frame.bases.y + i], place, normal);
				}
				faintBelow = all * faintShare;
			}
			// (Walked: the lamps on this group's list, lampsOfGroup, in the order of their numbers, as every lamp was before.)
			int lampTurn = int(frame.overhead.w + 0.5);
			uvec2 left = groupList;
			while ((left.x | left.y) != 0u) {
				int i = left.x != 0u ? findLSB(left.x) : 32 + findLSB(left.y);
				if (i < 32)
					left.x &= left.x - 1u;
				else
					left.y &= left.y - 1u;
				if (lampTurn != 0 && ((pixel.x + i + lampTurn - 1) & 1) != 0)
					continue;
				vec4 one = light[frame.bases.y + i];
				vec3 to = place - one.xyz;
				float away = length(to);
				// (A surface turned from the light gets none and no ray is sent. But a light set into a wall is behind the
				// wall's own face, half a block back: the light is taken to stand that far out from the surface, as the
				// lighting pass takes it, or a sea lantern in a wall lit nothing of the wall round it.)
				if (away >= one.w || dot(normal, to - normal * 0.6) > 0.2 * away)
					continue;
				bool stopped = false;
				tintSeen = vec3(1.0);
				float turn = frame.towardsSun.w;
				// (the light is taken to be a little ball, not a point, so its shadows' edges are not razor sharp)
				// (and a different place in the ball each frame: the lamps' answers are steadied over time, shaders/trace/lamps.comp,
				// which has nothing to steady while every frame asks the same question; the grain stood still, and showed
				// wherever a lamp shines through its own louvres)
				vec3 from = one.xyz + (vec3(hash(place * 91.0 + float(i) + turn), hash(place * 53.0 + float(i) + 7.0 + turn), hash(place * 71.0 + float(i) + 3.0 + turn)) - 0.5)
					* 0.07;
				vec3 way = place - from;
				float far = length(way);
				// A lamp's own fitting, and the light it throws. A lantern's light is at its block's middle, above the lantern's
				// body, and the body's top stopped every ray that went down steeply: a lantern on a floor stood in a dark
				// square three blocks wide (the owner: "strange dark square around it"); a hanging lamp's shade left the floor
				// under it dark ("pedestal lamp should be casting light downward"). Within half a block of the lamp each way,
				// its own block:
				//   quads with holes (the models of lanterns, torches, fires) never stop its light;
				//   nothing drawn apart from the terrain there (by a block entity or Flywheel: another mod's lamp head) stops
				//   the light it throws down, which is what a shade is for. Whether a ray counts as going down is decided
				//   with a grain that changes each frame, between a seventh and a half of its length downwards, and the
				//   answers are steadied over time (shaders/trace/lamps.comp): with one fixed slope there was a bright disc
				//   with a hard edge under every lamp (tried).
				// The terrain's own quads without holes always count, there as anywhere: a lamp that is not at its block's
				// middle (another mod's light, put where its lens is) has a wall within that half block, and with nothing
				// there counting its light came through the wall onto the floor on the other side, in grains (seen, with a
				// Veil light a block and a half behind a wall). Sideways and up a fitting still shapes its lamp's light: a
				// bollard's cap and louvres (with nothing in a lamp's own block counting, a street of bollards was lit
				// evenly from end to end, tried).
				// (Asked of the acceleration structure in as few queries as give those answers: a query has a cost of its own,
				// in finding its way down the structure to where the ray begins, before it meets anything. A ray thrown down is
				// two questions, the terrain alone in the lamp's own block and everything beyond it, asked in one query that
				// tells them apart by how far along the ray a face is met (blockedThrownDown; it was two queries, beyond first
				// and the own block where that one was not stopped: docs/phases/15-cost-of-the-lamps-passes.md, and
				// 15-cost-of-the-frames-rays.md). Any other ray asks everything all the way, in one query from the lamp, which
				// passes quads with holes while they are within the lamp's own block: what the two queries it was asked in
				// answered.)
				// (And where the lamp is kept, LampKeeping, its ray within a sphere round it, where those rules hold, is answered
				// by the lamp's picture made by rays by those same rules; beyond it the ray is proven clear where nothing lies in
				// its way, else asked from the sphere on: keptAnswer, docs/phases/15-the-lamps-rays.md. -1: sent whole, as here.)
				vec3 along = way / far;
				float reach = far - 0.05, clear = min(reach, 0.49 / max(abs(along.x), max(abs(along.y), abs(along.z))));
				// (how much light the lamp gives here is weighed only where faint lamps are asked for: faintBelow is -1 otherwise)
				if (reach > 0.01) {
					int kept = keptAnswer(i, one.xyz, from, along, reach, place, turn, faintBelow > 0.0 && lampWeight(one, place, normal) < faintBelow);
					if (kept >= 0) {
						stopped = kept == 1;
					} else {
						// (thrown down or not: the grain is drawn only for a ray sent whole, the one that asks it)
						bool down = -along.y >= 0.15 + 0.35 * hash(place * 29.0 + float(i) + 11.0 + turn);
						if (down) {
							stopped = blockedThrownDown(from, along, reach, clear, MASK_ALL);
						} else {
							holesCountFrom = clear;
							stopped = blocked(from, along, reach, true, false, MASK_ALL);
						}
					}
					holesCountFrom = 0.0;
				}
				if (!stopped) {
					reaches[i / 21] |= 1u << uint(i % 21);
					uvec3 steps = uvec3(clamp((1.0 - tintSeen) * float(LAMP_STEPS) + 0.5, 0.0, float(LAMP_STEPS)));
					if (steps == uvec3(0u)) {
						lampTint += vec3(1.0);
						lampsCounted += 1.0;
					} else {
						float left = 1.0 - away / one.w;
						float strength = left * left * left / (1.0 + 0.08 * away * away) * one.w;
						uint entry = uint(i) | steps.r << 6 | steps.g << 11 | steps.b << 16;
						// (kept if there is room, or in place of the weakest listed if this one is stronger; whichever is
						// not kept goes into the mean for the rest)
						uint weakest = 0u;
						for (uint k = 1u; k < listedCount; k++)
							if (listedStrength[k] < listedStrength[weakest])
								weakest = k;
						uint dropped = entry;
						bool drops = true;
						if (listedCount < LAMPS_LISTED) {
							listed[listedCount] = entry;
							listedStrength[listedCount] = strength;
							listedCount++;
							drops = false;
						} else if (strength > listedStrength[weakest]) {
							dropped = listed[weakest];
							listed[weakest] = entry;
							listedStrength[weakest] = strength;
						}
						if (drops) {
							lampTint += 1.0 - vec3(dropped >> 6 & 31u, dropped >> 11 & 31u, dropped >> 16 & 31u) / float(LAMP_STEPS);
							lampsCounted += 1.0;
						}
					}
				}
			}
			// The sun's answer and the colour glass gave it go back in the one number: how much arrives, halved, and added
			// to it a whole number that is how much of each of red, green and blue was taken out. (GL's
			// side takes them apart: terrain/resolve.frag, trace/denoise.frag.)
			// (four bits a colour for the sun's, 0 to 15; then three a colour for the lamps' that are not listed, 0 to 7.
			// With how much arrives, which is a whole number of quarters, that is the whole of what the number can hold
			// exactly.)
			uvec3 taken = uvec3(clamp((1.0 - sunTint) * 15.0 + 0.5, 0.0, 15.0));
			uvec3 lampTaken = uvec3(clamp((1.0 - (lampsCounted > 0.0 ? lampTint / lampsCounted : vec3(1.0))) * 7.0 + 0.5, 0.0, 7.0));
			// how many lamps are listed, above red's lights (a whole number under 2^24 still, which the float holds exactly)
			reaches.r |= listedCount << LAMPS_LISTED_SHIFT;
			imageStore(rays, pixel, vec4(vec3(reaches), arrives * 0.5
				+ float(taken.r | taken.g << 4 | taken.b << 8 | lampTaken.r << 12 | lampTaken.g << 15 | lampTaken.b << 18)));
			// and the lamps listed, lamp k's bits from bit LAMP_ENTRY_BITS * k of the sixty-four in the two numbers
			if (listedCount > 0u) {
				uvec2 words = uvec2(0u);
				for (uint k = 0u; k < listedCount; k++) {
					uint bit = k * LAMP_ENTRY_BITS;
					if (bit < 32u)
						words.x |= listed[k] << bit;
					if (bit + LAMP_ENTRY_BITS > 32u)
						words.y |= bit >= 32u ? listed[k] << (bit - 32u) : listed[k] >> (32u - bit);
				}
				imageStore(lamps, pixel, uvec4(words, 0u, 0u));
			}
			if (PART == 0 && (frame.bases.w & 2) != 0 && !mirrors)
				bouncedOrNot(pixel, place, normal, grain);
		}
		""";
}
