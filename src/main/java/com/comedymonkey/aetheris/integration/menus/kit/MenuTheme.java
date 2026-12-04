package com.comedymonkey.aetheris.integration.menus.kit;

/**
 * Aetheris's menus' look, shared by every screen of the kit: a dark panel over the game's own background (the panorama,
 * or the blurred world), one amber accent, the game's font. These are the video settings screen's colours, which were the
 * first screen in this look (work list O7); every later menu takes them from here.
 */
public final class MenuTheme {
	/** The panel and its edge, the sidebar inside it, a selected and a hovered line. */
	public static final int PANEL = 0xF0121317, PANEL_EDGE = 0xFF2B2E36, SIDEBAR = 0xFF0D0E11, SELECTED = 0xFF22252D, HOVER = 0x18FFFFFF;
	/** The accent; text, quiet text, greyed text, and the colour of a greyed row's reason. */
	public static final int ACCENT = 0xFFE3A33A, TEXT = 0xFFF2F2F2, SUBTLE = 0xFF8B909A, DIM = 0xFF5D616A, REASON = 0xFFB98E4E;
	/** Text a little quieter than TEXT: a dialog's message, a section's name not chosen. */
	public static final int TEXT_SOFT = 0xFFD8DAE0, TEXT_SIDE = 0xFFC4C7CE;
	/** A control (dropdown, checkbox, button): its face, its edge, its edge under the pointer. */
	public static final int CONTROL = 0xFF1C1E25, CONTROL_EDGE = 0xFF3A3E48, CONTROL_HOVER = 0xFF5D626E;
	/** A dropdown's open list, and its line under the pointer. */
	public static final int POPUP = 0xFF17181D, POPUP_HOVER = 0xFF2C2F38;
	/** The tick in a checked box. */
	public static final int TICK = 0xFF16171B;

	private MenuTheme() {}
}
