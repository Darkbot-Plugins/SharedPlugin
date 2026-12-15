package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

import com.github.manolo8.darkbot.core.IDarkBotAPI;
import com.github.manolo8.darkbot.core.MemoryAPI;

import dev.shared.fix3dll.utils.GameFacade;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.util.TimeUtils;

/**
 * Reads the Orbital Sweeper state out of the game client.
 *
 * <p>Neither DarkBot nor DarkBotAPI cover Trinity Trials, so the data is read from memory. This
 * class is the single place that knows the layout of the Trinity Trials data; a game update that
 * moves one of its fields only requires a change here.
 *
 * <p>The data lives in the game's {@code TrinityTrialsMainProxy}. Every time the window is
 * opened, an upgrade is started or skipped, the server sends a new message and the proxy points
 * to a new object. The values of a message are never updated afterwards; in particular, the
 * remaining time is the one at the moment the message arrived. A new address therefore tells
 * that the data is fresh, and the moment it is first seen is taken as the time it arrived.
 */
final class SweeperReader {
    private static final String PROXY_NAME = "TrinityTrialsMainProxy";
    static final String PRISM_ID = "resource_collectable_quantum-prism";
    static final String XYRALITH_ID = "resource_collectable_xyralith";

    // Field offsets within the game objects; object inspectors usually show them in decimal.
    // Package-private so that SweeperSnapshot can link its fields to where they are read from.
    static final int PROXY_VIEW_DATA = 0x48;
    static final int VIEW_DATA_PASS = 0x30;
    static final int VIEW_DATA_SWEEPER = 0x38;
    static final int PASS_SECONDS_LEFT = 0x30;
    static final int SWEEPER_SECONDS_LEFT = 0x20;
    static final int SWEEPER_BUILDING = 0x24;
    static final int SWEEPER_OWNED = 0x2C;
    static final int SWEEPER_PRICE = 0x34;
    static final int SWEEPER_LEVEL = 0x38;
    static final int SWEEPER_MAX = 0x40;
    static final int SWEEPER_COST_LOOT_ID = 0x48;

    private final MemoryAPI memory;
    private final GameFacade facade;
    private final Consumer<String> log;

    private long proxy;
    private long lastMessage;
    private long lastMessageSeenAt;
    /** Reason the last message was rejected, logged once; empty after a successful read. */
    private String lastProblem = "";

    /**
     * @param api    source of the game memory
     * @param facade finds the proxy the data lives in
     * @param log    where the reason a message is rejected is written to, typically after a game update moved a field
     */
    SweeperReader(final PluginAPI api, final GameFacade facade, final Consumer<String> log) {
        this.memory = api.requireAPI(IDarkBotAPI.class);
        this.facade = facade;
        this.log = log;
    }

    /**
     * Looks the proxy up again. Cheap enough to be done once per cycle, which keeps a game
     * reload from leaving a stale address behind.
     */
    void refresh() {
        this.proxy = this.facade.proxy(PROXY_NAME);
    }

    /**
     * @return address of the latest Orbital Sweeper message, or zero if there is none
     */
    long messageAddress() {
        long viewData = this.viewData();
        return viewData == 0 ? 0 : this.memory.readAtom(viewData, VIEW_DATA_SWEEPER);
    }

    /**
     * Notes when the latest message was first seen. Called on every tick while a cycle runs, so
     * that this time lies within a tick of its arrival instead of up to a step later. Does nothing
     * until the proxy is known, as looking it up reads the game's registry.
     */
    void noteLatest() {
        if (this.proxy != 0) {
            long message = this.messageAddress();
            if (message != 0) {
                this.noteArrival(message);
            }
        }
    }

    /**
     * @return the state as of the latest message, or empty if there is none or it does not make
     *         sense, in which case nothing should be clicked; the reason for the latter is logged
     */
    Optional<SweeperSnapshot> read() {
        long message = this.messageAddress();
        if (message == 0) {
            return Optional.empty();
        }
        this.noteArrival(message);
        SweeperSnapshot snapshot = new SweeperSnapshot(message, this.lastMessageSeenAt,
                this.memory.readBoolean(message, SWEEPER_BUILDING),
                this.memory.readBoolean(message, SWEEPER_MAX),
                this.memory.readInt(message, SWEEPER_OWNED),
                this.memory.readInt(message, SWEEPER_PRICE),
                this.memory.readInt(message, SWEEPER_LEVEL),
                this.memory.readInt(message, SWEEPER_SECONDS_LEFT));
        String problem = this.problemOf(snapshot);
        if (!problem.isEmpty()) {
            return this.reject(problem);
        }
        this.lastProblem = "";
        return Optional.of(snapshot);
    }

    /**
     * Remembers when a message was first seen, which is taken as the moment it arrived.
     */
    private void noteArrival(final long message) {
        if (message != this.lastMessage) {
            this.lastMessage = message;
            this.lastMessageSeenAt = System.currentTimeMillis();
        }
    }

    /**
     * Logs why a message cannot be used, once per distinct reason, since the same message is
     * read on every step until a new one arrives.
     */
    private Optional<SweeperSnapshot> reject(final String problem) {
        if (!problem.equals(this.lastProblem)) {
            this.log.accept("cannot use the module data: " + problem);
            this.lastProblem = problem;
        }
        return Optional.empty();
    }

    /**
     * @return a description of why the snapshot cannot be right, or empty if it can
     */
    private String problemOf(final SweeperSnapshot snapshot) {
        if (snapshot.hasNegativeValue()) {
            return "negative value in: " + snapshot.describe();
        }
        return snapshot.isMax() ? "" : this.currencyProblem(snapshot.message(), snapshot.isBuilding());
    }

    /**
     * Reads when the current Trinity Pass season ends, which is when the module is reset.
     * Like the module state, the value is the one at the moment the window was last opened.
     * @return milliseconds until the season ends, or empty if it cannot be read
     */
    OptionalLong msUntilSeasonEnd() {
        long viewData = this.viewData();
        long pass = viewData == 0 ? 0 : this.memory.readAtom(viewData, VIEW_DATA_PASS);
        if (pass == 0) {
            return OptionalLong.empty();
        }
        int secondsLeft = this.memory.readInt(pass, PASS_SECONDS_LEFT);
        return secondsLeft > 0 ? OptionalLong.of(secondsLeft * TimeUtils.SECOND) : OptionalLong.empty();
    }

    /**
     * The currency tells which meaning the shared fields have; if it does not fit the state,
     * the message is not what it is believed to be.
     * @return a description of the mismatch, or empty if the currency fits
     */
    private String currencyProblem(final long message, final boolean building) {
        String costLootId = this.memory.readString(message, SWEEPER_COST_LOOT_ID);
        return (building ? XYRALITH_ID : PRISM_ID).equals(costLootId)
                ? ""
                : "currency '" + costLootId + "' does not fit building=" + building;
    }

    /**
     * The proxy is looked up again at the start of every cycle (see {@link #refresh()}), so a
     * game reload between cycles leaves no stale address behind. Until the window has been
     * opened for the first time the proxy does not exist yet, hence the retry while it is missing.
     */
    private long viewData() {
        if (this.proxy == 0) {
            this.refresh();
        }
        return this.proxy == 0 ? 0 : this.memory.readAtom(this.proxy, PROXY_VIEW_DATA);
    }
}
