package dev.shared.pretender.behaviour.smart_orchestrator;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import dev.shared.pretender.config.SmartOrchestratorConfig;

/**
 * Selects the highest-value bot profile for the current server time:
 * 1. First matching custom scheduled event window whose profile exists
 * 2. Active safe PvE quest (when prioritizeQuests is enabled and questProfile exists)
 * 3. Optional continuous event profile (e.g. DSE / Astral)
 * 4. Base farm profile (e.g. BL / Palladium)
 */
public final class PriorityPlanner {

    private final EventRuleParser ruleParser = new EventRuleParser();

    public Decision decide(
            final SmartOrchestratorConfig cfg,
            final LocalDateTime localNow,
            final boolean hasActionableQuest,
            final Collection<String> availableProfiles
    ) {
        if (cfg == null || !cfg.enabled) {
            return new Decision(null, "Orchestrator disabled");
        }
        LocalDateTime serverTime = localNow.plusHours(cfg.serverTimeOffsetHours);

        if (cfg.events != null) {
            List<EventRuleParser.EventWindowRule> rules = this.ruleParser.parse(cfg.events.eventRules);
            for (EventRuleParser.EventWindowRule rule : rules) {
                if (rule.matches(serverTime) && this.isAvailable(rule.profile, availableProfiles)) {
                    return new Decision(rule.profile, "Scheduled event window: " + rule.profile);
                }
            }
        }
        if (cfg.quests != null && cfg.quests.prioritizeQuests && hasActionableQuest
                && this.isAvailable(cfg.quests.questProfile, availableProfiles)) {
            return new Decision(cfg.quests.questProfile, "Active quest available");
        }
        if (cfg.events != null && this.isAvailable(cfg.events.fallbackEventProfile, availableProfiles)) {
            return new Decision(cfg.events.fallbackEventProfile, "Fallback event profile");
        }
        if (this.isAvailable(cfg.baseFarmProfile, availableProfiles)) {
            return new Decision(cfg.baseFarmProfile, "Base farm profile");
        }
        return new Decision(null, "No matching configured profile");
    }

    private boolean isAvailable(final String profile, final Collection<String> availableProfiles) {
        if (profile == null || profile.trim().isEmpty()) {
            return false;
        }
        return availableProfiles == null || availableProfiles.contains(profile);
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
