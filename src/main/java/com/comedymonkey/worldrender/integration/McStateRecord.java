package com.comedymonkey.worldrender.integration;

import java.lang.reflect.Field;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.worldrender.gfx.gl46.HostStateRecord;
import com.mojang.blaze3d.platform.GlStateManager;

/**
 * The game's record of the graphics state it has set (GlStateManager's private fields), read for the engine's device.
 * The game offers no way to read most of it, so it is reached by reflection, looked up once; where that is refused the
 * record simply cannot be read and the device goes on asking the driver.
 */
final class McStateRecord implements HostStateRecord {
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");

	private final Object blend, depth, cull, scissor, offset, colorMask;
	private final Object[] textures;
	private final Field activeTexture, enabled, blendMode, srcRgb, dstRgb, srcAlpha, dstAlpha, depthMode, depthMask, depthFunc, cullEnable, cullMode,
		scissorMode, offsetFill, red, green, blue, alpha, binding;

	private McStateRecord() throws ReflectiveOperationException {
		blend = of("BLEND").get(null);
		depth = of("DEPTH").get(null);
		cull = of("CULL").get(null);
		scissor = of("SCISSOR").get(null);
		offset = of("POLY_OFFSET").get(null);
		colorMask = of("COLOR_MASK").get(null);
		textures = (Object[]) of("TEXTURES").get(null);
		activeTexture = of("activeTexture");
		blendMode = in(blend, "mode");
		srcRgb = in(blend, "srcRgb");
		dstRgb = in(blend, "dstRgb");
		srcAlpha = in(blend, "srcAlpha");
		dstAlpha = in(blend, "dstAlpha");
		depthMode = in(depth, "mode");
		depthMask = in(depth, "mask");
		depthFunc = in(depth, "func");
		cullEnable = in(cull, "enable");
		cullMode = in(cull, "mode");
		scissorMode = in(scissor, "mode");
		offsetFill = in(offset, "fill");
		red = in(colorMask, "red");
		green = in(colorMask, "green");
		blue = in(colorMask, "blue");
		alpha = in(colorMask, "alpha");
		binding = in(textures[0], "binding");
		enabled = in(blendMode.get(blend), "enabled");
	}

	/** The record, or null when the game's fields cannot be reached. */
	static McStateRecord find() {
		try {
			return new McStateRecord();
		} catch (ReflectiveOperationException | RuntimeException e) {
			LOGGER.info("The game's record of graphics state cannot be read ({}); the driver is asked instead", e.toString());
			return null;
		}
	}

	private static Field of(String name) throws ReflectiveOperationException {
		Field field = GlStateManager.class.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static Field in(Object holder, String name) throws ReflectiveOperationException {
		Field field = holder.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private int on(Field mode, Object holder) throws IllegalAccessException {
		return enabled.getBoolean(mode.get(holder)) ? 1 : 0;
	}

	@Override
	public boolean read(int[] into) {
		try {
			into[BLEND] = on(blendMode, blend);
			into[BLEND_SOURCE_COLOR] = srcRgb.getInt(blend);
			into[BLEND_TARGET_COLOR] = dstRgb.getInt(blend);
			into[BLEND_SOURCE_ALPHA] = srcAlpha.getInt(blend);
			into[BLEND_TARGET_ALPHA] = dstAlpha.getInt(blend);
			into[DEPTH_TEST] = on(depthMode, depth);
			into[DEPTH_MASK] = depthMask.getBoolean(depth) ? 1 : 0;
			into[DEPTH_FUNC] = depthFunc.getInt(depth);
			into[CULL] = on(cullEnable, cull);
			into[CULL_MODE] = cullMode.getInt(cull);
			into[SCISSOR] = on(scissorMode, scissor);
			into[POLYGON_OFFSET] = on(offsetFill, offset);
			into[COLOR_MASK] = (red.getBoolean(colorMask) ? 1 : 0) | (green.getBoolean(colorMask) ? 2 : 0) | (blue.getBoolean(colorMask) ? 4 : 0)
				| (alpha.getBoolean(colorMask) ? 8 : 0);
			into[ACTIVE_UNIT] = activeTexture.getInt(null);
			for (int unit = 0; unit < TEXTURES; unit++)
				into[FIRST_TEXTURE + unit] = binding.getInt(textures[unit]);
			return true;
		} catch (IllegalAccessException | RuntimeException e) {
			return false;
		}
	}
}
