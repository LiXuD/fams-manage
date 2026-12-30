package com.fams.masterdata;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;

/** Callers translate the affected row count into their own conflict or rollback outcome. */
final class MasterDataAudit {
    private MasterDataAudit() { }

    static int append(IdentityMasterDataRepository repository, ObjectMapper json,
            long actorId, UUID requestId, String action, long targetId, Instant time) {
        return repository.insertAudit(actorId, requestId.toString(), time,
                json.writeValueAsString(Map.of("action", action, "targetId", targetId)));
    }
}
