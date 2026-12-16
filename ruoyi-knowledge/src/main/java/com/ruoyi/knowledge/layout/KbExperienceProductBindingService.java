package com.ruoyi.knowledge.layout;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.version;

@Service
public class KbExperienceProductBindingService {
    public record Row(String productId, String title, String templateVersionId, String assetId,
                      String audienceRole, String publicationStatus, String source, Long rowVersion,
                      Integer versionNo, Integer productVersionNo, Boolean publishedInSale) {}
    public record Page(List<Row> rows, long total) {}
    public record Change(String state, String templateVersionId, Long rowVersion) {
        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new ServiceException("未定义模板成品绑定字段: " + field, 400);
        }
    }
    public record State(String state, Long rowVersion, String templateVersionId) {}
    public record Manual(String state, Long rowVersion, Long templateVersionId) {}

    private final KbLayoutMapper layouts;
    private final KbExperienceProductBindingMapper mapper;

    public KbExperienceProductBindingService(KbLayoutMapper layouts, KbExperienceProductBindingMapper mapper) {
        this.layouts = layouts;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public Page list(long id, Long templateVersionId, String keyword, int pageNum, int pageSize) {
        checkId(id);
        found(layouts.experience(id));
        if (pageNum < 1 || pageSize < 1 || pageSize > 100)
            throw new ServiceException("页码必须为正整数，每页最多100件成品", 400);
        String term = keyword == null ? "" : keyword.strip();
        if (term.length() > 120) throw new ServiceException("检索关键词过长", 400);
        if (templateVersionId != null) requireVersion(id, templateVersionId, false);
        long total = mapper.count(id, templateVersionId, term);
        long offset = (pageNum - 1L) * pageSize;
        return new Page(offset >= total ? List.of() : mapper.list(id, templateVersionId, term, null, offset, pageSize),
                total);
    }

    @Transactional(readOnly = true)
    public State state(long id, long productId) {
        checkId(id);
        checkId(productId);
        found(layouts.experience(id));
        found(mapper.product(productId));
        Manual manual = mapper.manual(id, productId);
        if (manual != null) return toState(manual);
        return inferredState(id, productId);
    }

    @Transactional
    public State change(long id, long productId, Change change, String actor) {
        checkId(id);
        checkId(productId);
        if (change == null || !("BOUND".equals(change.state()) || "EXCLUDED".equals(change.state())))
            throw new ServiceException("绑定状态须为BOUND或EXCLUDED", 400);
        Long versionId = change.templateVersionId() == null ? null : parseId(change.templateVersionId());
        if (versionId != null && "EXCLUDED".equals(change.state()))
            throw new ServiceException("解绑时不能指定模板版本", 400);
        var experience = found(layouts.lockExperience(id));
        if (KbExperience.ARCHIVED.equals(experience.getStatus()))
            throw new ServiceException("模板已移出目录，仅供历史查阅", 409);
        if (versionId != null) requireVersion(id, versionId, true);
        found(mapper.lockProduct(productId));
        if ("BOUND".equals(change.state()) && "RETIRED".equals(mapper.productCatalogStatus(productId)))
            throw new ServiceException("已移除的成品不能绑定模板", 409);
        Manual current = mapper.lockManual(id, productId);
        long currentVersion = current == null ? 0 : current.rowVersion();
        version(change.rowVersion(), currentVersion);

        if (current != null && current.state().equals(change.state())
                && Objects.equals(current.templateVersionId(), versionId)) {
            return toState(current);
        }
        if (current == null && "EXCLUDED".equals(change.state())
                && "UNLINKED".equals(inferredState(id, productId).state())) {
            return new State("UNLINKED", 0L, null);
        }
        if (current == null) {
            changed(mapper.insert(id, productId, versionId, change.state(), actor));
        } else {
            changed(mapper.update(id, productId, versionId, change.state(), actor, currentVersion));
        }
        return toState(found(mapper.lockManual(id, productId)));
    }

    private State inferredState(long id, long productId) {
        var found = mapper.list(id, null, "", productId, 0, 1);
        return found.isEmpty() ? new State("UNLINKED", 0L, null) :
                new State("BOUND", 0L, found.get(0).templateVersionId());
    }

    private void requireVersion(long id, long versionId, boolean lock) {
        checkId(versionId);
        KbExperienceVersion selected = lock ? layouts.lockVersion(versionId) : layouts.version(versionId);
        if (selected == null || !Objects.equals(selected.getExperienceId(), id))
            throw new ServiceException("模板版本不属于当前目录", 400);
    }

    private static State toState(Manual row) {
        return new State(row.state(), row.rowVersion(), Objects.toString(row.templateVersionId(), null));
    }

    private static long parseId(String value) {
        if (value.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException overflow) {
                throw new ServiceException("模板版本编号超出范围", 400);
            }
        }
        throw new ServiceException("模板版本编号须为正整数", 400);
    }

    private static void checkId(long id) {
        if (id <= 0) throw new ServiceException("业务编号须为正整数", 400);
    }
}
