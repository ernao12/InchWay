package com.inchway.server.media;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.stereotype.Service;

/**
 * 上报照片的存储：按文件内容校验图片格式（只收 JPEG、PNG）、读出尺寸，存进私有桶。
 * 打码图和 pHash 由 AI 服务生成（规划 §4.9），存进公开桶。
 */
@Service
public class MediaService {

    /** 单张照片上限。小程序上传前会压缩，正常远小于这个值。 */
    public static final long MAX_PHOTO_BYTES = 10L * 1024 * 1024;

    private final ObjectStorage storage;
    private final StorageProperties properties;
    private final Clock clock;

    public MediaService(ObjectStorage storage, StorageProperties properties, Clock clock) {
        this.storage = storage;
        this.properties = properties;
        this.clock = clock;
    }

    /** 存一张上报原图，键为 reports/年/月/日/随机ID.扩展名（日期按 UTC）。 */
    public StoredMedia storeReportPhoto(byte[] content) {
        return store("reports", content);
    }

    /** 存一张工单整改照片，键为 orders/年/月/日/随机ID.扩展名（私有桶，和上报原图同样校验）。 */
    public StoredMedia storeOrderPhoto(byte[] content) {
        return store("orders", content);
    }

    private StoredMedia store(String prefix, byte[] content) {
        if (content == null || content.length == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "照片不能为空");
        }
        if (content.length > MAX_PHOTO_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID, "照片不能超过 10 MB");
        }
        ImageInfo info = inspect(content);
        LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        String key = String.format("%s/%04d/%02d/%02d/%s.%s", prefix,
                day.getYear(), day.getMonthValue(), day.getDayOfMonth(), UUID.randomUUID(), info.extension());
        storage.put(properties.rawBucket(), key, content, info.contentType());
        return new StoredMedia(properties.rawBucket(), key, info.contentType(), content.length, info.width(), info.height());
    }

    private static ImageInfo inspect(byte[] content) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "不是可识别的图片（只支持 JPEG、PNG）");
            }
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                String[] typeAndExt = switch (format) {
                    case "jpeg", "jpg" -> new String[] {"image/jpeg", "jpg"};
                    case "png" -> new String[] {"image/png", "png"};
                    default -> throw new BizException(ErrorCode.PARAM_INVALID, "不支持的图片格式：" + format + "（只支持 JPEG、PNG）");
                };
                reader.setInput(in);
                return new ImageInfo(typeAndExt[0], typeAndExt[1], reader.getWidth(0), reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图片已损坏，无法读取", e);
        }
    }

    private record ImageInfo(String contentType, String extension, int width, int height) {
    }
}
