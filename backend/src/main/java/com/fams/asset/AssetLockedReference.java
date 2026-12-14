package com.fams.asset;

/** Catalog data needed to validate a reference while holding its row lock. */
record AssetLockedReference(long version, String status, Long warehouseId) {}
