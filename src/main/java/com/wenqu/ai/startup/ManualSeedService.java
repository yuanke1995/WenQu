package com.wenqu.ai.startup;

import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.agents.DynamicEmbeddingModel;
import com.wenqu.ai.service.model.ModelRegistryService;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.parser.TextParser;
import com.wenqu.ai.util.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 官方内置知识库种子同步（问渠使用手册）。
 * <p>
 * 把 classpath:manual/*.md 同步进一个<b>系统拥有的官方内置库</b>（builtin=1），
 * 让「问渠怎么用」本身成为可检索的知识——问答链路、智能体知识范围、帮助中心共用同一份数据。
 * <p>
 * 设计要点：
 * <ul>
 *   <li><b>触发时机：纯手动</b>（{@code POST /api/ai/manual/sync}，仅管理员）。
 *       同步是真发 embedding 请求的动作（每篇逐块向量化，十余篇手册 = 数十次远程调用），
 *       而重启是纯运维动作、用户什么都没做却被扣费；额度耗尽时更会连带「删不掉旧篇目」
 *       （向量清理同样走该供应商），手册库就此卡死。与「后台动作不许偷烧额度」是同一条约束
 *       （见本包 {@code package-info} 的铁律）；</li>
 *   <li><b>幂等增量</b>：按源文件 SHA-256 指纹（c_ai_document.source_hash）判定——
 *       指纹未变且状态生效则跳过（<b>跳过不花钱</b>）；变更/新增整篇重建
 *       （删旧文档走 {@link DocumentService#delete} 全套清理）；</li>
 *   <li><b>权限语义</b>：库 builtin=1 ⇒ 消费侧（检索/对话/帮助中心）经
 *       ResourceVisibilityService.canReadBuiltinKb 登录即可读；管理侧入口仅管理员级；
 *       服务层 update/delete 另有 builtin 拦截双保险；</li>
 *   <li><b>向量模型</b>：优先沿用已解析可用的现有绑定；否则取既有知识库绑定的众数，
 *       再退到注册表第一个可用 embedding（{@link ModelRegistryService#firstAvailableEmbeddingRef()}）；
 *       绑定变化触发全篇重建（向量空间与索引一一对应）。**没有任何可用向量模型时明确 ERROR 并跳过本轮**，
 *       不静默吞掉（库/文档行不建半成品）；</li>
 *   <li><b>绕过解析队列</b>：手册随包分发、内容小且纯文本，直接 TextParser 分块 +
 *       {@link DocumentService#embedAndStore}（向量化+关键词索引与手动建块同口径），不占用上传解析队列。</li>
 * </ul>
 * 前提：手动触发是单实例动作（多实例下需由运维指定一个实例点，或接受并发重建同一篇目——
 * 源文件指纹保证最终结果一致）。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ManualSeedService {

    /** 官方内置库名称 */
    public static final String MANUAL_KB_NAME = "问渠使用手册";
    /** 官方内置库图标（emoji；'wenqu' 品牌标是个人默认库专属，避免混淆） */
    private static final String MANUAL_KB_ICON = "📘";
    /** 手册文档固定描述（文档页展示） */
    private static final String MANUAL_DOC_DESC = "问渠官方使用手册（随版本自动同步，不可编辑）";
    /** 官方内置库固定描述 */
    private static final String MANUAL_KB_DESC = "问渠官方使用手册：产品功能、操作指南、配置说明与常见问题。"
            + "随版本自动同步，全员可读，不可编辑；可在对话中直接提问，也可绑定到智能体知识范围。";

    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final DocumentService documentService;
    private final TextParser textParser;
    private final ModelRegistryService modelRegistryService;
    /** 向量模型路由器：换模型时探测维度并登记，避免启动清篇目时远程探维度 */
    private final DynamicEmbeddingModel dynamicEmbeddingModel;

    /** 防重入（Ready 事件只会触发一次，防御未来多处触发） */
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Autowired
    public ManualSeedService(KnowledgeBaseMapper kbMapper, AiDocumentMapper documentMapper,
                             KnowledgeMapper knowledgeMapper, DocumentService documentService,
                             TextParser textParser, ModelRegistryService modelRegistryService,
                             DynamicEmbeddingModel dynamicEmbeddingModel) {
        this.kbMapper = kbMapper;
        this.documentMapper = documentMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.documentService = documentService;
        this.textParser = textParser;
        this.modelRegistryService = modelRegistryService;
        this.dynamicEmbeddingModel = dynamicEmbeddingModel;
    }

    /**
     * 手动触发同步（管理员端点 {@code POST /api/ai/manual/sync} 调用）。
     *
     * <p>同步是<b>真发 embedding 请求</b>的（每篇逐块向量化，手册十余篇 = 数十次远程调用），
     * 扣的是所选向量模型供应商的额度——服务重启属于纯运维动作，用户什么都没做却被扣费；
     * 额度耗尽时更会连带「删不掉旧篇目」（向量清理同样走该供应商），手册库就此卡死。
     * 周期任务/后台动作一律不许在用户无感知时烧额度，由管理员显式触发。
     */
    public Map<String, Object> syncNow() {
        // 防重入：同步是长任务（逐块向量化），并发触发会互相删对方的旧篇目
        if (!running.compareAndSet(false, true)) {
            return Map.of("accepted", false, "reason", "同步正在进行中，请勿重复触发");
        }
        long startMs = System.currentTimeMillis();
        try {
            Stats stats = sync();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("accepted", true);
            out.put("added", stats.added());
            out.put("rebuilt", stats.rebuilt());
            out.put("kept", stats.kept());
            out.put("failed", stats.failed());
            out.put("removed", stats.removed());
            out.put("costMs", System.currentTimeMillis() - startMs);
            return out;
        } catch (Exception e) {
            log.error("[ManualSeed] 官方内置手册同步失败: {}", e.getMessage(), e);
            throw e;
        } finally {
            running.set(false);
        }
    }

    /**
     * 启动期仅补建官方内置库空壳（不调用向量模型、不消耗额度）。
     * <p>新部署如果没有这一步，官方库行只在管理员手动点「同步官方手册」后才存在，
     * 知识库页完全看不到官方手册入口；补建空壳让库始终可见，文档同步仍由管理员手动触发。
     */
    public void ensureBuiltinKbShell() {
        if (findBuiltinKb() != null) {
            return;
        }
        KnowledgeBase kb = newBuiltinKb(null);
        TenantContext.asPlatform(() -> kbMapper.insert(kb));
        log.info("[ManualSeed] 已补建官方内置知识库空壳「{}」: {}（文档尚未同步，待管理员手动触发）",
                kb.getName(), kb.getId());
    }

    /** 官方内置库行（平台全局行，按平台视图读，不受当前租户过滤影响） */
    private KnowledgeBase findBuiltinKb() {
        return TenantContext.asPlatform(() -> kbMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getBuiltin, 1)
                .eq(KnowledgeBase::getDeleted, 0)
                .last("LIMIT 1")));
    }

    private KnowledgeBase newBuiltinKb(String embeddingRef) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setName(MANUAL_KB_NAME);
        kb.setDescription(MANUAL_KB_DESC);
        kb.setIcon(MANUAL_KB_ICON);
        kb.setIsDefault(0);
        kb.setBuiltin(1);
        kb.setCreatedBy("system");
        kb.setEmbeddingRef(embeddingRef);
        kb.setDeleted(0);
        LocalDateTime now = LocalDateTime.now();
        kb.setCreateTime(now);
        kb.setUpdateTime(now);
        return kb;
    }

    /** 同步主体：解析 classpath 手册 → 官方库 get-or-create → 按指纹增量重建篇目 */
    Stats sync() {
        List<ManualFile> files = loadBundledFiles();
        if (files.isEmpty()) {
            log.warn("[ManualSeed] classpath:manual/ 下没有手册文件，跳过同步");
            return new Stats(0, 0, 0, 0, 0);
        }

        // 1. 官方库 get-or-create
        KnowledgeBase kb = findBuiltinKb();
        boolean rebuildAll = false;
        if (kb == null) {
            String ref = resolveEmbeddingRef(null);
            if (ref == null) {
                // resolveEmbeddingRef 内已 ERROR 留痕
                return new Stats(0, 0, 0, 0, 0);
            }
            final KnowledgeBase created = newBuiltinKb(ref);
            TenantContext.asPlatform(() -> kbMapper.insert(created));
            kb = created;
            log.info("[ManualSeed] 已创建官方内置知识库「{}」: {}（向量模型 {}）", kb.getName(), kb.getId(), ref);
        } else {
            Boolean rebound = ensureEmbeddingBinding(kb);
            if (rebound == null) {
                return new Stats(0, 0, 0, 0, 0);
            }
            rebuildAll = rebound;
        }

        // 2. 逐篇同步（指纹未变跳过；变更/新增/上次失败 → 整篇重建）
        int added = 0, rebuilt = 0, kept = 0, failed = 0;
        for (ManualFile mf : files) {
            AiDocument doc = documentMapper.selectOne(new LambdaQueryWrapper<AiDocument>()
                    .eq(AiDocument::getKbId, kb.getId())
                    .eq(AiDocument::getFileName, mf.fileName())
                    .eq(AiDocument::getDeleted, 0)
                    .last("LIMIT 1"));
            boolean unchanged = doc != null && doc.getStatus() != null && doc.getStatus() == 0
                    && mf.sha256().equals(doc.getSourceHash());
            if (unchanged && !rebuildAll) {
                kept++;
                continue;
            }
            boolean ok = rebuildDoc(kb, mf, doc);
            if (ok) {
                if (doc == null){ added++; }
                else { rebuilt++; }
            } else {
                failed++;
            }
        }

        // 3. 清理包里已不存在的篇目（手册文件被移除 → 文档与向量同步移除）
        int removed = 0;
        for (AiDocument doc : documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, kb.getId())
                .eq(AiDocument::getDeleted, 0))) {
            boolean bundled = files.stream().anyMatch(f -> f.fileName().equals(doc.getFileName()));
            if (bundled){ continue; }
            try {
                documentService.delete(doc.getId());
                removed++;
                log.info("[ManualSeed] 已移除不再随包分发的篇目: {}", doc.getFileName());
            } catch (Exception e) {
                log.error("[ManualSeed] 移除篇目 {} 失败（向量清理未完成，可重试）: {}", doc.getFileName(), e.getMessage());
            }
        }
        log.info("[ManualSeed] 同步完成：新增 {}，重建 {}，跳过 {}，失败 {}，移除 {}（库 {}）",
                added, rebuilt, kept, failed, removed, kb.getId());
        return new Stats(added, rebuilt, kept, failed, removed);
    }

    /**
     * 同步结果统计（手动触发的返回体）。
     * 报数而非只给「成功/失败」：手册同步是真花钱的动作，管理员需要知道这一次
     * 到底重建了几篇（=烧了多少 embedding），否则点完只有一句「已完成」无从判断。
     */
    public record Stats(int added, int rebuilt, int kept, int failed, int removed) {
        /** 实际产生向量调用的篇目数（新增 + 重建；跳过的篇目不花钱） */
        public int embedded() {
            return added + rebuilt;
        }
    }

    /**
     * 重建单篇：删旧文档（全套清理：向量/知识块/关键词索引/版本快照）→ 建新文档 → 分块 → 逐块向量化+关键词索引。
     *
     * @return true=成功（文档 status=0 且指纹已落）；false=失败（文档 status=3、指纹留空 → 下次启动自愈重建）
     */
    private boolean rebuildDoc(KnowledgeBase kb, ManualFile mf, AiDocument old) {
        String docId;
        try {
            if (old != null) {
                documentService.delete(old.getId());
            }
        } catch (Exception e) {
            // 旧文档向量删除失败：保留旧行下次重试（不产生"MySQL 已删、向量残留"孤儿）
            log.error("[ManualSeed] 篇目 {} 旧文档清理失败，本轮跳过: {}", mf.fileName(), e.getMessage());
            return false;
        }
        AiDocument doc = new AiDocument();
        doc.setFileName(mf.fileName());
        doc.setFileType("md");
        doc.setFileSize((long) mf.bytes().length);
        doc.setStatus(2);
        doc.setParseProgress(0);
        doc.setParseDesc("内置手册同步中");
        doc.setDescription(MANUAL_DOC_DESC);
        doc.setKbId(kb.getId());
        doc.setCreatedBy("system");
        doc.setDeleted(0);
        doc.setVersion(0);
        LocalDateTime now = LocalDateTime.now();
        doc.setCreateTime(now);
        doc.setUpdateTime(now);
        documentMapper.insert(doc);
        docId = doc.getId();

        try {
            Path tmp = Files.createTempFile("wenqu-manual-", ".md");
            try {
                Files.write(tmp, mf.bytes());
                List<com.wenqu.ai.model.Chunk> chunks = textParser.parse(tmp, mf.fileName(), docId);
                if (chunks.isEmpty()) {
                    throw new IllegalStateException("手册文件未解析出任何内容");
                }
                int embedFailed = 0;
                for (int i = 0; i < chunks.size(); i++) {
                    com.wenqu.ai.model.Chunk c = chunks.get(i);
                    Knowledge k = new Knowledge();
                    k.setDocId(docId);
                    k.setTitle(c.title());
                    k.setContent(c.content());
                    k.setTitlePath(c.titlePath());
                    k.setImages(c.images().isEmpty() ? null : com.alibaba.fastjson2.JSON.toJSONString(c.images()));
                    k.setChunkIndex(i);
                    k.setStatus(0);
                    k.setContentHash(documentService.contentHash(c.title(), c.titlePath(), c.content(), c.images()));
                    k.setCreateTime(now);
                    knowledgeMapper.insert(k);
                    // 单块向量化+关键词索引（与「手动新增知识块」同口径）；失败计数不中断——
                    // 只要有一块失败，整篇置失败状态（半成品篇目不进检索：检索只取 status=0）
                    if (!documentService.embedAndStore(k, c.content())) {
                        embedFailed++;
                    }
                }
                doc.setChunkCount(chunks.size());
                if (embedFailed > 0) {
                    doc.setStatus(3);
                    doc.setFailReason("向量化失败（" + embedFailed + "/" + chunks.size() + " 块未同步）：向量模型不可用或调用失败；修复后重启服务自动重建");
                    doc.setParseDesc("内置手册同步失败");
                    log.error("[ManualSeed] 篇目 {} 向量化失败 {}/{} 块，已置失败状态（重启自愈）",
                            mf.fileName(), embedFailed, chunks.size());
                } else {
                    doc.setStatus(0);
                    doc.setFailReason(null);
                    doc.setParseProgress(100);
                    doc.setParseDesc("内置手册同步完成（" + chunks.size() + " 块）");
                    doc.setVersion(1);
                    doc.setSourceHash(mf.sha256());
                    log.info("[ManualSeed] 篇目同步完成: {}（{} 块）", mf.fileName(), chunks.size());
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (Exception e) {
            doc.setStatus(3);
            doc.setFailReason("手册解析失败: " + truncate(e.getMessage()));
            doc.setParseDesc("内置手册同步失败");
            log.error("[ManualSeed] 篇目 {} 解析失败: {}", mf.fileName(), e.getMessage(), e);
        }
        doc.setUpdateTime(LocalDateTime.now());
        documentMapper.updateById(doc);
        return doc.getStatus() != null && doc.getStatus() == 0;
    }

    /**
     * 确保官方库的向量模型绑定可用：现有绑定可解析则沿用（免无谓全量重嵌）；
     * 不可解析时换新绑定并登记维度。
     *
     * @return null=无可用向量模型（调用方中止本轮）；false=沿用现有绑定；true=已换/首次绑定（需全篇重建）
     */
    private Boolean ensureEmbeddingBinding(KnowledgeBase kb) {
        String current = kb.getEmbeddingRef();
        if (refResolves(current)) {
            return Boolean.FALSE;
        }
        String ref = resolveEmbeddingRef(current);
        if (ref == null) {
            return null;
        }
        TenantContext.asPlatform(() -> kbMapper.update(null,
                new LambdaUpdateWrapper<KnowledgeBase>()
                        .eq(KnowledgeBase::getId, kb.getId())
                        .set(KnowledgeBase::getEmbeddingRef, ref)
                        // 换模型：探一次新模型维度并登记（不走后台远程探维度那条路）。
                        // 启动时维度若留空，随后的删篇目/建索引都得远程探 embedding，
                        // 会白烧该供应商额度（额度耗尽还会连带删不掉文档）。
                        .set(KnowledgeBase::getEmbeddingDimensions, probeDimension(ref))
                        .set(KnowledgeBase::getUpdateTime, LocalDateTime.now())));
        if (current == null || current.isBlank()) {
            log.info("[ManualSeed] 官方内置库首次绑定向量模型 {}，本轮全篇重建", ref);
        } else {
            log.warn("[ManualSeed] 手册库原向量模型 {} 已不可解析，切换为 {}，本轮全篇重建", current, ref);
        }
        return Boolean.TRUE;
    }

    /**
     * 解析官方库应绑定的向量模型引用：
     * 既有知识库绑定的众数（平台事实标准）→ 注册表第一个可用 embedding。
     *
     * @param excludeRef 需要排除的引用（原绑定失效场景）
     * @return 可用引用；null=无可用向量模型（已 ERROR 留痕，调用方直接终止本轮）
     */
    private String resolveEmbeddingRef(String excludeRef) {
        Map<String, Integer> count = new HashMap<>();
        for (KnowledgeBase other : kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .isNotNull(KnowledgeBase::getEmbeddingRef)
                .ne(KnowledgeBase::getEmbeddingRef, ""))) {
            String r = other.getEmbeddingRef();
            if (r.equals(excludeRef)){ continue; }
            count.merge(r, 1, Integer::sum);
        }
        String best = count.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .map(Map.Entry::getKey)
                .filter(this::refResolves)
                .findFirst().orElse(null);
        if (best != null){ return best; }
        String first = modelRegistryService.firstAvailableEmbeddingRef();
        if (first != null && !first.equals(excludeRef) && refResolves(first)){ return first; }
        log.error("[ManualSeed] 未检测到任何可用向量模型（请在「供应商管理」登记 embedding 模型，或在任一知识库完成绑定）——"
                + "官方内置手册本轮未同步，恢复后重启服务自动补齐");
        return null;
    }

    /**
     * 探测向量模型维度并登记（换模型时用）。
     *
     * <p>维度登记后，后续删篇目/建索引取维度都走本地真值。Spring AI 1.1.8 在模型名
     * 不在内置维度表时会真发一次 embedding 请求数维度——启动流程本就与用户无关，
     * 不登记就等于每次启动都白烧一次该供应商额度（且额度耗尽会连带删不掉文档）。
     *
     * @return 维度；探测失败返回 null（留空后续按需回落探测，不阻断同步）
     */
    private Integer probeDimension(String ref) {
        try {
            int dim = dynamicEmbeddingModel.forRef(ref).dimensions();
            return dim > 0 ? dim : null;
        } catch (Exception e) {
            log.warn("[ManualSeed] 向量模型 {} 维度探测失败（维度留空，本轮重建时按需回落探测）: {}",
                    ref, e.getMessage());
            return null;
        }
    }

    /** 引用是否可解析且确为向量类型（ModelRegistryService 系统级解析，与运行时 storeForKb 同源） */
    private boolean refResolves(String ref) {
        if (ref == null || ref.isBlank()){ return false; }
        try {
            if (modelRegistryService.resolveReference(ref) == null){ return false; }
            String type = modelRegistryService.referenceType(ref);
            return type == null || ModelRegistryService.TYPE_EMBEDDING.equals(type);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 随包分发的手册文件名（按文件名排序，编号前缀即阅读顺序）。
     * <p>帮助中心的篇目清单以此为准：手册的正文本来就随版本分发，读手册不该依赖「同步进库」——
     * 同步只服务检索（问答链路），没同步或同步发生在别的租户时，帮助中心照样要能读。
     */
    public List<String> bundledFileNames() {
        return loadBundledFiles().stream().map(ManualFile::fileName).toList();
    }

    /** 读取 classpath:manual/*.md（按文件名排序，编号前缀即篇目顺序） */
    private List<ManualFile> loadBundledFiles() {
        List<ManualFile> out = new ArrayList<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:manual/*.md");
            for (Resource r : resources) {
                String name = r.getFilename();
                if (name == null || !name.toLowerCase().endsWith(".md")){ continue; }
                byte[] bytes = r.getContentAsByteArray();
                if (bytes.length == 0){ continue; }
                out.add(new ManualFile(name, bytes, sha256Hex(bytes)));
            }
        } catch (Exception e) {
            log.error("[ManualSeed] 读取 classpath 手册资源失败: {}", e.getMessage(), e);
        }
        out.sort((a, b) -> a.fileName().compareTo(b.fileName()));
        return out;
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder(64);
            for (byte b : md.digest(data)){ sb.append(String.format("%02x", b)); }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(data.length);
        }
    }

    private static String truncate(String s) {
        if (s == null){ return null; }
        return s.length() > 400 ? s.substring(0, 400) : s;
    }

    /** 包内手册文件：文件名 + 字节 + SHA-256 指纹 */
    record ManualFile(String fileName, byte[] bytes, String sha256) {
    }
}
