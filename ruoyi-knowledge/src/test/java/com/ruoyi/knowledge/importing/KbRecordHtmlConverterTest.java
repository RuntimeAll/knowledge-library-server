package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class KbRecordHtmlConverterTest {
    final JsonMapper json = JsonMapper.builder().build();
    final KbRecordHtmlConverter converter = new KbRecordHtmlConverter();
    final KbHtmlCodec codec = new KbHtmlCodec();
    KbRecordsRequest request(String fields) {
        return json.readValue("{\"schemaVersion\":\"kb-question-records/v1\",\"idempotencyKey\":\"test\"," + fields + "}", KbRecordsRequest.class);
    }
    @Test void groupIsOneArticleAndPreservesItemKeysAndAnswers() {
        var document = request("""
            "records":[{"clientKey":"g","stem":"口算","items":[
              {"key":"1","stem":"1+2=","answer":"3"},{"key":"2","stem":"2+3=","answer":"5"}]}]
            """);
        var articles = codec.readArticles(converter.convert(document));
        assertEquals(1, articles.size());
        var parsed = codec.readArticle(articles.get(0));
        assertEquals("GROUP", parsed.metadata().unitKind());
        assertEquals("2", parsed.stem().selectFirst("[data-kb-role=group]").attr("data-columns"));
        assertEquals(List.of("1", "2"), parsed.stem().select("[data-item-key]").eachAttr("data-item-key"));
        assertEquals(List.of("1", "2"), parsed.answer().select("[data-item-key]").eachAttr("data-item-key"));
    }
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void explicitGroupColumnsSurviveJsonConversionWithStableAnswerAndAnalysisKeys(int columns) {
        var document = request("""
            "records":[{"clientKey":"decompose","stem":"在括号里填数。","columns":%d,"items":[
              {"key":"first","stem":"432＝（　）×100＋（　）×10＋（　）×1","answer":"4，3，2","analysis":"按百、十、个位分解。"},
              {"key":"second","stem":"1597＝（　）×1000＋（　）×100＋（　）×10＋（　）×1","answer":"1，5，9，7"}]}]
            """.formatted(columns));
        var articles = codec.readArticles(converter.convert(document));
        assertEquals(1, articles.size());
        var parsed = codec.readArticle(articles.get(0));
        assertEquals("GROUP", parsed.metadata().unitKind());
        for (var part : List.of(parsed.stem(), parsed.answer(), parsed.analysis())) {
            assertEquals(Integer.toString(columns), part.selectFirst("[data-kb-role=group]").attr("data-columns"));
            assertEquals(List.of("first", "second"), part.select("[data-item-key]").eachAttr("data-item-key"));
        }
        assertEquals("1，5，9，7", parsed.answer().selectFirst("[data-item-key=second]").text());
        assertTrue(parsed.analysis().selectFirst("[data-item-key=second]").text().isEmpty());
    }
    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 5})
    void groupColumnsOutsideSupportedRangeKeepFailureReceipt(int columns) {
        assertItemFailure(request("""
            "records":[{"clientKey":"invalid-columns","stem":"口算","columns":%d,
              "items":[{"key":"1","stem":"1+2="},{"key":"2","stem":"2+3="}]}]
            """.formatted(columns)));
    }
    @Test void optionImagesUseSameAssetResolverInputAndMetadataCannotBreakOut() {
        var document = request("""
            "resources":[{"key":"image.png","assetId":"12"}],
            "records":[{"clientKey":"c","metadata":{"questionType":"CHOICE","title":"</script><article>"},
              "stem":"<b>literal</b>","options":[{"key":"A","html":"<img src='image.png'>"},{"key":"B","text":"没有"}]}]
            """);
        var articles = codec.readArticles(converter.convert(document));
        assertEquals(1, articles.size());
        var parsed = codec.readArticle(articles.get(0));
        assertEquals("</script><article>", parsed.metadata().title());
        assertEquals("12", parsed.stem().selectFirst("img").attr("data-asset-id"));
        assertTrue(parsed.stem().html().contains("&lt;b&gt;literal&lt;/b&gt;"));
    }
    @Test void omittedAnswerRemainsAbsentAndExplicitEmptyAnswerCanClear() {
        var document = request("""
            "origin":"instance","records":[{"clientKey":"u","intent":"update","questionId":"1","rowVersion":"2","stem":"s"},
            {"clientKey":"v","stem":"s","answer":""}]
            """);
        var articles = codec.readArticles(converter.convert(document));
        assertNull(codec.readArticle(articles.get(0)).answer());
        assertNotNull(codec.readArticle(articles.get(1)).answer());
    }
    @Test void legacyRevisionWithIdentityKeepsOriginalIdWhileNewAndDerivedItemsRemainSeparate() {
        var articles = codec.readArticles(converter.convert(request("""
            "origin":"instance","records":[
              {"clientKey":"legacy","questionId":"41","rowVersion":"0","stem":"修订"},
              {"clientKey":"new","stem":"新题"},
              {"clientKey":"child","intent":"derive","parentId":"41","stem":"变式"}]
            """)));
        var revision = codec.readArticle(articles.get(0));
        assertEquals("update", revision.intent());
        assertEquals(41L, revision.questionId());
        assertEquals(0L, revision.rowVersion());
        assertEquals("create", codec.readArticle(articles.get(1)).intent());
        var derived = codec.readArticle(articles.get(2));
        assertEquals("derive", derived.intent());
        assertEquals(41L, derived.parentId());
        assertNull(derived.questionId());
    }
    @ParameterizedTest
    @ValueSource(strings = {
        "\"origin\":\"instance\",\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"intent\":\"create\",\"questionId\":\"1\",\"rowVersion\":\"0\"}]",
        "\"origin\":\"instance\",\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"questionId\":\"1\"}]",
        "\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"questionId\":\"1\",\"rowVersion\":\"0\"}]"
    })
    void ambiguousOrUnscopedRevisionNeverBecomesCreate(String fields) {
        assertItemFailure(request(fields));
    }
    @Test void invalidShapesAndConflictingResourceReferencesRejectEarly() {
        assertItemFailure(request("\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"stemHtml\":\"s\"}]"));
        assertItemFailure(request("\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"intent\":\"update\"}]"));
        assertItemFailure(request("""
            "resources":[{"key":"a.png","assetId":"1"}],"records":[{"clientKey":"a","stemHtml":"<img src='a.png' data-asset-id='2'>"}]
            """));
    }
    void assertItemFailure(KbRecordsRequest request) {
        var articles = codec.readArticles(converter.convert(request));
        assertEquals(1, articles.size());
        assertThrows(ServiceException.class, () -> codec.readArticle(articles.get(0)));
    }
    @Test void malformedSiblingRetainsValidRecordAndFailedItemIdentity() {
        var articles = codec.readArticles(converter.convert(request("""
            "records":[{"clientKey":"valid","stem":"可入库"},{"clientKey":"invalid","answer":"缺少题干"}]
            """)));
        assertEquals(2, articles.size());
        assertEquals("valid", codec.readArticle(articles.get(0)).clientKey());
        assertEquals("invalid", articles.get(1).attr("data-client-key"));
        assertThrows(ServiceException.class, () -> codec.readArticle(articles.get(1)));
    }
    @Test void unknownInputFieldsAreRejectedInsteadOfSilentlyLost() {
        assertThrows(RuntimeException.class, () -> request("\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"hasImage\":true}]"));
        assertThrows(RuntimeException.class, () -> request("\"records\":[{\"clientKey\":\"a\",\"stem\":\"s\",\"metadata\":{\"hasImage\":true}}]"));
    }
    @Test void plainTextLineBreaksAndEscapingSurviveConversion() {
        var document = request("\"records\":[{\"clientKey\":\"lines\",\"stem\":\"first\\nsecond\\r\\nthird <b>\\n\"}]");
        var parsed = codec.readArticle(codec.readArticles(converter.convert(document)).get(0));
        assertEquals(3, parsed.stem().select("br").size());
        assertTrue(parsed.stem().html().contains("&lt;b&gt;"));
        assertTrue(parsed.stem().select("b").isEmpty());
    }
}
