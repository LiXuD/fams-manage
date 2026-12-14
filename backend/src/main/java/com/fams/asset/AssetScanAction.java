package com.fams.asset;

/** Read-only destination hint. The owning workflow still checks access and version at entry. */
record AssetScanAction(String kind, String referenceId, String itemId, String label) {}
