package dev.shared.do_gamer.module.simple_galaxy_gate.utils;

import java.util.List;

import dev.shared.do_gamer.module.simple_galaxy_gate.SimpleGalaxyGate;
import dev.shared.do_gamer.module.simple_galaxy_gate.config.Maps;
import dev.shared.do_gamer.module.simple_galaxy_gate.config.SimpleGalaxyGateConfig;
import dev.shared.do_gamer.utils.BackpageHelper.HangarChangeRequest;
import dev.shared.do_gamer.utils.BackpageHelper.HangarChangeState;
import dev.shared.utils.CaptchaBoxDetector;
import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.game.galaxy.GalaxyGate;
import eu.darkbot.api.game.galaxy.GalaxyInfo;
import eu.darkbot.api.game.galaxy.GateInfo;
import eu.darkbot.api.managers.GalaxySpinnerAPI;
import eu.darkbot.util.Timer;

public final class GateBuilder {
    public enum BuildState {
        NONE,
        PREPARE,
        BUILD,
        END,
        EXIT
    }

    private final SimpleGalaxyGate module;
    private final GalaxySpinnerAPI galaxyManager;

    private final Timer placeTimer = Timer.get(3_000L);
    private final Timer spinTimer = Timer.get();
    private final Timer moveShipTimer = Timer.get(30_000L);
    private final Timer globalTimer = Timer.get(60_000L);

    private int galaxyInfoFailCount = 0;
    private int shipSwitchAttempts = 0;
    private boolean switchingShip = false;
    // The switch request sent on the background thread, null when there is none to wait for
    private HangarChangeRequest shipSwitchRequest = null;
    // Why the ship switch is not done yet, for the log line when it fails
    private boolean shipSwitchRequestFailed = false;
    private String shipSwitchWait = "";
    private String shipSwitchError = "";
    private boolean shipOffsetPositive = true;
    private BuildState state = BuildState.NONE;

    public GateBuilder(SimpleGalaxyGate module, PluginAPI api) {
        this.module = module;
        this.galaxyManager = api.requireAPI(GalaxySpinnerAPI.class);
    }

    public boolean isBuildState() {
        return this.state == BuildState.BUILD;
    }

    public boolean isSwitchingShip() {
        return this.switchingShip;
    }

    public void reset() {
        this.state = BuildState.NONE;
        this.switchingShip = false;
        this.shipSwitchAttempts = 0;
        this.resetShipSwitchState();
        this.galaxyInfoFailCount = 0;
        this.spinTimer.disarm();
        this.placeTimer.disarm();
        this.moveShipTimer.disarm();
        this.globalTimer.disarm();
    }

    public boolean tick() {
        if (this.isBuildingUnavailable()) {
            return false;
        }

        GalaxyGate targetGate = Maps.resolveBuildGate(this.module.getConfig().gateId);
        if (targetGate == null) {
            return false; // Not buildable gate
        }

        if (this.handleGlobalTimeout() || this.spinTimer.isActive()) {
            return true; // In timeout period, skip building
        }

        if (this.state == BuildState.EXIT) {
            this.globalTimer.disarm(); // Reset global timer when exiting build state
            return false; // Finished building
        }

        if (this.state == BuildState.END) {
            this.handleShipSwitch(this.module.getConfig().builder.switchShip.shipForGate, BuildState.EXIT);
            return true; // Switch back to gate ship after building
        }

        if (this.handleInitialBuildState()) {
            return true;
        }

        Boolean updated = this.galaxyManager.updateGalaxyInfos(500);
        if (Boolean.FALSE.equals(updated)) {
            this.spinTimer.activate(1_000L);
            this.handleGalaxyInfoFetchFailure();
            return true;
        }

        GalaxyInfo info = this.galaxyManager.getGalaxyInfo();
        if (info == null) {
            this.spinTimer.activate(1_000L);
            this.handleGalaxyInfoFetchFailure();
            return true;
        }

        this.galaxyInfoFailCount = 0; // Reset fail count on success

        if (this.isGateBuiltOnMap(info, targetGate)) {
            this.handleBuiltGateState();
            return true;
        }

        GalaxyGate gateToPlace = this.findGateToPlace(info, targetGate);
        if (gateToPlace != null) {
            this.handleGatePlacement(gateToPlace);
            return true; // Placing gate
        }

        if (!this.canBuildGG(info)) {
            this.endBuilding();
            System.out.println("Cannot build gate due to insufficient resources, skipping building.");
            return true; // Cannot build gate due to resources
        }

        if (this.state == BuildState.PREPARE) {
            this.handleShipSwitch(this.module.getConfig().builder.switchShip.shipForBuild, BuildState.BUILD);
            return true; // Switch to build ship before starting to build
        }

        this.performGateSpinCycle(info, targetGate);
        return true;
    }

