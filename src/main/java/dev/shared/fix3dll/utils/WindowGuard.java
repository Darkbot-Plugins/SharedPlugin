package dev.shared.fix3dll.utils;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import eu.darkbot.api.game.other.Gui;
import eu.darkbot.api.managers.GameScreenAPI;

/**
 * Keeps a feature from clicking while another game window is in the way.
 *
 * <p>Everything inside a game window is done with mouse clicks at screen positions. A click
 * therefore reaches whatever window is on top at that position, which may belong to a different
 * feature and could trigger something unintended there.
 *
 * <p>Two checks are offered:
 * <ul>
 *   <li>{@link #busyWindow()} before a cycle: windows that other features work in are open, so
 *       the cycle should not start yet.</li>
 *   <li>{@link #coveredBy()} during a cycle: a window appeared after the cycle started and
 *       overlaps the feature's window. The game puts newly opened windows on top, so such a
 *       window covers it; windows that were already open stay beneath.</li>
 * </ul>
 *
 * <p>Only windows known to the bot can be seen here; a window the bot does not track is not
 * detected.
 */
public final class WindowGuard {
    private final GameScreenAPI screen;
    /** Window the feature works in. */
    private final String ownWindow;
    /** The feature's window and its dialogs; these never count as foreign. */
    private final List<String> ownWindows;
    /** Windows other features work in; while one is open, no cycle should start. */
    private final List<String> busyWindows;
    /** Windows that were already visible when the feature's window was opened, compared by identity. */
    private final Set<Gui> beneath = Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * @param screen      the game's window registry
     * @param ownWindow   key of the window the feature works in
     * @param ownDialogs  keys of dialogs that belong to the feature's window
     * @param busyWindows keys of windows other features work in
     */
    public WindowGuard(final GameScreenAPI screen,
                       final String ownWindow,
                       final List<String> ownDialogs,
                       final List<String> busyWindows) {
        this.screen = screen;
        this.ownWindow = ownWindow;
        this.ownWindows = concat(ownWindow, ownDialogs);
        this.busyWindows = List.copyOf(busyWindows);
    }

    /**
     * @return the key of an open window that another feature is likely working in, or empty if there is none
     */
    public Optional<String> busyWindow() {
        for (String key : this.busyWindows) {
            Gui gui = this.screen.getGui(key);
            if (gui != null && gui.isVisible()) {
                return Optional.of(key);
            }
        }
        return Optional.empty();
    }

    /**
     * Remembers which windows are visible right now. To be called right before the feature's
     * window is opened: those windows end up beneath it and are ignored by {@link #coveredBy()},
     * while anything that appears from then on, including while the window is still opening,
     * counts as covering it.
     */
    public void markBeneath() {
        this.beneath.clear();
        for (Gui gui : this.screen.getGuis()) {
            if (gui.isVisible()) {
                this.beneath.add(gui);
            }
        }
    }

    /**
     * Looks for a window that appeared after {@link #markBeneath()} and overlaps the feature's window.
     * @return a description of the covering window (its position and size, as windows carry noname here),
     *         or empty if the feature's window is not covered
     */
    public Optional<String> coveredBy() {
        Gui own = this.screen.getGui(this.ownWindow);
        if (own == null || !own.isVisible()) {
            return Optional.empty();
        }
        for (Gui gui : this.screen.getGuis()) {
            if (gui.isVisible() && !this.beneath.contains(gui) && !this.isOwn(gui) && overlaps(own, gui)) {
                return Optional.of("a window at " + (int) gui.getX() + "," + (int) gui.getY()
                        + " sized " + (int) gui.getWidth() + "x" + (int) gui.getHeight());
            }
        }
        return Optional.empty();
    }

    private boolean isOwn(final Gui gui) {
        for (String key : this.ownWindows) {
            if (this.screen.getGui(key) == gui) {
                return true;
            }
        }
        return false;
    }

    private static List<String> concat(final String first, final List<String> rest) {
        return Stream.concat(Stream.of(first), rest.stream()).collect(Collectors.toUnmodifiableList());
    }

    /**
     * @return {@code true} if both windows have a real size and their rectangles intersect
     */
    private static boolean overlaps(final Gui a, final Gui b) {
        return b.getWidth() > 0 && b.getHeight() > 0
                && a.getX() < b.getX2() && b.getX() < a.getX2()
                && a.getY() < b.getY2() && b.getY() < a.getY2();
    }
}
