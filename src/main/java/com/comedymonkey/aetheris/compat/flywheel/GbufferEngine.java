package com.comedymonkey.aetheris.compat.flywheel;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.terrain.GbufferGuest;
import com.comedymonkey.aetheris.terrain.ShapeCapture;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.backend.engine.EngineImpl;
import dev.engine_room.flywheel.backend.engine.uniform.Uniforms;
import dev.engine_room.flywheel.backend.gl.GlStateTracker;
import dev.engine_room.flywheel.impl.task.FlwTaskExecutor;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.LevelAccessor;

/**
 * The engine's Flywheel engine: Flywheel's own (EngineImpl, which keeps the instancers, the embeddings of contraptions and
 * sub-levels, and the light), with its draws in two parts (GbufferDrawManager). Where the engine draws its solid terrain,
 * the solid draws go into the G-buffer ({@link #drawGbuffer}, through the engine's GbufferGuest), after Flywheel's work
 * for the frame has been finished and its uniforms written; where Flywheel draws (before the game's block entities), the
 * rest are drawn as Flywheel draws them ({@link #render}). A frame in which the G-buffer was not drawn into has everything
 * drawn the second way.
 * <p>
 * Anything that goes wrong is caught here, as Flywheel's own engine catches it: the engine's programs are given up on
 * until the next resource reload, and Flywheel chooses its backend again at the point where it would itself (its draw
 * before the block entities), never in the middle of the engine's terrain.
 */
final class GbufferEngine extends EngineImpl {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The engine made last and not yet deleted: Flywheel makes one for each world, and a new one when it chooses again. */
	private static GbufferEngine current;
	private final GbufferDrawManager manager;
	/** Whether this frame's solid draws are in the G-buffer, so that Flywheel's draw leaves them out. */
	private boolean drawnIntoGbuffer;
	/** Whether something went wrong in the G-buffer's draws, and Flywheel is to choose its backend again at its next draw. */
	private boolean fallbackDue;

	GbufferEngine(LevelAccessor level, GbufferDrawManager manager) {
		super(level, manager, 256);
		this.manager = manager;
		current = this;
	}

	static GbufferEngine current() {
		return current;
	}

	/**
	 * Draws this frame's solid draws into the G-buffer, writing down where their vertices end up when {@code capture} is
	 * given. Called by the engine where it draws its solid terrain, with the frame's context.
	 */
	void drawGbuffer(RenderContext context, GbufferGuest.Frame frame, ShapeCapture capture) {
		// (with no programs this frame, nothing is drawn here and Flywheel's draw takes everything, as without the G-buffer)
		if (fallbackDue || !GbufferPrograms.available())
			return;
		boolean any;
		try {
			// Flywheel's work for the frame (its visuals' and instancers' updates, begun at the start of the game's drawing
			// of the world) is finished first, as Flywheel finishes it before it draws. (It is work on the CPU alone, run on
			// Flywheel's workers and on this thread: it needs none of the graphics state the drawing below sets up.)
			FlwTaskExecutor.get().syncPoint();
			any = manager.mayDrawIntoGbuffer();
		} catch (RuntimeException | LinkageError e) {
			failedInGbuffer(e);
			return;
		}
		if (!any) {
			// Nothing of Flywheel's can go into the G-buffer this frame (nothing of it at all, or only what is drawn as
			// Flywheel draws it): the engine's framebuffer and the graphics state are not touched. The frame's preparing is
			// done at Flywheel's own draw instead, with this context, and only what is not solid is drawn there, exactly as
			// when the preparing is done here; the tracer is told it has no parts, once.
			preparedLater = context;
			drawnIntoGbuffer = false;
			if (capture != null) {
				Vec3i origin = renderOrigin();
				capture.beginFrame(origin.getX(), origin.getY(), origin.getZ());
				capture.endFrame();
			}
			return;
		}
		List<TextureBinding> maps = List.of(new TextureBinding(GbufferPrograms.NORMAL_UNIT, frame.normalAtlas(), frame.atlasSampler()),
			new TextureBinding(GbufferPrograms.SPECULAR_UNIT, frame.specularAtlas(), frame.atlasSampler()));
		List<BufferBinding> storage = capture == null ? List.of() : capture.buffer();
		TerrainRenderer.View view = frame.view();
		frame.device().drawForeign(frame.gbuffer(), maps, storage, () -> {
			GlStateTracker.State state = GlStateTracker.getRestoreState();
			try {
				Uniforms.update(context);
				environmentStorage().flush();
				manager.prepare(lightStorage());
				drawnIntoGbuffer = true;
				// (written down even when the preparing has left nothing to draw: the tracer is then told it has no parts)
				Vec3i origin = renderOrigin();
				if (capture != null)
					capture.beginFrame(origin.getX(), origin.getY(), origin.getZ());
				if (manager.anyForGbuffer())
					manager.drawGbuffer(view.lightX(), view.lightY(), view.lightZ(), frame.engineLit(), capture != null && capture.limit() > 0 ? capture : null);
				if (capture != null)
					capture.endFrame();
			} catch (RuntimeException | LinkageError e) {
				failedInGbuffer(e);
			} finally {
				state.restore();
			}
		});
	}

	/** The context of a frame whose preparing was left to Flywheel's own draw, there being nothing for the G-buffer; or null. */
	private RenderContext preparedLater;

	private void failedInGbuffer(Throwable e) {
		LOGGER.error("Aetheris's Flywheel backend failed while drawing into the G-buffer; Flywheel draws with its own backend from its next draw", e);
		drawnIntoGbuffer = false;
		preparedLater = null;
		fallbackDue = true;
		GbufferPrograms.broken();
	}

	/** What there is to draw, in words, for the report. */
	String describe() {
		return manager.describe();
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
