package com.comedymonkey.aetheris.trace;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkDevice;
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
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ComputePipeline;
import com.comedymonkey.aetheris.gfx.vk.DescriptorBinding;
import com.comedymonkey.aetheris.gfx.vk.DescriptorLayout;
import com.comedymonkey.aetheris.gfx.vk.DescriptorSet;
import com.comedymonkey.aetheris.gfx.vk.Fence;
import com.comedymonkey.aetheris.gfx.vk.Image;
import com.comedymonkey.aetheris.gfx.vk.ImageView;
import com.comedymonkey.aetheris.gfx.vk.QueryPool;
import com.comedymonkey.aetheris.gfx.vk.Sampler;
import com.comedymonkey.aetheris.gfx.vk.ShippedSpirv;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.terrain.SpinningParts;
import com.comedymonkey.aetheris.terrain.SunTracer;

/**
 * Shadows by hardware ray tracing, of the sun and of the light sources: Vulkan beside the game's OpenGL
 * (docs/architecture/10-phase-plan.md, Vulkan track; docs/phases/07-traced-sun-shadows-step1.md, 08 and 09).
 * <p>
 * What is in the rays' world, and where, is the ray scene's to keep ({@link RayScene}: the sections' structures built
 * from the terrain where it lies, the moving structures, far terrain, the entities' and the other shapes, and the
 * top-level structure placed over them each frame). This is the frame: the commands each frame's work is recorded in,
 * the ray shader's pipelines and what it binds, the images its answers go into, and their handing over to OpenGL and
 * back. Every frame a compute shader sends rays from every pixel: towards the sun or moon, and from each light
 * source in reach to the pixel. The same shader, in the same submission, traces the sun's maps (sunMaps): the shadow
 * maps' two pictures made by rays, into a buffer OpenGL reads. Later in the frame, once the entities are drawn and before
 * the water and glass are, it sends the late rays (traceLate): towards the sun from each pixel of what the game drew over
 * the terrain and of the nearest water or glass, through the structure the frame's rays went through, in the first shared
 * image again (its own answers read by then) and a submission of its own, handed over and back as the first, over as
 * much of the image as OpenGL found starts in: all of it, or none.
 * <p>
 * One image is shared with OpenGL and both read and write it. OpenGL stores where each pixel's rays are to start and
 * which way its surface faces; the answers come back in the same pixel. Nothing here may depend on which pixel of the
 * picture a piece of that image is: the two APIs lay the image's memory out differently (shaders/trace/depth.comp).
 * The colours glass gave each lamp's light go into a fourth image, of eight bytes a pixel, written at the pixel the
 * start was read from in the first: that it is the same pixel for OpenGL rests on the two APIs agreeing which pixel is
 * where in a shared image, as they have since the cure of docs/phases/09-vulkan-device-compute.md; the lighting pass
 * believes an entry only for a lamp the first image says reached the pixel (docs/phases/14-light-through-glass.md).
 * <p>
 * Windows only.
 */
public final class TracedSun implements SunTracer {
	/** The scene's (RayScene), named here as the frame uses them. */
	private static final int MOST_INSTANCES = RayScene.MOST_INSTANCES, FRAMES = RayScene.FRAMES, MOST_LIGHTS = 63;
	/**
	 * The frame's push constants: five vectors, and two for lava met by mirrored rays (setLava); with the parts spinning
	 * fast taken apart (LMP20, SpinningParts.ON), one more, where this frame's cylinders are and how many (putSpinners).
	 */
	private static final int PUSH_BYTES = SpinningParts.ON ? 128 : 112, LAVA_AT = 80, SPINNERS_AT = 112;
	/**
	 * The late rays' groups (traceLate): three 32-bit numbers, in a buffer of this many bytes, shared with OpenGL, which
	 * writes them and the dispatch reads them.
	 */
	static final int LATE_GROUPS_BYTES = 256;
	private static final int USE_LATE_GROUPS = RayScene.USE_ARENA | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
	/**
	 * What a dispatch of the ray shader does, in the fourth of its numbers (the shader has the same): the frame's rays, with
	 * 1 for mirrored rays and 2 for bounced light added; the late rays (traceLate); the sun's maps (sunMaps). MODE_BENT is
	 * added to the frame's and the late rays while light through glass is to be bent (setBentLight).
	 */
	private static final int MODE_LATE = 4, MODE_MAPS = 8, MODE_BENT = 16;
	/**
	 * Added to the frame's and the late rays' mode: the places on the sun's disc each pixel's rays go to follow a sequence
	 * from frame to frame (the place's own chance turned by the golden ratio's share of a turn each frame), not a fresh
	 * chance each frame (review RT-A12). The same rays; along a soft edge the steadied shadow settles sooner and crawls less,
	 * most where the camera stands still and the world is not shifted for an upscaler. On by default;
	 * {@code -Daetheris.sunDiscSequence=false} draws a fresh chance each frame as before. Read once.
	 */
	private static final int MODE_SUN_SEQUENCE = 64;
	static final boolean SUN_DISC_SEQUENCE = Boolean.parseBoolean(System.getProperty("aetheris.sunDiscSequence", "true"));
	private static final int SUN_MODES = SUN_DISC_SEQUENCE ? MODE_SUN_SEQUENCE : 0;
	/**
	 * Added to the late rays' mode (traceLate, with setLateMirrors): MODE_LATE_MIRRORS sends, from each start that carries
	 * one, a smooth see-through surface's mirrored ray beside its ray to the sun (shaders/trace/seethrough.frag stored the
	 * way, shaders/trace/late.comp carried it); MODE_LATE_SPLIT has the late rays sent in two dispatches that take a pixel
	 * each, the one with MODE_LATE_MIRRORS the pixels with a mirrored ray and the other the rest. So the part that sends
	 * the sun's and the lamps' rays (PART_FIRST) keeps out the mirrored ray's deep path, as it does for the frame's rays
	 * (inSeveralParts), and the mirrored late rays go by the pipeline that has it (PART_WHOLE).
	 */
	private static final int MODE_LATE_MIRRORS = 128, MODE_LATE_SPLIT = 256;
	/**
	 * Which part of the frame's rays a pipeline of the ray shader sends (the shader's PART; inSeveralParts): all of them
	 * in one dispatch; all but the mirrored and bounced rays, with the late rays and the sun's maps; the mirrored and
	 * bounced rays alone.
	 */
	public static final int PART_WHOLE = 0, PART_FIRST = 1, PART_SECOND = 2, PARTS = 3;
	private static final String[] PART_NAMES = {"traced light", "traced light: sun, lamps, late rays and maps", "traced light: mirrored and bounced rays"};
	/**
	 * What the ray shader binds, and what the descriptor set is written with: the top-level structure, the rays' image,
	 * the block atlas, the table of structures, the lights, the mirrored rays' image, the late rays' image, the buffer
	 * the sun's maps are traced into, their views, the lamps' colours' image, what far terrain's rays are told each
	 * frame, what they are told of the lamps kept (LampKeeping), and the top-level structure far terrain's queries go
	 * through (RayScene.farWorld: its own, or the main one).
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
		new DescriptorBinding(11, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(12, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR));
	/**
	 * The lamps' colours' image (lampColourImage): two 32-bit whole numbers a pixel, as both APIs name the format. Eight
	 * bytes a pixel, where the rays' images are sixteen.
	 */
	private static final int LAMPS_FORMAT = VK_FORMAT_R32G32_UINT, LAMPS_GL_FORMAT = 0x823C;
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");

