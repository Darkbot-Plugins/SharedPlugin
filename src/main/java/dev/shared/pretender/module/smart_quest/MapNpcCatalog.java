package dev.shared.pretender.module.smart_quest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.shared.pretender.config.SmartQuestConfig;

import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.config.types.BoxInfo;
import eu.darkbot.api.config.types.NpcInfo;
import eu.darkbot.api.game.entities.Box;
import eu.darkbot.api.game.entities.Npc;
import eu.darkbot.api.game.other.EntityInfo;
import eu.darkbot.api.game.other.GameMap;
import eu.darkbot.api.managers.ConfigAPI;
import eu.darkbot.api.managers.EntitiesAPI;
import eu.darkbot.api.managers.OreAPI;
import eu.darkbot.api.managers.StarSystemAPI;
import eu.darkbot.util.StringUtils;

/**
 * Dynamically resolves DarkOrbit map names, NPC targets, and box/ore types from
 * DarkBot's live config tables ({@code loot.npc_infos}, {@code collect.box_infos}),
 * {@link StarSystemAPI}, {@link OreAPI.Ore}, and optional user GUI rules — without
 * static hardcoded NPC or box tables.
 */
public final class MapNpcCatalog {

    private static final Pattern MAP_PATTERN = Pattern.compile(
            "(?i)\\b([123]-[1-8]|4-[1-5]|5-[1-4]|[123]-?BL)\\b"
    );
    private static final Pattern NON_ALNUM_SPACE = Pattern.compile("[^\\p{L}\\p{Nd}]+");
    private static final Pattern ORE_KEY_PATTERN = Pattern.compile("^ore_\\d+$");
    private static final int MIN_MATCH_LEN = 3;
    private static final int MIN_FUZZY_SUBSTRING_LEN = 4;

    private final CatalogSource source;

    private String cachedCustomNpcRaw = "";
    private List<CustomNpcRule> customNpcs = new ArrayList<>();
    private String cachedCustomBoxRaw = "";
    private List<CustomBoxRule> customBoxes = new ArrayList<>();

    private int cachedNpcMapId = Integer.MIN_VALUE;
    private int cachedNpcConfigSize = -1;
    private List<NpcIndexEntry> cachedConfiguredNpcs = Collections.emptyList();

    private int cachedBoxMapId = Integer.MIN_VALUE;
    private int cachedBoxConfigSize = -1;
    private List<BoxIndexEntry> cachedConfiguredBoxes = Collections.emptyList();

    public MapNpcCatalog(
            final ConfigAPI configApi,
            final StarSystemAPI starSystem,
            final EntitiesAPI entities
    ) {
        this(new DarkBotCatalogSource(configApi, starSystem, entities));
    }

    MapNpcCatalog(final CatalogSource source) {
        this.source = source;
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
            final SmartQuestConfig.SafetyConfig safety,
            final String customNpcRules
    ) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        this.refreshCustomNpcs(customNpcRules);
        String cleanDesc = cleanText(text);
        String lowerDesc = cleanDesc.toLowerCase(Locale.ROOT);
        String fuzzyDesc = StringUtils.fuzzyNpcName(text);

