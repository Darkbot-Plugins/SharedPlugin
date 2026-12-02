package dev.shared.pretender.module.smart_quest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import eu.darkbot.api.game.other.EntityInfo;

/**
 * Resolves DarkOrbit map names, NPC targets, and box/ore types from quest descriptions
 * (supporting both English and Russian clients plus user-defined custom GUI mappings).
 */
public final class MapNpcCatalog {

    private static final Pattern MAP_PATTERN = Pattern.compile(
            "(?i)\\b([123]-[1-8]|4-[1-5]|5-[1-4]|[123]-?BL)\\b"
    );

    private static final Set<String> PIRATE_MAPS = Set.of("5-1", "5-2", "5-3", "5-4");
    private static final Set<String> PVP_BATTLE_MAPS = Set.of("4-1", "4-2", "4-3", "4-4", "4-5");

    private final List<NpcEntry> builtInNpcs;
    private final Map<String, BoxMapping> builtInBoxes;

    private String cachedCustomNpcRaw = "";
    private List<NpcEntry> customNpcs = new ArrayList<>();
    private String cachedCustomBoxRaw = "";
    private Map<String, BoxMapping> customBoxes = new LinkedHashMap<>();

    public MapNpcCatalog() {
        this.builtInNpcs = createBuiltInNpcs();
        this.builtInBoxes = createBuiltInBoxes();
    }

    public int factionNumber(final EntityInfo.Faction faction) {
        if (faction == EntityInfo.Faction.EIC) {
            return 2;
        }
        if (faction == EntityInfo.Faction.VRU) {
            return 3;
        }
        return 1;
    }

    public String resolveTemplateMap(final String template, final EntityInfo.Faction faction) {
        if (template == null || template.trim().isEmpty()) {
            return null;
        }
        int f = this.factionNumber(faction);
        String trimmed = template.trim();
        if ("XBL".equalsIgnoreCase(trimmed) || "X-BL".equalsIgnoreCase(trimmed)) {
            return f + "BL";
        }
        if (trimmed.toUpperCase(Locale.ROOT).startsWith("X-")) {
            return f + trimmed.substring(1);
        }
        return this.normalizeMapShortName(trimmed);
    }

    public String normalizeMapShortName(final String raw) {
        if (raw == null) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (upper.matches("[123]-BL")) {
            return upper.charAt(0) + "BL";
        }
        return upper;
    }

