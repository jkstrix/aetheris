package com.comedymonkey.aetheris.compat.flywheel;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.terrain.GbufferGuest;
import com.comedymonkey.aetheris.terrain.PartOcclusion;
import com.comedymonkey.aetheris.terrain.ShapeCapture;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.backend.engine.EngineImpl;
import dev.engine_room.flywheel.backend.engine.uniform.Uniforms;
import dev.engine_room.flywheel.backend.gl.GlStateTracker;
import dev.engine_room.flywheel.impl.task.FlwTaskExecutor;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.Vec3;

/**
 * The engine's Flywheel engine: Flywheel's own (EngineImpl, which keeps the instancers, the embeddings of contraptions and
 * sub-levels, and the light), with its draws in two parts (GbufferDrawManager). Where the engine draws its solid terrain,
 * the solid draws go into the G-buffer ({@link #drawGbuffer}, through the engine's GbufferGuest), after Flywheel's work
 * for the frame has been finished and its uniforms written, only those in view and, for the tracer, only those within
 * reach (docs/phases/15-flywheel-parts-out-of-sight.md); where Flywheel draws (before the game's block entities), the
 * rest are drawn as Flywheel draws them ({@link #render}). A frame in which the G-buffer was not drawn into has everything
 * drawn the second way.
 * <p>
 * Anything that goes wrong is caught here, as Flywheel's own engine catches it: the engine's programs are given up on
 * until the next resource reload, and Flywheel chooses its backend again at the point where it would itself (its draw
 * before the block entities), never in the middle of the engine's terrain.
 */
final class GbufferEngine extends EngineImpl {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** Where the vertex shader finds this frame's entries (assets/aetheris/flywheel/gbuffer_body.glsl). */
	static final int ENTRIES_BINDING = 6;
	/** The engine made last and not yet deleted: Flywheel makes one for each world, and a new one when it chooses again. */
	private static GbufferEngine current;
	private final GbufferDrawManager manager;
	/** Whether this frame's solid draws are in the G-buffer, so that Flywheel's draw leaves them out. */
	private boolean drawnIntoGbuffer;
	/** Whether something went wrong in the G-buffer's draws, and Flywheel is to choose its backend again at its next draw. */
	private boolean fallbackDue;
	/** The parts' depth test the last frame drawn into the G-buffer was given, for the report. */
	private PartOcclusion lastParts;
	/** How long the render thread waited for Flywheel's work for the frame at the G-buffer pass, smoothed, in nanoseconds. */
	private double waited;

	GbufferEngine(LevelAccessor level, GbufferDrawManager manager) {
		super(level, manager, 256);
		this.manager = manager;
		current = this;
	}

	static GbufferEngine current() {
		return current;
	}

	/**
	 * Whether anything of Flywheel's could go into the G-buffer this frame, asked before Flywheel's work for the frame is
	 * waited for (docs/phases/15-flywheel-parts-out-of-sight.md, E14). When it says no, the G-buffer pass does nothing at
	 * all: no waiting for Flywheel's workers, no graphics state saved or put back, nothing written down; Flywheel's own draw
	 * then does the frame as Flywheel's own engine does it (its preparing, and all its draws, solid ones among them), so a
	 * solid instancer that Flywheel's work makes in this very frame, when there was none before, is drawn that once as
	 * Flywheel draws it rather than missing; from the next frame it is in the G-buffer.
	 */
	boolean wantsGbuffer() {
		if (fallbackDue || !GbufferPrograms.available())
			return false;
		try {
			// (the draws as the last preparing left them, and the instancers queued to be set up, which Flywheel's workers
			// add to while they work: a queue made to be read from any thread)
			boolean may = manager.mayDrawIntoGbuffer();
			if (!may)
				// (nothing waited for this frame, which the report's smoothed figure takes in)
				waited -= waited * 0.05;
			return may;
		} catch (RuntimeException | LinkageError e) {
			failedInGbuffer(e);
			return false;
		}
	}

