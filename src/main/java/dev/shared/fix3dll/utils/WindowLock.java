package dev.shared.fix3dll.utils;

import java.util.concurrent.atomic.AtomicReference;

import eu.darkbot.api.API;

/**
 * Lets only one of the window automations work in the game client at a time.
 *
 * <p>Two features that open their windows on the same tick would each see the other's window
 * appear on top and give up, possibly again and again. Whoever holds the lock may open a window
 * and click in it; everyone else waits until it is released.
 *
 * <p>A holder releases the lock once its window is closed, and when its feature is unloaded
 * (see {@link eu.darkbot.api.extensions.Installable#uninstall()}), so the lock cannot be left
 * behind by a feature that no longer exists. As {@code uninstall()} runs outside the bot's main
 * tick, ownership changes are atomic.
 */
public final class WindowLock implements API.Singleton {
    private final AtomicReference<Object> owner = new AtomicReference<>();

    /**
     * Takes the lock if it is free or already held by the caller.
     * @param who the feature instance asking
     * @return {@code true} if the caller holds the lock now
     */
    public boolean acquire(final Object who) {
        return this.owner.compareAndSet(null, who) || this.owner.get() == who;
    }

    /**
     * Gives the lock up if the caller holds it; does nothing otherwise.
     * @param who the feature instance releasing
     */
    public void release(final Object who) {
        this.owner.compareAndSet(who, null);
    }

    /**
     * @param who the feature instance asking
     * @return {@code true} if somebody else holds the lock
     */
    public boolean isHeldByOther(final Object who) {
        Object current = this.owner.get();
        return current != null && current != who;
    }
}
