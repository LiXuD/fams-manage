-- Preserve existing read markers. The source id of a RESULT is an immutable shortage record.
ALTER TABLE fams_message_receipt
    DROP CHECK ck_message_receipt_kind,
    ADD CONSTRAINT ck_message_receipt_source CHECK (message_kind IN ('TODO','REMINDER','RESULT'));
