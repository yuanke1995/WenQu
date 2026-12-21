package com.wenqu.ai.service.document;

import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.service.model.ModelRegistryService;
import lombok.RequiredArgsConstructor;

/**
 * 文档上传的前置校验：视觉模型引用、解析器选择、文件非空与魔数、内容指纹。
 */
@Component
@RequiredArgsConstructor
public class DocumentUploadValidator {

    private final ModelRegistryService modelRegistryService;
    private final List<DocumentParser> parsers;

    /** 校验并归一文档级视觉模型引用；空串跟随知识库。 */
    String normalizeVisionRef(String visionRef) {
        String docVisionRef = visionRef == null ? "" : visionRef.trim();
        if (docVisionRef.length() > 255) {
            throw new BizException("视觉模型引用过长（最多 255 字）");
        }
        if (!docVisionRef.isBlank() && modelRegistryService.resolveReference(docVisionRef) == null) {
            throw new BizException("视觉模型引用无效或已被删除，请重新选择");
        }
        return docVisionRef;
    }

    /** 按扩展名选解析器；不支持时抛出带支持清单的错误。 */
    DocumentParser resolveParser(String ext) {
        return parsers.stream()
                .filter(p -> p.supports(ext))
                .findFirst()
                .orElseThrow(() -> new BizException("不支持的文件格式: ." + ext + "（支持 " + supportedExtsCsv() + "）"));
    }

    private String supportedExtsCsv() {
        return parsers.stream()
                .flatMap(p -> p.supportedExts().stream())
                .distinct()
                .sorted()
                .collect(java.util.stream.Collectors.joining("/"));
    }

    static String extOf(String fileName) {
        int idx = fileName.lastIndexOf('.');
        return idx < 0 ? "" : fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    /** 文件内容不能为空。 */
    static void requireFile(MultipartFile file) {
        if (file.isEmpty()) {
            throw new BizException("请选择文件");
        }
    }

    /**
     * 魔数校验：文件头字节必须与扩展名对应的真实格式一致（防伪造扩展名绕过类型限制）。
     * docx/xlsx 为 OODF zip 容器（PK\x03\x04），pdf 为 %PDF-。
     * 仅读文件头部 8 字节，不整体加载。
     */
    void validateMagicBytes(MultipartFile file, String ext) {
        byte[] expected = switch (ext) {
            case "docx", "xlsx", "doc", "xls", "pptx" -> new byte[]{0x50, 0x4B, 0x03, 0x04}; // PK.. (zip 容器)
            // OLE2 头：D0 CF 11 E0 A1 B1 1A E1
            case "ppt" -> new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
                    (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};
            case "pdf" -> new byte[]{0x25, 0x50, 0x44, 0x46};                        // %PDF
            default -> null; // 其余格式无魔数约定，跳过
        };
        if (expected == null){ return; }
        byte[] head = new byte[expected.length];
        try (java.io.InputStream in = file.getInputStream()) {
            int read = in.readNBytes(head, 0, head.length);
            if (read < head.length || !java.util.Arrays.equals(head, expected)) {
                throw new BizException("文件内容与扩展名 ." + ext + " 不符，已拒绝上传");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // 读不出文件头（异常 IO）：宁可拒绝也不放行伪造文件
            throw new BizException("无法读取文件内容，已拒绝上传");
        }
    }

    /** 文件字节 SHA-256（流式读，不把整个文件读进内存） */
    static String sha256(MultipartFile file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (DigestInputStream in = new DigestInputStream(file.getInputStream(), digest)) {
            byte[] buf = new byte[8192];
            while (in.read(buf) != -1) {
                // 只读以喂给摘要
            }
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest.digest()){ sb.append(String.format("%02x", b & 0xff)); }
        return sb.toString();
    }
}
