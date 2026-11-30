package com.ruoyi.knowledge.publication;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationModels.Input;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Only fields explicitly made available to recipients are included in the frozen share scope. */
public final class PublicationMaterialLinks {
    private PublicationMaterialLinks() { }

    public record Request(@NotBlank @Size(max = 128) String operationKey,
            @NotNull @PositiveOrZero @JsonFormat(shape = JsonFormat.Shape.STRING) Long expectedRowVersion,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long contentVersion,
            @NotBlank @Size(max = 1000) String reason) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknown(String name, Object ignored) { throw new IllegalArgumentException("不支持的发布命令字段"); }
    }

    public record RevokeRequest(@NotBlank @Size(max = 128) String operationKey,
            @NotNull @PositiveOrZero @JsonFormat(shape = JsonFormat.Shape.STRING) Long expectedRowVersion,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long contentVersion,
            @NotBlank @Size(max = 1000) String reason,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long operationId) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknown(String name, Object ignored) { throw new IllegalArgumentException("不支持的发布命令字段"); }
        Request command() { return new Request(operationKey, expectedRowVersion, contentVersion, reason); }
    }

    public record DeferredWork(String code, String status, String title) { }
    public record Link(String url, String contentVersion, String operationId, boolean active, String saleMode,
            String saleStatus, List<DeferredWork> deferredWork) { }

    public record ProductRef(Long productId, Integer order) { }
    public record ImageRef(Long assetId, Integer order, String caption) { }
    public record BaiduFile(Long productId, String fileId, String name, Long size, boolean verified) { }
    public record BaiduShare(String url, String code, Integer order, List<BaiduFile> files) { }

    public record Selection(String title, String postTitle, String postBody, String listingDescription,
            List<String> topicKeywords, List<ProductRef> products, List<ImageRef> images, List<BaiduShare> baidu) {
        static Selection read(Publication row, PublicationMapper mapper, PublicationSupport support) {
            var products = mapper.products(row.id);
            return new Selection(row.title, row.postTitle, row.postBody, row.listingDescription,
                    PublicationTopics.read(row.topicKeywordsJson, support),
                    products.stream().map(p -> new ProductRef(p.productId, p.sortOrder)).toList(),
                    mapper.images(row.id).stream().map(i -> new ImageRef(i.assetId, i.sortOrder, i.caption)).toList(),
                    PublicationMaterialDelivery.read(row.id, mapper, products));
        }

        static Selection from(Input input, List<String> previousTopics) {
            return new Selection(input.title, input.postTitle, input.postBody, input.listingDescription,
                    input.topicKeywords == null ? previousTopics : List.copyOf(input.topicKeywords),
                    input.products.stream().map(p -> new ProductRef(p.productId, p.sortOrder))
                            .sorted(java.util.Comparator.comparing(ProductRef::order)).toList(),
                    input.images.stream().map(i -> new ImageRef(i.assetId, i.sortOrder, i.caption))
                            .sorted(java.util.Comparator.comparing(ImageRef::order)).toList(), PublicationMaterialDelivery.from(input));
        }
    }

    public record Media(Long assetId, String originalName, String mimeType, Long fileSize, String sha256,
            String objectBinding) { }
    public record Product(Long productId, Long productVersion, String title, Media media) { }
    public record Image(String caption, Media media) { }
    public record Page(Selection selection, List<Product> products, List<Image> images) { }
    public record Published(Page material, boolean questionCatalogPending, Long contentVersion) { }
    public record Frozen(String token, String reason, Page page, List<DeferredWork> deferredWork) { }
}
