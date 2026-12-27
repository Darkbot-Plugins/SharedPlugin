package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import dev.shared.fix3dll.utils.ScheduleTime;

import eu.darkbot.api.API;
import eu.darkbot.api.managers.BotAPI;

/**
 * Decides when the module is checked next and keeps the status shown for it.
 *
 * <p>A check is due at the earliest of three times:
 * <ul>
 *   <li><b>planned</b> from the last module state: shortly after the running upgrade ends, or,
 *       at the maximum level, when the season ends;</li>
 *   <li><b>soon</b>: a short wait chosen by the behavior, e.g. a retry or the first check;</li>
 *   <li><b>gain</b>: shortly after resources that may change the decision were received; each
 *       new gain replaces the time of the previous one.</li>
 * </ul>
 * A time that is not set is {@link #NEVER}. Without a running upgrade nothing is planned, so
 * the module is only looked at again once enough Quantum Prisms have been received. At the
 * maximum level with no readable season end, it is looked at again after the next game reload.
 * While the state is unknown, before the first reading or after cycles failed to read it, any
 * gain or game reload asks for a check.
 *
 * <p>Shared as a singleton between the behavior, which updates it on the bot's main tick, and
 * the status row of the settings window, which reads it from the UI thread. Everything the UI
 * thread touches is {@code volatile} or immutable. Nothing is persisted, so several bot
 * instances with different accounts never see each other's state.
 */
public final class SweeperSchedule implements API.Singleton {
    private static final long NEVER = Long.MAX_VALUE;

    private final BotAPI bot;
    /** Status row lines for the last module state; immutable, empty until the first check. */
    private volatile List<String> state = List.of();
    private volatile long plannedAt = NEVER;
    /** Zero at first, so that the first check is due as soon as the bot runs. */
    private volatile long soonAt;
    private volatile long gainAt = NEVER;
    private volatile IdleTrigger idleTrigger = IdleTrigger.GAIN;

    // Main thread only
    /** Module state as of the last completed check; {@code null} while it is unknown. */
    private SweeperSnapshot last;
    /** Units of the currency the last state waits for, received since it was read. */
    private int received;

    public SweeperSchedule(final BotAPI bot) {
        this.bot = bot;
    }

    /**
     * @return {@code true} if a check is due
     */
    boolean isDue() {
        return System.currentTimeMillis() >= this.nextCheckAt();
    }

    /**
     * Makes the next check come within the given time, or earlier if something is planned for
     * before then. Times that are already past are used up, as the check they asked for is now
     * set for later.
     * @param delayMs time from now, in milliseconds; zero makes a check due at once
     */
    void checkWithin(final long delayMs) {
        this.dropPastTimes();
        this.soonAt = System.currentTimeMillis() + delayMs;
    }

    /**
     * Called when a cycle starts. The times that made it due are used up, and a later one stays.
     */
    void startCycle() {
        this.dropPastTimes();
        this.soonAt = NEVER;
    }

    private void dropPastTimes() {
        long now = System.currentTimeMillis();
        if (this.plannedAt <= now) {
            this.plannedAt = NEVER;
        }
        if (this.soonAt <= now) {
            this.soonAt = NEVER;
        }
        if (this.gainAt <= now) {
            this.gainAt = NEVER;
        }
    }

    /**
     * Plans the next check from the state a cycle ended with: shortly after the running upgrade
     * ends. Without a running upgrade nothing is planned and gains decide; at the maximum level,
     * where gains do not matter, the next game reload does.
     * @param snapshot the module state the cycle ended with
     */
    void planAfter(final SweeperSnapshot snapshot) {
        this.remember(
                snapshot,
                snapshot.isBuilding() ? ScheduleTime.randomInMinuteAfter(snapshot.endsAt()) : NEVER,
                snapshot.isMax() ? IdleTrigger.RELOAD : IdleTrigger.GAIN
        );
    }

    /**
     * Plans the next check for shortly after the Trinity Pass season ends and the module is
     * reset; meant for the maximum level, where nothing can be done before that.
     * @param snapshot         the module state the cycle ended with
     * @param msUntilSeasonEnd time until the season ends, in milliseconds
     */
    void planSeasonEnd(final SweeperSnapshot snapshot, final long msUntilSeasonEnd) {
        this.remember(
                snapshot,
                ScheduleTime.randomInMinuteAfter(System.currentTimeMillis() + msUntilSeasonEnd),
                IdleTrigger.GAIN
        );
    }