    /**
     * Performs the gate spinning cycle.
     */
    private void performGateSpinCycle(GalaxyInfo info, GalaxyGate targetGate) {
        double progress = this.getProgress(info, targetGate);
        SpinOption spinOption = this.getSpinOption(progress);
        long waitTime = (spinOption.waitMs * this.module.getConfig().builder.speed.multiplier);
        int currentMulti = info.getGateInfo(targetGate).getMultiplier();
        if (currentMulti >= 1 && currentMulti <= 5) {
            // Adjust known buggy values from the upstream API:
            // API may return 1..5 instead of the actual multiplier 2..6.
            currentMulti++;
        }
        boolean useMulti = (currentMulti >= this.module.getConfig().builder.useMultiAt);

        this.spinTimer.activate(waitTime);
        this.galaxyManager.spinGate(targetGate, useMulti, spinOption.spins, 10)
                .ifPresent(success -> this.globalTimer.disarm()); // Reset global timer on successful spin

        this.moveShipPeriodically(); // Move ship to avoid AFK
    }

    /**
     * Checks whether building is unavailable due to config or state.
     */
    private boolean isBuildingUnavailable() {
        return this.module.getConfig() == null
                || !this.module.getConfig().builder.enabled
                || !this.module.backpageHelper.isValid()
                || (StateStore.current() != StateStore.State.WAITING
                        && StateStore.current() != StateStore.State.BUILDING);
    }

    /**
     * Handles the initial NONE state before building starts.
     */
    private boolean handleInitialBuildState() {
        if (this.state == BuildState.NONE) {
            // Wait before start build (also helps to prevent the builder stuck)
            this.spinTimer.activate(5_000L);
            this.state = BuildState.PREPARE;
            return true;
        }
        return false;
    }

    /**
     * Handles switching to the gate ship if needed.
     */
    public boolean switchToGateShip() {
        if (this.module.getConfig() != null
                && this.module.getConfig().builder.enabled
                && this.module.getConfig().builder.switchShip.enabled
                && this.state != BuildState.EXIT) {
            if (this.spinTimer.isInactive()) {
                this.handleShipSwitch(this.module.getConfig().builder.switchShip.shipForGate, BuildState.EXIT);
            }
            return true; // In switching process, wait for next tick
        }
        return false; // No switching needed
    }

    /**
     * Handles ship switching for build states.
     */
    private void handleShipSwitch(String hangarId, BuildState successState) {
        // A ship switch re-creates the hero, and the client keeps a captcha (its boxes) on the
        // hero. Switched during a captcha, the boxes are gone while the server still waits for
        // them and keeps the ship from moving. Wait until the captcha is over.
        if (this.needsShipSwitch(hangarId) && CaptchaBoxDetector.hasCaptchaBoxes(this.module.entities)) {
            this.spinTimer.activate(1_000L);
            return;
        }

        if (this.switchToShip(hangarId)) {
            this.state = successState;
            this.spinTimer.activate(5_000L); // Wait after switching
            this.shipSwitchAttempts = 0; // Reset fail count on successful switch
            this.resetShipSwitchState();
            this.globalTimer.disarm(); // Reset global timer on successful switch
            return;
        }
        this.spinTimer.activate(3_000L); // Wait before retrying
        this.handleShipSwitchFailure(hangarId);
    }

    /**
     * Handles ship switch failure by incrementing attempt count
     * and refreshing the game if too many failures occur.
     */
    private void handleShipSwitchFailure(String hangarId) {
        this.shipSwitchAttempts++;
        if (this.shipSwitchAttempts > 10) {
            System.out.println("Failed to switch ship to " + shipName(hangarId) + " after 10 tries"
                    + this.shipSwitchReason() + ", refreshing the game...");
            this.module.bot.handleRefresh();
            this.shipSwitchAttempts = 0; // Reset fail count after refresh
            this.switchingShip = false; // Reset switching flag after refresh
            this.resetShipSwitchState();
            this.state = BuildState.PREPARE; // Retry switching to build ship after refresh
        }
    }

    /**
     * Returns why the ship switch is not done yet, as " (reason)", or "" if not known.
     */
    private String shipSwitchReason() {
        // After a refused request, the refusal is the reason even while the next request is out
        String reason = this.shipSwitchError.isEmpty() ? this.shipSwitchWait : this.shipSwitchError;
        return reason.isEmpty() ? "" : " (" + reason + ")";
    }