	private final GfxDevice gfx;
	private final VulkanDevice vulkan;
	private final VkDevice device;
	/** What is in the rays' world, and where. */
	private final RayScene scene;
	/**
	 * Readings of the GPU's clock through each frame's Vulkan work, for the whole frame's ledger (diag.WholeFrame):
	 * {@link #RAY_STAMPS} through the frame's rays and {@link #LATE_STAMPS} round the late rays, in each frame's slot;
	 * null where the card cannot time its compute work. Taken only while the ledger is running, and read when the slot's
	 * fence has been waited for, so reading never waits. The frame's rays are read three times over (batch 14, 14.0): after
	 * the lamps' pictures are made (LampKeeping.record), after the mirrored and bounced rays (the second part, where the
	 * rays are sent in two), and after the sun's and lamps' rays; so what was one stretch, "frame rays", is three.
	 */
	private final QueryPool stampPool;
	private static final int RAY_STAMPS = 9, LATE_STAMPS = 2, SLOT_STAMPS = RAY_STAMPS + LATE_STAMPS;
	/** Nanoseconds in one tick of the GPU's clock. */
	private final float stampNanos;
	/** The ledger's frame each slot's rays, and late rays, were submitted in; 0 for not timed. */
	private final long[] stampedFrame = new long[FRAMES], lateStampedFrame = new long[FRAMES];
	/** The parts of the frame's Vulkan work, one for each stretch between two of its readings. */
	private static final int[] RAY_PARTS = {WholeFrame.VK_RAYS_COMPACTION, WholeFrame.VK_RAYS_BUILDS, WholeFrame.VK_RAYS_SHAPES, WholeFrame.VK_RAYS_TOP,
		WholeFrame.VK_RAYS_LAMP_PICTURES, WholeFrame.VK_RAYS_MIRRORED, WholeFrame.VK_RAYS_TRACE, WholeFrame.VK_RAYS_MAPS};
	private final Buffer lights;
	private final long lightsAt;
	/**
	 * Whether a lamp the light grid's cell under a pixel does not list is asked in turn there, as a faint lamp is (review
	 * LMP4; setLightCells): its answer is read at that pixel only by the light in the air and by the steadying of a
	 * neighbour in another cell, never by the lighting. Off by default (the owner's decision of 2026-12-02): measured in the
	 * street at night it saved no measurable ray time and adds grain to the light in the air; {@code
	 * -Daetheris.unlistedLampsInTurn=true} turns it on. Read once.
	 */
	static final boolean UNLISTED_IN_TURN = Boolean.parseBoolean(System.getProperty("aetheris.unlistedLampsInTurn", "false"));
	/** The light grid's cells (ChosenLights: 32 by 16 by 32 of four blocks), and a frame's region of them: its corner, then a cell's lists in two words each. */
	static final int LIGHT_CELLS = 32 * 16 * 32, CELLS_BYTES = 16 + LIGHT_CELLS * 8;
	/** The lists, a region a frame in flight (the shader's LightCells), and the lists last given and how many times they had been made then (setLightCells). */
	private final Buffer cells;
	private final long cellsAt;
	private long[] cellMasks;
	private int cellsMade;
	private float cellsCornerX, cellsCornerY, cellsCornerZ;
	/** For each frame's region, the making of the lists last copied there (Integer.MIN_VALUE for none). */
	private final int[] cellsCopied = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
	private final VkCommandBuffer[] commands, lateCommands;
	/** For each frame in flight: whether the GPU has done with its main work, and with its late rays (traceLate). */
	private final Fence[] fences = new Fence[FRAMES], lateFences = new Fence[FRAMES];
	private final boolean[] fenceInUse = new boolean[FRAMES], lateFenceInUse = new boolean[FRAMES];
	private final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
	private final Gl46Sharing.Semaphore glToVulkan, glToOpenGl;
	/**
	 * The ray shader's pipelines, one for each part of the frame's rays it may be compiled to send (PART_WHOLE,
	 * PART_FIRST, PART_SECOND: the shader's PART), each made when first wanted; and the layout they are made with.
	 */
	private final ComputePipeline[][] pipelines = new ComputePipeline[PARTS][VARIANTS];
	private final DescriptorLayout layout;
	private final DescriptorSet set;
	/** The lamps' rays kept where they can be: their pictures, the grids, and what the ray shader is told of them. */
	private final LampKeeping keeping;
	private final Sampler sampler;
	private final List<Buffer> buffers = new ArrayList<>();
	private final List<GpuBuffer> handed = new ArrayList<>();

	private Image atlasImage;
	private ImageView atlasView;
	private int width, height, paddedWidth, paddedHeight;
	/**
	 * The size the shared images were made at: the largest padded size asked for since. A smaller size is answered in
	 * their corner (paddedWidth by paddedHeight) and nothing is made again: NVIDIA's OpenGL keeps about the whole of each
	 * texture made on shared memory after it is deleted (driver 621.40), so every image made again at a change of render
	 * scale or window size was memory lost for the session (review VK8).
	 */
	private int madeWidth, madeHeight;
	private VulkanDevice.SharedImage raysImage, mirrorImage, lampsImage;
	private ImageView raysView, mirrorView, lampsView;
	private Gl46Sharing.Texture glRays, glMirror, glLamps;
	private GpuTexture raysTexture, mirrorTexture, lampsTexture;
	/**
	 * The mirror image and the lamps' colours' image are made when first wanted (mirrorImage, with traced reflections or
	 * bounced light on; trace, with a lamp to ask about), not with the rays' image: at native 4K they are 142 and 71 MB
	 * (review RT-A8). Until then the shader's bindings for them hold these, of a pixel each, which it never reaches: it
	 * reads and stores the mirror image only when told to mirror or bounce, and stores the lamps' only for a lamp listed.
	 */
	private final Image noMirror, noLamps;
	private final ImageView noMirrorView, noLampsView;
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
	/** What mirrored rays draw lava by (setLava, putLava): the time and the look's strength, and the camera as last traced from. */
	private float lavaTime, lavaLook = -1, lavaFractionX, lavaFractionY, lavaFractionZ;
	private int lavaCameraX, lavaCameraY, lavaCameraZ;
	private float lateTowardsX, lateTowardsY, lateTowardsZ;
	/**
	 * Whether the late rays are to send the mirrored rays of the smooth see-through surfaces whose starts carry one
	 * (setLateMirrors); and the light they are lit by, the frame's mirrored rays' (trace's mirrorLight: the sun's light,
	 * the sky overhead and the horizon, and the daylight), with whether this frame's rays had it (they mirrored).
	 */
	private boolean lateMirrors, lateLightKnown;
	private final float[] lateLight = new float[10];

