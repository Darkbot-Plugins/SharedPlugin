package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import dev.shared.fix3dll.behaviour.orbital_sweeper.config.OrbitalSweeperConfig;
import dev.shared.fix3dll.utils.FeatureMenu;
import dev.shared.fix3dll.utils.GameFacade;
import dev.shared.fix3dll.utils.ScheduleTime;
import dev.shared.fix3dll.utils.StartConditions;
import dev.shared.fix3dll.utils.WindowGuard;
import dev.shared.fix3dll.utils.WindowSession;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.events.EventHandler;
import eu.darkbot.api.events.Listener;
import eu.darkbot.api.extensions.Behavior;
import eu.darkbot.api.extensions.Configurable;
import eu.darkbot.api.extensions.Feature;
import eu.darkbot.api.extensions.Installable;
import eu.darkbot.api.managers.BotAPI;
import eu.darkbot.api.managers.EventBrokerAPI;
import eu.darkbot.api.managers.GameScreenAPI;
import eu.darkbot.api.managers.StarSystemAPI;
import eu.darkbot.util.TimeUtils;
import eu.darkbot.util.Timer;

/**
 * Keeps the Orbital Sweeper module of Trinity Trials upgrading: starts an upgrade with Quantum
 * Prisms whenever possible and, if allowed, skips the running upgrade with Xyralith.
 *
 * <p>Work happens in short cycles driven by {@link SweeperState}: open the window, upgrade and
 * skip as long as the balances allow, close. When the next cycle is due is decided by
 * {@link SweeperSchedule}, partly from the resources {@link SweeperGainLog} reports.
 *
 * <p>Runs as a {@link Behavior}, i.e. on the bot's main tick and only while the bot is running,
 * because it reads game data owned by that thread and clicks inside the game client.
 */
@Feature(name = "Orbital Sweeper Upgrader", description = "Upgrades the Trinity Trials Orbital Sweeper module with Quantum Prisms and optionally skips with Xyralith.")
public final class OrbitalSweeperUpgrader implements Behavior, Configurable<OrbitalSweeperConfig>, Installable, Listener {
    private static final String LOG_PREFIX = "OrbitalSweeperUpgrader: ";
    private static final long FIRST_CHECK_MS = 5_000L;
    /** Map id DarkBot reports while the game is not loaded, e.g. during a reload. */
    private static final int NO_MAP_ID = -1;
    private static final long STALL_TIMEOUT_MS = TimeUtils.MINUTE;
    private static final long STEP_DELAY_MS = 1_000L;
    /** Time the server has to answer: the module data after the tab was clicked, or a click. */
    private static final long VERIFY_MS = 10_000L;
    private static final long RETRY_PAUSE_MS = TimeUtils.MINUTE;
    /**
     * Failed cycles in a row before the feature stops retrying on a timer and takes the module
     * state as unknown; from then on, each resource gain or game reload brings a single try.
     */
    private static final int MAX_FAILED_CYCLES = 3;
    /** Windows other features work in: logout countdown, galaxy gate spinner, assembly, gate difficulty. */
    private static final List<String> BUSY_WINDOWS = List.of(
            "logout", "ggBuilder", "assembly", "trinitytrials_difficultyselect"
    );

    private final BotAPI bot;
    private final EventBrokerAPI events;
    private final SweeperWindow window;
    private final SweeperReader reader;
    private final SweeperSchedule schedule;
    private final SweeperGainLog gainLog;
    private final WindowGuard guard;
    private final WindowSession session;
    private final StartConditions startConditions;

    private final Timer cycleTimeout = Timer.get();
    private final Timer stepDelay = Timer.get();
    private final Timer verify = Timer.get();

