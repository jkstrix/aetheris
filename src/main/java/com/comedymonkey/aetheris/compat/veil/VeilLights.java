package com.comedymonkey.aetheris.compat.veil;

import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.joml.Quaternionf;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.terrain.AddedLights;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import foundry.veil.api.client.color.Color;
import foundry.veil.api.client.registry.LightTypeRegistry;
import foundry.veil.api.client.render.VeilLevelPerspectiveRenderer;
import foundry.veil.api.client.render.VeilRenderSystem;
import foundry.veil.api.client.render.VeilRenderer;
import foundry.veil.api.client.render.dynamicbuffer.DynamicBufferType;
import foundry.veil.api.client.render.light.data.AreaLightData;
import foundry.veil.api.client.render.light.data.PointLightData;
import foundry.veil.api.client.render.light.renderer.LightRenderHandle;
import foundry.veil.api.client.render.light.renderer.LightRenderer;
import net.minecraft.resources.ResourceLocation;

/**
 * Veil's lights in the engine's lighting. Other mods light things through Veil (Flight Goggles Compat's Electric Lights
 * are Veil point lights, one a lit lamp, that flicker and warm up with the lamp); Veil draws them over the finished
 * picture, on what it finds in buffers of its own that only the game's and other mods' shaders write, so on the
 * engine's terrain it draws nothing. This gives the engine Veil's point and area lights every frame, as lights from
 * outside that the game's light levels know nothing of (terrain.AddedLights), so that the engine's lighting lights
 * terrain, entities and everything else it lights with them: their colour, brightness and reach, an area light's way and
 * spread as far as the engine's lights can say it, and their flicker and warm-up, since they are read every frame.
 * <p>
 * Read only, apart from one thing. Nothing here adds, changes or frees a Veil light, and every value is Veil's as it
 * stands. What it does change: for the stretch of each frame in which Veil draws its lights over the world, a light the
 * engine has lit is taken out of Veil's list of lights to draw (mixin.VeilLightRendererMixin), so that it is not added a
 * second time. Veil's other lights, its first-person pass after the hand, and views other mods draw through Veil are
 * left alone; a light the engine did not take (too far, crowded out) is drawn by Veil as before; and while the engine
 * does not relight what the game and other mods draw (its setting off, or the relight not made this frame), Veil draws
 * every light, since Veil is then the only one lighting those pixels. While the engine lights any of Veil's lights, Veil's
 * colour and direction buffers are held on under the engine's name, as Flight Goggles Compat holds them, so that Veil
 * having nothing left to draw does not make it switch them off and rebuild its shaders and the world's meshes.
 * <p>
 * Not bridged: Veil's directional lights, which light everything from one direction and are not a light with a place;
 * the engine has its own sun. Veil goes on drawing them.
 * <p>
 * LOADING. This class names Veil's classes, so it is loaded only when Veil is installed: nothing that is always loaded
 * names it except behind a test that the mod "veil" is loaded (integration.AetherisClient), and its methods take and give
 * only the engine's own types and Object.
 * <p>
 * Written against Veil 4.3.2 for NeoForge 1.21.1, the copy inside Sable 2.0.6. Should the Veil installed be one whose
 * classes or methods differ, the first failure is reported once and Veil's lights are left to Veil for the session.
 */
public final class VeilLights {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The name the engine holds Veil's buffers on under (VeilRenderer.enableBuffers keeps one layer for each name). */
	private static final ResourceLocation HOLD = ResourceLocation.fromNamespaceAndPath("aetheris", "veil_lights");

	/** The lights read this frame, AddedLights.NUMBERS numbers each, and the Veil light each came from. */
	private static double[] scratch = new double[32 * AddedLights.NUMBERS];
	private static Object[] scratchFrom = new Object[32];
	/**
	 * What was last given, to which renderer, and the Veil light each came from: an unchanged list is not given again
	 * (giving it makes the renderer choose its lights again), and it is the list the renderer's choice refers to.
	 */
	private static double[] given = new double[0];
	private static Object[] givenFrom = new Object[0];
	private static TerrainRenderer givenTo;
	/** Set when Veil turned out not to be the Veil this was written for: its lights are then left to it for the session. */
	private static boolean failed;
	/**
	 * Whether the mixin that takes the engine's lights out of Veil's list has ever run. Until it has, nothing says Veil
	 * can be kept from drawing them, and the lights are marked as also drawn by Veil (AddedLights' shared mark): the
	 * engine then lights the terrain with them and leaves what the game and other mods draw to Veil.
	 */
	private static boolean listSeen;
	/** The Veil lights the engine has lit this frame, by identity; and whether Veil is to leave them out now. */
	private static final Set<Object> LIT = Collections.newSetFromMap(new IdentityHashMap<>());
	private static boolean leavingOut;
	private static boolean held;

