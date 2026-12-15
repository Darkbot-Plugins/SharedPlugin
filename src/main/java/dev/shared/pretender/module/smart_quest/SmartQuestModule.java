package dev.shared.pretender.module.smart_quest;

import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;

import dev.shared.pretender.config.SmartQuestConfig;
import dev.shared.utils.CaptchaBoxDetector;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.config.types.BoxInfo;
import eu.darkbot.api.config.types.NpcInfo;
import eu.darkbot.api.extensions.Configurable;
import eu.darkbot.api.extensions.Feature;
import eu.darkbot.api.extensions.InstructionProvider;
import eu.darkbot.api.extensions.Module;
import eu.darkbot.api.game.entities.Portal;
import eu.darkbot.api.game.other.EntityInfo;
import eu.darkbot.api.game.other.GameMap;
import eu.darkbot.api.game.other.Location;
import eu.darkbot.api.managers.ConfigAPI;
import eu.darkbot.api.managers.EntitiesAPI;
import eu.darkbot.api.managers.HeroAPI;
import eu.darkbot.api.managers.MovementAPI;
import eu.darkbot.api.managers.QuestAPI;
import eu.darkbot.api.managers.StarSystemAPI;
import eu.darkbot.shared.modules.CollectorModule;
import eu.darkbot.shared.modules.LootModule;
import eu.darkbot.shared.utils.MapTraveler;
import eu.darkbot.shared.utils.SafetyFinder;
import eu.darkbot.util.Timer;

@Feature(
        name = "Smart Quest Runner",
        description = "Reads the active quest requirement tree via QuestAPI, follows step order, and safely completes PvE objectives."
)
public final class SmartQuestModule implements Module, Configurable<SmartQuestConfig>, InstructionProvider {

    private static final int TEMP_TARGET_PRIORITY = -50;
    private static final long NO_QUEST_DEBOUNCE_MS = 30_000L;
    private static final long SWITCH_LOG_COOLDOWN_MS = 30_000L;
    private static final long TRAVEL_TIMEOUT_MS = 180_000L;
    private static final long STEP_STUCK_TIMEOUT_MS = 300_000L;

    private final HeroAPI hero;
    private final QuestAPI questApi;
    private final StarSystemAPI starSystem;
    private final ConfigAPI configApi;
    private final MovementAPI movement;
    private final EntitiesAPI entities;
    private final SafetyFinder safety;
    private final MapTraveler traveler;
    private final LootModule lootModule;
    private final CollectorModule collectorModule;
    private final ConfigSetting<Integer> workingMapSetting;
    private final ConfigSetting<Map<String, NpcInfo>> npcInfosSetting;
    private final ConfigSetting<Map<String, BoxInfo>> boxInfosSetting;

    private final MapNpcCatalog catalog;
    private final QuestTreeParser parser;
    private final Timer recheckTimer = Timer.get();
    private final Timer noQuestDebounceTimer = Timer.get();
    private final Timer switchLogCooldown = Timer.get();
    private final Timer stepWatchdog = Timer.get();

    private final Map<NpcInfo, NpcBackup> modifiedNpcs = new IdentityHashMap<>();
    private final Map<BoxInfo, BoxBackup> modifiedBoxes = new IdentityHashMap<>();

    private SmartQuestConfig config = new SmartQuestConfig();
    private Integer savedWorkingMap = null;
    private String activeStepSignature = null;
    private QuestPlan currentPlan = null;
    private int lastQuestId = -1;
    private int lastAnalyzedMapId = Integer.MIN_VALUE;
    private String statusText = "Smart Quest: Initializing";

    private String watchdogSignature = null;
    private double watchdogProgress = Double.NaN;
    private boolean watchdogTraveling = false;
    private String timedOutStepSignature = null;
    private String lastLoggedSwitchProfile = null;