    private OrbitalSweeperConfig config;
    private SweeperState state = SweeperState.IDLE;
    /** Address of the message the awaited one has to differ from. */
    private long awaitedAfter;
    /** Message seen at the previous step, to tell when no further message is on its way. */
    private long previousMessage;
    /**
     * Message the last click of the running cycle was based on; never clicked on twice. Upgrade
     * and Skip share one spot, so a second click on the same, by then outdated, message could hit
     * the other button. Cleared when a cycle starts, as the game may reuse the address of an old
     * message for a new one.
     */
    private long lastClicked;
    /** What the cycle found, logged together with the next check once the window is closed. */
    private String plannedReason = "";
    private int failedCycles;
    private boolean useXyralithBefore;
    private boolean wasRunning;
    /** Set while the feature is switched off, and when it is loaded, so that either checks at once. */
    private boolean switchedOff = true;
    /**
     * Gains that arrived while a cycle runs, kept until it has read the module; see
     * {@link #releaseGainsSince(long)}. Only filled during a cycle and emptied whenever one ends.
     */
    private final List<PendingGain> pendingGains = new ArrayList<>();
    private boolean collectingGains;
    /** Whether the tab was clicked a second time in the running cycle; see {@link #noModuleData()}. */
    private boolean tabClickedAgain;
    /**
     * Whether a Trinity Trials window opened by somebody else was already found open at the last
     * check; see {@link #windowBlocker()}.
     */
    private boolean leftOpenSeen;
    /** Whether that window was closed once already; it is not tried again until it is closed. */
    private boolean leftOpenClosed;

    public OrbitalSweeperUpgrader(final PluginAPI api) {
        GameScreenAPI screen = api.requireAPI(GameScreenAPI.class);
        GameFacade facade = new GameFacade(api);
        this.bot = api.requireAPI(BotAPI.class);
        this.events = api.requireAPI(EventBrokerAPI.class);
        this.window = new SweeperWindow(api, new FeatureMenu(api, facade));
        this.reader = new SweeperReader(api, facade, this::log);
        this.schedule = api.requireInstance(SweeperSchedule.class);
        this.gainLog = new SweeperGainLog(api, this::isEnabled, this::onPrisms, this::onXyralith, this::log);
        this.guard = new WindowGuard(screen, SweeperWindow.KEY, List.of(), BUSY_WINDOWS);
        this.session = new WindowSession(api, this, this.window::close, this::log);
        this.startConditions = new StartConditions(api, this.guard, this, this::log);
    }

    @Override
    public void setConfig(final ConfigSetting<OrbitalSweeperConfig> config) {
        this.config = config.getValue();
        this.useXyralithBefore = this.config.useXyralith;
    }

    /**
     * Called by the bot when the feature is loaded.
     */
    @Override
    public void install(final PluginAPI api) {
        this.events.registerListener(this.gainLog);
        this.events.registerListener(this);
    }

    /**
     * Called by the bot when the feature is unloaded; neither the listeners nor the window lock
     * may outlive it.
     */
    @Override
    public void uninstall() {
        this.events.unregisterListener(this.gainLog);
        this.events.unregisterListener(this);
        this.session.release();
    }

    /**
     * Called by the bot on every map change. Coming from {@link #NO_MAP_ID} means the game has
     * just been loaded again; a module that waits for that is checked shortly after.
     */
    @EventHandler
    public void onMapChange(final StarSystemAPI.MapChangeEvent event) {
        if (event.getPrevious().getId() == NO_MAP_ID && this.isEnabled() && this.schedule.waitsForReload()) {
            this.schedule.checkWithin(FIRST_CHECK_MS);
        }
    }

    /**
     * Runs on the bot's main tick while the bot is running and the ship is ready.
     */
    @Override
    public void onTickBehavior() {
        this.session.tick(this.state != SweeperState.IDLE);
        this.gainLog.tick();
        if (!this.isEnabled()) {
            this.stopQuietly();
            return;
        }
        if (!this.wasRunning) {
            this.wasRunning = true;
            this.keepPlanOrCheckSoon();
        }
        this.checkSoonIfSkippingWasEnabled();
        if (this.state == SweeperState.IDLE) {
            this.tickIdle();
        } else {
            this.tickCycle();
        }
    }

