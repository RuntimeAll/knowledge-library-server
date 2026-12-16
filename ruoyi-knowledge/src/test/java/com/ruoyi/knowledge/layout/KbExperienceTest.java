package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;

import java.util.List;

import org.junit.jupiter.api.Test;

class KbExperienceTest {
    @Test
    void publishedVersionCannotBeOverwritten() {
        var mapper = mock(KbLayoutMapper.class);
        var old = new KbExperienceVersion();
        old.setId(3L);
        old.setRowVersion(2L);
        old.setStatus("PUBLISHED");
        when(mapper.lockVersion(3L)).thenReturn(old);
        var input = KbLayoutProtocolTest.template();
        input.setRowVersion(2L);
        var service =
                new KbExperienceServiceImpl(
                        mapper, mock(IKbAssetService.class), mock(KnowledgeDictionary.class),
                        mock(KbExperienceApplicabilityService.class), mock(KbExperienceProductBindingMapper.class));
        assertEquals(
                409,
                assertThrows(ServiceException.class, () -> service.updateVersion(3L, input))
                        .getCode());
        verify(mapper, never()).updateVersion(any());
    }

    @Test
    void unreferencedPublishedVersionCannotBeDeleted() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        when(mapper.lockVersion(3L)).thenReturn(version(3L, "PUBLISHED"));

        assertEquals(409, assertThrows(ServiceException.class,
                () -> service(mapper, applicability).deleteVersion(3L)).getCode());