	private VeilLights() {}

	/**
	 * Gives the renderer Veil's lights as they are now, or none. Called on the render thread once a frame, before the
	 * engine draws its terrain; Veil's lists are only ever changed on that thread, so they are read as they stand.
	 *
	 * @param wanted   whether Veil's lights are to be in the engine's lighting at all (the player's setting)
	 * @param strength how strong they are made, 1 for the standard
	 */
	public static void push(TerrainRenderer renderer, boolean wanted, double strength) {
		int count = 0;
		if (wanted && !failed) {
			try {
				count = read(strength);
			} catch (LinkageError | RuntimeException e) {
				fail(e);
				count = 0;
			}
		}
		give(renderer, count);
	}

	/**
	 * The engine has drawn its terrain for this frame, and relit what was drawn over it if it was going to: from now
	 * until {@link #close}, Veil leaves out the lights the engine lit. Called after the engine's blended pass, which comes
	 * after everything Veil's light pass lights and before Veil draws its lights at the end of the world's drawing.
	 */
	public static void terrainDrawn(TerrainRenderer renderer) {
		LIT.clear();
		// (Veil lights what the game and other mods draw; the engine lights them too only when it has relit those pixels)
		if (renderer == givenTo && renderer.foreignRelit())
			for (int i = 0; i < givenFrom.length; i++)
				if (renderer.addedLightInUse(i))
					LIT.add(givenFrom[i]);
		leavingOut = !LIT.isEmpty();
		hold(leavingOut);
	}

	/**
	 * A dev tool (the dev remote, "veillight"): one of the point lights of Veil, warm and ten blocks wide, left at this
	 * place for as long as the game runs, as another mod would make one. For trying what the engine and Veil each do
	 * with a light of Veil without a mod that makes them.
	 */
	/** A dev tool (the dev remote, "veilbuffers"): the framebuffers of Veil's light pass and the main target, as OpenGL has them. */
	public static String devBuffers() {
		VeilRenderer veil = VeilRenderSystem.renderer();
		if (veil == null)
			return "Veil has not started";
		foundry.veil.api.client.render.framebuffer.AdvancedFbo light = veil.getFramebufferManager().getFramebuffer(foundry.veil.api.client.render.framebuffer.VeilFramebuffers.LIGHT);
		int main = net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().frameBufferId;
		return "Veil's light " + (light == null ? "framebuffer is not made" : com.comedymonkey.aetheris.gfx.gl46.Gl46Trace.describeFramebuffer(light.getId())) + " | the main target's "
			+ com.comedymonkey.aetheris.gfx.gl46.Gl46Trace.describeFramebuffer(main);
	}

	/** @param stopped whether terrain stops its light (Veil's occlusion): the engine then sends rays for it */
	public static void devLight(double x, double y, double z, boolean stopped) {
		VeilRenderer veil = VeilRenderSystem.renderer();
		if (veil == null)
			throw new IllegalStateException("Veil has not started");
		veil.getLightRenderer().addLight(new PointLightData().setPosition(x, y, z).setRadius(10).setColor(1.0f, 0.75f, 0.45f).setBrightness(1.5f).setOcclusionEnabled(stopped));
	}

	/** Veil draws all its lights again (from before the hand is drawn until the engine next draws its terrain). */
	public static void close() {
		leavingOut = false;
	}

	/** The engine is not drawing: nothing is left out and Veil's buffers are let go. */
	public static void stop() {
		leavingOut = false;
		LIT.clear();
		hold(false);
	}

	/** From the mixin: Veil has made its list of lights to draw. */
	public static void listMade() {
		listSeen = true;
	}

	/**
	 * From the mixin: whether any light is to be left out of the list Veil has just made. Never while Veil draws a view
	 * of the world for another mod (VeilLevelPerspectiveRenderer): the engine's lighting is not in that picture.
	 */
	public static boolean lightingAny() {
		return leavingOut && !VeilLevelPerspectiveRenderer.isRenderingPerspective();
	}

	/** From the mixin: whether the engine has lit this Veil light (a LightData) this frame. */
	public static boolean litByEngine(Object light) {
		return LIT.contains(light);
	}