    /**
     * Runs instead of {@link #onTickBehavior()} while the bot is stopped or the game is not ready.
     * Only a stop by the user ends a running cycle, which is then repeated soon after the next
     * start; a game that is not ready for a moment just makes the cycle wait, and the stall
     * timeout ends it if that lasts.
     */
    @Override
    public void onStoppedBehavior() {
        this.session.tick(this.state != SweeperState.IDLE);
        this.gainLog.tick();
        if (!this.isEnabled()) {
            this.stopQuietly();
        } else if (!this.bot.isRunning()) {
            this.wasRunning = false;
            if (this.state != SweeperState.IDLE) {
                this.interrupt("bot was stopped");
            }
        }
    }

    private boolean isEnabled() {
        return this.config != null && this.config.enabled;
    }

    /**
     * Called when the bot is started. A check planned before it was stopped stays as it is, so
     * restarting the bot does not open the window each time; a check that is due by now, the
     * very first one, or the first one after the feature was switched on or loaded runs a few
     * seconds after the start.
     */
    private void keepPlanOrCheckSoon() {
        if (this.switchedOff || this.schedule.isDue()) {
            this.switchedOff = false;
            this.schedule.checkWithin(FIRST_CHECK_MS);
        }
    }

    private void tickIdle() {
        if (!this.session.isIdle() || !this.schedule.isDue()) {
            return;
        }
        if (this.startConditions.allow(this::windowBlocker)) {
            this.begin();
        }
    }

    private void tickCycle() {
        this.reader.noteLatest();
        if (this.startConditions.isUnsafe()) {
            this.interrupt("hero invalid or captcha present");
        } else if (this.cycleTimeout.isInactive()) {
            this.abort("no progress for too long in " + this.state);
        } else if (this.stepDelay.isInactive()) {
            this.stepDelay.activate(STEP_DELAY_MS);
            this.step();
        }
    }

    /**
     * Looked at only once a check is due and the common start conditions allow a cycle, as
     * finding the menu icon reads the game's menu.
     *
     * <p>A window that somebody else opened is left alone for a minute, so whoever uses it can
     * finish. If it is still open then, it is closed once under the window lock, and the cycle
     * opens it again itself, which puts it on top of any window opened in between.
     * @return why the Trinity Trials window cannot be used now, or empty if it can
     */
    private Optional<String> windowBlocker() {
        if (!this.window.isOpen()) {
            this.leftOpenSeen = false;
            this.leftOpenClosed = false;
            return this.window.isAvailable() ? Optional.empty() : this.retryInAMinute("Trinity Trials is not available");
        }
        if (!this.leftOpenSeen) {
            this.leftOpenSeen = true;
            return this.retryInAMinute("Trinity Trials window is already open, closing it if it still is in a minute");
        }
        if (this.leftOpenClosed) {
            return this.retryInAMinute("Trinity Trials window could not be closed");
        }
        this.closeLeftOpenWindow();
        return Optional.of("Trinity Trials window has been open for a minute, closing it");
    }

    private Optional<String> retryInAMinute(final String reason) {
        this.schedule.checkWithin(RETRY_PAUSE_MS);
        return Optional.of(reason + ", checking again every minute");
    }

    /**
     * Closes the window through {@link WindowSession}, which holds the window lock until it is
     * closed, so no other feature starts in between. The check stays due, so the cycle starts
     * as soon as the window is gone.
     */
    private void closeLeftOpenWindow() {
        this.leftOpenClosed = true;
        if (this.session.claim()) {
            this.session.leave();
        }
        this.schedule.checkWithin(0);
    }

    /**
     * Turning skipping on while an upgrade runs should not have to wait until it finishes. A change
     * made during a cycle is left for when the cycle has ended, as it may have decided already.
     */
    private void checkSoonIfSkippingWasEnabled() {
        if (this.state != SweeperState.IDLE) {
            return;
        }
        if (this.config.useXyralith && !this.useXyralithBefore) {
            this.schedule.checkWithin(0);
        }
        this.useXyralithBefore = this.config.useXyralith;
    }

