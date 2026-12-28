package com.ruoyi.knowledge.service.impl;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.choice;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.ids;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.text;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.version;

import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbDerivation;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbQuestionKp;
import com.ruoyi.knowledge.dto.KbLineage;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.html.KbHtmlLayout;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOccurrenceMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.service.IKbKpService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.storage.IKbAssetService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 公共题目元数据和导入写入边界，正文只由导入服务调用。 */
@Service
public class KbQuestionServiceImpl implements IKbQuestionService {
    private final KbQuestionMapper mapper;
    private final KbKpMapper points;
    private final IKbKpService kpService;
    private final IKbAssetService assets;
    private final KbOccurrenceMapper occurrences;
    private final KnowledgeDictionary dictionary;
    private final QuestionSharedContentService shared;
    private final com.ruoyi.knowledge.review.KbReviewService reviews;

    public KbQuestionServiceImpl(
            KbQuestionMapper mapper,
            KbKpMapper points,
            IKbKpService kpService,
            IKbAssetService assets,
            KbOccurrenceMapper occurrences,
            KnowledgeDictionary dictionary,
            com.ruoyi.knowledge.review.KbReviewService reviews,
            QuestionSharedContentService shared) {
        this.mapper = mapper;
        this.points = points;
        this.kpService = kpService;
        this.assets = assets;
        this.occurrences = occurrences;
        this.dictionary = dictionary;
        this.reviews = reviews;
        this.shared = shared;
    }

    public void prepareQuery(KbQuestionQuery query) {
        com.ruoyi.knowledge.dto.QuestionRelationshipReview.validateFilter(query.getRelationshipIssue());
        query.setStage(org.apache.commons.lang3.StringUtils.trimToNull(query.getStage()));
        query.setGrade(org.apache.commons.lang3.StringUtils.trimToNull(query.getGrade()));
        query.setTerm(org.apache.commons.lang3.StringUtils.trimToNull(query.getTerm()));
        query.setTextbookVersion(TextbookOptions.normalizeVersion(query.getTextbookVersion()));
        TextbookOptions.validate(query.getGrade(), query.getTerm());
        query.setChapterMatch(choice(query.getChapterMatch(), "EXACT", "EXACT", "SUBTREE"));
        if ("SUBTREE".equals(query.getChapterMatch())) {
            if (query.getOutlineNodeId() == null || query.getOutlineNodeId() <= 0L) {
                throw new ServiceException("包含子节查询需要有效的章节节点", 400);
            }
            query.useOutlineSubtree(mapper.selectOutlineSubtree(query.getOutlineNodeId(), query.getOutlineId()));
        }
        if (query.getStage() != null && !List.of("PRIMARY", "JUNIOR").contains(query.getStage()))
            throw new ServiceException("学段须为 PRIMARY 或 JUNIOR", 400);
        if (query.getSourceId() != null
                && query.getExamSourceId() != null
                && Boolean.TRUE.equals(query.getVerifiedOnly())
                && !Objects.equals(query.getSourceId(), query.getExamSourceId()))
            throw new ServiceException("sourceId与examSourceId核实作用域冲突", 400);
        if (Boolean.FALSE.equals(query.getWrongOnly()) && query.getWrongSourceId() != null)
            throw new ServiceException("wrongSourceId不能与wrongOnly=false组合", 400);
        if (query.getExamRegionCode() != null) {
            List<String> regions = mapper.examRegionCodes(query.getExamRegionCode());
            if (regions.isEmpty()) throw new ServiceException("考试区域不存在", 400);
            boolean national = List.of("CN", "00000000").contains(query.getExamRegionCode());
            if (national && regions.contains("00000000")) query.setExamRegionCode("00000000");
            query.setExamRegionCodes(
                    Boolean.TRUE.equals(query.getExamRegionDescendants())
                            ? regions
                            : national
                                    ? regions.stream().filter(code -> "CN".equals(code) || "00000000".equals(code)).toList()
                                    : List.of(query.getExamRegionCode()));
        } else if (Boolean.TRUE.equals(query.getExamRegionDescendants()))
            throw new ServiceException("examRegionDescendants需要examRegionCode", 400);
        if (query.getExamYear() != null && (query.getExamYear() < 1 || query.getExamYear() > 9999))
            throw new ServiceException("考试年份无效", 400);
        query.setMatchMode(choice(query.getMatchMode(), "CONTAINS", "CONTAINS", "FULLTEXT", PureStem.MODE));
        PureStem.prepare(query);
        if (query.getMethodRole() != null && query.getMethodCode() == null)
            throw new ServiceException("methodRole 需要 methodCode", 400);
        if (query.getKpId() != null) {
            if (Boolean.FALSE.equals(query.getExpand())) found(points.selectById(query.getKpId()));
            else query.setMatchedIds(new ArrayList<>(kpService.matchingQuestionIds(query.getKpId(), true)));
        }
    }

