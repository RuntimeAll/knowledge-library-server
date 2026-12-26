package com.ruoyi.knowledge.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ShelfImageStoreTest {
    @Test void fixedPrefixAndProcessedImagesOnly() throws Exception {
        var config = new KbStorageProperties();
        config.setBucket("test-bucket");
        config.setEnabled(true);
        var oss = mock(ObjectStorage.class);
        when(oss.provider()).thenReturn("ALIYUN_OSS");
        var store = new ShelfImageStore(oss, config);
        String hash = "f".repeat(64);
        String key = "knowledge-library/shelf-first-page/v1/" + hash + ".png";
        assertThrows(IllegalArgumentException.class, () -> store.read("../original", false));
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(640, 720, BufferedImage.TYPE_INT_RGB), "png", out);
        byte[] page = out.toByteArray();
        store.save(hash, page);
        verify(oss).put("test-bucket", key, page, "image/png");
        when(oss.shelfImage("test-bucket", key, true)).thenReturn(new ByteArrayInputStream(page));
        assertThrows(IOException.class, () -> store.read(hash, true));
        when(oss.shelfImage("test-bucket", key, false)).thenReturn(new ByteArrayInputStream(page));
        assertArrayEquals(page, store.read(hash, false));
        config.setTestMode(true);
        assertFalse(store.enabled());
    }
}
