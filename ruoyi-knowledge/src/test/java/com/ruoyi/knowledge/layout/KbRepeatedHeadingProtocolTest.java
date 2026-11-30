package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class KbRepeatedHeadingProtocolTest {
    @Test
    void omittedFlagPreservesLegacyOrganizationJsonAndHash() {
        String legacy = "{\"answerOnlyContinuous\":false,\"dayPageBreak\":false,"
                + "\"numbering\":\"SECTION\",\"sectionPageBreak\":true}";
        var version = KbLayoutProtocolTest.template();
        version.getDefinition().setOrganization(JSON.parseObject(legacy, KbTemplateOrganization.class));
        KbLayoutProtocol.template(version);
        var organization = version.getDefinition().getOrganization();
        assertNull(organization.getRepeatHeadingPerSection());
        assertFalse(KbLayoutProtocol.json(organization).contains("repeatHeadingPerSection"));
        assertEquals(KbLayoutProtocol.hash(JSON.parseObject(legacy)), KbLayoutProtocol.hash(organization));
        organization.setRepeatHeadingPerSection(false);
        KbLayoutProtocol.template(version);
        assertFalse(organization.getRepeatHeadingPerSection());
    }

    @Test
    void enabledFlagSurvivesHttpAndStoredDefinition() {
        var version = KbLayoutProtocolTest.template();
        version.setDefinition(JsonMapper.builder().build().readValue("""
                {"html":"<h1 data-kb-field='title'></h1><div data-kb-slot='sections'></div>",
                 "organization":{"sectionPageBreak":true,"repeatHeadingPerSection":true}}
                """, KbTemplateDefinition.class));
        KbLayoutProtocol.template(version);
        var stored = JSON.parseObject(KbLayoutProtocol.json(version.getDefinition()), KbTemplateDefinition.class);
        assertTrue(stored.getOrganization().getRepeatHeadingPerSection());
        assertTrue(stored.getOrganization().getSectionPageBreak());
        assertFalse(stored.getOrganization().getAnswerOnlyContinuous());
    }

    @Test
    void enabledFlagRequiresSectionPageBreakAndTitleAndRejectsContinuousAnswers() {
        var version = KbLayoutProtocolTest.template();
        KbLayoutProtocol.template(version);
        var organization = version.getDefinition().getOrganization();
        organization.setRepeatHeadingPerSection(true);
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(version));
        organization.setSectionPageBreak(true);
        organization.setAnswerOnlyContinuous(true);
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(version));
        organization.setAnswerOnlyContinuous(false);
        version.getDefinition().setHtml("<div data-kb-slot='sections'></div>");
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(version));
    }

    @Test
    void misspelledFieldIsNotSilentlyIgnored() {
        assertThrows(RuntimeException.class, () -> JsonMapper.builder().build().readValue(
                "{\"organization\":{\"repeatHeadingPerSecton\":true}}", KbTemplateDefinition.class));
    }
}
