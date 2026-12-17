package com.ruoyi.knowledge.composition;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;

import com.alibaba.fastjson2.JSON;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbMaterialReference;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbSourceMapper;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Associates a registered original exam with its matching V2 structure. */
@Service
public class KbCompositionSourceService {
    private final KbCompositionMapper compositions;
    private final KbMaterialMapper materials;
    private final KbSourceMapper sources;

    public KbCompositionSourceService(KbCompositionMapper compositions, KbMaterialMapper materials,
            KbSourceMapper sources) {
        this.compositions = compositions;
        this.materials = materials;
        this.sources = sources;
    }

    public record Command(Integer expectedStructureVersion, Long sourceId) {
    }

    public record Result(@JsonFormat(shape = JsonFormat.Shape.STRING) long compositionId, int structureVersion,
            @JsonFormat(shape = JsonFormat.Shape.STRING) long sourceId) {
    }

    @Transactional
    public Result bind(long id, Command command) {
        if (id <= 0 || command == null || command.expectedStructureVersion() == null
                || command.expectedStructureVersion() <= 0 || command.sourceId() == null || command.sourceId() <= 0) {
            throw new ServiceException("试卷、当前结构版本及原卷来源编号均必填", 400);
        }
        found(materials.lockById(id));
        Integer version = compositions.currentVersion(id);
        if (!Objects.equals(version, command.expectedStructureVersion())) {
            throw new ServiceException("当前结构版本已变化，请核对原卷后重试", 409);
        }
        var structure = JSON.parseObject(found(compositions.version(id, version)));
        if (!"EXAM".equals(structure.getString("type"))) {
            throw new ServiceException("仅试卷结构可关联原卷来源", 400);
        }
        long sourceId = command.sourceId();
        var result = new Result(id, version, sourceId);
        List<KbMaterialReference> references = materials.selectReferences(id);
        if (references.size() == 1 && Objects.equals(references.get(0).getSourceId(), sourceId)) {
            return result;
        }
        if (!references.isEmpty()) {
            throw new ServiceException("试卷已有不同的来源关系，请先核对来源", 409);
        }
        var source = found(sources.selectById(sourceId));
        if (!"EXAM".equals(source.getSourceKind()) || !Objects.equals(source.getTitle(), structure.getString("title"))) {
            throw new ServiceException("请选与结构卷同名的已登记考试来源", 400);
        }
        var exam = found(sources.selectExam(sourceId));
        if ("REJECTED".equals(exam.getAuthenticityStatus()) || sources.selectAttachments(sourceId).stream()
                .noneMatch(attachment -> "ORIGINAL".equals(attachment.getRole()))) {
            throw new ServiceException("来源缺少试卷原件或已被标记为不实", 400);
        }
        var reference = new KbMaterialReference();
        reference.setSourceId(sourceId);
        reference.setNote("已按试卷原件核对并关联结构");
        changed(materials.insertReference(id, reference));
        return result;
    }
}
