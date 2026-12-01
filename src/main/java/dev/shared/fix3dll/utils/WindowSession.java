package dev.shared.fix3dll.utils;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.util.Timer;

/**
 * A feature's hold on the screen while it works in its game window: from claiming the
 * {@link WindowLock} at the start of a cycle until the window is closed again.
 *
 * <p>Closing is the tricky part. The game ignores a close request while an animation is playing
 * and an open dialog may have to go first, so after a cycle was cut short the request is
 * repeated on the following ticks until the window is gone. The lock is only released after
 * that, so no other feature opens its window on top of one that is still closing.
 */
public final class WindowSession {
    private static final long CLOSE_RETRY_MS = 1_000L;
    /** Attempts at closing the window after a cycle was cut short before giving up. */
    private static final int MAX_CLOSE_TRIES = 10;

    private final WindowLock lock;
    private final Object owner;
    private final BooleanSupplier closeStep;
    private final Consumer<String> log;
    private final Timer closeRetry = Timer.get();

    private boolean closePending;
    private int closeTries;

    /**
     * @param api       source of the shared {@link WindowLock}
     * @param owner     the feature instance holding the session
     * @param closeStep performs one attempt at closing the window and returns {@code true} once it
     *                  is closed; it may close a dialog first and return {@code false}
     * @param log       where giving up is reported
     */
    public WindowSession(final PluginAPI api,
                         final Object owner,
                         final BooleanSupplier closeStep,
                         final Consumer<String> log) {
        this.lock = api.requireInstance(WindowLock.class);
        this.owner = owner;
        this.closeStep = closeStep;
        this.log = log;
    }

    /**
     * Claims the screen for a new cycle.
     * @return {@code true} if the cycle may open its window
     */
    public boolean claim() {
        return this.lock.acquire(this.owner);
    }

    /**
     * Gives the screen up at once, whatever state the session is in. Meant for
     * {@link eu.darkbot.api.extensions.Installable#uninstall()}: the feature is going away and will
     * not close its window anymore, so the lock must not wait for that.
     */
    public void release() {
        this.closePending = false;
        this.lock.release(this.owner);
    }

    /**
     * Starts closing the window after a cycle was cut short; {@link #tick(boolean)} continues it.
     */
    public void leave() {
        this.closePending = true;
        this.closeTries = 0;
    }

    /**
     * @return {@code true} if nothing is left over from an earlier cycle, i.e. no window of a
     *         cut-short cycle is still being closed
     */
    public boolean isIdle() {
        return !this.closePending;
    }

    /**
     * Continues closing and releases the lock once there is nothing left to do. To be called on every tick,
     * the stopped ones included, because the bot itself only tidies up game windows while it is running.
     * @param cycleRunning whether the feature is in the middle of a cycle; nothing is done then
     */
    public void tick(final boolean cycleRunning) {
        if (cycleRunning) {
            return;
        }
        if (this.closePending && this.closeRetry.isInactive()) {
            this.closeOnce();
        }
        if (!this.closePending) {
            this.lock.release(this.owner);
        }
    }

    private void closeOnce() {
        this.closeRetry.activate(CLOSE_RETRY_MS);
        if (++this.closeTries > MAX_CLOSE_TRIES) {
            this.closePending = false;
            this.log.accept("could not close the window");
        } else {
            this.closePending = !this.closeStep.getAsBoolean();
        }
    }
}
