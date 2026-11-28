package com.comedymonkey.worldrender.shader;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one of the engine's shader files into the single source text the driver compiles: {@code #include}s are pasted
 * in, the caller's {@code #define}s are added, and {@code #line} markers keep the driver's error messages pointing at
 * the original file and line (docs/architecture/03-shader-architecture.md, section 3).
 * <p>
 * It does not understand GLSL beyond those directives. A file is included once however many times it is named.
 */
public final class GlslPreprocessor {
	private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s+\"([^\"]+)\"\\s*$");
	private static final Pattern VERSION = Pattern.compile("^\\s*#\\s*version\\b.*$");

	/** Where shader files come from, by path under the shader folder (such as {@code lib/frame.glsl}). */
	@FunctionalInterface
	public interface SourceLoader {
		Optional<String> load(String path);
	}

	/**
	 * The text to compile.
	 *
	 * @param source the complete source
	 * @param files  the files it was made from; a {@code #line} marker's second number is an index into this list
	 * @param hash   identifies the source text exactly, for caching compiled programs
	 */
	public record Result(String source, List<String> files, String hash) {}

	/** A shader file was missing, included itself, or had a directive in the wrong place. */
	public static final class PreprocessException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		PreprocessException(String message) {
			super(message);
		}
	}

	private final SourceLoader loader;
	private final List<String> files = new ArrayList<>();
	private final Deque<String> stack = new ArrayDeque<>();
	private final StringBuilder out = new StringBuilder();

	private GlslPreprocessor(SourceLoader loader) {
		this.loader = loader;
	}

	/**
	 * @param rootPath the shader file to start from; its first line must be its {@code #version}
	 * @param defines  names and values added as {@code #define}s after the version line (an empty value defines the
	 *                 name alone)
	 */
	public static Result process(String rootPath, SourceLoader loader, Map<String, String> defines) {
		GlslPreprocessor p = new GlslPreprocessor(loader);
		p.root(rootPath, defines);
		String source = p.out.toString();
		return new Result(source, List.copyOf(p.files), sha256(source));
	}

	private void root(String path, Map<String, String> defines) {
		String[] lines = load(path, null);
		if (lines.length == 0 || !VERSION.matcher(lines[0]).matches())
			throw new PreprocessException(path + ": the first line must be #version");
		files.add(path);
		stack.push(path);
		out.append(lines[0].strip()).append('\n');
		// sorted, so the same defines always give the same text and the same hash
		for (Map.Entry<String, String> define : new TreeMap<>(defines).entrySet()) {
			out.append("#define ").append(define.getKey());
			if (!define.getValue().isEmpty())
				out.append(' ').append(define.getValue());
			out.append('\n');
		}
		out.append("#line 2 0\n");
		body(path, 0, lines, 1);
		stack.pop();
	}

	private void body(String path, int fileIndex, String[] lines, int from) {
		for (int i = from; i < lines.length; i++) {
			String line = lines[i];
			Matcher include = INCLUDE.matcher(line);
			if (include.matches()) {
				include(include.group(1), path, i + 1);
				// the line after the include, back in this file
				out.append("#line ").append(i + 2).append(' ').append(fileIndex).append('\n');
			} else if (VERSION.matcher(line).matches()) {
				throw new PreprocessException(path + ":" + (i + 1) + ": #version belongs only on the first line of the shader, not in an included file");
			} else {
				out.append(line).append('\n');
			}
		}
	}

	private void include(String path, String from, int line) {
		if (stack.contains(path)) {
			List<String> chain = new ArrayList<>(stack);
			java.util.Collections.reverse(chain);
			throw new PreprocessException(from + ":" + line + ": " + path + " includes itself (" + String.join(" > ", chain) + " > " + path + ")");
		}
		if (files.contains(path))
			return;
		String[] lines = load(path, from + ":" + line);
		int index = files.size();
		files.add(path);
		stack.push(path);
		out.append("#line 1 ").append(index).append('\n');
		body(path, index, lines, 0);
		stack.pop();
	}

	private String[] load(String path, String includedFrom) {
		String text = loader.load(path).orElseThrow(() -> new PreprocessException(
			includedFrom == null ? "shader file not found: " + path : includedFrom + ": included file not found: " + path));
		return text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
	}

	private static String sha256(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
