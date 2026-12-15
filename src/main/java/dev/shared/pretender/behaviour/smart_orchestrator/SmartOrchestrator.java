package dev.shared.pretender.behaviour.smart_orchestrator;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.shared.pretender.config.SmartOrchestratorConfig;
import dev.shared.utils.CaptchaBoxDetector;
import dev.shared.utils.TemporalModuleDetector;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.extensions.Behavior;
import eu.darkbot.api.extensions.Configurable;
import eu.darkbot.api.extensions.Feature;
import eu.darkbot.api.extensions.InstructionProvider;
import eu.darkbot.api.extensions.Module;
import eu.darkbot.api.game.entities.Ship;
import eu.darkbot.api.game.other.GameMap;
import eu.darkbot.api.managers.AttackAPI;
import eu.darkbot.api.managers.BotAPI;
import eu.darkbot.api.managers.ConfigAPI;
import eu.darkbot.api.managers.EntitiesAPI;
import eu.darkbot.api.managers.HeroAPI;
import eu.darkbot.api.managers.QuestAPI;
import eu.darkbot.api.managers.QuestAPI.Requirement.RequirementType;
import eu.darkbot.shared.modules.CollectorModule;
import eu.darkbot.shared.modules.LootCollectorModule;
import eu.darkbot.shared.modules.LootModule;
import eu.darkbot.util.Timer;

@Feature(
        name = "Smart Event & Farm Orchestrator",
        description = "Switches profiles by priority across configurable event windows, active PvE quests, and base farming without interrupting combat or GGs."
)
public final class SmartOrchestrator implements Behavior, Configurable<SmartOrchestratorConfig>, InstructionProvider {

    private static final Set<RequirementType> PVP_TYPES = EnumSet.of(
            RequirementType.KILL_PLAYERS,
            RequirementType.DAMAGE_PLAYERS,
            RequirementType.DAMAGE_ENEMY_PLAYERS,
            RequirementType.STEAL
    );

    private static final Set<String> LEGACY_ROAMING_MODULES = Set.of(
            "com.github.manolo8.darkbot.modules.LootModule",
            "com.github.manolo8.darkbot.modules.CollectorModule",
            "com.github.manolo8.darkbot.modules.LootNCollectorModule",
            "com.github.manolo8.darkbot.modules.DummyModule"
    );

    private final BotAPI bot;
    private final HeroAPI hero;
    private final AttackAPI attack;
    private final ConfigAPI configApi;
    private final EntitiesAPI entities;
    private final QuestAPI questApi;

    private final PriorityPlanner planner = new PriorityPlanner();
    private final Timer checkTimer = Timer.get();

    private SmartOrchestratorConfig config = new SmartOrchestratorConfig();

    public SmartOrchestrator(final PluginAPI api) {
        this.bot = api.requireAPI(BotAPI.class);
        this.hero = api.requireAPI(HeroAPI.class);
        this.attack = api.requireAPI(AttackAPI.class);
        this.configApi = api.requireAPI(ConfigAPI.class);
        this.entities = api.requireAPI(EntitiesAPI.class);
        this.questApi = api.requireAPI(QuestAPI.class);
    }

    @Override
    public void setConfig(final ConfigSetting<SmartOrchestratorConfig> setting) {
        this.config = setting != null ? setting.getValue() : null;
    }

    @Override
    public String instructions() {
        return "Priority profile switcher:\n"
                + "1. Custom event window rules (format: profile@hours[:minStart-minEnd]; ...)\n"
                + "   Example: greed@9,11,16,19,20,22:0-11; mimesis@22-2:0-4\n"
                + "2. Active safe PvE quest -> Quest Profile (requires accepted quest visible in the in-game quest tracker or open Quest Giver)\n"
                + "3. Optional continuous event profile (e.g. DSE / Astral)\n"
                + "4. Base farm profile (e.g. BL / Palladium)\n"
                + "Enable on roaming farm profiles; dedicated modules (Spaceball, Simple Galaxy Gate) switch back via their own finish profile.\n"
                + "Never interrupts Galaxy Gates, non-roaming modules (by default), temporal modules, combat, incoming fire, or captcha.";
    }

