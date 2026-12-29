package com.asaa.cloud.tenancy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AuditExportCsvTest {

    @Test
    void cellsAreQuotedPerRfc4180() {
        assertEquals("", AuditExportController.csvCell(null));
        assertEquals("plain", AuditExportController.csvCell("plain"));
        assertEquals("\"a,b\"", AuditExportController.csvCell("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", AuditExportController.csvCell("say \"hi\""));
        assertEquals("\"two\nlines\"", AuditExportController.csvCell("two\nlines"));
    }

    @Test
    void formulaTriggersAreNeutralised() {
        assertEquals("\"'=HYPERLINK(\"\"http://x\"\")\"", AuditExportController.csvCell("=HYPERLINK(\"http://x\")"));
        assertEquals("\"'+1\"", AuditExportController.csvCell("+1"));
        assertEquals("\"'-1\"", AuditExportController.csvCell("-1"));
        assertEquals("\"'@SUM(A1)\"", AuditExportController.csvCell("@SUM(A1)"));
        assertEquals("\"'\tx\"", AuditExportController.csvCell("\tx"));
    }
}
