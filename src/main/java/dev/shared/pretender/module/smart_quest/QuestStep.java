package dev.shared.pretender.module.smart_quest;

public final class QuestStep {

    private final int orderIndex;
    private final QuestActionType actionType;
    private final String targetName;
    private final String mapShortName;
    private final double targetX;
    private final double targetY;
    private final double progress;
    private final double goal;
    private final boolean avoidDeath;
    private final String rawDescription;
    private final String unsafeReason;

    public QuestStep(
            final int orderIndex,
            final QuestActionType actionType,
            final String targetName,
            final String mapShortName,
            final double targetX,
            final double targetY,
            final double progress,
            final double goal,
            final boolean avoidDeath,
            final String rawDescription,
            final String unsafeReason
    ) {
        this.orderIndex = orderIndex;
        this.actionType = actionType;
        this.targetName = targetName;
        this.mapShortName = mapShortName;
        this.targetX = targetX;
        this.targetY = targetY;
        this.progress = progress;
        this.goal = goal;
        this.avoidDeath = avoidDeath;
        this.rawDescription = rawDescription == null ? "" : rawDescription;
        this.unsafeReason = unsafeReason;
    }

    public int getOrderIndex() {
        return this.orderIndex;
    }

    public QuestActionType getActionType() {
        return this.actionType;
    }

    public String getTargetName() {
        return this.targetName;
    }

    public String getMapShortName() {
        return this.mapShortName;
    }

    public double getTargetX() {
        return this.targetX;
    }

    public double getTargetY() {
        return this.targetY;
    }

    public double getProgress() {
        return this.progress;
    }

    public double getGoal() {
        return this.goal;
    }

    public boolean isAvoidDeath() {
        return this.avoidDeath;
    }

    public String getRawDescription() {
        return this.rawDescription;
    }

    public String getUnsafeReason() {
        return this.unsafeReason;
    }

    public boolean isSafeAndActionable() {
        return this.actionType != QuestActionType.UNSUPPORTED_OR_UNSAFE && this.unsafeReason == null;
    }

    public String toStatusString() {
        String progressStr = this.goal > 0
                ? String.format(" (%.0f/%.0f)", this.progress, this.goal)
                : "";
        String mapStr = this.mapShortName != null && !this.mapShortName.isEmpty()
                ? " [" + this.mapShortName + "]"
                : "";
        switch (this.actionType) {
            case KILL_NPC:
                return "Kill " + this.safeTarget() + progressStr + mapStr;
            case DAMAGE_NPC:
                return "Damage " + this.safeTarget() + progressStr + mapStr;
            case COLLECT_BOX:
                return "Collect " + this.safeTarget() + progressStr + mapStr;
            case VISIT_MAP:
                return "Visit " + (this.mapShortName != null ? this.mapShortName : "map");
            case MOVE_COORDINATES:
                return String.format("Move (%.0f, %.0f)%s", this.targetX, this.targetY, mapStr);
            case TRAVEL_DISTANCE:
                return "Travel" + progressStr + mapStr;
            case JUMP_PORTAL:
                return "Jump portal" + progressStr + mapStr;
            case WAIT_TIMER:
                return "Wait timer" + progressStr + mapStr;
            default:
                return "Skipped: " + (this.unsafeReason != null ? this.unsafeReason : this.rawDescription);
        }
    }

    private String safeTarget() {
        return this.targetName != null && !this.targetName.isEmpty() ? this.targetName : "target";
    }
}
