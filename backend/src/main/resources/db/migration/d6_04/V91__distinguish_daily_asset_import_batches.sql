ALTER TABLE fams_asset_import_batch
    ADD COLUMN import_mode VARCHAR(12) NOT NULL DEFAULT 'INITIAL',
    ADD CONSTRAINT ck_asset_import_mode CHECK (import_mode IN ('INITIAL', 'DAILY'));