	// the sun's maps (sunMaps): where they are traced to, shared with OpenGL, and where each frame's two views go
	private final VulkanDevice.SharedBuffer mapsMemory;
	private final GpuBuffer mapsBuffer;
	private final Buffer mapViews;
	private final long mapViewsAt;
	/** The two maps' views for this frame, given by sunMaps; null for no maps this frame. */
	private float[] mapsWanted;
	private float mapsDepthRange;

	/**
	 * Whether OpenGL's wait for the frame's rays is left to {@link #awaitRays} (review VK5), so that the renderer can give
	 * OpenGL work that does not read the rays' answers between handing the rays over and taking them back, for the GPU to
	 * do while Vulkan traces; or asked for at once in {@link #trace}, as before, OpenGL then doing nothing until Vulkan
	 * has finished. Read once, when the tracer is made: {@code -Daetheris.raysWaitLate=false}, or the check script's
	 * {@code -Props} and the tracer made again, waits at once as before, and the renderer keeps its old order.
	 */
	private final boolean raysWaitLate = Boolean.parseBoolean(System.getProperty("aetheris.raysWaitLate", "true"));
	/**
	 * Whether OpenGL is still to be told to wait for the frame's rays ({@link #trace} handed them over and
	 * {@link #awaitRays} has not been called since), and the buffers and images it handed over, which it takes back with
	 * the wait: the same as it handed over, whatever has been made since.
	 */
	private boolean raysOwed;
	private final List<GpuBuffer> owedBuffers = new ArrayList<>();
	private Gl46Sharing.Texture[] owedImages = {};

	private int frame;
	/** Time spent on the CPU in each part of a frame's work, in nanoseconds, since stats() was last asked. */
	private final long[] spent = new long[5];
	private int spentFrames;
	/** And in sending the late rays (traceLate), and in how many frames they were sent. */
	private long spentLate;
	private int lateFrames;
	private boolean closed;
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
		// The ray scene first: it checks that the card can build structures from the terrain where it lies, and refuses
		// before anything else is made. (A refusal goes back through create, which lets the device go as a set-up that
		// failed.) It tells the lamps' keeping, made below, of each section changed.
		scene = new RayScene(gfx, vulkan, this::buffer, this::nearBuffer, this::giveBack, this::noFrameInFlight, this::sectionChanged);
		long lightBytes = (long) (MOST_LIGHTS + 1) * 16 * FRAMES;
		lights = nearBuffer("traced light: lights", lightBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		lightsAt = lights.mappedAddress();
		cells = nearBuffer("traced light: the light grid's lists", (long) CELLS_BYTES * FRAMES,
			VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, true);
		cellsAt = cells.mappedAddress();

		try (MemoryStack stack = MemoryStack.stackPush()) {
			// (timestamps on every queue that computes, or none: then the ledger has no Vulkan figures for the rays)
			org.lwjgl.vulkan.VkPhysicalDeviceProperties properties = org.lwjgl.vulkan.VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(vulkan.physical(), properties);
			boolean timestamps = properties.limits().timestampComputeAndGraphics();
			stampNanos = properties.limits().timestampPeriod();
			stampPool = timestamps ? vulkan.createQueryPool("traced light: timestamps", VK_QUERY_TYPE_TIMESTAMP, FRAMES * SLOT_STAMPS) : null;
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
				// (and the late rays' mirrored rays' pipeline, where see-through surfaces are given them: traceLate)
				if (com.comedymonkey.aetheris.terrain.GlassMirrors.on())
					pipeline(PART_WHOLE);
			} else {
				pipeline(PART_WHOLE, variant);
				pipeline(PART_WHOLE);
			}
			set = vulkan.createDescriptorSet("traced light", layout);
			set.writeAccelerationStructure(0, scene.world());
			set.writeAccelerationStructure(12, scene.farWorld());
			noMirror = placeholder("traced light: no mirrored rays", VK_FORMAT_R32G32B32A32_SFLOAT);
			noMirrorView = vulkan.createImageView("traced light: no mirrored rays", noMirror);
			noLamps = placeholder("traced light: no lamps' colours", LAMPS_FORMAT);
			noLampsView = vulkan.createImageView("traced light: no lamps' colours", noLamps);
			set.writeBuffer(3, scene.table());
			set.writeBuffer(4, lights);
			// The sun's maps: traced here into memory OpenGL reads (a buffer: bytes in order for both APIs, so that which
			// texel is which needs no agreeing on, as it would in a shared image), and the two views they are traced from.
			long mapBytes = (long) SUN_MAP_SIZE * SUN_MAP_SIZE * 2 * Float.BYTES;
			mapsMemory = vulkan.createSharedBuffer(new BufferDesc("traced light: the sun's maps", mapBytes, BufferUsage.GPU_ONLY, MemoryCategory.FRAME), RayScene.USE_ARENA);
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
			set.writeBuffer(10, scene.farFrames());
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
		// until the block atlas is given: one white texel, which has no holes
		ByteBuffer white = MemoryUtil.memAlloc(4);
		white.putInt(0, -1);
		setAtlas(white, 1, 1);
		MemoryUtil.memFree(white);
	}

