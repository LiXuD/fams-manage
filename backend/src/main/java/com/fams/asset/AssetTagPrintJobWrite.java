package com.fams.asset;

import java.time.Instant;

record AssetTagPrintJobWrite(long actorId, String jobType, Instant now) {}
