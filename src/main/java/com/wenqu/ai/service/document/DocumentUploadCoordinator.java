package com.wenqu.ai.service.document;

import java.net.URI;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.common.DuplicateUploadException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.retrieval.WebPageFetcher;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 文档入库入口编排：上传、网页导入、文本写入（校验 → 同名/重复判定 → 加锁 → 交给落地层）。
 */
@Service
@RequiredArgsConstructor
public class DocumentUploadCoordinator {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final KnowledgeBaseService kbService;
    private final WebPageFetcher webPageFetcher;
    private final DocumentUploadValidator validator;
    private final DocumentUploadWriter writer;

    /** force=true 仅用于同名新版本的确认覆盖；内容完全相同仍一律拦下。 */
    public AiDocument upload(MultipartFile file, String description, String kbId, String visionRef,
                             boolean force) throws Exception {
        String fileName = file.getOriginalFilename();
        if (fileName == null || fileName.isBlank()) {
            throw new BizException("文件名为空");
        }
        String docVisionRef = validator.normalizeVisionRef(visionRef);
        String ext = DocumentUploadValidator.extOf(fileName);
        DocumentParser parser = validator.resolveParser(ext);
        DocumentUploadValidator.requireFile(file);
        validator.validateMagicBytes(file, ext);

        // 同名串行：并发上传同一文件名时，避免双方都判定"无可复用"而各建一条文档（本实例内互斥；
        // 跨实例仍靠 tryLockParsing 的 CAS 兜底，最坏情况产生一条重复记录，可手动删除）
        // 目标知识库校验（kb_id 必填：未指定归入默认库）：不存在/已删除拒绝，避免上传进黑洞
        String targetKbId = computeTargetKbId(kbId);
        requireKb(targetKbId);
        String contentSha = DocumentUploadValidator.sha256(file);
        ensureNotDuplicate(fileName, targetKbId, contentSha, force);
        Object lock = writer.lockFor(fileName);
        try {
            synchronized (lock) {
                return writer.doUpload(new DocumentUploadReq(file, fileName, ext, description, parser, targetKbId,
                        docVisionRef.isBlank() ? null : docVisionRef, contentSha));
            }
        } finally {
            writer.unlock(fileName, lock);
        }
    }

