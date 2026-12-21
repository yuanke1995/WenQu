package com.wenqu.ai.service.knowledge;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.util.FileNameSanitizer;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识库导出：把生效文档的源文件平铺打包为 zip。
 * <p>从 {@link KbTransferService} 抽出，导出与导入两条链路互不牵涉。
 */
@Slf4j
public class KbExportService {

    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper documentMapper;
    private final AuditService audit;
    private final AppProperties properties;

    public KbExportService(KnowledgeBaseMapper kbMapper, AiDocumentMapper documentMapper,
                           AuditService audit, AppProperties properties) {
        this.kbMapper = kbMapper;
        this.documentMapper = documentMapper;
        this.audit = audit;
        this.properties = properties;
    }

    /**
     * 导出知识库为 zip 写入输出流（生效文档，回收站外全部）。
     * <p>
     * **只出纯文件**：包内就是各文档的源文件本身，平铺在根目录、按原文件名命名——不带 manifest、
     * 不带目录结构，拿去任何工具里都能直接用。网页导入的文档导出抓取时的 HTML 快照（补 .html 后缀）。
     * 代价是不再携带标签/描述/网页源地址，导回问渠时这些元信息会丢；要完整还原元信息请用同库备份。
     * <p>
     * 重名（同名文档/快照与文件撞名）后者加「 (2)」序号；源文件缺失的跳过并计数，不静默少几篇。
     */
    public String exportZip(String kbId, OutputStream out) {
        KnowledgeBase kb = kbOf(kbId);
        List<AiDocument> docs = documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, kbId)
                .eq(AiDocument::getDeleted, 0)
                .orderByAsc(AiDocument::getCreateTime));
        Set<String> usedNames = new HashSet<>();
        int exported = 0;
        int skippedFiles = 0;
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (AiDocument d : docs) {
                Path src = sourceFileOf(d);
                if (src == null) {
                    skippedFiles++;
                    continue;
                }
                String entry = uniqueEntryName(exportNameOf(d), usedNames);
                zip.putNextEntry(new ZipEntry(entry));
                Files.copy(src, zip);
                zip.closeEntry();
                exported++;
            }
        } catch (IOException e) {
            throw new BizException("导出打包失败：" + e.getMessage());
        }
        audit.record("[AUDIT] 知识库导出 operator={} kbId={} docs={} skippedFiles={}",
                RequestUser.uid(), kbId, exported, skippedFiles);
        return "已导出 " + exported + " 个文档" + (skippedFiles > 0 ? "（" + skippedFiles + " 个源文件缺失未打包）" : "");
    }

    private KnowledgeBase kbOf(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null || (kb.getDeleted() != null && kb.getDeleted() == 1)) {
            throw new BizException("知识库不存在或已删除");
        }
        return kb;
    }

    /** 文档源文件路径；不存在或超出单篇上限返回 null（调用方按跳过计数） */
    private Path sourceFileOf(AiDocument d) {
        String fileName = d.getFileName() == null ? "unnamed" : d.getFileName();
        Path src = Paths.get(properties.getImages().getDir(), "files", d.getId(),
                FileNameSanitizer.sanitize(fileName));
        try {
            return Files.exists(src) && Files.size(src) <= KbArchiveExpander.MAX_FILE_BYTES ? src : null;
        } catch (IOException e) {
            log.warn("[KbExport] 源文件读取失败 docId={} error={}", d.getId(), e.getMessage());
            return null;
        }
    }

    /**
     * 导出条目名 = 原文件名；网页文档的源文件是抓取时的 HTML 快照、文档名是页面标题（无扩展名），
     * 补 .html 让解压后能直接打开；已有扩展名的按原名。
     */
    private String exportNameOf(AiDocument d) {
        String name = FileNameSanitizer.sanitize(d.getFileName() == null ? "unnamed" : d.getFileName(), 180);
        if ("url".equalsIgnoreCase(d.getFileType()) && !name.contains(".")) {
            return name + ".html";
        }
        return name;
    }

    /** 包内重名去重：同名后者加「 (2)」「 (3)」…（保留扩展名） */
    private String uniqueEntryName(String name, Set<String> used) {
        if (used.add(name.toLowerCase(Locale.ROOT))){ return name; }
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (used.add(candidate.toLowerCase(Locale.ROOT))){ return candidate; }
        }
        return name;
    }
}