	@Override
	public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		scene.setEntities(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setBlockEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		sceneChanges++;
		scene.setBlockEntities(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		sceneChanges++;
		scene.setParts(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, boolean castShadows, double anchorX, double anchorY, double anchorZ) {
		scene.setEntities(corners, looks, quadCount, castShadows, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setBlockEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		sceneChanges++;
		scene.setBlockEntities(corners, looks, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setParts(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		sceneChanges++;
		scene.setParts(corners, looks, quadCount, anchorX, anchorY, anchorZ);
	}

	/**
	 * Counts every change given of what the sun's maps' rays can meet, and every frame that leaves a structure waiting to
	 * be built (sceneChanges, review RT-A3): each scene method but the entities' (the maps' rays pass entities,
	 * MASK_NOT_ENTITIES in vk/traced_light.comp's sunMaps), whether or not what it gives differs.
	 */
	private long sceneChanges;

	@Override
	public long sceneChanges() {
		return sceneChanges;
	}

	@Override
	public boolean takesSpinners() {
		return scene.takesSpinners();
	}

	@Override
	public void setSpinners(ByteBuffer corners, ByteBuffer looks, int quadCount, ByteBuffer proxies, int proxyCount, double anchorX, double anchorY,
		double anchorZ) {
		scene.setSpinners(corners, looks, quadCount, proxies, proxyCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setAtlas(ByteBuffer pixels, int atlasWidth, int atlasHeight) {
		setAtlas(pixels, atlasWidth, atlasHeight, null);
	}

	/**
	 * The block atlas, with its regions (the game's sprites, x, y, width and height each; null for none known), from which
	 * the scene builds the atlas's opacity micromaps where they are in use (RayScene.setAtlas, OpacityMicromaps).
	 */
	@Override
	public void setAtlas(ByteBuffer pixels, int atlasWidth, int atlasHeight, int[] regions) {
		sceneChanges++;
		if (closed)
			return;
		long bytes = (long) atlasWidth * atlasHeight * 4;
		waitForAll();
		Buffer stage = buffer("traced light: atlas upload", bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), stage.mappedAddress(), bytes);
		Image image = vulkan.createImage("traced light: atlas", atlasWidth, atlasHeight, VK_FORMAT_R8G8B8A8_UNORM,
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
		ImageView view = vulkan.createImageView("traced light: atlas", image);
		set.writeSampledImage(2, view, sampler);
		destroyAtlas();
		atlasImage = image;
		atlasView = view;
		buffers.remove(stage);
		stage.close();
		// (its opacity micromaps, of the same texels, with every frame finished: waitForAll above)
		scene.setAtlas(pixels, atlasWidth, atlasHeight, regions);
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
		return scene.meshBuffers();
	}

	/** A section built anew, stored again or let go of, as the scene tells it: the lamps' keeping is told (LampKeeping.sectionChanged). */
	private void sectionChanged(long section) {
		keeping.sectionChanged(section);
	}

	/** Whether the GPU has finished every frame's work and late rays given it (RayScene, for an arena buffer let go of). */
	private boolean noFrameInFlight() {
		for (int i = 0; i < FRAMES; i++)
			if (fenceInUse[i] && vkGetFenceStatus(device, fences[i].handle()) != VK_SUCCESS
				|| lateFenceInUse[i] && vkGetFenceStatus(device, lateFences[i].handle()) != VK_SUCCESS)
				return false;
		return true;
	}

	@Override
	public void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {
		sceneChanges++;
		scene.sectionStored(section, meshBuffer, meshOffset, solidVertices, holedVertices, blended, blendedCount);
	}

	@Override
	public void sectionReleased(long section) {
		sceneChanges++;
		scene.sectionReleased(section);
	}

	@Override
	public void structureStored(long structure, ByteBuffer mesh, int vertexCount, ByteBuffer blended, int blendedCount) {
		sceneChanges++;
		scene.structureStored(structure, mesh, vertexCount, blended, blendedCount);
	}

	@Override
	public void farStored(long patch, ByteBuffer mesh, int quadCount, int level, long originX, long originZ) {
		sceneChanges++;
		scene.farStored(patch, mesh, quadCount, level, originX, originZ);
	}

	@Override
	public void farShown(long patch, int how) {
		sceneChanges++;
		scene.farShown(patch, how);
	}

	@Override
	public void farReleased(long patch) {
		sceneChanges++;
		scene.farReleased(patch);
	}

	@Override
	public void farCover(ByteBuffer cover, float coverBlocks, float clearBlocks, float topY) {
		// (given every frame far terrain is in the rays' world: a change only when it says something else, sceneChanges)
		if (coverChanged(cover, coverBlocks, clearBlocks, topY))
			sceneChanges++;
		scene.farCover(cover, coverBlocks, clearBlocks, topY);
	}

	/** Far terrain's cover as last given (farCover), as RayScene keeps it: its first 2048 bytes, and its three numbers. */
	private final byte[] coverGiven = new byte[2048], coverNow = new byte[2048];
	private boolean coverWasGiven, coverHad;
	private float coverBlocksGiven, clearBlocksGiven, topGiven;

	/** Whether far terrain's cover says something other than when it was last given; it is kept as given now. */
	private boolean coverChanged(ByteBuffer cover, float coverBlocks, float clearBlocks, float topY) {
		boolean had = cover != null;
		int bytes = had ? Math.min(cover.capacity(), coverNow.length) : 0;
		java.util.Arrays.fill(coverNow, (byte) 0);
		if (had)
			cover.get(0, coverNow, 0, bytes);
		boolean changed = !coverWasGiven || had != coverHad || Float.floatToIntBits(coverBlocks) != Float.floatToIntBits(coverBlocksGiven)
			|| Float.floatToIntBits(clearBlocks) != Float.floatToIntBits(clearBlocksGiven) || Float.floatToIntBits(topY) != Float.floatToIntBits(topGiven)
			|| !java.util.Arrays.equals(coverNow, coverGiven);
		System.arraycopy(coverNow, 0, coverGiven, 0, coverNow.length);
		coverWasGiven = true;
		coverHad = had;
		coverBlocksGiven = coverBlocks;
		clearBlocksGiven = clearBlocks;
		topGiven = topY;
		return changed;
	}

	@Override
	public void structurePlaced(long structure, float[] rotation, double x, double y, double z) {
		sceneChanges++;
		scene.structurePlaced(structure, rotation, x, y, z);
	}

	@Override
	public void structureReleased(long structure) {
		sceneChanges++;
		scene.structureReleased(structure);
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
	private Image placeholder(String label, int format) {
		Image image = vulkan.createImage(label, 1, 1, format, VK_IMAGE_USAGE_STORAGE_BIT, MemoryCategory.FRAME);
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
	public void setLightCells(long[] masks, int made, float cornerX, float cornerY, float cornerZ) {
		cellMasks = masks != null && masks.length == LIGHT_CELLS ? masks : null;
		cellsMade = made;
		cellsCornerX = cornerX;
		cellsCornerY = cornerY;
		cellsCornerZ = cornerZ;
	}

	@Override
	public void setLava(float time, float look) {
		lavaTime = time;
		lavaLook = look;
	}

	/**
	 * Writes what mirrored rays draw lava by into the push constants (frame.lavaCamera and frame.lavaPlace in
	 * traced_light.comp): the camera's block, the look's strength (as the bits of a float, in the fourth), the camera's
	 * place within its block and the time. A look of less than 0 (as until setLava is called) has lava lit as ground.
	 */
	/**
	 * Where this frame's region of the cylinders the parts spinning fast sweep is, and how many it holds (LMP20: the ray
	 * shader's frame.spinners, put in by withSpinners), when they are taken apart; nothing otherwise.
	 */
	private void putSpinners(ByteBuffer push, int slot) {
		if (SpinningParts.ON)
			push.putLong(SPINNERS_AT, scene.spinnersAddress(slot)).putInt(SPINNERS_AT + 8, scene.spinnersPlaced(slot)).putInt(SPINNERS_AT + 12, 0);
	}

	private void putLava(ByteBuffer push) {
		push.putInt(LAVA_AT, lavaCameraX).putInt(LAVA_AT + 4, lavaCameraY).putInt(LAVA_AT + 8, lavaCameraZ).putFloat(LAVA_AT + 12, lavaLook)
			.putFloat(LAVA_AT + 16, lavaFractionX).putFloat(LAVA_AT + 20, lavaFractionY).putFloat(LAVA_AT + 24, lavaFractionZ).putFloat(LAVA_AT + 28, lavaTime);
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
	public static String shaderSource(int part, int variant, boolean debugMirror) {
		String text = SHADER.replace("%DEBUG_MIRROR%", debugMirror ? "true" : "false").replace("%PART%", Integer.toString(part))
			.replace("%WALK%", (variant & VARIANT_NO_WALK) != 0 ? "0" : "1");
		// (with the parts spinning fast taken apart, LMP20, a dev run's alone: that text is not shipped, and is compiled there)
		text = SpinningParts.ON ? withSpinners(text) : text;
		// (and with lamps resampled, LMP8, likewise: ResampledLamps.ON, -Daetheris.resampledLamps)
		return ResampledLamps.ON ? ResampledLamps.into(text) : text;
	}

	/**
	 * The ray shader's text with the parts spinning fast put in (LMP20; SpinningParts, -Daetheris.blurredSpinners): where
	 * the frame's cylinders are, after the push constants' last; vk/traced_light_spinners.glsl after the grain's hash; and
	 * a ray towards the sun (sunRay) and a lamp's (askLamp) stopped by a cylinder it crosses, by the part's chance. Put in
	 * here rather than written into traced_light.comp so that with the switch off the shader is as it was, to the
	 * character, and is the one shipped. Each place it goes is found once or the text is not made.
	 */
	static String withSpinners(String text) {
		text = once(text, "", "} frame;\n",
			"\tuvec4 spinners;    // LMP20: xy the address of this frame's cylinders of the parts spinning fast, z how many (TracedSun.putSpinners)\n");
		text = once(text, "", "// What the stained glass a ray has passed through has made of its light, since this was last set to white.\n",
			VulkanShaderFiles.read("traced_light_spinners.glsl"));
		text = once(text, "float sunRay(vec3 place, vec3 towards, uint mask, inout bool viaGlass, out vec3 tint) {\n", "",
			"\t// (a part spinning fast in the way, by the chance that it covers it: LMP20)\n"
				+ "\tif (spinnerStops(place, towards, 1024.0, dot(towards, vec3(17.0, 31.0, 47.0)))) {\n\t\ttint = vec3(1.0);\n\t\treturn 0.0;\n\t}\n");
		text = once(text, "", "\tif (!stopped) {\n\t\tpixelReached[i >> 5] |= 1u << uint(i & 31);\n",
			"\t// (a part spinning fast in the way, by the chance that it covers it, within the lamp's kept sphere as beyond it: LMP20)\n"
				+ "\tif (!stopped && reach > 0.01 && spinnerStops(from, along, reach, float(i) * 3.7 + turn))\n\t\tstopped = true;\n");
		return text;
	}

	/**
	 * The text with {@code added} put between {@code before} and {@code after}, which stand together once in it, or
	 * IllegalStateException: the shader has changed, and withSpinners must learn where it goes now.
	 */
	private static String once(String text, String before, String after, String added) {
		String place = before + after;
		int at = text.indexOf(place);
		if (at < 0 || text.indexOf(place, at + 1) >= 0)
			throw new IllegalStateException("the ray shader's place for the parts spinning fast is not there once: " + place.strip());
		return text.substring(0, at + before.length()) + added + text.substring(at + before.length());
	}

	/**
	 * The ray shader's text for opacity micromaps (OpacityMicromaps; review LMP7 and RT-A6), with which the card settles a
	 * quad with holes where it is certainly solid or certainly clear, without asking the shader. Every query's answer
	 * stays the shader's but one rule's: a lamp's ray passes quads with holes within its own block (holesCountFrom), which
	 * a micromap's solid would no longer let it. So a query with that stretch in it (blocked, where holesCountFrom is past
	 * where the query begins) is made with every face non-opaque, which turns a micromap's solid into a question again,
	 * and a solid face that is not a quad with holes is then counted wherever it is met, as it was when the card counted
	 * it unasked; a micromap's clear is passed by every ray, as the shader passes a hole. Put in here rather than written
	 * into traced_light.comp so that without micromaps the shader is as it was, to the character, and is the one shipped
	 * (with them it is compiled in the dev run). Each place it goes is found once or the text is not made.
	 */
	static String withMicromaps(String text) {
		if (RayScene.DBG.contains("ext"))
			text = replacedOnce(text, "#extension GL_EXT_ray_query : require\n", "#extension GL_EXT_ray_query : require\n#extension GL_EXT_opacity_micromap : require\n");
		text = replacedOnce(text, "bool blocked(vec3 from, vec3 towards, float reach, bool culling, bool sun, uint mask) {\n",
			"// Whether the candidate a query is asking about is a quad with holes or of stained glass (as blockedThrownDown tells it):\n"
				+ "// with opacity micromaps, the faces a lamp's ray passes within its own block (TracedSun.withMicromaps).\n"
				+ "bool holedCandidate(rayQueryEXT query) {\n"
				+ (RayScene.DBG.contains("candtrue") ? "return true;\n" : RayScene.DBG.contains("candfalse") ? "return false;\n" : "")
				+ "\tuvec4 entry = section[uint(frame.bases.x + rayQueryGetIntersectionInstanceCustomIndexEXT(query, false)) * 2u];\n"
				+ "\tuint kind = entry.w >> (2u * uint(rayQueryGetIntersectionGeometryIndexEXT(query, false))) & 3u;\n"
				+ "\treturn (entry.w & SHAPE) == 0u && (kind == KIND_HOLED || kind == KIND_TINTS);\n"
				+ "}\n\n"
				+ "bool blocked(vec3 from, vec3 towards, float reach, bool culling, bool sun, uint mask) {\n");
		text = replacedOnce(text,
			"\trayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | (culling ? gl_RayFlagsCullBackFacingTrianglesEXT : 0u), mask, from, queryFrom,\n",
			"\t// (with opacity micromaps, a query in which quads with holes are passed for a stretch asks of every face, so that a\n"
				+ "\t// micromap's solid there is a question: TracedSun.withMicromaps)\n"
				+ (RayScene.DBG.contains("noculling") ? "\trayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT\n" : "\trayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | (culling ? gl_RayFlagsCullBackFacingTrianglesEXT : 0u)\n")
				+ (RayScene.DBG.contains("ext") ? "\t\t| (holesCountFrom < -1.0 ? gl_RayFlagsForceOpacityMicromap2StateEXT : 0u)\n" : "")
				+ (RayScene.DBG.contains("noflag") ? "\t\t, mask, from, queryFrom,\n" :"\t\t| (holesCountFrom > queryFrom ? gl_RayFlagsNoOpaqueEXT : 0u), mask, from, queryFrom,\n"));
		if (RayScene.DBG.contains("nocond"))
			return withoutFirstHit(text);
		return withoutFirstHit(replacedOnce(text,
			"\t\t\tif (rayQueryGetIntersectionTEXT(query, false) >= holesCountFrom && solidThere(query, marks)",
			RayScene.DBG.contains("noread") ? "\t\t\tif ((marks = 0u, true)"
			: RayScene.DBG.contains("eps") ?"\t\t\tif ((rayQueryGetIntersectionTEXT(query, false) < holesCountFrom ? (marks = 0u, rayQueryGetIntersectionTEXT(query, false) > queryFrom + 0.05) : solidThere(query, marks))"
			: RayScene.DBG.contains("confirmall") ?"\t\t\tif ((rayQueryGetIntersectionTEXT(query, false) < holesCountFrom ? (marks = 0u, true) : solidThere(query, marks))"
			: "\t\t\tif ((rayQueryGetIntersectionTEXT(query, false) >= holesCountFrom || !holedCandidate(query)) && solidThere(query, marks)"));
	}

	/**
	 * While opacity micromaps are debugged ({@code -Daetheris.omm.debug=noterminate}): every query made without
	 * TerminateOnFirstHit, so that a query that confirms a candidate goes on to the nearest, to tell whether the fault
	 * is in stopping a query at a confirmed hit in a structure with micromaps. The answers (blocked or not) stay the same.
	 */
	private static String withoutFirstHit(String text) {
		if (!RayScene.DBG.contains("noterminate"))
			return text;
		return text.replace("gl_RayFlagsTerminateOnFirstHitEXT | ", "").replace("gl_RayFlagsTerminateOnFirstHitEXT\n", "0u\n");
	}

	/**
	 * The text with {@code place}, which stands once in it, made {@code with}; or IllegalStateException: the shader has
	 * changed, and withMicromaps must learn where its changes go now.
	 */
	private static String replacedOnce(String text, String place, String with) {
		int at = text.indexOf(place);
		if (at < 0 || text.indexOf(place, at + 1) >= 0)
			throw new IllegalStateException("the ray shader's place for opacity micromaps is not there once: " + place.strip());
		return text.substring(0, at) + with + text.substring(at + place.length());
	}

	/** The variants of the ray shader: with the walk (0) or without it (shaderSource). */
	public static final int VARIANT_NO_WALK = 1, VARIANTS = 2;

	/** The variant the frame's rays are sent by this frame: without the walk unless it is asked for. */
	static int variant() {
		return LampKeeping.walkOn() ? 0 : VARIANT_NO_WALK;
	}

	/**
	 * The pipeline for one part of the frame's rays in variant 0, with the walk compiled in: the late rays' (which ask
	 * nothing of the lamps kept, so that the walk in it is never run).
	 */
	private ComputePipeline pipeline(int part) {
		return pipeline(part, 0);
	}

	/** The pipeline for one part of the frame's rays and one variant, made when first wanted. */
	private ComputePipeline pipeline(int part, int variant) {
		if (pipelines[part][variant] == null) {
			// (built with the mod: ShippedSpirv; compiled here only for a dev variant, in a dev run)
			// (and with opacity micromaps in use, their text: withMicromaps)
			String source = shaderSource(part, variant);
			ByteBuffer spirv = ShippedSpirv.compute("traced light", scene.usesMicromaps() && !RayScene.DBG.contains("noshader") ? withMicromaps(source) : source);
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
		// (OpenGL takes the images back before they go, should the last frame's rays not have been taken back yet)
		awaitRays();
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
		// (the last frame's rays are taken back first, should they not have been: Vulkan signals the same semaphore again)
		awaitRays();
		if (closed || raysImage == null)
			return null;
		// (before anything of this frame's is recorded: the descriptor set is written)
		if (lightCount > 0 && lampsImage == null)
			makeLampsImage();
		frame++;
		int slot = frame % FRAMES;
		long t0 = System.nanoTime();
		// (the light the mirrored rays are lit by, kept for the late rays' mirrored rays: traceLate; and the camera, for the
		// lava they meet)
		lateLightKnown = mirrorLight != null && ((int) mirrorLight[10] & 1) != 0;
		lavaCameraX = cameraBlockX;
		lavaCameraY = cameraBlockY;
		lavaCameraZ = cameraBlockZ;
		lavaFractionX = cameraFractionX;
		lavaFractionY = cameraFractionY;
		lavaFractionZ = cameraFractionZ;
		if (lateLightKnown)
			System.arraycopy(mirrorLight, 0, lateLight, 0, lateLight.length);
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
			// what was let go three frames ago is in no frame the GPU still has (the scene's books, slabs and blocks)
			scene.frameBegins(frame);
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
			scene.compact(commandBuffer, stack, slot);
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 1);
			boolean fromArena = scene.build(commandBuffer, slot);
			// (with a structure still waiting, the next frame's top level may differ with nothing more given: sceneChanges)
			if (!scene.settled())
				sceneChanges++;
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 2);
			scene.buildShapes(commandBuffer, stack, slot);
			if (stamping)
				vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 3);
			WholeFrame.leave(WholeFrame.TRACER_BUILDING);

			WholeFrame.enter(WholeFrame.TRACER_PLACING);
			long t2 = System.nanoTime();
			// The top-level structure: the sections, far terrain's patches, the moving structures and the shapes, each with
			// its entry in the table beside it (RayScene.placeAll).
			int count = scene.placeAll(slot, cameraX, cameraY, cameraZ, cameraBlockX, cameraBlockY, cameraBlockZ, cameraFractionX, cameraFractionY, cameraFractionZ);
			int lit = Math.min(lightCount, MOST_LIGHTS);
			long lightsTo = lightsAt + (long) slot * (MOST_LIGHTS + 1) * 16;
			for (int i = 0; i < lit * 4; i++)
				MemoryUtil.memPutFloat(lightsTo + i * 4L, lightPlaces[i]);
			// the light grid's lists, copied to this frame's region when they have been made again since it was last given
			// them, and its corner every frame (review LMP4)
			boolean cellsOn = UNLISTED_IN_TURN && cellMasks != null;
			long cellsTo = cellsAt + (long) slot * CELLS_BYTES;
			if (cellsOn) {
				if (cellsCopied[slot] != cellsMade) {
					for (int i = 0; i < LIGHT_CELLS; i++)
						MemoryUtil.memPutLong(cellsTo + 16 + i * 8L, cellMasks[i]);
					cellsCopied[slot] = cellsMade;
				}
				MemoryUtil.memPutFloat(cellsTo, cellsCornerX);
				MemoryUtil.memPutFloat(cellsTo + 4, cellsCornerY);
				MemoryUtil.memPutFloat(cellsTo + 8, cellsCornerZ);
			}
			keeping.tellCells(slot, cellsOn ? cells.deviceAddress() + (long) slot * CELLS_BYTES : 0);
			boolean tracing = count > 0;
			// A frame that builds a section's structure reads the arena, which OpenGL writes: it waits for OpenGL as a frame
			// that traces does, so that it finds there what OpenGL wrote, and OpenGL waits for it before writing there
			// again. (One that builds a section has that section to place, so traces too; this says it outright.)
			boolean handOver = tracing || fromArena;
			WholeFrame.leave(WholeFrame.TRACER_PLACING);
			WholeFrame.enter(WholeFrame.TRACER_RECORDING);
			long t3 = System.nanoTime();
			if (tracing) {
				scene.buildWorld(commandBuffer, stack, slot);
				if (stamping)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 4);
				ByteBuffer push = stack.malloc(PUSH_BYTES);
				push.putFloat(0, towardsLightX).putFloat(4, towardsLightY).putFloat(8, towardsLightZ).putFloat(12, frame & 255);
				push.putInt(16, slot * MOST_INSTANCES).putInt(20, slot * (MOST_LIGHTS + 1)).putInt(24, lit)
					.putInt(28, (mirrorLight != null ? (int) mirrorLight[10] : 0) | (bentLight ? MODE_BENT : 0) | SUN_MODES);
				for (int i = 0; i < 9; i++)
					push.putFloat(32 + (i / 3) * 16 + (i % 3) * 4, mirrorLight != null ? mirrorLight[i] : 0);
				push.putFloat(44, mirrorLight != null ? mirrorLight[9] : 0);
				// (the two spare numbers: how many lamps' and bounced rays are sent, setRayShares)
				push.putFloat(60, lampTurn).putFloat(76, bounceShare);
				putLava(push);
				putSpinners(push, slot);
				// (in two parts, inSeveralParts: the mirrored and bounced rays first, where there are any to send, and the rest
				// once they have read the starts the rest write their answers over; or all in one, as before)
				boolean several = inSeveralParts();
				int variant = variant();
				ComputePipeline frameRays = pipeline(several ? PART_FIRST : PART_WHOLE, variant);
				// The lamps' rays kept (LampKeeping; docs/phases/15-the-lamps-rays.md): the sections' bits made again, the
				// shapes' grid, the lamps' pictures to make; all of it before the frame's rays that read it, and timed as the
				// first of the frame's rays' three parts ("frame rays: lamp pictures"), so that it is counted with them.
				List<LampKeeping.ShapeSet> shapeSets = scene.shapeSets();
				if (keeping.record(commandBuffer, stack, new LampKeeping.Frame(slot, frame, LampKeeping.on(), cameraBlockX, cameraBlockY, cameraBlockZ, cameraX, cameraY,
					cameraZ, lightPlaces, lit), set, scene.sections(), scene.moving(), shapeSets, frameRays, push))
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
						VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
				// (the frame's rays timed in three: the lamps' pictures, then the mirrored and bounced rays, then the rest)
				if (stamping)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 5);
				if (several && mirrorLight != null && ((int) mirrorLight[10] & 3) != 0) {
					ComputePipeline second = pipeline(PART_SECOND, variant);
					vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, second.handle());
					vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, second.layout(), 0, stack.longs(set.handle()), null);
					vkCmdPushConstants(commandBuffer, second.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
					vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, null);
				}
				// (with the rays in one dispatch, or no mirrored or bounced rays, this stretch is nothing and the next has them all)
				if (stamping)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 6);
				vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, frameRays.handle());
				vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, frameRays.layout(), 0, stack.longs(set.handle()), null);
				vkCmdPushConstants(commandBuffer, frameRays.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
				// (what the rays counted of each lamp's reach, for the CPU: LampKeeping)
				keeping.afterRays(commandBuffer, stack, slot);
				if (stamping)
					vkCmdWriteTimestamp(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, stampPool.handle(), stampAt + 7);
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
				// (a frame with nothing to trace has its last five readings together: no top level, no rays, no maps)
				for (int at = tracing ? 8 : 4; at < RAY_STAMPS; at++)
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
			spent[0] += t1 - t0;
			spent[1] += t2 - t1;
			spent[2] += t3 - t2;
			spent[3] += t4 - t3;
			spentFrames++;
			if (handOver) {
				// OpenGL is to wait for Vulkan before it reads the answers or writes the meshes again: at once, as before, or
				// when the renderer asks (awaitRays), once it has given OpenGL what does not read them (raysWaitLate)
				raysOwed = true;
				owedBuffers.clear();
				owedBuffers.addAll(handedBuffers());
				owedImages = handedImages;
				if (!raysWaitLate)
					awaitRays();
			}
			return tracing ? raysTexture : null;
		}
	}

	@Override
	public boolean answersLater() {
		return raysWaitLate;
	}

	/**
	 * OpenGL waits for the frame's rays, taking back the images and buffers it handed over with them, if it has not yet
	 * (trace). Left to the renderer (raysWaitLate), what OpenGL was given since the hand-over is sent to the GPU first, by
	 * a flush: the driver holds OpenGL's queue for a wait from the start of the batch of work the wait is in (open item
	 * RT26, diag.FrameLedger.attribute), so without it the work given between would wait for Vulkan as well.
	 */
	@Override
	public void awaitRays() {
		if (!raysOwed)
			return;
		raysOwed = false;
		long started = System.nanoTime();
		if (raysWaitLate)
			Gl46Sharing.flushQueued();
		WholeFrame.enter(WholeFrame.HAND_RAYS_BACK);
		glToOpenGl.waitFor(owedBuffers, owedImages);
		WholeFrame.leave(WholeFrame.HAND_RAYS_BACK);
		spent[4] += System.nanoTime() - started;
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
		handed.addAll(scene.arenaBuffers());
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
		// (the frame's rays are taken back first, should they not have been: Vulkan signals the same semaphore again)
		awaitRays();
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
			// With the smooth see-through surfaces' mirrored rays (setLateMirrors), lit as the frame's mirrored rays are: in
			// one dispatch by the pipeline that has the frame's rays whole, where they are sent in one; else in two, the sun's
			// rays from the pixels with no mirrored ray as before and those with one by that pipeline (MODE_LATE_SPLIT).
			boolean mirrors = lateMirrors && lateLightKnown, several = inSeveralParts();
			int lateMode = MODE_LATE | (bentLight ? MODE_BENT : 0) | SUN_MODES;
			push.putInt(16, slot * MOST_INSTANCES).putInt(28, lateMode | (mirrors ? (several ? MODE_LATE_SPLIT : MODE_LATE_MIRRORS) : 0));
			putLava(push);
			putSpinners(push, slot);
			if (mirrors) {
				for (int i = 0; i < 9; i++)
					push.putFloat(32 + (i / 3) * 16 + (i % 3) * 4, lateLight[i]);
				push.putFloat(44, lateLight[9]);
			}
			// (sent by the pipeline that sends the frame's sun and lamps' rays, which has the late rays in it)
			ComputePipeline lateRays = pipeline(inSeveralParts() ? PART_FIRST : PART_WHOLE);
			vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, lateRays.handle());
			vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, lateRays.layout(), 0, stack.longs(set.handle()), null);
			vkCmdPushConstants(commandBuffer, lateRays.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
			dispatchLate(commandBuffer);
			if (mirrors && several) {
				// (the other pixels: those whose starts carry a mirrored ray. The two write pixels apart, and wait for nothing.)
				ComputePipeline lateMirrored = pipeline(PART_WHOLE);
				push.putInt(28, lateMode | MODE_LATE_MIRRORS | MODE_LATE_SPLIT);
				vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, lateMirrored.handle());
				vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, lateMirrored.layout(), 0, stack.longs(set.handle()), null);
				vkCmdPushConstants(commandBuffer, lateMirrored.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				dispatchLate(commandBuffer);
			}
			if (lateGroupsMemory != null) {
				// (the count is put back to nothing for the next frame once it has been read)
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, null);
				vkCmdFillBuffer(commandBuffer, lateGroupsMemory.handle(), 0, LATE_GROUPS_BYTES, 0);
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
	 * One dispatch of the late rays, by the pipeline bound: as many groups as OpenGL said, the whole image once it stored a
	 * start, none in a frame with nothing to send a late ray from (no water or glass in sight, nothing drawn over the
	 * terrain), which then costs no pass over the image; over the whole image where there is no count to read.
	 */
	private void dispatchLate(VkCommandBuffer commandBuffer) {
		if (lateGroupsMemory != null)
			vkCmdDispatchIndirect(commandBuffer, lateGroupsMemory.handle(), 0);
		else
			vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
	}

	@Override
	public void setLateMirrors(boolean on) {
		lateMirrors = on;
	}

	@Override
	public String stats() {
		double frames = Math.max(spentFrames, 1) * 1.0e6;
		String said = scene.heldStats() + String.format(Locale.ROOT,
			"; CPU ms a frame: %.3f waiting for an earlier frame, "
				+ "%.3f building, %.3f placing structures, %.3f recording and submitting, %.3f handing back to OpenGL; late rays in %d of %d frames, "
				+ "%.3f ms a frame they were sent (recording, submitting and both hand-overs)",
			spent[0] / frames, spent[1] / frames, spent[2] / frames, spent[3] / frames, spent[4] / frames, lateFrames, spentFrames,
			spentLate / (Math.max(lateFrames, 1) * 1.0e6));
		said += scene.farStats();
		said += scene.refitStats();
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
		// (OpenGL takes back what it handed over with the last frame's rays, should it not have yet)
		awaitRays();
		closed = true;
		// OpenGL may still be copying the terrain's meshes out of the shared buffers (the renderer moves them back into the
		// device's own before closing this): it finishes first, and then so does Vulkan.
		Gl46Sharing.finish();
		vkQueueWaitIdle(vulkan.queue());
		releaseImages();
		scene.close();
		if (stampPool != null)
			stampPool.close();
		// (OpenGL lets go of its share of the maps' memory first)
		mapsBuffer.close();
		mapsMemory.close();
		if (lateGroups != null) {
			lateGroups.close();
			lateGroupsMemory.close();
		}
		// (the pipeline and its layouts are the device's, and go with it)
		set.close();
		sampler.close();
		destroyAtlas();
		noMirrorView.close();
		noMirror.close();
		noLampsView.close();
		noLamps.close();
		for (Fence fence : fences)
			fence.close();
		for (Fence fence : lateFences)
			fence.close();
		glToVulkan.close();
		glToOpenGl.close();
		toVulkan.close();
		toOpenGl.close();
		for (Buffer made : buffers)
			made.close();
		buffers.clear();
		// anything not closed above is let go of by the device too, and named in the log as forgotten
		vulkan.close();
	}

	/**
	 * A buffer with memory of its own, closed when this is. One the CPU writes is mapped for its life and counted as
	 * staging; one in the card's own memory is counted as mesh (vertices, structures and the scratch to build them).
	 */
	private Buffer buffer(String label, long bytes, int usage, boolean hostVisible) {
		Buffer made = vulkan.createBuffer(new BufferDesc(label, bytes, hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY,
			hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage);
		buffers.add(made);
		return made;
	}

	/**
	 * A buffer the CPU writes and the ray shader reads often, never read back: in the card's own memory where the CPU can
	 * write that (VulkanDevice.createNearBuffer; review LMP13). The hostVisible argument is there to fit BufferMaker.
	 */
	private Buffer nearBuffer(String label, long bytes, int usage, boolean hostVisible) {
		Buffer made = vulkan.createNearBuffer(new BufferDesc(label, bytes, BufferUsage.CPU_WRITE_PERSISTENT, MemoryCategory.STAGING), usage);
		buffers.add(made);
		return made;
	}

	/** A block of the structures' slab that holds nothing any more, given back (Slab.trim). */
	private void giveBack(Buffer block) {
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
	private static final String SHADER =VulkanShaderFiles.read("traced_light.comp").replace("%LAMP_RAYS%\n", LampKeeping.RAY_SOURCE)
		.replace("%LAVA%\n", VulkanShaderFiles.readShared("lib/lava.glsl"));
}
