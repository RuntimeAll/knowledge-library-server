package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.html.KbHtmlLayout;
import com.ruoyi.knowledge.importing.KbRecordHtmlConverter;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest;
import com.ruoyi.knowledge.mapper.KbSourceMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;

/** Manual source review, with no worker or automatic normal-use approval. */
@Service
public class KbManualGranularityReview {
    private final KbReviewLedger ledger;
    private final KbReviewGate gate;
    private final KbSourceMapper sources;
    private final IKbAssetService assets;
    private final KbRecordHtmlConverter converter;
    private final KbHtmlCodec codec;

    public KbManualGranularityReview(KbReviewLedger ledger, KbReviewGate gate, KbSourceMapper sources,
            IKbAssetService assets, KbRecordHtmlConverter converter, KbHtmlCodec codec) {
        this.ledger = ledger;
        this.gate = gate;
        this.sources = sources;
        this.assets = assets;
        this.converter = converter;
        this.codec = codec;
    }

    public ReviewModels.ManualExceptionResult review(ReviewModels.ManualExceptionRequest request) {
        validateRequest(request);
        String actor = SecurityUtils.getUsername();
        boolean grant = request.expectedCandidateHash() != null;
        String requestHash = hash(List.of("manual-granularity/v1", actor, request));
        gate.enter();
        try {
            if (grant) {
                var previous = ledger.exception(request.operationId());
                if (previous != null) {
                    if (previous.manualEvidence() == null || !requestHash.equals(previous.requestHash())) {
                        throw new ServiceException("operationId已用于其他数量例外请求", 409);
                    }
                    return result(previous.candidateHash(), previous.sourceId(), previous.sourceLocator(),
                            previous.manualEvidence(), previous);
                }
                if (ledger.prepared(request.operationId()) != null) {
                    throw new ServiceException("operationId已用于其他审核操作", 409);
                }
            }
            var article = converter.convert(new KbRecordsRequest(KbRecordsRequest.SCHEMA, "manual-granularity",
                    request.sourceId(), null, List.of(request.record()), List.of()));
            var parsed = codec.readArticle(codec.readArticles(article).get(0));
            var stem = codec.sanitize(parsed.stem());
            var answer = codec.sanitize(parsed.answer());
            var analysis = codec.sanitize(parsed.analysis());
            if (KbHtmlLayout.validateParts(stem, answer, analysis).itemCount() != 2
                    || !ReviewContentChecks.completeAnswer(stem, answer, true)) {
                throw new ServiceException("须提供两道完整计算小题及各自答案", 400);
            }
            var evidence = evidence(request.sourceId(), request.sourceAssetId(), request.sourceSha256(),
                    imageIds(stem, answer, analysis));
            String sourceId = request.sourceId().toString();
            var locator = new KbCandidateProxy.SourceLocator(request.pageNumber().toString(), null,
                    request.questionNo(), null);
            String digest = hash(List.of("manual-granularity/v1", actor, sourceId, locator,
                    parsed.candidateArticleHash(), evidence));
            ReviewModels.GranularityException proof = null;
            if (grant) {
                if (!digest.equals(request.expectedCandidateHash())) {
                    throw new ServiceException("人工候选已变化，请重新核对原件、题图及正文", 409);
                }
                if (ledger.operations().stream().anyMatch(value -> ledger.terminal(value.operationId()) == null)) {
                    throw new ServiceException("有未决审核操作，须先同键对账", 503);
                }
                proof = new ReviewModels.GranularityException(request.operationId(), request.operationId(),
                        null, null, parsed.clientKey(), digest, parsed.candidateArticleHash(), 2,
                        KbReviewService.POLICY, actor, request.reason(), sourceId, parsed.candidateArticleHash(),
                        digest, requestHash, locator, evidence);
                ledger.saveException(proof);
            }
            return result(digest, sourceId, locator, evidence, proof);
        } finally { gate.leave(); }
    }

    void validateImport(KbQuestion question, ReviewModels.GranularityException proof) {
        var expected = proof.manualEvidence();
        if (!Objects.equals(proof.actor(), question.getCreateBy()) || question.getAssetIds() == null) {
            throw new ServiceException("人工数量例外须由该证明的操作者原样导入", 409);
        }
        var actual = evidence(question.getImportSourceId(), Long.valueOf(expected.sourceAssetId()),
                expected.sourceSha256(), new TreeSet<>(question.getAssetIds()));
        if (!expected.equals(actual)) {
            throw new ServiceException("原件或题图版本已变化，请重新核对数量例外", 409);
        }
    }

