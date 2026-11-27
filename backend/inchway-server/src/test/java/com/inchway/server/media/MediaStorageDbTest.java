package com.inchway.server.media;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.support.RequiresObjectStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 对象存储端到端：连本地 RustFS，走 S3 协议存取照片、生成预签名链接。 */
@RequiresDatabase
@RequiresObjectStorage
class MediaStorageDbTest extends AbstractDbTest {

    @Autowired
    private MediaService media;

    @Autowired
    private ObjectStorage storage;

    @Autowired
    private StorageProperties properties;

    @Test
    @DisplayName("存一张 PNG：按内容识别类型和尺寸，键按日期分目录，能取回、能通过预签名链接下载、能删除")
    void storesPhotoRoundTrip() throws IOException {
        byte[] png = image("png", 40, 30);

        StoredMedia m = media.storeReportPhoto(png);
        assertEquals(properties.rawBucket(), m.bucket());
        assertEquals("image/png", m.contentType());
        assertEquals(40, m.width());
        assertEquals(30, m.height());
        assertTrue(m.key().matches("reports/\\d{4}/\\d{2}/\\d{2}/[0-9a-f-]{36}\\.png"), m.key());

        assertTrue(storage.exists(m.bucket(), m.key()));
        assertArrayEquals(png, storage.get(m.bucket(), m.key()));
        URL url = storage.presignGet(m.bucket(), m.key(), Duration.ofMinutes(5));
        try (InputStream in = url.openStream()) {
            assertArrayEquals(png, in.readAllBytes(), "预签名链接下载到的内容应与原图一致");
        }

        storage.delete(m.bucket(), m.key());
        assertFalse(storage.exists(m.bucket(), m.key()));
    }

    @Test
    @DisplayName("JPEG 也能识别，扩展名统一为 jpg")
    void recognisesJpeg() throws IOException {
        StoredMedia m = media.storeReportPhoto(image("jpg", 64, 48));
        assertEquals("image/jpeg", m.contentType());
        assertTrue(m.key().endsWith(".jpg"));
        storage.delete(m.bucket(), m.key());
    }

    @Test
    @DisplayName("不是图片、空文件都拒收（A0400），不信客户端声明的类型")
    void rejectsNonImages() {
        BizException notImage = assertThrows(BizException.class,
                () -> media.storeReportPhoto("这不是图片".getBytes(StandardCharsets.UTF_8)));
        assertEquals(ErrorCode.PARAM_INVALID, notImage.errorCode());
        assertThrows(BizException.class, () -> media.storeReportPhoto(new byte[0]));
    }

    @Test
    @DisplayName("超过 10 MB 拒收")
    void rejectsOversizedPhoto() {
        BizException e = assertThrows(BizException.class,
                () -> media.storeReportPhoto(new byte[(int) MediaService.MAX_PHOTO_BYTES + 1]));
        assertEquals("照片不能超过 10 MB", e.getMessage());
    }

    private static byte[] image(String format, int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(w / 2, h / 2, 0xFFCC00);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }
}
