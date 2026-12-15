package dev.shared.pretender.config;

import eu.darkbot.api.config.annotations.Configuration;
import eu.darkbot.api.config.annotations.Dropdown;
import eu.darkbot.api.config.annotations.Number;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.shared.config.ProfileNames;

@Configuration("pretender.smart_quest")
public class SmartQuestConfig {

    @Option("pretender.smart_quest.safety")
    public SafetyConfig safety = new SafetyConfig();

    @Option("pretender.smart_quest.custom")
    public CustomCatalogConfig custom = new CustomCatalogConfig();

    @Option("pretender.smart_quest.other")
    public OtherConfig other = new OtherConfig();

    public static class SafetyConfig {
        @Option("pretender.smart_quest.safety.safe_pve_only")
        public boolean safePveOnly = true;

        @Option("pretender.smart_quest.safety.allow_pirate_maps")
        public boolean allowPirateMaps = false;

        @Option("pretender.smart_quest.safety.allow_bl_maps")
        public boolean allowBlMaps = true;

        @Option("pretender.smart_quest.safety.only_enabled_npcs")
        public boolean onlyEnabledNpcs = false;
    }

    public static class CustomCatalogConfig {
        @Option("pretender.smart_quest.custom.npc_maps")
        public String customNpcMaps = "";

        @Option("pretender.smart_quest.custom.box_maps")
        public String customBoxMaps = "";
    }

    public static class OtherConfig {
        @Option("pretender.smart_quest.other.switch_when_done")
        public boolean switchWhenDone = true;

        @Option("pretender.smart_quest.other.fallback_profile")
        @Dropdown(options = ProfileNames.class)
        public String fallbackProfile = null;

        @Option("pretender.smart_quest.other.recheck_seconds")
        @Number(min = 2, max = 60, step = 1)
        public int recheckSeconds = 5;

        @Option("pretender.smart_quest.other.coordinate_tolerance")
        @Number(min = 100, max = 1000, step = 50)
        public int coordinateTolerance = 300;
    }
}
