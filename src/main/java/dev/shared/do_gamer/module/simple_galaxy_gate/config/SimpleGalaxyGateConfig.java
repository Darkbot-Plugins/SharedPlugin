package dev.shared.do_gamer.module.simple_galaxy_gate.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import javax.swing.AbstractCellEditor;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.RowSorter;
import javax.swing.SortOrder;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellEditor;
import javax.swing.table.TableModel;
import javax.swing.table.TableRowSorter;

import dev.shared.do_gamer.utils.ConfigHtmlInstructions;
import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.config.annotations.Dropdown;
import eu.darkbot.api.config.annotations.Editor;
import eu.darkbot.api.config.annotations.Number;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.api.config.annotations.Percentage;
import eu.darkbot.api.config.annotations.Readonly;
import eu.darkbot.api.config.annotations.Table;
import eu.darkbot.api.config.types.PercentRange;
import eu.darkbot.api.config.types.ShipMode;
import eu.darkbot.api.managers.ConfigAPI;
import eu.darkbot.api.managers.EternalBlacklightGateAPI;
import eu.darkbot.api.managers.HeroAPI;
import eu.darkbot.shared.config.ProfileNames;

public final class SimpleGalaxyGateConfig {

    /**
     * Instructions and explanations for the player,
     * displayed at the top of the config.
     */
    public static class Instructions extends ConfigHtmlInstructions {
        @Override
        public String getEditorValue() {
            return joinSections(
                    buildList("Ship config:",
                            "Offensive config: used for attacking NPCs in the gate.",
                            "Roam config: used for moving between far targets."),
                    buildList("NPC auto populate:",
                            "NPCs may be <b>automatically</b> configured using built-in gate presets.",
                            "Auto-populated values: radius, and optionally priority and flags.",
                            "NPCs with the <b>Kill</b> checkbox enabled are never overridden."));
        }
    }

    @Option("")
    @Readonly
    @Editor(Instructions.class)
    public String instructions = null;

    @Option("do_gamer.simple_galaxy_gate.gate")
    @Dropdown(options = GalaxyGateDropdown.class)
    public Integer gateId = null;

    @Option("do_gamer.simple_galaxy_gate.any_gate")
    public AnyGateSettings anyGate = new AnyGateSettings();

    @Option("do_gamer.simple_galaxy_gate.eternal_blacklight")
    public EternalBlacklightSettings eternalBlacklight = new EternalBlacklightSettings();

    @Option("do_gamer.simple_galaxy_gate.dse")
    public DseSettings dse = new DseSettings();

    @Option("do_gamer.simple_galaxy_gate.fiesta")
    public FiestaSettings fiesta = new FiestaSettings();

    @Option("do_gamer.simple_galaxy_gate.kamikaze")
    public KamikazeSettings kamikaze = new KamikazeSettings();

    @Option("do_gamer.simple_galaxy_gate.builder")
    public BuilderSettings builder = new BuilderSettings();

    @Option("do_gamer.simple_galaxy_gate.other")
    public OtherSettings other = new OtherSettings();

    /////////////////////////////////////////////////////////////////
    //////// Dropdown Options and Sub-Settings Classes //////////////
    /////////////////////////////////////////////////////////////////

    public static class GalaxyGateDropdown implements Dropdown.Options<Integer> {
        @Override
        public List<Integer> options() {
            List<Integer> options = new ArrayList<>();
            options.add(null);
            options.addAll(Maps.gateOptions());
            return options;
        }

        @Override
        public String getText(Integer option) {
            if (option == null) {
                return " -any- ";
            }
            String mapName = Maps.mapNameForGate(option);
            if (mapName != null) {
                if (mapName.equals("DSE")) {
                    return "DSE (manual)";
                }
                return mapName;
            }
            return String.valueOf(option);
        }

        @Override
        public String getTooltip(Integer option) {
            if (option != null) {
                String mapName = Maps.mapNameForGate(option);
                if (mapName != null && mapName.equals("DSE")) {
                    return "Requires manual action to select ship and reset waves.";
                }
            }
            return null;
        }
    }