    /**
     * 网页 URL 导入：抓取 HTML 快照 → 以 file_type=url 走与上传完全相同的入库链路
     * （同名替换 → 源文件落盘 → 异步 WebParser 解析 → 分块/向量化/关键词索引）。
     * 源文件即 HTML 快照：重解析读快照离线提取，不重新抓网；源 URL 记录在 source_url 列。
     * 安全：仅 http/https；手动逐跳跟进重定向，每一跳都做内网地址校验（SSRF 防护）。
     */
    public AiDocument importFromUrl(String url, String description, String kbId) throws Exception {
        String trimmed = url == null ? "" : url.trim();
        if (trimmed.isEmpty()){ throw new BizException("URL 不能为空"); }
        URI uri = parseUrl(trimmed);
        WebPageFetcher.FetchResult page = webPageFetcher.fetchPage(uri);
        String fileName = pageFileName(page);
        DocumentParser parser = validator.resolveParser("url");
        // 目标库校验与 upload() 同口径（doUpload 内不再校验）
        String targetKbId = computeTargetKbId(kbId);
        requireKb(targetKbId);
        Object lock = writer.lockFor(fileName);
        try {
            synchronized (lock) {
                AiDocument doc = writer.doUpload(new DocumentUploadReq(
                        new WebPageFetcher.InMemoryPage(page.bytes(), fileName), fileName, "url",
                        description, parser, targetKbId, null, null));
                // 源 URL 回写（doUpload 不管这个字段；新导入与同名替换两条路都要落）
                String finalUrl = page.uri().toString();
                documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                        .eq(AiDocument::getId, doc.getId())
                        .set(AiDocument::getSourceUrl, finalUrl));
                doc.setSourceUrl(finalUrl);
                return doc;
            }
        } finally {
            writer.unlock(fileName, lock);
        }
    }

    /**
     * 文本直接入库（工作流 kb_write 节点专用入口）：内容以 UTF-8 构造 .md 内存文件，
     * 走与上传完全相同的入库链路（同名 upsert / 同 docId 替换 → 源文件落盘 → 异步解析/分块/向量化/关键词索引）。
     * 解析异步进行：返回时文档处于「解析中」，docId 已可被下游节点引用（trace 注明该语义）。
     * <p>
     * 权限：只有知识库创建者可写（比手动上传更严——自动化入口无人盯着，归属校验 fail-loud）。
     * 身份取 {@code RequestUser}：工作流节点线程经 {@code withReplay} 已重放为运行发起人。
     *
     * @param mode create=新建（同名 upsert）；update=按 docId 覆盖内容重解析（文档身份/归属不变，标题不参与）
     */
    public AiDocument ingestText(String title, String content, String kbId, String mode,
        String docId) throws Exception {
        boolean update = "update".equalsIgnoreCase(mode == null ? "" : mode.trim());
        if (content == null || content.isBlank()) {
            throw new BizException("文档内容为空：kb_write 节点需要非空正文");
        }
        String targetKbId = computeTargetKbId(kbId);
        KnowledgeBase kb = requireKb(targetKbId);
        if (kb.getCreatedBy() != null && !kb.getCreatedBy().equals(RequestUser.uid())) {
            throw new BizException("只有知识库创建者可以写入：「" + kb.getName() + "」");
        }
        // update 模式：按 docId 定位既有文档，覆盖内容重解析（replaceExisting 的 CAS/快照/重嵌全套语义）
        if (update) {
            return ingestUpdate(content, targetKbId, docId);
        }
        return ingestCreate(title, content, targetKbId);
    }

    private String computeTargetKbId(String kbId) {
        return kbId == null || kbId.isBlank() ? kbService.defaultId(RequestUser.uid()) : kbId.trim();
    }

    /** 目标知识库校验（kb_id 必填：未指定归入默认库）：不存在/已删除拒绝，避免上传进黑洞。 */
    private KnowledgeBase requireKb(String targetKbId) {
        KnowledgeBase kb = kbMapper.selectById(targetKbId);
        if (kb == null || (kb.getDeleted() != null && kb.getDeleted() == 1)) {
            throw new BizException("目标知识库不存在或已删除");
        }
        return kb;
    }

    /** 同内容/同名重复判定（同内容一律拦下；同名仅在未强制覆盖时检查）。 */
    private void ensureNotDuplicate(String fileName, String targetKbId, String contentSha, boolean force) {
        List<AiDocument> sameContent = documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, targetKbId)
                .eq(AiDocument::getContentSha256, contentSha)
                .in(AiDocument::getStatus, 0, 2, 3)
                .last("limit 1"));
        if (!sameContent.isEmpty()) {
            throw new DuplicateUploadException("exists", "已存在内容完全相同的文档，无需重复上传");
        }
        if (!force) {
            ensureNoSameNameDifferentContent(fileName, targetKbId, contentSha);
        }
    }

    private void ensureNoSameNameDifferentContent(String fileName, String targetKbId, String contentSha) {
        List<AiDocument> sameName = documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, targetKbId)
                .eq(AiDocument::getFileName, fileName)
                .in(AiDocument::getStatus, 0, 2, 3)
                .last("limit 1"));
        if (!sameName.isEmpty() && !contentSha.equals(sameName.get(0).getContentSha256())) {
            throw new DuplicateUploadException("newVersion", "同名文档内容已变更，确认后覆盖旧版本");
        }
    }

    private static URI parseUrl(String trimmed) {
        try {
            return URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new BizException("URL 格式不合法");
        }
    }

    /** 文档名 = 页面 title（空则取 host+path）；同名导入走 doUpload 的 upsert 替换语义。 */
    private String pageFileName(WebPageFetcher.FetchResult page) {
        String fileName = webPageFetcher.pageTitle(page.bytes());
        if (fileName.isBlank()) {
            String host = page.uri().getHost() == null ? "" : page.uri().getHost();
            String path = page.uri().getPath() == null ? "" : page.uri().getPath();
            fileName = (host + path).replaceAll("^/+", "");
        }
        fileName = fileName.replaceAll("\\p{Cntrl}", " ").trim();
        if (fileName.isBlank()){ fileName = page.uri().toString(); }
        if (fileName.length() > 200){ fileName = fileName.substring(0, 200); }
        return fileName;
    }

    /** update 模式：按 docId 定位既有文档，覆盖内容重解析。 */
    private AiDocument ingestUpdate(String content, String targetKbId, String docId) throws Exception {
        if (docId == null || docId.isBlank()) {
            throw new BizException("更新模式需要文档ID（可引用上游节点输出，如 {{节点id.docId}}）");
        }
        AiDocument existing = documentMapper.selectById(docId.trim());
        if (existing == null) {
            throw new BizException("要更新的文档不存在：" + docId.trim());
        }
        if (!targetKbId.equals(existing.getKbId())) {
            throw new BizException("文档「" + existing.getFileName() + "」不在目标知识库里（更新不改变归属，请选对库）");
        }
        if ("url".equalsIgnoreCase(existing.getFileType())) {
            throw new BizException("不支持覆盖网页型文档（其内容由定时抓取维护）");
        }
        DocumentParser parser = validator.resolveParser("md");
        Object lock = writer.lockFor(existing.getFileName());
        try {
            synchronized (lock) {
                return writer.replaceExisting(existing, new DocumentUploadReq(
                        new WebPageFetcher.InMemoryPage(
                                content.getBytes(java.nio.charset.StandardCharsets.UTF_8), existing.getFileName()),
                        existing.getFileName(), "md", "由工作流更新", parser, null, null, null));
            }
        } finally {
            writer.unlock(existing.getFileName(), lock);
        }
    }

    /** create 模式：标题 → 文件名（清洗口径与 importFromUrl 相同），同名走 doUpload 的 upsert 语义。 */
    private AiDocument ingestCreate(String title, String content, String targetKbId) throws Exception {
        String name = title == null ? "" : title.replaceAll("\\p{Cntrl}", " ").trim();
        if (name.isBlank()){ name = "未命名文档"; }
        if (name.length() > 200){ name = name.substring(0, 200); }
        String fileName = name + ".md";
        DocumentParser parser = validator.resolveParser("md");
        Object lock = writer.lockFor(fileName);
        try {
            synchronized (lock) {
                byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                return writer.doUpload(new DocumentUploadReq(new WebPageFetcher.InMemoryPage(bytes, fileName),
                        fileName, "md", "由工作流写入", parser, targetKbId, null));
            }
        } finally {
            writer.unlock(fileName, lock);
        }
    }
}