    public Optional<String> extractMapFromText(final String text) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        Matcher m = MAP_PATTERN.matcher(text);
        if (m.find()) {
            return Optional.of(this.normalizeMapShortName(m.group(1)));
        }
        return Optional.empty();
    }

    public Optional<NpcMatch> matchNpc(
            final String text,
            final EntityInfo.Faction faction,
            final String customNpcRules
    ) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        this.refreshCustomNpcs(customNpcRules);
        String lower = text.toLowerCase(Locale.ROOT);

        for (NpcEntry entry : this.customNpcs) {
            if (entry.matches(text, lower)) {
                return Optional.of(this.toMatch(entry, faction));
            }
        }
        for (NpcEntry entry : this.builtInNpcs) {
            if (entry.matches(text, lower)) {
                return Optional.of(this.toMatch(entry, faction));
            }
        }
        return Optional.empty();
    }

    public Optional<BoxMatch> matchBoxOrOre(
            final String text,
            final EntityInfo.Faction faction,
            final String customBoxRules
    ) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        this.refreshCustomBoxes(customBoxRules);
        String lower = text.toLowerCase(Locale.ROOT);

        for (Map.Entry<String, BoxMapping> entry : this.customBoxes.entrySet()) {
            if (lower.contains(entry.getKey())) {
                BoxMapping bm = entry.getValue();
                return Optional.of(new BoxMatch(bm.boxType, this.resolveTemplateMap(bm.defaultMapTemplate, faction)));
            }
        }
        for (Map.Entry<String, BoxMapping> entry : this.builtInBoxes.entrySet()) {
            if (lower.contains(entry.getKey())) {
                BoxMapping bm = entry.getValue();
                return Optional.of(new BoxMatch(bm.boxType, this.resolveTemplateMap(bm.defaultMapTemplate, faction)));
            }
        }
        return Optional.empty();
    }

    public Optional<String> checkMapSafety(
            final String mapShortName,
            final EntityInfo.Faction heroFaction,
            final boolean safePveOnly,
            final boolean allowPirateMaps,
            final boolean allowBlMaps
    ) {
        if (mapShortName == null || mapShortName.isEmpty()) {
            return Optional.empty();
        }
        String norm = this.normalizeMapShortName(mapShortName);
        int myFaction = this.factionNumber(heroFaction);

        if (PVP_BATTLE_MAPS.contains(norm)) {
            return safePveOnly ? Optional.of("PvP map " + norm + " blocked in safe PvE mode") : Optional.empty();
        }
        if (PIRATE_MAPS.contains(norm)) {
            return !allowPirateMaps ? Optional.of("Pirate map " + norm + " disabled") : Optional.empty();
        }
        if (norm.endsWith("BL") && norm.length() == 3 && Character.isDigit(norm.charAt(0))) {
            int mapFaction = Character.digit(norm.charAt(0), 10);
            if (!allowBlMaps) {
                return Optional.of("BL map " + norm + " disabled");
            }
            if (safePveOnly && mapFaction != myFaction) {
                return Optional.of("Enemy BL map " + norm + " blocked in safe PvE mode");
            }
            return Optional.empty();
        }
        if (norm.matches("[123]-[1-8]")) {
            int mapFaction = Character.digit(norm.charAt(0), 10);
            if (safePveOnly && mapFaction != myFaction) {
                return Optional.of("Enemy map " + norm + " blocked in safe PvE mode");
            }
            return Optional.empty();
        }
        if (safePveOnly) {
            return Optional.of("Unclassified map " + norm + " blocked in safe PvE mode");
        }
        return Optional.empty();
    }

    private NpcMatch toMatch(final NpcEntry entry, final EntityInfo.Faction faction) {
        return new NpcMatch(
                entry.darkbotName,
                this.resolveTemplateMap(entry.defaultMapTemplate, faction),
                entry.raidBoss
        );
    }

    private void refreshCustomNpcs(final String rawRules) {
        String safe = rawRules == null ? "" : rawRules.trim();
        if (safe.equals(this.cachedCustomNpcRaw)) {
            return;
        }
        this.cachedCustomNpcRaw = safe;
        List<NpcEntry> parsed = new ArrayList<>();
        if (!safe.isEmpty()) {
            for (String token : safe.split("[;\\r\\n]+")) {
                String[] kv = token.split("=", 2);
                if (kv.length == 2 && !kv[0].trim().isEmpty() && !kv[1].trim().isEmpty()) {
                    String name = kv[0].trim();
                    String map = kv[1].trim();
                    parsed.add(new NpcEntry(name.toLowerCase(Locale.ROOT), name, map, false, false));
                }
            }
        }
        this.customNpcs = parsed;
    }

    private void refreshCustomBoxes(final String rawRules) {
        String safe = rawRules == null ? "" : rawRules.trim();
        if (safe.equals(this.cachedCustomBoxRaw)) {
            return;
        }
        this.cachedCustomBoxRaw = safe;
        Map<String, BoxMapping> parsed = new LinkedHashMap<>();
        if (!safe.isEmpty()) {
            for (String token : safe.split("[;\\r\\n]+")) {
                String[] kv = token.split("=", 2);
                if (kv.length == 2 && !kv[0].trim().isEmpty() && !kv[1].trim().isEmpty()) {
                    String keyword = kv[0].trim().toLowerCase(Locale.ROOT);
                    String[] boxAndMap = kv[1].trim().split("@", 2);
                    String boxType = boxAndMap[0].trim();
                    String map = boxAndMap.length == 2 ? boxAndMap[1].trim() : "X-2";
                    if (!boxType.isEmpty()) {
                        parsed.put(keyword, new BoxMapping(boxType, map));
                    }
                }
            }
        }
        this.customBoxes = parsed;
    }

    private static List<NpcEntry> createBuiltInNpcs() {
        return List.of(
                new NpcEntry("mindfire behemoth", "Mindfire Behemoth", "XBL", true, false),
                new NpcEntry("invoke xvi", "Invoke XVI", "XBL", true, false),
                new NpcEntry("attend ix", "\\\\ Attend IX //", "XBL", false, false),
                new NpcEntry("impulse ii", "\\\\ Impulse II //", "XBL", false, false),
                new NpcEntry("deadly battleray", "-=[ Deadly Battleray ]=-", "5-3", true, false),
                new NpcEntry("uber battleray", "( Uber Battleray )", "5-3", true, false),
                new NpcEntry("battleray", "-=[ Battleray ]=-", "5-3", true, false),
                new NpcEntry("uber annihilator", "( Uber Annihilator )", "5-2", true, false),
                new NpcEntry("annihilator", "-=[ Annihilator ]=-", "5-3", false, false),
                new NpcEntry("uber barracuda", "( Uber Barracuda )", "5-3", true, false),
                new NpcEntry("barracuda", "-=[ Barracuda ]=-", "5-3", false, false),
                new NpcEntry("uber saboteur", "( Uber Saboteur )", "5-2", true, false),
                new NpcEntry("saboteur", "-=[ Saboteur ]=-", "5-2", false, false),
                new NpcEntry("uber interceptor", "( Uber Interceptor )", "5-2", true, false),
                new NpcEntry("interceptor", "-=[ Interceptor ]=-", "5-2", false, false),
                new NpcEntry("cubikon", "-=[ Cubikon ]=-", "X-6", true, false),
                new NpcEntry("protegit", "-=[ Protegit ]=-", "X-6", true, false),
                new NpcEntry("uber kristallon", "UberKristallon", "4-5", true, false),
                new NpcEntry("uber kristallin", "UberKristallin", "4-5", true, false),
                new NpcEntry("uber sibelonit", "UberSibelonit", "4-5", true, false),
                new NpcEntry("uber sibelon", "UberSibelon", "4-5", true, false),
                new NpcEntry("uber lordakium", "UberLordakium", "4-5", true, false),
                new NpcEntry("uber devolarium", "UberDevolarium", "4-5", true, false),
                new NpcEntry("uber saimon", "UberSaimon", "4-5", true, false),
                new NpcEntry("uber mordon", "UberMordon", "4-5", true, false),
                new NpcEntry("uber lordakia", "UberLordakia", "4-5", true, false),
                new NpcEntry("uber streuner", "UberStreuner", "4-5", true, false),
                new NpcEntry("boss kristallon", "..::{ Boss Kristallon }::..", "X-7", false, false),
                new NpcEntry("boss kristallin", "..::{ Boss Kristallin }::..", "X-6", false, false),
                new NpcEntry("boss sibelonit", "..::{ Boss Sibelonit }::..", "X-5", false, false),
                new NpcEntry("boss sibelon", "..::{ Boss Sibelon }::..", "X-4", false, false),
                new NpcEntry("boss lordakium", "..::{ Boss Lordakium }::..", "X-5", false, false),
                new NpcEntry("boss devolarium", "..::{ Boss Devolarium }::..", "X-3", false, false),
                new NpcEntry("boss saimon", "..::{ Boss Saimon }::..", "X-4", false, false),
                new NpcEntry("boss mordon", "..::{ Boss Mordon }::..", "X-3", false, false),
                new NpcEntry("boss lordakia", "..::{ Boss Lordakia }::..", "X-2", false, false),
                new NpcEntry("boss streuner", "..::{ Boss Streuner }::..", "X-2", false, false),
                new NpcEntry("kristallon", "-=[ Kristallon ]=-", "X-7", false, false),
                new NpcEntry("kristallin", "-=[ Kristallin ]=-", "X-6", false, false),
                new NpcEntry("sibelonit", "-=[ Sibelonit ]=-", "X-5", false, false),
                new NpcEntry("sibelon", "-=[ Sibelon ]=-", "X-4", false, false),
                new NpcEntry("lordakium", "-=[ Lordakium ]=-", "X-5", false, false),
                new NpcEntry("devolarium", "-=[ Devolarium ]=-", "X-3", false, false),
                new NpcEntry("saimon", "-=[ Saimon ]=-", "X-4", false, false),
                new NpcEntry("mordon", "-=[ Mordon ]=-", "X-3", false, false),
                new NpcEntry("lordakia", "-=[ Lordakia ]=-", "X-2", false, false),
                new NpcEntry("StreuneR", "-=[ StreuneR ]=-", "X-8", false, true),
                new NpcEntry("streuner", "-=[ Streuner ]=-", "X-1", false, false)
        );
    }

    private static Map<String, BoxMapping> createBuiltInBoxes() {
        Map<String, BoxMapping> m = new LinkedHashMap<>();
        m.put("palladium", new BoxMapping("ore_8", "5-3"));
        m.put("паллади", new BoxMapping("ore_8", "5-3"));
        m.put("rinusk", new BoxMapping("FROM_SHIP", "XBL"));
        m.put("ринуск", new BoxMapping("FROM_SHIP", "XBL"));
        m.put("gold booty", new BoxMapping("PIRATE_BOOTY_GOLD", "X-2"));
        m.put("золотой трофей", new BoxMapping("PIRATE_BOOTY_GOLD", "X-2"));
        m.put("blue booty", new BoxMapping("PIRATE_BOOTY_BLUE", "X-2"));
        m.put("синий трофей", new BoxMapping("PIRATE_BOOTY_BLUE", "X-2"));
        m.put("red booty", new BoxMapping("PIRATE_BOOTY_RED", "X-2"));
        m.put("красный трофей", new BoxMapping("PIRATE_BOOTY_RED", "X-2"));
        m.put("pirate booty", new BoxMapping("PIRATE_BOOTY", "X-2"));
        m.put("пиратск", new BoxMapping("PIRATE_BOOTY", "X-2"));
        m.put("cargo", new BoxMapping("FROM_SHIP", "X-2"));
        m.put("грузов", new BoxMapping("FROM_SHIP", "X-2"));
        m.put("bonus box", new BoxMapping("BONUS_BOX", "X-2"));
        m.put("бонусн", new BoxMapping("BONUS_BOX", "X-2"));
        m.put("prometium", new BoxMapping("ore_0", "X-1"));
        m.put("прометиум", new BoxMapping("ore_0", "X-1"));
        m.put("endurium", new BoxMapping("ore_1", "X-2"));
        m.put("эндуриум", new BoxMapping("ore_1", "X-2"));
        m.put("terbium", new BoxMapping("ore_2", "X-3"));
        m.put("тербиум", new BoxMapping("ore_2", "X-3"));
        m.put("mucosum", new BoxMapping("MUCOSUM", "X-2"));
        m.put("мукосум", new BoxMapping("MUCOSUM", "X-2"));
        m.put("scrapium", new BoxMapping("SCRAPIUM", "X-2"));
        m.put("скрапиум", new BoxMapping("SCRAPIUM", "X-2"));
        m.put("prismatium", new BoxMapping("PRISMATIUM", "X-2"));
        m.put("призматиум", new BoxMapping("PRISMATIUM", "X-2"));
        m.put("boltrum", new BoxMapping("BOLTRUM", "X-2"));
        m.put("болтрум", new BoxMapping("BOLTRUM", "X-2"));
        m.put("bifenon", new BoxMapping("BIFENON", "X-6"));
        m.put("бифенон", new BoxMapping("BIFENON", "X-6"));
        m.put("luminium", new BoxMapping("LUMINIUM", "X-5"));
        m.put("люминиум", new BoxMapping("LUMINIUM", "X-5"));
        return m;
    }

    public static final class NpcMatch {
        public final String darkbotName;
        public final String recommendedMap;
        public final boolean raidBoss;

        public NpcMatch(final String darkbotName, final String recommendedMap, final boolean raidBoss) {
            this.darkbotName = darkbotName;
            this.recommendedMap = recommendedMap;
            this.raidBoss = raidBoss;
        }
    }

    public static final class BoxMatch {
        public final String boxType;
        public final String recommendedMap;

        public BoxMatch(final String boxType, final String recommendedMap) {
            this.boxType = boxType;
            this.recommendedMap = recommendedMap;
        }
    }

    private static final class NpcEntry {
        final String needle;
        final String darkbotName;
        final String defaultMapTemplate;
        final boolean raidBoss;
        final boolean caseSensitive;

        NpcEntry(
                final String needle,
                final String darkbotName,
                final String defaultMapTemplate,
                final boolean raidBoss,
                final boolean caseSensitive
        ) {
            this.needle = needle;
            this.darkbotName = darkbotName;
            this.defaultMapTemplate = defaultMapTemplate;
            this.raidBoss = raidBoss;
            this.caseSensitive = caseSensitive;
        }

        boolean matches(final String raw, final String lower) {
            return this.caseSensitive ? raw.contains(this.needle) : lower.contains(this.needle);
        }
    }

    private static final class BoxMapping {
        final String boxType;
        final String defaultMapTemplate;

        BoxMapping(final String boxType, final String defaultMapTemplate) {
            this.boxType = boxType;
            this.defaultMapTemplate = defaultMapTemplate;
        }
    }
}
