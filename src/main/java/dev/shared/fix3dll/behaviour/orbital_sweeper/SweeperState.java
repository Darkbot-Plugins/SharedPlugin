package dev.shared.fix3dll.behaviour.orbital_sweeper;

/**
 * Steps of one Orbital Sweeper cycle, listed in the order they normally occur.
 *
 * <p>A cycle advances by at most one step per tick. The {@code AWAIT_*} states wait for a new
 * message from the game server and time out if it never comes.
 */
enum SweeperState {
    /** No cycle is running; waiting for the next scheduled check. */
    IDLE,
    /**
     * Opening the Trinity Trials window, through its menu icon the first time after logging in,
     * and waiting for its animation to finish.
     */
    OPENING,
    /** Switching to the Orbital Sweeper Module tab. */
    SHOWING_TAB,
    /** Waiting for the message the server sends when the window is opened. */
    AWAIT_DATA,
    /** Choosing between upgrading, skipping and closing, and clicking accordingly. */
    DECIDING,
    /** Waiting for the server to confirm that an upgrade is running. */
    AWAIT_UPGRADE,
    /** Waiting for the server to confirm that the running upgrade has finished. */
    AWAIT_SKIP,
    /** Closing the window and scheduling the next check. */
    CLOSING
}