    /**
     * Keeps the state a cycle ended with. Gains from before the cycle are contained in it, so the
     * check they asked for is dropped; the behavior counts gains from during the cycle afterwards.
     */
    private void remember(final SweeperSnapshot snapshot, final long checkAt, final IdleTrigger trigger) {
        this.plannedAt = checkAt;
        this.idleTrigger = trigger;
        this.gainAt = NEVER;
        this.received = 0;
        this.last = snapshot;
        this.publishState();
    }

    /**
     * Counts Quantum Prisms received while the module waits for an upgrade, and asks for a check
     * once they are expected to cover its price.
     * @param amount number received
     * @param at     epoch milliseconds at which they were received
     * @return a line for the log if they were counted, empty if they do not matter now
     */
    Optional<String> addPrisms(final int amount, final long at) {
        return this.add(SweeperSnapshot::awaitsUpgrade, "Quantum Prisms", amount, at);
    }

    /**
     * @return {@code true} if the balance of the last known module state, plus the resources
     *         received since it was read, covers the price it waits for; {@code false} while the
     *         module state is unknown
     */
    boolean canAfford() {
        return this.last != null && this.last.isAffordableWith(this.received);
    }

    /**
     * Counts Xyralith received while an upgrade runs, and asks for a check once it is expected to
     * cover the last known skip price. That price only drops over time, so the current one is
     * then covered as well.
     * @param amount number received
     * @param at     epoch milliseconds at which it was received
     * @return a line for the log if it was counted, empty if it does not matter now
     */
    Optional<String> addXyralith(final int amount, final long at) {
        return this.add(SweeperSnapshot::isBuilding, "Xyralith", amount, at);
    }

    // TODO: deferring gain checks while in a Trinity Trials arena (map ids 499-508) could save window openings during a run
    /**
     * Counts a gain of the currency the last state waits for. A check is asked for once the
     * expected balance covers the last known price; with no known state, at once.
     */
    private Optional<String> add(final Predicate<SweeperSnapshot> waitsForIt,
                                 final String currency,
                                 final int amount,
                                 final long at) {
        if (this.last == null) {
            this.requestCheck(at);
            return Optional.of("received " + amount + " " + currency + ", module state unknown - next check "
                    + this.describeNextCheck());
        }
        return waitsForIt.test(this.last) ? Optional.of(this.count(this.last, currency, amount, at)) : Optional.empty();
    }

    private String count(final SweeperSnapshot waiting, final String currency, final int amount, final long at) {
        this.received += amount;
        boolean enough = waiting.isAffordableWith(this.received);
        if (enough) {
            this.requestCheck(at);
        }
        this.publishState();
        return "received " + amount + " " + currency + ", " + waiting.progressWith(this.received)
                + " at the last reading" + (enough ? " - next check " + this.describeNextCheck() : " - waiting for more");
    }

    private void requestCheck(final long at) {
        this.gainAt = ScheduleTime.randomInMinuteAfter(at);
    }

    private void publishState() {
        this.state = this.last == null ? List.of() : this.last.statusLines(this.received);
    }

    /**
     * Takes the module state as unknown after cycles failed to read it: any resource gain or game
     * reload then asks for a check. A check planned for later stays.
     */
    void forgetState() {
        this.last = null;
        this.received = 0;
        this.idleTrigger = IdleTrigger.GAIN_OR_RELOAD;
        this.publishState();
    }

    /**
     * @return {@code true} if a game reload, which brings fresh data, is worth a check: at the
     *         maximum level with no readable season end, or while the module state is unknown
     */
    boolean waitsForReload() {
        return this.idleTrigger.onReload;
    }

    private long nextCheckAt() {
        return Math.min(this.plannedAt, Math.min(this.soonAt, this.gainAt));
    }

    /**
     * @return the module state as of the last completed check, one short line per entry
     */
    public List<String> describeState() {
        return this.state;
    }

    /**
     * @return an approximate clock time, {@code "now"} if the check is due, what the check waits
     *         for if no time is set, or a hint that checks only run while the bot is running
     */
    public String describeNextCheck() {
        long at = this.nextCheckAt();
        if (!this.bot.isRunning()) {
            return "when the bot is started";
        }
        if (at == NEVER) {
            return this.idleTrigger.description;
        }
        return at <= System.currentTimeMillis() ? "now" : "~" + ScheduleTime.roundedUp(at);
    }

    /** What the next check waits for while no time is set. */
    private enum IdleTrigger {
        GAIN("when resources are received", false),
        RELOAD("when the game is reloaded", true),
        GAIN_OR_RELOAD("when resources are received or the game is reloaded", true);

        /** Shown in the status row and the log. */
        private final String description;
        /** Whether a game reload asks for a check; see {@link #waitsForReload()}. */
        private final boolean onReload;

        IdleTrigger(final String description, final boolean onReload) {
            this.description = description;
            this.onReload = onReload;
        }
    }
}