    public SmartQuestModule(final PluginAPI api) {
        this.hero = api.requireAPI(HeroAPI.class);
        this.questApi = api.requireAPI(QuestAPI.class);
        this.starSystem = api.requireAPI(StarSystemAPI.class);
        this.configApi = api.requireAPI(ConfigAPI.class);
        this.movement = api.requireAPI(MovementAPI.class);
        this.entities = api.requireAPI(EntitiesAPI.class);
        this.safety = api.requireInstance(SafetyFinder.class);
        this.traveler = api.requireInstance(MapTraveler.class);
        this.lootModule = api.requireInstance(LootModule.class);
        this.collectorModule = api.requireInstance(CollectorModule.class);
        this.workingMapSetting = this.configApi.requireConfig("general.working_map");
        this.npcInfosSetting = this.configApi.requireConfig("loot.npc_infos");
        this.boxInfosSetting = this.configApi.requireConfig("collect.box_infos");
        this.catalog = new MapNpcCatalog(this.configApi, this.starSystem, this.entities);
        this.parser = new QuestTreeParser(this.catalog);
    }

    @Override
    public void setConfig(final ConfigSetting<SmartQuestConfig> setting) {
        this.config = setting != null ? setting.getValue() : null;
        if (this.config == null) {
            this.restoreTemporaryOverrides();
        }
    }

    @Override
    public String instructions() {
        return "Recommended settings:\n"
                + "- Keep the target quest visible in the in-game quest tracker.\n"
                + "- Use Custom NPC / Box maps to add any new event NPCs or boxes without recompiling.\n"
                + "- Set Fallback Profile to return to farming once no active quests remain.";
    }

    @Override
    public boolean canRefresh() {
        return this.lootModule.canRefresh() && this.collectorModule.isNotWaiting();
    }

    @Override
    public String getStatus() {
        return this.statusText;
    }

    @Override
    public String getStoppedStatus() {
        return null;
    }

    @Override
    public void onTickStopped() {
        this.restoreTemporaryOverrides();
        this.resetWatchdog();
        this.noQuestDebounceTimer.disarm();
    }

    @Override
    public void onTickModule() {
        if (this.config == null || this.config.other == null || this.config.safety == null) {
            this.restoreTemporaryOverrides();
            return;
        }
        if (CaptchaBoxDetector.hasCaptchaBoxes(this.entities)) {
            this.restoreTemporaryOverrides();
            this.statusText = "Smart Quest: Captcha detected";
            return;
        }
        if (this.shouldReanalyze()) {
            this.analyzeActiveQuest();
            this.recheckTimer.activate(Math.max(2, this.config.other.recheckSeconds) * 1000L);
        }
        if (this.lastQuestId == -1) {
            this.handleNoActiveQuest();
            return;
        }
        this.noQuestDebounceTimer.disarm();
        this.lastLoggedSwitchProfile = null;

        if (this.currentPlan == null || !this.currentPlan.hasActionableStep()) {
            String reason = this.currentPlan != null && this.currentPlan.getSkipReason() != null
                    ? this.currentPlan.getSkipReason()
                    : "Leading objective is not actionable";
            this.handleBlockedStep(reason);
            return;
        }
        QuestStep step = this.currentPlan.getCurrentStep().orElse(null);
        if (step == null) {
            this.handleBlockedStep("Leading objective is not actionable");
            return;
        }
        String sig = this.buildStepSignature(step);
        if (Double.compare(step.getProgress(), this.watchdogProgress) != 0) {
            this.timedOutStepSignature = null;
        }
        if (sig.equals(this.timedOutStepSignature)) {
            this.handleBlockedStep("Step timed out: " + step.toStatusString());
            return;
        }
        if (step.getActionType() == QuestActionType.JUMP_PORTAL) {
            this.runJumpPortalStep(step, sig);
            return;
        }
        TravelState travelState = this.handleTravel(step);
        if (travelState == TravelState.UNRESOLVABLE) {
            this.handleBlockedStep("Unreachable map: " + step.getMapShortName());
            return;
        }
        if (travelState == TravelState.TRAVELING) {
            if (this.checkWatchdogExpired(sig, step.getProgress(), true)) {
                this.timedOutStepSignature = sig;
                this.handleBlockedStep("Travel timeout to " + step.getMapShortName());
            }
            return;
        }
        if (this.checkWatchdogExpired(sig, step.getProgress(), false)) {
            this.timedOutStepSignature = sig;
            this.handleBlockedStep("Step timeout (no progress): " + step.toStatusString());
            return;
        }
        this.statusText = String.format("Smart Quest [%s] #%d: %s",
                this.shortTitle(this.currentPlan.getTitle()), step.getOrderIndex(), step.toStatusString());
        this.executeStep(step, sig);
    }