    @com.ruoyi.knowledge.review.KbQualityRead(allowExplicitMaintenanceLookup = true)
    @Transactional(readOnly = true)
    public List<KbQuestion> list(KbQuestionQuery query) {
        query.setPurpose(choice(query.getPurpose(), "NORMAL", "NORMAL", "MAINTENANCE"));
        query.useMisiaiPublication("NORMAL".equals(query.getPurpose()) && reviews.misiaiPublicationEnabled());
        if ("NORMAL".equals(query.getPurpose())) {
            if (query.getStatus() != null && !"READY".equals(query.getStatus()))
                { throw new ServiceException("NORMAL用途不能筛选非正常状态", 400); }
            query.setApprovalJson(reviews.approvalJson(query.getIds()));
        } else {
            com.ruoyi.common.utils.SecurityUtils.getLoginUser();
            if (!com.ruoyi.common.utils.SecurityUtils.hasPermi("knowledge:question:query"))
                { throw new ServiceException("维护查询需要题目查看权限", 403); }
            query.setApprovalJson(null);
        }
        boolean chapterFilter = query.isTextbookFiltered() || query.getOutlineId() != null || query.getOutlineNodeId() != null;
        query.useProductChapterInference(chapterFilter && canReadProductChapterEvidence());
        List<KbQuestion> page = query.isMisiaiPublicationEnabled() ? selectTeacherPage(query) : mapper.selectList(query);
        if (page.isEmpty()) return page;
        List<Long> questionIds = page.stream().map(KbQuestion::getId).toList();
        Map<Long, List<Long>> kpIds = mapper.selectKpsForQuestions(questionIds).stream()
                .collect(Collectors.groupingBy(KbQuestionKp::getQuestionId,
                        Collectors.mapping(KbQuestionKp::getKpId, Collectors.toList())));
        Map<Long, List<KbOccurrence>> examMatches = occurrences.matchedExamForQuestions(questionIds, query).stream()
                .collect(Collectors.groupingBy(KbOccurrence::getQuestionId));
        Map<Long, List<KbOccurrence>> wrongMatches = occurrences.matchedWrongForQuestions(questionIds, query).stream()
                .collect(Collectors.groupingBy(KbOccurrence::getQuestionId));
        for (KbQuestion question : page) {
            normalizeLegacyContentKind(question);
            question.setKpIds(kpIds.getOrDefault(question.getId(), List.of()));
            question.setReadinessReasons(readiness(question));
            question.setMatchedExamOccurrences(examMatches.getOrDefault(question.getId(), List.of()));
            question.setMatchedWrongOccurrences(wrongMatches.getOrDefault(question.getId(), List.of()));
        }
        return page;
    }

    private List<KbQuestion> selectTeacherPage(KbQuestionQuery query) {
        List<Long> ids = mapper.selectTeacherPageIds(query);
        List<KbQuestion> bodies = ids.isEmpty() ? List.of() : mapper.selectTeacherPageBodies(ids);
        if (ids instanceof com.github.pagehelper.Page<?> page) {
            var result = new com.github.pagehelper.Page<KbQuestion>(page.getPageNum(), page.getPageSize(), page.isCount());
            result.setTotal(page.getTotal());
            result.addAll(bodies);
            return result;
        }
        return bodies;
    }

