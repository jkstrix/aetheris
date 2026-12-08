package com.comedymonkey.aetheris.compat.flywheel;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.backend.Samplers;
import dev.engine_room.flywheel.backend.compile.ContextShader;
import dev.engine_room.flywheel.backend.compile.FlwPrograms;
import dev.engine_room.flywheel.backend.compile.Pipeline;
import dev.engine_room.flywheel.backend.compile.PipelineCompiler;
import dev.engine_room.flywheel.backend.compile.component.BufferTextureInstanceComponent;
import dev.engine_room.flywheel.backend.gl.GlCompat;
import dev.engine_room.flywheel.backend.gl.shader.GlProgram;
import dev.engine_room.flywheel.backend.glsl.GlslVersion;
import dev.engine_room.flywheel.backend.glsl.ShaderSources;
import dev.engine_room.flywheel.backend.glsl.SourceComponent;
import dev.engine_room.flywheel.lib.util.ResourceUtil;
import net.minecraft.resources.ResourceLocation;

/**
 * The programs the engine's Flywheel backend draws into the G-buffer with: Flywheel's own instancing pipeline, every
 * instance type's and material's GLSL as Flywheel compiles it for its built-in backend (Create's rotation maths among
 * them, unchanged), with the engine's own two main files in place of Flywheel's (assets/aetheris/flywheel/gbuffer.vert,
 * or gbuffer_sable.vert where Sable's shader files replace Flywheel's; and gbuffer.frag): the vertex one also writes down
 * where each vertex ends up, for the ray tracer; the fragment one writes the G-buffer's layers in place of a lit colour.
 * <p>
 * Flywheel builds a pipeline only through a method of its own package (PipelineCompiler.create), which is reached here by
 * reflection: Flywheel's jar is an automatic module, whose packages are open. Should that ever not hold, or the method
 * change, there are no programs, the engine's backend says it is not supported, and Flywheel draws with its own. The
 * programs are made again after every resource reload, when Flywheel has made its own again (its sources are new then).
 * Written against Flywheel 1.0.6. Render thread only.
 */
final class GbufferPrograms {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The texture units the engine's material maps are bound to while drawing: above every unit Flywheel and the game use. */
	static final int NORMAL_UNIT = 14, SPECULAR_UNIT = 15;
	/** The storage buffer binding the vertex shader writes the vertices' places to. */
	static final int CAPTURE_BINDING = 7;
	private static final ResourceLocation COMPONENTS_HEADER = ResourceUtil.rl("internal/components_header.frag");
	static final Pipeline PIPELINE = pipeline("aetheris_gbuffer", "gbuffer.vert");
	/**
	 * The same where Sable's light-storage replacement is installed: its vertex main also sets, for an embedding, the
	 * lighting scene Sable's shader files look its light up in (assets/aetheris/flywheel/gbuffer_sable.vert). Without it an
	 * embedding's light is looked up at the render origin and its sky light is multiplied by nothing, and a contraption is
	 * drawn dark (the owner, 2026-12-08).
	 */
	static final Pipeline SABLE_PIPELINE = pipeline("aetheris_gbuffer_sable", "gbuffer_sable.vert");
	/**
	 * The uniforms Sable's instancing main (flywheel:internal/instancing/main.vert, Sable 2.0.6) sets an embedding's
	 * lighting scene from: where the main file Flywheel would use declares them all, Sable's files are in use.
	 */
	static final List<String> SABLE_UNIFORMS = List.of("_flw_lightingSceneUniform", "_flw_lightingSkyLightScaleUniform", "_flw_lightingSceneMatrixUniform");
	private static final ResourceLocation INSTANCING_MAIN = ResourceUtil.rl("internal/instancing/main.vert");

	private static Pipeline pipeline(String marker, String vertexMain) {
		return Pipeline.builder()
			.compilerMarker(marker)
			.vertexMain(ResourceLocation.fromNamespaceAndPath("aetheris", vertexMain))
			.fragmentMain(ResourceLocation.fromNamespaceAndPath("aetheris", "gbuffer.frag"))
			.assembler(BufferTextureInstanceComponent::new)
			.onLink(program -> {
				program.setSamplerBinding("_flw_instances", Samplers.INSTANCE_BUFFER);
				program.setSamplerBinding("_flw_lightLut", Samplers.LIGHT_LUT);
				program.setSamplerBinding("_flw_lightSections", Samplers.LIGHT_SECTIONS);
				program.setSamplerBinding("_aetheris_normalAtlas", NORMAL_UNIT);
				program.setSamplerBinding("_aetheris_specularAtlas", SPECULAR_UNIT);
			})
			.build();
	}

	/** Whether an instancing main file sets Sable's lighting scene (every one of {@link #SABLE_UNIFORMS} is in it). */
	static boolean setsSablesScene(String instancingMain) {
		return SABLE_UNIFORMS.stream().allMatch(instancingMain::contains);
	}

	private static PipelineCompiler compiler;
	/** The sources the compiler was made from: Flywheel makes new ones at each resource reload. */
	private static ShaderSources madeFrom;
	private static boolean failed;

	private GbufferPrograms() {}

	/** Whether there are programs to draw with (making them if Flywheel's sources are newer than those they were made from). */
	static boolean available() {
		return compiler() != null;
	}

	/** The program for an instance type, context and material, compiled the first time it is asked for; null if there are none. */
	static GlProgram get(InstanceType<?> type, ContextShader context, Material material) {
		PipelineCompiler made = compiler();
		return made == null ? null : made.get(type, context, material, PipelineCompiler.OitMode.OFF);
	}

	/** The programs failed to compile or link: they are not tried again until the next resource reload. */
	static void broken() {
		failed = true;
	}

	private static PipelineCompiler compiler() {
		ShaderSources sources = FlwPrograms.SOURCES;
		if (sources == null)
			return null;
		if (sources != madeFrom) {
			madeFrom = sources;
			failed = false;
			// (the old one's programs went with Flywheel's reload: PipelineCompiler.deleteAll deletes every compiler made)
			compiler = null;
			// the vertex shader writes to a storage buffer, which needs GLSL 4.30
			if (GlCompat.MAX_GLSL_VERSION.compareTo(GlslVersion.V430) < 0) {
				LOGGER.info("Aetheris's Flywheel backend needs GLSL 4.30, and this context has {}; Flywheel draws with its own", GlCompat.MAX_GLSL_VERSION);
				failed = true;
				return null;
			}
			try {
				Method create = PipelineCompiler.class.getDeclaredMethod("create", ShaderSources.class, Pipeline.class, List.class, List.class, Collection.class);
				create.setAccessible(true);
				List<SourceComponent> fragmentComponents = List.of(sources.get(COMPONENTS_HEADER));
				// (the instancing main file Flywheel's own backend would use, Sable's in place of Flywheel's when it is installed)
				boolean sable = setsSablesScene(sources.get(INSTANCING_MAIN).source());
				LOGGER.info("Aetheris's Flywheel backend makes its programs for {}", sable ? "Sable's light storage" : "Flywheel's own light storage");
				compiler = (PipelineCompiler) create.invoke(null, sources, sable ? SABLE_PIPELINE : PIPELINE, List.<SourceComponent>of(), fragmentComponents, List.<String>of());
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				LOGGER.warn("Aetheris's Flywheel backend could not make its programs through Flywheel's pipeline ({}); Flywheel draws with its own", e.toString());
				failed = true;
			}
		}
		return failed ? null : compiler;
	}
}