        verify(mapper, never()).deleteVersionAssets(any());
        verify(mapper, never()).deleteVersion(any());
        verifyNoInteractions(applicability);
    }

    @Test
    void referencedDraftCannotBeDeleted() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        var service = service(mapper, applicability);
        when(mapper.lockVersion(3L)).thenReturn(version(3L, "DRAFT"));
        when(mapper.lockVersion(4L)).thenReturn(version(4L, "DRAFT"));
        when(mapper.versionJobs(3L)).thenReturn(1L);
        when(mapper.versionSubmissions(4L)).thenReturn(1L);

        var renderJob = assertThrows(ServiceException.class, () -> service.deleteVersion(3L));
        var submission = assertThrows(ServiceException.class, () -> service.deleteVersion(4L));

        assertEquals(409, renderJob.getCode());
        assertEquals(409, submission.getCode());
        assertTrue(renderJob.getMessage().contains("生成任务"));
        assertTrue(submission.getMessage().contains("制作提交"));
        verify(mapper, never()).deleteVersion(any());
        verifyNoInteractions(applicability);
    }

    @Test
    void historicalVersionProtectsWholeDirectoryBatchBeforeAnyRemoval() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        when(mapper.lockExperience(1L)).thenReturn(new KbExperience());
        when(mapper.lockExperience(2L)).thenReturn(new KbExperience());
        when(mapper.lockVersionsForDeletion(1L)).thenReturn(List.of(version(3L, "DRAFT")));
        when(mapper.lockVersionsForDeletion(2L)).thenReturn(List.of(version(4L, "PUBLISHED")));
        var bindings = mock(KbExperienceProductBindingMapper.class);
        when(bindings.deleteBlockers(2L)).thenReturn(List.of(new KbExperienceDeletionCheck.Row(
                KbExperienceDeletionCheck.Type.RENDER_JOB, "4", "12", 1L)));
        var service = new KbExperienceServiceImpl(mapper, mock(IKbAssetService.class),
                mock(KnowledgeDictionary.class), applicability, bindings);

        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.delete(new Long[] {2L, 1L})).getCode());

        var locks = inOrder(mapper);
        locks.verify(mapper).lockExperience(1L);
        locks.verify(mapper).lockVersionsForDeletion(1L);
        locks.verify(mapper).lockExperience(2L);
        locks.verify(mapper).lockVersionsForDeletion(2L);
        verify(mapper, never()).deleteVersionAssets(any());
        verify(mapper, never()).deleteVersion(any());
        verify(mapper, never()).deleteExperience(any());
        verifyNoInteractions(applicability);
    }

    @Test
    void draftAndUnusedDraftOnlyDirectoryCanStillBeDeleted() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        var service = service(mapper, applicability);
        when(mapper.lockVersion(3L)).thenReturn(version(3L, "DRAFT"));
        when(mapper.lockExperience(1L)).thenReturn(new KbExperience());
        when(mapper.lockVersionsForDeletion(1L)).thenReturn(List.of(version(4L, "DRAFT")));
        when(mapper.deleteVersion(3L)).thenReturn(1);
        when(mapper.deleteUnusedDirectoryVersion(4L)).thenReturn(1);
        when(mapper.deleteExperience(1L)).thenReturn(1);

        service.deleteVersion(3L);
        service.delete(new Long[] {1L, 1L});

        var removal = inOrder(mapper, applicability);
        removal.verify(applicability).deleteForVersion(3L);
        removal.verify(mapper).deleteVersionAssets(3L);
        removal.verify(mapper).deleteVersion(3L);
        removal.verify(applicability).deleteForVersion(4L);
        removal.verify(mapper).deleteVersionAssets(4L);
        removal.verify(mapper).deleteUnusedDirectoryVersion(4L);
        removal.verify(mapper).deleteExperience(1L);
    }

    @Test
    void unboundPublishedDirectoryCanBeDeletedButManualAndHistoricalReferencesProtectIt() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        var bindings = mock(KbExperienceProductBindingMapper.class);
        var service = new KbExperienceServiceImpl(mapper, mock(IKbAssetService.class),
                mock(KnowledgeDictionary.class), applicability, bindings);
        when(mapper.lockExperience(1L)).thenReturn(new KbExperience());
        when(mapper.lockVersionsForDeletion(1L)).thenReturn(List.of(version(4L, "PUBLISHED")));
        when(mapper.lockVersion(5L)).thenReturn(version(5L, "DRAFT"));
        when(bindings.boundVersion(5L)).thenReturn(1L);
        when(mapper.experience(1L)).thenReturn(new KbExperience());
        when(bindings.deleteBlockers(1L)).thenReturn(
                List.of(new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.MANUAL_BINDING, "4", "53", 1L)),
                List.of(new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.ARCHIVE_PRODUCT, "4", "54", 1L)),
                List.of(new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.RENDER_JOB, "4", "12", 2L),
                        new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.RENDER_JOB, "4", "13", 2L),
                        new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.CLIENT_SUBMISSION, "4", "submission-a", 1L)),
                List.of(new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.CLIENT_SUBMISSION, "4", "submission-a", 1L)),
                List.of());
        when(mapper.deleteUnusedDirectoryVersion(4L)).thenReturn(1);
        when(mapper.deleteExperience(1L)).thenReturn(1);

        assertEquals(409, assertThrows(ServiceException.class, () -> service.deleteVersion(5L)).getCode());
        for (String source : List.of("手工绑定成品 1 条", "归档成品 1 条", "生成任务 2 条、制作提交 1 条")) {
            var blocked = assertThrows(ServiceException.class, () -> service.delete(new Long[] {1L}));
            assertEquals(409, blocked.getCode());
            assertTrue(blocked.getMessage().contains(source));
        }
        var check = service.deletionCheck(1L);
        assertEquals("1", check.experienceId());
        assertTrue(check.blocked());
        assertEquals(List.of(new KbExperienceDeletionCheck.Blocker(KbExperienceDeletionCheck.Type.CLIENT_SUBMISSION,
                1L, List.of(new KbExperienceDeletionCheck.Reference("4", "submission-a")))), check.blockers());
        verify(bindings, never()).deleteExclusions(anyLong());
        verify(mapper, never()).deleteUnusedDirectoryVersion(anyLong());

        service.delete(new Long[] {1L});
        var removal = inOrder(mapper, bindings, applicability);
        removal.verify(bindings).deleteExclusions(1L);
        removal.verify(applicability).deleteForVersion(4L);
        removal.verify(mapper).deleteVersionAssets(4L);
        removal.verify(mapper).deleteUnusedDirectoryVersion(4L);
        removal.verify(mapper).deleteExperience(1L);
    }

    @Test
    void staleDraftVersionCannotOverwrite() {
        var mapper = mock(KbLayoutMapper.class);
        var old = new KbExperienceVersion();
        old.setRowVersion(2L);
        old.setStatus("DRAFT");
        when(mapper.lockVersion(3L)).thenReturn(old);
        var input = KbLayoutProtocolTest.template();
        input.setRowVersion(1L);
        var service =
                new KbExperienceServiceImpl(
                        mapper, mock(IKbAssetService.class), mock(KnowledgeDictionary.class),
                        mock(KbExperienceApplicabilityService.class), mock(KbExperienceProductBindingMapper.class));
        assertEquals(
                409,
                assertThrows(ServiceException.class, () -> service.updateVersion(3L, input))
                        .getCode());
    }

    private static KbExperienceVersion version(long id, String status) {
        var version = new KbExperienceVersion();
        version.setId(id);
        version.setStatus(status);
        return version;
    }

    private static KbExperienceServiceImpl service(
            KbLayoutMapper mapper, KbExperienceApplicabilityService applicability) {
        return new KbExperienceServiceImpl(
                mapper, mock(IKbAssetService.class), mock(KnowledgeDictionary.class), applicability, mock(KbExperienceProductBindingMapper.class));
    }
}
