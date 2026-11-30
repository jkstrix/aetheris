package com.comedymonkey.aetheris.integration;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.vk.DlssDownload;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Asks the player before NVIDIA's DLSS library is downloaded, and shows the download (stage N1 of
 * docs/architecture/13-upscaling-and-frame-generation.md). One plain box in the middle of the screen says what the file
 * is (its name and size), where it comes from (NVIDIA's own repository), and links to NVIDIA's licence, with Download and
 * Cancel. Once the player says yes the same box shows a bar filling as the file comes down, with the megabytes done of
 * the total, then a short check of the file, then that DLSS is ready or what went wrong, with Try again and Close.
 * <p>
 * The download runs on a thread of its own ({@link DlssDownload}); the box only reads how far it has got, every frame.
 * Cancel works at any point before the file is in place, and leaves nothing behind. The texts are in the language file
 * under {@code aetheris.dlss.download}.
 * <p>
 * The settings screen's DLSS switch calls {@link #open} (stage N2); nothing else opens it.
 */
public final class DlssDownloadScreen extends Screen {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final int BOX_WIDTH = 340, PAD = 12, BUTTON_HEIGHT = 20, BAR_HEIGHT = 10;
	private static final int BOX_FILL = 0xF0101418, BOX_EDGE = 0xFF5A6470, TEXT = 0xFFFFFFFF, MUTED = 0xFFB8C0C8;
	private static final int BAR_EMPTY = 0xFF2A3038, BAR_FULL = 0xFF76B900, FAILED = 0xFFFF8080;

	private final Screen parent;
	private final DlssFiles files;
	private final Consumer<Boolean> whenDone;
	/** Whether a file was there already that is not the right one: the box says that downloading replaces it. */
	private final boolean replacing;
	private DlssDownload download;
	/** The stage the buttons were last laid out for. */
	private DlssDownload.Stage shown;
	private boolean finished;
	/** Set while the licence's link is being confirmed: the box is put back afterwards, so leaving it then is not closing it. */
	private boolean linking;
	private int boxTop, boxHeight;

	private DlssDownloadScreen(Screen parent, DlssFiles files, boolean replacing, Consumer<Boolean> whenDone) {
		super(Component.translatable("aetheris.dlss.download.title"));
		this.parent = parent;
		this.files = files;
		this.replacing = replacing;
		this.whenDone = whenDone;
	}

	/**
	 * Makes sure NVIDIA's DLSS library is in the game's folder, asking the player first. When the right file is there
	 * already nothing is shown and {@code whenDone} is told yes at once; otherwise the box is opened over {@code parent},
	 * and when the player closes it {@code parent} is shown again and {@code whenDone} is told whether the file is now
	 * there and checked. Call on the render thread.
	 *
	 * @param whenDone told true when DLSS's file is ready, false when the player cancelled or it failed
	 */
	public static void open(Screen parent, Path gameDirectory, Consumer<Boolean> whenDone) {
		DlssFiles files = new DlssFiles(gameDirectory);
		DlssFiles.NvidiaState state = files.nvidiaState();
		if (state == DlssFiles.NvidiaState.READY) {
			whenDone.accept(true);
			return;
		}
		Minecraft.getInstance().setScreen(new DlssDownloadScreen(parent, files, state == DlssFiles.NvidiaState.WRONG, whenDone));
	}

	private DlssDownload.Stage stage() {
		return download == null ? DlssDownload.Stage.WAITING : download.progress().stage();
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
		String megabytes = DlssDownload.megabytes(DlssFiles.NVIDIA_BYTES);
		return switch (shown) {
			case WAITING -> {
				List<Component> said = new java.util.ArrayList<>(List.of(
					Component.translatable("aetheris.dlss.download.intro"),
					Component.translatable("aetheris.dlss.download.what", DlssFiles.NVIDIA_NAME, megabytes, DlssFiles.NVIDIA_VERSION),
					Component.translatable("aetheris.dlss.download.from"),
					Component.translatable("aetheris.dlss.download.where")));
				if (replacing)
					said.add(Component.translatable("aetheris.dlss.download.replacing", DlssFiles.NVIDIA_NAME));
				said.add(Component.translatable("aetheris.dlss.download.licence"));
				yield said;
			}
			case DOWNLOADING -> List.of(Component.translatable("aetheris.dlss.download.downloading"));
			case CHECKING -> List.of(Component.translatable("aetheris.dlss.download.checking"));
			case DONE -> List.of(Component.translatable("aetheris.dlss.download.done"));
			case CANCELLED -> List.of(Component.translatable("aetheris.dlss.download.cancelled"));
			case FAILED -> List.of(Component.translatable(switch (download.progress().failure()) {
				case NO_CONNECTION -> "aetheris.dlss.download.failed.connection";
				case SERVER -> "aetheris.dlss.download.failed.server";
				case MISMATCH -> "aetheris.dlss.download.failed.mismatch";
				case WRITE -> "aetheris.dlss.download.failed.write";
			}));
		};
	}

	private void start() {
		download = DlssDownload.ofNvidia(files);
		download.start();
		rebuildWidgets();
	}

	@Override
	public void tick() {
		DlssDownload.Stage now = stage();
		if (now != shown) {
			DlssDownload.Progress progress = download.progress();
			if (now == DlssDownload.Stage.FAILED)
				LOGGER.warn("Downloading NVIDIA's DLSS library failed ({}): {}", progress.failure(), progress.detail());
			else if (now == DlssDownload.Stage.DONE)
				LOGGER.info("NVIDIA's DLSS library {} was downloaded to {} and its SHA-256 checked", DlssFiles.NVIDIA_VERSION, files.nvidiaFile());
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

	/** Leaves the box: a download still running is cancelled first, and the caller is told whether the file is ready. */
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
			whenDone.accept(download != null && download.progress().stage() == DlssDownload.Stage.DONE);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return true;
	}
}
