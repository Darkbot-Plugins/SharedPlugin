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

    private static final Pattern COORDS_PATTERN = Pattern.compile(
            "(?i)(?:x\\s*[:=]?\\s*(\\d{1,5})\\s*[,;/\\s]+y\\s*[:=]?\\s*(\\d{1,5})|\\b(\\d{1,3})\\s*[/;:]\\s*(\\d{1,3})\\b)"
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
            final SmartQuestConfig config
    ) {
        if (quest == null || quest.isCompleted()) {
            return new QuestPlan(-1, "", List.of(), true, "Quest completed");
        }
        SmartQuestConfig cfg = this.sanitizeConfig(config);
        ParseContext ctx = this.buildRootContext(quest, heroFaction, cfg);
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
        return new ParseContext(faction, cfg, rootMap, avoidDeath);
    }

    private QuestPlan finalizePlan(final QuestAPI.Quest quest, final List<QuestStep> steps) {
        String firstUnsafeReason = null;
        boolean hasSafeStep = false;
        for (QuestStep step : steps) {
            if (step.isSafeAndActionable()) {
                hasSafeStep = true;
            } else if (firstUnsafeReason == null && step.getUnsafeReason() != null) {
                firstUnsafeReason = step.getUnsafeReason();
            }
        }
        if (hasSafeStep) {
            return new QuestPlan(quest.getId(), quest.getTitle(), steps, true, null);
        }
        String reason = firstUnsafeReason != null ? firstUnsafeReason : "No supported active objectives";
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
            this.addNpcStep(req, type, desc, effectiveMap, avoidDeath, ctx, out);
            return;
        }
        if (type == RequirementType.COLLECT || type == RequirementType.COLLECT_BONUS_BOX_TYPE
                || type == RequirementType.SALVAGE) {
            this.addCollectStep(req, desc, effectiveMap, avoidDeath, ctx, out);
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

    private void addNpcStep(
            final QuestAPI.Requirement req,
            final RequirementType type,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        Optional<MapNpcCatalog.NpcMatch> npcOpt = this.catalog.matchNpc(
                desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customNpcMaps);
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

    private void addCollectStep(
            final QuestAPI.Requirement req,
            final String desc,
            final String effectiveMap,
            final boolean avoidDeath,
            final ParseContext ctx,
            final List<QuestStep> out
    ) {
        int order = out.size() + 1;
        Optional<MapNpcCatalog.BoxMatch> boxOpt = this.catalog.matchBoxOrOre(
                desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customBoxMaps);
        if (boxOpt.isEmpty()) {
            out.add(this.unsafeStep(order, desc, "Unrecognized collection target: " + desc, avoidDeath));
            return;
        }
        MapNpcCatalog.BoxMatch box = boxOpt.get();
        String mapToUse = effectiveMap != null ? effectiveMap : box.recommendedMap;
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
        Optional<double[]> xy = this.extractCoordinates(desc);
        if (xy.isEmpty()) {
            out.add(this.unsafeStep(order, desc, "Coordinates not found: " + desc, avoidDeath));
            return;
        }
        Optional<String> mapUnsafe = this.checkMap(effectiveMap, ctx);
        if (mapUnsafe.isPresent()) {
            out.add(this.unsafeStep(order, desc, mapUnsafe.get(), avoidDeath));
            return;
        }
        double[] coords = xy.get();
        out.add(new QuestStep(order, QuestActionType.MOVE_COORDINATES, "Coordinates", effectiveMap,
                coords[0], coords[1], req.getProgress(), req.getGoal(), avoidDeath, desc, null));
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
        if (this.catalog.matchNpc(desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customNpcMaps).isPresent()) {
            this.addNpcStep(req, RequirementType.KILL_NPC, desc, effectiveMap, avoidDeath, ctx, out);
            return;
        }
        if (this.catalog.matchBoxOrOre(desc, ctx.faction, ctx.cfg.safety, ctx.cfg.custom.customBoxMaps).isPresent()) {
            this.addCollectStep(req, desc, effectiveMap, avoidDeath, ctx, out);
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
        return this.catalog.checkMapSafety(
                mapShortName,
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
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        Matcher m = COORDS_PATTERN.matcher(text);
        if (!m.find()) {
            return Optional.empty();
        }
        String sx = m.group(1) != null ? m.group(1) : m.group(3);
        String sy = m.group(2) != null ? m.group(2) : m.group(4);
        double x = Double.parseDouble(sx);
        double y = Double.parseDouble(sy);
        if (x <= 250 && y <= 250) {
            x *= 100.0;
            y *= 100.0;
        }
        return Optional.of(new double[]{x, y});
    }

    private static final class ParseContext {
        final EntityInfo.Faction faction;
        final SmartQuestConfig cfg;
        final String rootMap;
        final boolean avoidDeath;

        ParseContext(
                final EntityInfo.Faction faction,
                final SmartQuestConfig cfg,
                final String rootMap,
                final boolean avoidDeath
        ) {
            this.faction = faction;
            this.cfg = cfg;
            this.rootMap = rootMap;
            this.avoidDeath = avoidDeath;
        }
    }
}
