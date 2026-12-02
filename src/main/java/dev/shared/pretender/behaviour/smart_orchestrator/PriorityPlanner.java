package dev.shared.pretender.behaviour.smart_orchestrator;

import java.time.LocalDateTime;
import java.util.List;

import dev.shared.pretender.config.SmartOrchestratorConfig;

/**
 * Selects the highest-value bot profile for the current server time:
 * 1. Matching custom scheduled event window (left-to-right priority in eventRules)
 * 2. Active safe PvE quest (when prioritizeQuests is enabled)
 * 3. Optional continuous event profile (e.g. DSE / Astral)
 * 4. Base farm profile (e.g. BL / Palladium)
 */
public final class PriorityPlanner {

    private final EventRuleParser ruleParser = new EventRuleParser();

    public Decision decide(
            final SmartOrchestratorConfig cfg,
            final LocalDateTime localNow,
            final boolean hasActionableQuest
    ) {
        if (cfg == null || !cfg.enabled) {
            return new Decision(null, "Orchestrator disabled");
        }
        LocalDateTime serverTime = localNow.plusHours(cfg.serverTimeOffsetHours);

        List<EventRuleParser.EventWindowRule> rules = this.ruleParser.parse(cfg.events.eventRules);
        for (EventRuleParser.EventWindowRule rule : rules) {
            if (rule.matches(serverTime)) {
                return new Decision(rule.profile, "Scheduled event window: " + rule.profile);
            }
        }
        if (cfg.quests.prioritizeQuests && hasActionableQuest && this.isNotBlank(cfg.quests.questProfile)) {
            return new Decision(cfg.quests.questProfile, "Active quest available");
        }
        if (this.isNotBlank(cfg.events.fallbackEventProfile)) {
            return new Decision(cfg.events.fallbackEventProfile, "Fallback event profile");
        }
        if (this.isNotBlank(cfg.baseFarmProfile)) {
            return new Decision(cfg.baseFarmProfile, "Base farm profile");
        }
        return new Decision(null, "No target profile configured");
    }

    private boolean isNotBlank(final String s) {
        return s != null && !s.trim().isEmpty();
    }

    public static final class Decision {
        public final String targetProfile;
        public final String reason;

        public Decision(final String targetProfile, final String reason) {
            this.targetProfile = targetProfile;
            this.reason = reason;
        }
    }
}
