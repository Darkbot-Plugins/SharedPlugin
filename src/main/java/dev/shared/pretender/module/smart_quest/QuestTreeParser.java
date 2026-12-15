package dev.shared.pretender.module.smart_quest;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.shared.pretender.config.SmartQuestConfig;

import eu.darkbot.api.game.other.EntityInfo;
import eu.darkbot.api.managers.QuestAPI;
import eu.darkbot.api.managers.QuestAPI.Requirement.RequirementType;

/**
 * Parses a QuestAPI quest requirement tree in execution order (isEnabled && !isCompleted),
 * inheriting enabled map and avoid-death constraints from parent nodes.
 */
public final class QuestTreeParser {

    private static final double MIN_UNAMBIGUOUS_COORD = 250.0;

    private static final Pattern COORDS_PATTERN = Pattern.compile(
            "(?i)(?:x\\s*[:=]?\\s*(\\d{1,5})\\s*[,;/\\s]+y\\s*[:=]?\\s*(\\d{1,5})|\\b(\\d{1,5})\\s*[/;:]\\s*(\\d{1,5})\\b)"
    );

    private static final Set<RequirementType> PVP_TYPES = EnumSet.of(
            RequirementType.KILL_PLAYERS,
            RequirementType.DAMAGE_PLAYERS,
            RequirementType.DAMAGE_ENEMY_PLAYERS,
            RequirementType.STEAL
    );

    private static final Set<RequirementType> PASSIVE_TYPES = EnumSet.of(
            RequirementType.AVOID_DEATH,
            RequirementType.AVOID_DAMAGE,
            RequirementType.AVOID_DAMAGE_NPCS,
            RequirementType.AVOID_DAMAGE_PLAYERS,
            RequirementType.AVOID_KILL_NPC,
            RequirementType.AVOID_KILL_NPCS,
            RequirementType.AVOID_KILL_PLAYERS,
            RequirementType.AVOID_JUMP,
            RequirementType.SAVE_AMMUNITION,
            RequirementType.DURING_EVENT,
            RequirementType.EMPTY
    );

    private final MapNpcCatalog catalog;

    public QuestTreeParser(final MapNpcCatalog catalog) {
        this.catalog = catalog;
    }

    public QuestPlan parse(
            final QuestAPI.Quest quest,
            final EntityInfo.Faction heroFaction,
            final String currentMapShortName,
            final SmartQuestConfig config
    ) {
        if (quest == null || quest.isCompleted()) {
            return new QuestPlan(-1, "", List.of(), true, "Quest completed");
        }
        SmartQuestConfig cfg = this.sanitizeConfig(config);
        String normalizedCurrentMap = this.catalog.normalizeMapShortName(currentMapShortName);
        ParseContext ctx = this.buildRootContext(quest, heroFaction, normalizedCurrentMap, cfg);
        List<QuestStep> steps = new ArrayList<>();

        List<? extends QuestAPI.Requirement> roots = quest.getRequirements();
        if (roots != null) {
            for (QuestAPI.Requirement req : roots) {
                this.collectSteps(req, ctx.rootMap, ctx.avoidDeath, ctx, steps);
            }
        }
        return this.finalizePlan(quest, steps);
    }

    private SmartQuestConfig sanitizeConfig(final SmartQuestConfig config) {
        SmartQuestConfig cfg = config != null ? config : new SmartQuestConfig();
        if (cfg.safety == null) {
            cfg.safety = new SmartQuestConfig.SafetyConfig();
        }
        if (cfg.custom == null) {
            cfg.custom = new SmartQuestConfig.CustomCatalogConfig();
        }
        if (cfg.other == null) {
            cfg.other = new SmartQuestConfig.OtherConfig();
        }
        return cfg;
    }

    private ParseContext buildRootContext(
            final QuestAPI.Quest quest,
            final EntityInfo.Faction faction,
            final String currentMapShortName,
            final SmartQuestConfig cfg
    ) {
        String rootMap = this.catalog.extractMapFromText(quest.getDescription()).orElse(null);
        boolean avoidDeath = false;
        List<? extends QuestAPI.Requirement> roots = quest.getRequirements();
        if (roots != null) {
            for (QuestAPI.Requirement req : roots) {
                if (req == null || req.isCompleted() || !req.isEnabled()) {
                    continue;
                }
                RequirementType type = req.getRequirementType();
                if (type == RequirementType.AVOID_DEATH) {
                    avoidDeath = true;
                } else if (rootMap == null && (type == RequirementType.MAP || type == RequirementType.VISIT_MAP)) {
                    rootMap = this.catalog.extractMapFromText(req.getDescription()).orElse(null);
                }
            }
        }
        return new ParseContext(faction, currentMapShortName, cfg, rootMap, avoidDeath);
    }

