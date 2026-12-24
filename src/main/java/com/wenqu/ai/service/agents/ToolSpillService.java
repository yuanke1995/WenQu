package com.wenqu.ai.service.agents;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.util.Hashes;
import com.wenqu.ai.vo.hitl.HitlToolOutputHitVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputLinesVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputSearchVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 工具大输出的<b>外溢存储</b>（spill）：展示层不再「截断即丢」。
 *
 * <p>要解决的问题：一条工具结果（沙盒 {@code execute} 的输出、{@code read_file} 读到的整份文件、
 * MCP 返回的一大坨 JSON）远比能塞进气泡的量多。直接砍尾的话——卡片上写着结果、
 * 尾部却什么都没有，用户既不知道少了多少，也没地方去看剩下的部分；排查「智能体为什么这么答」时
 * 这份原文恰恰是唯一证据。
 *
 * <p>做法：超限的<b>完整原文</b>落到 {@code data/tool-spill/<uid哈希>/<id>.txt}，随消息与 SSE 只留
 * 预览加一个 {@code spillId}，卡片给「查看完整输出」按需读回来（读取按人隔离：id 是 32 位 hex，
 * 归属写在同名 {@code .json} 里，非本人一律查不到）。写失败退回原样截断——这是旁路，绝不影响问答。
 *
 * <p>占用的磁盘由两道治理收住：保留期（{@code cleanup.tempFileRetentionDays}，临时件档）删过期的，
 * 每人配额为平台常量（{@code TOOL_SPILL_MAX_MB_PER_USER}，默认 0=不限量）在写入后把该用户目录压回上限内、按落盘时间淘汰最旧的。
 * 被淘汰只影响「查看完整输出」能否读回原文，卡片上的预览与这一轮的结论不受影响。
 *
 * <p>读回侧的两句实话：一次最多给 {@value #MAX_READ_CHARS} 字符量级的<b>一段</b>（超出用 {@code next} 续读，
 * 见 {@link #read(String, String, int, int)}），检索走 {@link #search(String, String, String)}——
 * 它扫的是盘上那份<b>整份</b>原文，所以「那句报错在 300 万字的日志里」这种找法不依赖前端已经读到哪儿。
 *
 * <p>刻意不做：
 * <ul>
 *   <li><b>模型侧的输出上限不动</b>（沙盒那道帽、工具侧截断进上下文那一段）——那是上下文预算问题，
 *       动它会改变模型看到的内容形状；本服务只管<b>给人看的那一份</b>；</li>
 *   <li>不落数据库：原文可能几 MB，进库会把消息表拖肥，磁盘 + 保留期清理更合适；</li>
 *   <li>不建倒排索引：一次扫描换一次「查那句报错」，量级够用（盘上有 4M 字符的落盘上限兜着）。</li>
 * </ul>
 *
 * @author yuanke
 */
@Slf4j
@Service
public class ToolSpillService {

    /** 存放子目录（相对 data 根，与产物、聊天附件同一棵目录树） */
    private static final String SUB_DIR = "tool-spill";
    /** id 形态：32 位无横线 hex。读取前必须校验，否则 id 会变成路径穿越入口 */
    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    /** 单份外溢原文的落盘上限（字符）：再大的只留前段并在 meta 里标 outOfBand，避免一个异常工具写穿磁盘 */
    private static final int MAX_STORED_CHARS = 4 * 1024 * 1024;
    /** 读回给前端的体积上限：气泡里贴几 MB 文本浏览器会卡，超出按 outOfBand 说明 */
    private static final int MAX_READ_CHARS = 512 * 1024;

    private final AppProperties properties;
    private final ConfigService configService;
    private final WorkspaceService projectService;

    public ToolSpillService(AppProperties properties, ConfigService configService,
                            WorkspaceService projectService) {
        this.properties = properties;
        this.configService = configService;
        this.projectService = projectService;
    }

    /**
     * 本机工作区的工具原文默认不落服务端磁盘（{@code tool.spillLocalWorkspace=false}）：
     * 「工作区文件不存副本」必须覆盖到工具输出这一层，否则一次 read_file 的大文件就被外溢存下来了。
     * 需要保留「查看完整输出」的部署可把该配置改为 true。
     */
    private boolean spillsDisabledForSession(String sessionId) {
        if (configService.getBoolean("tool.spillLocalWorkspace", false)){ return false; }
        try {
            Workspace project = projectService.projectOfSession(sessionId);
            return project != null && projectService.isDirect(project);
        } catch (Exception e) {
            // 归属查不到时按本机工作区处理：宁可少一份可回看原文，也不把不确定来源的内容落盘
            return true;
        }
    }

    /**
     * 外溢一份工具原文。
     *
     * @return spillId；内容为空、本机工作区或落盘失败时返回 null（调用方按原有「截断展示」继续）
     */
    public String spill(String sessionId, String uid, String toolName, String text) {
        if (text == null || text.isEmpty() || uid == null || uid.isBlank()){ return null; }
        if (spillsDisabledForSession(sessionId)){ return null; }
        try {
            String id = UUID.randomUUID().toString().replace("-", "");
            Path dir = dirOf(uid);
            Files.createDirectories(dir);
            boolean clipped = text.length() > MAX_STORED_CHARS;
            String stored = clipped ? text.substring(0, MAX_STORED_CHARS) : text;
            Path file = dir.resolve(id + ".txt");
            // CREATE_NEW：同名即失败（id 是随机的，撞上等于有 bug），宁可报错也不要静默盖掉一份已有原文
            Files.writeString(file, stored, StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
            JSONObject meta = new JSONObject();
            meta.put("tool", toolName == null ? "" : toolName);
            meta.put("session", sessionId == null ? "" : sessionId);
            meta.put("uid", uid);
            meta.put("chars", text.length());
            meta.put("stored", stored.length());
            meta.put("outOfBand", clipped);
            meta.put("at", System.currentTimeMillis());
            Files.writeString(dir.resolve(id + ".json"), meta.toJSONString(), StandardCharsets.UTF_8);
            enforceQuota(dir, id);
            return id;
        } catch (Exception e) {
            log.warn("[SPILL] 工具原文外溢失败（退回截断展示）: tool={} {}", toolName, e.getMessage());
            return null;
        }
    }

    /**
     * 按 id 读回原文（仅归属人可读），整份一次给到就读满 {@link #MAX_READ_CHARS}。
     *
     * @return {@code {tool,size,chars,content,truncated,outOfBand}}；不存在或非本人返回 null
     */
    public HitlToolOutputVo read(String id, String uid) {
        return read(id, uid, 0, MAX_READ_CHARS);
    }

    /**
     * 分段读回（仅归属人可读）：{@code offset} 是字符偏移，返回里的 {@code next} 给前端「继续读下一段」。
     * <p>为什么要有这一段：{@link #read(String, String)} 一次最多 512K 字，超过就在 512K 处又截一次——
     * 「查看完整输出」自己变成一个新的截断点，用户看得见「后面未包含」却没有第二个入口。
     * 磁盘上那份是全的，这里只是把读口的分段能力接上。
     */
    public HitlToolOutputVo read(String id, String uid, int offset, int limit) {
        if (id == null || !ID.matcher(id).matches() || uid == null || uid.isBlank()){ return null; }
        try {
            Path file = dirOf(uid).resolve(id + ".txt");
            Path metaFile = dirOf(uid).resolve(id + ".json");
            if (!Files.isRegularFile(file) || !Files.isRegularFile(metaFile)){ return null; }
            JSONObject meta = JSON.parseObject(Files.readString(metaFile, StandardCharsets.UTF_8));
            if (meta == null // 目录已按 uid 哈希隔离，这里再校验一次归属// 目录已按 uid 哈希隔离，这里再校验一次归属
                || !uid.equals(meta.getString("uid"))){ return null; }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            int from = Math.max(0, Math.min(offset, content.length()));
            int size = Math.max(1, Math.min(limit <= 0 ? MAX_READ_CHARS : limit, MAX_READ_CHARS));
            int to = Math.min(content.length(), from + size);
            boolean more = to < content.length();
            return new HitlToolOutputVo(
                    id,
                    meta.getString("tool") == null ? "" : meta.getString("tool"),
                    // 工具当时产出的整份字数（留存可能更短）
                    meta.getIntValue("chars", content.length()),
                    // 盘上这份的字数
                    content.length(),
                    from,
                    to,
                    content.substring(from, to),
                    more,
                    more ? to : -1,
                    // 兼容基础版的字段名：老前端按 truncated 理解「这一次没读全」
                    more,
                    meta.getBooleanValue("outOfBand", false));
        } catch (Exception e) {
            log.warn("[SPILL] 读取外溢原文失败 id={}: {}", id, e.getMessage());
            return null;
        }
    }

    /** 检索命中上限（条）：一次给太多屏幕也放不下，剩下的靠「还有 N 处」这句话交代 */
    private static final int MAX_SEARCH_HITS = 200;
    /** 单条命中回给的行文本上限（字符）：命中行可能是一整坨压缩后的 JSON，按行给会撑爆弹窗 */
    private static final int MAX_HIT_CHARS = 400;

    /**
     * 服务端检索（仅归属人可查）：在盘上那份<b>整份</b>原文里按行找关键字，返回命中行号与字符偏移。
     * <p>为什么要在服务端做：前端只能筛「已经读回来的那一段」，而一次读回上限 512K 字——
     * 一份 300 万字的日志里那句报错在第 280 万字处，前端筛什么都筛不到。行号 + 偏移让
     * 「命中 → 跳到那一段」这条链路闭合。
     *
     * @return {@code {tool,size,q,total,matches:[{line,offset,text}],scanned,limited}}；不存在/非本人返回 null
     */
    public HitlToolOutputSearchVo search(String id, String uid, String q) {
        if (q == null || q.isBlank() || !validIdAndUid(id, uid)) { return null; }
        Path file = dirOf(uid).resolve(id + ".txt");
        Path metaFile = dirOf(uid).resolve(id + ".json");
        if (!Files.isRegularFile(file) || !Files.isRegularFile(metaFile)){ return null; }
        JSONObject meta = readMetaForSearch(metaFile, id);
        if (meta == null || !uid.equals(meta.getString("uid"))){ return null; }// 与 read() 同一条归属判据// 与 read() 同一条归属判据
        String needle = q.trim().toLowerCase(java.util.Locale.ROOT);
        List<HitlToolOutputHitVo> hits = new ArrayList<>();
        try {
            SearchScan scan = scanHits(file, needle, hits);
            return new HitlToolOutputSearchVo(
                    meta.getString("tool") == null ? "" : meta.getString("tool"),
                    meta.getIntValue("chars", 0),
                    meta.getIntValue("stored", 0),
                    q.trim(),
                    scan.total(),
                    scan.line(),
                    hits,
                    scan.limited(),
                    meta.getBooleanValue("outOfBand", false));
        } catch (Exception e) {
            log.warn("[SPILL] 检索外溢原文失败 id={}: {}", id, e.getMessage());
            return null;
        }
    }

    private JSONObject readMetaForSearch(Path metaFile, String id) {
        try {
            return JSON.parseObject(Files.readString(metaFile, StandardCharsets.UTF_8));
        } catch (Exception e) {
            log.warn("[SPILL] 检索读元信息失败 id={}: {}", id, e.getMessage());
            return null;
        }
    }

    private static boolean validIdAndUid(String id, String uid) {
        return id != null && ID.matcher(id).matches() && uid != null && !uid.isBlank();
    }

    private static SearchScan scanHits(Path file, String needle, List<HitlToolOutputHitVo> hits) throws IOException {
        int total = 0;
        long line = 0;
        int offset = 0;
        boolean limited = false;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String row;
            while ((row = reader.readLine()) != null) {
                line++;
                if (row.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                    total++;
                    if (hits.size() < MAX_SEARCH_HITS) {
                        hits.add(new HitlToolOutputHitVo(line, offset,
                                row.length() > MAX_HIT_CHARS ? row.substring(0, MAX_HIT_CHARS) + "…" : row));
                    } else {
                        limited = true;
                    }
                }
                offset += row.length() + 1;   // +1 = 刚读掉的那个换行
            }
        }
        return new SearchScan(total, line, limited);
    }

    private record SearchScan(int total, long line, boolean limited) {
    }

    /** 一次给的行数上限：一屏读得完，也把弹窗的 DOM 控制在几百个节点里 */
    private static final int MAX_WINDOW_LINES = 500;
    /** 跳转时给命中行留的上文行数（命中行不至于贴在窗口顶上） */
    private static final int CONTEXT_BEFORE_LINES = 20;

    /**
     * 按<b>行</b>窗口读回（仅归属人可读）：原文超过一次读回上限时，弹窗翻的是行段而不是字符段——
     * 按字符跳「第 12,345 行」只能靠滚动条估位置，按行跳才落得准。
     *
     * @param startLine 1-based 起始行（会自动往前留上文，见 {@code before}）
     * @param count     最多给几行（上限 {@value #MAX_WINDOW_LINES}）
     * @return {@code {tool,fromLine,toLine,lines,total,totalLines,content,before}}；不存在/非本人返回 null
     */
    public HitlToolOutputLinesVo readLines(String id, String uid, int startLine, int count) {
        if (!validIdAndUid(id, uid)){ return null; }
        Path file = dirOf(uid).resolve(id + ".txt");
        Path metaFile = dirOf(uid).resolve(id + ".json");
        if (!Files.isRegularFile(file) || !Files.isRegularFile(metaFile)){ return null; }
        int want = Math.max(1, Math.min(startLine, 1_000_000_000));
        int take = Math.max(1, Math.min(count <= 0 ? 200 : count, MAX_WINDOW_LINES));
        // 上文行数不能顶穿窗口本身：只要 6 行时留 20 行上文，窗口就整个落在命中行<b>之前</b>，
        // 点命中跳过去看到的是隔壁几行而不是那一行
        int before = Math.min(CONTEXT_BEFORE_LINES, (take - 1) / 2);
        int from = Math.max(1, want - before);
        int to = from + take - 1;
        List<String> window = new ArrayList<>();
        try {
            long totalLines = scanLineWindow(file, from, to, window);
            JSONObject meta = JSON.parseObject(Files.readString(metaFile, StandardCharsets.UTF_8));
            if (meta == null // 与 read()/search() 同一条归属判据// 与 read()/search() 同一条归属判据
                || !uid.equals(meta.getString("uid"))){ return null; }
            return new HitlToolOutputLinesVo(
                    meta.getString("tool") == null ? "" : meta.getString("tool"),
                    meta.getIntValue("chars", 0),
                    meta.getIntValue("stored", 0),
                    window.isEmpty() ? 0 : from,
                    window.isEmpty() ? 0 : from + window.size() - 1,
                    window.size(),
                    totalLines,
                    totalLines,
                    String.join("\n", window),
                    // 命中行前面垫了几行上文（前端据此高亮与「贴顶但看得见上下文」）
                    want - from,
                    meta.getBooleanValue("outOfBand", false));
        } catch (Exception e) {
            log.warn("[SPILL] 按行读回外溢原文失败 id={}: {}", id, e.getMessage());
            return null;
        }
    }

    private static long scanLineWindow(Path file, int from, int to, List<String> window) throws IOException {
        long line = 0;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String row;
            while ((row = reader.readLine()) != null) {
                line++;
                if (line >= from && line <= to){ window.add(row); }
            }
        }
        return line;
    }

    /** 过期清理（ScheduleCenter 周期调用）：按文件修改时间删超过保留期的原文与其元信息 */
    public int purgeExpired() {
        int days = configService.getInt("cleanup.tempFileRetentionDays",
                ConfigDefaults.CLEANUP_TEMP_FILE_RETENTION_DAYS);
        if (days <= 0){ return 0; }
        long deadline = System.currentTimeMillis() - days * 24L * 3600_000L;
        Path root = Paths.get(properties.getImages().getDir(), SUB_DIR);
        if (!Files.isDirectory(root)){ return 0; }
        PurgeCandidates candidates = collectPurgeCandidates(root, deadline);
        if (candidates == null){ return 0; }
        int removed = deleteDoomed(candidates.doomed()) + deleteOrphans(candidates.orphanMeta());
        if (removed > 0) {
            log.info("[SPILL] 已清理过期工具外溢原文 {} 份（保留 {} 天，含历史遗留的孤儿元信息 {} 份）",
                    removed, days, candidates.orphanMeta().size());
        }
        return removed;
    }

    private PurgeCandidates collectPurgeCandidates(Path root, long deadline) {
        List<Path> doomed = new ArrayList<>();
        List<Path> orphanMeta = new ArrayList<>();
        try (var dirs = Files.list(root)) {
            for (Path userDir : dirs.filter(Files::isDirectory).toList()) {
                try (var files = Files.list(userDir)) {
                    for (Path f : files.toList()) {
                        String name = f.getFileName().toString();
                        if (name.endsWith(".json")) {
                            // 孤儿元信息：meta 文件名与原文不配套（如「x.txt.json」对应不到写出的「x.json」），
                            // 这类残留没有对应原文，也就没有任何读口，清理时一并删掉
                            if (isOrphanMeta(f)){ orphanMeta.add(f); }
                            continue;
                        }
                        if (Files.getLastModifiedTime(f).toMillis() > deadline){ continue; }
                        doomed.add(f);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[SPILL] 外溢目录遍历失败（下轮重试）: {}", e.getMessage());
            return null;
        }
        return new PurgeCandidates(doomed, orphanMeta);
    }

    private static int deleteDoomed(List<Path> doomed) {
        int removed = 0;
        for (Path f : doomed) {
            try {
                deleteWithMeta(f);
                removed++;
            } catch (Exception ignored) {
                // 单个删不掉不影响其余（下轮再试）
            }
        }
        return removed;
    }

    private static int deleteOrphans(List<Path> orphanMeta) {
        int removed = 0;
        for (Path f : orphanMeta) {
            try {
                if (Files.deleteIfExists(f)){ removed++; }
            } catch (Exception ignored) {
                // 同上
            }
        }
        return removed;
    }

    private record PurgeCandidates(List<Path> doomed, List<Path> orphanMeta) {
    }

    /** meta 有没有对应的原文：没有就是孤儿 */
    private static boolean isOrphanMeta(Path metaFile) {
        String name = metaFile.getFileName().toString();
        Path txt = metaFile.resolveSibling(name.substring(0, name.length() - ".json".length()) + ".txt");
        return !Files.exists(txt);
    }

    /** 每人配额（MB）：0 或负数 = 不限量，与保留天数的「0 = 不清理」同一口径 */
    public int quotaMb() {
        return ConfigDefaults.TOOL_SPILL_MAX_MB_PER_USER;
    }

    /**
     * 写入后把该用户目录压回配额内：按落盘时间从最旧的开始淘汰。
     * <p>刚写入的那一份不参与淘汰——单份原文就可能大过整份配额，删掉它等于让这条能力对白开。
     * 淘汰只发生在排障副本上：卡片上的预览、这一轮的结论、消息本身都不受影响，
     * 只是那份原文再也读不回来（读口按「不存在」处理）。
     */
    private void enforceQuota(Path dir, String keepId) {
        int mb = quotaMb();
        if (mb <= 0){ return; }
        long limit = mb * 1024L * 1024L;
        List<Path> texts;
        try (var files = Files.list(dir)) {
            texts = files.filter(p -> p.getFileName().toString().endsWith(".txt")).toList();
        } catch (Exception e) {
            log.warn("[SPILL] 配额检查读目录失败（下轮写入再试）: {}", e.getMessage());
            return;
        }
        long total = 0;
        for (Path p : texts){ total += sizeOrZero(p); }
        if (total <= limit){ return; }
        List<Path> oldestFirst = texts.stream()
                .filter(p -> !p.getFileName().toString().equals(keepId + ".txt"))
                .sorted(java.util.Comparator.comparingLong(ToolSpillService::mtimeOrZero))
                .toList();
        int removed = 0;
        for (Path p : oldestFirst) {
            if (total <= limit){ break; }
            long size = sizeOrZero(p);
            try {
                deleteWithMeta(p);
                total -= size;
                removed++;
            } catch (Exception ignored) {
                // 单个删不掉不影响其余（下轮写入再试）
            }
        }
        if (removed > 0) {
            log.info("[SPILL] 超出每人配额：上限 {}MB，淘汰最旧原文 {} 份（目录 {}）", mb, removed, dir.getFileName());
        }
    }

    /** 原文与同名元信息一起删。meta 是「同一个 basename 换 .json 后缀」 */
    private static void deleteWithMeta(Path file) throws IOException {
        Files.deleteIfExists(file);
        Files.deleteIfExists(metaOf(file));
    }

    private static Path metaOf(Path txtFile) {
        String name = txtFile.getFileName().toString();
        return txtFile.resolveSibling(name.substring(0, name.length() - ".txt".length()) + ".json");
    }

    /** 清理任务与本类的淘汰会并发碰到同一个文件，读不到就当 0（宁可少删一轮，不抛穿出去） */
    private static long sizeOrZero(Path file) {
        try {
            return Files.size(file);
        } catch (Exception e) {
            return 0;
        }
    }

    private static long mtimeOrZero(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 该成员的工具外溢原文目录（DR 清单按租户枚举时用，见 TenantDiskInventory） */
    public Path dirOf(String uid) {
        return Paths.get(properties.getImages().getDir(), SUB_DIR, hashUid(uid));
    }

    /** 目录名 = uid 的 SHA-256 前 16 位（uid 可能含中文/特殊字符，直接做目录名会带来路径与编码坑） */
    private static String hashUid(String uid) {
        return Hashes.sha256HexPrefix(uid, 16);
    }
}