    private ReviewModels.ManualEvidence evidence(Long sourceId, Long sourceAssetId, String sha, TreeSet<Long> imageIds) {
        var source = sources.selectById(sourceId);
        if (source == null || source.getRowVersion() == null) {
            throw new ServiceException("来源不存在或缺少可核对版本", 404);
        }
        if (sources.selectAttachments(sourceId).stream().noneMatch(value ->
                Objects.equals(sourceAssetId, value.getAssetId()) && "ORIGINAL".equals(value.getRole()))) {
            throw new ServiceException("原件资产不属于指定来源", 409);
        }
        var original = assets.requireOriginal(sourceAssetId);
        if (!sha.equals(original.getSha256())) {
            throw new ServiceException("原件SHA-256不一致", 409);
        }
        List<ReviewModels.ManualImage> images = imageIds.stream().map(id -> {
            var image = assets.requireReady(id);
            if (!"QUESTION_IMAGE".equals(image.getPurpose()) || image.getContentType() == null
                    || !image.getContentType().startsWith("image/") || !sha256(image.getSha256())) {
                throw new ServiceException("题图须引用有效的已入库题图资产", 409);
            }
            return new ReviewModels.ManualImage(id.toString(), image.getSha256());
        }).toList();
        return new ReviewModels.ManualEvidence(source.getRowVersion().toString(), sourceAssetId.toString(), sha, images);
    }

    private static TreeSet<Long> imageIds(String... parts) {
        var ids = new TreeSet<Long>();
        for (String part : parts) {
            if (part == null) { continue; }
            for (var image : Jsoup.parseBodyFragment(part).select("img")) {
                String id = image.attr("data-asset-id");
                if (!id.matches("[1-9][0-9]{0,18}") || !("kb-asset:" + id).equals(image.attr("src"))) {
                    throw new ServiceException("题图须使用一致的kb-asset及data-asset-id", 400);
                }
                try { ids.add(Long.valueOf(id)); }
                catch (NumberFormatException error) { throw new ServiceException("题图资产ID无效", 400); }
            }
        }
        return ids;
    }

    private static void validateRequest(ReviewModels.ManualExceptionRequest request) {
        if (request == null || blank(request.operationId(), 128) || blank(request.reason(), 2000)
                || request.sourceId() == null || request.sourceId() <= 0 || request.sourceAssetId() == null
                || request.sourceAssetId() <= 0 || !sha256(request.sourceSha256()) || request.pageNumber() == null
                || request.pageNumber() < 1 || blank(request.questionNo(), 100)
                || !request.questionNo().equals(request.questionNo().strip())
                || (request.expectedCandidateHash() != null && !sha256(request.expectedCandidateHash()))) {
            throw new ServiceException("人工数量例外须填写稳定操作身份、理由、原件哈希及原题页码和题号", 400);
        }
        var record = request.record();
        if (record == null || !"create".equals(record.intent()) || record.metadata() == null
                || !"CALCULATION".equals(record.metadata().questionType()) || !"GROUP".equals(record.metadata().unitKind())
                || record.items() == null || record.items().size() != 2 || record.granularityExceptionId() != null
                || record.parentId() != null || record.questionId() != null || record.rowVersion() != null
                || record.expectedParentRowVersion() != null || record.expectedParentStemHash() != null
                || record.expectedParentContentHash() != null) {
            throw new ServiceException("人工数量例外只接收完整的两小题新建计算组", 400);
        }
    }

    private static boolean sha256(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    private static boolean blank(String value, int max) { return value == null || value.isBlank() || value.length() > max; }
    private static String hash(Object value) { return KbReviewLedger.hash(JSON.toJSONBytes(value)); }
    private static ReviewModels.ManualExceptionResult result(String digest, String sourceId,
            KbCandidateProxy.SourceLocator locator, ReviewModels.ManualEvidence evidence,
            ReviewModels.GranularityException proof) {
        return new ReviewModels.ManualExceptionResult(digest, sourceId, locator, evidence, 2, proof);
    }
}
