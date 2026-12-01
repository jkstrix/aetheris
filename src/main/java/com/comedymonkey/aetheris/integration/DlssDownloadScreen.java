package com.comedymonkey.aetheris.integration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.vk.DlssDownload;
import com.comedymonkey.aetheris.gfx.vk.DlssDownloads;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Asks the player before NVIDIA's libraries are downloaded, and shows the download (stage N1 of
 * docs/architecture/13-upscaling-and-frame-generation.md, and F1 for frame generation's file). One plain box in the
 * middle of the screen says what is to come (each file's name and size, and plainly that there are two when there are),
 * where it comes from (NVIDIA's own repository), and links to NVIDIA's licence, with Download and Cancel. Once the player
 * says yes the same box shows a bar filling as the files come down, with the megabytes done of the total, then a short
 * check of each file, then that the feature is ready or what went wrong, with Try again and Close.
 * <p>
 * The downloads run on a thread of their own ({@link DlssDownloads}); the box only reads how far they have got, every
 * frame. Cancel works at any point before the last file is in place. The texts are in the language file under
 * {@code aetheris.dlss.download}.
 * <p>
 * The settings screen's DLSS and Frame Generation switches call {@link #open}; nothing else opens it.
 */
public final class DlssDownloadScreen extends Screen {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final int BOX_WIDTH = 340, PAD = 12, BUTTON_HEIGHT = 20, BAR_HEIGHT = 10;
	private static final int BOX_FILL = 0xF0101418, BOX_EDGE = 0xFF5A6470, TEXT = 0xFFFFFFFF, MUTED = 0xFFB8C0C8;
	private static final int BAR_EMPTY = 0xFF2A3038, BAR_FULL = 0xFF76B900, FAILED = 0xFFFF8080;

	private final Screen parent;
	private final DlssFiles files;
	/** What is to be downloaded, in order: one file or two. */
	private final List<DlssFiles.Nvidia> missing;
	/** The feature they are for, as the player knows it: "DLSS", "DLSS Frame Generation". */
	private final String feature;
	private final Consumer<Boolean> whenDone;
	/** The files that are there already but are not the right ones: the box says that downloading replaces them. */
	private final List<DlssFiles.Nvidia> replacing;
	private DlssDownloads download;
	/** The files the download running now fetches, in order: those still missing when it was begun. */
	private List<DlssFiles.Nvidia> coming = List.of();
	/** The stage the buttons were last laid out for. */
	private DlssDownload.Stage shown;
	private boolean finished;
	/** Set while the licence's link is being confirmed: the box is put back afterwards, so leaving it then is not closing it. */
	private boolean linking;
	private int boxTop, boxHeight;

	private DlssDownloadScreen(Screen parent, DlssFiles files, List<DlssFiles.Nvidia> missing, List<DlssFiles.Nvidia> replacing, String feature,
		Consumer<Boolean> whenDone) {
		super(Component.translatable(missing.size() == 1 ? "aetheris.dlss.download.title" : "aetheris.dlss.download.title.two", feature));
		this.parent = parent;
		this.files = files;
		this.missing = List.copyOf(missing);
		this.replacing = List.copyOf(replacing);
		this.feature = feature;
		this.whenDone = whenDone;
	}

	/** For DLSS: makes sure NVIDIA's DLSS library is in the game's folder, as {@link #open(Screen, Path, List, String, Consumer)}. */
	public static void open(Screen parent, Path gameDirectory, Consumer<Boolean> whenDone) {
		open(parent, gameDirectory, List.of(DlssFiles.Nvidia.SUPER_RESOLUTION), "DLSS", whenDone);
	}

	/**
	 * Makes sure NVIDIA's libraries named are in the game's folder, asking the player first. When the right files are
	 * there already nothing is shown and {@code whenDone} is told yes at once; otherwise the box is opened over
	 * {@code parent} for the ones missing or wrong, and when the player closes it {@code parent} is shown again and
	 * {@code whenDone} is told whether every file is now there and checked. Call on the render thread.
	 *
	 * @param feature  what the files are for, as a player knows it
	 * @param whenDone told true when every file is ready, false when the player cancelled or a download failed
	 */
	public static void open(Screen parent, Path gameDirectory, List<DlssFiles.Nvidia> needed, String feature, Consumer<Boolean> whenDone) {
		DlssFiles files = new DlssFiles(gameDirectory);
		List<DlssFiles.Nvidia> missing = new ArrayList<>(), replacing = new ArrayList<>();
		for (DlssFiles.Nvidia library : needed) {
			// (a file checked before and not changed since is not read again: this runs at every click of the switch)
			DlssFiles.NvidiaState state = files.knownState(library);
			if (state == DlssFiles.NvidiaState.READY)
				continue;
			missing.add(library);
			if (state == DlssFiles.NvidiaState.WRONG)
				replacing.add(library);
		}
		if (missing.isEmpty()) {
			whenDone.accept(true);
			return;
		}
		Minecraft.getInstance().setScreen(new DlssDownloadScreen(parent, files, missing, replacing, feature, whenDone));
	}

	private DlssDownload.Stage stage() {
		return download == null ? DlssDownload.Stage.WAITING : download.progress().stage();
	}

	private boolean two() {
		return missing.size() > 1;
	}

	/** Whether the download running now fetches two files (the box says which of them is coming). */
	private boolean twoComing() {
		return coming.size() > 1;
	}

	@Override
	protected void init() {
		shown = stage();
		List<Component> lines = lines();
		int textHeight = 0;
		for (Component line : lines)
			textHeight += font.split(line, BOX_WIDTH - 2 * PAD).size() * font.lineHeight + 4;
		boolean bar = shown == DlssDownload.Stage.DOWNLOADING || shown == DlssDownload.Stage.CHECKING;
		boxHeight = PAD + font.lineHeight + 8 + textHeight + (bar ? BAR_HEIGHT + 8 + font.lineHeight + 4 : 0) + 6 + BUTTON_HEIGHT + PAD;
		boolean licence = shown == DlssDownload.Stage.WAITING;
		if (licence)
			boxHeight += BUTTON_HEIGHT + 6;
		boxTop = Math.max(4, (height - boxHeight) / 2);
		int left = (width - BOX_WIDTH) / 2, bottom = boxTop + boxHeight - PAD - BUTTON_HEIGHT, half = (BOX_WIDTH - 2 * PAD - 8) / 2;

		switch (shown) {
			case WAITING -> {
				addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.licence.link"),
					button -> {
						linking = true;
						ConfirmLinkScreen.confirmLinkNow(this, DlssFiles.NVIDIA_LICENCE_URL);
					}).bounds(left + PAD, bottom - BUTTON_HEIGHT - 6, BOX_WIDTH - 2 * PAD, BUTTON_HEIGHT).build());
				addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.accept"), button -> start())
					.bounds(left + PAD, bottom, half, BUTTON_HEIGHT).build());
				addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.cancel"), button -> close())
					.bounds(left + PAD + half + 8, bottom, half, BUTTON_HEIGHT).build());
			}
			case DOWNLOADING, CHECKING -> addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.cancel"), button -> download.cancel())
				.bounds(left + PAD + half / 2 + 4, bottom, half, BUTTON_HEIGHT).build());
			case DONE -> addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.close"), button -> close())
				.bounds(left + PAD + half / 2 + 4, bottom, half, BUTTON_HEIGHT).build());
			case FAILED, CANCELLED -> {
				addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.retry"), button -> start())
					.bounds(left + PAD, bottom, half, BUTTON_HEIGHT).build());
				addRenderableWidget(Button.builder(Component.translatable("aetheris.dlss.download.close"), button -> close())
					.bounds(left + PAD + half + 8, bottom, half, BUTTON_HEIGHT).build());
			}
		}
	}

	/** What the box says at this stage, a paragraph each. */
	private List<Component> lines() {
		return switch (shown) {
			case WAITING -> {
				List<Component> said = new ArrayList<>();
				if (two()) {
					DlssFiles.Nvidia first = missing.get(0), second = missing.get(1);
					long all = first.bytes() + second.bytes();
					said.add(Component.translatable("aetheris.dlss.download.intro.two", feature));
					said.add(Component.translatable("aetheris.dlss.download.what.two", first.feature(), first.fileName(), DlssDownload.megabytes(first.bytes()), second.feature(),
						second.fileName(), DlssDownload.megabytes(second.bytes()), DlssFiles.NVIDIA_VERSION, DlssDownload.megabytes(all)));
					said.add(Component.translatable("aetheris.dlss.download.from.two"));
					said.add(Component.translatable("aetheris.dlss.download.where.two"));
				} else {
					DlssFiles.Nvidia only = missing.get(0);
					said.add(Component.translatable("aetheris.dlss.download.intro", feature));
					said.add(Component.translatable("aetheris.dlss.download.what", only.feature(), only.fileName(), DlssDownload.megabytes(only.bytes()), DlssFiles.NVIDIA_VERSION));
					said.add(Component.translatable("aetheris.dlss.download.from"));
					said.add(Component.translatable("aetheris.dlss.download.where"));
				}
				for (DlssFiles.Nvidia wrong : replacing)
					said.add(Component.translatable("aetheris.dlss.download.replacing", wrong.fileName()));
				said.add(Component.translatable(two() ? "aetheris.dlss.download.licence.two" : "aetheris.dlss.download.licence"));
				yield said;
			}
			case DOWNLOADING -> List.of(twoComing()
				? Component.translatable("aetheris.dlss.download.downloading.two", download.current() + 1, coming.size(), coming.get(download.current()).fileName())
				: Component.translatable("aetheris.dlss.download.downloading", coming.get(0).feature()));
			case CHECKING -> List.of(Component.translatable("aetheris.dlss.download.checking", coming.get(download.current()).fileName()));
			case DONE -> List.of(Component.translatable("aetheris.dlss.download.done", feature));
			case CANCELLED -> List.of(Component.translatable(two() ? "aetheris.dlss.download.cancelled.two" : "aetheris.dlss.download.cancelled", feature));
			case FAILED -> List.of(Component.translatable(switch (download.progress().failure()) {
				case NO_CONNECTION -> "aetheris.dlss.download.failed.connection";
				case SERVER -> "aetheris.dlss.download.failed.server";
				case MISMATCH -> "aetheris.dlss.download.failed.mismatch";
				case WRITE -> "aetheris.dlss.download.failed.write";
			}, feature));
		};
	}

	private void start() {
		// (only what is still missing: a file that came whole on an earlier try is kept and not fetched again)
		List<DlssFiles.Nvidia> still = missing.stream().filter(library -> files.knownState(library) != DlssFiles.NvidiaState.READY).toList();
		coming = still.isEmpty() ? missing : still;
		download = DlssDownloads.of(files, coming);
		download.start();
		rebuildWidgets();
	}

	@Override
	public void tick() {
		DlssDownload.Stage now = stage();
		if (now != shown) {
			DlssDownload.Progress progress = download.progress();
			if (now == DlssDownload.Stage.FAILED)
				LOGGER.warn("Downloading NVIDIA's {} failed ({}): {}", coming.get(download.current()).fileName(), progress.failure(), progress.detail());
			else if (now == DlssDownload.Stage.DONE)
				LOGGER.info("NVIDIA's {} {} downloaded to {} and checked against its SHA-256", String.join(" and ", missing.stream().map(DlssFiles.Nvidia::fileName).toList()),
					two() ? "were" : "was", files.nvidiaFolder());
			rebuildWidgets();
		}
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		// (drawn here, under the buttons that the screen draws after its background)
		int left = (width - BOX_WIDTH) / 2, right = left + BOX_WIDTH;
		graphics.fill(left, boxTop, right, boxTop + boxHeight, BOX_FILL);
		graphics.renderOutline(left, boxTop, BOX_WIDTH, boxHeight, BOX_EDGE);
		int y = boxTop + PAD;
		graphics.drawCenteredString(font, title, width / 2, y, TEXT);
		y += font.lineHeight + 8;
		int colour = shown == DlssDownload.Stage.FAILED ? FAILED : shown == DlssDownload.Stage.WAITING ? MUTED : TEXT;
		for (Component line : lines()) {
			for (FormattedCharSequence part : font.split(line, BOX_WIDTH - 2 * PAD)) {
				graphics.drawString(font, part, left + PAD, y, colour, false);
				y += font.lineHeight;
			}
			y += 4;
		}
		if (shown == DlssDownload.Stage.DOWNLOADING || shown == DlssDownload.Stage.CHECKING) {
			// read afresh every frame, so the bar moves while the download runs on its own thread
			DlssDownload.Progress progress = download.progress();
			int barLeft = left + PAD, barWidth = BOX_WIDTH - 2 * PAD;
			graphics.fill(barLeft, y, barLeft + barWidth, y + BAR_HEIGHT, BAR_EMPTY);
			graphics.fill(barLeft, y, barLeft + (int) Math.round(barWidth * progress.fraction()), y + BAR_HEIGHT, BAR_FULL);
			y += BAR_HEIGHT + 8;
			graphics.drawCenteredString(font, Component.translatable("aetheris.dlss.download.bytes", DlssDownload.megabytes(progress.done()),
				DlssDownload.megabytes(progress.total()), progress.percent()), width / 2, y, MUTED);
		}
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return true;
	}

	@Override
	public void onClose() {
		close();
	}

	/** Leaves the box: a download still running is cancelled first, and the caller is told whether the files are ready. */
	private void close() {
		if (download != null && !download.progress().finished())
			download.cancel();
		Minecraft.getInstance().setScreen(parent);
	}

	@Override
	public void removed() {
		super.removed();
		if (linking) {
			linking = false;
			return;
		}
		// however the box went (closed, or another screen put in its place), a download it started does not outlive it
		if (download != null && !download.progress().finished())
			download.cancel();
		if (!finished) {
			finished = true;
			whenDone.accept(missing.stream().allMatch(library -> files.knownState(library) == DlssFiles.NvidiaState.READY));
		}
	}

	@Override
	public boolean isPauseScreen() {
		return true;
	}
}