    private boolean shouldReanalyze() {
        if (this.currentPlan == null || this.recheckTimer.isInactive()) {
            return true;
        }
        GameMap currentMap = this.hero.getMap();
        int currentMapId = currentMap != null ? currentMap.getId() : Integer.MIN_VALUE;
        if (currentMapId != this.lastAnalyzedMapId) {
            return true;
        }
        QuestAPI.Quest active = this.resolveActiveQuest();
        int activeId = active != null ? active.getId() : -1;
        return activeId != this.lastQuestId || (active != null && active.isCompleted());
    }

    private QuestAPI.Quest resolveActiveQuest() {
        QuestAPI.Quest quest = this.questApi.getDisplayedQuest();
        if (quest == null || quest.isCompleted()) {
            quest = this.questApi.getSelectedQuest();
        }
        return (quest == null || quest.isCompleted()) ? null : quest;
    }

    private void analyzeActiveQuest() {
        GameMap currentMap = this.hero.getMap();
        this.lastAnalyzedMapId = currentMap != null ? currentMap.getId() : Integer.MIN_VALUE;
        String currentMapShort = currentMap != null ? currentMap.getShortName() : null;

        QuestAPI.Quest quest = this.resolveActiveQuest();
        if (quest == null) {
            this.currentPlan = null;
            this.lastQuestId = -1;
            this.resetWatchdog();
            return;
        }
        if (quest.getId() != this.lastQuestId) {
            this.resetWatchdog();
        }
        this.lastQuestId = quest.getId();
        EntityInfo.Faction faction = this.getHeroFaction();
        this.currentPlan = this.parser.parse(quest, faction, currentMapShort, this.config);
    }

    private TravelState handleTravel(final QuestStep step) {
        String mapName = step.getMapShortName();
        if (mapName == null || mapName.isEmpty()) {
            return TravelState.ON_TARGET;
        }
        Optional<GameMap> targetOpt = this.starSystem.findMap(mapName);
        if (targetOpt.isEmpty() || !this.starSystem.isAccessible(targetOpt.get())) {
            return TravelState.UNRESOLVABLE;
        }
        GameMap target = targetOpt.get();
        if (this.hero.getMap() != null && this.hero.getMap().getId() == target.getId()) {
            return TravelState.ON_TARGET;
        }
        this.setWorkingMapTemporarily(target.getId());
        this.statusText = "Smart Quest: Traveling to " + target.getShortName();
        this.traveler.setTarget(target);
        this.traveler.tick();
        return TravelState.TRAVELING;
    }

    private void runJumpPortalStep(final QuestStep step, final String sig) {
        if (!sig.equals(this.activeStepSignature)) {
            this.restoreTemporaryOverrides();
            this.activeStepSignature = sig;
        }
        String targetMapName = step.getMapShortName();
        if (targetMapName != null && !targetMapName.isEmpty()) {
            this.runTargetedJump(step, sig, targetMapName);
            return;
        }
        if (this.checkWatchdogExpired(sig, step.getProgress(), false)) {
            this.timedOutStepSignature = sig;
            this.handleBlockedStep("Jump timeout: " + step.toStatusString());
            return;
        }
        this.statusText = String.format("Smart Quest [%s] #%d: %s",
                this.shortTitle(this.currentPlan.getTitle()), step.getOrderIndex(), step.toStatusString());
        this.jumpClosestSafePortal();
    }

