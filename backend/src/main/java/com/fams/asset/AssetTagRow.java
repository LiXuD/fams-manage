package com.fams.asset;

import java.time.LocalDateTime;

record AssetTagRow(String tokenHash, byte[] tokenCiphertext, long tagVersion, LocalDateTime issuedAt) {
    record PrintJob(String jobType, String jobStatus) {}

    record PrintItem(long assetId, String assetCode, String assetName, byte[] tokenCiphertext) {}
}
