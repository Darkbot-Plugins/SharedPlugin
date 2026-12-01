package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.Optional;

import dev.shared.fix3dll.utils.FeatureMenu;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.game.other.Gui;
import eu.darkbot.api.game.other.Point;
import eu.darkbot.api.managers.GameScreenAPI;
import eu.darkbot.api.managers.WindowAPI;

/**
 * Thin adapter over the in-game Trinity Trials window.
 *
 * <p>The window has a fixed size, so its controls are clicked at fixed offsets from its
 * position. The Upgrade and Skip buttons share one spot: the game shows Upgrade while no
 * upgrade is running and Skip while one is. Which of them a click hits is therefore decided by
 * the module state, never by this class.
 *
 * <p>The game only creates the window when it is opened for the first time after logging in;
 * until then it is opened through its icon in the feature menu, see {@link FeatureMenu}.
 *
 * <p>The click methods return {@code false} when the window was not ready, in which case
 * <em>nothing was clicked</em> and the caller is expected to try again on a later tick.
 */
final class SweeperWindow {
    /** Key of the window in the game's window registry, which is also the id of its menu icon. */
    static final String KEY = "trinityTrials";

    private static final int SWEEPER_TAB_X = 441;
    private static final int SWEEPER_TAB_Y = 33;
    private static final int ACTION_BUTTON_X = 488;
    private static final int ACTION_BUTTON_Y = 383;

    private final GameScreenAPI screen;
    /**
     * Sends the click on the menu icon. {@code WindowAPI} is deprecated in favour of APIs that
     * act without clicks, but there is none that opens a window the game has not created yet;
     * DarkBot itself falls back to the same click ({@code Gui.clickMinimized()}) when it cannot
     * call the window directly. This is the only use of it in the feature.
     */
    @SuppressWarnings("deprecation")
    private final WindowAPI mouse;
    private final FeatureMenu menu;
    /**
     * Whether the menu icon was clicked in the running cycle. It is not clicked again before the
     * next cycle, as the icon toggles the window and a second click could close it while it
     * is still being created.
     */
    private boolean iconClicked;

    /**
     * @param api  source of the game's windows and of the mouse
     * @param menu locates the menu icon the window is first opened with
     */
    @SuppressWarnings("deprecation")
    SweeperWindow(final PluginAPI api, final FeatureMenu menu) {
        this.screen = api.requireAPI(GameScreenAPI.class);
        this.mouse = api.requireAPI(WindowAPI.class);
        this.menu = menu;
    }

    /**
     * @return {@code true} if the window exists or can be opened from the feature menu;
     *         {@code false} outside of the Trinity Trials season, for example
     */
    boolean isAvailable() {
        return this.gui().isPresent() || this.menu.iconOf(KEY).isPresent();
    }

    boolean isOpen() {
        return this.gui().map(Gui::isVisible).orElse(false);
    }

    /**
     * Forgets the menu icon click of the previous cycle; to be called when a cycle starts.
     */
    void startCycle() {
        this.iconClicked = false;
    }

    /**
     * @return {@code true} if the window is being opened through its menu icon in this cycle,
     *         which may take a while as the game creates it first
     */
    boolean wasIconClicked() {
        return this.iconClicked;
    }

    /**
     * Shows the window; the first time after logging in by a click on its menu icon.
     *
     * <p>After that click the window is left alone until it shows itself. A show request is only
     * made on a visible window then, where it changes nothing and merely tells whether the
     * opening animation has finished; one made earlier could close the window again.
     * @return {@code true} once the window is shown and its opening animation has finished
     */
    boolean open() {
        Optional<Gui> gui = this.gui();
        if (this.iconClicked) {
            return gui.filter(Gui::isVisible).map(window -> window.setVisible(true)).orElse(false);
        }
        if (gui.isPresent()) {
            return gui.get().setVisible(true);
        }
        this.menu.iconOf(KEY).ifPresent(this::clickIcon);
        return false;
    }

    private void clickIcon(final Point icon) {
        this.mouse.mouseClick(icon);
        this.iconClicked = true;
    }

    /**
     * @return {@code true} once the window is hidden and its closing animation has finished, or
     *         if the game does not know the window at all
     */
    boolean close() {
        return this.gui().map(gui -> gui.setVisible(false)).orElse(true);
    }

    /**
     * Switches to the Orbital Sweeper Module tab.
     * @return {@code true} if the tab was clicked
     */
    boolean showSweeperTab() {
        return this.clickWhenOpen(SWEEPER_TAB_X, SWEEPER_TAB_Y);
    }

    /**
     * Clicks Upgrade. Only to be called while the module is idle; while an upgrade is running
     * the same spot holds the Skip button.
     * @return {@code true} if the button was clicked
     */
    boolean clickUpgrade() {
        return this.clickWhenOpen(ACTION_BUTTON_X, ACTION_BUTTON_Y);
    }

    /**
     * Clicks Skip. Only to be called while an upgrade is running; while the module is idle the
     * same spot holds the Upgrade button.
     * @return {@code true} if the button was clicked
     */
    boolean clickSkip() {
        return this.clickWhenOpen(ACTION_BUTTON_X, ACTION_BUTTON_Y);
    }

    private boolean clickWhenOpen(final int x, final int y) {
        Optional<Gui> gui = this.gui().filter(window -> window.setVisible(true));
        gui.ifPresent(window -> window.click(x, y));
        return gui.isPresent();
    }

    private Optional<Gui> gui() {
        return Optional.ofNullable(this.screen.getGui(KEY));
    }
}