    /**
     * Settings applied when "-any-" gate is selected
     */
    public static class AnyGateSettings {
        public static class Instructions extends ConfigHtmlInstructions {
            @Override
            public String getEditorValue() {
                return "NPC radius <b>overrides</b> any attack radius. Set to 0 to use custom radius.";
            }
        }

        @Option("")
        @Readonly
        @Editor(Instructions.class)
        public String instructions = null;

        @Option("do_gamer.simple_galaxy_gate.any_gate.npc_radius")
        @Number.Disabled(value = 0)
        @Number(min = 0, max = 1000, step = 10)
        public int npcRadius = 560;

        @Option("do_gamer.simple_galaxy_gate.any_gate.kill_all_npcs")
        public boolean killAllNpcs = true;

        @Option("do_gamer.simple_galaxy_gate.any_gate.jump_to_next_map")
        public boolean jumpToNextMap = false;

        @Option("do_gamer.simple_galaxy_gate.any_gate.move_to_center")
        public boolean moveToCenter = false;
    }

    /**
     * Settings specific to the Eternal Blacklight gate.
     */
    public static class EternalBlacklightSettings {
        @Option("do_gamer.simple_galaxy_gate.eternal_blacklight.brake_wave")
        @Number.Disabled(value = 0)
        @Number(min = 0, max = 999, step = 1)
        public int brakeOnWave = 0;

        @Option("do_gamer.simple_galaxy_gate.eternal_blacklight.brake_action")
        @Dropdown(options = BrakeActionDropdown.class)
        public BrakeAction brakeAction = BrakeAction.SUICIDE;

        public enum BrakeAction {
            SUICIDE("Suicide"),
            EXIT("Exit");

            public final String label;

            BrakeAction(String label) {
                this.label = label;
            }
        }

        public static class BrakeActionDropdown implements Dropdown.Options<BrakeAction> {
            @Override
            public List<BrakeAction> options() {
                return List.of(BrakeAction.values());
            }

            @Override
            public String getText(BrakeAction option) {
                return option == null ? "" : option.label;
            }
        }

        @Option("do_gamer.simple_galaxy_gate.eternal_blacklight.try_split_uber_kristallon")
        public boolean trySplitUberKristallon = true;

        @Option("do_gamer.simple_galaxy_gate.eternal_blacklight.boosters")
        public BoostersTable boosters = new BoostersTable();

        public static class BoostersTable {
            @Option("do_gamer.simple_galaxy_gate.eternal_blacklight.boosters.auto_select")
            public boolean autoSelect = true;

            @Option("")
            @Table(controls = {}, decorator = BoostersTable.Decorator.class)
            public Map<String, BoosterPriority> table = initBoosters();

            private static Map<String, BoosterPriority> initBoosters() {
                Map<String, BoosterPriority> map = new LinkedHashMap<>();
                for (Map.Entry<String, CategoryData> entry : BoostersTable.categories.entrySet()) {
                    map.put(entry.getKey(), new BoosterPriority(entry.getValue().priority));
                }
                return map;
            }

            public static class BoosterPriority {
                public static final int MIN = 0;
                public static final int MAX = 10;
                public static final int STEP = 1;

                public BoosterPriority(int priority) {
                    this.priority = priority;
                }

                @Option("do_gamer.simple_galaxy_gate.eternal_blacklight.boosters.priority")
                @Number(min = MIN, max = MAX, step = STEP)
                public int priority = 0;
            }

            /**
             * Predefined categories with labels and default priorities for Eternal
             * Blacklight boosters.
             */
            private static final Map<String, CategoryData> categories = Map.of(
                    EternalBlacklightGateAPI.Category.DAMAGE.name(), new CategoryData("Damage", 0),
                    EternalBlacklightGateAPI.Category.DAMAGE_LASER.name(), new CategoryData("Laser Damage", 0),
                    EternalBlacklightGateAPI.Category.HITCHANCE_LASER.name(), new CategoryData("Laser Hitchance", 0),
                    EternalBlacklightGateAPI.Category.HITPOINTS.name(), new CategoryData("Hitpoints", 1),
                    EternalBlacklightGateAPI.Category.ABILITY_COOLDOWN_TIME.name(), new CategoryData("Cool Down", 1),
                    EternalBlacklightGateAPI.Category.DAMAGE_ROCKETS.name(), new CategoryData("Rockets Damage", 1),
                    EternalBlacklightGateAPI.Category.SHIELD.name(), new CategoryData("Shield", 2),
                    EternalBlacklightGateAPI.Category.SPEED.name(), new CategoryData("Speed", 2));

