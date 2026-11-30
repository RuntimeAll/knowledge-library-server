package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CompositionRulesTest {
    @Test
    void duplicateQuestionRemainsTwoIndependentSlots() {
        var draft = fixture();
        var plan = CompositionRules.validate(draft, true);
        assertEquals(2, plan.slots().size());
        assertEquals(plan.slots().get(0).questionId(), plan.slots().get(1).questionId());
        assertNotEquals(plan.slots().get(0).key(), plan.slots().get(1).key());
        assertEquals(new BigDecimal("2.68"), plan.slots().get(0).score());
        assertEquals(BigDecimal.ZERO, plan.slots().get(1).score());
        assertDoesNotThrow(() -> CompositionRules.validatePartScores(plan.slots().get(0), Set.of("q29-1", "q29-2")));
    }

    @Test
    void acceptsKnownPartWithUnknownTotalOnlyInDraft() {
        var draft = fixture();
        var slot = draft.getJSONArray("slots").getJSONObject(0);
        slot.remove("score");
        var plan = CompositionRules.validate(draft, false);
        assertNull(plan.slots().get(0).score());
        var error = assertThrows(ServiceException.class, () -> CompositionRules.validate(draft, true));
        assertTrue(error.getMessage().contains("s1 缺整题分值"));
    }

    @Test
    void rejectsMissingPartAndMismatch() {
        var plan = CompositionRules.validate(fixture(), true);
        var slot = plan.slots().get(0);
        assertThrows(ServiceException.class, () -> CompositionRules.validatePartScores(slot, Set.of("other")));
        assertThrows(ServiceException.class, () -> CompositionRules.validatePartScores(slot, Set.of("q29-2")));
    }

    @Test
    void rejectsTreeCycleAndSharedSortPosition() {
        var cycle = fixture();
        cycle.getJSONArray("nodes").getJSONObject(1).put("parentId", "section");
        assertTrue(assertThrows(ServiceException.class, () -> CompositionRules.validate(cycle, false))
                .getMessage().contains("有环"));
        var collision = fixture();
        collision.getJSONArray("slots").getJSONObject(1).put("nodeId", "root");
        collision.getJSONArray("slots").getJSONObject(1).put("seq", 1);
        assertTrue(assertThrows(ServiceException.class, () -> CompositionRules.validate(collision, false))
                .getMessage().contains("排序位置重复"));
    }

    @Test
    void rejectsThreeDecimalsAndDuplicateSlotKey() {
        var precision = fixture();
        precision.getJSONArray("slots").getJSONObject(0).put("score", new BigDecimal("2.685"));
        assertThrows(ServiceException.class, () -> CompositionRules.validate(precision, false));
        var keys = fixture();
        keys.getJSONArray("slots").getJSONObject(1).put("slotId", "s1");
        assertThrows(ServiceException.class, () -> CompositionRules.validate(keys, false));
    }

    private JSONObject fixture() {
        return JSON.parseObject("""
            {"title":"短卷","type":"EXAM","scoringMode":"PER_SLOT",
             "nodes":[{"nodeId":"root","level":"ROOT","title":"试题","sortOrder":1},
                      {"nodeId":"section","level":"SECTION","title":"第一部分","parentId":"root","sortOrder":1}],
             "slots":[{"slotId":"s1","nodeId":"section","seq":1,"questionId":"100","score":2.68,
                       "partScores":[{"partKey":"q29-2","score":2.5}]},
                      {"slotId":"s2","nodeId":"section","seq":2,"questionId":"100","score":0}],
             "requirements":{"expectedSlotCount":2,"expectedTotalScore":2.68}}
            """);
    }
}