    /**
     * Called by {@link SweeperGainLog} for every Quantum Prism line it recognizes.
     */
    private void onPrisms(final int amount, final long at) {
        this.receive(this::applyPrisms, amount, at);
    }

    /**
     * Called by {@link SweeperGainLog} for every Xyralith line it recognizes.
     */
    private void onXyralith(final int amount, final long at) {
        this.receive(this::applyXyralith, amount, at);
    }

    /**
     * Applies a gain now, or keeps it back while a cycle runs, as the state it would be applied to
     * may be about to change.
     */
    private void receive(final SweeperGainLog.Gain apply, final int amount, final long at) {
        if (this.collectingGains) {
            this.pendingGains.add(new PendingGain(apply, amount, at));
        } else {
            apply.received(amount, at);
        }
    }

    /**
     * Applies Quantum Prisms to the schedule, which compares them with the price last read, and logs the outcome.
     */
    private void applyPrisms(final int amount, final long at) {
        this.schedule.addPrisms(amount, at).ifPresent(this::log);
    }

    /**
     * Applies Xyralith to the schedule like {@link #applyPrisms(int, long)}; only while skipping
     * is enabled, as it is not spent otherwise.
     */
    private void applyXyralith(final int amount, final long at) {
        if (this.isEnabled() && this.config.useXyralith) {
            this.schedule.addXyralith(amount, at).ifPresent(this::log);
        }
    }

    /**
     * Applies the gains kept back during a cycle that arrived since the message it read, to the
     * state it planned with; the earlier ones are contained in that message already. A gain seen
     * in the same tick as the message cannot be told apart and is applied, which may count it
     * twice but never loses it.
     * @param readAt epoch milliseconds at which the message the cycle read was first seen
     */
    private void releaseGainsSince(final long readAt) {
        this.collectingGains = false;
        for (PendingGain gain : this.pendingGains) {
            if (gain.at >= readAt) {
                gain.apply.received(gain.amount, gain.at);
            }
        }
        this.pendingGains.clear();
    }

    /**
     * Applies all gains kept back during a cycle that ended without reading the module, to the
     * state from before it.
     */
    private void releaseAllGains() {
        this.releaseGainsSince(Long.MIN_VALUE);
    }

    private void begin() {
        if (this.session.claim()) {
            this.schedule.startCycle();
            this.window.startCycle();
            this.tabClickedAgain = false;
            this.lastClicked = 0;
            this.pendingGains.clear();
            this.collectingGains = true;
            this.reader.refresh();
            this.awaitedAfter = this.reader.messageAddress();
            this.cycleTimeout.activate(STALL_TIMEOUT_MS);
            this.guard.markBeneath();
            this.await(SweeperState.OPENING);
            this.log("cycle started");
        }
    }

    /**
     * Performs one step of the running cycle, provided nothing has opened on top of the window.
     */
    private void step() {
        Optional<String> cover = this.state == SweeperState.OPENING ? Optional.empty() : this.guard.coveredBy();
        if (cover.isPresent()) {
            this.leaveWindow();
            this.endCycle(cover.get() + " opened on top");
            this.retrySoon("window covered");
            return;
        }
        switch (this.state) {
            case OPENING: this.handleOpening(); break;
            case SHOWING_TAB: this.handleShowingTab(); break;
            case AWAIT_DATA: this.handleAwaitData(); break;
            case DECIDING: this.handleDeciding(); break;
            case AWAIT_UPGRADE: this.handleAwaitUpgrade(); break;
            case AWAIT_SKIP: this.handleAwaitSkip(); break;
            case CLOSING: this.handleClosing(); break;
            default: this.abort("unexpected state " + this.state);
        }
    }

    /**
     * Waits for the window to show up, which may take a while when the game creates it first;
     * the stall timeout bounds that wait.
     */
    private void handleOpening() {
        if (this.window.open()) {
            this.state = SweeperState.SHOWING_TAB;
        }
    }

    private void handleShowingTab() {
        if (this.window.showSweeperTab()) {
            this.await(SweeperState.AWAIT_DATA);
        }
    }