            /**
             * Helper class to store label and default priority for each booster category.
             */
            private static final class CategoryData {
                String label;
                int priority;

                CategoryData(String label, int priority) {
                    this.label = label;
                    this.priority = priority;
                }
            }

            /**
             * Decorator for the boosters table to enhance the UI with sorting,
             * column width constraints, and custom cell rendering.
             */
            public static class Decorator implements Table.Decorator<BoosterPriority> {
                @Override
                public void handle(JTable table, JScrollPane scrollPane, JPanel wrapper,
                        ConfigSetting<Map<String, BoosterPriority>> setting) {
                    TableRowSorter<TableModel> sorter = new TableRowSorter<>(table.getModel());
                    sorter.setComparator(0, Comparator.comparing(Decorator::getLabel));
                    sorter.setSortKeys(List.of(
                            new RowSorter.SortKey(1, SortOrder.ASCENDING),
                            new RowSorter.SortKey(0, SortOrder.ASCENDING)));
                    table.setRowSorter(sorter);

                    // Constrain priority column to digits-only width
                    table.getColumnModel().getColumn(1).setPreferredWidth(80);
                    table.getColumnModel().getColumn(1).setMaxWidth(100);

                    // Center-align priority column
                    DefaultTableCellRenderer centerRenderer = new DefaultTableCellRenderer();
                    centerRenderer.setHorizontalAlignment(SwingConstants.CENTER);
                    table.getColumnModel().getColumn(1).setCellRenderer(centerRenderer);

                    // Render category names with friendly labels
                    DefaultTableCellRenderer categoryRenderer = new DefaultTableCellRenderer() {
                        @Override
                        protected void setValue(Object value) {
                            super.setValue(Decorator.getLabel(value));
                        }
                    };
                    table.getColumnModel().getColumn(0).setCellRenderer(categoryRenderer);

                    // Spinner cell editor to enforce numeric input and min/max constraints
                    table.getColumnModel().getColumn(1).setCellEditor(new SpinnerCellEditor());

                    // Shrink the table size
                    scrollPane.setPreferredSize(new java.awt.Dimension(250, 200));
                }

                /**
                 * Helper method to get the display label for a booster category.
                 */
                private static String getLabel(Object value) {
                    if (value == null) {
                        return null;
                    }
                    String category = String.valueOf(value);
                    BoostersTable.CategoryData data = BoostersTable.categories.get(category);
                    return data != null ? data.label : category;
                }

                private static class SpinnerCellEditor extends AbstractCellEditor implements TableCellEditor {
                    private final JSpinner spinner = new JSpinner(
                            new SpinnerNumberModel(BoosterPriority.MIN, BoosterPriority.MIN, BoosterPriority.MAX,
                                    BoosterPriority.STEP));

                    @Override
                    public java.awt.Component getTableCellEditorComponent(JTable table, Object value,
                            boolean isSelected, int row, int column) {
                        int priority = BoosterPriority.MIN;
                        if (value instanceof java.lang.Number) {
                            priority = ((java.lang.Number) value).intValue();
                        }
                        priority = Math.max(BoosterPriority.MIN, Math.min(BoosterPriority.MAX, priority));
                        spinner.setValue(priority);
                        return spinner;
                    }

                    @Override
                    public Object getCellEditorValue() {
                        return spinner.getValue();
                    }

                    @Override
                    public boolean stopCellEditing() {
                        try {
                            spinner.commitEdit();
                        } catch (java.text.ParseException e) {
                            // keep current value
                        }
                        return super.stopCellEditing();
                    }
                }
            }

        }

    }

