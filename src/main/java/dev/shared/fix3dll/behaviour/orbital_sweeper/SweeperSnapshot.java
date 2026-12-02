package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.List;

import dev.shared.fix3dll.utils.ScheduleTime;

import eu.darkbot.util.TimeUtils;

/**
 * Immutable state of the Orbital Sweeper module, as of one message from the game server.
 *
 * <p>The server reuses the same fields for two currencies: while no upgrade is running they hold
 * the Quantum Prisms owned and the price of the next upgrade; while an upgrade is running they
 * hold the Xyralith owned and the price of skipping the rest of it. {@link SweeperReader} checks
 * that the currency matches the state before creating a snapshot.
 */
final class SweeperSnapshot {
    /**
     * Address of the server message this snapshot was read from; a new message has a new address.
     * @see SweeperReader#VIEW_DATA_SWEEPER
     */
    private final long message;
    /** Epoch milliseconds at which the message was first seen, taken as the time it arrived. */
    private final long receivedAt;
    /** @see SweeperReader#SWEEPER_BUILDING */
    private final boolean building;
    /** @see SweeperReader#SWEEPER_MAX */
    private final boolean max;
    /**
     * Quantum Prisms while idle, Xyralith while building.
     * @see SweeperReader#SWEEPER_OWNED
     */
    private final int owned;
    /**
     * Upgrade price in Quantum Prisms while idle, skip price in Xyralith while building.
     * @see SweeperReader#SWEEPER_PRICE
     * @see SweeperReader#SWEEPER_COST_LOOT_ID
     */
    private final int price;
    /**
     * Current level; while building, the level being upgraded from.
     * @see SweeperReader#SWEEPER_LEVEL
     */
    private final int level;
    /**
     * Seconds left of the running upgrade when the message arrived; meaningless while idle.
     * @see SweeperReader#SWEEPER_SECONDS_LEFT
     */
    private final int secondsLeft;

    SweeperSnapshot(final long message,
                    final long receivedAt,
                    final boolean building,
                    final boolean max,
                    final int owned,
                    final int price,
                    final int level,
                    final int secondsLeft) {
        this.message = message;
        this.receivedAt = receivedAt;
        this.building = building;
        this.max = max;
        this.owned = owned;
        this.price = price;
        this.level = level;
        this.secondsLeft = secondsLeft;
    }

    long message() {
        return this.message;
    }

    long receivedAt() {
        return this.receivedAt;
    }

    boolean isBuilding() {
        return this.building;
    }

    boolean isMax() {
        return this.max;
    }

    int level() {
        return this.level;
    }

    /**
     * @return epoch milliseconds at which the running upgrade finishes; meaningless while idle
     */
    long endsAt() {
        return this.receivedAt + this.secondsLeft * TimeUtils.SECOND;
    }

    /**
     * @return {@code true} if a value is negative, which no real message holds
     */
    boolean hasNegativeValue() {
        return this.owned < 0 || this.price < 0 || this.level < 0 || this.secondsLeft < 0;
    }

    /**
     * @return {@code true} if no upgrade is running and the maximum level is not reached, i.e.
     *         the next step is an upgrade paid with Quantum Prisms
     */
    boolean awaitsUpgrade() {
        return !this.building && !this.max;
    }

    /**
     * @return {@code true} if an upgrade can be started now
     */
    boolean canUpgrade() {
        return this.awaitsUpgrade() && this.isAffordableWith(0);
    }

    /**
     * @return {@code true} if an upgrade is running and the Xyralith covers the skip price
     */
    boolean canSkip() {
        return this.building && this.isAffordableWith(0);
    }

    /**
     * @param received units of the current currency received since this message
     * @return {@code true} if the balance plus what was received covers the price
     */
    boolean isAffordableWith(final int received) {
        return this.price > 0 && this.owned + received >= this.price;
    }

    /**
     * @param received units of the current currency received since this message
     * @return the price against the balance read and what was received since, e.g. {@code "9/1 (+3 received)"}
     */
    String progressWith(final int received) {
        return this.price + "/" + this.owned + " (+" + received + " received)";
    }

    /**
     * Describes the state for the status row in a few short lines, which keeps the row narrow:
     * the levels, with the finishing time while an upgrade runs, and the price of the next step
     * against the balance, in the same order as the game window shows them.
     * @param received units of the current currency received since this message, shown if any
     * @return the lines, e.g. {@code "Level: 4 → 5 (ready ~14:30)"} and
     *         {@code "Skip cost: 8 / 19 Xyralith (+2 received)"}
     */
    List<String> statusLines(final int received) {
        if (this.max) {
            return List.of("Level: " + this.level + " (max)");
        }
        String levels = "Level: " + this.level + " → " + (this.level + 1);
        String balance = this.price + " / " + this.owned;
        String gain = received > 0 ? " (+" + received + " received)" : "";
        return this.building
                ? List.of(levels + " (ready ~" + ScheduleTime.roundedUp(this.endsAt()) + ")",
                        "Skip cost: " + balance + " Xyralith" + gain)
                : List.of(levels, "Upgrade cost: " + balance + " Quantum Prisms" + gain);
    }

    /**
     * @return a one-line description for the log
     */
    String describe() {
        if (this.max) {
            return "level " + this.level + " (max)";
        }
        String currency = this.building ? " Xyralith" : " Quantum Prisms";
        String action = this.building ? "upgrading to " + (this.level + 1) + ", skip costs " : "upgrade costs ";
        return "level " + this.level + ", " + action + this.price + "/" + this.owned + currency;
    }
}
