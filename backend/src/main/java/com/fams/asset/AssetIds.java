package com.fams.asset;

/** Asset, saved filter and print job references share the same non-disclosing 404 response. */
final class AssetIds {
    private AssetIds() { }

    static long parseId(String value) {
        final long id;
        try {
            id = Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw AssetOperationException.notFound();
        }
        if (id <= 0) {
            throw AssetOperationException.notFound();
        }
        return id;
    }
}