    private QuestPlan finalizePlan(final QuestAPI.Quest quest, final List<QuestStep> steps) {
        if (steps.isEmpty()) {
            return new QuestPlan(quest.getId(), quest.getTitle(), steps, false, "No supported active objectives");
        }
        QuestStep first = steps.get(0);
        if (first.isSafeAndActionable()) {
            return new QuestPlan(quest.getId(), quest.getTitle(), steps, true, null);
        }
        String reason = first.getUnsafeReason() != null
                ? first.getUnsafeReason()
                : "Leading objective is not actionable";
        return new QuestPlan(quest.getId(), quest.getTitle(), steps, false, reason);
    }

    private void collectSteps(
            final QuestAPI.Requirement req,
            final String parentMap,
            final boolean parentAvoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        if (req == null || req.isCompleted() || !req.isEnabled()) {
            return;
        }
        String desc = req.getDescription() != null ? req.getDescription() : "";
        String effectiveMap = this.catalog.extractMapFromText(desc).orElse(parentMap);
        boolean effectiveAvoid = parentAvoidDeath || req.getRequirementType() == RequirementType.AVOID_DEATH;

        if (this.collectChildSteps(req, effectiveMap, effectiveAvoid, ctx, out)) {
            return;
        }
        RequirementType type = req.getRequirementType();
        if (PASSIVE_TYPES.contains(type)) {
            return;
        }
        this.parseLeafRequirement(req, type, desc, effectiveMap, effectiveAvoid, ctx, out);
    }

    private boolean collectChildSteps(
            final QuestAPI.Requirement req,
            final String effectiveMap,
            final boolean effectiveAvoid,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        List<? extends QuestAPI.Requirement> children = req.getRequirements();
        if (children == null || children.isEmpty()) {
            return false;
        }
        int before = out.size();
        for (QuestAPI.Requirement child : children) {
            this.collectSteps(child, effectiveMap, effectiveAvoid, ctx, out);
        }
        return out.size() > before;
    }

    private void parseLeafRequirement(
            final QuestAPI.Requirement req,
            final RequirementType type,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        if (ctx.cfg.safety.safePveOnly && PVP_TYPES.contains(type)) {
            out.add(this.unsafeStep(order, desc, "PvP objective skipped in safe PvE mode", avoidDeath));
            return;
        }
        if (type == RequirementType.KILL_NPC || type == RequirementType.KILL_NPCS
                || type == RequirementType.DAMAGE_NPCS || type == RequirementType.DAMAGE) {
            Optional<MapNpcCatalog.NpcMatch> npcOpt = this.catalog.matchNpc(
                    desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customNpcMaps);
            this.addMatchedNpcStep(req, type, desc, effectiveMap, avoidDeath, ctx, npcOpt, out);
            return;
        }
        if (type == RequirementType.COLLECT || type == RequirementType.COLLECT_BONUS_BOX_TYPE
                || type == RequirementType.SALVAGE) {
            Optional<MapNpcCatalog.BoxMatch> boxOpt = this.catalog.matchBoxOrOre(
                    desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customBoxMaps);
            this.addMatchedBoxStep(req, desc, effectiveMap, avoidDeath, ctx, boxOpt, out);
            return;
        }
        if (type == RequirementType.VISIT_MAP || type == RequirementType.MAP || type == RequirementType.MAP_DIVERSE) {
            this.addVisitMapStep(req, desc, effectiveMap, avoidDeath, ctx, out);
            return;
        }
        if (type == RequirementType.COORDINATES || type == RequirementType.PROXIMITY) {
            this.addCoordinatesStep(req, desc, effectiveMap, avoidDeath, ctx, out);
            return;
        }
        this.addMiscOrFallbackStep(req, type, desc, effectiveMap, avoidDeath, ctx, out);
    }