    @com.ruoyi.knowledge.review.KbQualityRead
    @Transactional(readOnly = true)
    public List<KbQuestion> getMany(List<Long> ids) {
        if (ids == null || ids.size() > 500 || ids.stream().anyMatch(Objects::isNull)) { throw new ServiceException("题目批查最多500个有效ID", 400); }
        if (ids.isEmpty()) { return List.of(); }
        KbQuestionQuery query = new KbQuestionQuery();
        // This bounded ID lookup must not inherit PageHelper's list-query defaults.
        query.setPageNum(null);
        query.setPageSize(null);
        query.setIds(ids.stream().distinct().toList());
        List<KbQuestion> rows = mapper.selectList(query);
        Map<Long, List<Long>> kpIds = mapper.selectKpsForQuestions(query.getIds()).stream().collect(Collectors.groupingBy(KbQuestionKp::getQuestionId, Collectors.mapping(KbQuestionKp::getKpId, Collectors.toList())));
        Map<Long, List<Long>> assetIds = mapper.selectAssetsForQuestions(query.getIds()).stream().collect(Collectors.groupingBy(com.ruoyi.knowledge.review.ReviewModels.QuestionAsset::questionId, Collectors.mapping(com.ruoyi.knowledge.review.ReviewModels.QuestionAsset::assetId, Collectors.toList())));
        Map<Long, List<KbOccurrence>> exams = occurrences.matchedExamForQuestions(query.getIds(), null).stream().collect(Collectors.groupingBy(KbOccurrence::getQuestionId));
        Map<Long, List<KbOccurrence>> wrongs = occurrences.matchedWrongForQuestions(query.getIds(), null).stream().collect(Collectors.groupingBy(KbOccurrence::getQuestionId));
        Map<Long, KbQuestion> byId = rows.stream().collect(Collectors.toMap(KbQuestion::getId, q -> q));
        for (KbQuestion q : rows) {
            normalizeLegacyContentKind(q);
            q.setKpIds(kpIds.getOrDefault(q.getId(), List.of()));
            q.setAssetIds(assetIds.getOrDefault(q.getId(), List.of()));
            q.setMatchedExamOccurrences(exams.getOrDefault(q.getId(), List.of()));
            q.setMatchedWrongOccurrences(wrongs.getOrDefault(q.getId(), List.of()));
            q.setReadinessReasons(readiness(q));
        }
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    @com.ruoyi.knowledge.review.KbQualityRead
    @Transactional(readOnly = true)
    public KbQuestion get(Long id) {
        KbQuestion data = found(mapper.selectById(id));
        normalizeLegacyContentKind(data);
        data.setKpIds(mapper.selectKpIds(id));
        data.setAssetIds(mapper.selectAssetIds(id));
        data.setContentHash(reviews.contentHash(data));
        data.setIsRealExam(mapper.isRealExam(id));
        data.setReadinessReasons(readiness(data));
        data.setMatchedExamOccurrences(occurrences.matchedExam(id, null));
        data.setMatchedWrongOccurrences(occurrences.matchedWrong(id, null));
        return data;
    }

    @Override
    @Transactional(readOnly = true)
    public void includeChapterNames(KbQuestion question) {
        if (SecurityUtils.hasPermi("knowledge:outline:query")) {
            question.setChapterNames(mapper.selectChapterNames(question.getId(), question.getRowVersion(),
                    question.getContentRevisionId(), canReadProductChapterEvidence()));
        }
    }

    private static boolean canReadProductChapterEvidence() {
        var authentication = SecurityUtils.getAuthentication();
        return authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof LoginUser login
                && login.getPermissions() != null
                && SecurityUtils.hasPermi(login.getPermissions(), "knowledge:outline:query")
                && SecurityUtils.hasPermi(login.getPermissions(), "knowledge:product:query");
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "QUESTION")
    @Transactional
    public KbQuestion updateDifficultyMetadata(KbQuestion input, boolean hasRemark) {
        KbQuestion old = found(mapper.lockById(input.getId()));
        version(input.getRowVersion(), old.getRowVersion());
        if ("DELETED".equals(old.getStatus()) || "RETIRED".equals(old.getStatus()))
            throw new ServiceException("删除或停用题须先显式恢复草稿", 409);
        if (!input.isDifficultyCoefficientSpecified())
            throw new ServiceException("须提供 difficultyCoefficient", 400);
        if ("SOURCE_COEFFICIENT".equals(old.getDifficultySource())
                && !Objects.equals(input.getDifficultyCoefficient(), old.getDifficultyCoefficient())) {
            throw new ServiceException("五档难度采用原始系数，不可在旧版难度接口改动该系数", 409);
        }
        if (!hasRemark) input.setRemark(old.getRemark());
        if (old.getV2RecordJson() != null && !Objects.equals(input.getRemark(), old.getRemark()))
            throw new ServiceException("V2 难度修订须保留原备注", 409);
        String level = input.getDifficulty();
        if (level != null) {
            if (!level.matches("[A-Z][A-Z0-9_]{0,39}")) throw new ServiceException("难度分类格式无效", 400);
            dictionary.validate("kb_difficulty", level, "难度");
        }
        if ((level == null || level.equals(old.getDifficulty()))
                && Objects.equals(input.getDifficultyCoefficient(), old.getDifficultyCoefficient())
                && Objects.equals(input.getRemark(), old.getRemark())) return get(old.getId());
        changed(mapper.updateDifficultyMetadata(input));
        KbQuestion saved = get(old.getId());
        if (saved.getContentRevisionId() != null) shared.revisePublicDifficulty(saved);
        return saved;
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "QUESTION")
    @Transactional
    public KbQuestion updateMetadata(KbQuestion input) {
        KbQuestion data = found(mapper.lockById(input.getId()));
        requireCompatibleIntake(data, input);
        version(input.getRowVersion(), data.getRowVersion());
        if ("DELETED".equals(data.getStatus()) || "RETIRED".equals(data.getStatus()))
            { throw new ServiceException("删除或停用题须先显式恢复草稿", 409); }
        if ("READY".equals(input.getStatus()) && !"READY".equals(data.getStatus()))
            { throw new ServiceException("请使用独立批准接口，普通编辑不能设为正常", 403); }
        data.setKpIds(mapper.selectKpIds(data.getId()));
        data.setAssetIds(mapper.selectAssetIds(data.getId()));
        String previousContent = com.ruoyi.knowledge.review.KbQuestionFingerprint.content(data);
        String previousRemark = data.getRemark();
        String previousStatus = data.getStatus();
        if (input.getStatus() != null && !Objects.equals(input.getStatus(), previousStatus))
            { throw new ServiceException("状态变更请使用独立审核动作", 409); }
        if (input.getKpIds() != null) { data.setKpIds(input.getKpIds()); }
        if (input.getTitle() != null) data.setTitle(input.getTitle());
        if (input.getStatus() != null) data.setStatus(input.getStatus());
        if (input.getSubject() != null) data.setSubject(input.getSubject());
        if (input.getContentKind() != null) data.setContentKind(input.getContentKind());
        if (input.getLayoutMode() != null) data.setLayoutMode(input.getLayoutMode());
        if (input.getUnitKind() != null) data.setUnitKind(input.getUnitKind());
        if (input.getPaginationMode() != null) data.setPaginationMode(input.getPaginationMode());
        if (input.getLayoutNote() != null) data.setLayoutNote(input.getLayoutNote());
        if (input.getQuestionType() != null) data.setQuestionType(input.getQuestionType());
        if (input.getDifficulty() != null) data.setDifficulty(input.getDifficulty());
        if (input.isDifficultyCoefficientSpecified()) data.setDifficultyCoefficient(input.getDifficultyCoefficient());
        if (input.getSourceNote() != null) data.setSourceNote(input.getSourceNote());
        if (input.getCreationKind() != null
                && !Objects.equals(input.getCreationKind(), data.getCreationKind())) {
            if ("DERIVED".equals(input.getCreationKind())
                    || "DERIVED".equals(data.getCreationKind()))
                throw new ServiceException("变式身份只能通过新建变式建立", 400);
            data.setCreationKind(input.getCreationKind());
        }
        data.setRemark(input.getRemark());
        data.setUpdateBy(input.getUpdateBy());
        data.setStatus("DRAFT");
        validate(data);
        if (Objects.equals(previousContent, com.ruoyi.knowledge.review.KbQuestionFingerprint.content(data))
                && Objects.equals(previousRemark, data.getRemark())) {
            data.setStatus(previousStatus);
            return get(data.getId());
        }
        changed(mapper.update(data));
        relations(data);
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional
    public KbQuestion createImportedQuestion(KbQuestion data) {
        if ("DERIVED".equals(data.getCreationKind())) throw new ServiceException("变式须通过母题导入", 400);
        return create(data, false);
    }

    private KbQuestion create(KbQuestion data, boolean derived) {
        data.setId(null);
        data.setStatus("DRAFT");
        data.setCreationKind(
                derived
                        ? "DERIVED"
                        : choice(
                                data.getCreationKind(),
                                "EXTRACTED",
                                "UNKNOWN",
                                "EXTRACTED",
                                "AUTHORED"));
        data.setKpIds(ids(data.getKpIds()));
        data.setAssetIds(ids(data.getAssetIds()));
        validate(data);
        reviews.validateNewUnit(data);
        mapper.insert(data);
        relations(data);
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "QUESTION")
    @Transactional
    public KbQuestion updateImportedQuestion(KbQuestion input) {
        KbQuestion old = found(mapper.lockById(input.getId()));
        requireCompatibleIntake(old, input);
        version(input.getRowVersion(), old.getRowVersion());
        if ("DELETED".equals(old.getStatus()) || "RETIRED".equals(old.getStatus()))
            { throw new ServiceException("删除或停用题须先显式恢复草稿", 409); }
        old.setKpIds(mapper.selectKpIds(old.getId()));
        old.setAssetIds(mapper.selectAssetIds(old.getId()));
        String previousContent = com.ruoyi.knowledge.review.KbQuestionFingerprint.content(old);
        String previousStatus = old.getStatus();
        if (input.getTitle() == null) input.setTitle(old.getTitle());
        if (input.getSubject() == null) input.setSubject(old.getSubject());
        if (input.getContentKind() == null) input.setContentKind(old.getContentKind());
        if (input.getLayoutMode() == null) input.setLayoutMode(old.getLayoutMode());
        if (input.getUnitKind() == null) input.setUnitKind(old.getUnitKind());
        if (input.getPaginationMode() == null) input.setPaginationMode(old.getPaginationMode());
        if (input.getLayoutNote() == null) input.setLayoutNote(old.getLayoutNote());
        if (input.getQuestionType() == null) input.setQuestionType(old.getQuestionType());
        if (input.getDifficulty() == null) input.setDifficulty(old.getDifficulty());
        if (!input.isDifficultyCoefficientSpecified()) input.setDifficultyCoefficient(old.getDifficultyCoefficient());
        if (input.getSourceNote() == null) input.setSourceNote(old.getSourceNote());
        input.setStatus("DRAFT");
        if (input.getKpIds() == null) input.setKpIds(mapper.selectKpIds(old.getId()));
        if (input.getAssetIds() == null) input.setAssetIds(mapper.selectAssetIds(old.getId()));
        input.setCreationKind(old.getCreationKind());
        validate(input);
        if (Objects.equals(previousContent, com.ruoyi.knowledge.review.KbQuestionFingerprint.content(input))) {
            input.setStatus(previousStatus);
            return get(input.getId());
        }
        if ("READY".equals(previousStatus)) {
            throw new ServiceException("正式题请使用同版审校修订；停用后可按草稿修订", 409);
        }
        changed(mapper.update(input));
        relations(input);
        return get(input.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional
    public KbQuestion deriveImportedQuestion(
            Long parentId,
            KbQuestion data,
            List<Long> auxiliary,
            String operation,
            String change,
            String preserved) {
        // V2 requests predating derivation details can still save a draft. Approval requires a complete relation.
        boolean missingV2Details = data.isIntakeV2() && operation == null && "".equals(change) && "".equals(preserved);
        if (!missingV2Details) {
            text(change, "改动说明", 20000);
            text(preserved, "保留说明", 20000);
            dictionary.validate("kb_derivation_operation", operation, "变式操作");
        }
        List<Long> parents = new ArrayList<>(ids(auxiliary));
        if (parents.contains(parentId)) throw new ServiceException("主母题不能重复作为辅助题", 400);
        parents.add(parentId);
        parents.sort(Long::compareTo);
        for (Long id : parents) found(mapper.lockById(id));
        reviews.assertUsable(parents);
        var frozenParent = reviews.freezeParent(parentId, data.getExpectedParentRowVersion(),
                data.getExpectedParentStemHash(), data.getExpectedParentContentHash());
        KbQuestion child = create(data, true);
        child.setReviewParentFreeze(frozenParent);
        for (Long id : parents) {
            KbDerivation edge = new KbDerivation();
            edge.setParentQuestionId(id);
            edge.setChildQuestionId(child.getId());
            edge.setIsPrimary(id.equals(parentId));
            edge.setOperation(operation);
            edge.setChangeNote(change);
            edge.setPreservedNote(preserved);
            edge.setCreateBy(data.getCreateBy());
            mapper.insertDerivation(edge);
        }
        return child;
    }

    public void bindReviewImport(KbQuestion saved, KbQuestion input, String actor, String fingerprint) {
        reviews.bindImport(saved, input, actor, fingerprint);
    }

    public void delete(Long[] values) {
        throw new ServiceException("旧DELETE不再执行物理删除；请携当前版本调用soft-delete", 409);
    }

    public KbLineage lineage(Long id) {
        get(id);
        KbLineage result = new KbLineage();
        result.setParents(mapper.selectParents(id));
        result.setChildren(mapper.selectChildren(id));
        result.setAncestorSources(occurrences.selectAncestorSources(id));
        result.setNotice("祖先出处仅用于追溯，不表示当前题在这些来源中出现。");
        return result;
    }

    private void validate(KbQuestion data) {
        data.setTitle(text(data.getTitle(), "题目标题", 300));
        dictionary.validate("kb_subject", data.getSubject(), "学科");
        data.setContentKind(choice(data.getContentKind(), "EXERCISE", "EXERCISE", "KNOWLEDGE"));
        dictionary.validate("kb_content_kind", data.getContentKind(), "内容类型");
        dictionary.validate("kb_question_type", data.getQuestionType(), "题型");
        if (data.getQuestionType() != null && !data.getQuestionType().isBlank()) {
            boolean knowledgeType =
                    "KNOWLEDGE_EXPLANATION".equals(data.getQuestionType())
                            || "KNOWLEDGE_REVIEW".equals(data.getQuestionType());
            if ("KNOWLEDGE".equals(data.getContentKind()) != knowledgeType)
                throw new ServiceException("知识点内容须选择知识点讲解或知识点梳理，练习须选择练习题型", 400);
        }
        dictionary.validate("kb_difficulty", data.getDifficulty(), "难度");
        if (data.getStemHtml() == null || data.getStemHtml().isBlank())
            throw new ServiceException("题干不能为空", 400);
        validateLayout(data);
        data.setHasImage(
                java.util.stream.Stream.of(
                                data.getStemHtml(), data.getAnswerHtml(), data.getAnalysisHtml())
                        .filter(Objects::nonNull)
                        .anyMatch(
                                html ->
                                        !org.jsoup.Jsoup.parseBodyFragment(html)
                                                .select("img[src],svg")
                                                .isEmpty()));
        data.setCreationKind(
                choice(
                        data.getCreationKind(),
                        "UNKNOWN",
                        "UNKNOWN",
                        "EXTRACTED",
                        "AUTHORED",
                        "DERIVED"));
        data.setKpIds(ids(data.getKpIds()));
        data.setAssetIds(ids(data.getAssetIds()));
        for (Long id : data.getKpIds().stream().sorted().toList()) {
            KbKp point = found(points.lockById(id));
            if (data.getSubject() != null
                    && !data.getSubject().isBlank()
                    && !Objects.equals(data.getSubject(), point.getSubject()))
                throw new ServiceException("考点学科与内容学科不一致，请先完善考点学科", 400);
        }
        for (Long id : data.getAssetIds().stream().sorted().toList()) assets.requireReady(id);
        List<String> reasons = readiness(data);
        data.setStatus(
                choice(
                        data.getStatus(),
                        "DRAFT",
                        "DRAFT",
                        "READY",
                        "RETIRED"));
        if ("READY".equals(data.getStatus()) && !reasons.isEmpty())
            throw new ServiceException(String.join("；", reasons), 400);
        dictionary.validate("kb_question_status", data.getStatus(), "题目状态");
        dictionary.validate("kb_creation_kind", data.getCreationKind(), "创作类型");
        if (data.getAnswerHtml() == null) data.setAnswerHtml("");
        if (data.getAnalysisHtml() == null) data.setAnalysisHtml("");
        if (data.getSourceNote() == null) data.setSourceNote("");
    }

    private List<String> readiness(KbQuestion data) {
        List<String> reasons = new ArrayList<>();
        if (data.getSubject() == null || data.getSubject().isBlank()) reasons.add("缺少学科");
        if (data.getContentKind() == null || data.getContentKind().isBlank()) reasons.add("缺少内容类型");
        if (data.getQuestionType() == null || data.getQuestionType().isBlank()) reasons.add("缺少题型");
        if (data.getKpIds() == null || data.getKpIds().isEmpty()) reasons.add("缺少有效考点");
        if (!QuestionContentRules.hasContent(data.getStemHtml())) reasons.add("题干缺少可见文字、数学表达或图形内容");
        return reasons;
    }

    public static void normalizeLegacyContentKind(KbQuestion data) {
        if (data.getContentKind() == null || data.getContentKind().isBlank())
            data.setContentKind("EXERCISE");
        if (data.getLayoutMode() == null) data.setLayoutMode("PLAIN");
        if (data.getUnitKind() == null) data.setUnitKind("SINGLE");
        if (data.getPaginationMode() == null) data.setPaginationMode("FLOW");
        if (data.getLayoutNote() == null) data.setLayoutNote("");
        if (data.getItemCount() == null) data.setItemCount(1);
    }

    private void validateLayout(KbQuestion data) {
        data.setLayoutMode(choice(data.getLayoutMode(), "PLAIN", "PLAIN", "STRUCTURED"));
        data.setUnitKind(choice(data.getUnitKind(), "SINGLE", "SINGLE", "GROUP"));
        data.setPaginationMode(
                choice(data.getPaginationMode(), "FLOW", "FLOW", "KEEP_TOGETHER", "ALLOW_SPLIT"));
        dictionary.validate("kb_layout_mode", data.getLayoutMode(), "排版方式");
        dictionary.validate("kb_unit_kind", data.getUnitKind(), "题目单元");
        dictionary.validate("kb_pagination_mode", data.getPaginationMode(), "分页方式");
        if (data.getLayoutNote() == null) data.setLayoutNote("");
        if (data.getLayoutNote().length() > 2000) throw new ServiceException("排版说明不能超过2000字符", 400);
        KbHtmlLayout.Structure structure =
                KbHtmlLayout.validateParts(
                        data.getStemHtml(), data.getAnswerHtml(), data.getAnalysisHtml());
        if (structure.grouped() != "GROUP".equals(data.getUnitKind()))
            throw new ServiceException("成组结构与unitKind不一致；GROUP须保留唯一group容器，SINGLE不能包含group", 400);
        if (structure.options() && !"CHOICE".equals(data.getQuestionType()))
            throw new ServiceException("受控选项区域仅适用于CHOICE选择题，请明确题型", 400);
        // Caller-supplied itemCount is never authoritative.
        data.setItemCount(structure.itemCount());
    }

    private void requireCompatibleIntake(KbQuestion old, KbQuestion input) {
        if (old.getV2RecordJson() != null && !input.isIntakeV2()) {
            throw new ServiceException("此题已采用 v2 结构，请通过统一录题 v2 入口修订", 409);
        }
    }

    private void relations(KbQuestion data) {
        mapper.deleteKps(data.getId());
        for (Long id : data.getKpIds()) mapper.insertKp(data.getId(), id);
        mapper.deleteAssets(data.getId());
        for (Long id : data.getAssetIds()) mapper.insertAsset(data.getId(), id);
    }
}
