package com.wenqu.ai.service.document;

import com.wenqu.ai.model.AiDocument;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 文档入库链路：上传、网页导入、文本写入、同名替换、网页源定时刷新。
 * 只负责「收下并登记解析任务」，解析执行见 {@link DocumentParsePipeline}。
 * 同名上传在本实例内串行，跨实例由 CAS 抢占兜底。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class DocumentIngestService {
    private final DocumentUploadCoordinator uploadCoordinator;
    private final DocumentUploadWriter uploadWriter;
    private final DocumentWebRefreshService webRefreshService;
    private final DocumentIngestCleanup cleanupService;

    /**
     * 上传文档：校验格式 → 同名替换 → 源文件落盘 → 建记录(解析中) → 异步解析。
     * visionRef（可选）：文档级视觉模型覆盖——fail-loud 校验引用可解析（引用无效立即拒绝，
     * 不留到解析期静默跳过图片描述）；空 = 跟随知识库双槽位配置。
     */
    public AiDocument upload(MultipartFile file, String description, String kbId, String visionRef) throws Exception {
        return upload(file, description, kbId, visionRef, false);
    }

    /** force=true 仅用于同名新版本的确认覆盖；内容完全相同仍一律拦下。 */
    public AiDocument upload(MultipartFile file, String description, String kbId, String visionRef,
                             boolean force) throws Exception {
        return uploadCoordinator.upload(file, description, kbId, visionRef, force);
    }

    /**
     * 网页 URL 导入：抓取 HTML 快照 → 以 file_type=url 走与上传完全相同的入库链路
     * （同名替换 → 源文件落盘 → 异步 WebParser 解析 → 分块/向量化/关键词索引）。
     * 源文件即 HTML 快照：重解析读快照离线提取，不重新抓网；源 URL 记录在 source_url 列。
     * 安全：仅 http/https；手动逐跳跟进重定向，每一跳都做内网地址校验（SSRF 防护）。
     */
    public AiDocument importFromUrl(String url, String description, String kbId) throws Exception {
        return uploadCoordinator.importFromUrl(url, description, kbId);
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
        return uploadCoordinator.ingestText(title, content, kbId, mode, docId);
    }

    /**
     * 网页源定时刷新：扫描到期（next_refresh_at<=now）且开启自动刷新的 url 文档，
     * 逐个重新抓网 + 同名替换重建（复用 {@link #importFromUrl} 全套入库链路：落盘/异步解析/向量化/索引），
     * 成功/失败均推进 last_refresh_at 与 next_refresh_at。由 {@link ScheduleCenter} 节拍调用；
     * 单实例下先推进 next_refresh_at 再执行，天然防重复触发；失败 fail-loud 不中断其他文档。
     *
     * @return 本轮实际处理的文档数（含刷新失败的——逐文档失败已单独告警，不使任务行变红；
     *         0=空跑——无到期文档，调用方据此免落执行日志）
     */
    public int refreshDueWebSources() {
        return webRefreshService.refreshDueWebSources();
    }

    /** 配置网页源自动刷新：开启时校验 cron（5段）并重算 next_refresh_at；关闭时清空 next_refresh_at。仅 file_type=url 有效 */
    public void setRefreshConfig(String docId, int autoRefresh, String cron) {
        webRefreshService.setRefreshConfig(docId, autoRefresh, cron);
    }

    /**
     * 解析中途停止时的补偿清理：删已写向量 + MySQL 元数据 + 图片目录（文档已被删除，不恢复状态）
     */
    public void cleanupPartial(String docId, List<Document> aiDocs) {
        cleanupService.cleanupPartial(docId, aiDocs);
    }

    /** 并发防护（多实例也原子）：CAS 抢占"解析中"状态，失败说明已有解析在进行 */
    public void tryLockParsing(String docId) {
        uploadWriter.tryLockParsing(docId);
    }
}
