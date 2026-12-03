package dev.shared.pretender.module.smart_quest;

import java.util.Comparator;
import java.util.HashMap;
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

    private final MapNpcCatalog catalog;
    private final QuestTreeParser parser;
    private final Timer recheckTimer = Timer.get();
    private final Map<String, NpcBackup> modifiedNpcs = new HashMap<>();
    private final Map<String, BoxBackup> modifiedBoxes = new HashMap<>();

    private SmartQuestConfig config = new SmartQuestConfig();
    private Integer savedWorkingMap = null;
    private Integer appliedWorkingMap = null;
    private String activeStepSignature = null;
    private QuestPlan currentPlan = null;
    private int lastQuestId = -1;
    private String statusText = "Smart Quest: Initializing";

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
        this.catalog = new MapNpcCatalog(this.configApi, this.starSystem, this.entities);
        this.parser = new QuestTreeParser(this.catalog);
    }

    @Override
    public void setConfig(final ConfigSetting<SmartQuestConfig> setting) {
        this.config = setting != null ? setting.getValue() : null;
    }

    @Override
    public String instructions() {
        return "Recommended settings:\n"
                + "- Keep the target quest visible in the in-game quest tracker.\n"
                + "- Use Custom NPC / Box maps to add any new event NPCs or boxes without recompiling.\n"
                + "- Set Fallback Profile to return to farming once safe PvE quests are done.";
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
    }

    @Override
    public void onTickModule() {
        if (this.config == null || this.config.other == null || this.config.safety == null) {
            return;
        }
        if (CaptchaBoxDetector.hasCaptchaBoxes(this.entities)) {
            this.statusText = "Smart Quest: Captcha detected";
            return;
        }
        if (this.shouldReanalyze()) {
            this.analyzeActiveQuest();
            this.recheckTimer.activate(Math.max(2, this.config.other.recheckSeconds) * 1000L);
        }
        if (this.currentPlan == null || !this.currentPlan.hasActionableStep()) {
            this.handleNoActionableQuest(null);
            return;
        }
        QuestStep step = this.currentPlan.getCurrentStep().orElse(null);
        if (step == null) {
            this.handleNoActionableQuest(null);
            return;
        }
        TravelState travelState = this.handleTravel(step);
        if (travelState == TravelState.TRAVELING) {
            return;
        }
        if (travelState == TravelState.UNRESOLVABLE) {
            this.handleNoActionableQuest("Unresolvable map: " + step.getMapShortName());
            return;
        }
        this.statusText = String.format("Smart Quest [%s] #%d: %s",
                this.shortTitle(this.currentPlan.getTitle()), step.getOrderIndex(), step.toStatusString());
        this.executeStep(step);
    }

    private boolean shouldReanalyze() {
        if (this.currentPlan == null || this.recheckTimer.isInactive()) {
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
        QuestAPI.Quest quest = this.resolveActiveQuest();
        if (quest == null) {
            this.currentPlan = null;
            this.lastQuestId = -1;
            return;
        }
        this.lastQuestId = quest.getId();
        EntityInfo.Faction faction = this.getHeroFaction();
        this.currentPlan = this.parser.parse(quest, faction, this.config);
    }

    private TravelState handleTravel(final QuestStep step) {
        String mapName = step.getMapShortName();
        if (mapName == null || mapName.isEmpty()) {
            return TravelState.ON_TARGET;
        }
        Optional<GameMap> targetOpt = this.starSystem.findMap(mapName);
        if (targetOpt.isEmpty()) {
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

    private void executeStep(final QuestStep step) {
        String sig = step.getActionType() + ":" + step.getTargetName() + ":" + step.getMapShortName();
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
            case JUMP_PORTAL:
                this.jumpSafePortal();
                break;
            case VISIT_MAP:
            case TRAVEL_DISTANCE:
            case WAIT_TIMER:
                this.roamSafely();
                break;
            default:
                this.handleNoActionableQuest(null);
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

    private void jumpSafePortal() {
        if (!this.safety.tick()) {
            return;
        }
        EntityInfo.Faction faction = this.getHeroFaction();
        Portal safePortal = this.entities.getPortals().stream()
                .filter(p -> this.isPortalDestinationSafe(p, faction))
                .min(Comparator.comparingDouble(this.hero::distanceTo))
                .orElse(null);
        if (safePortal == null) {
            this.handleNoActionableQuest("No safe portal available");
            return;
        }
        if (this.hero.distanceTo(safePortal) > 200) {
            this.movement.moveTo(safePortal);
        } else {
            this.movement.jumpPortal(safePortal);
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
        if (target.isGG()) {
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
            NpcInfo info = this.configApi.getLegacy().getOrCreateNpcInfo(step.getTargetName());
            this.modifiedNpcs.putIfAbsent(step.getTargetName(), new NpcBackup(info));
            info.setShouldKill(true);
            info.setPriority(TEMP_TARGET_PRIORITY);
        } else if (step.getActionType() == QuestActionType.COLLECT_BOX && step.getTargetName() != null) {
            BoxInfo info = this.configApi.getLegacy().getOrCreateBoxInfo(step.getTargetName());
            this.modifiedBoxes.putIfAbsent(step.getTargetName(), new BoxBackup(info));
            info.setShouldCollect(true);
            info.setPriority(TEMP_TARGET_PRIORITY);
        }
    }

    private void setWorkingMapTemporarily(final int mapId) {
        if (this.savedWorkingMap == null) {
            this.savedWorkingMap = this.workingMapSetting.getValue();
        }
        if (!Integer.valueOf(mapId).equals(this.workingMapSetting.getValue())) {
            this.workingMapSetting.setValue(mapId);
            this.appliedWorkingMap = mapId;
        }
    }

    private void restoreTemporaryOverrides() {
        for (Map.Entry<String, NpcBackup> entry : this.modifiedNpcs.entrySet()) {
            NpcInfo info = this.configApi.getLegacy().getOrCreateNpcInfo(entry.getKey());
            if (info.getPriority() == TEMP_TARGET_PRIORITY) {
                info.setShouldKill(entry.getValue().shouldKill);
                info.setPriority(entry.getValue().priority);
            }
        }
        this.modifiedNpcs.clear();

        for (Map.Entry<String, BoxBackup> entry : this.modifiedBoxes.entrySet()) {
            BoxInfo info = this.configApi.getLegacy().getOrCreateBoxInfo(entry.getKey());
            if (info.getPriority() == TEMP_TARGET_PRIORITY) {
                info.setShouldCollect(entry.getValue().collect);
                info.setPriority(entry.getValue().priority);
            }
        }
        this.modifiedBoxes.clear();

        if (this.savedWorkingMap != null && this.appliedWorkingMap != null
                && this.appliedWorkingMap.equals(this.workingMapSetting.getValue())) {
            this.workingMapSetting.setValue(this.savedWorkingMap);
        }
        this.savedWorkingMap = null;
        this.appliedWorkingMap = null;
        this.activeStepSignature = null;
    }

    private void handleNoActionableQuest(final String overrideReason) {
        this.restoreTemporaryOverrides();
        String reason = overrideReason != null
                ? overrideReason
                : (this.currentPlan != null && this.currentPlan.getSkipReason() != null
                        ? this.currentPlan.getSkipReason()
                        : "No active quest");
        this.statusText = "Smart Quest: " + reason;

        String fallback = this.config.other.fallbackProfile;
        if (this.config.other.switchWhenDone
                && fallback != null
                && !fallback.trim().isEmpty()
                && !fallback.equals(this.configApi.getCurrentProfile())
                && this.configApi.getConfigProfiles().contains(fallback)) {
            System.out.println("SmartQuestModule: Switching to fallback profile " + fallback + " (" + reason + ")");
            this.configApi.setConfigProfile(fallback);
        } else if (this.safety.tick()) {
            this.hero.setRoamMode();
        }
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
        final boolean shouldKill;
        final int priority;

        NpcBackup(final NpcInfo info) {
            this.shouldKill = info.getShouldKill();
            this.priority = info.getPriority();
        }
    }

    private static final class BoxBackup {
        final boolean collect;
        final int priority;

        BoxBackup(final BoxInfo info) {
            this.collect = info.shouldCollect();
            this.priority = info.getPriority();
        }
    }
}
