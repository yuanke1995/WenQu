package com.wenqu.ai.service.agents;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.vo.artifact.ArtifactContentVo;
import com.wenqu.ai.vo.artifact.ArtifactListQuery;
import com.wenqu.ai.vo.artifact.ArtifactMoveBatchVo;
import com.wenqu.ai.vo.artifact.ArtifactRowVo;
import com.wenqu.ai.vo.artifact.ArtifactSignVo;
import com.wenqu.ai.vo.artifact.ArtifactStatsVo;
import com.wenqu.ai.util.PreviewTypes;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import lombok.extern.slf4j.Slf4j;

/**
 * 产物交付（present_artifacts 模式）：模型在回答中调用工具生成文件，
 * 落盘到 {@code {images.dir}/artifacts/{uid}/{yyyyMM}/{id}_{名称}} 并**登记进 c_ai_artifact**，
 * 通过 SSE 实时下发产物卡片（可预览/下载）。
 * <p>
 * 归属口径：产物归**用户**（取产生它的会话的 {@code c_ai_session.user_id}），不归会话——
 * 会话可以被清理，但成果仍在「我的产物」里可查可下；因此本服务同时提供列表 / 删除 / 超期清理。
 * 文件名带产物 id 前缀，**同一会话重复生成同名文件不再互相覆盖**。
 * <p>
 * 安全约束：
 * - 文件名白名单扩展名（{@link PreviewTypes#TEXT_ARTIFACT_EXTS} / {@link PreviewTypes#FILE_DELIVERY_EXTS}），
 *   防任意文件写入；清单只从 {@code PreviewTypes} 派生，别再本地抄一张
 * - 文件名经净化（去路径分隔符/特殊字符），防目录穿越
 * - 单文件上限 1MB；列表/删除按 uid 归属校验（管理员可越权）
 * <p>
 * 实时下发：{@link #registerEmitter} 在问答开始时登记 sessionId→emitter，工具执行时
 * {@link #publish} 用同一 emitter 发送 artifact 事件；问答结束 {@link #unregisterEmitter} 清理。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ArtifactService {

    /** 一次打包下载的产物数量上限：再多就该分批，避免一个请求长时间占用服务器 */
    private static final int MAX_ZIP_ITEMS = 50;
    /** 一次打包下载的总字节上限（单个产物帽子是 1MB，50 个也远小于此值；此处防历史异常数据） */
    private static final long MAX_ZIP_BYTES = 100L * 1024 * 1024;

    private final ArtifactFileStore fileStore;
    private final ArtifactViewMapper viewMapper;
    private final ArtifactWriter artifactWriter;
    private final ArtifactRepository artifactRepository;
    private final ImageUrlSigner imageUrlSigner;
    /** 运行总线：产物事件也要扇给「接流回来的观众」，直发原发起通道在断线后就送不到了 */
    private final ChatRunBus chatRunBus;

    /** 会话级 emitter 注册表：问答开始时登记，结束清理；供工具在流式执行中实时下发产物事件 */
    private static final ConcurrentHashMap<String, SseEmitter> EMITTERS = new ConcurrentHashMap<>();
    /** 会话级产物记录：问答期间生成的产物（done 事件汇总下发兜底，避免流式 artifact 事件丢失） */
    private static final ConcurrentHashMap<String, List<Map<String, Object>>> SESSION_ARTIFACTS =
            new ConcurrentHashMap<>();
    /** 会话级产物生成监听（主流程登记，问答结束清理）：产物落盘即回调 (sessionId, 产物在本轮清单中的下标)，
     *  主流程据此把产物卡片按「生成时刻」插进回答时间线——否则刷新后产物只能堆在气泡底部。 */
    private static final ConcurrentHashMap<String, java.util.function.BiConsumer<String, Integer>> ARTIFACT_LISTENERS =
            new ConcurrentHashMap<>();

    public ArtifactService(ArtifactFileStore fileStore, ArtifactViewMapper viewMapper,
                           ArtifactWriter artifactWriter, ArtifactRepository artifactRepository,
                           ImageUrlSigner imageUrlSigner, ChatRunBus chatRunBus) {
        this.fileStore = fileStore;
        this.viewMapper = viewMapper;
        this.artifactWriter = artifactWriter;
        this.artifactRepository = artifactRepository;
        this.imageUrlSigner = imageUrlSigner;
        this.chatRunBus = chatRunBus;
    }

    /** 取（必要时新建）会话产物清单（供写入协作者登记）。 */
    static List<Map<String, Object>> sessionArtifacts(String sessionId) {
        return SESSION_ARTIFACTS.computeIfAbsent(sessionId,
                k -> Collections.synchronizedList(new ArrayList<>()));
    }

    /** 取会话产物生成监听（无则 null）。 */
    static java.util.function.BiConsumer<String, Integer> artifactListener(String sessionId) {
        return ARTIFACT_LISTENERS.get(sessionId);
    }

    /** 问答开始时登记：sessionId → emitter（用于工具实时下发 artifact 事件） */
    public void registerEmitter(String sessionId, SseEmitter emitter) {
        if (sessionId != null) {
            EMITTERS.put(sessionId, emitter);
        }
    }

    /** 问答结束时清理：移除 sessionId 的 emitter 注册与产物记录 */
    public void unregisterEmitter(String sessionId) {
        if (sessionId != null) {
            EMITTERS.remove(sessionId);
            SESSION_ARTIFACTS.remove(sessionId);
            ARTIFACT_LISTENERS.remove(sessionId);
        }
    }

    /**
     * 登记产物生成监听：问答主流程在流开始前登记，产物落盘时同步拿到它在「本轮产物清单」里的下标，
     * 用于把产物卡片插入回答时间线的正确位置（生成时刻）。问答结束随 unregisterEmitter 一并清理。
     */
    public void registerArtifactListener(String sessionId, java.util.function.BiConsumer<String, Integer> listener) {
        if (sessionId != null && listener != null) {
            ARTIFACT_LISTENERS.put(sessionId, listener);
        }
    }

    /**
     * 返回本轮已生成的产物清单，**不消费**（接流快照用：一条流可能被多次 attach，消费会让后来者读到空）。
     * 返回的是下发副本：url 已按需重新签名（原始 URL 存内存，展示层签名——与图片同惯例）。
     */
    public List<Map<String, Object>> takeArtifacts(String sessionId) {
        return signAll(sessionId, false);
    }

    /**
     * 本轮结算：取出产物清单**并清空**本轮账（收尾落库与 done 帧用这一份）。
     * <p>必须消费：清单是按会话累计的，收尾不清空的话下一轮的 {@code appendMessage} 会把上一轮的产物
     * 再写一遍——「一个产物在同一个会话的五条回答下各挂了一张卡」就是这么来的。
     * <p>清空走 {@code list.clear()} 而不是从 map 里摘掉整个 list：并发写入方持有的还是同一个 list 实例，
     * 摘掉实例会让「结算瞬间正在落盘」的那条彻底丢失。
     */
    public List<Map<String, Object>> settleArtifacts(String sessionId) {
        return signAll(sessionId, true);
    }

    private List<Map<String, Object>> signAll(String sessionId, boolean consume) {
        List<Map<String, Object>> list = sessionId == null ? null : SESSION_ARTIFACTS.get(sessionId);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(list.size());
        synchronized (list) {
            for (Map<String, Object> e : list) {
                Map<String, Object> copy = new LinkedHashMap<>(e);
                copy.put("url", imageUrlSigner.signUrl(String.valueOf(e.get("url"))));
                out.add(copy);
            }
            if (consume) {
                list.clear();
            }
        }
        return out;
    }

    /** 当前会话是否仍在线（emitter 未被移除） */
    public boolean isSessionActive(String sessionId) {
        return sessionId != null && EMITTERS.containsKey(sessionId);
    }

    /**
     * 把一个会话的产物收编到另一个会话。
     * <p>为什么需要：全循环分支跑在<b>一条用完即删的临时会话</b>里（{@code chat()} 的轮级互斥按会话加锁，
     * 分支不能借父会话）。于是分支交付的产物按子会话落库、按子会话登记实时下发——子会话一删，
     * 用户手上只剩一句"已经生成好了"的文件，点开却是 404 的签名路径。收编就是把这三处一起改到父会话：
     * 库里的 session_id、内存里的会话产物清单、以及父轮 done 事件里那份汇总。
     * <p>实时 {@code artifact} 事件按父会话补发一次；父轮此刻还没登记 emitter（编排发生在生成流之前），
     * 发不出去也不报错——done 汇总那一份兜底，界面上产物卡片一定出现，只是不插在时间线中段。
     *
     * @return 收编的产物清单（含文件名与已签名 URL，供回报段展示"这一支交付了什么"）
     */
    public List<ArtifactRowVo> adoptFromSession(String fromSessionId, String toSessionId) {
        if (fromSessionId == null || fromSessionId.isBlank()
                || toSessionId == null || toSessionId.isBlank()
                || fromSessionId.equals(toSessionId)) {
            return List.of();
        }
        List<Artifact> rows = artifactRepository.findActiveBySession(fromSessionId);
        if (rows.isEmpty()){ return List.of(); }
        int retentionDays = viewMapper.assetRetentionDays();
        List<Map<String, Object>> fromList = SESSION_ARTIFACTS.remove(fromSessionId);
        List<Map<String, Object>> toList = SESSION_ARTIFACTS.computeIfAbsent(toSessionId,
                k -> Collections.synchronizedList(new ArrayList<>()));
        List<ArtifactRowVo> out = new ArrayList<>();
        for (Artifact row : rows) {
            artifactRepository.moveSession(row.getId(), toSessionId);
            // 内存清单按 id 搬过去（保留原始 URL，下发时再签）；搬不到（例如写入时不在问答链路内）
            // 就按库里的行重建一份——宁可多算一次，也不让产物从父轮的汇总里静默消失
            Map<String, Object> entry = null;
            if (fromList != null) {
                synchronized (fromList) {
                    for (Iterator<Map<String, Object>> it = fromList.iterator(); it.hasNext(); ) {
                        Map<String, Object> e = it.next();
                        if (row.getId().equals(String.valueOf(e.get("id")))) {
                            entry = e;
                            it.remove();
                            break;
                        }
                    }
                }
            }
            if (entry == null) {
                entry = new LinkedHashMap<>();
                entry.put("id", row.getId());
                entry.put("url", "/ai/" + row.getObjectKey());
                entry.put("filename", row.getFilename());
                entry.put("ext", row.getExt());
                entry.put("preview", PreviewTypes.kindOf(row.getExt()));
                entry.put("size", row.getSize());
                entry.put("description", row.getDescription() == null ? "" : row.getDescription());
            }
            toList.add(entry);
            ArtifactRowVo info = viewMapper.toDto(row, retentionDays);
            out.add(info);
            publish(toSessionId, "artifact", viewMapper.toJson(info));
        }
        log.info("[ARTIFACT] 产物收编 {} 个：{} → {}", out.size(), fromSessionId, toSessionId);
        return out;
    }

    /**
     * 生成产物：写盘 + 落库（归属取会话的 user_id），返回可访问（已签名）的 URL。
     * 文件名为空/非法/扩展名不在白名单时抛 IllegalArgumentException（fail-loud，调用方转为工具错误返回）。
     *
     * @return { id, url, filename, ext, preview, size, description }
     */
    public Map<String, Object> write(String sessionId, String filename, String content, String description) {
        return artifactWriter.write(sessionId, filename, content, description);
    }

    /**
     * 字节级产物写入（沙盒文件交付 {@code deliver_artifact} 用）：与文本产物同一套落盘/登记/推送约定，
     * 差异仅在扩展名白名单放宽到沙盒典型输出（py/png/xlsx/zip 等），大小上限同为 1MB。
     *
     * @return { id, url, filename, ext, preview, size, description }
     */
    public Map<String, Object> writeBytes(String sessionId, String filename, byte[] bytes, String description) {
        return artifactWriter.writeBytes(sessionId, filename, bytes, description);
    }

    /**
     * 我的产物列表（按 uid 归属；keyword 匹配文件名/显示名/说明）。
     * <p>url 已按需签名；expireTime 按当前全局保留天数动态算出。
     *
     * @param workspaceId 可选：只看某个工作区的产物。{@code null}=不限工作区（现状行为）；
     *                  传 {@code "__unassigned__"} 只看没挂工作区的（存量产物）。
     */
    public List<ArtifactRowVo> list(String uid, String keyword, String workspaceId) {
        return list(new ArtifactListQuery(uid, keyword, workspaceId, null, null, null, null));
    }

    /** 保持原签名（工作区过滤是新增可选维度，不该逼所有调用方改） */
    public List<ArtifactRowVo> list(String uid, String keyword) {
        return list(uid, keyword, null);
    }

    /**
     * 「我的产物」完整查询：关键词 + 工作区 + 类型 + 时间范围 + 即将清理 + 排序。
     *
     * <p>过滤一律在服务端做（产物可能很多，前端筛会把整表拉回来）。排序只接受白名单，
     * 不把前端字符串拼进 ORDER BY。
     *
     * @param kind        page/doc/sheet/image/code/archive/other；空或 all = 不限
     * @param timeRange   7d/30d/90d/mtd；空或 all = 不限
     * @param expiring    只看 7 天内将被清理的产物（保留天数 ≤0 时天然为空）
     * @param sort        time_desc（默认）/ time_asc / size_desc / size_asc / name_asc
     */
    public List<ArtifactRowVo> list(ArtifactListQuery q) {
        String uid = q.uid();
        String keyword = q.keyword();
        String workspaceId = q.workspaceId();
        String kind = q.kind();
        String timeRange = q.timeRange();
        Boolean expiring = q.expiring();
        String sort = q.sort();
        if (uid == null || uid.isBlank()){ return List.of(); }
        int retentionDays = viewMapper.assetRetentionDays();
        if (Boolean.TRUE.equals(expiring) && retentionDays <= 0){ return List.of(); }
        String sortKey = ArtifactRepository.sortKey(sort);
        var query = ArtifactRepository.filterQuery(uid, keyword, workspaceId, kind, timeRange)
                .withExpiring(expiring).withRetentionDays(retentionDays).withSortKey(sortKey);
        List<Artifact> rows = artifactRepository.listFiltered(query);
        if ("name_asc".equals(sortKey)) {
            viewMapper.sortByName(rows);
        }
        Map<String, String> sessionTitles = artifactRepository.sessionTitles(rows);
        List<ArtifactRowVo> out = new ArrayList<>(rows.size());
        for (Artifact row : rows) {
            out.add(viewMapper.toDto(row, retentionDays, sessionTitles));
        }
        return out;
    }

    /**
     * 某个会话在指定时刻之后生成的产物（目标模式的进展检测与证据自动收集）。
     * <p>只按 uid 校验归属，不暴露别人的产物；{@code since} 为空则不限时间。
     */
    public List<Artifact> listBySession(String uid, String sessionId, LocalDateTime since) {
        if (uid == null || uid.isBlank() || sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        return artifactRepository.listBySession(uid, sessionId, since);
    }

    /** 没挂工作区这一档的查询占位符（比空串更明确：null 在 MyBatis wrapper 里会被当成"不传"） */
    public static final String UNASSIGNED_WORKSPACE = "__unassigned__";

    /**
     * 移动单个产物到另一个工作区，或摘掉归属（{@code workspaceId} 空/{@code __none__}）。
     *
     * <p>产物归用户不归会话，但工作区归属是"从哪个工作区交出来的"这件事的唯一记录——
     * 用户在产物页整理时要有改的机会（归错比没归更难纠正：用户没法知道系统分对了没有）。
     * <p>归档区可作为目标（整理动作）；校验口径与{@link WorkspaceService#resolveMoveTarget} 同一份。
     */
    public void moveWorkspace(String uid, String artifactId, String workspaceId) {
        Artifact row = getOwned(artifactId, uid);   // 不存在/他人/已删在这里 fail-loud
        if (row == null) {
            throw new IllegalArgumentException("产物不存在或已删除");
        }
        String target = artifactRepository.resolveMoveTarget(uid, workspaceId);
        if (Objects.equals(target, row.getWorkspaceId())){ return; }
        artifactRepository.updateWorkspaceId(artifactId, target);
        log.info("[ARTIFACT] 产物移动工作区 uid={} id={} {} → {}", uid, artifactId, row.getWorkspaceId(), target);
    }

    /**
     * 批量移动产物到同一个工作区。逐条复用归属校验，返回 moved/skipped；
     * 目标工作区先解析一次——目标本身不合法时整批 400，不产生「部分移动」的半成品。
     */
    public ArtifactMoveBatchVo moveWorkspaceBatch(String uid, List<String> ids, String workspaceId) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("未选择要移动的产物");
        }
        artifactRepository.resolveMoveTarget(uid, workspaceId);   // 目标不合法先 fail-loud
        int moved = 0;
        List<String> skipped = new ArrayList<>();
        for (String id : ids) {
            try {
                moveWorkspace(uid, id, workspaceId);
                moved++;
            } catch (RuntimeException e) {
                skipped.add(id);
            }
        }
        return new ArtifactMoveBatchVo(moved, skipped);
    }

    /**
     * 重命名产物：只改 {@code display_name}，不动 filename / objectKey / 签名地址。
     * <p>空白（null / 空串 / 纯空格）= 清空显示名，回退到原文件名去后缀。
     */
    public ArtifactRowVo rename(String uid, String artifactId, String displayName) {
        Artifact row = getOwned(artifactId, uid);
        if (row == null){ throw new IllegalArgumentException("产物不存在或已删除"); }
        String name = ArtifactViewMapper.normalizeDisplayName(displayName, row.getExt());
        artifactRepository.updateDisplayName(artifactId, name);
        row.setDisplayName(name);
        log.info("[ARTIFACT] 重命名 uid={} id={} displayName={}", uid, artifactId, name);
        // 返回值带上来源会话标题：调用方若直接用它替换行数据，来源 chip 不会变成「会话已删除」
        return viewMapper.toDto(row, viewMapper.assetRetentionDays(),
                artifactRepository.sessionTitles(Collections.singletonList(row)));
    }

    /**
     * 「我的产物」概览统计：全局口径（不随列表筛选变化）。
     * <p>一次查出该用户的未删除产物后在内存聚合：数量小、口径与列表完全同源，
     * 也避免为每个指标各写一条 SQL 后出现「概览说 23、列表共 22」。
     */
    public ArtifactStatsVo stats(String uid) {
        if (uid == null || uid.isBlank()) {
            return new ArtifactStatsVo(0, 0L, 0, 0, 0, Map.of());
        }
        int retentionDays = viewMapper.assetRetentionDays();
        List<Artifact> rows = artifactRepository.listAllActiveByUid(uid);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime monthStart = LocalDateTime.now().withDayOfMonth(1)
                .withHour(0).withMinute(0).withSecond(0).withNano(0);
        long totalSize = 0;
        int expiring7 = 0;
        int expiring30 = 0;
        int monthAdded = 0;
        Map<String, Integer> byKind = new LinkedHashMap<>();
        for (String k : List.of("page", "doc", "sheet", "image", "code", "archive", "other")) {
            byKind.put(k, 0);
        }
        for (Artifact row : rows) {
            totalSize += row.getSize() == null ? 0 : Math.max(0, row.getSize());
            String kind = PreviewTypes.artifactKindOf(row.getExt());
            byKind.merge(kind, 1, Integer::sum);
            LocalDateTime created = row.getCreateTime();
            if (created == null){ continue; }
            if (!created.isBefore(monthStart)){ monthAdded++; }
            if (retentionDays > 0) {
                LocalDateTime expire = created.plusDays(retentionDays);
                if (!expire.isBefore(now) && !expire.isAfter(now.plusDays(7))){ expiring7++; }
                if (!expire.isBefore(now) && !expire.isAfter(now.plusDays(30))){ expiring30++; }
            }
        }
        return new ArtifactStatsVo(rows.size(), totalSize, expiring7, expiring30, monthAdded, byKind);
    }

    /** 打包下载的一条条目（file 已确认存在） */
    public record ZipItem(Path file, String entryName) {
    }

    /** 打包下载计划：先校验与收集，再交给流式写出 */
    public record ZipPlan(List<ZipItem> items, long totalBytes) {
    }

    /**
     * 批量下载前置校验：逐条取回属于本人的产物并确认文件仍在磁盘，收集成 ZIP 计划。
     *
     * <p><b>先校验后开流</b>：一旦开始写 ZIP 响应头，中途失败只能给用户一个损坏的包；
     * 所以这里把所有「不存在/已删/无权/文件已清理/超限」都在开流前处理掉。
     * <p>取不回的条目静默跳过（与 refresh-sign 同一口径，不泄露他人产物是否存在）；
     * 一个都取不回时抛可读错误，由控制器返回 400。
     */
    public ZipPlan prepareZip(String uid, List<String> ids) {
        validateZipRequest(ids);
        ZipCollector collector = new ZipCollector(uid, fileStore.baseDir());
        for (String id : ids) {
            collector.collect(id);
        }
        if (collector.items.isEmpty()) {
            throw new IllegalArgumentException("所选产物已不存在或文件已被清理");
        }
        return new ZipPlan(collector.items, collector.total);
    }

    /** 打包参数校验：非空且不超过单次上限。 */
    private static void validateZipRequest(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("未选择要下载的产物");
        }
        if (ids.size() > MAX_ZIP_ITEMS) {
            throw new IllegalArgumentException("一次最多下载 " + MAX_ZIP_ITEMS + " 个产物，请分批操作");
        }
    }

    /** ZIP 打包收集器：收集单条并累计总字节（不可取回则跳过；超总上限 fail-loud）。 */
    private final class ZipCollector {
        private final String uid;
        private final Path root;
        private final Set<String> usedNames = new HashSet<>();
        private final List<ZipItem> items = new ArrayList<>();
        private long total;

        private ZipCollector(String uid, Path root) {
            this.uid = uid;
            this.root = root;
        }

        /** 收集单条 ZIP 条目并累计总字节（不可取回则跳过；超总上限 fail-loud）。 */
        private void collect(String id) {
            if (id == null || id.isBlank()){ return; }
            Artifact row;
            try {
                row = getOwned(id, uid);
            } catch (IllegalArgumentException e) {
                return;   // 他人的产物：跳过，不暴露存在性
            }
            if (row == null || row.getObjectKey() == null || row.getObjectKey().isBlank()){ return; }
            Path file = root.resolve(row.getObjectKey()).normalize();
            if (!file.startsWith(root) || !fileStore.isRegularFile(file)){ return; }
            long size = row.getSize() == null ? 0 : Math.max(0, row.getSize());
            total += size;
            if (total > MAX_ZIP_BYTES) {
                throw new IllegalArgumentException("所选产物超过 100MB 上限，请分批下载");
            }
            items.add(new ZipItem(file,
                    ArtifactViewMapper.uniqueZipName(ArtifactViewMapper.zipNameOf(row), usedNames)));
        }
    }

    /** 流式写出 ZIP：逐个文件复制，不把整包读进内存 */
    public void writeZip(ZipPlan plan, OutputStream out) throws IOException {
        fileStore.writeZip(plan.items(), out);
    }

    /** 取单个产物（校验归属，数据按 userId 隔离）。返回 null = 不存在或已删除。 */
    public Artifact getOwned(String id, String uid) {
        Artifact row = artifactRepository.selectById(id);
        if (row == null || Integer.valueOf(1).equals(row.getDeleted())){ return null; }
        if (!Objects.equals(row.getUid(), uid)) {
            throw new IllegalArgumentException("无权访问他人的产物");
        }
        return row;
    }

    /**
     * 按产物 id 批量换发**新鲜签名**的下载地址（对话页专用）。
     * <p><b>为什么需要</b>：签名 URL 有效期固定 1 小时（{@code IMAGES_AUTH_EXPIRE_SECONDS=3600}），
     * 而产物页每次进页面都调{@link #list} 现场重签、永远拿到新地址；对话页的卡片却用的是
     * SSE 下发 / 历史接口里那一份**签好就不变**的 URL —— 页面开着超过一小时后再点，
     * {@code ImageAuthInterceptor} 判 expire 过期直接 401，表现为「对话里的产物下载不下来」，
     * 同一文件在「我的产物」页却正常。前端在渲染卡片前调本方法换一批新签名即可根治。
     * <p><b>为什么以 id 为入参而不是 url</b>：以 url 为入参等于开放"给任意路径签名"的能力，
     * 会把产物鉴权降级成万能签名器（可签出别人的产物、甚至 images 下的文档截图）。
     * 以 id 为入参则归属校验天然在库里，且逐条fail-closed。
     * <p><b>口径</b>：逐条按 uid 校验归属，取不回的（不存在/已删/超期清理/无权）直接跳过，
     * 不报错也不返回——前端无需处理部分失败，签名是「尽力刷新」而非交付必需。
     *
     * @param ids 产物 id 列表（去重、去空）
     * @return 能取回的产物视图：{id, filename, url（已签名）}；顺序与入参一致
     */
    public List<ArtifactSignVo> refreshSignatures(String uid, List<String> ids) {
        if (uid == null || uid.isBlank() || ids == null || ids.isEmpty()){ return List.of(); }
        List<ArtifactSignVo> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String id : ids) {
            if (id == null || id.isBlank() || !seen.add(id)){ continue; }
            Artifact row = null;
            try {
                row = getOwned(id, uid); // 归属不符抛 IllegalArgumentException
            } catch (IllegalArgumentException e) {
                continue; // 别人的产物：静默跳过，不泄露其存在性
            }
            // 文件已不在磁盘（超期清理只删了文件、或部署换机丢了卷）：给链接也是必然 404，跳过
                if (row == null || !fileStore.isRegularFile(fileStore.resolveNormalized(row.getObjectKey()))) {
                continue;
            }
            out.add(new ArtifactSignVo(row.getId(), row.getFilename(),
                    imageUrlSigner.signUrl("/ai/" + row.getObjectKey())));
        }
        return out;
    }

    /**
     * 读一份产物的<b>原文</b>，给预览台里「读字」那一档（Markdown / 代码 / 分隔符表）用。
     *
     * <p><b>入参是产物 id，不是路径也不是 URL</b>：与 {@link #refreshSignatures} 同一口径——
     * 给路径就等于开放「读任意文件」的能力（产物根目录之外也在内）。id 归属在库里逐条 fail-closed。
     *
     * <p><b>类型闸在 {@link PreviewTypes}（服务端那一份）</b>：xlsx/zip 这类不按文本读，
     * 前端也不该来问；两边清单对不上时前端会拿到一句人话的错误而不是半截二进制。
     *
     * <p><b>只读前 {@link PreviewTypes#TEXT_BODY_CAP} 字节</b>：产物本身有 1MB 落盘帽，
     * 但一次「看一眼」不该把 1MB 塞进 markdown-it；截断由前端显式说明并引导下载。
     *
     * @return { filename, ext, size, cap, truncated, content }
     * @throws IllegalArgumentException 产物不存在/已删/无权/类型不支持文本预览/文件已被清理
     */
    public ArtifactContentVo readContent(String uid, String artifactId) {
        Artifact row = getOwned(artifactId, uid);
        if (row == null) {
            throw new IllegalArgumentException("产物不存在或已删除");
        }
        String ext = PreviewTypes.extOf(row.getFilename());
        if (!PreviewTypes.isReadable(ext)) {
            throw new IllegalArgumentException("该产物不按文本预览，请下载后查看");
        }
        Path file = fileStore.resolveNormalized(row.getObjectKey());
        if (!file.startsWith(fileStore.baseDir()) || !fileStore.isRegularFile(file)) {
            throw new IllegalArgumentException("产物文件已被清理，无法预览");
        }
        try {
            var text = fileStore.readText(file, PreviewTypes.TEXT_BODY_CAP);
            return new ArtifactContentVo(row.getFilename(), ext, PreviewTypes.kindOf(ext), text.size(),
                    PreviewTypes.TEXT_BODY_CAP, text.truncated(), text.content());
        } catch (IOException e) {
            throw new IllegalArgumentException("读取产物失败：" + e.getMessage());
        }
    }

    /**
     * 删除产物（逻辑删除 + 删除文件）；无归属校验失败抛异常，返回 false = 不存在/已删除。
     * <p>
     * <b>落库必须走 {@code deleteById}</b>：{@code deleted} 是本工程全局的 {@code logic-delete-field}，
     * MyBatis-Plus 为逻辑删除实体生成的 {@code updateById} 语句会**把该列从 SET 子句里剔除**
     * （只在 WHERE 上补 {@code deleted=0}）⇒「{@code row.setDeleted(1)} + {@code updateById}」是静默无效的：
     * 文件被删掉、记录却仍是未删除状态，于是列表里留着一条下载必然 404 的行。
     */
    public boolean softDelete(String id, String uid) {
        Artifact row = getOwned(id, uid);
        if (row == null){ return false; }
        deleteFileQuietly(row.getObjectKey());
        artifactRepository.deleteById(row.getId());
        log.info("[ARTIFACT] 已删除产物 id={} uid={} file={}", id, row.getUid(), row.getFilename());
        return true;
    }

    /**
     * 超期产物清理（供调度任务调用）：删文件 + 逻辑删记录，返回清理条数。retentionDays ≤ 0 = 不清理。
     * <p>落库同 {@link #softDelete}：只能走 {@code deleteById}，{@code updateById} 改不动 {@code deleted}。
     */
    public int cleanupExpired(int retentionDays) {
        if (retentionDays <= 0){ return 0; }
        List<Artifact> rows = artifactRepository.listExpired(retentionDays);
        int n = 0;
        for (Artifact row : rows) {
            deleteFileQuietly(row.getObjectKey());
            artifactRepository.deleteById(row.getId());
            n++;
        }
        return n;
    }

    /** 本会话是否已产生产物（查库，供会话视图标记） */
    public boolean hasArtifacts(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return false; }
        return artifactRepository.hasArtifacts(sessionId);
    }

    /**
     * 分享链接下载产物：凭分享会话取回**属于该会话**的产物文件。
     *
     * <p><b>入参是库里的产物 url，不是访客给的路径</b>：调用方
     * （{@code SessionShareService}）按会话内产物的固定序号取出该条记录，
     * 访客全程只能提供一个整数下标。这既避免了把 {@code artifacts/{uid}/…} 里的
     * uid 暴露到分享出去的 URL 上，也从根上消除了"路径是访客可控输入"这个攻击面——
     * 目录穿越、任意文件读在结构上就不成立，而不是靠过滤拦下来。
     *
     * <p><b>归属校验（fail-closed）</b>：产物可能已被软删、被超期清理、或文件已不在磁盘，
     * 任一情况都返回 null（调用方按 404），不给访客一个点开必然失败的下载入口。
     *
     * @return 可下载的产物（文件已在磁盘上）；不通过校验或文件已不在返回 null
     */
    public SharedArtifact readForShare(String sessionId, String storedUrl) {
        if (sessionId == null || sessionId.isBlank() || storedUrl == null || storedUrl.isBlank()) {
            return null;
        }
        String rel = toObjectKey(storedUrl);
        if (rel == null){ return null; }
        String[] seg = rel.split("/");
        // artifacts/{x}/{y}（遗留布局：x=sessionId）或 artifacts/{uid}/{yyyyMM}/{id}_{name}（现行）
        if (seg.length != 3 && seg.length != 4){ return null; }

        // 库里有行：归属与存活一律以库为准（最强判据），不看路径字面
        Artifact row = findByObjectKey(rel);
        if (row != null) {
            if (row.getDeleted() != null && row.getDeleted() == 1){ return null; }
            if (!sessionId.equals(row.getSessionId())){ return null; }
            return materialize(row.getObjectKey(), row.getFilename());
        }
        // 库里无行：只可能是旧布局（无产物表记录），要求目录段严格等于本会话 id
        if (seg.length == 3 && sessionId.equals(seg[1])) {
            return materialize(rel, seg[2]);
        }
        return null;
    }

    /** 分享下载用的产物视图（file 已确认存在） */
    public record SharedArtifact(Path file, String filename) {
    }

    /**
     * 库里存的产物 url → 产物根目录下的相对路径。存的是原始 url（签名在展示层现签），
     * 形如 {@code /ai/artifacts/…}；可能带 query（历史脏数据）故先剥掉。
     * 越界形态（不以 artifacts/ 开头、含穿越段）一律 null。
     */
    private String toObjectKey(String storedUrl) {
        String p = stripUrlPrefix(storedUrl);
        if (p.isBlank() || !p.startsWith("artifacts/")){ return null; }
        if (p.contains("..") || p.contains("\\") || p.contains("\0")){ return null; }
        if (hasBlankPathSegment(p)){ return null; }
        // 二次保险：解析后必须仍在产物根目录内
        Path root = fileStore.baseDir();
        if (!root.resolve(p).normalize().startsWith(root)){ return null; }
        return p;
    }

    /** 剥掉 /ai/ 前缀与 query，并把多余前导斜杠去掉。 */
    private static String stripUrlPrefix(String storedUrl) {
        String p = storedUrl;
        int q = p.indexOf('?');
        if (q >= 0){ p = p.substring(0, q); }
        if (p.startsWith("/ai/")){ p = p.substring("/ai/".length()); }
        while (p.startsWith("/")){ p = p.substring(1); }
        return p;
    }

    /** 路径段不得为空或为 . / ..。 */
    private static boolean hasBlankPathSegment(String p) {
        for (String s : p.split("/")) {
            if (s.isBlank() || s.equals(".") || s.equals("..")){ return true; }
        }
        return false;
    }

    /** 按 objectKey 回表（精确匹配，不做模糊前缀——宁可查不到也不猜） */
    private Artifact findByObjectKey(String objectKey) {
        return artifactRepository.findByObjectKey(objectKey);
    }

    /** 确认文件确实在磁盘上才返回（表在文件不在 = 访客拿到一个必然 404 的下载入口） */
    private SharedArtifact materialize(String objectKey, String filename) {
        if (objectKey == null || objectKey.isBlank()){ return null; }
        Path f = fileStore.resolveNormalized(objectKey);
        if (!f.startsWith(fileStore.baseDir()) || !fileStore.isRegularFile(f)){ return null; }
        String name = (filename == null || filename.isBlank())
                ? f.getFileName().toString() : filename;
        return new SharedArtifact(f, name);
    }

    /**
     * 通过 SSE 实时下发一条产物事件（工具执行时调用）。客户端断开或未登记 emitter 时静默忽略。
     *
     * @param eventType 事件类型（"artifact"）
     * @param payload   JSON 字符串（含 id/url/filename/size 等）
     */
    public void publish(String sessionId, String eventType, String payload) {
        if (sessionId == null){ return; }
        // 总线优先：本轮的执行与那条通道已经解耦，产物卡片要送到「此刻挂着的每个观众」——
        // 只发登记时那条 emitter，刷新/换设备接流回来的人会缺一整段产物（done 才补上，中间像丢了东西）
        if (chatRunBus.publishToSession(sessionId, eventType, payload)){ return; }
        SseEmitter emitter = EMITTERS.get(sessionId);
        if (emitter == null){ return; }
        try {
            emitter.send(SseEmitter.event()
                    .name(eventType)
                    .data("{\"type\":\"" + eventType + "\",\"content\":" + payload
                            + ",\"sessionId\":\"" + sessionId + "\"}"));
        } catch (IOException | IllegalStateException e) {
            log.warn("[FAIL-LOUD] 产物 SSE 下发失败 session={}: {}", sessionId, e.getMessage());
            EMITTERS.remove(sessionId);
        }
    }

    /** 删除产物文件；文件已不在也不报错（记录仍要标删除，否则列表里留着死链接） */
    private void deleteFileQuietly(String objectKey) {
        if (objectKey == null || objectKey.isBlank()){ return; }
        try {
            fileStore.deleteObjectKey(objectKey);
        } catch (IOException e) {
            log.warn("[FAIL-LOUD] 产物文件删除失败 key={}: {}", objectKey, e.getMessage());
        }
    }

    /** 该成员的产物分片根（{@code {images.dir}/artifacts/{uid}}）——DR 清单按租户枚举时用 */
    public Path userArtifactDir(String uid) {
        return fileStore.userArtifactDir(uid);
    }

    /** 当前时间（秒，测试/日志用） */
    long epochSeconds() {
        return System.currentTimeMillis() / 1000L;
    }
}