    private void resetShipSwitchState() {
        this.shipSwitchRequest = null;
        this.shipSwitchRequestFailed = false;
        this.shipSwitchWait = "";
        this.shipSwitchError = "";
    }

    /**
     * Returns the ship's name as the ship list shows it.
     */
    private static String shipName(String hangarId) {
        if (hangarId == null) {
            return "the selected ship";
        }
        String name = SimpleGalaxyGateConfig.BuilderSettings.ShipDropdown.getDisplayName(hangarId);
        return name.isEmpty() ? "the ship in hangar " + hangarId : name;
    }

    /**
     * Switches to the specified ship if enabled and ship is different.
     */
    private boolean switchToShip(String hangarId) {
        if (!this.module.getConfig().builder.switchShip.enabled) {
            return true; // No switching needed
        }

        if (SimpleGalaxyGateConfig.BuilderSettings.ShipDropdown.getShips().isEmpty() || hangarId == null) {
            this.shipSwitchWait = hangarId == null ? "no ship is selected for it in the settings"
                    : "the ship list is not loaded yet";
            return false; // No ship available to switch, wait for next update
        }

        int activeHangarId = this.module.backpageHelper.getActiveHangarId();
        if (activeHangarId == 0) {
            this.shipSwitchWait = "the hangar list is not loaded yet";
            this.module.setUpdateHangarData(true);
            return false; // Active hangar unknown, wait for hangar data
        }
        String currentHangar = String.valueOf(activeHangarId);
        if (this.waitForShipSwitchAnswer()) {
            return false; // The switch request is not answered yet
        }
        // After a failed request, ask again instead of waiting for a switch that won't come
        boolean waitingForSwitch = this.switchingShip && !this.shipSwitchRequestFailed;

        if (hangarId.equals(currentHangar)) {
            if (this.isActiveShip(hangarId)) {
                this.switchingShip = false;
                return true; // Already in the correct hangar and ship active
            }
            if (waitingForSwitch) {
                this.shipSwitchWait = "the hangar list shows " + shipName(hangarId)
                        + " as active, but the game still shows the old ship";
                return false; // Hangar matches but ship not active yet; still switching
            }
        } else if (waitingForSwitch) {
            this.shipSwitchWait = "the hangar list still shows " + shipName(currentHangar) + " as active";
            this.module.setUpdateHangarData(true);
            return false; // Still switching to some other hangar
        }

        if (this.isSwitchDoneButListOld(hangarId)) {
            this.switchingShip = true;
            this.shipSwitchWait = "the hangar list still shows " + shipName(currentHangar) + " as active";
            this.module.setUpdateHangarData(true);
            return false; // The game shows the new ship already; asking again would switch twice
        }
        if (!this.module.backpageHelper.canChangeHangar()) {
            this.shipSwitchWait = "waiting to send the switch request";
            return false; // At most one request every 12 seconds
        }
        this.requestShipSwitch(currentHangar, hangarId);
        return false;
    }

    /**
     * Asks the server to activate the hangar (sent on the background thread), and logs the switch.
     */
    private void requestShipSwitch(String currentHangar, String hangarId) {
        String action = this.shipSwitchRequestFailed ? "Asking again to switch ship" : "Switching ship";
        System.out.println(action + " from " + shipName(currentHangar) + " to " + shipName(hangarId));
        this.switchingShip = true;
        this.shipSwitchRequestFailed = false;
        this.shipSwitchRequest = this.module.backpageHelper.queueHangarChange(Integer.parseInt(hangarId));
        this.shipSwitchWait = "the switch request was not answered yet";
    }

    /**
     * Checks if the server accepted a switch to this hangar in the last minute and the game shows
     * its ship already: then only the hangar list is old. The switch reconnects the game, and the
     * module resets the builder meanwhile, so this is kept by the backpage helper.
     */
    private boolean isSwitchDoneButListOld(String hangarId) {
        return this.module.backpageHelper.wasHangarChangeAccepted(Integer.parseInt(hangarId), 60_000L)
                && this.isActiveShip(hangarId);
    }

    /**
     * Returns true while the switch request is not answered yet; once it is, notes whether it failed.
     */
    private boolean waitForShipSwitchAnswer() {
        if (this.shipSwitchRequest == null) {
            return false;
        }
        HangarChangeState state = this.shipSwitchRequest.getState();
        if (state == HangarChangeState.QUEUED) {
            return true;
        }
        this.shipSwitchRequestFailed = state == HangarChangeState.FAILED;
        if (this.shipSwitchRequestFailed) {
            String error = this.module.backpageHelper.getLastHangarChangeError();
            this.shipSwitchError = error.isEmpty() ? "the switch request failed" : error;
        } else {
            this.shipSwitchError = "";
        }
        this.shipSwitchRequest = null;
        return false;
    }

