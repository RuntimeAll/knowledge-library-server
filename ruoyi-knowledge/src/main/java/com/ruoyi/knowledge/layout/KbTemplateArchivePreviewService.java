package com.ruoyi.knowledge.layout;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbTemplateArchivePreviewMapper;
import org.springframework.stereotype.Service;

@Service
public class KbTemplateArchivePreviewService {
    public record File(String templateVersionId, int versionNo, String productId, String title,
                       String assetId, String fileName, String sha256, String audienceRole) {}

    private final KbTemplateArchivePreviewMapper mapper;

    public KbTemplateArchivePreviewService(KbTemplateArchivePreviewMapper mapper) {
        this.mapper = mapper;
    }

    public File find(long experienceId, Long templateVersionId) {
        return find(experienceId, templateVersionId, null);
    }

    public File find(long experienceId, Long templateVersionId, Long productId) {
        if (experienceId < 1 || (templateVersionId != null && templateVersionId < 1)) {
            throw new ServiceException("模板编号与选填版本编号必须为正整数", 400);
        }
        if (productId != null && productId < 1) {
            throw new ServiceException("选填成品编号必须为正整数", 400);
        }
        return mapper.find(experienceId, templateVersionId, productId);
    }
}
