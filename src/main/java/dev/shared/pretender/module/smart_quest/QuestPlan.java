package dev.shared.pretender.module.smart_quest;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

public final class QuestPlan {

    private final int questId;
    private final String title;
    private final List<QuestStep> steps;
    private final boolean safe;
    private final String skipReason;

    public QuestPlan(
            final int questId,
            final String title,
            final List<QuestStep> steps,
            final boolean safe,
            final String skipReason
    ) {
        this.questId = questId;
        this.title = title == null ? "" : title;
        this.steps = steps == null ? Collections.emptyList() : Collections.unmodifiableList(steps);
        this.safe = safe;
        this.skipReason = skipReason;
    }

    public int getQuestId() {
        return this.questId;
    }

    public String getTitle() {
        return this.title;
    }

    public List<QuestStep> getSteps() {
        return this.steps;
    }

    public boolean isSafe() {
        return this.safe;
    }

    public String getSkipReason() {
        return this.skipReason;
    }

    /**
     * Returns the first active step in sequential quest order only if the plan is safe
     * and that leading step is actionable. Never skips past an unsafe/unrecognized step.
     */
    public Optional<QuestStep> getCurrentStep() {
        if (!this.safe || this.steps.isEmpty()) {
            return Optional.empty();
        }
        QuestStep first = this.steps.get(0);
        return first.isSafeAndActionable() ? Optional.of(first) : Optional.empty();
    }

    public boolean hasActionableStep() {
        return this.getCurrentStep().isPresent();
    }
}
