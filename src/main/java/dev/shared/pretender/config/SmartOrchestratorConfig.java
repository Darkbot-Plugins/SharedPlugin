package dev.shared.pretender.config;

import eu.darkbot.api.config.annotations.Configuration;
import eu.darkbot.api.config.annotations.Dropdown;
import eu.darkbot.api.config.annotations.Number;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.shared.config.ProfileNames;

@Configuration("pretender.smart_orchestrator")
public class SmartOrchestratorConfig {

    @Option("general.enabled")
    public boolean enabled = false;

    @Option("pretender.smart_orchestrator.check_interval")
    @Number(min = 10, max = 300, step = 10)
    public int checkIntervalSeconds = 30;

    @Option("pretender.smart_orchestrator.server_time_offset")
    @Number(min = -840, max = 840, step = 15)
    public int serverTimeOffsetMinutes = 0;

    @Option("pretender.smart_orchestrator.only_roaming_modules")
    public boolean onlyRoamingModules = true;

    @Option("pretender.smart_orchestrator.base_farm_profile")
    @Dropdown(options = ProfileNames.class)
    public String baseFarmProfile = null;

    @Option("pretender.smart_orchestrator.events")
    public EventScheduleConfig events = new EventScheduleConfig();

    @Option("pretender.smart_orchestrator.quests")
    public QuestRuleConfig quests = new QuestRuleConfig();

    public static class EventScheduleConfig {
        @Option("pretender.smart_orchestrator.events.rules")
        public String eventRules = "greed@9,11,16,19,20,22:0-11";

        @Option("pretender.smart_orchestrator.events.fallback_event_profile")
        @Dropdown(options = ProfileNames.class)
        public String fallbackEventProfile = null;
    }

    public static class QuestRuleConfig {
        @Option("pretender.smart_orchestrator.quests.prioritize")
        public boolean prioritizeQuests = false;

        @Option("pretender.smart_orchestrator.quests.profile")
        @Dropdown(options = ProfileNames.class)
        public String questProfile = null;

        @Option("pretender.smart_orchestrator.quests.skip_pvp")
        public boolean skipPvpQuests = true;
    }
}