	/** Reads Veil's point and area lights into {@link #scratch}; returns how many. */
	private static int read(double strength) {
		// (null until Veil has started)
		VeilRenderer veil = VeilRenderSystem.renderer();
		if (veil == null)
			return 0;
		LightRenderer lights = veil.getLightRenderer();
		boolean shared = !listSeen;
		int count = 0;
		// every point light any mod has added, in view or not; an empty list when none ever was
		for (LightRenderHandle<PointLightData> handle : lights.getLights(LightTypeRegistry.POINT.get())) {
			// (a handle is no longer valid once Veil has freed its renderer for that kind of light)
			if (!handle.isValid())
				continue;
			PointLightData light = handle.getLightData();
			Color colour = light.getColor();
			float brightness = light.getBrightness();
			Vector3dc at = light.getPosition();
			room(count);
			// (one that has gone dark, a flicker's off frame, stays in the list at no strength: the engine's choice of lights
			// and their shadow pictures then do not change each time it flickers)
			if (AddedLights.point(scratch, count * AddedLights.NUMBERS, at.x(), at.y(), at.z(), light.getRadius(),
				VeilLightValues.light(colour.red(), brightness, strength), VeilLightValues.light(colour.green(), brightness, strength),
				VeilLightValues.light(colour.blue(), brightness, strength), light.isOcclusionEnabled(), shared))
				scratchFrom[count++] = light;
		}
		// Area lights: a rectangle that shines one way, fading with the angle from that way. The engine's lights are
		// points, so it is taken as a light at the rectangle's middle shining that way, with the same spread and reach;
		// what the rectangle's size adds (light from its edges as well as its middle) is not kept.
		for (LightRenderHandle<AreaLightData> handle : lights.getLights(LightTypeRegistry.AREA.get())) {
			if (!handle.isValid())
				continue;
			AreaLightData light = handle.getLightData();
			Color colour = light.getColor();
			float brightness = light.getBrightness();
			Vector3dc at = light.getPosition();
			Quaternionf turn = light.getOrientation();
			double[] way = VeilLightValues.areaWay(turn.x(), turn.y(), turn.z(), turn.w());
			room(count);
			if (AddedLights.spot(scratch, count * AddedLights.NUMBERS, at.x(), at.y(), at.z(), light.getDistance(),
				VeilLightValues.light(colour.red(), brightness, strength), VeilLightValues.light(colour.green(), brightness, strength),
				VeilLightValues.light(colour.blue(), brightness, strength), light.isOcclusionEnabled(), shared, way[0], way[1], way[2],
				VeilLightValues.areaSpread(light.getAngle())))
				scratchFrom[count++] = light;
		}
		return count;
	}

	private static void room(int count) {
		if ((count + 1) * AddedLights.NUMBERS > scratch.length) {
			scratch = Arrays.copyOf(scratch, scratch.length * 2);
			scratchFrom = Arrays.copyOf(scratchFrom, scratchFrom.length * 2);
		}
	}

	/**
	 * Hands the renderer the first {@code count} lights of {@link #scratch}, unless it has exactly those already, from the
	 * same Veil lights. The renderer keeps the array it is given, so it is always given one of its own.
	 */
	private static void give(TerrainRenderer renderer, int count) {
		int numbers = count * AddedLights.NUMBERS;
		if (renderer == givenTo && givenFrom.length == count && Arrays.equals(given, 0, numbers, scratch, 0, numbers) && sameLights(count))
			return;
		given = Arrays.copyOf(scratch, numbers);
		givenFrom = Arrays.copyOf(scratchFrom, count);
		givenTo = renderer;
		renderer.setAddedLights(given);
	}

	private static boolean sameLights(int count) {
		for (int i = 0; i < count; i++)
			if (givenFrom[i] != scratchFrom[i])
				return false;
		return true;
	}

	/**
	 * Holds Veil's colour and direction buffers on, or lets them go. Veil turns them on in a frame with a light of its
	 * own to draw and off in one with none, and each change rebuilds its shaders and has the world's meshes made again; with
	 * the engine's lights left out of its list, it would otherwise do that each time the engine took a light or let one go.
	 */
	private static void hold(boolean on) {
		if (on == held || failed)
			return;
		try {
			VeilRenderer veil = VeilRenderSystem.renderer();
			if (veil == null)
				return;
			held = on;
			if (on)
				veil.enableBuffers(HOLD, DynamicBufferType.ALBEDO, DynamicBufferType.NORMAL);
			else
				veil.disableBuffers(HOLD);
		} catch (LinkageError | RuntimeException e) {
			fail(e);
		}
	}

	/** A Veil with other classes or methods than the one this was written against: said once, and Veil is left alone. */
	private static void fail(Throwable e) {
		failed = true;
		leavingOut = false;
		LIT.clear();
		LOGGER.warn("Veil's lights could not be read ({}); Veil goes on drawing them, and the engine's terrain is not lit by them", e.toString());
	}
}
