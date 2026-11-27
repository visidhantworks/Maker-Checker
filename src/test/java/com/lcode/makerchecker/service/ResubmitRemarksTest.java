package com.lcode.makerchecker.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ResubmitRemarksTest {
    @Test
    void trimsAndRemovesControlCharacters() {
        assertEquals("Reviewed request", ResubmitRemarks.normalize("  Reviewed\n request  "));
    }

    @Test
    void rejectsMissingLongOrHtmlRemarks() {
        assertThrows(IllegalArgumentException.class, () -> ResubmitRemarks.normalize(null));
        assertThrows(IllegalArgumentException.class, () -> ResubmitRemarks.normalize("  \n "));
        assertThrows(IllegalArgumentException.class, () -> ResubmitRemarks.normalize("x".repeat(501)));
        assertThrows(IllegalArgumentException.class, () -> ResubmitRemarks.normalize("<script>bad</script>"));
    }
}