    @Override
    public void onTickBehavior() {
        if (!this.canCheckNow()) {
            return;
        }
        this.checkTimer.activate(this.config.checkIntervalSeconds * 1000L);

        boolean hasQuest = this.hasEligibleQuest();
        Collection<String> available = this.configApi.getConfigProfiles();
        PriorityPlanner.Decision decision = this.planner.decide(this.config, LocalDateTime.now(), hasQuest, available);
        this.applyDecision(decision);
    }

    private boolean canCheckNow() {
        if (this.config == null || !this.config.enabled || this.checkTimer.isActive()) {
            return false;
        }
        if (CaptchaBoxDetector.hasCaptchaBoxes(this.entities)
                || TemporalModuleDetector.using(this.bot).isTemporal()
                || !this.isSwitchableModule(this.bot.getModule())) {
            return false;
        }
        GameMap currentMap = this.hero.getMap();
        if (currentMap != null && currentMap.isGG()) {
            return false;
        }
        if (this.attack.hasTarget() || this.hero.isAttacking()) {
            return false;
        }
        return !this.isUnderAttack();
    }

    private boolean isSwitchableModule(final Module activeModule) {
        if (activeModule == null) {
            return true;
        }
        String configuredModule = this.configApi.getConfigValue("general.current_module");
        if (configuredModule != null && !configuredModule.isEmpty()) {
            String activeName = activeModule.getClass().getName();
            String activeCanonical = activeModule.getClass().getCanonicalName();
            if (!configuredModule.equals(activeName) && !configuredModule.equals(activeCanonical)) {
                return false;
            }
        }
        if (this.config.onlyRoamingModules) {
            return isRoamingModule(activeModule);
        }
        return true;
    }

    private static boolean isRoamingModule(final Module module) {
        return module instanceof LootModule
                || module instanceof CollectorModule
                || module instanceof LootCollectorModule
                || LEGACY_ROAMING_MODULES.contains(module.getClass().getName());
    }

    private boolean isUnderAttack() {
        for (Ship ship : this.entities.getShips()) {
            if (ship != null && ship.isAttacking(this.hero)) {
                return true;
            }
        }
        return false;
    }

    private void applyDecision(final PriorityPlanner.Decision decision) {
        String target = decision.targetProfile;
        if (target == null || target.isEmpty() || target.equals(this.configApi.getCurrentProfile())) {
            return;
        }
        System.out.println("SmartOrchestrator: Switching to profile '" + target + "' (" + decision.reason + ")");
        try {
            this.configApi.setConfigProfile(target);
        } catch (RuntimeException ex) {
            System.out.println("SmartOrchestrator: could not switch to profile '" + target + "': " + ex.getMessage());
        }
    }

    private boolean hasEligibleQuest() {
        if (this.config.quests == null || !this.config.quests.prioritizeQuests) {
            return false;
        }
        if (this.questApi.isQuestGiverOpen()
                && this.isQuestEligible(this.questApi.getSelectedQuest())) {
            return true;
        }
        return this.isQuestEligible(this.questApi.getDisplayedQuest());
    }

    private boolean isQuestEligible(final QuestAPI.Quest quest) {
        if (quest == null || !quest.isActive() || quest.isCompleted()) {
            return false;
        }
        if (this.config.quests.skipPvpQuests && this.containsPvpRequirement(quest.getRequirements())) {
            return false;
        }
        return true;
    }

    private boolean containsPvpRequirement(final List<? extends QuestAPI.Requirement> reqs) {
        if (reqs == null) {
            return false;
        }
        for (QuestAPI.Requirement req : reqs) {
            if (req == null || req.isCompleted()) {
                continue;
            }
            if (PVP_TYPES.contains(req.getRequirementType())) {
                return true;
            }
            if (this.containsPvpRequirement(req.getRequirements())) {
                return true;
            }
        }
        return false;
    }
}