    private void addMatchedNpcStep(
            final QuestAPI.Requirement req,
            final RequirementType type,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final Optional<MapNpcCatalog.NpcMatch> npcOpt,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        if (npcOpt.isEmpty()) {
            out.add(this.unsafeStep(order, desc, "Unrecognized NPC: " + desc, avoidDeath));
            return;
        }
        MapNpcCatalog.NpcMatch npc = npcOpt.get();
        if (npc.disabledByConfig) {
            out.add(this.unsafeStep(order, desc, "NPC disabled in DarkBot config: " + npc.darkbotName, avoidDeath));
            return;
        }
        String mapToUse = effectiveMap != null ? effectiveMap : npc.recommendedMap;
        if (mapToUse == null) {
            out.add(this.unsafeStep(order, desc, "No safe map known for NPC: " + npc.darkbotName, avoidDeath));
            return;
        }
        Optional<String> mapUnsafe = this.checkMap(mapToUse, ctx);
        if (mapUnsafe.isPresent()) {
            out.add(this.unsafeStep(order, desc, mapUnsafe.get(), avoidDeath));
            return;
        }
        QuestActionType action = (type == RequirementType.DAMAGE_NPCS || type == RequirementType.DAMAGE)
                ? QuestActionType.DAMAGE_NPC
                : QuestActionType.KILL_NPC;
        out.add(new QuestStep(order, action, npc.darkbotName, mapToUse,
                0, 0, req.getProgress(), req.getGoal(), avoidDeath, desc, null));
    }

    private void addMatchedBoxStep(
            final QuestAPI.Requirement req,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final Optional<MapNpcCatalog.BoxMatch> boxOpt,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        if (boxOpt.isEmpty()) {
            out.add(this.unsafeStep(order, desc, "Unrecognized collection target: " + desc, avoidDeath));
            return;
        }
        MapNpcCatalog.BoxMatch box = boxOpt.get();
        String mapToUse = effectiveMap != null ? effectiveMap : box.recommendedMap;
        if (mapToUse == null) {
            out.add(this.unsafeStep(order, desc, "No safe map known for box: " + box.boxType, avoidDeath));
            return;
        }
        Optional<String> mapUnsafe = this.checkMap(mapToUse, ctx);
        if (mapUnsafe.isPresent()) {
            out.add(this.unsafeStep(order, desc, mapUnsafe.get(), avoidDeath));
            return;
        }
        out.add(new QuestStep(order, QuestActionType.COLLECT_BOX, box.boxType, mapToUse,
                0, 0, req.getProgress(), req.getGoal(), avoidDeath, desc, null));
    }

    private void addVisitMapStep(
            final QuestAPI.Requirement req,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        if (effectiveMap == null) {
            out.add(this.unsafeStep(order, desc, "No target map specified: " + desc, avoidDeath));
            return;
        }
        Optional<String> mapUnsafe = this.checkMap(effectiveMap, ctx);
        if (mapUnsafe.isPresent()) {
            out.add(this.unsafeStep(order, desc, mapUnsafe.get(), avoidDeath));
            return;
        }
        out.add(new QuestStep(order, QuestActionType.VISIT_MAP, effectiveMap, effectiveMap,
                0, 0, req.getProgress(), req.getGoal(), avoidDeath, desc, null));
    }

    private void addCoordinatesStep(
            final QuestAPI.Requirement req,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        CoordParseResult parsed = this.parseCoordinates(desc);
        if (parsed.status == CoordStatus.NOT_FOUND) {
            out.add(this.unsafeStep(order, desc, "Coordinates not found: " + desc, avoidDeath));
            return;
        }
        if (parsed.status == CoordStatus.AMBIGUOUS) {
            out.add(this.unsafeStep(order, desc, "Ambiguous coordinates: " + desc, avoidDeath));
            return;
        }
        Optional<String> mapUnsafe = this.checkMap(effectiveMap, ctx);
        if (mapUnsafe.isPresent()) {
            out.add(this.unsafeStep(order, desc, mapUnsafe.get(), avoidDeath));
            return;
        }
        out.add(new QuestStep(order, QuestActionType.MOVE_COORDINATES, "Coordinates", effectiveMap,
                parsed.x, parsed.y, req.getProgress(), req.getGoal(), avoidDeath, desc, null));
    }

    private void addMiscOrFallbackStep(
            final QuestAPI.Requirement req,
            final RequirementType type,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        if (type == RequirementType.DISTANCE || type == RequirementType.TRAVEL) {
            String mapToUse = effectiveMap != null ? effectiveMap : this.catalog.resolveTemplateMap("X-2", ctx.faction);
            this.addCheckedSimpleStep(order, QuestActionType.TRAVEL_DISTANCE, "Distance", mapToUse, req, desc, avoidDeath, ctx, out);
            return;
        }
        if (type == RequirementType.JUMP) {
            this.addCheckedSimpleStep(order, QuestActionType.JUMP_PORTAL, "Portal", effectiveMap, req, desc, avoidDeath, ctx, out);
            return;
        }
        if (type == RequirementType.TIMER || type == RequirementType.ENDURANCE) {
            this.addCheckedSimpleStep(order, QuestActionType.WAIT_TIMER, "Timer", effectiveMap, req, desc, avoidDeath, ctx, out);
            return;
        }
        Optional<MapNpcCatalog.NpcMatch> npcOpt = this.catalog.matchNpc(
                desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customNpcMaps);
        if (npcOpt.isPresent()) {
            this.addMatchedNpcStep(req, RequirementType.KILL_NPC, desc, effectiveMap, avoidDeath, ctx, npcOpt, out);
            return;
        }
        Optional<MapNpcCatalog.BoxMatch> boxOpt = this.catalog.matchBoxOrOre(
                desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customBoxMaps);
        if (boxOpt.isPresent()) {
            this.addMatchedBoxStep(req, desc, effectiveMap, avoidDeath, ctx, boxOpt, out);
            return;
        }
        out.add(this.unsafeStep(order, desc, "Unsupported objective (" + type + ")", avoidDeath));
    }

