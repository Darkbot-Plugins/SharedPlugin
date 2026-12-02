package dev.shared.pretender.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import eu.darkbot.api.config.annotations.Configuration;
import eu.darkbot.api.config.annotations.Dropdown;
import eu.darkbot.api.config.annotations.Number;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.api.managers.ConfigAPI;
import eu.darkbot.shared.config.ProfileNames;

@Configuration("pretender.smart_orchestrator")
public class SmartOrchestratorConfig {

    public static class ProfileOptions extends ProfileNames {
        public ProfileOptions(ConfigAPI api) {
            super(api);
        }

        @Override
        public Collection<String> options() {
            List<String> list = new ArrayList<>();
            list.add(null);
            Collection<String> parent = super.options();
            if (parent != null) {
                list.addAll(parent);
            }
            return list;
        }
    }

    @Option("general.enabled")
    public boolean enabled = false;

    @Option("pretender.smart_orchestrator.check_interval")
    @Number(min = 10, max = 300, step = 10)
    public int checkIntervalSeconds = 30;

    @Option("pretender.smart_orchestrator.server_time_offset")
    @Number(min = -12, max = 12, step = 1)
    public int serverTimeOffsetHours = 0;

    @Option("pretender.smart_orchestrator.base_farm_profile")
    @Dropdown(options = ProfileOptions.class)
    public String baseFarmProfile = null;

    @Option("pretender.smart_orchestrator.events")
    public EventScheduleConfig events = new EventScheduleConfig();

    @Option("pretender.smart_orchestrator.quests")
    public QuestRuleConfig quests = new QuestRuleConfig();

    public static class EventScheduleConfig {
        @Option("pretender.smart_orchestrator.events.rules")
        public String eventRules = "greed@9,11,16,19,20,22:0-11";

        @Option("pretender.smart_orchestrator.events.fallback_event_profile")
        @Dropdown(options = ProfileOptions.class)
        public String fallbackEventProfile = null;
    }

    public static class QuestRuleConfig {
        @Option("pretender.smart_orchestrator.quests.prioritize")
        public boolean prioritizeQuests = true;

        @Option("pretender.smart_orchestrator.quests.profile")
        @Dropdown(options = ProfileOptions.class)
        public String questProfile = null;

        @Option("pretender.smart_orchestrator.quests.skip_pvp")
        public boolean skipPvpQuests = true;
    }
}