    /**
     * Settings specific to the DSE gate.
     */
    public static class DseSettings {
        public static class Instructions extends ConfigHtmlInstructions {
            @Override
            public String getEditorValue() {
                return "DSE gate requires <b>manual</b> action to select ship and reset waves.";
            }
        }

        @Option("")
        @Readonly
        @Editor(Instructions.class)
        public String instructions = null;

        @Option("do_gamer.simple_galaxy_gate.dse.missile_storm_distance")
        @Number.Disabled(value = 0)
        @Number(min = 0, max = 3_000, step = 100)
        public int missileStormDistance = 2_000;

        @Option("do_gamer.simple_galaxy_gate.dse.guardable_npc_hp")
        @Number.Disabled(value = 0.0)
        @Percentage
        public double guardableNpcHpPercent = 0.9;
    }

    /**
     * Settings for the Fiesta gate level selection.
     */
    public static class FiestaSettings {
        @Option("do_gamer.simple_galaxy_gate.fiesta.level")
        @Dropdown(options = FiestaLevelDropdown.class)
        public FiestaLevel level = FiestaLevel.TRANQUIL;

        public enum FiestaLevel {
            TRANQUIL(1, "Tranquil (Level 1)"),
            STANDARD(2, "Standard (Level 2)"),
            FIERCE(3, "Fierce (Level 3)"),
            SAVAGE(4, "Savage (Level 4)"),
            MYTHIC(5, "Mythic (Level 5)");

            public final int value;
            public final String label;

            FiestaLevel(int value, String label) {
                this.value = value;
                this.label = label;
            }
        }

        public static class FiestaLevelDropdown implements Dropdown.Options<FiestaLevel> {
            @Override
            public List<FiestaLevel> options() {
                return List.of(FiestaLevel.values());
            }

            @Override
            public String getText(FiestaLevel option) {
                return option == null ? "" : option.label;
            }
        }
    }

    /**
     * Settings for kamikaze behavior in the gate
     */
    public static class KamikazeSettings {
        public static class Instructions extends ConfigHtmlInstructions {
            @Override
            public String getEditorValue() {
                return buildList(null,
                        "Kamikaze is only used for NPCs marked with the <b>Kamikaze</b> flag.",
                        "PET <b>must</b> have equipped Kamikaze gear in <b>both</b> configs.",
                        "Kamikaze will only trigger if PET HP is below <b>20%</b>.",
                        "Cooldown depends on Kamikaze gear <b>level</b>. Set the equipped one.");
            }
        }

        @Option("")
        @Readonly
        @Editor(Instructions.class)
        public String instructions = null;

        @Option("general.enabled")
        public boolean enabled = false;

        @Option("do_gamer.simple_galaxy_gate.kamikaze.min_npcs")
        @Number(min = 1, max = 20, step = 1)
        public int minNpcs = 5;

        @Option("do_gamer.simple_galaxy_gate.kamikaze.cooldown")
        @Dropdown(options = CooldownLevelDropdown.class)
        public CooldownLevel cooldown = CooldownLevel.LEVEL_3;

        @Option("do_gamer.simple_galaxy_gate.kamikaze.hp_range")
        @Percentage
        public PercentRange hpRange = PercentRange.of(0.6, 0.95);

        @Option("do_gamer.simple_galaxy_gate.kamikaze.shield_range")
        @Percentage
        public PercentRange shieldRange = PercentRange.of(0.4, 0.95);

        @Option("do_gamer.simple_galaxy_gate.kamikaze.ship_mode")
        public ShipMode shipMode = ShipMode.of(HeroAPI.Configuration.FIRST, null);

        @Option("do_gamer.simple_galaxy_gate.kamikaze.use_kamikaze_corner")
        public boolean useKamikazeCorner = false;

        /**
         * Enum representing cooldown levels for kamikaze behavior.
         */
        public enum CooldownLevel {
            LEVEL_1(120, "Level 1 (2min)"),
            LEVEL_2(60, "Level 2 (1min)"),
            LEVEL_3(30, "Level 3 (30sec)");

            public final int seconds;
            public final String label;

            CooldownLevel(int seconds, String label) {
                this.seconds = seconds;
                this.label = label;
            }
        }

