package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.KbStorageProperties;
import com.ruoyi.knowledge.storage.LocalObjectStorage;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TaskCenterLocalStorageTest {
    @TempDir Path temporary;
    @Test void realBytesImmutableVersionAndConfinedPaths() throws Exception {
        var properties = new KbStorageProperties(); properties.setBucket("prd101-local");
        var store = new LocalObjectStorage(temporary.toRealPath().toString(), properties); byte[] bytes = "真实本地字节".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var put = store.put("prd101-local", "knowledge-library/e2e/local/report.json", bytes, "application/json");
        assertEquals("LOCAL_FS", store.provider()); assertEquals(TaskCenterJson.hashText("真实本地字节"), put.versionId());
        try (var input = store.open("prd101-local", "knowledge-library/e2e/local/report.json", put.versionId())) { assertArrayEquals(bytes, input.readAllBytes()); }
        assertThrows(ServiceException.class, () -> store.put("prd101-local", "knowledge-library/e2e/local/report.json", new byte[]{1}, "application/json"));
        assertThrows(ServiceException.class, () -> store.stat("other-bucket", "report.json"));
        assertThrows(ServiceException.class, () -> store.stat("prd101-local", "../../outside.json"));
        var outside = Files.createTempDirectory("p101-outside-");
        try { Files.createSymbolicLink(temporary.resolve("link"), outside); assertThrows(ServiceException.class, () -> store.put("prd101-local", "link/file", bytes, "application/json")); }
        finally { Files.deleteIfExists(temporary.resolve("link")); Files.deleteIfExists(outside); }
        assertThrows(ServiceException.class, () -> store.open("prd101-local", "knowledge-library/e2e/local/report.json", "wrong-version"));
    }
}
