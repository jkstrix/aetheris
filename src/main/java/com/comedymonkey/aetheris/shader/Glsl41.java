package com.comedymonkey.aetheris.shader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the GLSL 4.10 form of one of the engine's shaders, for a device on OpenGL 4.1 (a Mac's), from the text
 * {@link GlslPreprocessor} made of the 4.60 source (docs/research/2026-12-09-two-modes/02-opengl-4.1-census.md, 2.8).
 * <p>
 * What it does by rote, because 4.10 has no words for it and a device can do it another way or do without:
 * <ul>
 * <li>the version line becomes {@code #version 410 core}, with {@code #define GL41} after it, so a file can say what it
 * does differently there under {@code #ifdef GL41};</li>
 * <li>{@code binding = N} is taken out of the layout of every sampler and uniform block, and kept in a table by name:
 * the device gives each its unit or binding point after linking, as 4.20's qualifier would have;</li>
 * <li>{@code layout(early_fragment_tests) in;} and the {@code layout(depth_greater)} and {@code depth_less}
 * redeclarations of {@code gl_FragDepth} are taken out: both only let the card reject pixels sooner, and the picture is
 * the same without them;</li>
 * <li>{@code dFdxFine} and {@code dFdyFine} become {@code dFdx} and {@code dFdy};</li>
 * <li>{@code gl_BaseInstance} and {@code gl_DrawID} become uniforms the device sets before each draw, since it draws
 * the commands of one call one at a time.</li>
 * </ul>
 * What it cannot do is refused with the line it was found on: a storage block, an image, a compute
 * shader. Each of those needs the shader itself to say what replaces it, under
 * {@code #ifdef GL41}.
 * <p>
 * Like the preprocessor it does not understand GLSL: it reads declarations a line at a time. A declaration inside an
 * {@code #if} that is not taken is still put in the table; the device finds no such uniform after linking and passes it
 * by.
 */
public final class Glsl41 {
	private static final Pattern VERSION = Pattern.compile("^\\s*#\\s*version\\b.*$");
	private static final Pattern DEFINE = Pattern.compile("^\\s*#\\s*define\\s+(\\w+)\\s+(\\S+)\\s*$");
	/** A uniform declared with a layout: its qualifiers, its type or block name, and what follows. */
	private static final Pattern LAID_OUT_UNIFORM = Pattern.compile("^(\\s*)layout\\s*\\(([^)]*)\\)\\s*uniform\\s+(\\w+)\\s*(.*)$");
	private static final Pattern BINDING = Pattern.compile("^binding\\s*=\\s*(\\w+)$");
	private static final Pattern EARLY_TESTS = Pattern.compile("^\\s*layout\\s*\\(\\s*early_fragment_tests\\s*\\)\\s*in\\s*;.*$");
	private static final Pattern DEPTH_HINT = Pattern.compile("^\\s*layout\\s*\\(\\s*depth_(greater|less|any|unchanged)\\s*\\)\\s*out\\s+float\\s+gl_FragDepth\\s*;.*$");
	/** A sampler's declaration: its type and its name. */
	private static final Pattern SAMPLER = Pattern.compile("\\buniform\\s+([iu]?sampler\\w+)\\s+(\\w+)\\s*;");
	private static final Pattern NAME = Pattern.compile("^(\\w+)");
	/** What 4.10 has no form of at all, each as the word found and what to say of it. */
	private static final Map<Pattern, String> REFUSED = refused();

	/**
	 * A shader's 4.10 form.
	 *
	 * @param source   the text to compile
	 * @param samplers each sampler's texture unit, by the sampler's name
	 * @param blocks   each uniform block's binding point, by the block's name
	 */
	public record Result(String source, Map<String, Integer> samplers, Map<String, Integer> blocks) {}

	/** The shader uses something OpenGL 4.1 has not got and this cannot replace by rote. */
	public static final class Unsupported extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Unsupported(String message) {
			super(message);
		}
	}

	/**
	 * The uniforms that stand for {@code gl_BaseInstance} and {@code gl_DrawID}, which 4.10 has not got: the base instance
	 * of the draw command being drawn, and its number among the commands of one call.
	 */
	public static final String BASE_INSTANCE = "aetheris_BaseInstance", DRAW_ID = "aetheris_DrawID";

	/** An #if as this reads it: about something else, or about GL41 with the lines now being read kept or dropped. */
	private static final int OTHER = 0, KEPT = 1, DROPPED = 2;

	private Glsl41() {}

	private static Map<Pattern, String> refused() {
		Map<Pattern, String> refused = new LinkedHashMap<>();
		refused.put(Pattern.compile("\\bbuffer\\s+\\w+\\s*(\\{|$)"), "a shader storage block");
		refused.put(Pattern.compile("\\buniform\\s+(?:\\w+\\s+)*[iu]?image\\w+\\b"), "an image");
		refused.put(Pattern.compile("\\blocal_size_x\\b"), "a compute shader");
		return refused;
	}

	/**
	 * @param source the whole text as the preprocessor made it: the version line first, includes pasted in
	 * @throws Unsupported naming each thing found that 4.10 has no form of, with its line
	 */
	public static Result convert(String source) {
		return convert(source, java.util.Set.of());
	}

	/** The samplers that hold the rays' answers: never read by a game that traces no rays, as none on OpenGL 4.1 does. */
	public static final java.util.Set<String> THE_RAYS_ANSWERS = java.util.Set.of("uTracedSun", "uTracedMirror", "uTracedSunSteady", "uTracedBounce",
		"uTracedLampsSteady", "uTracedTintSteady", "uTracedLamps", "uLateRays", "uSeeThrough");

	/**
	 * As {@link #convert(String)}, with these samplers left out: a Mac lets one stage read 16 textures, and the
	 * lighting passes declare more, some of them never read without rays. Each one's declaration is taken out and its
	 * name made another word for the first sampler of the same type that is kept, so every line that reads it still
	 * compiles (and would read that other texture, were it ever run: it is not, the shader's own numbers keep it from
	 * those lines). One with no kept sampler of its type to stand for it is kept as it is.
	 *
	 * @param leftOut the names of samplers nothing binds on this device
	 */
	public static Result convert(String source, java.util.Set<String> leftOut) {
		String[] lines = source.split("\n", -1);
		if (lines.length == 0 || !VERSION.matcher(lines[0]).matches())
			throw new Unsupported("the first line must be #version");
		Map<String, String> defines = new LinkedHashMap<>();
		for (String line : lines) {
			Matcher define = DEFINE.matcher(line);
			if (define.matches())
				defines.put(define.group(1), define.group(2));
		}
		// (the first kept sampler of each type, to stand for the ones of that type left out)
		Map<String, String> standIn = new LinkedHashMap<>();
		boolean inComment = false;
		int nested = 0;
		for (int i = 1; i < lines.length && !leftOut.isEmpty(); i++) {
			String text = withoutComments(lines[i], inComment).strip();
			Matcher declared = SAMPLER.matcher(text);
			inComment = endsInsideComment(lines[i], inComment);
			// (one declared inside an #if may not be there at all: only those outside every #if can stand for another)
			if (text.matches("#\\s*if.*"))
				nested++;
			else if (text.matches("#\\s*endif.*"))
				nested--;
			if (nested == 0 && declared.find() && !leftOut.contains(declared.group(2)))
				standIn.putIfAbsent(declared.group(1), declared.group(2));
		}
		Map<String, Integer> samplers = new LinkedHashMap<>(), blocks = new LinkedHashMap<>();
		List<String> problems = new ArrayList<>();
		StringBuilder out = new StringBuilder(source.length() + 32);
		out.append("#version 410 core\n#define GL41\n");
		// (told by the device before each draw: it draws a call's commands one at a time)
		if (source.contains("gl_BaseInstance"))
			out.append("uniform int ").append(BASE_INSTANCE).append(";\n");
		if (source.contains("gl_DrawID"))
			out.append("uniform int ").append(DRAW_ID).append(";\n");
		java.util.ArrayDeque<Integer> conditions = new java.util.ArrayDeque<>();
		boolean comment = false;
		for (int i = 1; i < lines.length; i++) {
			String line = lines[i];
			// (what is said of a thing in a comment is not a use of it)
			String code = withoutComments(line, comment);
			comment = endsInsideComment(line, comment);
			// (what a file says for 4.1 alone, or for every other version alone, under #ifdef GL41 and #ifndef GL41: the side
			// not for 4.1 is taken out here, lines kept empty, since it may hold the very things 4.10 has no form of)
			String directive = code.strip().replace('	', ' ');
			if (directive.startsWith("#")) {
				String[] words = directive.substring(1).strip().split(" +");
				boolean about41 = words.length > 1 && words[1].equals("GL41");
				if (words[0].startsWith("if")) {
					conditions.push(about41 && words[0].equals("ifdef") ? KEPT : about41 && words[0].equals("ifndef") ? DROPPED : OTHER);
					if (conditions.peek() != OTHER) {
						out.append('\n');
						continue;
					}
				} else if (words[0].equals("else") && !conditions.isEmpty() && conditions.peek() != OTHER) {
					conditions.push(conditions.pop() == KEPT ? DROPPED : KEPT);
					out.append('\n');
					continue;
				} else if (words[0].equals("endif") && !conditions.isEmpty() && conditions.pop() != OTHER) {
					out.append('\n');
					continue;
				}
			}
			if (conditions.contains(DROPPED)) {
				out.append('\n');
				continue;
			}
			for (Map.Entry<Pattern, String> each : REFUSED.entrySet())
				if (each.getKey().matcher(code).find())
					problems.add("line " + (i + 1) + ": " + each.getValue() + " (" + line.strip() + ")");
			if (EARLY_TESTS.matcher(code).matches() || DEPTH_HINT.matcher(code).matches()) {
				// (the line is kept, empty, so the numbers of the lines after it stay as they were)
				out.append('\n');
				continue;
			}
			Matcher sampler = SAMPLER.matcher(code);
			if (sampler.find() && leftOut.contains(sampler.group(2)) && standIn.containsKey(sampler.group(1))) {
				// (on the declaration's own line, so the numbers of the lines after it stay as they were)
				out.append("#define ").append(sampler.group(2)).append(' ').append(standIn.get(sampler.group(1))).append('\n');
				continue;
			}
			Matcher uniform = LAID_OUT_UNIFORM.matcher(line);
			if (uniform.matches())
				line = withoutBinding(uniform, defines, samplers, blocks, problems, i + 1);
			out.append(line.replace("dFdxFine", "dFdx").replace("dFdyFine", "dFdy").replace("gl_BaseInstance", BASE_INSTANCE).replace("gl_DrawID", DRAW_ID));
			if (i + 1 < lines.length)
				out.append('\n');
		}
		if (!problems.isEmpty())
			throw new Unsupported("OpenGL 4.1 has no form of:\n  " + String.join("\n  ", problems));
		return new Result(out.toString(), Map.copyOf(samplers), Map.copyOf(blocks));
	}

	/** The declaration with {@code binding = N} taken out of its layout, and N put in the table under its name. */
	private static String withoutBinding(Matcher uniform, Map<String, String> defines, Map<String, Integer> samplers, Map<String, Integer> blocks,
		List<String> problems, int lineNumber) {
		String indent = uniform.group(1), type = uniform.group(3), rest = uniform.group(4);
		List<String> kept = new ArrayList<>();
		Integer binding = null;
		for (String qualifier : uniform.group(2).split(",")) {
			Matcher found = BINDING.matcher(qualifier.strip());
			if (!found.matches()) {
				kept.add(qualifier.strip());
				continue;
			}
			String value = found.group(1);
			// (a binding may be a macro; a macro may be another)
			for (int depth = 0; depth < 8 && defines.containsKey(value); depth++)
				value = defines.get(value);
			try {
				binding = Integer.parseInt(value);
			} catch (NumberFormatException e) {
				// (a macro nothing defines: the declaration is inside an #ifdef of that macro which is not taken, or the
				// 4.60 text would not compile either. It is left as it is, where no compiler reads it)
				if (!defines.containsKey(found.group(1)))
					return uniform.group(0);
				problems.add("line " + lineNumber + ": the binding " + found.group(1) + " is not a number this can read");
				return uniform.group(0);
			}
		}
		if (binding != null) {
			if (type.matches("[iu]?sampler\\w+")) {
				Matcher name = NAME.matcher(rest);
				if (name.find())
					samplers.put(name.group(1), binding);
			} else if (rest.startsWith("{") || rest.isEmpty())
				blocks.put(type, binding);
		}
		String layout = kept.isEmpty() ? "" : "layout(" + String.join(", ", kept) + ") ";
		return indent + layout + "uniform " + type + (rest.isEmpty() ? "" : " " + rest);
	}

	private static String withoutComments(String line, boolean insideBlock) {
		StringBuilder code = new StringBuilder();
		boolean inside = insideBlock;
		for (int i = 0; i < line.length(); i++) {
			if (inside) {
				if (line.startsWith("*/", i)) {
					inside = false;
					i++;
				}
			} else if (line.startsWith("//", i))
				break;
			else if (line.startsWith("/*", i)) {
				inside = true;
				i++;
			} else
				code.append(line.charAt(i));
		}
		return code.toString();
	}

	private static boolean endsInsideComment(String line, boolean insideBlock) {
		boolean inside = insideBlock;
		for (int i = 0; i < line.length(); i++) {
			if (inside) {
				if (line.startsWith("*/", i)) {
					inside = false;
					i++;
				}
			} else if (line.startsWith("//", i))
				break;
			else if (line.startsWith("/*", i)) {
				inside = true;
				i++;
			}
		}
		return inside;
	}
}