        /**
         * Dropdown options for selecting kamikaze cooldown levels based on gear
         */
        public static class CooldownLevelDropdown implements Dropdown.Options<CooldownLevel> {
            @Override
            public List<CooldownLevel> options() {
                return List.of(CooldownLevel.values());
            }

            @Override
            public String getText(CooldownLevel option) {
                return option.label;
            }
        }
    }

    /**
     * Settings for the Galaxy Gate Builder
     */
    public static class BuilderSettings {
        public static final int WAIT_TIME_SPIN_1 = 100;
        public static final int WAIT_TIME_SPIN_5 = 200;
        public static final int WAIT_TIME_SPIN_10 = 250;
        public static final int WAIT_TIME_SPIN_100 = 500;

        @Option("general.enabled")
        public boolean enabled = false;

        @Option("do_gamer.simple_galaxy_gate.builder.use_ee_only")
        public boolean useExtraEnergyOnly = false;

        @Option("do_gamer.simple_galaxy_gate.builder.use_multi_at")
        @Dropdown(options = MultiAtDropdown.class)
        public int useMultiAt = 2;

        @Option("do_gamer.simple_galaxy_gate.builder.max_spin_cost")
        @Number(min = 55, max = 100)
        public int maxSpinCost = 100;

        @Option("do_gamer.simple_galaxy_gate.builder.min_uri")
        @Number(min = 1_000, max = 100_000_000, step = 10_000)
        public int minUriBalance = 1_000;

        @Option("do_gamer.simple_galaxy_gate.builder.spins_5")
        @Number.Disabled(value = 0.0)
        @Percentage
        public double spins5 = 0.0;

        @Option("do_gamer.simple_galaxy_gate.builder.spins_10")
        @Number.Disabled(value = 0.0)
        @Percentage
        public double spins10 = 0.0;

        @Option("do_gamer.simple_galaxy_gate.builder.spins_100")
        @Number.Disabled(value = 0.0)
        @Percentage
        public double spins100 = 0.0;

        @Option("do_gamer.simple_galaxy_gate.builder.speed")
        @Dropdown(options = BuilderSpeedDropdown.class)
        public BuilderSpeed speed = BuilderSpeed.NORMAL;

        @Option("do_gamer.simple_galaxy_gate.builder.build_until")
        @Dropdown(options = BuildUntilDropdown.class)
        public BuildUntil buildUntil = BuildUntil.PLACED;

        @Option("do_gamer.simple_galaxy_gate.builder.switch_ship")
        public SwitchShipSettings switchShip = new SwitchShipSettings();

        ///////////////////////////////////////////////////////////////////
        //////// Dropdown Options and Sub-Settings Classes ////////////////
        ///////////////////////////////////////////////////////////////////

        public static class MultiAtDropdown implements Dropdown.Options<Integer> {
            @Override
            public List<Integer> options() {
                return List.of(2, 3, 4, 5, 6);
            }

            @Override
            public String getText(Integer option) {
                return option == null ? "" : "x" + option;
            }
        }

        /**
         * Build until options for the builder
         */
        public enum BuildUntil {
            PLACED("1 of 2"),
            COMPLETED("2 of 2");

            public final String label;

            BuildUntil(String label) {
                this.label = label;
            }
        }

        public static class BuildUntilDropdown implements Dropdown.Options<BuildUntil> {
            @Override
            public List<BuildUntil> options() {
                return List.of(BuildUntil.values());
            }

            @Override
            public String getText(BuildUntil option) {
                return option.label;
            }
        }

        /**
         * Speed options for the builder
         */
        public enum BuilderSpeed {
            VERY_FAST(1, "Very Fast"),
            FAST(2, "Fast"),
            NORMAL(3, "Normal"),
            SLOW(4, "Slow"),
            VERY_SLOW(5, "Very Slow");

            public final int multiplier;
            public final String label;

            BuilderSpeed(int multiplier, String label) {
                this.multiplier = multiplier;
                this.label = label;
            }
        }

        public static class BuilderSpeedDropdown implements Dropdown.Options<BuilderSpeed> {
            @Override
            public List<BuilderSpeed> options() {
                return List.of(BuilderSpeed.values());
            }

