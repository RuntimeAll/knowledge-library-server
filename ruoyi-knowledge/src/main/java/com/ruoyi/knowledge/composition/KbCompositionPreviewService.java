package com.ruoyi.knowledge.composition;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.KbCompositionPreviewMapper;
import org.springframework.stereotype.Service;

@Service
public class KbCompositionPreviewService {
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record File(String jobId, String assetId, String productId, String outputKey, String fileName) {}

    private final KbCompositionPreviewMapper mapper;

    public KbCompositionPreviewService(KbCompositionPreviewMapper mapper) {
        this.mapper = mapper;
    }

    public File find(long id, Integer structureVersion, Long rowVersion) {
        if (id <= 0 || (structureVersion == null) == (rowVersion == null)
                || (structureVersion != null && structureVersion < 1) || (rowVersion != null && rowVersion < 0)) {
            throw new ServiceException("请提供有效专项编号及唯一的版本参数", 400);
        }
        long userId = SecurityUtils.getUserId();
        Long actorId = SecurityUtils.isAdmin(userId) ? null : userId;
        if (SecurityUtils.hasPermi("knowledge:render:query") && SecurityUtils.hasPermi("knowledge:render:download")) {
            var rendered = mapper.findRendered(id, structureVersion, rowVersion, actorId);
            if (rendered != null) return rendered;
        }
        if (SecurityUtils.hasPermi("knowledge:product:query") && SecurityUtils.hasPermi("knowledge:asset:download")) {
            return mapper.findArchived(id, structureVersion, rowVersion);
        }
        return null;
    }
}
