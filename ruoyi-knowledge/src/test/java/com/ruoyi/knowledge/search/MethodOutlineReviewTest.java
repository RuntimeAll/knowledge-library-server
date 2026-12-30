package com.ruoyi.knowledge.search;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MethodOutlineReviewTest {
    @Test void backgroundSweepOwnsTitleMatchesOnly() {
        assertTrue(MethodOutlineMaintenance.reviewed("growth:v1:" + "c".repeat(64)));
        assertFalse(MethodOutlineMaintenance.reviewed("POINT:差不变"));
        assertFalse(MethodOutlineMaintenance.reviewed("CHAPTER:差不变"));
        assertFalse(MethodOutlineMaintenance.reviewed(null));
    }
}