        Optional<NpcMatch> custom = this.matchCustomNpc(cleanDesc, lowerDesc, fuzzyDesc, faction);
        if (custom.isPresent()) {
            return custom;
        }
        return this.matchDynamicNpc(text, cleanDesc, lowerDesc, fuzzyDesc, faction, safety);
    }

    public Optional<BoxMatch> matchBoxOrOre(
            final String text,
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety,
            final String customBoxRules
    ) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        this.refreshCustomBoxes(customBoxRules);
        String cleanDesc = cleanText(text);
        String lowerDesc = cleanDesc.toLowerCase(Locale.ROOT);

        for (CustomBoxRule rule : this.customBoxes) {
            if (lowerDesc.contains(rule.keyword) || text.toLowerCase(Locale.ROOT).contains(rule.keyword)) {
                String map = rule.mapTemplate != null
                        ? this.resolveTemplateMap(rule.mapTemplate, faction)
                        : this.resolveDefaultSafeMap(faction, safety);
                return Optional.of(new BoxMatch(rule.boxType, map));
            }
        }

        Optional<BoxMatch> oreMatch = this.matchOreFromApi(lowerDesc, faction, safety);
        if (oreMatch.isPresent()) {
            return oreMatch;
        }
        return this.matchDynamicBox(lowerDesc, faction, safety);
    }

    public Optional<String> checkMapSafety(
            final String mapShortName,
            final EntityInfo.Faction heroFaction,
            final boolean safePveOnly,
            final boolean allowPirateMaps,
            final boolean allowBlMaps
    ) {
        if (mapShortName == null || mapShortName.isEmpty()) {
            return safePveOnly
                    ? Optional.of("No map context in safe PvE mode")
                    : Optional.empty();
        }
        String norm = this.normalizeMapShortName(mapShortName);
        int myFaction = this.factionNumber(heroFaction);
        Optional<GameMap> mapOpt = this.source.findMapByName(norm);

        if (mapOpt.isPresent() && mapOpt.get().isGG()) {
            return Optional.of("GG map " + norm + " skipped");
        }
        if (StarSystemAPI.PIRATE_MAPS.contains(norm)) {
            return !allowPirateMaps ? Optional.of("Pirate map " + norm + " disabled") : Optional.empty();
        }
        if (StarSystemAPI.BLACK_LIGHT_MAPS.contains(norm)) {
            return this.checkBlMapSafety(norm, myFaction, safePveOnly, allowBlMaps);
        }
        if (mapOpt.isPresent() && mapOpt.get().isPvp()) {
            return safePveOnly ? Optional.of("PvP map " + norm + " blocked in safe PvE mode") : Optional.empty();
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

    private Optional<String> checkBlMapSafety(
            final String norm,
            final int myFaction,
            final boolean safePveOnly,
            final boolean allowBlMaps
    ) {
        if (!allowBlMaps) {
            return Optional.of("BL map " + norm + " disabled");
        }
        int mapFaction = Character.digit(norm.charAt(0), 10);
        if (safePveOnly && mapFaction != myFaction) {
            return Optional.of("Enemy BL map " + norm + " blocked in safe PvE mode");
        }
        return Optional.empty();
    }

    private Optional<NpcMatch> matchCustomNpc(
            final String cleanDesc,
            final String lowerDesc,
            final String fuzzyDesc,
            final EntityInfo.Faction faction
    ) {
        for (CustomNpcRule rule : this.customNpcs) {
            if (matchesName(rule.cleanName, rule.lowerName, rule.fuzzyName, false, cleanDesc, lowerDesc, fuzzyDesc)) {
                return Optional.of(new NpcMatch(
                        rule.darkbotName,
                        this.resolveTemplateMap(rule.mapTemplate, faction),
                        false
                ));
            }
        }
        return Optional.empty();
    }

    private Optional<NpcMatch> matchDynamicNpc(
            final String rawDesc,
            final String cleanDesc,
            final String lowerDesc,
            final String fuzzyDesc,
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety
    ) {
        this.refreshConfiguredNpcIndex();
        Set<String> liveNpcs = this.source.getCurrentMapNpcNames();
        NpcCandidate best = null;

        for (NpcIndexEntry entry : this.cachedConfiguredNpcs) {
            best = this.evaluateNpcCandidate(entry, rawDesc, cleanDesc, lowerDesc, fuzzyDesc,
                    faction, safety, liveNpcs, best);
        }
        for (String liveName : liveNpcs) {
            if (liveName == null || liveName.trim().isEmpty() || this.isInConfiguredIndex(liveName)) {
                continue;
            }
            NpcIndexEntry liveEntry = buildNpcIndexEntry(liveName, null);
            if (liveEntry != null) {
                best = this.evaluateNpcCandidate(liveEntry, rawDesc, cleanDesc, lowerDesc, fuzzyDesc,
                        faction, safety, liveNpcs, best);
            }
        }
        if (best == null) {
            return Optional.empty();
        }
        boolean disabled = safety != null && safety.onlyEnabledNpcs
                && best.info != null && !best.info.getShouldKill();
        return Optional.of(new NpcMatch(best.npcName, best.recommendedMap, disabled));
    }

    private NpcCandidate evaluateNpcCandidate(
            final NpcIndexEntry entry,
            final String rawDesc,
            final String cleanDesc,
            final String lowerDesc,
            final String fuzzyDesc,
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety,
            final Set<String> liveNpcs,
            final NpcCandidate currentBest
    ) {
        if (!matchesName(entry.cleanNpc, entry.lowerNpc, entry.fuzzyNpc, entry.caseSensitive,
                cleanDesc, lowerDesc, fuzzyDesc)) {
            return currentBest;
        }
        boolean exactCaseHit = rawDesc.contains(entry.cleanNpc) || cleanDesc.contains(entry.cleanNpc);
        String safeMap = this.selectBestSafeMap(entry.npcName, entry.info, faction, safety, liveNpcs);
        NpcCandidate candidate = new NpcCandidate(
                entry.npcName, entry.info, safeMap, entry.fuzzyNpc.length(), exactCaseHit);
        return (currentBest == null || candidate.isBetterThan(currentBest)) ? candidate : currentBest;
    }

    private void refreshConfiguredNpcIndex() {
        GameMap current = this.source.getCurrentMap();
        int mapId = current != null ? current.getId() : Integer.MIN_VALUE;
        Map<String, NpcInfo> configured = this.source.getNpcInfos();
        int size = configured != null ? configured.size() : 0;
        if (mapId == this.cachedNpcMapId && size == this.cachedNpcConfigSize) {
            return;
        }
        this.cachedNpcMapId = mapId;
        this.cachedNpcConfigSize = size;
        if (configured == null || configured.isEmpty()) {
            this.cachedConfiguredNpcs = Collections.emptyList();
            return;
        }
        List<NpcIndexEntry> built = new ArrayList<>(configured.size());
        for (Map.Entry<String, NpcInfo> entry : configured.entrySet()) {
            NpcIndexEntry indexed = buildNpcIndexEntry(entry.getKey(), entry.getValue());
            if (indexed != null) {
                built.add(indexed);
            }
        }
        this.cachedConfiguredNpcs = built;
    }

    private boolean isInConfiguredIndex(final String npcName) {
        Map<String, NpcInfo> configured = this.source.getNpcInfos();
        return configured != null && configured.containsKey(npcName);
    }

    private static NpcIndexEntry buildNpcIndexEntry(final String npcName, final NpcInfo info) {
        if (npcName == null || npcName.trim().isEmpty()) {
            return null;
        }
        String fuzzyNpc = info != null && info.getFuzzyName() != null
                ? info.getFuzzyName()
                : StringUtils.fuzzyNpcName(npcName);
        if (fuzzyNpc.length() < MIN_MATCH_LEN) {
            return null;
        }
        String cleanNpc = cleanText(npcName);
        return new NpcIndexEntry(
                npcName,
                info,
                cleanNpc,
                cleanNpc.toLowerCase(Locale.ROOT),
                fuzzyNpc,
                npcName.contains("StreuneR")
        );
    }

    private String selectBestSafeMap(
            final String npcName,
            final NpcInfo info,
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety,
            final Set<String> liveNpcs
    ) {
        Set<Integer> mapIds = new LinkedHashSet<>();
        if (info != null && info.getMapIds() != null) {
            mapIds.addAll(info.getMapIds());
        }
        GameMap current = this.source.getCurrentMap();
        if (current != null && liveNpcs.contains(npcName)) {
            mapIds.add(current.getId());
        }
        if (mapIds.isEmpty()) {
            return null;
        }
        int myFaction = this.factionNumber(faction);
        boolean safePve = safety == null || safety.safePveOnly;
        boolean allowPirate = safety != null && safety.allowPirateMaps;
        boolean allowBl = safety == null || safety.allowBlMaps;

        GameMap bestMap = null;
        int bestRank = Integer.MAX_VALUE;
        for (Integer mapId : mapIds) {
            Optional<GameMap> mapOpt = this.source.findMapById(mapId);
            if (mapOpt.isEmpty()) {
                continue;
            }
            GameMap map = mapOpt.get();
            if (map.isGG() || !this.source.isAccessible(map)) {
                continue;
            }
            String shortName = this.normalizeMapShortName(map.getShortName());
            if (this.checkMapSafety(shortName, faction, safePve, allowPirate, allowBl).isPresent()) {
                continue;
            }
            int rank = this.rankMapPreference(map, shortName, myFaction, current);
            if (bestMap == null || rank < bestRank || (rank == bestRank && map.getId() < bestMap.getId())) {
                bestMap = map;
                bestRank = rank;
            }
        }
        return bestMap != null ? this.normalizeMapShortName(bestMap.getShortName()) : null;
    }

    private int rankMapPreference(
            final GameMap map,
            final String shortName,
            final int myFaction,
            final GameMap current
    ) {
        int currentBonus = (current != null && current.getId() == map.getId()) ? 0 : 1;
        if (shortName != null && shortName.matches(myFaction + "-[1-8]")) {
            return currentBonus;
        }
        if (shortName != null && shortName.equals(myFaction + "BL")) {
            return 10 + currentBonus;
        }
        if (StarSystemAPI.PIRATE_MAPS.contains(shortName)) {
            return 20 + currentBonus;
        }
        return 30 + currentBonus;
    }

    private Optional<BoxMatch> matchOreFromApi(
            final String lowerDesc,
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety
    ) {
        for (OreAPI.Ore ore : OreAPI.Ore.values()) {
            String oreName = ore.getName().toLowerCase(Locale.ROOT);
            if (containsWord(lowerDesc, oreName)) {
                String map = this.resolveDefaultSafeMap(faction, safety);
                return Optional.of(new BoxMatch("ore_" + ore.getId(), map));
            }
        }
        return Optional.empty();
    }

    private Optional<BoxMatch> matchDynamicBox(
            final String lowerDesc,
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety
    ) {
        this.refreshConfiguredBoxIndex();
        String bestType = null;
        int bestLen = 0;

        for (BoxIndexEntry entry : this.cachedConfiguredBoxes) {
            if (containsPhraseOrPlural(lowerDesc, entry.readable) && entry.readable.length() > bestLen) {
                bestType = entry.boxType;
                bestLen = entry.readable.length();
            }
        }
        for (String liveType : this.source.getCurrentMapBoxTypes()) {
            BoxIndexEntry entry = buildBoxIndexEntry(liveType);
            if (entry != null && containsPhraseOrPlural(lowerDesc, entry.readable)
                    && entry.readable.length() > bestLen) {
                bestType = entry.boxType;
                bestLen = entry.readable.length();
            }
        }
        if (bestType == null) {
            return Optional.empty();
        }
        return Optional.of(new BoxMatch(bestType, this.resolveDefaultSafeMap(faction, safety)));
    }

    private void refreshConfiguredBoxIndex() {
        GameMap current = this.source.getCurrentMap();
        int mapId = current != null ? current.getId() : Integer.MIN_VALUE;
        Collection<String> configured = this.source.getBoxTypes();
        int size = configured != null ? configured.size() : 0;
        if (mapId == this.cachedBoxMapId && size == this.cachedBoxConfigSize) {
            return;
        }
        this.cachedBoxMapId = mapId;
        this.cachedBoxConfigSize = size;
        if (configured == null || configured.isEmpty()) {
            this.cachedConfiguredBoxes = Collections.emptyList();
            return;
        }
        List<BoxIndexEntry> built = new ArrayList<>(configured.size());
        for (String type : configured) {
            BoxIndexEntry entry = buildBoxIndexEntry(type);
            if (entry != null) {
                built.add(entry);
            }
        }
        this.cachedConfiguredBoxes = built;
    }

    private static BoxIndexEntry buildBoxIndexEntry(final String type) {
        if (type == null || type.isEmpty() || ORE_KEY_PATTERN.matcher(type).matches()) {
            return null;
        }
        String readable = cleanText(type.replace('_', ' ')).toLowerCase(Locale.ROOT);
        if (readable.length() < MIN_FUZZY_SUBSTRING_LEN) {
            return null;
        }
        return new BoxIndexEntry(type, readable);
    }

    private String resolveDefaultSafeMap(
            final EntityInfo.Faction faction,
            final SmartQuestConfig.SafetyConfig safety
    ) {
        boolean safePve = safety == null || safety.safePveOnly;
        boolean allowPirate = safety != null && safety.allowPirateMaps;
        boolean allowBl = safety == null || safety.allowBlMaps;

        GameMap working = this.source.getWorkingMap();
        if (working != null && !working.isGG() && this.source.isAccessible(working)) {
            String shortName = this.normalizeMapShortName(working.getShortName());
            if (this.checkMapSafety(shortName, faction, safePve, allowPirate, allowBl).isEmpty()) {
                return shortName;
            }
        }
        int idx = Math.max(0, Math.min(StarSystemAPI.HOME_MAPS.size() - 1, this.factionNumber(faction) - 1));
        return StarSystemAPI.HOME_MAPS.get(idx);
    }

    private void refreshCustomNpcs(final String rawRules) {
        String safe = rawRules == null ? "" : rawRules.trim();
        if (safe.equals(this.cachedCustomNpcRaw)) {
            return;
        }
        this.cachedCustomNpcRaw = safe;
        List<CustomNpcRule> parsed = new ArrayList<>();
        if (!safe.isEmpty()) {
            for (String token : safe.split("[;\\r\\n]+")) {
                String[] kv = token.split("=", 2);
                if (kv.length == 2 && !kv[0].trim().isEmpty() && !kv[1].trim().isEmpty()) {
                    parsed.add(new CustomNpcRule(kv[0].trim(), kv[1].trim()));
                }
            }
        }
        parsed.sort(Comparator.comparingInt((CustomNpcRule r) -> r.fuzzyName.length()).reversed());
        this.customNpcs = parsed;
    }

    private void refreshCustomBoxes(final String rawRules) {
        String safe = rawRules == null ? "" : rawRules.trim();
        if (safe.equals(this.cachedCustomBoxRaw)) {
            return;
        }
        this.cachedCustomBoxRaw = safe;
        List<CustomBoxRule> parsed = new ArrayList<>();
        if (!safe.isEmpty()) {
            for (String token : safe.split("[;\\r\\n]+")) {
                String[] kv = token.split("=", 2);
                if (kv.length == 2 && !kv[0].trim().isEmpty() && !kv[1].trim().isEmpty()) {
                    String keyword = kv[0].trim().toLowerCase(Locale.ROOT);
                    String[] boxAndMap = kv[1].trim().split("@", 2);
                    String boxType = boxAndMap[0].trim();
                    String map = boxAndMap.length == 2 && !boxAndMap[1].trim().isEmpty()
                            ? boxAndMap[1].trim()
                            : null;
                    if (!boxType.isEmpty()) {
                        parsed.add(new CustomBoxRule(keyword, boxType, map));
                    }
                }
            }
        }
        parsed.sort(Comparator.comparingInt((CustomBoxRule r) -> r.keyword.length()).reversed());
        this.customBoxes = parsed;
    }

    private static boolean matchesName(
            final String cleanNeedle,
            final String lowerNeedle,
            final String fuzzyNeedle,
            final boolean caseSensitive,
            final String cleanDesc,
            final String lowerDesc,
            final String fuzzyDesc
    ) {
        if (caseSensitive) {
            return containsWord(cleanDesc, cleanNeedle) || fuzzyDesc.contains(fuzzyNeedle);
        }
        if (containsWord(lowerDesc, lowerNeedle)) {
            return true;
        }
        return fuzzyNeedle.length() >= MIN_FUZZY_SUBSTRING_LEN && fuzzyDesc.contains(fuzzyNeedle);
    }

    private static boolean containsWord(final String haystack, final String needle) {
        if (needle.isEmpty() || haystack.length() < needle.length()) {
            return false;
        }
        int idx = haystack.indexOf(needle);
        while (idx >= 0) {
            boolean startOk = idx == 0 || !Character.isLetterOrDigit(haystack.charAt(idx - 1));
            int end = idx + needle.length();
            boolean endOk = end == haystack.length() || !Character.isLetterOrDigit(haystack.charAt(end));
            if (startOk && endOk) {
                return true;
            }
            idx = haystack.indexOf(needle, idx + 1);
        }
        return false;
    }

    private static boolean containsPhraseOrPlural(final String lowerDesc, final String phrase) {
        if (containsWord(lowerDesc, phrase)) {
            return true;
        }
        return containsWord(lowerDesc, phrase + "s") || containsWord(lowerDesc, phrase + "es");
    }

    private static String cleanText(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return NON_ALNUM_SPACE.matcher(raw).replaceAll(" ").trim();
    }

    public static final class NpcMatch {
        public final String darkbotName;
        public final String recommendedMap;
        public final boolean disabledByConfig;

        public NpcMatch(final String darkbotName, final String recommendedMap, final boolean disabledByConfig) {
            this.darkbotName = darkbotName;
            this.recommendedMap = recommendedMap;
            this.disabledByConfig = disabledByConfig;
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

    interface CatalogSource {
        Map<String, NpcInfo> getNpcInfos();

        Collection<String> getBoxTypes();

        Set<String> getCurrentMapNpcNames();

        Set<String> getCurrentMapBoxTypes();

        Optional<GameMap> findMapById(int mapId);

        Optional<GameMap> findMapByName(String shortName);

        boolean isAccessible(GameMap map);

        GameMap getCurrentMap();

        GameMap getWorkingMap();
    }

    private static final class DarkBotCatalogSource implements CatalogSource {
        private final ConfigSetting<Map<String, NpcInfo>> npcInfosSetting;
        private final ConfigSetting<Map<String, BoxInfo>> boxInfosSetting;
        private final ConfigSetting<Integer> workingMapSetting;
        private final StarSystemAPI starSystem;
        private final EntitiesAPI entities;

        DarkBotCatalogSource(
                final ConfigAPI configApi,
                final StarSystemAPI starSystem,
                final EntitiesAPI entities
        ) {
            this.npcInfosSetting = configApi.requireConfig("loot.npc_infos");
            this.boxInfosSetting = configApi.requireConfig("collect.box_infos");
            this.workingMapSetting = configApi.requireConfig("general.working_map");
            this.starSystem = starSystem;
            this.entities = entities;
        }

        @Override
        public Map<String, NpcInfo> getNpcInfos() {
            Map<String, NpcInfo> value = this.npcInfosSetting.getValue();
            return value != null ? value : Collections.emptyMap();
        }

        @Override
        public Collection<String> getBoxTypes() {
            Map<String, BoxInfo> value = this.boxInfosSetting.getValue();
            return value != null ? value.keySet() : Collections.emptySet();
        }

        @Override
        public Set<String> getCurrentMapNpcNames() {
            Set<String> names = new LinkedHashSet<>();
            for (Npc npc : this.entities.getNpcs()) {
                if (npc != null && npc.getEntityInfo() != null && npc.getEntityInfo().getUsername() != null) {
                    names.add(npc.getEntityInfo().getUsername());
                }
            }
            return names;
        }

        @Override
        public Set<String> getCurrentMapBoxTypes() {
            Set<String> types = new LinkedHashSet<>();
            for (Box box : this.entities.getBoxes()) {
                if (box != null && box.getTypeName() != null) {
                    types.add(box.getTypeName());
                }
            }
            return types;
        }

        @Override
        public Optional<GameMap> findMapById(final int mapId) {
            return this.starSystem.findMap(mapId);
        }

        @Override
        public Optional<GameMap> findMapByName(final String shortName) {
            return this.starSystem.findMap(shortName);
        }

        @Override
        public boolean isAccessible(final GameMap map) {
            return map != null && this.starSystem.isAccessible(map);
        }

        @Override
        public GameMap getCurrentMap() {
            return this.starSystem.getCurrentMap();
        }

        @Override
        public GameMap getWorkingMap() {
            Integer id = this.workingMapSetting.getValue();
            return id != null ? this.starSystem.findMap(id).orElse(null) : null;
        }
    }

    private static final class NpcIndexEntry {
        final String npcName;
        final NpcInfo info;
        final String cleanNpc;
        final String lowerNpc;
        final String fuzzyNpc;
        final boolean caseSensitive;

        NpcIndexEntry(
                final String npcName,
                final NpcInfo info,
                final String cleanNpc,
                final String lowerNpc,
                final String fuzzyNpc,
                final boolean caseSensitive
        ) {
            this.npcName = npcName;
            this.info = info;
            this.cleanNpc = cleanNpc;
            this.lowerNpc = lowerNpc;
            this.fuzzyNpc = fuzzyNpc;
            this.caseSensitive = caseSensitive;
        }
    }

    private static final class BoxIndexEntry {
        final String boxType;
        final String readable;

        BoxIndexEntry(final String boxType, final String readable) {
            this.boxType = boxType;
            this.readable = readable;
        }
    }

    private static final class NpcCandidate {
        final String npcName;
        final NpcInfo info;
        final String recommendedMap;
        final int fuzzyLength;
        final boolean exactCase;

        NpcCandidate(
                final String npcName,
                final NpcInfo info,
                final String recommendedMap,
                final int fuzzyLength,
                final boolean exactCase
        ) {
            this.npcName = npcName;
            this.info = info;
            this.recommendedMap = recommendedMap;
            this.fuzzyLength = fuzzyLength;
            this.exactCase = exactCase;
        }

        boolean isBetterThan(final NpcCandidate other) {
            if (this.fuzzyLength != other.fuzzyLength) {
                return this.fuzzyLength > other.fuzzyLength;
            }
            if (this.exactCase != other.exactCase) {
                return this.exactCase;
            }
            return this.recommendedMap != null && other.recommendedMap == null;
        }
    }

    private static final class CustomNpcRule {
        final String darkbotName;
        final String mapTemplate;
        final String cleanName;
        final String lowerName;
        final String fuzzyName;

        CustomNpcRule(final String darkbotName, final String mapTemplate) {
            this.darkbotName = darkbotName;
            this.mapTemplate = mapTemplate;
            this.cleanName = cleanText(darkbotName);
            this.lowerName = this.cleanName.toLowerCase(Locale.ROOT);
            this.fuzzyName = StringUtils.fuzzyNpcName(darkbotName);
        }
    }

    private static final class CustomBoxRule {
        final String keyword;
        final String boxType;
        final String mapTemplate;

        CustomBoxRule(final String keyword, final String boxType, final String mapTemplate) {
            this.keyword = keyword;
            this.boxType = boxType;
            this.mapTemplate = mapTemplate;
        }
    }
}
