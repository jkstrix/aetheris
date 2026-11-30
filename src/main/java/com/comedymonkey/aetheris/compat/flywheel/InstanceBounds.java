package com.comedymonkey.aetheris.compat.flywheel;

import java.util.IdentityHashMap;
import java.util.Map;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.terrain.PartCulling;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.layout.MatrixElementType;
import dev.engine_room.flywheel.api.layout.ScalarElementType;
import dev.engine_room.flywheel.api.layout.VectorElementType;

/**
 * The sphere that holds an instance, read from the bytes Flywheel sends it to the GPU as (its type's writer, into memory
 * of the backend's own) by what its type's vertex shader does with them: terrain.PartCulling's arithmetic for each kind
 * of instance there is in Flywheel 1.0.6 and Create 6.0.10, in the way each type's cull shader works the sphere out for
 * Flywheel's own culling (flywheel:instance/cull/*.glsl, create:instance/cull/*.glsl).
 * <p>
 * A type is known by its cull shader and its vertex shader together, and its layout must have the elements read here at
 * the kinds read here: names of Flywheel's and Create's own resources, read once for each type. A type that is not known,
 * or whose layout is not what is expected (another mod's, or a later version's), has no reader, and its instances are
 * drawn and written down as before, every one (GbufferDrawManager leaves its instancers out of the lists). Create's types
 * are known by their resources only: no class of Create's is named, so nothing here needs Create installed.
 * <p>
 * Render thread only (the cache of readers is not shared).
 */
final class InstanceBounds {
	/** Reads one instance's sphere: from its bytes at {@code at}, with the model's sphere, into {@code out} at {@code to}. */
	interface Reader {
		void read(long at, float modelX, float modelY, float modelZ, float modelRadius, float[] out, int to);
	}

	/** Whether one instance, from its bytes at {@code at}, moves by itself: its vertex shader turns or scrolls it with time. */
	interface Motion {
		boolean moving(long at);
	}

	private static final Reader NONE = (at, x, y, z, r, out, to) -> PartCulling.unbounded(out, to);
	private static final Motion STILL = at -> false;
	private static final Map<InstanceType<?>, Reader> READERS = new IdentityHashMap<>();
	private static final Map<InstanceType<?>, Motion> MOTIONS = new IdentityHashMap<>();

	private InstanceBounds() {}

	/** The reader for a type's instances, or null when its instances cannot be bounded and are to be drawn whole. */
	static Reader of(InstanceType<?> type) {
		Reader reader = READERS.computeIfAbsent(type, InstanceBounds::make);
		return reader == NONE ? null : reader;
	}

	/**
	 * How to tell whether a type's instance moves by itself, or null for a type none of whose instances does (its vertex
	 * shader takes nothing from the time). Of the types InstanceBounds knows, Create's rotating instances turn by
	 * flw_renderSeconds times their speed (create:instance/rotating.vert), and its scrolling and scrolling-transformed ones
	 * move their texture by flw_renderTicks times their speed (scrolling.vert, scrolling_transformed.vert), which changes the
	 * colour written down for the tracer though not the place; each moves while its speed is not zero. Flywheel's own types,
	 * Create's fluid and the shadows take nothing from the time.
	 */
	static Motion motionOf(InstanceType<?> type) {
		Motion motion = MOTIONS.computeIfAbsent(type, InstanceBounds::makeMotion);
		return motion == STILL ? null : motion;
	}

	private static Motion makeMotion(InstanceType<?> type) {
		try {
			String vertex = String.valueOf(type.vertexShader());
			Layout layout = type.layout();
			switch (vertex) {
				case "create:instance/rotating.vert": {
					int speed = scalar(layout, "speed");
					// (a layout not as expected: taken as always moving, so it is written down every frame as before)
					return speed < 0 ? at -> true : at -> MemoryUtil.memGetFloat(at + speed) != 0;
				}
				case "create:instance/scrolling.vert", "create:instance/scrolling_transformed.vert": {
					int speed = vector(layout, "speed", 2);
					return speed < 0 ? at -> true : at -> MemoryUtil.memGetFloat(at + speed) != 0 || MemoryUtil.memGetFloat(at + speed + 4) != 0;
				}
				default:
					return STILL;
			}
		} catch (RuntimeException | LinkageError e) {
			return at -> true;
		}
	}

