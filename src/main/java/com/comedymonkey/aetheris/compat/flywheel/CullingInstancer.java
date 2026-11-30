package com.comedymonkey.aetheris.compat.flywheel;

import java.nio.ByteBuffer;
import java.util.Set;

import org.joml.Vector4fc;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.terrain.PartCulling;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.backend.engine.AbstractInstancer;
import dev.engine_room.flywheel.backend.engine.InstancerKey;
import dev.engine_room.flywheel.backend.engine.embed.GlobalEnvironment;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedInstancer;

/**
 * Flywheel's instancer (InstancedInstancer, 1.0.6) that also keeps, for each of its instances, the sphere that holds it
 * (InstanceBounds; terrain.PartCulling), so that the engine's backend can draw only those in view and write down for the
 * tracer only those within reach.
 * <p>
 * The spheres are kept in step with what the GPU has: Flywheel writes an instance to its buffer only when it is marked
 * changed (or moved by the removal of another), and each such instance's sphere is worked out again from the very bytes
 * its type's writer makes of it, just before Flywheel writes it ({@link #updateBuffer}), and also when the backend lists
 * the instances, earlier in the frame, before Flywheel's preparing ({@link #refreshBounds}). The changed marks are cleared
 * only by Flywheel's writing, so an instance changed in between is worked out again then; and since only the few
 * instances marked changed are, doing it twice costs little. So a sphere is never older than what the GPU draws.
 * <p>
 * Only an instancer in Flywheel's world space (not a contraption's or a sub-level's embedding, whose matrix the GPU applies
 * after), of a type InstanceBounds knows, whose model's sphere makes sense and whose meshes' materials do not move
 * vertices in their own vertex shaders is listed at all ({@link #listed}); every other is drawn whole, as before.
 */
final class CullingInstancer<I extends Instance> extends InstancedInstancer<I> {
	/** Material vertex shaders that leave a vertex's place as the instance put it: Flywheel's own that change only texture places or nothing. */
	private static final Set<String> STILL_MATERIALS = Set.of("flywheel:material/default.vert", "flywheel:material/wireframe.vert", "flywheel:material/glint.vert");
	/** What each instance's bytes are written into to be read: as large as the largest layout yet (render thread only). */
	private static ByteBuffer scratch = ByteBuffer.allocateDirect(256);

	private final InstanceBounds.Reader reader;
	private final Model model;
	private final boolean listed, intoGbuffer;
	private final int bytes;
	private float[] spheres = new float[64];

	CullingInstancer(InstancerKey<I> key, AbstractInstancer.Recreate<I> recreate) {
		super(key, recreate);
		this.model = key.model();
		InstanceBounds.Reader found = InstanceBounds.of(key.type());
		boolean still = true, solid = false;
		// (Flywheel makes the instancer before it checks the model, and never sets up one whose mesh or material has a
		// part missing: such a one is simply not listed, and is never drawn either)
		for (Model.ConfiguredMesh mesh : model.meshes()) {
			if (mesh == null || mesh.material() == null || mesh.material().shaders() == null || mesh.material().transparency() == null
				|| mesh.material().writeMask() == null || mesh.material().depthTest() == null) {
				still = false;
				continue;
			}
			still &= STILL_MATERIALS.contains(String.valueOf(mesh.material().shaders().vertexSource()));
			solid |= GbufferDrawManager.intoGbuffer(mesh.material());
		}
		Vector4fc sphere = model.boundingSphere();
		boolean sphereSound = sphere != null && sphere.w() >= 0 && Float.isFinite(sphere.x()) && Float.isFinite(sphere.y()) && Float.isFinite(sphere.z())
			&& Float.isFinite(sphere.w());
		this.reader = found;
		this.listed = found != null && still && sphereSound && key.environment() == GlobalEnvironment.INSTANCE;
		this.intoGbuffer = solid;
		this.bytes = key.type().layout().byteSize();
	}

	/** Whether its instances are listed (culled), rather than drawn and written down whole. */
	boolean listed() {
		return listed;
	}

	/** Whether any of its meshes is drawn into the G-buffer. */
	boolean intoGbuffer() {
		return intoGbuffer;
	}

	/** Each instance's sphere, {@link PartCulling#SPHERE} floats each, the first {@link #instanceCount} of them up to date after {@link #refreshBounds}. */
	float[] spheres() {
		return spheres;
	}

	/** Works out again the sphere of every instance marked changed since Flywheel last wrote its buffer. */
	void refreshBounds() {
		if (!listed)
			return;
		int count = instances.size();
		if (spheres.length < count * PartCulling.SPHERE)
			spheres = java.util.Arrays.copyOf(spheres, Math.max(count * PartCulling.SPHERE, spheres.length * 2));
		if (scratch.capacity() < bytes)
			scratch = ByteBuffer.allocateDirect(Integer.highestOneBit(bytes) << 1);
		long at = MemoryUtil.memAddress(scratch);
		Vector4fc sphere = model.boundingSphere();
		float x = sphere.x(), y = sphere.y(), z = sphere.z(), r = sphere.w();
		for (int i = changed.nextSetBit(0); i >= 0 && i < count; i = changed.nextSetBit(i + 1)) {
			type.writer().write(at, instances.get(i));
			reader.read(at, x, y, z, r, spheres, i * PartCulling.SPHERE);
		}
	}

	@Override
	public void updateBuffer() {
		// (from the same instances Flywheel is about to write, whose marks its writing clears)
		refreshBounds();
		super.updateBuffer();
	}
}
