package com.fams.targetchange;

import com.fams.auth.RequisitionActorContext.Actor;

import tools.jackson.databind.JsonNode;

/**
 * Business domains own physical facts, target eligibility and mutations; the workflow owns
 * approvals.
 */
public interface TargetChangePort {
    String businessType();

    void lockHeader(long business);

    void requireProcessor(long account, long business);

    TargetChangeViews.Context context(Actor actor, long business, long item);

    JsonNode canonicalTarget(JsonNode input);

    default TargetChangeViews.TargetDisplay targetDisplay(JsonNode target) {
        return null;
    }

    void validateTarget(long business, long item, JsonNode target);

    void apply(
            Actor actor,
            long business,
            long item,
            JsonNode target,
            String observedCode,
            long proposal);
}