    private void addCheckedSimpleStep(
            final int order,
            final QuestActionType actionType,
            final String label,
            final String mapToUse,
            final QuestAPI.Requirement req,
            final String desc,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        Optional<String> mapUnsafe = this.checkMap(mapToUse, ctx);
        if (mapUnsafe.isPresent()) {
            out.add(this.unsafeStep(order, desc, mapUnsafe.get(), avoidDeath));
            return;
        }
        out.add(new QuestStep(order, actionType, label, mapToUse,
                0, 0, req.getProgress(), req.getGoal(), avoidDeath, desc, null));
    }

    private Optional<String> checkMap(final String mapShortName, final ParseContext ctx) {
        String toCheck = (mapShortName != null && !mapShortName.isEmpty())
                ? mapShortName
                : ctx.currentMapShortName;
        if (toCheck == null || toCheck.isEmpty()) {
            return ctx.cfg.safety.safePveOnly
                    ? Optional.of("No map context in safe PvE mode")
                    : Optional.empty();
        }
        return this.catalog.checkMapSafety(
                toCheck,
                ctx.faction,
                ctx.cfg.safety.safePveOnly,
                ctx.cfg.safety.allowPirateMaps,
                ctx.cfg.safety.allowBlMaps
        );
    }

    private QuestStep unsafeStep(final int order, final String desc, final String reason, final boolean avoidDeath) {
        return new QuestStep(order, QuestActionType.UNSUPPORTED_OR_UNSAFE, null, null,
                0, 0, 0, 0, avoidDeath, desc, reason);
    }

    public Optional<double[]> extractCoordinates(final String text) {
        CoordParseResult parsed = this.parseCoordinates(text);
        if (parsed.status != CoordStatus.VALID) {
            return Optional.empty();
        }
        return Optional.of(new double[]{parsed.x, parsed.y});
    }

    private CoordParseResult parseCoordinates(final String text) {
        if (text == null || text.isEmpty()) {
            return CoordParseResult.notFound();
        }
        Matcher m = COORDS_PATTERN.matcher(text);
        if (!m.find()) {
            return CoordParseResult.notFound();
        }
        String sx = m.group(1) != null ? m.group(1) : m.group(3);
        String sy = m.group(2) != null ? m.group(2) : m.group(4);
        double x = Double.parseDouble(sx);
        double y = Double.parseDouble(sy);
        if (x <= MIN_UNAMBIGUOUS_COORD && y <= MIN_UNAMBIGUOUS_COORD) {
            return CoordParseResult.ambiguous();
        }
        return CoordParseResult.valid(x, y);
    }

    private enum CoordStatus {
        VALID,
        AMBIGUOUS,
        NOT_FOUND
    }

    private static final class CoordParseResult {
        final CoordStatus status;
        final double x;
        final double y;

        private CoordParseResult(final CoordStatus status, final double x, final double y) {
            this.status = status;
            this.x = x;
            this.y = y;
        }

        static CoordParseResult valid(final double x, final double y) {
            return new CoordParseResult(CoordStatus.VALID, x, y);
        }

        static CoordParseResult ambiguous() {
            return new CoordParseResult(CoordStatus.AMBIGUOUS, 0, 0);
        }

        static CoordParseResult notFound() {
            return new CoordParseResult(CoordStatus.NOT_FOUND, 0, 0);
        }
    }

    private static final class ParseContext {
        final EntityInfo.Faction faction;
        final String currentMapShortName;
        final SmartQuestConfig cfg;
        final String rootMap;
        final boolean avoidDeath;

        ParseContext(
                final EntityInfo.Faction faction,
                final String currentMapShortName,
                final SmartQuestConfig cfg,
                final String rootMap,
                final boolean avoidDeath
        ) {
            this.faction = faction;
            this.currentMapShortName = currentMapShortName;
            this.cfg = cfg;
            this.rootMap = rootMap;
            this.avoidDeath = avoidDeath;
        }
    }
}