    /**
     * Checks if switching to the ship in the given hangar would change the ship
     * (switching is enabled and the hero is not on that ship yet).
     */
    private boolean needsShipSwitch(String hangarId) {
        if (!this.module.getConfig().builder.switchShip.enabled) {
            return false;
        }
        String currentHangar = String.valueOf(this.module.backpageHelper.getActiveHangarId());
        return !(currentHangar.equals(hangarId) && this.isActiveShip(hangarId));
    }

    /**
     * Checks if the specified hangar ID corresponds to the active ship.
     */
    private boolean isActiveShip(String hangarId) {
        String shipName = SimpleGalaxyGateConfig.BuilderSettings.ShipDropdown.getShipName(hangarId);
        if (shipName == null) {
            return false;
        }
        String shipType = this.module.hero.getShipType();
        return shipType.equals(shipName) || shipType.startsWith(shipName + "_design");
    }

    /**
     * Checks if the target gate (or ABG gates) is already built on the map.
     */
    private boolean isGateBuiltOnMap(GalaxyInfo info, GalaxyGate targetGate) {
        boolean needCompleted = (this.module
                .getConfig().builder.buildUntil == SimpleGalaxyGateConfig.BuilderSettings.BuildUntil.COMPLETED
                && this.state == BuildState.BUILD);

        if (targetGate == GalaxyGate.ALPHA) {
            return this.isAbgBuilt(info, needCompleted);
        }

        GateInfo gi = info.getGateInfo(targetGate);
        return gi.isOnMap() && (!needCompleted || gi.isCompleted());
    }

    /**
     * Checks if all ABG gates satisfy the build-until condition.
     */
    private boolean isAbgBuilt(GalaxyInfo info, boolean needCompleted) {
        GalaxyGate[] abgGates = { GalaxyGate.ALPHA, GalaxyGate.BETA, GalaxyGate.GAMMA };
        int onMapCount = 0;
        int completedCount = 0;
        for (GalaxyGate gate : abgGates) {
            GateInfo gi = info.getGateInfo(gate);
            if (gi.isOnMap()) {
                onMapCount++;
                if (gi.isCompleted()) {
                    completedCount++;
                }
            }
        }
        if (needCompleted) {
            return onMapCount == 3 && completedCount == 3;
        }
        return onMapCount == 3 || completedCount > 0;
    }

    /**
     * Checks if a gate is completed but not yet placed on the map.
     */
    private boolean isGateReadyToPlace(GalaxyInfo info, GalaxyGate gate) {
        return info.getGateInfo(gate).isCompleted() && !info.getGateInfo(gate).isOnMap();
    }

    /**
     * Finds which gate to place based on the configuration.
     */
    private GalaxyGate findGateToPlace(GalaxyInfo info, GalaxyGate targetGate) {
        // ABG gates
        if (targetGate == GalaxyGate.ALPHA) {
            for (GalaxyGate gate : new GalaxyGate[] { GalaxyGate.ALPHA, GalaxyGate.BETA, GalaxyGate.GAMMA }) {
                if (this.isGateReadyToPlace(info, gate)) {
                    return gate;
                }
            }
            return null;
        }

        // Regular gate
        if (this.isGateReadyToPlace(info, targetGate)) {
            return targetGate;
        }
        return null;
    }

    /**
     * Handles the case where the gate is already built.
     */
    private void handleBuiltGateState() {
        // If gate is built but not on map, refresh to update the state
        if (this.module.getMapForTravel() == null) {
            System.out.println("Gate was built and placed, but it's not displays on the map. Refresh the game...");
            this.module.bot.handleRefresh();
            this.reset();
            return;
        }

        // Gate already built
        this.endBuilding();
    }

    /**
     * Ends building. If the hero switches back to the gate ship, waits 5 s first,
     * so a captcha from the last spins reaches the map before the switch.
     */
    private void endBuilding() {
        this.state = BuildState.END;
        if (this.needsShipSwitch(this.module.getConfig().builder.switchShip.shipForGate)) {
            this.spinTimer.activate(5_000L);
        }
    }

    /**
     * Handles the placement of the Galaxy Gate.
     */
    private void handleGatePlacement(GalaxyGate gate) {
        if (this.placeTimer.isInactive()) {
            if (this.galaxyManager.placeGate(gate, 100)) {
                this.spinTimer.activate(5_000L);
            } else {
                this.placeTimer.activate(1_000L);
            }
        }
    }