	/**
	 * Draws this frame's solid draws into the G-buffer, writing down where their vertices end up when {@code capture} is
	 * given. Called by the engine where it draws its solid terrain, with the frame's context, when {@link #wantsGbuffer}.
	 *
	 * @param reach how far from the camera instances are written down for the tracer
	 */
	void drawGbuffer(RenderContext context, GbufferGuest.Frame frame, ShapeCapture capture, float reach) {
		// (with no programs this frame, nothing is drawn here and Flywheel's draw takes everything, as without the G-buffer)
		if (fallbackDue || !GbufferPrograms.available())
			return;
		Matrix4f viewProjection;
		Vec3i origin;
		try {
			// Flywheel's work for the frame (its visuals' and instancers' updates, begun at the start of the game's drawing
			// of the world) is finished first, as Flywheel finishes it before it draws. (It is work on the CPU alone, run on
			// Flywheel's workers and on this thread: it needs none of the graphics state the drawing below sets up.)
			WholeFrame.enter(WholeFrame.FLYWHEEL_WAIT);
			long start = System.nanoTime();
			FlwTaskExecutor.get().syncPoint();
			waited += (System.nanoTime() - start - waited) * 0.05;
			WholeFrame.leave(WholeFrame.FLYWHEEL_WAIT);
			// Which instances are drawn and which written down: with the matrix Flywheel draws with (its uniforms'
			// flw_viewProjection: FrameUniforms.update), from places relative to its render origin, which the parts written
			// down are relative to as well.
			WholeFrame.enter(WholeFrame.FLYWHEEL_CHOOSING);
			origin = renderOrigin();
			Vec3 camera = context.camera().getPosition();
			float cameraX = (float) (camera.x - origin.getX()), cameraY = (float) (camera.y - origin.getY()), cameraZ = (float) (camera.z - origin.getZ());
			viewProjection = new Matrix4f(context.viewProjection()).translate(-cameraX, -cameraY, -cameraZ);
			manager.cull(viewProjection, cameraX, cameraY, cameraZ, reach, capture, origin.getX(), origin.getY(), origin.getZ());
			WholeFrame.leave(WholeFrame.FLYWHEEL_CHOOSING);
		} catch (RuntimeException | LinkageError e) {
			WholeFrame.leave(WholeFrame.FLYWHEEL_CHOOSING);
			failedInGbuffer(e);
			return;
		}
		boolean recording = capture != null && manager.recording();
		if (manager.nothingListed()) {
			// Nothing in view and nothing to write down: nothing goes into the G-buffer this frame, and the engine's framebuffer
			// and the graphics state are not touched. The preparing is done at Flywheel's own draw instead, with this context,
			// and only what is not solid is drawn there, exactly as when the preparing is done here. The tracer keeps what it
			// has of the parts within the reach (a plan that is the last one again does nothing at all), and loses what has
			// gone out of it.
			preparedLater = context;
			drawnIntoGbuffer = false;
			if (recording) {
				WholeFrame.enter(WholeFrame.FLYWHEEL_CHOOSING);
				manager.planKept(capture, origin.getX(), origin.getY(), origin.getZ());
				WholeFrame.leave(WholeFrame.FLYWHEEL_CHOOSING);
			}
			return;
		}
		PartOcclusion parts = frame.parts();
		lastParts = parts;
		List<BufferBinding> storage = new ArrayList<>(2);
		if (recording)
			storage.addAll(capture.buffer());
		if (parts != null) {
			WholeFrame.enter(WholeFrame.FLYWHEEL_SEND);
			try {
				// this frame's entries to the GPU, and those in view tested against the terrain's depth pyramid
				parts.send(viewProjection, manager.lists());
			} catch (RuntimeException e) {
				// (without this frame's entries the listed draws cannot be drawn: Flywheel draws everything its own way)
				WholeFrame.leave(WholeFrame.FLYWHEEL_SEND);
				failedInGbuffer(e);
				return;
			}
			WholeFrame.leave(WholeFrame.FLYWHEEL_SEND);
			storage.addAll(parts.entries(ENTRIES_BINDING));
		}
		List<TextureBinding> maps = List.of(new TextureBinding(GbufferPrograms.NORMAL_UNIT, frame.normalAtlas(), frame.atlasSampler()),
			new TextureBinding(GbufferPrograms.SPECULAR_UNIT, frame.specularAtlas(), frame.atlasSampler()));
		TerrainRenderer.View view = frame.view();
		// (what is inside the parts below is told as its own; what is left of this is the state's saving, binding and putting back)
		WholeFrame.enter(WholeFrame.FLYWHEEL_FOREIGN);
		frame.device().drawForeign(frame.gbuffer(), maps, storage, () -> {
			GlStateTracker.State state = GlStateTracker.getRestoreState();
			try {
				WholeFrame.enter(WholeFrame.FLYWHEEL_PREPARE);
				Uniforms.update(context);
				environmentStorage().flush();
				manager.prepare(lightStorage());
				WholeFrame.leave(WholeFrame.FLYWHEEL_PREPARE);
				drawnIntoGbuffer = true;
				// (this frame's plan for the tracer: what is written down and what is kept; a plan that is the last one again
				// and writes nothing down does nothing)
				boolean writing = recording && capture.beginFrame(origin.getX(), origin.getY(), origin.getZ());
				WholeFrame.enter(WholeFrame.FLYWHEEL_DRAWS);
				if (manager.anyForGbuffer())
					manager.drawGbuffer(view.lightX(), view.lightY(), view.lightZ(), frame.engineLit(), writing ? capture : null);
				WholeFrame.leave(WholeFrame.FLYWHEEL_DRAWS);
				if (writing)
					capture.endFrame();
			} catch (RuntimeException | LinkageError e) {
				failedInGbuffer(e);
			} finally {
				state.restore();
			}
		});
		WholeFrame.leave(WholeFrame.FLYWHEEL_FOREIGN);
	}

