package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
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
    void activeManualBindingProtectsWholeDirectoryBatchBeforeAnyRemoval() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        when(mapper.lockExperience(1L)).thenReturn(new KbExperience());
        when(mapper.lockExperience(2L)).thenReturn(new KbExperience());
        when(mapper.lockVersionsForDeletion(1L)).thenReturn(List.of(version(3L, "DRAFT")));
        when(mapper.lockVersionsForDeletion(2L)).thenReturn(List.of(version(4L, "PUBLISHED")));
        var bindings = mock(KbExperienceProductBindingMapper.class);
        when(bindings.deleteBlockers(2L)).thenReturn(List.of(new KbExperienceDeletionCheck.Row(
                KbExperienceDeletionCheck.Type.MANUAL_BINDING, "4", "12", 1L)));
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
        when(mapper.experience(1L)).thenReturn(new KbExperience());
        when(mapper.lockVersionsForDeletion(1L)).thenReturn(List.of(version(4L, "DRAFT")));
        when(mapper.deleteVersion(3L)).thenReturn(1);
        when(mapper.deleteUnusedDirectoryVersion(4L)).thenReturn(1);
        when(mapper.deleteExperience(1L)).thenReturn(1);

        service.deleteVersion(3L);
        var result = service.delete(new Long[] {1L, 1L});
        assertEquals(new KbExperienceDeletionCheck.Result(List.of(), List.of("1")), result);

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
    void historicalVersionArchivesTheDirectoryAndPreservesEveryReference() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        var bindings = mock(KbExperienceProductBindingMapper.class);
        var service = new KbExperienceServiceImpl(mapper, mock(IKbAssetService.class),
                mock(KnowledgeDictionary.class), applicability, bindings);
        when(mapper.lockExperience(1L)).thenReturn(new KbExperience());
        when(mapper.lockVersionsForDeletion(1L)).thenReturn(List.of(version(4L, "PUBLISHED")));
        when(mapper.experience(1L)).thenReturn(new KbExperience());
        when(bindings.deleteBlockers(1L)).thenReturn(List.of(
                new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.ARCHIVE_PRODUCT, "4", "54", 1L),
                new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.RENDER_JOB, "4", "12", 1L),
                new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.CLIENT_SUBMISSION, "4", "submission-a", 1L),
                new KbExperienceDeletionCheck.Row(KbExperienceDeletionCheck.Type.RETIRED_BINDING, "4", "55", 1L)));
        var check = service.deletionCheck(1L);
        assertEquals("1", check.experienceId());
        assertFalse(check.blocked());
        assertEquals(KbExperienceDeletionCheck.Mode.ARCHIVE, check.mode());
        assertEquals(4, check.historicalReferences().size());
        assertTrue(check.historicalReferences().contains(new KbExperienceDeletionCheck.Blocker(
                KbExperienceDeletionCheck.Type.CLIENT_SUBMISSION, 1,
                List.of(new KbExperienceDeletionCheck.Reference("4", "submission-a")))));
        assertTrue(check.blockers().isEmpty());
        when(mapper.archiveExperience(1L, "fixture")).thenReturn(1);
        try (var security = mockStatic(SecurityUtils.class)) {
            security.when(SecurityUtils::getUsername).thenReturn("fixture");
            assertEquals(new KbExperienceDeletionCheck.Result(List.of("1"), List.of()),
                    service.delete(new Long[] {1L}));
        }
        var archived = new KbExperience();
        archived.setStatus(KbExperience.ARCHIVED);
        when(mapper.lockExperience(1L)).thenReturn(archived);
        assertEquals(new KbExperienceDeletionCheck.Result(List.of("1"), List.of()),
                service.delete(new Long[] {1L}));
        verify(mapper, times(1)).archiveExperience(1L, "fixture");
        verify(bindings, never()).deleteExclusions(anyLong());
        verify(mapper, never()).deleteVersionAssets(anyLong());
        verify(mapper, never()).deleteUnusedDirectoryVersion(anyLong());
        verify(mapper, never()).deleteExperience(anyLong());
    }

    @Test
    void archivedDirectoryRejectsOrdinaryEditAndNewVersions() {
        var mapper = mock(KbLayoutMapper.class);
        var archived = new KbExperience();
        archived.setId(1L);
        archived.setStatus(KbExperience.ARCHIVED);
        when(mapper.lockExperience(1L)).thenReturn(archived);
        when(mapper.experience(1L)).thenReturn(archived);
        var published = version(4L, "PUBLISHED");
        published.setFieldSchemaJson("[]");
        published.setDefaultValuesJson("{}");
        published.setDefinitionJson("{}");
        when(mapper.version(4L)).thenReturn(published);
        var service = service(mapper, mock(KbExperienceApplicabilityService.class));
        var update = new KbExperience();
        update.setId(1L);
        update.setStatus("ACTIVE");
        assertEquals(409, assertThrows(ServiceException.class, () -> service.update(update)).getCode());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.createVersion(1L, new KbExperienceVersion())).getCode());
        assertSame(published, service.version(4L));
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.usableVersion(4L)).getCode());
        verify(mapper, never()).updateExperience(any());
        verify(mapper, never()).insertVersion(any());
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
        version.setExperienceId(1L);
        version.setStatus(status);
        return version;
    }

    private static KbExperienceServiceImpl service(
            KbLayoutMapper mapper, KbExperienceApplicabilityService applicability) {
        return new KbExperienceServiceImpl(
                mapper, mock(IKbAssetService.class), mock(KnowledgeDictionary.class), applicability, mock(KbExperienceProductBindingMapper.class));
    }
}