    /**
     * Checks if can build the Galaxy Gate based on energy and uridium.
     */
    private boolean canBuildGG(GalaxyInfo info) {
        if (info.getFreeEnergy() > 0) {
            return true;
        }
        if (this.module.getConfig().builder.useExtraEnergyOnly) {
            return false;
        }
        if (info.getEnergyCost() > this.module.getConfig().builder.maxSpinCost) {
            return false;
        }
        return info.getUridium() >= this.module.getConfig().builder.minUriBalance;
    }

    /**
     * Gets the overall progress ratio for the target gate(s).
     */
    private double getProgress(GalaxyInfo info, GalaxyGate targetGate) {
        if (targetGate == GalaxyGate.ALPHA) {
            // For ABG, take the minimum progress among Alpha, Beta, Gamma
            double alphaProgress = this.calculateProgress(info, GalaxyGate.ALPHA);
            double betaProgress = this.calculateProgress(info, GalaxyGate.BETA);
            double gammaProgress = this.calculateProgress(info, GalaxyGate.GAMMA);
            return Math.min(alphaProgress, Math.min(betaProgress, gammaProgress));
        } else {
            // For other gates, just the target gate's progress
            return this.calculateProgress(info, targetGate);
        }
    }

    /**
     * Calculate the progress ratio for a specific gate.
     */
    private double calculateProgress(GalaxyInfo info, GalaxyGate gate) {
        return (double) info.getGateInfo(gate).getCurrentParts()
                / (double) info.getGateInfo(gate).getTotalParts();
    }

    /**
     * Determines the spin option (number of spins and wait time)
     * based on the current progress of the gate building.
     */
    private SpinOption getSpinOption(double progress) {
        // Define spin options in descending order of threshold
        List<SpinOption> options = List.of(
                new SpinOption(this.module.getConfig().builder.spins100, 100,
                        SimpleGalaxyGateConfig.BuilderSettings.WAIT_TIME_SPIN_100),
                new SpinOption(this.module.getConfig().builder.spins10, 10,
                        SimpleGalaxyGateConfig.BuilderSettings.WAIT_TIME_SPIN_10),
                new SpinOption(this.module.getConfig().builder.spins5, 5,
                        SimpleGalaxyGateConfig.BuilderSettings.WAIT_TIME_SPIN_5));

        return options.stream()
                .filter(option -> option.threshold > progress)
                .findFirst()
                .orElse(new SpinOption(0.0, 1, SimpleGalaxyGateConfig.BuilderSettings.WAIT_TIME_SPIN_1));
    }

    /**
     * Helper class to hold spin options based on progress thresholds.
     */
    private static final class SpinOption {
        private final double threshold;
        private final int spins;
        private final int waitMs;

        private SpinOption(double threshold, int spins, int waitMs) {
            this.threshold = threshold;
            this.spins = spins;
            this.waitMs = waitMs;
        }
    }

    /**
     * Moves the ship periodically to avoid AFK detection.
     * Works only in BUILD state and when building is in progress.
     */
    private void moveShipPeriodically() {
        if (this.moveShipTimer.isInactive()) {
            double targetX = this.module.hero.getX() + (this.shipOffsetPositive ? 100 : -100);
            this.module.movement.moveTo(targetX, this.module.hero.getY());
            this.shipOffsetPositive = !this.shipOffsetPositive;
            this.moveShipTimer.activate();
        }
    }

    /**
     * Handles failures in fetching galaxy info by counting consecutive failures
     * and refreshing the game if too many occur.
     */
    private void handleGalaxyInfoFetchFailure() {
        this.galaxyInfoFailCount++;
        if (this.galaxyInfoFailCount > 10) {
            System.out.println("Failed to fetch galaxy info for 10 consecutive times, refreshing the game...");
            this.module.bot.handleRefresh();
            this.galaxyInfoFailCount = 0;
        }
    }

    /**
     * Handles the global timeout by refreshing the game and resetting the state
     * if the builder has been active for too long without completing the build.
     */
    private boolean handleGlobalTimeout() {
        if (!this.globalTimer.isArmed()) {
            this.globalTimer.activate();
        } else if (this.globalTimer.isInactive()) {
            System.out.println("Global timeout reached, resetting builder state and refreshing the game...");
            this.module.bot.handleRefresh();
            this.reset();
            return true; // Indicate that a refresh occurred
        }
        return false;
    }
}