	/** The context of a frame whose preparing was left to Flywheel's own draw, nothing being in view or reach; or null. */
	private RenderContext preparedLater;

	private void failedInGbuffer(Throwable e) {
		LOGGER.error("Aetheris's Flywheel backend failed while drawing into the G-buffer; Flywheel draws with its own backend from its next draw", e);
		drawnIntoGbuffer = false;
		preparedLater = null;
		fallbackDue = true;
		GbufferPrograms.broken();
	}

	/** What there is to draw and what was drawn, in words, for the report. */
	String describe() {
		StringBuilder line = new StringBuilder(manager.describe());
		PartOcclusion parts = lastParts;
		if (parts != null && parts.lastHidden() >= 0)
			line.append(String.format(java.util.Locale.ROOT, "; behind the terrain %,d of %,d in view (counted a frame or two late)", parts.lastHidden(), parts.lastTested()));
		line.append(String.format(java.util.Locale.ROOT, "; waited %.0f us for Flywheel's frame work", waited / 1000.0));
		return line.toString();
	}

	@Override
	public void render(RenderContext context) {
		if (fallbackDue) {
			fallbackDue = false;
			drawnIntoGbuffer = false;
			preparedLater = null;
			// (this engine is deleted with it: Flywheel makes another, of the backend it chooses now)
			drawManager().triggerFallback();
			return;
		}
		RenderContext prepareWith = preparedLater;
		preparedLater = null;
		if (!drawnIntoGbuffer && prepareWith == null) {
			// no G-buffer pass this frame: everything as Flywheel draws it (its uniforms, its embeddings, its light, its draws)
			super.render(context);
			return;
		}
		drawnIntoGbuffer = false;
		GlStateTracker.State state = GlStateTracker.getRestoreState();
		try {
			if (prepareWith != null) {
				// the G-buffer pass had nothing to draw and left this frame's preparing here: done as it would have done it
				Uniforms.update(prepareWith);
				environmentStorage().flush();
				manager.prepare(lightStorage());
			}
			manager.drawForward(false);
		} catch (RuntimeException e) {
			LOGGER.error("Aetheris's Flywheel backend failed while drawing; Flywheel chooses its backend again", e);
			GbufferPrograms.broken();
			state.restore();
			drawManager().triggerFallback();
			return;
		} catch (LinkageError e) {
			// (Flywheel calls this, outside any catch of the engine's: review INT-1)
			state.restore();
			AetherisBackend.linkFailed("drawing", e);
			return;
		}
		state.restore();
	}

	@Override
	public void delete() {
		super.delete();
		if (current == this)
			current = null;
	}
}
