package com.ruoyi.knowledge.personalquestion;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.dto.QuestionRelationshipReview;
import com.ruoyi.knowledge.importing.QuestionRelationshipRevision;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.RelationshipEdit;
import tools.jackson.databind.node.JsonNodeFactory;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.AssetRef;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Copy;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Edit;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Intake;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Origin;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Favorite;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.FavoriteRow;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PersonalQuestionService {
    private static final int MAX_PAGE_SIZE = 100;
    private final PersonalQuestionMapper mapper;
    private final IKbQuestionService questions;
    private final KbReviewService reviews;
    private final KbHtmlCodec html;
    private final QuestionSharedContentService sharedContent;
    private final QuestionV2Mapper relationshipMapper;

    public PersonalQuestionService(PersonalQuestionMapper mapper, IKbQuestionService questions, KbReviewService reviews,
            KbHtmlCodec html, QuestionSharedContentService sharedContent, QuestionV2Mapper relationshipMapper) {
        this.mapper = mapper;
        this.questions = questions;
        this.reviews = reviews;
        this.html = html;
        this.sharedContent = sharedContent;
        this.relationshipMapper = relationshipMapper;
    }

    @Transactional(readOnly = true)
    public PersonalQuestionModels.Page<Copy> list(int pageNum, int pageSize, String q, String subject,
            String questionType, String relationshipIssue) {
        QuestionRelationshipReview.validateFilter(relationshipIssue);
        long owner = currentOwner();
        String keyword = searchTerm(q);
        var page = readPage(pageNum, pageSize, () -> mapper.copies(owner, keyword, optionalCode(subject), optionalCode(questionType), relationshipIssue));
        return new PersonalQuestionModels.Page<>(copies(owner, page.rows()), page.total());
    }

    @Transactional(readOnly = true)
    public Copy get(long id) {
        long owner = currentOwner();
        return copy(owner, requireCopy(mapper.copy(owner, positive(id))));
    }

    @Transactional(readOnly = true)
    public List<Copy> byIds(String ids) {
        long owner = currentOwner();
        List<Long> order = parseIds(ids);
        Map<String, Copy> found = copies(owner, mapper.copiesByIds(owner, order)).stream()
                .collect(Collectors.toMap(Copy::id, Function.identity()));
        return order.stream().map(id -> found.get(Long.toString(id))).filter(Objects::nonNull).toList();
    }

    @KbQualityRead
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Copy createCopy(long sourceId) {
        long owner = currentOwner();
        positive(sourceId);
        CopyRow existing = mapper.copyBySource(owner, sourceId);
        if (existing != null) {
            return copy(owner, existing);
        }
        KbQuestion visible = requirePublic(sourceId);
        Long lockedVersion = mapper.lockPublicVersion(sourceId);
        if (lockedVersion == null || !Objects.equals(lockedVersion, visible.getRowVersion())) {
            throw new ServiceException("公共题版本已变化，请重新打开后复制", 409);
        }
        KbQuestion source = questions.get(sourceId);
        if (!Objects.equals(lockedVersion, source.getRowVersion())) {
            throw new ServiceException("公共题版本已变化，请重新打开后复制", 409);
        }
        try {
            mapper.insertCopy(owner, source);
        } catch (DuplicateKeyException concurrentCopy) {
            return copy(owner, requireCopy(mapper.lockCopyBySource(owner, sourceId)));
        }
        CopyRow saved = requireCopy(mapper.lockCopyBySource(owner, sourceId));
        List<Long> assetIds = source.getAssetIds() == null
                ? List.of() : source.getAssetIds().stream().distinct().toList();
        if (!assetIds.isEmpty()) {
            mapper.insertCopyAssets(saved.id(), assetIds);
        }
        var snapshot = PersonalQuestionSnapshot.withIdentity(PersonalQuestionSnapshot.from(source),
                saved.id(), saved.rowVersion());
        sharedContent.savePersonal(saved.id(), saved.rowVersion(), snapshot,
                PersonalQuestionSnapshot.stemHash(source.getStemHtml()), assetIds, SecurityUtils.getUsername());
        return copy(owner, saved);
    }

    private static long intakeOwner(String key) {
        long owner = currentOwner();
        if (SecurityUtils.isAdmin(owner) || "yumi-materials".equals(SecurityUtils.getUsername())) {
            throw new ServiceException("个人录题须使用本人的教师账号", 403);
        }
        if (key == null || !key.matches(PersonalQuestionModels.INTAKE_KEY)) {
            throw new ServiceException("个人题来源键无效", 400);
        }
        return owner;
    }

    @Transactional(readOnly = true)
    public Copy intakeByKey(String sourceKey) {
        long owner = intakeOwner(sourceKey);
        return intakeResult(owner, mapper.intakeOrigin(owner, sourceKey), null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Copy intake(Intake input) {
        long owner = intakeOwner(input.sourceKey());
        String request = PersonalIntakeContent.requestHash(input);
        Origin existing = mapper.intakeOrigin(owner, input.sourceKey());
        if (existing != null) return intakeResult(owner, existing, request);
        Content data = new PersonalIntakeContent(html).prepare(input.title(), input.stemHtml(),
                input.answerHtml(), input.analysisHtml());
        new PersonalIntakeWriter(mapper, sharedContent).store(owner, input, data, request);
        // A competing transaction may already own this key. A mismatch rolls back our private insert.
        return intakeResult(owner, mapper.intakeOrigin(owner, input.sourceKey()), request);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Copy mergeIntakes(String originalKey, String solvedKey) {
        long owner = intakeOwner(originalKey);
        intakeOwner(solvedKey);
        new PersonalIntakeWriter(mapper, sharedContent).merge(owner, mapper.intakeOrigin(owner, originalKey),
                mapper.intakeOrigin(owner, solvedKey));
        return intakeResult(owner, mapper.intakeOrigin(owner, originalKey), null);
    }

    @Transactional(readOnly = true)
    public List<Copy> originals(String sourceDigest) {
        PersonalIntakeWriter.digest(sourceDigest);
        long owner = intakeOwner(sourceDigest);
        var sources = new java.util.LinkedHashMap<Long, Origin>();
        for (Origin origin : mapper.originalSources(owner, sourceDigest, null)) {
            sources.putIfAbsent(origin.copyId(), origin);
        }
        if (sources.isEmpty()) return List.of();
        if (sources.size() > MAX_PAGE_SIZE) throw new ServiceException("单批原题查询最多100题", 400);
        List<Long> ids = List.copyOf(sources.keySet());
        var snapshots = mapper.activeSnapshots(owner, ids).stream().collect(Collectors.toMap(
                PersonalQuestionModels.SnapshotRow::revisionId, Function.identity()));
        return mapper.copiesByIds(owner, ids).stream().map(row -> {
            var stored = snapshots.get(row.contentRevisionId());
            if (row.sourceQuestionId() != null || stored == null) throw conflict();
            return sourceView(detailed(row, List.of(), stored, List.of()), sources.get(row.id()));
        }).toList();
    }

    private Copy intakeResult(long owner, Origin origin, String request) {
        if (origin == null || origin.copyId() == null) {
            throw new ServiceException("个人题目不存在", 404);
        }
        if (request != null && !request.equals(origin.requestHash())) {
            throw new ServiceException("来源键已用于另一份内容，请读回原题按版本修订", 409);
        }
        CopyRow row = requireCopy(request == null ? mapper.copy(owner, origin.copyId())
                : mapper.lockCopy(owner, origin.copyId()));
        if (row.sourceQuestionId() != null) throw conflict();
        return sourceView(copy(owner, row), origin);
    }

    private Copy sourceView(Copy result, Origin origin) {
        if (result.questionV2() == null || !result.questionV2().isObject()) throw conflict();
        // Show the requested source, including the original revision, without rewriting the saved snapshot.
        ((tools.jackson.databind.node.ObjectNode) result.questionV2()).withObjectProperty("sourceSnapshot")
                .put("sourceKey", origin.sourceKey()).put("sourceRef", origin.sourceRef())
                .put("intakeRowVersion", Long.toString(origin.copyVersion()))
                .put("intakeRevisionId", Long.toString(origin.revisionId()));
        return result;
    }

    @Transactional
    public Copy updateCopy(long id, Edit edit) {
        long owner = currentOwner();
        CopyRow current = requireCopy(mapper.lockCopy(owner, positive(id)));
        requireVersion(current, version(edit.rowVersion()));
        String title = edit.title().strip();
        if (title.isEmpty()) {
            throw new ServiceException("题目名称不能为空", 400);
        }
        List<Long> assets = mapper.copyAssets(owner, List.of(id)).stream().map(AssetRef::assetId).toList();
        Content content = current.sourceQuestionId() == null
                ? new PersonalIntakeContent(html).prepare(title, edit.stemHtml(), edit.answerHtml(), edit.analysisHtml())
                : editedCopy(current, edit, title, assets);
        var stored = mapper.copySnapshot(owner, id);
        var snapshot = stored == null ? null : PersonalQuestionSnapshot.parse(stored.snapshot());
        if (current.sourceQuestionId() == null) {
            var source = PersonalIntakeWriter.reference(snapshot == null ? null :
                    snapshot.path("sourceSnapshot").path("sourceRef").asString(""));
            try {
                mapper.updateDirectHash(owner, id,
                        PersonalIntakeWriter.identity(current.subject(), current.questionType(), content, source));
            } catch (DuplicateKeyException duplicate) {
                throw new ServiceException("修改后的内容与本人另一题相同", 409);
            }
        }
        if (snapshot != null) {
            PersonalQuestionSnapshot.update(snapshot, current, content);
        }
        if (mapper.updateCopy(owner, id, current.rowVersion(), content) != 1) {
            throw conflict();
        }
        CopyRow saved = requireCopy(mapper.copy(owner, id));
        if (snapshot != null) {
            sharedContent.savePersonal(id, saved.rowVersion(),
                    PersonalQuestionSnapshot.withIdentity(snapshot, id, saved.rowVersion()),
                    PersonalQuestionSnapshot.stemHash(content.stemHtml()), assets, SecurityUtils.getUsername());
        }
        return copy(owner, saved);
    }

    @KbQualityRead
    @Transactional
    public Copy reviseRelationships(long id, RelationshipEdit edit) {
        var reason = edit.missingKnowledgePointReason() == null
                ? JsonNodeFactory.instance.missingNode() : JsonNodeFactory.instance.stringNode(edit.missingKnowledgePointReason());
        QuestionRelationshipRevision.validate(edit.metadata(), reason, "metadata");
        long owner = currentOwner();
        CopyRow current = requireCopy(mapper.lockCopy(owner, positive(id)));
        requireVersion(current, version(edit.rowVersion()));
        var stored = mapper.copySnapshot(owner, id);
        long desired = version(edit.expectedContentRevisionId());
        if (desired == 0) {
            throw new ServiceException("expectedContentRevisionId 须为正整数", 400);
        }
        QuestionRelationshipRevision.requireRevision(stored == null ? null : stored.revisionId(), desired);
        var snapshot = PersonalQuestionSnapshot.parse(stored.snapshot());
        QuestionRelationshipRevision.validateReferences(relationshipMapper, edit.metadata(), current.subject());
        if (!QuestionRelationshipRevision.replace(snapshot, edit.metadata(), reason)) {
            return copy(owner, current);
        }
        PersonalTeachingRecord.invalidate(snapshot, true);
        if (mapper.touchCopy(owner, id, current.rowVersion()) != 1) {
            throw conflict();
        }
        long savedVersion = current.rowVersion() + 1;
        List<Long> assets = mapper.copyAssets(owner, List.of(id)).stream().map(AssetRef::assetId).toList();
        sharedContent.savePersonal(id, savedVersion, PersonalQuestionSnapshot.withIdentity(snapshot, id, savedVersion),
                PersonalQuestionSnapshot.stemHash(current.stemHtml()), assets, SecurityUtils.getUsername());
        return copy(owner, requireCopy(mapper.copy(owner, id)));
    }

    @Transactional
    public void deleteCopy(long id, String rowVersion) {
        long owner = currentOwner();
        CopyRow current = requireCopy(mapper.lockCopy(owner, positive(id)));
        requireVersion(current, version(rowVersion));
        if (mapper.deleteCopy(owner, id, current.rowVersion()) != 1) {
            throw conflict();
        }
    }

    @KbQualityRead
    @Transactional(readOnly = true)
    public PersonalQuestionModels.Page<Favorite> favorites(int pageNum, int pageSize, String q, String subject, String questionType) {
        long owner = currentOwner();
        String keyword = searchTerm(q);
        String subjectCode = optionalCode(subject);
        String typeCode = optionalCode(questionType);
        String approvalJson = keyword == null && subjectCode == null && typeCode == null
                ? null : reviews.approvalJson();
        boolean misiaiPublicationEnabled = reviews.misiaiPublicationEnabled();
        var page = readPage(pageNum, pageSize,
                () -> mapper.favorites(owner, keyword, subjectCode, typeCode, approvalJson, misiaiPublicationEnabled));
        List<FavoriteRow> records = page.rows();
        Map<Long, KbQuestion> readable = publicQuestions(records.stream().map(FavoriteRow::sourceQuestionId).toList())
                .stream().collect(Collectors.toMap(KbQuestion::getId, Function.identity()));
        List<Favorite> rows = records.stream()
                .map(row -> favorite(row, readable.get(row.sourceQuestionId()))).toList();
        return new PersonalQuestionModels.Page<>(rows, page.total());
    }

    @Transactional(readOnly = true)
    public List<String> favoriteStatus(String ids) {
        return mapper.favoriteStatus(currentOwner(), parseIds(ids)).stream().map(String::valueOf).toList();
    }

    @KbQualityRead
    @Transactional
    public void favorite(long sourceId) {
        long owner = currentOwner();
        positive(sourceId);
        if (!mapper.favoriteStatus(owner, List.of(sourceId)).isEmpty()) {
            return;
        }
        requirePublic(sourceId);
        mapper.insertFavorite(owner, sourceId);
    }

    @Transactional
    public void unfavorite(long sourceId) {
        mapper.deleteFavorite(currentOwner(), positive(sourceId));
    }

    @Transactional(readOnly = true)
    public void requireCopyAsset(long id, long assetId) {
        if (!mapper.hasCopyAsset(currentOwner(), positive(id), positive(assetId))) {
            throw new ServiceException("副本附件不存在", 404);
        }
    }

    private Content editedCopy(CopyRow current, Edit edit, String title, List<Long> assets) {
        Set<String> assetIds = assets.stream().map(String::valueOf).collect(Collectors.toUnmodifiableSet());
        String stem = part(edit.stemHtml(), current.stemHtml(), "stem", assetIds);
        if (stem == null) {
            throw new ServiceException("副本题干不能为空", 400);
        }
        String answer = part(edit.answerHtml(), current.answerHtml(), "answer", assetIds);
        String analysis = part(edit.analysisHtml(), current.analysisHtml(), "analysis", assetIds);
        Element stemBody = Jsoup.parseBodyFragment(stem).body();
        if (stemBody.text().isBlank() && stemBody.selectFirst("img,svg,[data-latex]") == null) {
            throw new ServiceException("副本题干不能为空", 400);
        }
        return new Content(title, stem, stemBody.text(), answer, analysis);
    }

    private String part(String value, String current, String kind, Set<String> assetIds) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.equals(current)) {
            return current;
        }
        Element field = new Element("div").attr("data-part", kind).html(value);
        for (Element image : field.select("img")) {
            String assetId = image.attr("data-asset-id");
            String src = image.attr("src");
            if (assetId.isEmpty() && src.startsWith("kb-asset:")) {
                assetId = src.substring("kb-asset:".length());
            }
            if (!assetIds.contains(assetId) || (!src.isEmpty() && !src.equals("kb-asset:" + assetId))) {
                throw new ServiceException("副本只可使用创建时的题图", 400);
            }
            image.attr("src", "kb-asset:" + assetId).attr("data-asset-id", assetId);
        }
        for (Element math : field.select("[data-tex]:not([data-latex])")) {
            if ("span".equals(math.tagName())) {
                math.attr("data-latex", math.attr("data-tex"));
            }
        }
        return html.sanitize(field);
    }

    private List<KbQuestion> publicQuestions(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        KbQuestionQuery query = new KbQuestionQuery();
        query.setPurpose("NORMAL");
        query.setPageNum(null);
        query.setPageSize(null);
        query.setIds(ids);
        return questions.list(query);
    }

    private KbQuestion requirePublic(long id) {
        return publicQuestions(List.of(id)).stream().filter(question -> Objects.equals(question.getId(), id))
                .findFirst().orElseThrow(() -> new ServiceException("公共题不存在或当前不可用", 404));
    }

    private Favorite favorite(FavoriteRow row, KbQuestion question) {
        String id = Long.toString(row.sourceQuestionId());
        return question == null
                ? new Favorite(id, id, false, null, null, null, null, row.createTime())
                : new Favorite(id, id, true, question.getTitle(), question.getSubject(),
                        question.getQuestionType(), question.getStemHtml(), row.createTime());
    }

    private Copy copy(long owner, CopyRow row) {
        List<String> assets = mapper.copyAssets(owner, List.of(row.id())).stream()
                .map(asset -> Long.toString(asset.assetId())).toList();
        var stored = mapper.copySnapshot(owner, row.id());
        if (stored == null) {
            return new Copy(Long.toString(row.id()), Objects.toString(row.sourceQuestionId(), null), Long.toString(row.rowVersion()),
                    row.title(), row.subject(), row.questionType(), row.stemHtml(), row.answerHtml(), row.analysisHtml(),
                    assets, row.createTime(), row.updateTime(), null, null, null, List.of(),
                    QuestionRelationshipReview.from(true, false, null, null));
        }
        var record = PersonalQuestionSnapshot.withIdentity(PersonalQuestionSnapshot.parse(stored.snapshot()),
                row.id(), row.rowVersion());
        var names = record.path("metadata").path("chapterRefs").isArray() && SecurityUtils.hasPermi("knowledge:outline:query")
                ? mapper.copyChapterNames(owner, row.id()) : List.<PersonalQuestionModels.ChapterName>of();
        return renderCopy(row, assets, stored, names, record);
    }

    private Copy detailed(CopyRow row, List<String> assets, PersonalQuestionModels.SnapshotRow stored,
            List<PersonalQuestionModels.ChapterName> names) {
        var record = PersonalQuestionSnapshot.withIdentity(PersonalQuestionSnapshot.parse(stored.snapshot()),
                row.id(), row.rowVersion());
        return renderCopy(row, assets, stored, names, record);
    }

    private Copy renderCopy(CopyRow row, List<String> assets, PersonalQuestionModels.SnapshotRow stored,
            List<PersonalQuestionModels.ChapterName> names, tools.jackson.databind.node.ObjectNode record) {
        return new Copy(Long.toString(row.id()), Objects.toString(row.sourceQuestionId(), null), Long.toString(row.rowVersion()),
                row.title(), row.subject(), row.questionType(), row.stemHtml(), row.answerHtml(), row.analysisHtml(),
                assets, row.createTime(), row.updateTime(), Long.toString(stored.revisionId()),
                record, record.get("metadata"), names,
                QuestionRelationshipReview.from(!row.hasPoint(), row.hasPrimary(), stored.revisionId(),
                        record.path("sourceSnapshot").path("missingKnowledgePointReason").asString(null)));
    }

    private List<Copy> copies(long owner, List<CopyRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> assets = mapper.copyAssets(owner, rows.stream().map(CopyRow::id).toList())
                .stream().collect(Collectors.groupingBy(AssetRef::copyId,
                        Collectors.mapping(a -> Long.toString(a.assetId()), Collectors.toList())));
        return rows.stream().map(row -> new Copy(Long.toString(row.id()), Objects.toString(row.sourceQuestionId(), null),
                Long.toString(row.rowVersion()), row.title(), row.subject(), row.questionType(), row.stemHtml(),
                row.answerHtml(), row.analysisHtml(), assets.getOrDefault(row.id(), List.of()),
                row.createTime(), row.updateTime(),
                row.contentRevisionId() == null ? null : row.contentRevisionId().toString(), null, null, List.of(),
                QuestionRelationshipReview.from(!row.hasPoint(), row.hasPrimary(), row.contentRevisionId(), null))).toList();
    }

    private static <T> PersonalQuestionModels.Page<T> readPage(int number, int size, Supplier<List<T>> load) {
        if (number < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ServiceException("页码从1开始，每页1至100条", 400);
        }
        Page<T> page = PageHelper.startPage(number, size);
        page.setReasonable(false);
        try {
            List<T> rows = load.get();
            return new PersonalQuestionModels.Page<>(rows, page.getTotal());
        } finally {
            PageHelper.clearPage();
        }
    }

    private static List<Long> parseIds(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ServiceException("至少传入一个有效ID", 400);
        }
        String[] values = raw.split(",", 101);
        if (values.length > 100) {
            throw new ServiceException("一次最多传100个ID", 400);
        }
        return Arrays.stream(values).map(value -> positive(version(value))).distinct().toList();
    }

    private static String searchTerm(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String value = q.strip();
        if (value.length() > 100) {
            throw new ServiceException("关键词最多100个字符", 400);
        }
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String optionalCode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String code = value.strip();
        if (!code.matches("[A-Za-z][A-Za-z0-9_]{0,39}")) {
            throw new ServiceException("筛选选项无效", 400);
        }
        return code;
    }

    private static long version(String value) {
        try {
            if (value == null || !value.matches("0|[1-9][0-9]{0,18}")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new ServiceException("ID或版本无效", 400);
        }
    }

    private static long positive(long id) {
        if (id <= 0) {
            throw new ServiceException("ID无效", 400);
        }
        return id;
    }

    private static CopyRow requireCopy(CopyRow row) {
        if (row == null) {
            throw new ServiceException("个人题目不存在", 404);
        }
        return row;
    }

    private static void requireVersion(CopyRow current, long expected) {
        if (current.rowVersion() != expected) {
            throw conflict();
        }
    }

    private static ServiceException conflict() {
        return new ServiceException("副本已变化，请刷新后重试", 409);
    }

    private static long currentOwner() {
        return SecurityUtils.getUserId();
    }
}