            @Override
            public String getText(BuilderSpeed option) {
                return option.label;
            }
        }

        /**
         * Settings for switching ships during gate building
         */
        public static class SwitchShipSettings {
            @Option("general.enabled")
            public boolean enabled = false;

            @Option("do_gamer.simple_galaxy_gate.builder.switch_ship.ship_for_gate")
            @Dropdown(options = ShipDropdown.class)
            public String shipForGate = null;

            @Option("do_gamer.simple_galaxy_gate.builder.switch_ship.ship_for_build")
            @Dropdown(options = ShipDropdown.class)
            public String shipForBuild = null;
        }

        /**
         * Dropdown options for selecting ships
         */
        public static class ShipDropdown implements Dropdown.Options<String> {
            private static Map<String, String> ships = new LinkedHashMap<>();

            public static Map<String, String> getShips() {
                return ships;
            }

            @Override
            public List<String> options() {
                return getShips().keySet().stream().collect(Collectors.toList());
            }

            @Override
            public String getText(String option) {
                return getDisplayName(option);
            }

            /**
             * Returns the name of the ship in the hangar as the list shows it, or "" if unknown.
             */
            public static String getDisplayName(String hangarId) {
                String name = getShips().getOrDefault(hangarId, null);
                if (name == null) {
                    return "";
                }
                return name.replaceFirst("ship_", "").replace("-plus", " plus").toUpperCase();
            }

            public static String getShipName(String hangarId) {
                return getShips().getOrDefault(hangarId, null);
            }
        }
    }

    public static class OtherSettings {
        public static class Instructions extends ConfigHtmlInstructions {
            @Override
            public String getEditorValue() {
                return joinSections(
                        "These settings affect general features, not specific gates.",
                        buildList("Switch profile:",
                                "<b>Bot profile</b>: profile to switch to once the gate ends.",
                                "<b>Only when not available</b>: switch only when resources run out."),
                        buildList("Target switching:",
                                "Stick to any target: don't switch away from any gate target.",
                                "NPC flag <b>Stick to Target</b>: like above, but only for that NPC."));
            }
        }

        @Option("")
        @Readonly
        @Editor(Instructions.class)
        public String instructions = null;

        @Option("do_gamer.simple_galaxy_gate.other.bot_profile")
        @Dropdown(options = ProfileOptions.class)
        public String botProfile = null;

        @Option("do_gamer.simple_galaxy_gate.other.only_when_not_available")
        public boolean onlyWhenNotAvailable = false;

        @Option("do_gamer.simple_galaxy_gate.other.finish_gate")
        public FinishGateSettings finishGate = new FinishGateSettings();

        @Option("do_gamer.simple_galaxy_gate.other.finish_off")
        public FinishOffSettings finishOff = new FinishOffSettings();

        @Option("do_gamer.simple_galaxy_gate.other.outside_gate")
        public OutsideGateSettings outsideGate = new OutsideGateSettings();

        @Option("do_gamer.simple_galaxy_gate.other.stick_to_any_target")
        public boolean stickToAnyTarget = false;

        @Option("do_gamer.simple_galaxy_gate.other.pet_collect")
        @Dropdown(options = PetCollectDropdown.class)
        public PetCollectType petCollect = PetCollectType.NONE;

        @Option("do_gamer.simple_galaxy_gate.other.fake_box_timeout")
        @Number(min = 5, max = 60, step = 1)
        public int fakeBoxTimeoutMinutes = 5;

        @Option("do_gamer.simple_galaxy_gate.other.target_switch_offset")
        @Number(min = 0, max = 1000, step = 50)
        public int targetSwitchOffset = 100;

        @Option("do_gamer.simple_galaxy_gate.other.stuck_in_gate_timer")
        @Number.Disabled(value = 0)
        @Number(min = 0, max = 5, step = 1)
        public int stuckInGateTimerMinutes = 1;

        @Option.Ignore() // Only for dev needs, not user-facing
        @Option("do_gamer.simple_galaxy_gate.other.debug_info")
        @Dropdown(options = DebugInfoDropdown.class)
        public DebugInfoType debugInfo = DebugInfoType.NONE;

