package com.ruoyi.knowledge.personallibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Folder;
import com.ruoyi.knowledge.personallibrary.LibraryModels.FromProduct;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfNode;
import com.ruoyi.knowledge.personallibrary.PersonalShelf.Member;
import com.ruoyi.knowledge.personallibrary.ShelfPaths.Chapter;
import com.ruoyi.knowledge.personallibrary.ShelfPaths.Scope;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.ContentFile;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.WorkSummary;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PersonalShelfTest {
    private final Map<Long, Chapter> tree = Map.of(
            1L, new Chapter(34, 1, null, "有理数"),
            2L, new Chapter(34, 2, 1L, "数轴"),
            3L, new Chapter(34, 3, 1L, "绝对值"),
            4L, new Chapter(34, 4, 0L, "整式"),
            5L, new Chapter(34, 5, 5L, "循环"));
    private final WorkSummary work = new WorkSummary("book", "四上练习", "MATH", "SPECIAL_PRACTICE",
            "new", 2, "201", List.of(), 1, 0, 0);

    private Scope scope(long node) {
        return new Scope(201, 34, "MATH", "G7", "FIRST", "数学", true, "CHAPTERS", node);
    }
    private List<ShelfNode> path(Scope... scopes) { return ShelfPaths.resolve("MATH", List.of(scopes), tree); }
    private List<String> names(Scope... scopes) { return path(scopes).stream().map(ShelfNode::name).toList(); }

    @Test
    void declaredPathHasStableKeysAndUsesOnlySharedAncestors() {
        assertEquals(List.of("数学", "七上", "有理数", "数轴"), names(scope(2)));
        assertEquals("outline:34:2", path(scope(2)).get(3).id());
        assertEquals(List.of("数学", "七上", "有理数"), names(scope(2), scope(3)));
        assertEquals(List.of("数学", "七上"), names(scope(2), scope(4)));
        assertEquals(List.of("数学", "七上"), names(scope(5)));
        assertEquals(List.of("数学", "七上"), names(scope(123)));
        assertEquals(List.of("数学", "七上"), names(
                new Scope(201, 34, "MATH", "G7", "FIRST", "数学", true, "WHOLE_BOOK", null)));
        assertEquals(List.of("数学"), names(scope(2),
                new Scope(201, 35, "MATH", "G8", "FIRST", "数学", true, "WHOLE_BOOK", null)));
        assertEquals(List.of("数学"), names());
        assertTrue(ShelfPaths.resolve(null, List.of(), tree).isEmpty());
        assertEquals(path(scope(2)), ShelfPaths.resolve(null, List.of(scope(2)), tree));
    }

    private Member member(String version, int asset, String role, String answerFor) {
        var file = new ContentFile("f" + asset, "" + asset, role, answerFor, "" + asset, null,
                "application/pdf", 1024, "sha" + asset, 2, true);
        return new Member("book", version, "new".equals(version) ? 2 : 1, "SPECIAL_PRACTICE", file);
    }

    @Test
    void onlyCurrentAnswersForThisMainAreAdvertisedAndOnlyReadableVersionsReturned() {
        var group = PersonalShelf.project(work, List.of(scope(2)), tree, List.of(
                member("new", 201, "MAIN", null), member("new", 202, "ANSWER_ONLY", "f201"),
                member("new", 203, "ANSWER_INLINE", "f101"),
                new Member("book", "new", 2, "OTHER", new ContentFile("img", "204", "ANSWER_INLINE",
                        "f201", "204", null, "image/png", 100, "sha204", null, true)),
                member("old", 101, "MAIN", null),
                member("old", 102, "ANSWER_INLINE", "f101"), member("hidden", 301, "ANSWER_ONLY", "f300")));
        assertEquals(List.of("new", "old"), group.row().versionIds());
        assertTrue(group.row().available());
        assertTrue(group.row().pure());
        assertFalse(group.row().full());
        assertEquals(2, group.versions().get(0).answers().size());
        assertEquals("f102", group.versions().get(1).answers().get(0).id());
        assertFalse(PersonalShelf.project(work, List.of(), tree, List.of(member("old", 101, "MAIN", null)))
                .row().available());
    }

    @Test
    void unclassifiedSourceHasAStableFolderAndNeverGuessesFromTheTitle() {
        var source = new WorkSummary("book", "数学四上", null, "OTHER", "new", 2,
                "201", List.of(), 1, 0, 0);
        var projection = PersonalShelf.project(source, List.of(), tree, List.of(member("new", 201, "MAIN", null)));
        assertTrue(projection.row().available());
        assertEquals(List.of(new ShelfNode("shelf:unclassified", "未分类")), projection.row().path());
        installStorage();
        var manual = tx.createFolder("manual", null, "未分类", null);
        assertEquals(manual.folderId, ShelfPaths.folder(tx, projection.row().path()));
        assertEquals(manual.folderId, ShelfPaths.folder(tx, projection.row().path()));
        assertEquals(1, folders.size());
    }

    @Test
    void v71ReplayFingerprintDoesNotGainANullField() {
        var request = new FromProduct();
        request.mainMemberId = "file";
        assertFalse(LibraryData.JSON.writeValueAsString(request).contains("followShelf"));
        assertFalse(LibraryData.payload(new Item()).contains("resourceType"));
        request.followShelf = true;
        assertTrue(LibraryData.JSON.writeValueAsString(request).contains("followShelf"));
    }

    private final List<Item> items = new ArrayList<>();
    private final List<Folder> folders = new ArrayList<>();
    private final List<Edition> editions = new ArrayList<>();
    private final PersonalLibraryRepository repo = mock(PersonalLibraryRepository.class);
    private final LibraryTransaction tx = new LibraryTransaction(repo, "mine", 0, null);
    private final ProductLibraryQueryService products = mock(ProductLibraryQueryService.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final IKbRenderService renders = mock(IKbRenderService.class);
    private final PersonalSources sources = new PersonalSources(null, products, renders, assets, null);

    private void installStorage() {
        when(repo.rows("mine", "folder", Folder.class)).thenReturn(folders);
        when(repo.rows("mine", "item", Item.class)).thenReturn(items);
        when(repo.rows("mine", "edition", Edition.class)).thenReturn(editions);
        doAnswer(call -> {
            Row row = call.getArgument(1);
            if (row instanceof Folder f && !folders.contains(f)) folders.add(f);
            if (row instanceof Edition e && !editions.contains(e)) editions.add(e);
            if (row instanceof Item i && !items.contains(i)) items.add(i);
            return null;
        }).when(repo).save(eq("mine"), any(Row.class), anyLong(), anyLong());
    }

    @Test
    void movedDirectoriesAndManualFoldersAreReusedWithoutRestoringTrash() {
        installStorage();
        var subject = tx.createFolder("custom", null, "数学", null);
        var chapter = ShelfPaths.folder(tx, path(scope(1)));
        assertEquals(3, folders.size());
        assertEquals(subject.folderId, folders.get(1).parentId);
        assertEquals("subject:MATH", subject.outlineSourceKey);
        folders.get(2).name = "自定义";
        folders.get(2).parentId = null;
        assertEquals(chapter, ShelfPaths.folder(tx, path(scope(2))));
        assertEquals(3, folders.size());
        // Existing subfolders and their contents survive the new filing policy.
        var legacy=tx.createFolder("section",chapter,"数轴","outline:34:2");
        assertEquals(chapter, ShelfPaths.folder(tx, path(scope(2))));
        assertEquals(chapter, legacy.parentId);
        folders.get(2).trashedAt = "now";
        assertThrows(ServiceException.class, () -> ShelfPaths.folder(tx, path(scope(2))));
        assertEquals(4, folders.size());
    }

    @Test
    void firstJoinAndRejoinPreserveThePersonalCopyAndInk() {
        installStorage();
        var all = List.of(member("new", 201, "MAIN", null), member("new", 202, "ANSWER_ONLY", "f201"),
                member("old", 101, "MAIN", null));
        for (var m : all) {
            var file = m.file();
            when(products.file("book", file.id())).thenReturn(file);
            var asset = new KbAsset();
            asset.setFileSize(file.size());
            asset.setSha256(file.sha256());
            when(assets.requireReady(Long.valueOf(file.assetId()))).thenReturn(asset);
        }
        var selection = PersonalShelf.project(work, List.of(scope(2)), tree, all);
        var receipt = sources.follow(tx, selection);
        assertEquals(3, folders.size());
        assertEquals(folders.get(2).folderId, receipt.folderId);
        assertEquals("练习", receipt.typeCode);
        assertEquals(1, items.size());
        assertEquals(2, editions.size());
        assertEquals(2, editions.get(0).files.size());
        assertNotNull(editions.get(0).answerSetId);
        assertEquals(1, editions.get(1).files.size());
        verify(renders).assertAssetDownload(202L);
        var item = items.get(0);
        assertEquals("SPECIAL_PRACTICE", LibraryData.read(LibraryData.payload(item), Item.class).resourceType);
        item.lastDraftId = "ink";
        item.folderId = null;
        item.title = "改过的名称";
        item.typeCode = "试卷";
        var current = editions.get(0);
        current.answerSetId = "teacher-cleared";
        current.files = List.of(current.files.get(0));
        long before = tx.seq;
        assertEquals(receipt.editionId, sources.follow(tx, selection).editionId);
        assertEquals(before, tx.seq);
        assertEquals(1, current.files.size());
        assertEquals("teacher-cleared", current.answerSetId);
        assertEquals("ink", item.lastDraftId);
        assertEquals("改过的名称", item.title);
        assertEquals("试卷", item.typeCode);
        assertEquals("SPECIAL_PRACTICE", item.resourceType);
        assertNull(item.folderId);
        item.trashedAt = "now";
        assertThrows(ServiceException.class, () -> sources.follow(tx, selection));
    }
}
