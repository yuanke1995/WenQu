package com.wenqu.ai.service.knowledge;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.common.DuplicateUploadException;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.util.InMemoryMultipartFile;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识库资料的导出与导入。
 * <p>
 * <b>导出</b>：单库打包为 zip，**只出纯文件**——各文档的源文件平铺在根目录、按原文件名命名，
 * 不带清单也不带目录结构，拿去任何工具都能直接用。**只带源料不带产物**（向量/知识块/图片描述
 * 不出包）：产物可由源重算，且向量绑定目标库的向量模型，跨实例环境不同，重放旧向量只会有害。
 * 代价是不带标签/描述/网页源地址——导回问渠时这些元信息会丢。
 * <p>
 * <b>导入</b>：接受的输入不限于自家导出的包——散选文档、任意只装文档的压缩包都能进
 * （老版本导出的含 manifest 的包也仍按清单还原标签/描述/url 源）。摊平与格式准入见
 * {@link KbArchiveExpander}；本类只负责「按冲突策略逐篇递交上传管线」：
 * 解析/分块/向量化/索引全自动，向量按目标库绑定的向量模型重新嵌入。
 * 同名 upsert 语义与网页上传一致——重复导入同一批文件是安全的。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbTransferService {

    /** 统一审计事件：同一份格式串派生日志与结构化事件，不再两处抄 */
    private final AuditService audit;

    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper documentMapper;
    private final DocumentService documentService;
    private final KbArchiveExpander expander;
    private final AppProperties properties;

    /** 管理权/存在性校验后的目标库 */
    public KnowledgeBase kbOf(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null || (kb.getDeleted() != null && kb.getDeleted() == 1)) {
            throw new BizException("知识库不存在或已删除");
        }
        return kb;
    }

    // ==================== 导出 ====================

    /**
     * 导出知识库为 zip 写入输出流（生效文档，回收站外全部）。
     * <p>实现见 {@link KbExportService}：只出纯文件，不带 manifest 与目录结构。
     */
    public String exportZip(String kbId, OutputStream out) {
        return new KbExportService(kbMapper, documentMapper, audit, properties).exportZip(kbId, out);
    }

    // ==================== 导入 ====================

    /**
     * 导入并处理同名冲突：
     * <ul>
     *   <li>{@code replace}（默认）：同名覆盖并重新解析，重复导入安全；</li>
     *   <li>{@code skip}：目标库已有同名文档时跳过，不覆盖；</li>
     *   <li>{@code keepBoth}：同名文件重命名为「name (2).ext」后新增（url 文档仍按源地址 upsert）。</li>
     * </ul>
     */
    public Map<String, Object> importFiles(MultipartFile[] files, String kbId, String conflictStrategy) {
        KnowledgeBase kb = kbOf(kbId);
        String strategy = normalizeStrategy(conflictStrategy);
        List<KbArchiveExpander.Item> items = expander.expand(files, true);
        Set<String> existing = existingFileNames(kbId);
        List<Map<String, Object>> results = new ArrayList<>();
        int ok = 0;
        int failed = 0;
        int skipped = 0;
        int unsupported = 0;
        for (KbArchiveExpander.Item item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fileName", item.fileName());
            if (!item.importable()) {
                unsupported++;
                row.put("success", true);
                row.put("skipped", true);
                row.put("msg", item.skipReason());
                results.add(row);
                continue;
            }
            Outcome outcome = importOne(item, kbId, strategy, existing);
            if (outcome.state == Outcome.State.OK){ ok++; }
            else if (outcome.state == Outcome.State.FAILED){ failed++; }
            else { skipped++; }
            row.put("success", outcome.state != Outcome.State.FAILED);
            if (outcome.state == Outcome.State.SKIPPED){ row.put("skipped", true); }
            if (outcome.renamedTo != null){ row.put("renamedTo", outcome.renamedTo); }
            row.put("msg", outcome.msg);
            results.add(row);
        }
        int total = items.size();
        audit.record("[AUDIT] 知识库导入 operator={} kbId={} strategy={} ok={} skipped={} failed={} unsupported={}",
                com.wenqu.ai.util.RequestUser.uid(), kbId, strategy, ok, skipped, failed, unsupported);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("ok", ok);
        out.put("skipped", skipped);
        out.put("failed", failed);
        out.put("unsupported", unsupported);
        out.put("strategy", strategy);
        out.put("results", results);
        out.put("kbName", kb.getName());
        return out;
    }

    /** 单篇递交结果 */
    private record Outcome(State state, String msg, String renamedTo) {
        enum State { OK, SKIPPED, FAILED }
    }

    private Outcome importOne(KbArchiveExpander.Item item, String kbId, String strategy, Set<String> existing) {
        String fileName = item.fileName();
        boolean conflict = existing.contains(fileName);
        boolean urlDoc = "url".equalsIgnoreCase(item.fileType());
        try {
            if (conflict && "skip".equals(strategy)) {
                return new Outcome(Outcome.State.SKIPPED, "同名文档已存在，已跳过", null);
            }
            String renamedTo = null;
            String effectiveName = fileName;
            if (conflict && "keepBoth".equals(strategy) && !urlDoc) {
                effectiveName = uniqueName(fileName, existing);
                renamedTo = effectiveName;
            }
            if (urlDoc) {
                String url = item.sourceUrl();
                if (url == null || url.isBlank()){ throw new BizException("网页文档缺少源地址"); }
                documentService.importFromUrl(url, item.description(), kbId);
            } else {
                if (item.bytes() == null){ throw new BizException("源文件缺失（导出时未打包）"); }
                MultipartFile mf = new InMemoryMultipartFile("file", effectiveName, item.bytes());
                // replace 语义 = 同名直接覆盖并重解析；skip/keepBoth 已在上面分流，走不到 force
                AiDocument doc = documentService.upload(mf, item.description(), kbId, null,
                        "replace".equals(strategy));
                if (item.tags() != null && !item.tags().isBlank()) {
                    documentService.setTags(doc.getId(), item.tags());
                }
                existing.add(effectiveName);
            }
            return new Outcome(Outcome.State.OK, "已提交解析", renamedTo);
        } catch (DuplicateUploadException e) {
            // 内容完全相同的文件不重复入库：不是失败，是「无事可做」
            if ("exists".equals(e.conflict())) {
                return new Outcome(Outcome.State.SKIPPED, "库中已有内容相同的文档", null);
            }
            return new Outcome(Outcome.State.FAILED, e.getMessage(), null);
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("[KbImport] {} 导入失败: {}", fileName, msg);
            return new Outcome(Outcome.State.FAILED, msg, null);
        }
    }

    /**
     * 导入预览：只展开清单 + 比对目标库现有文件名，不落库、不触发解析。
     * 前端先展示清单与冲突数，用户选策略后再调导入。
     */
    public Map<String, Object> previewFiles(MultipartFile[] files, String kbId) {
        KnowledgeBase kb = kbOf(kbId);
        List<KbArchiveExpander.Item> items = expander.expand(files, false);
        Set<String> existing = existingFileNames(kbId);
        List<Map<String, Object>> rows = new ArrayList<>();
        int conflicts = 0;
        int importable = 0;
        for (KbArchiveExpander.Item item : items) {
            boolean exists = item.importable() && existing.contains(item.fileName());
            if (exists){ conflicts++; }
            if (item.importable()){ importable++; }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fileName", item.fileName());
            row.put("fileType", item.fileType());
            row.put("description", item.description());
            row.put("tags", item.tags());
            row.put("fileSize", item.size());
            row.put("exists", exists);
            row.put("missingSourceFile", item.missingSourceFile());
            row.put("skipReason", item.skipReason());
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kbId", kbId);
        out.put("kbName", kb.getName());
        out.put("total", importable);
        out.put("unsupported", rows.size() - importable);
        out.put("conflicts", conflicts);
        out.put("documents", rows);
        return out;
    }

    private Set<String> existingFileNames(String kbId) {
        Set<String> names = new HashSet<>();
        for (AiDocument d : documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, kbId)
                .eq(AiDocument::getDeleted, 0)
                .select(AiDocument::getFileName))) {
            if (d.getFileName() != null){ names.add(d.getFileName()); }
        }
        return names;
    }

    private String uniqueName(String fileName, Set<String> existing) {
        String base = fileName == null ? "document" : fileName;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (!existing.contains(candidate)){ return candidate; }
        }
        return stem + " (" + System.currentTimeMillis() + ")" + ext;
    }

    private String normalizeStrategy(String strategy) {
        if (strategy == null || strategy.isBlank()){ return "replace"; }
        String s = strategy.trim();
        if ("skip".equalsIgnoreCase(s)){ return "skip"; }
        if ("keepBoth".equalsIgnoreCase(s) || "keep_both".equalsIgnoreCase(s)){ return "keepBoth"; }
        return "replace";
    }
}
