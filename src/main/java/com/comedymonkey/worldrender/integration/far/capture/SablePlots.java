package com.comedymonkey.worldrender.integration.far.capture;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import org.slf4j.LoggerFactory;

import net.minecraft.world.level.Level;

/**
 * Tells Sable's plot chunks from the world's own.
 * <p>
 * Sable (the physics under Create Aeronautics) keeps each moving structure's blocks in real chunks at coordinates far
 * out from the world's origin, its "plot grid", and draws them somewhere else entirely. Chunk load events fire for
 * those chunks like any other. Captured as terrain they would be junk at twenty million blocks out, so capture and
 * generation skip them.
 * <p>
 * Sable is not something this mod is built against, so it is reached by name, once: the static
 * {@code SubLevelContainer.getContainer(Level)} and the container's {@code inBounds(int chunkX, int chunkZ)}
 * (dev.ryanhcode.sable.api.sublevel.SubLevelContainer, read in Sable 2.0.6). Without Sable, or if those are not
 * there, nothing is a plot chunk.
 */
public final class SablePlots {
	private static final MethodHandle CONTAINER, IN_BOUNDS;

	static {
		MethodHandle container = null, inBounds = null;
		try {
			Class<?> type = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			container = lookup.findStatic(type, "getContainer", MethodType.methodType(type, Level.class))
				.asType(MethodType.methodType(Object.class, Level.class));
			inBounds = lookup.findVirtual(type, "inBounds", MethodType.methodType(boolean.class, int.class, int.class))
				.asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class));
		} catch (ClassNotFoundException e) {
			// no Sable
		} catch (ReflectiveOperationException | LinkageError e) {
			LoggerFactory.getLogger("WorldRender").warn("Sable is installed but its plot grid could not be found; its chunks will be captured as far terrain", e);
			container = null;
			inBounds = null;
		}
		CONTAINER = container;
		IN_BOUNDS = inBounds;
	}

	private SablePlots() {}

	/** Whether Sable is here and its plot grid can be asked. */
	public static boolean present() {
		return IN_BOUNDS != null;
	}

	/** Whether this chunk of this world is one of Sable's plot chunks, not terrain. */
	public static boolean isPlot(Level level, int chunkX, int chunkZ) {
		if (IN_BOUNDS == null)
			return false;
		try {
			Object container = (Object) CONTAINER.invokeExact(level);
			return container != null && (boolean) IN_BOUNDS.invokeExact(container, chunkX, chunkZ);
		} catch (Throwable e) {
			return false;
		}
	}
}