    private void runTargetedJump(final QuestStep step, final String sig, final String targetMapName) {
        Optional<GameMap> targetOpt = this.starSystem.findMap(targetMapName);
        if (targetOpt.isEmpty() || !this.starSystem.isAccessible(targetOpt.get())) {
            this.handleBlockedStep("Unreachable jump destination: " + targetMapName);
            return;
        }
        GameMap target = targetOpt.get();
        if (this.hero.getMap() != null && this.hero.getMap().getId() == target.getId()) {
            if (this.checkWatchdogExpired(sig, step.getProgress(), false)) {
                this.timedOutStepSignature = sig;
                this.handleBlockedStep("Jump step waiting on target map " + targetMapName);
                return;
            }
            this.statusText = "Smart Quest: Arrived on " + target.getShortName();
            this.roamSafely();
            return;
        }
        if (this.checkWatchdogExpired(sig, step.getProgress(), true)) {
            this.timedOutStepSignature = sig;
            this.handleBlockedStep("Travel timeout to " + targetMapName);
            return;
        }
        EntityInfo.Faction faction = this.getHeroFaction();
        Portal directPortal = this.entities.getPortals().stream()
                .filter(p -> p != null
                        && p.getTargetMap().map(m -> m.getId() == target.getId()).orElse(false)
                        && this.isPortalDestinationSafe(p, faction))
                .min(Comparator.comparingDouble(this.hero::distanceTo))
                .orElse(null);
        if (directPortal != null) {
            this.statusText = "Smart Quest: Jumping to " + target.getShortName();
            this.moveAndJump(directPortal);
        } else {
            this.statusText = "Smart Quest: Routing to " + target.getShortName();
            this.traveler.setTarget(target);
            this.traveler.tick();
        }
    }

    private void executeStep(final QuestStep step, final String sig) {
        if (!sig.equals(this.activeStepSignature)) {
            this.restoreTemporaryOverrides();
            this.activeStepSignature = sig;
            this.applyOverridesForStep(step);
        }
        switch (step.getActionType()) {
            case KILL_NPC:
            case DAMAGE_NPC:
                if (!step.isAvoidDeath() || this.safety.tick()) {
                    this.lootModule.onTickModule();
                }
                break;
            case COLLECT_BOX:
                if (!step.isAvoidDeath() || this.safety.tick()) {
                    this.collectorModule.onTickModule();
                }
                break;
            case MOVE_COORDINATES:
                this.moveToCoordinates(step);
                break;
            case VISIT_MAP:
            case TRAVEL_DISTANCE:
            case WAIT_TIMER:
                this.roamSafely();
                break;
            default:
                this.handleBlockedStep("Unsupported step: " + step.getActionType());
                break;
        }
    }

    private void moveToCoordinates(final QuestStep step) {
        if (!this.safety.tick()) {
            return;
        }
        this.hero.setRoamMode();
        Location dest = Location.of(step.getTargetX(), step.getTargetY());
        if (this.hero.distanceTo(dest) > this.config.other.coordinateTolerance) {
            if (!this.movement.isMoving() || this.movement.getDestination().distanceTo(dest) > 150) {
                this.movement.moveTo(dest);
            }
        }
    }

    private void jumpClosestSafePortal() {
        if (!this.safety.tick()) {
            return;
        }
        EntityInfo.Faction faction = this.getHeroFaction();
        Portal safePortal = this.entities.getPortals().stream()
                .filter(p -> this.isPortalDestinationSafe(p, faction))
                .min(Comparator.comparingDouble(this.hero::distanceTo))
                .orElse(null);
        if (safePortal == null) {
            this.handleBlockedStep("No safe portal available");
            return;
        }
        this.moveAndJump(safePortal);
    }

    private void moveAndJump(final Portal portal) {
        if (!this.safety.tick()) {
            return;
        }
        if (this.hero.distanceTo(portal) > 200) {
            this.movement.moveTo(portal);
        } else {
            this.movement.jumpPortal(portal);
        }
    }

    private boolean isPortalDestinationSafe(final Portal portal, final EntityInfo.Faction faction) {
        if (portal == null) {
            return false;
        }
        Optional<GameMap> targetOpt = portal.getTargetMap();
        if (targetOpt.isEmpty()) {
            return !this.config.safety.safePveOnly;
        }
        GameMap target = targetOpt.get();
        if (target.isGG() || !this.starSystem.isAccessible(target)) {
            return false;
        }
        return this.catalog.checkMapSafety(
                target.getShortName(),
                faction,
                this.config.safety.safePveOnly,
                this.config.safety.allowPirateMaps,
                this.config.safety.allowBlMaps
        ).isEmpty();
    }

