package com.ruoyi.knowledge.publication;

import com.ruoyi.knowledge.mapper.PublicationMapper;
import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import com.ruoyi.knowledge.publication.PublicationModels.Input;
import com.ruoyi.knowledge.publication.PublicationModels.ProductInput;
import com.ruoyi.knowledge.publication.PublicationModels.QuestionInput;
import com.ruoyi.knowledge.publication.PublicationModels.ReferenceInput;
import com.ruoyi.knowledge.publication.PublicationModels.ImageInput;
import com.ruoyi.knowledge.publication.PublicationModels.ShareInput;
import com.ruoyi.knowledge.publication.PublicationModels.FileInput;
import com.ruoyi.knowledge.publication.PublicationModels.ProductFact;
import com.ruoyi.knowledge.publication.PublicationModels.FrozenQuestion;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationProduct;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationQuestion;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationReferenceSource;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationImage;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationBaiduShare;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationBaiduFile;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Reads/writes only publication references. Existing product/source/question content is immutable here. */
@Component
public class PublicationGraph {
    private final PublicationMapper mapper;
    private final PublicationSupport support;
    private final IKbAssetService assets;
    public PublicationGraph(PublicationMapper mapper, PublicationSupport support, IKbAssetService assets) {
        this.mapper = mapper; this.support = support; this.assets = assets;
    }
    public Input read(Publication row) {
        Input out = support.json.convertValue(row, Input.class);
        out.topicKeywords = PublicationTopics.read(row.topicKeywordsJson, support);
        List<PublicationQuestion> questions = mapper.questions(row.id);
        out.products = new ArrayList<>();
        List<PublicationProduct> products = mapper.products(row.id);
        for (PublicationProduct p : products) {
            ProductInput value = support.json.convertValue(p, ProductInput.class);
            value.questions = questions.stream().filter(q -> q.publicationProductId.equals(p.id))
                    .map(q -> support.json.convertValue(q, QuestionInput.class)).toList();
            out.products.add(value);
        }
        out.referenceSources = mapper.sources(row.id).stream()
                .map(x -> support.json.convertValue(x, ReferenceInput.class)).toList();
        out.images = mapper.images(row.id).stream().map(x -> support.json.convertValue(x, ImageInput.class)).toList();
        List<PublicationBaiduFile> files = mapper.files(row.id);
        out.baiduShares = new ArrayList<>();
        for (PublicationBaiduShare share : mapper.shares(row.id)) {
            ShareInput item = support.json.convertValue(share, ShareInput.class);
            item.files = new ArrayList<>();
            for (PublicationBaiduFile file : files) {
                if (!file.baiduShareId.equals(share.id)) { continue; }
                FileInput f = support.json.convertValue(file, FileInput.class);
                f.productId = products.stream().filter(p -> p.id.equals(file.publicationProductId))
                        .findFirst().orElseThrow().productId;
                item.files.add(f);
            }
            out.baiduShares.add(item);
        }
        return out;
    }
    /** Validates references and returns archive byte lengths for the explicitly reviewed PDFs. */
    public Map<Long, Long> validate(Input input) {
        if (input == null || input.title == null || input.title.isBlank() || input.products == null
                || input.images == null || input.referenceSources == null || input.baiduShares == null) {
            throw fail(400, "INVALID_REQUEST", "资料名称和全部关联数组必填");
        }
        PublicationTopics.validate(input.topicKeywords);
        Set<Long> products = new HashSet<>(); Set<Integer> order = new HashSet<>();
        for (ProductInput p : input.products) {
            positive(p.productId); sequence(p.sortOrder, order);
            if (!products.add(p.productId) || p.questions == null) { invalid("成品重复或题单数组缺失"); }
            oneOf(p.questionListStatus, "UNKNOWN", "VERIFIED", "NOT_APPLICABLE");
            Set<Integer> seq = new HashSet<>();
            for (QuestionInput q : p.questions) {
                positive(q.questionId); sequence(q.seq, seq);
                if (q.observedQuestionVersion == null || q.observedQuestionVersion < 0
                        || q.observedContentHash == null || !q.observedContentHash.matches("[a-f0-9]{64}")) {
                    invalid("题目受检版本或完整摘要无效");
                }
                oneOf(q.answerAvailability, "UNKNOWN", "PROVIDED", "NOT_PROVIDED");
            }
            consecutive(seq);
            if ("VERIFIED".equals(p.questionListStatus) && (p.expectedQuestionCount == null
                    || p.expectedQuestionCount < 1 || p.expectedQuestionCount != p.questions.size()
                    || (p.evidenceAssetId == null && (p.note == null || p.note.isBlank())))) {
                invalid("核实题单需完整题数及核实依据");
            }
            if ("NOT_APPLICABLE".equals(p.questionListStatus) && (!withoutQuestions(p)
                    || (p.evidenceAssetId == null && (p.note == null || p.note.isBlank())))) {
                invalid("课件无需题单须显式填写零题数、空题单及课件核实依据");
            }
            if (p.evidenceAssetId != null && !pdfReviewDeclared(p)) { ready(p.evidenceAssetId); }
        }
        consecutive(order);
        Map<Long, Long> reviewedPdfSizes = validateProducts(products, input.products);
        Set<Integer> imageOrder = new HashSet<>(); Set<Long> imageIds = new HashSet<>();
        for (ImageInput image : input.images) {
            positive(image.assetId); sequence(image.sortOrder, imageOrder);
            if (!imageIds.add(image.assetId)) { invalid("发布图片重复"); }
            if (!ready(image.assetId).getContentType().startsWith("image/")) { invalid("发布图片资产不是图片"); }
        }
        consecutive(imageOrder);
        Set<Integer> sourceOrder = new HashSet<>(); Set<Long> sourceIds = new HashSet<>();
        for (ReferenceInput source : input.referenceSources) {
            positive(source.sourceId); sequence(source.sortOrder, sourceOrder);
            if (!sourceIds.add(source.sourceId)) { invalid("参考来源重复"); }
        }
        consecutive(sourceOrder);
        if (!sourceIds.isEmpty() && mapper.countSources(new ArrayList<>(sourceIds)) != sourceIds.size()) { invalid("参考来源不存在"); }
        Set<Integer> shareOrder = new HashSet<>(); Set<String> shareUrls = new HashSet<>();
        for (ShareInput share : input.baiduShares) {
            validateShare(share, products); sequence(share.sortOrder, shareOrder);
            if (!shareUrls.add(share.shareUrl.trim())) { invalid("网盘分享链接重复"); }
        }
        consecutive(shareOrder);
        return reviewedPdfSizes;
    }
    private Map<Long, Long> validateProducts(Set<Long> ids, List<ProductInput> input) {
        if (ids.isEmpty()) { return Map.of(); }
        var productIds = new ArrayList<>(ids);
        List<ProductFact> facts = mapper.productFacts(productIds);
        if (facts.size() != ids.size()) { invalid("引用的成品不存在"); }
        if (mapper.hasRetiredProduct(productIds)) {
            throw fail(409, "PRODUCT_RETIRED", "所选成品已从成品库移除，请重新选择");
        }
        Map<Long, Long> reviewedPdfSizes = new HashMap<>();
        List<FrozenQuestion> frozen = mapper.frozenQuestions(productIds);
        for (ProductInput p : input) {
            List<FrozenQuestion> list = frozen.stream().filter(f -> f.productId.equals(p.productId)).toList();
            ProductFact fact = facts.stream().filter(f -> f.id.equals(p.productId)).findFirst().orElseThrow();
            KbAsset asset = ready(fact.assetId);
            if ("NOT_APPLICABLE".equals(p.questionListStatus)
                    && (!"COURSEWARE".equals(fact.resourceType) || !list.isEmpty())) {
                invalid("仅已确认为课件且没有冻结题单的成品可声明无需题单");
            }
            if (!list.isEmpty() && (list.size() != p.questions.size() || list.stream().anyMatch(f ->
                    p.questions.stream().noneMatch(q -> Objects.equals(q.seq, f.seq) && Objects.equals(q.questionId, f.questionId))))) {
                invalid("发布题单与成品原始冻结题单不一致");
            }
            if (pdfReviewDeclared(p)) {
                if (!Objects.equals(p.evidenceAssetId, fact.assetId) || !"application/pdf".equals(asset.getContentType())
                        || asset.getFileSize() == null || asset.getFileSize() <= 0
                        || asset.getSha256() == null || !asset.getSha256().matches("[a-fA-F0-9]{64}")) {
                    invalid("按成品核实须以该版本已归档且可用的完整 PDF 为依据");
                }
                reviewedPdfSizes.put(p.productId, asset.getFileSize());
            }
        }
        return reviewedPdfSizes;
    }
    private void validateShare(ShareInput share, Set<Long> products) {
        if (share.shareUrl == null || share.shareUrl.isBlank()) { invalid("网盘分享地址必填"); }
        share.shareUrl = share.shareUrl.trim();
        try {
            URI uri = URI.create(share.shareUrl);
            if (!"https".equals(uri.getScheme()) || !"pan.baidu.com".equalsIgnoreCase(uri.getHost())
                    || uri.getUserInfo() != null || uri.getPort() != -1 || !uri.getPath().startsWith("/s/")) { invalid("请填写真实百度网盘HTTPS分享地址"); }
        } catch (IllegalArgumentException e) { invalid("网盘分享地址无效"); }
        if (share.files == null || share.sortOrder == null || share.sortOrder < 1) { invalid("网盘映射或顺序缺失"); }
        Set<Long> seen = new HashSet<>();
        for (FileInput file : share.files) {
            if (!products.contains(file.productId) || !seen.add(file.productId)) { invalid("网盘文件必须对应本资料的不同成品"); }
            if (file.remoteFileName == null || file.remoteFileName.isBlank() || (file.remoteFileSize != null && file.remoteFileSize < 0)) {
                invalid("网盘文件名必填，文件字节数须为非负数");
            }
            oneOf(file.mappingStatus, "PENDING", "VERIFIED");
            if ("VERIFIED".equals(file.mappingStatus) && (file.verificationNote == null || file.verificationNote.isBlank())) { invalid("网盘映射核实依据必填"); }
        }
    }
    public void replace(Long id, Input input) {
        mapper.deleteFiles(id); mapper.deleteQuestions(id); mapper.deleteProducts(id);
        mapper.deleteSources(id); mapper.deleteImages(id); mapper.deleteShares(id);
        List<PublicationProduct> products = writeProducts(id, input.products);
        for (ReferenceInput i : input.referenceSources) {
            PublicationReferenceSource r = support.stamp(support.json.convertValue(i, PublicationReferenceSource.class));
            r.publicationId = id; mapper.insertPublicationReferenceSource(r);
        }
        for (ImageInput i : input.images) {
            PublicationImage r = support.stamp(support.json.convertValue(i, PublicationImage.class));
            r.publicationId = id; mapper.insertPublicationImage(r);
        }
        for (ShareInput i : input.baiduShares) { writeShare(id, i, products); }
    }
    void freezeRosters(Long publicationId, List<ProductInput> input) {
        List<PublicationProduct> rows = mapper.products(publicationId);
        for (ProductInput source : input) {
            PublicationProduct row = rows.stream().filter(p -> p.productId.equals(source.productId)).findFirst().orElseThrow();
            row.questionListStatus = source.questionListStatus;
            row.note = source.note;
            row.verifiedBy = support.actor();
            row.verifiedAt = new java.util.Date();
            support.updated(row);
            PublicationService.changed(mapper.updatePublicationProduct(row));
            for (QuestionInput question : source.questions) {
                PublicationQuestion ref = support.stamp(support.json.convertValue(question, PublicationQuestion.class));
                ref.publicationProductId = row.id;
                PublicationService.changed(mapper.insertPublicationQuestion(ref));
            }
        }
    }
    private List<PublicationProduct> writeProducts(Long id, List<ProductInput> input) {
        List<PublicationProduct> results = new ArrayList<>();
        for (ProductInput i : input) {
            PublicationProduct row = support.stamp(support.json.convertValue(i, PublicationProduct.class));
            row.publicationId = id;
            if (List.of("VERIFIED", "NOT_APPLICABLE").contains(row.questionListStatus)) {
                row.verifiedBy = support.actor(); row.verifiedAt = new java.util.Date();
            }
            mapper.insertPublicationProduct(row); results.add(row);
            for (QuestionInput q : i.questions) {
                PublicationQuestion qr = support.stamp(support.json.convertValue(q, PublicationQuestion.class));
                qr.publicationProductId = row.id; mapper.insertPublicationQuestion(qr);
            }
        }
        return results;
    }
    private void writeShare(Long id, ShareInput input, List<PublicationProduct> products) {
        PublicationBaiduShare row = support.stamp(support.json.convertValue(input, PublicationBaiduShare.class));
        row.publicationId = id; row.shareUrlHash = PublicationSupport.digest(input.shareUrl.trim());
        mapper.insertPublicationBaiduShare(row);
        for (FileInput f : input.files) {
            PublicationBaiduFile file = support.stamp(support.json.convertValue(f, PublicationBaiduFile.class));
            file.publicationId = id; file.baiduShareId = row.id;
            file.publicationProductId = products.stream().filter(p -> p.productId.equals(f.productId)).findFirst().orElseThrow().id;
            if ("VERIFIED".equals(f.mappingStatus)) { file.verifiedBy = support.actor(); file.verifiedAt = new java.util.Date(); }
            mapper.insertPublicationBaiduFile(file);
        }
    }
    private KbAsset ready(Long assetId) {
        try { return assets.requireReady(assetId); }
        catch (com.ruoyi.common.exception.ServiceException e) { throw fail(400, "INVALID_REFERENCE", "引用文件不存在或不可用：" + assetId); }
    }
    static boolean withoutQuestions(ProductInput input) {
        return "NOT_APPLICABLE".equals(input.questionListStatus) && Integer.valueOf(0).equals(input.expectedQuestionCount)
                && input.questions != null && input.questions.isEmpty();
    }
    private static boolean pdfReviewDeclared(ProductInput input) {
        return "UNKNOWN".equals(input.questionListStatus) && input.questions.isEmpty()
                && input.expectedQuestionCount != null && input.expectedQuestionCount > 0
                && input.evidenceAssetId != null && input.note != null && !input.note.isBlank();
    }
    private static void positive(Long id) { if (id == null || id <= 0) { invalid("关联ID无效"); } }
    private static void sequence(Integer value, Set<Integer> seen) {
        if (value == null || value < 1 || !seen.add(value)) { invalid("排序必须为不重复的正整数"); }
    }
    private static void consecutive(Set<Integer> seq) {
        for (int i = 1; i <= seq.size(); i++) { if (!seq.contains(i)) { invalid("排序必须从1连续"); } }
    }
    private static void oneOf(String value, String... allowed) {
        if (value == null || !List.of(allowed).contains(value)) { invalid("枚举值无效"); }
    }
    private static void invalid(String message) { throw fail(400, "INVALID_REFERENCE", message); }
}