    private void handleAwaitData() {
        if (this.settledMessage().isPresent()) {
            this.state = SweeperState.DECIDING;
        } else if (this.verify.isInactive()) {
            this.noModuleData();
        }
    }

    /**
     * The module data only comes once the tab is shown, and a click on the tab is lost while the
     * window is still loading its content, so the tab is clicked once more before giving up.
     * Data that came but cannot be used is not worth another try.
     */
    private void noModuleData() {
        if (this.reader.messageAddress() != this.awaitedAfter) {
            this.giveUp("the module data could not be used");
        } else if (!this.tabClickedAgain) {
            this.tabClickedAgain = true;
            this.state = SweeperState.SHOWING_TAB;
        } else {
            this.abort("the game sent no module data after opening the window");
        }
    }

    /**
     * Upgrades or skips if the latest message allows it, otherwise plans the next check and
     * closes the window.
     */
    private void handleDeciding() {
        Optional<SweeperSnapshot> read = this.reader.read();
        if (read.isEmpty()) {
            this.giveUp("could not read the module state");
            return;
        }
        if (read.get().message() == this.lastClicked) {
            this.abort("no new module data since the last click");
            return;
        }
        SweeperSnapshot snapshot = read.get();
        if (snapshot.isBuilding() && this.config.useXyralith && this.schedule.canAfford()) {
            this.click(snapshot, this.window.clickSkip(), SweeperState.AWAIT_SKIP, "skipping");
        } else if (snapshot.awaitsUpgrade() && this.schedule.canAfford()) {
            this.click(snapshot, this.window.clickUpgrade(), SweeperState.AWAIT_UPGRADE, "upgrading");
        } else {
            this.closeThenWait(snapshot);
        }
    }

    /**
     * Records a click that was just attempted. If the window was not ready, nothing was
     * clicked and the decision is simply made again on the next step.
     *
     * <p>The module state only changes through messages from the server, each of which is a new
     * object in memory. A click is therefore based on one message and the next decision waits
     * for the message that confirms it; see {@link #lastClicked}.
     */
    private void click(final SweeperSnapshot snapshot,
                       final boolean clicked,
                       final SweeperState next,
                       final String action) {
        if (!clicked) {
            return;
        }
        this.lastClicked = snapshot.message();
        this.awaitedAfter = snapshot.message();
        this.log(action + " - " + snapshot.describe());
        this.await(next);
    }

    private void handleAwaitUpgrade() {
        Optional<SweeperSnapshot> confirmed = this.settledMessage().filter(SweeperSnapshot::isBuilding);
        if (confirmed.isPresent()) {
            this.log("upgrade to level " + (confirmed.get().level() + 1) + " started, ready ~"
                    + ScheduleTime.roundedUp(confirmed.get().endsAt()));
            this.confirmed();
        } else if (this.verify.isInactive()) {
            this.abort("upgrade was not confirmed by the game");
        }
    }

    private void handleAwaitSkip() {
        Optional<SweeperSnapshot> confirmed = this.settledMessage().filter(s -> !s.isBuilding());
        if (confirmed.isPresent()) {
            this.log("upgrade skipped, now at level " + confirmed.get().level());
            this.confirmed();
        } else if (this.verify.isInactive()) {
            this.abort("skip was not confirmed by the game");
        }
    }

    private void confirmed() {
        this.failedCycles = 0;
        this.cycleTimeout.activate(STALL_TIMEOUT_MS);
        this.state = SweeperState.DECIDING;
    }

    /**
     * Ends a cycle that went as planned; failures are only counted while they come in a row.
     */
    private void handleClosing() {
        if (this.window.close()) {
            this.failedCycles = 0;
            this.state = SweeperState.IDLE;
            this.log(this.plannedReason + " - next check " + this.schedule.describeNextCheck());
        }
    }

