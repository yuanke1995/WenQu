package com.wenqu.ai.parser;

import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.agents.VisionService;
import com.wenqu.ai.util.ImageCompressor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;

/**
 * Docx 图片落盘与压缩协作者：内容寻址保存原图、生成压缩识别图，并支持按 URL 回填视觉描述。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class DocxImageFiles {

    private final AppProperties properties;
    private final VisionService visionService;

    public DocxImageFiles(AppProperties properties, VisionService visionService) {
        this.properties = properties;
        this.visionService = visionService;
    }

    /** 图片处理产物：压缩图字节/扩展名与落盘后的访问 URL。 */
    record ImagePayload(byte[] bytes, String ext, String url) {}

    /** 压缩图片并落盘原图，返回识别用压缩图与访问 URL。 */
    ImagePayload prepare(byte[] data, String ext, String docId) throws IOException {
        // 双图策略：压缩图只进内存供视觉模型识别（不落盘）；原图落盘用于回答/知识库展示（保持清晰）
        ImageCompressor.CompressedImage ci = ImageCompressor.compress(data, ext,
                ConfigDefaults.IMAGES_MAX_WIDTH, ConfigDefaults.IMAGES_QUALITY);
        // 内容寻址文件名（sha256 原图字节）：同图跨重解析 URL 稳定 → 块 images 列表稳定 → 块级 diff 可复用；变更图生成新文件
        String url = persistImage(data, ext, docId, sha256Hex(data));
        return new ImagePayload(ci.bytes(), ci.ext(), url);
    }

    /**
     * 按图片 URL 补齐描述（解析后补描述回写知识块用）：
     * URL → 落盘原图 → 压缩（与解析时同规则）→ 视觉模型描述。
     * 图片缺失/压缩失败/视觉失败返回空串（调用方保留裸占位，下次再补）。
     */
    String describeImageUrl(String url) {
        if (url == null || url.isBlank()){ return ""; }
        try {
            String prefix = properties.getImages().getUrlPrefix();
            String rel = url.startsWith(prefix) ? url.substring(prefix.length()) : url;
            Path p = Paths.get(properties.getImages().getDir(), "images", rel);
            if (!Files.exists(p)) {
                log.warn("[ImageDescBackfill] 图片文件不存在，跳过: {}", p);
                return "";
            }
            byte[] bytes = Files.readAllBytes(p);
            String ext = p.getFileName().toString().contains(".")
                    ? p.getFileName().toString().substring(p.getFileName().toString()
                        .lastIndexOf('.') + 1).toLowerCase()
                    : "png";
            ImageCompressor.CompressedImage ci = ImageCompressor.compress(bytes, ext,
                    ConfigDefaults.IMAGES_MAX_WIDTH, ConfigDefaults.IMAGES_QUALITY);
            return visionService.describe(ci.bytes(), ci.ext());
        } catch (Exception e) {
            log.warn("[ImageDescBackfill] 图片描述补齐失败 url={}: {}", url, e.getMessage());
            return "";
        }
    }

    /**
     * 保存图片到 data/images/{docId}/{sha256}.{ext}（内容寻址），返回访问 URL
     * 同内容图片天然同路径：跨重解析 URL 稳定，复用块引用有效；变更图片自动落新文件
     */
    private String persistImage(byte[] bytes, String ext, String docId, String hash) throws IOException {
        Path dir = Paths.get(properties.getImages().getDir(), "images", docId);
        Files.createDirectories(dir);
        String filename = hash + "." + ext;
        Files.write(dir.resolve(filename), bytes);
        return properties.getImages().getUrlPrefix() + "/" + docId + "/" + filename;
    }

    /** 图片字节 SHA-256（hex） */
    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(bytes);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d){ sb.append(String.format("%02x", b)); }
            return sb.toString();
        } catch (Exception e) {
            // MessageDigest 正常不会失败；极端兜底保证文件名唯一
            return "img" + Long.toHexString(System.nanoTime());
        }
    }
}
