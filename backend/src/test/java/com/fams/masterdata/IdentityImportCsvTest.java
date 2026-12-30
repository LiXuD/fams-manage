package com.fams.masterdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class IdentityImportCsvTest {
    private final IdentityImportParser parser = new IdentityImportParser();

    @Test
    void quotedCommasEscapedQuotesAndEmbeddedNewlinesRemainInOneCell() {
        var rows = parser.parse(IdentityImportParser.HEADER + "\r\n\r\n"
                + "ORGANIZATION,CREATE,ORG-A,\"North, \"\"A\"\"\r\nOffice\",,,,\n"
                + "ORGANIZATION,CREATE,ORG-B,South,,,,");
        assertEquals(2, rows.size());
        assertEquals("North, \"A\"\r\nOffice", rows.getFirst().displayName());
        assertEquals("ORG-B", rows.getLast().code());
        assertEquals(3, rows.getLast().rowNumber());
    }

    @Test
    void aDanglingQuoteStillRejectsTheEntireFile() {
        var malformed = IdentityImportParser.HEADER + "\nORGANIZATION,CREATE,ONE,\"bad,,,,";
        assertThrows(MasterDataOperationException.class, () -> parser.parse(malformed));
    }
}
