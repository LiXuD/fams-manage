package com.fams.repair;

import com.fams.auth.RequisitionActorContext.Actor;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** Repair owns the linked application, its approval and the adopted lock. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class LossRepairPort {
    public record Source(String reportId, long lockVersion, String evidenceJson) {}

    /** Stringified repair id embedded into loss recovery responses, audit and snapshots. */
    public record Created(String id) {}

    public static final class Failure extends RuntimeException {
        private final int status;

        public Failure(int status, String code) {
            super(code);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final RepairService repairs;

    public Created createAfterConfirmation(
            Actor actor, UUID key, RepairInput.Submission input, Source source, long recoveryId) {
        try {
            var repair = repairs.submitClosedLossRecovery(actor, key, input, source, recoveryId);
            return new Created(repair.id());
        } catch (RepairFailure failure) {
            throw new Failure(failure.status(), failure.getMessage());
        }
    }

    public LossRepairPort(RepairService repairs) {
        this.repairs = repairs;
    }

    public Created create(
            Actor actor, UUID key, RepairInput.Submission input, Source source) {
        try {
            var repair = repairs.submitLossRecovery(actor, key, input, source);
            return new Created(repair.id());
        } catch (RepairFailure failure) {
            throw new Failure(failure.status(), failure.getMessage());
        }
    }
}
