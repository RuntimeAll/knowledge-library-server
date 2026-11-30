package com.ruoyi.knowledge.clientpreference;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.clientpreference.mapper.ClientPreferenceMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.service.impl.TextbookOptions;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cross-device defaults owned only by the authenticated user. Queries remain explicit. */
@Service
public class ClientPreferenceService {
    private final ClientPreferenceMapper mapper;
    private final KnowledgeDictionary dictionary;
    public ClientPreferenceService(ClientPreferenceMapper mapper, KnowledgeDictionary dictionary) {
        this.mapper = mapper; this.dictionary = dictionary;
    }
    public ClientPreferenceModels.View get() {
        var row = mapper.get(SecurityUtils.getUserId());
        return row == null ? new ClientPreferenceModels.View(null, null, null, null, "0", 0) : view(row);
    }
    @Transactional
    public ClientPreferenceModels.View update(ClientPreferenceModels.Update request) {
        long expected;
        try { expected = Long.parseLong(request.rowVersion()); }
        catch (NumberFormatException | NullPointerException invalid) { throw new ServiceException("偏好版本无效", 400); }
        if (expected < 0) { throw new ServiceException("偏好版本无效", 400); }
        var next = new ClientPreferenceModels.Row(); next.userId = SecurityUtils.getUserId();
        next.subject = clean(request.subject()); next.textbookVersion = TextbookOptions.normalizeVersion(request.textbookVersion());
        next.grade = clean(request.grade()); next.term = clean(request.term());
        dictionary.validate("kb_subject", next.subject, "subject"); TextbookOptions.validate(next.grade, next.term);
        if (next.subject != null && next.subject.length() > 40) { throw new ServiceException("学科过长", 400); }
        mapper.ensure(next.userId); var old = mapper.lock(next.userId);
        boolean same = Objects.equals(old.subject, next.subject) && Objects.equals(old.textbookVersion, next.textbookVersion)
                && Objects.equals(old.grade, next.grade) && Objects.equals(old.term, next.term);
        if (same && expected <= old.rowVersion) { return view(old); }
        if (old.rowVersion != expected) { throw new ServiceException("个人偏好已变化，请刷新后保存", 409); }
        next.updatedAt = System.currentTimeMillis();
        next.workspacePreferencesJson = WorkspacePreferenceService.mergeLegacy(old.workspacePreferencesJson, next);
        int changed = next.workspacePreferencesJson == null ? mapper.update(next, expected) : mapper.updateWorkspace(next, expected);
        if (changed != 1) { throw new ServiceException("个人偏好已变化，请刷新后保存", 409); }
        next.rowVersion = expected + 1; return view(next);
    }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static ClientPreferenceModels.View view(ClientPreferenceModels.Row row) {
        return new ClientPreferenceModels.View(row.subject, row.textbookVersion, row.grade, row.term, String.valueOf(row.rowVersion), row.updatedAt);
    }
}
