package com.ruoyi.web.controller.knowledge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.pipeline.KbPipelineService;
import com.ruoyi.knowledge.pipeline.PipelineInputEvidence;
import com.ruoyi.knowledge.pipeline.PipelineModels;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.mock.env.MockEnvironment;

class KbPipelineRetirementTest {
    @Test
    void developmentRejectsEveryLegacyOperationBeforeReachingTaskStorage() {
        var service = mock(KbPipelineService.class);
        var controller = developmentController(service);
        List<Executable> operations = List.of(
                () -> controller.submit(null), () -> controller.list(1, 20),
                () -> controller.control("run", null), () -> controller.claim(null),
                () -> controller.heartbeat("run", null), () -> controller.progress("run", null),
                () -> controller.candidate("run", null));
        for (Executable operation : operations) {
            assertEquals(410, assertThrows(ServiceException.class, operation).getCode());
        }
        verifyNoInteractions(service);
    }

    @Test
    void developmentPreservesExactHistoricalResultAndReviewEvidenceReads() {
        var service = mock(KbPipelineService.class);
        var controller = developmentController(service);
        var result = mock(PipelineModels.View.class);
        byte[] existingImage = {1, 2};
        when(service.get("run")).thenReturn(result);
        when(service.evidence("run", "cover")).thenReturn(new PipelineInputEvidence.Image(existingImage, "image/png"));

        assertEquals(result, controller.get("run").get("data"));
        var response = controller.evidence("run", "cover");
        assertArrayEquals(existingImage, response.getBody());
        assertEquals("private, no-store", response.getHeaders().getCacheControl());
    }

    @Test
    void nonDevelopmentRuntimeKeepsLegacyCompatibility() {
        var service = mock(KbPipelineService.class);
        var controller = new KbPipelineController(service, new MockEnvironment());
        var submission = new PipelineModels.Submission("key", "workflow", "{}", "a".repeat(64));

        controller.submit(submission);

        verify(service).submit(submission);
    }

    private KbPipelineController developmentController(KbPipelineService service) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("druid", "task-center-local");
        return new KbPipelineController(service, environment);
    }
}
