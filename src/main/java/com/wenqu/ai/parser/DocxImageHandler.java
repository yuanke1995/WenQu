package com.wenqu.ai.parser;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.service.config.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xwpf.usermodel.XWPFPictureData;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Docx 图片解析协作者：类型过滤 → 数量上限 → 去重 → 压缩落盘 → 异步并发视觉描述，
 * 以及解析统计与占位符回填入口。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class DocxImageHandler {

    /** 允许提取的图片类型（浏览器与视觉模型可识别），EMF/WMF/PICT 等矢量图跳过 */
    private static final Set<String> ALLOWED_EXTS = Set.of("png", "jpg", "jpeg", "gif", "bmp", "webp");

    private final ConfigService configService;
    private final DocxImageFiles imageFiles;
    private final DocxImageVision vision;
    private final DocxParseStats parseStats = new DocxParseStats();

    public DocxImageHandler(ConfigService configService, DocxImageFiles imageFiles, DocxImageVision vision) {
        this.configService = configService;
        this.imageFiles = imageFiles;
        this.vision = vision;
    }

    /** 允许的图片扩展名判定（预扫描与处理共用同一口径）。 */
    boolean isAllowedExt(String ext) {
        return ALLOWED_EXTS.contains(ext);
    }

    /** 单次解析图片数量上限（<=0 不限制，配置保存即生效）。 */
    int maxImages() {
        return configService.getInt(ConfigKeys.CHUNK_MAX_IMAGES, ConfigDefaults.CHUNK_MAX_IMAGES);
    }

    /** 解析结束后取统计（无则返回空统计），调用方展示完应 clearStats */
    Map<String, Integer> statsOf(String docId) {
        return parseStats.statsOf(docId);
    }

    /** 清理解析统计（解析结束后调用，防 docId 泄漏） */
    void clearStats(String docId) {
        parseStats.clear(docId);
    }

    /** 停止图片描述线程池。 */
    void shutdown() {
        vision.shutdown();
    }

    /**
     * 按图片 URL 补齐描述（解析后补描述回写知识块用）：委托图片文件协作者完成。
     */
    String describeImageUrl(String url) {
        return imageFiles.describeImageUrl(url);
    }

    /** 单张图片处理所需的文档级上下文（去重缓存、计数与进度上报共用）。 */
    record PictureContext(String docId, List<DocxSavedImage> currentImages,
                          Map<Long, DocxSavedImage> imageCache, int[] imageCount,
                          DocxImageProgress imageProgress) {
    }

    /**
     * 处理单张图片：类型过滤 → 数量上限 → 去重 → 压缩保存 → 异步并发生成描述
     */
    void handlePicture(XWPFPictureData data, PictureContext ctx) {
        String docId = ctx.docId();
        String ext = data.suggestFileExtension().toLowerCase();
        if (!isAllowedExt(ext)) {
            // fail-loud：跳过的图不静默（计数入终态 desc；EMF/WMF/PICT 矢量图不支持，属设计内但需可见）
            parseStats.statsFor(docId)[1]++;
            log.debug("跳过不支持的图片类型: {}", ext);
            return;
        }
        if (exceedsMaxImages(docId, ctx.imageCount())){ return; }

        long checksum = data.getChecksum();
        DocxSavedImage saved = ctx.imageCache().get(checksum);
        if (saved == null) {
            saved = createSavedImage(data, ext, checksum, ctx);
            if (saved == null){ return; }
        }
        ctx.currentImages().add(saved);
    }

    /** 数量上限截断判定：达到上限只 warn 一次并记截断计数。 */
    private boolean exceedsMaxImages(String docId, int[] imageCount) {
        // 数量上限截断（防图片爆炸导致视觉描述数小时；配置保存即生效）
        int maxImages = maxImages();
        if (maxImages > 0 && imageCount[0] >= maxImages) {
            if (imageCount[0] == maxImages) {
                log.warn("[{}] 图片数量达到上限 {}，后续图片不再提取描述", docId, maxImages);
                imageCount[0]++;  // 只记一次 warn
            }
            parseStats.statsFor(docId)[0]++;  // 截断计数（终态 desc 展示"图片截断N张"）
            return true;
        }
        return false;
    }

    /** 新图片：压缩落盘、提交异步描述并写入缓存；中断/落盘失败返回 null。 */
    private DocxSavedImage createSavedImage(XWPFPictureData data, String ext, long checksum,
                                            PictureContext ctx) {
        String docId = ctx.docId();
        try {
            var payload = imageFiles.prepare(data.getData(), ext, docId);
            var descFuture = vision.describe(payload.bytes(), payload.ext(), docId, ctx.imageProgress());
            DocxSavedImage saved = new DocxSavedImage(payload.url(), descFuture);
            ctx.imageCache().put(checksum, saved);
            ctx.imageCount()[0]++;
            return saved;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("图片描述并发等待被中断: {}", e.getMessage());
            return null;
        } catch (IOException e) {
            // fail-loud：图片落盘失败 = 该图连展示都没有（比无描述更严重），计数入终态 desc
            parseStats.statsFor(docId)[2]++;
            log.warn("[{}] 图片保存失败: {}", docId, e.getMessage());
            return null;
        }
    }

    /** [图片] 占位按序替换为 [图片：描述]（委托占位符回填协作者）。 */
    String resolveImagePlaceholders(String rawContent, List<DocxSavedImage> currentImages) {
        return DocxPlaceholderResolver.resolve(rawContent, currentImages);
    }

    /**
     * 描述文本写入 [图片：…] 标记前的方括号清理（委托占位符回填协作者）。
     */
    static String sanitizeDesc(String desc) {
        return DocxPlaceholderResolver.sanitizeDesc(desc);
    }
}