        /**
         * Settings for the ship config used at the end of a wave/gate
         */
        public static class FinishGateSettings {
            public static class Instructions extends ConfigHtmlInstructions {
                @Override
                public String getEditorValue() {
                    return buildList(null,
                            "Used at the <b>end of wave / gate</b> when there are no NPCs.",
                            "If disabled, the ship keeps its current config.",
                            "May be used for <b>Veteran formation</b> to make more honor.");
                }
            }

            @Option("")
            @Readonly
            @Editor(Instructions.class)
            public String instructions = null;

            @Option("general.enabled")
            public boolean enabled = false;

            @Option("do_gamer.simple_galaxy_gate.other.finish_gate.ship_mode")
            public ShipMode shipMode = ShipMode.of(HeroAPI.Configuration.FIRST, null);
        }

        /**
         * Settings for the ship config used for NPCs with the Finish Off flag
         */
        public static class FinishOffSettings {
            public static class Instructions extends ConfigHtmlInstructions {
                @Override
                public String getEditorValue() {
                    return buildList(null,
                            "Used for NPCs with the <b>Finish Off</b> flag below <b>25%</b> HP.",
                            "If disabled, the <b>Run config</b> is used.",
                            "May be used for <b>Veteran formation</b> to make more honor.");
                }
            }

            @Option("")
            @Readonly
            @Editor(Instructions.class)
            public String instructions = null;

            @Option("general.enabled")
            public boolean enabled = false;

            @Option("do_gamer.simple_galaxy_gate.other.finish_off.ship_mode")
            public ShipMode shipMode = ShipMode.of(HeroAPI.Configuration.FIRST, null);
        }

        /**
         * Settings for the ship config used outside the gate
         */
        public static class OutsideGateSettings {
            public static class Instructions extends ConfigHtmlInstructions {
                @Override
                public String getEditorValue() {
                    return buildList(null,
                            "Used while traveling, building or waiting <b>outside the gate</b>.",
                            "If disabled, the <b>Run config</b> is used.");
                }
            }

            @Option("")
            @Readonly
            @Editor(Instructions.class)
            public String instructions = null;

            @Option("general.enabled")
            public boolean enabled = false;

            @Option("do_gamer.simple_galaxy_gate.other.outside_gate.ship_mode")
            public ShipMode shipMode = ShipMode.of(HeroAPI.Configuration.FIRST, null);
        }

        /**
         * Types of pet collect behavior
         */
        public enum PetCollectType {
            NONE("Disabled"),
            ANY("Any box exists"),
            ODD("Odd priority box exists");

            public final String label;

            PetCollectType(String label) {
                this.label = label;
            }
        }

        /**
         * Dropdown options for selecting pet collect type
         */
        public static class PetCollectDropdown implements Dropdown.Options<PetCollectType> {
            @Override
            public List<PetCollectType> options() {
                return List.of(PetCollectType.values());
            }

            @Override
            public String getText(PetCollectType option) {
                return option.label;
            }
        }

        /**
         * Dropdown options for selecting bot profiles
         */
        public static class ProfileOptions extends ProfileNames {
            public ProfileOptions(ConfigAPI api) {
                super(api);
            }

            @Override
            public Collection<String> options() {
                // Start with an explicit null option so the dropdown allows no-selection.
                List<String> list = new ArrayList<>();
                list.add(null);
                Collection<String> parent = super.options();
                if (parent != null) {
                    list.addAll(parent);
                }
                return list;
            }
        }

        /**
         * Types of debug information to display
         */
        public enum DebugInfoType {
            NONE,
            POSITION,
            PORTALS;

            public String label() {
                return name().toLowerCase();
            }
        }

        /**
         * Dropdown options for selecting debug info type
         */
        public static class DebugInfoDropdown implements Dropdown.Options<DebugInfoType> {
            @Override
            public List<DebugInfoType> options() {
                return List.of(DebugInfoType.values());
            }

            @Override
            public String getText(DebugInfoType option) {
                return option.label();
            }
        }
    }
}