	private static Reader make(InstanceType<?> type) {
		try {
			String cull = String.valueOf(type.cullShader()), vertex = String.valueOf(type.vertexShader());
			Layout layout = type.layout();
			switch (cull) {
				case "create:instance/cull/rotating.glsl", "create:instance/cull/scrolling.glsl": {
					// turned about the block's middle and placed at pos (create:instance/rotating.vert, scrolling.vert)
					if (!vertex.equals("create:instance/rotating.vert") && !vertex.equals("create:instance/scrolling.vert"))
						return NONE;
					int pos = vector(layout, "pos", 3);
					if (pos < 0)
						return NONE;
					return (at, x, y, z, r, out, to) -> PartCulling.aboutBlockMiddle(x, y, z, r, MemoryUtil.memGetFloat(at + pos),
						MemoryUtil.memGetFloat(at + pos + 4), MemoryUtil.memGetFloat(at + pos + 8), out, to);
				}
				case "flywheel:instance/cull/transformed.glsl", "flywheel:instance/cull/posed.glsl", "create:instance/cull/scrolling_transformed.glsl": {
					// pose times the vertex (flywheel:instance/transformed.vert, posed.vert; create:instance/scrolling_transformed.vert)
					if (!vertex.equals("flywheel:instance/transformed.vert") && !vertex.equals("flywheel:instance/posed.vert")
						&& !vertex.equals("create:instance/scrolling_transformed.vert"))
						return NONE;
					int pose = matrix(layout, "pose");
					if (pose < 0)
						return NONE;
					return (at, x, y, z, r, out, to) -> PartCulling.placedBy(matrixAt(at + pose), x, y, z, r, out, to);
				}
				case "create:instance/cull/fluid.glsl": {
					// the height times progress, then pose times the vertex (create:instance/fluid.vert)
					if (!vertex.equals("create:instance/fluid.vert"))
						return NONE;
					int pose = matrix(layout, "pose"), progress = scalar(layout, "progress");
					if (pose < 0 || progress < 0)
						return NONE;
					return (at, x, y, z, r, out, to) -> PartCulling.placedBySqueezed(matrixAt(at + pose), MemoryUtil.memGetFloat(at + progress), x, y, z, r, out, to);
				}
				case "flywheel:instance/cull/oriented.glsl": {
					// turned about pivot by rotation, then placed at position (flywheel:instance/oriented.vert)
					if (!vertex.equals("flywheel:instance/oriented.vert"))
						return NONE;
					int position = vector(layout, "position", 3), pivot = vector(layout, "pivot", 3), rotation = vector(layout, "rotation", 4);
					if (position < 0 || pivot < 0 || rotation < 0)
						return NONE;
					return (at, x, y, z, r, out, to) -> PartCulling.oriented(MemoryUtil.memGetFloat(at + position), MemoryUtil.memGetFloat(at + position + 4),
						MemoryUtil.memGetFloat(at + position + 8), MemoryUtil.memGetFloat(at + pivot), MemoryUtil.memGetFloat(at + pivot + 4),
						MemoryUtil.memGetFloat(at + pivot + 8), MemoryUtil.memGetFloat(at + rotation), MemoryUtil.memGetFloat(at + rotation + 4),
						MemoryUtil.memGetFloat(at + rotation + 8), MemoryUtil.memGetFloat(at + rotation + 12), x, y, z, r, out, to);
				}
				case "flywheel:instance/cull/shadow.glsl": {
					// stretched across by size and placed at pos (flywheel:instance/shadow.vert)
					if (!vertex.equals("flywheel:instance/shadow.vert"))
						return NONE;
					int pos = vector(layout, "pos", 3), size = vector(layout, "size", 2);
					if (pos < 0 || size < 0)
						return NONE;
					return (at, x, y, z, r, out, to) -> PartCulling.stretchedFlat(MemoryUtil.memGetFloat(at + pos), MemoryUtil.memGetFloat(at + pos + 4),
						MemoryUtil.memGetFloat(at + pos + 8), MemoryUtil.memGetFloat(at + size), MemoryUtil.memGetFloat(at + size + 4), x, y, z, r, out, to);
				}
				default:
					return NONE;
			}
		} catch (RuntimeException | LinkageError e) {
			return NONE;
		}
	}

	/** (used again for every matrix read: render thread only) */
	private static final float[] MATRIX = new float[16];

	/** Sixteen floats, column by column, as ExtraMemoryOps.putMatrix4f writes them. */
	private static float[] matrixAt(long at) {
		for (int i = 0; i < 16; i++)
			MATRIX[i] = MemoryUtil.memGetFloat(at + i * 4L);
		return MATRIX;
	}

	/** The byte offset of a vector of {@code size} plain floats by that name, or -1. */
	private static int vector(Layout layout, String name, int size) {
		Layout.Element element = layout.asMap().get(name);
		return element != null && element.type() instanceof VectorElementType vector && vector.repr() == FloatRepr.FLOAT && vector.size() == size
			? element.byteOffset() : -1;
	}

	/** The byte offset of a plain float by that name, or -1. */
	private static int scalar(Layout layout, String name) {
		Layout.Element element = layout.asMap().get(name);
		return element != null && element.type() instanceof ScalarElementType scalar && scalar.repr() == FloatRepr.FLOAT ? element.byteOffset() : -1;
	}

	/** The byte offset of a four by four matrix of plain floats by that name, or -1. */
	private static int matrix(Layout layout, String name) {
		Layout.Element element = layout.asMap().get(name);
		return element != null && element.type() instanceof MatrixElementType matrix && matrix.repr() == FloatRepr.FLOAT && matrix.rows() == 4
			&& matrix.columns() == 4 ? element.byteOffset() : -1;
	}
}