    private void roamSafely() {
        if (!this.safety.tick()) {
            return;
        }
        this.hero.setRoamMode();
        if (!this.movement.isMoving()) {
            this.movement.moveRandom();
        }
    }

    private void applyOverridesForStep(final QuestStep step) {
        if (step.getMapShortName() != null) {
            this.starSystem.findMap(step.getMapShortName())
                    .ifPresent(m -> this.setWorkingMapTemporarily(m.getId()));
        }
        if ((step.getActionType() == QuestActionType.KILL_NPC
                || step.getActionType() == QuestActionType.DAMAGE_NPC)
                && step.getTargetName() != null) {
            this.applyTemporaryNpcOverride(step.getTargetName());
        } else if (step.getActionType() == QuestActionType.COLLECT_BOX && step.getTargetName() != null) {
            this.applyTemporaryBoxOverride(step.getTargetName());
        }
    }

    private void applyTemporaryNpcOverride(final String npcName) {
        Map<String, NpcInfo> existingMap = this.npcInfosSetting.getValue();
        boolean existedBefore = existingMap != null && existingMap.containsKey(npcName);
        NpcInfo info = this.configApi.getLegacy().getOrCreateNpcInfo(npcName);
        this.modifiedNpcs.putIfAbsent(info, new NpcBackup(npcName, info, existedBefore));
        info.setShouldKill(true);
        info.setPriority(TEMP_TARGET_PRIORITY);
    }

    private void applyTemporaryBoxOverride(final String boxType) {
        Map<String, BoxInfo> existingMap = this.boxInfosSetting.getValue();
        boolean existedBefore = existingMap != null && existingMap.containsKey(boxType);
        BoxInfo info = this.configApi.getLegacy().getOrCreateBoxInfo(boxType);
        this.modifiedBoxes.putIfAbsent(info, new BoxBackup(boxType, info, existedBefore));
        info.setShouldCollect(true);
        info.setPriority(TEMP_TARGET_PRIORITY);
    }

    private void setWorkingMapTemporarily(final int mapId) {
        if (this.savedWorkingMap == null) {
            this.savedWorkingMap = this.workingMapSetting.getValue();
        }
        if (!Integer.valueOf(mapId).equals(this.workingMapSetting.getValue())) {
            this.workingMapSetting.setValue(mapId);
        }
    }

    private void restoreTemporaryOverrides() {
        Map<String, NpcInfo> npcMap = this.npcInfosSetting.getValue();
        for (Map.Entry<NpcInfo, NpcBackup> entry : this.modifiedNpcs.entrySet()) {
            NpcInfo info = entry.getKey();
            NpcBackup backup = entry.getValue();
            info.setShouldKill(backup.shouldKill);
            info.setPriority(backup.priority);
            if (!backup.existedBefore && npcMap != null) {
                npcMap.remove(backup.key);
            }
        }
        this.modifiedNpcs.clear();

        Map<String, BoxInfo> boxMap = this.boxInfosSetting.getValue();
        for (Map.Entry<BoxInfo, BoxBackup> entry : this.modifiedBoxes.entrySet()) {
            BoxInfo info = entry.getKey();
            BoxBackup backup = entry.getValue();
            info.setShouldCollect(backup.collect);
            info.setPriority(backup.priority);
            if (!backup.existedBefore && boxMap != null) {
                boxMap.remove(backup.key);
            }
        }
        this.modifiedBoxes.clear();

        if (this.savedWorkingMap != null) {
            this.workingMapSetting.setValue(this.savedWorkingMap);
        }
        this.savedWorkingMap = null;
        this.activeStepSignature = null;
    }

