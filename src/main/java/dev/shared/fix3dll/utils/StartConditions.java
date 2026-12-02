package dev.shared.fix3dll.utils;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.shared.utils.CaptchaBoxDetector;
import dev.shared.utils.TemporalModuleDetector;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.managers.BotAPI;
import eu.darkbot.api.managers.EntitiesAPI;
import eu.darkbot.api.managers.HeroAPI;

/**
 * Tells whether a window automation may start a cycle now and, if not, why.
 *
 * <p>The conditions are meant to be re-evaluated on every tick while a check is due, so a cycle
 * starts as soon as the last of them clears instead of being postponed to a later interval.
 * The reason is logged only when it changes, so a long wait does not flood the log.
 *
 * <p>Only conditions that concern every window automation live here; a feature with a rule of
 * its own checks it first and reports it through {@link #waitFor(String)}.
 */
public final class StartConditions {
    private final BotAPI bot;
    private final HeroAPI hero;
    private final EntitiesAPI entities;
    private final WindowGuard guard;
    private final WindowLock lock;
    private final Object owner;
    private final Consumer<String> log;
    /** Reason logged last; empty while nothing blocks. */
    private String lastBlocker = "";

    /**
     * @param api   source of the game state that is checked
     * @param guard knows which foreign windows are in the way
     * @param owner the feature instance, to tell its own hold on the {@link WindowLock} apart
     * @param log   where a changed reason is written to
     */
    public StartConditions(final PluginAPI api,
                           final WindowGuard guard,
                           final Object owner,
                           final Consumer<String> log) {
        this.bot = api.requireAPI(BotAPI.class);
        this.hero = api.requireAPI(HeroAPI.class);
        this.entities = api.requireAPI(EntitiesAPI.class);
        this.lock = api.requireInstance(WindowLock.class);
        this.guard = guard;
        this.owner = owner;
        this.log = log;
    }

    /**
     * Checked for the whole cycle; once it is true nothing more should be clicked.
     * @return {@code true} if the hero is not ready or a captcha is present
     */
    public boolean isUnsafe() {
        return !this.hero.isValid() || CaptchaBoxDetector.hasCaptchaBoxes(this.entities);
    }

    /**
     * Evaluates the conditions and logs the reason if it differs from the last one.
     * @return {@code true} if a cycle may start
     */
    public boolean allow() {
        return this.report(this.firstBlocker().orElse(""));
    }

    /**
     * Evaluates the common conditions and, only if they allow a start, the feature's own, which
     * may be more costly to check. The reason is logged if it differs from the last one.
     * @param featureBlocker the feature's own reason not to start, or empty if there is none
     * @return {@code true} if a cycle may start
     */
    public boolean allow(final Supplier<Optional<String>> featureBlocker) {
        return this.report(this.firstBlocker().or(featureBlocker).orElse(""));
    }

    /**
     * Reports a reason of the feature's own that keeps the cycle from starting, logged the same way as the common ones.
     * @param reason short description for the log
     * @return always {@code false}, so the call can stand in for {@link #allow()}
     */
    public boolean waitFor(final String reason) {
        this.report(reason);
        return false;
    }

    /**
     * @param blocker reason a start is blocked, or empty if nothing blocks
     * @return {@code true} if nothing blocks
     */
    private boolean report(final String blocker) {
        if (!blocker.isEmpty() && !blocker.equals(this.lastBlocker)) {
            this.log.accept("waiting: " + blocker);
        }
        this.lastBlocker = blocker;
        return blocker.isEmpty();
    }

    /**
     * @return a short description of the first condition that blocks a start, or empty if a cycle may start
     */
    public Optional<String> firstBlocker() {
        if (this.isUnsafe()) {
            return Optional.of("hero not ready or captcha present");
        } else if (TemporalModuleDetector.using(this.bot).isMapModule()) {
            return Optional.of("travelling between maps");
        } else if (this.lock.isHeldByOther(this.owner)) {
            return Optional.of("another feature is working in a window");
        }
        return this.guard.busyWindow().map(key -> "window '" + key + "' is in use");
    }
}