    /**
     * Returns the latest message once it is newer than {@link #awaitedAfter} and has not been
     * replaced since the previous step. Opening the window may bring more than one message in
     * quick succession; waiting for them to settle keeps decisions on the final one.
     */
    private Optional<SweeperSnapshot> settledMessage() {
        Optional<SweeperSnapshot> fresh = this.reader.read().filter(s -> s.message() != this.awaitedAfter);
        long message = fresh.map(SweeperSnapshot::message).orElse(0L);
        boolean settled = message != 0 && message == this.previousMessage;
        this.previousMessage = message;
        return settled ? fresh : Optional.empty();
    }

    private void await(final SweeperState next) {
        this.previousMessage = 0;
        this.verify.activate(VERIFY_MS);
        this.state = next;
    }

    /**
     * Plans the next check from the final state while the window is still open, which is the
     * only time the season end can be read, then closes the window.
     */
    private void closeThenWait(final SweeperSnapshot snapshot) {
        OptionalLong seasonEnd = snapshot.isMax() ? this.reader.msUntilSeasonEnd() : OptionalLong.empty();
        if (seasonEnd.isPresent()) {
            this.schedule.planSeasonEnd(snapshot, seasonEnd.getAsLong());
        } else {
            this.schedule.planAfter(snapshot);
        }
        this.releaseGainsSince(snapshot.receivedAt());
        this.plannedReason = snapshot.describe();
        this.state = SweeperState.CLOSING;
    }

    /**
     * Ends the running cycle because its outcome is unclear, closes the window and retries soon
     * with a fresh reading. After {@link #MAX_FAILED_CYCLES} failures in a row, counted until a
     * cycle succeeds, the module state is taken as unknown and each further failure only waits.
     */
    private void abort(final String reason) {
        this.leaveWindow();
        this.endCycle(reason);
        this.failedCycles++;
        if (this.failedCycles < MAX_FAILED_CYCLES) {
            this.retrySoon("attempt " + this.failedCycles + " of " + MAX_FAILED_CYCLES + " failed");
        } else {
            this.schedule.forgetState();
            this.log(this.failedCycles + " cycles failed in a row, module state unknown - next check "
                    + this.schedule.describeNextCheck());
        }
    }

    /**
     * Ends the running cycle on data that cannot be used, which another try a minute later would
     * not change, e.g. after a game update moved a field. The module state is taken as unknown.
     */
    private void giveUp(final String reason) {
        this.leaveWindow();
        this.endCycle(reason);
        this.schedule.forgetState();
        this.log("module state unknown - next check " + this.schedule.describeNextCheck());
    }

    /**
     * Ends the running cycle for a reason outside the feature, which does not count as a failure.
     * The check stays due, so a new cycle starts as soon as the start conditions allow it again.
     */
    private void interrupt(final String reason) {
        this.leaveWindow();
        this.endCycle(reason);
        this.schedule.checkWithin(0);
    }

    private void endCycle(final String reason) {
        this.log("cycle ended: " + reason);
        this.state = SweeperState.IDLE;
        this.releaseAllGains();
    }

    private void retrySoon(final String reason) {
        this.schedule.checkWithin(RETRY_PAUSE_MS);
        this.log(reason + " - next check " + this.schedule.describeNextCheck());
    }

    /**
     * Switched off: leave nothing open behind, and check soon once switched on again. This also
     * gives users a way to have resources the game log may not announce, e.g. bought ones, seen.
     */
    private void stopQuietly() {
        if (this.state != SweeperState.IDLE) {
            this.leaveWindow();
            this.state = SweeperState.IDLE;
            this.releaseAllGains();
        }
        this.wasRunning = false;
        this.switchedOff = true;
    }

    /**
     * Starts closing the window outside of a cycle; see {@link WindowSession}.
     */
    private void leaveWindow() {
        this.session.leave();
    }

    private void log(final String message) {
        System.out.println(LOG_PREFIX + message);
    }

    /** A gain kept back while a cycle runs. */
    private static final class PendingGain {
        private final SweeperGainLog.Gain apply;
        private final int amount;
        private final long at;

        private PendingGain(final SweeperGainLog.Gain apply, final int amount, final long at) {
            this.apply = apply;
            this.amount = amount;
            this.at = at;
        }
    }
}