    private void handleNoActiveQuest() {
        this.restoreTemporaryOverrides();
        this.statusText = "Smart Quest: No active quest";
        if (!this.noQuestDebounceTimer.isArmed()) {
            this.noQuestDebounceTimer.activate(NO_QUEST_DEBOUNCE_MS);
        }
        if (this.noQuestDebounceTimer.isInactive()) {
            this.trySwitchToFallbackProfile();
        } else if (this.safety.tick()) {
            this.hero.setRoamMode();
        }
    }

    private void handleBlockedStep(final String reason) {
        this.restoreTemporaryOverrides();
        this.statusText = "Smart Quest: " + reason;
        if (this.safety.tick()) {
            this.hero.setRoamMode();
        }
    }

    private void trySwitchToFallbackProfile() {
        String fallback = this.config.other.fallbackProfile;
        if (this.config.other.switchWhenDone
                && fallback != null
                && !fallback.trim().isEmpty()
                && !fallback.equals(this.configApi.getCurrentProfile())
                && this.configApi.getConfigProfiles().contains(fallback)) {
            if (!fallback.equals(this.lastLoggedSwitchProfile) || this.switchLogCooldown.isInactive()) {
                System.out.println("SmartQuestModule: Switching to fallback profile " + fallback + " (No active quest)");
                this.lastLoggedSwitchProfile = fallback;
                this.switchLogCooldown.activate(SWITCH_LOG_COOLDOWN_MS);
            }
            this.configApi.setConfigProfile(fallback);
        } else if (this.safety.tick()) {
            this.hero.setRoamMode();
        }
    }

    private boolean checkWatchdogExpired(
            final String sig,
            final double progress,
            final boolean traveling
    ) {
        boolean arrivedOnTarget = this.watchdogTraveling && !traveling;
        boolean stepChanged = !sig.equals(this.watchdogSignature);
        boolean progressChanged = Double.compare(progress, this.watchdogProgress) != 0;
        if (stepChanged || progressChanged || arrivedOnTarget || !this.stepWatchdog.isArmed()) {
            this.watchdogSignature = sig;
            this.watchdogProgress = progress;
            this.watchdogTraveling = traveling;
            if (stepChanged || progressChanged) {
                this.timedOutStepSignature = null;
            }
            this.stepWatchdog.activate(traveling ? TRAVEL_TIMEOUT_MS : STEP_STUCK_TIMEOUT_MS);
            return false;
        }
        return this.stepWatchdog.isInactive();
    }

    private void resetWatchdog() {
        this.stepWatchdog.disarm();
        this.watchdogSignature = null;
        this.watchdogProgress = Double.NaN;
        this.watchdogTraveling = false;
        this.timedOutStepSignature = null;
    }

    private String buildStepSignature(final QuestStep step) {
        return this.lastQuestId + ":" + step.getOrderIndex() + ":"
                + step.getActionType() + ":" + step.getTargetName() + ":" + step.getMapShortName();
    }

    private EntityInfo.Faction getHeroFaction() {
        return this.hero.getEntityInfo() != null
                ? this.hero.getEntityInfo().getFaction()
                : EntityInfo.Faction.MMO;
    }

    private String shortTitle(final String title) {
        if (title == null || title.isEmpty()) {
            return "Quest";
        }
        return title.length() > 24 ? title.substring(0, 21) + "..." : title;
    }

    private enum TravelState {
        ON_TARGET,
        TRAVELING,
        UNRESOLVABLE
    }

    private static final class NpcBackup {
        final String key;
        final boolean shouldKill;
        final int priority;
        final boolean existedBefore;

        NpcBackup(final String key, final NpcInfo info, final boolean existedBefore) {
            this.key = key;
            this.shouldKill = info.getShouldKill();
            this.priority = info.getPriority();
            this.existedBefore = existedBefore;
        }
    }

    private static final class BoxBackup {
        final String key;
        final boolean collect;
        final int priority;
        final boolean existedBefore;

        BoxBackup(final String key, final BoxInfo info, final boolean existedBefore) {
            this.key = key;
            this.collect = info.shouldCollect();
            this.priority = info.getPriority();
            this.existedBefore = existedBefore;
        }
    }
}
