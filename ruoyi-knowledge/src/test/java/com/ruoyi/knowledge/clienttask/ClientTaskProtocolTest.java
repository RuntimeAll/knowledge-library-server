package com.ruoyi.knowledge.clienttask;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;
import com.ruoyi.knowledge.layout.KbExperienceApplicabilityService;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClientTaskProtocolTest {
    @Test void canonicalConfigRoundTripPreservesTypedFieldsAndArrayOrder() {
        var c = config(new ClientTaskModels.ModeOptions(10, 20, null, null, null, null));
        assertEquals(c, ClientTaskSupport.config(ClientTaskSupport.canonical(c)));
        var lease = new ClientTaskModels.Lease("host", 1, "private-token");
        assertFalse(lease.toString().contains("private-token"));
    }
    @Test void modeSpecificNumbersAndWorkloadAreValidatedBeforeAnyWrites() {
        var mapper = mock(ClientTaskMapper.class);
        var validator = new ClientTaskInputValidator(mapper, mock(KbExperienceApplicabilityService.class));
        assertEquals("{}", validator.validate(config(new ClientTaskModels.ModeOptions(10, 20, null, null, null, null)), "owner"));
        assertThrows(ServiceException.class, () -> validator.validate(config(new ClientTaskModels.ModeOptions(10, 20, 1, 2, 1, null)), "owner"));
        assertThrows(ServiceException.class, () -> validator.validate(config(new ClientTaskModels.ModeOptions(100, 100, null, null, null, null)), "owner"));
        verifyNoInteractions(mapper);
    }
    @Test void sourceTemplateCannotMasqueradeAsATaskLayout() {
        var mapper = mock(ClientTaskMapper.class);
        var templates = mock(KbExperienceApplicabilityService.class);
        var version = new com.ruoyi.knowledge.layout.KbExperienceVersion();
        version.setSchemaVersion("kb-source-template/v1");
        when(templates.requireApplicable(7L, "PRACTICE", "STANDARD")).thenReturn(version);
        var validator = new ClientTaskInputValidator(mapper, templates);
        var input = new ClientTaskModels.Config("client-make/v1", "PRACTICE", "", "make exercises",
                "MATH", "STANDARD", new ClientTaskModels.Templates("7", null), true, List.of(), "",
                new ClientTaskModels.ModeOptions(1, 1, null, null, null, null));
        assertEquals(400, assertThrows(ServiceException.class, () -> validator.validate(input, "owner")).getCode());
        version.setSchemaVersion("kb-layout-template/v1"); version.setId(7L);
        assertTrue(validator.validate(input, "owner").contains("layoutVersionId"));
        verifyNoInteractions(mapper);
    }
    @Test void resultSubjectMustMatchTaskBeforeAnyResultIsSaved() {
        var mapper = mock(ClientTaskMapper.class);
        var reviews = mock(com.ruoyi.knowledge.review.KbReviewService.class);
        var service = new ClientTaskResultService(mapper, reviews, org.mockito.Mockito.mock(com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar.class));
        var question = new ClientTaskRows.KnowledgeRef(); question.id = 42; question.subject = "SCIENCE";
        when(mapper.questions(List.of(42L))).thenReturn(List.of(question));
        var submission = new ClientTaskRows.Submission();
        submission.configJson = ClientTaskSupport.canonical(config(new ClientTaskModels.ModeOptions(1, 1, null, null, null, null)));
        when(mapper.submission("submission")).thenReturn(submission);
        var execution = new ClientTaskRows.Execution(); execution.submissionId = "submission";
        var completion = new ClientTaskModels.Completion("different subject", 1, List.of("42"), List.of(), List.of());
        assertThrows(ServiceException.class, () -> service.save(new ClientTaskRows.Work(), execution, completion, "worker"));
        verifyNoInteractions(reviews); verify(mapper, never()).insertResult(any());
    }
    static ClientTaskModels.Config config(ClientTaskModels.ModeOptions options) {
        return new ClientTaskModels.Config("client-make/v1", "PRACTICE", "", "make exercises", "MATH", "STANDARD",
                null, true, List.of(), "", options);
    }
}
