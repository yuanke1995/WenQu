package com.wenqu.ai.skill;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.wenqu.ai.sandbox.SandboxPaths;
import com.wenqu.ai.util.TextIo;
import lombok.extern.slf4j.Slf4j;

/**
 * 技能使用统计（按 uid 落盘到 {@code user-data/skill-stats}）。
 *
 * <h3>为什么是文件而不是数据库</h3>
 * 技能读取是热路径（每轮模型按需读 N 条），统计写入必须异步且不能阻塞问答。
 * 按 uid 一个 JSON 文件、单线程 executor + 每 uid 一把锁，写入成本与
 * {@link UserSkillStore} 的 {@code .disabled} 清单同级；不引入表结构变更，
 * 容器重建不丢（随 {@code user-data/} 一起备份）。
 *
 * <h3>数据形状</h3>
 * <pre>
 * {
 *   "form-subtable": {
 *     "days": {"2026-11-10": 3, "2026-11-09": 1, ...},
 *     "lastUsedAt": 1730000000000,
 *     "recent": [{"sessionId":"...", "at": 1730000000000}, ...]
 *   },
 *   ...
 * }
 * </pre>
 * 天数保留 60 天；recent 最多 20 条；每个 uid 最多 500 个技能条目。
 *
 * <h3>线程模型</h3>
 * 内存态由调用线程按 uid 加锁维护：{@link #recordRead} 返回时这次读取已经计入内存，
 * {@link #summary}/{@link #detail} 持同一把锁做只读投影并返回新对象，因此不存在
 * 「写入还排在队列里」的中间态，也不会有两个线程同时改同一个 LinkedHashMap。
 * 只有落盘交给单线程 executor：它持锁拷出快照后在锁外做 IO，问答线程不被磁盘写阻塞。
 * {@link #close()} 在容器停止时取消定时任务并同步刷完剩余数据。
 */
@Service
@Slf4j
public class SkillStatsStore {
    private static final int MAX_SKILLS_PER_UID = 500;
    private static final int MAX_RECENT = 20;
    private static final int RETENTION_DAYS = 60;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

    private final Path root;
    private final ConcurrentHashMap<String, Object> uidLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<String, Object>> memory = new ConcurrentHashMap<>();
    /** 内存里已变更、尚未落盘的 uid；没变化就不重写文件。 */
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "skill-stats-io");
        t.setDaemon(true);
        return t;
    });

    public SkillStatsStore(
            @Value("${wenqu.skills.stats-dir:user-data/skill-stats}") String statsDir) {
        this.root = Paths.get(statsDir == null || statsDir.isBlank() ? "user-data/skill-stats" : statsDir)
                .toAbsolutePath().normalize();
        try { Files.createDirectories(root); } catch (IOException e) {
            log.warn("[SKILL-STATS] 技能统计目录创建失败（落盘将不可用） root={}: {}", root, e.toString());
        }
        io.scheduleWithFixedDelay(this::flushAll, 5, 30, TimeUnit.SECONDS);
    }

    /** 容器停止 / 测试收尾：取消定时落盘，把剩余内存数据在当前线程刷完，避免残留线程写已删除的目录。 */
    @PreDestroy
    public void close() {
        io.shutdownNow();
        flushAll();
    }

    /** 记录一次技能读取：返回时已计入内存、读路径立即可见，永不抛异常（失败只记日志）。 */
    public void recordRead(String uid, String name, String sessionId) {
        if (uid == null || uid.isBlank() || name == null || name.isBlank()){ return; }
        try {
            synchronized (lockFor(uid)) {
                touch(uid, name, sessionId);
            }
        } catch (Exception e) {
            log.warn("[SKILL-STATS] 记录失败 uid={} skill={}: {}", uid, name, e.toString());
        }
    }

    private Object lockFor(String uid) {
        return uidLocks.computeIfAbsent(uid, k -> new Object());
    }

    /** 某用户全部技能的 7/30 天统计（前端列表页用）。 */
    public Map<String, Map<String, Object>> summary(String uid) {
        synchronized (lockFor(uid)) {
            Map<String, Object> data = loadLocked(uid);
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : data.entrySet()) {
                if (!(e.getValue() instanceof Map<?, ?> m)){ continue; }
                out.put(e.getKey(), summarize(m));
            }
            return out;
        }
    }

    /** 单条技能的 30 天明细（抽屉「使用数据」Tab 用）。 */
    public Map<String, Object> detail(String uid, String name) {
        synchronized (lockFor(uid)) {
            Map<String, Object> data = loadLocked(uid);
            Object raw = data.get(name);
            if (!(raw instanceof Map<?, ?> m)){ return Map.of(); }
            Map<String, Object> out = new LinkedHashMap<>(summarize(m));
            // 30 天序列
            List<Map<String, Object>> series = new ArrayList<>();
            LocalDate today = LocalDate.now();
            for (int i = 29; i >= 0; i--) {
                String d = today.minusDays(i).format(DATE_FMT);
                int c = 0;
                Object days = m.get("days");
                if (days instanceof Map<?, ?> dm) {
                    Object v = dm.get(d);
                    if (v instanceof Number n){ c = n.intValue(); }
                }
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("date", d);
                p.put("count", c);
                series.add(p);
            }
            out.put("series30d", series);
            // 最近触发
            Object recent = m.get("recent");
            if (recent instanceof List<?> rl) {
                List<Map<String, Object>> outRecent = new ArrayList<>();
                for (Object o : rl) {
                    if (o instanceof Map<?, ?> r) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("sessionId", r.get("sessionId"));
                        item.put("at", r.get("at"));
                        outRecent.add(item);
                    }
                }
                out.put("recent", outRecent);
            } else {
                out.put("recent", List.of());
            }
            return out;
        }
    }

    // ==================== 内部 ====================

    /** 只在持有 uid 锁时调用：首次从文件加载，之后走内存。缓存写入集中在锁内，不会互相覆盖。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> loadLocked(String uid) {
        Map<String, Object> cached = memory.get(uid);
        if (cached != null){ return cached; }
        Map<String, Object> data = new LinkedHashMap<>();
        Path file = fileFor(uid);
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                String text = TextIo.readString(file);
                Map<String, Object> parsed = (Map<String, Object>) com.alibaba.fastjson2.JSON.parse(text);
                if (parsed != null){ data = parsed; }
            } catch (Exception e) {
                log.warn("[SKILL-STATS] 读取失败 uid={}: {}", uid, e.toString());
            }
        }
        memory.put(uid, data);
        return data;
    }

    /** 只改内存、不做 IO；调用方已持有 uid 锁。真实变更才标记待落盘。 */
    private void touch(String uid, String name, String sessionId) {
        Map<String, Object> data = loadLocked(uid);
        if (data.size() >= MAX_SKILLS_PER_UID && !data.containsKey(name)) {
            log.warn("[SKILL-STATS] uid={} 技能条目已达上限 {}，跳过 {}", uid, MAX_SKILLS_PER_UID, name);
            return;
        }
        Object raw = data.computeIfAbsent(name, k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("days", new LinkedHashMap<>());
            m.put("recent", new ArrayList<>());
            return m;
        });
        if (!(raw instanceof Map<?, ?> r)){ return; }
        Map<String, Object> m = (Map<String, Object>) r;
        String today = LocalDate.now().format(DATE_FMT);
        Object days = m.get("days");
        if (days instanceof Map<?, ?> dm) {
            Map<String, Object> daysMap = new LinkedHashMap<>((Map<String, Object>) dm);
            Object cur = daysMap.get(today);
            int n = cur instanceof Number nb ? nb.intValue() : 0;
            daysMap.put(today, n + 1);
            // 保留近 60 天
            LocalDate cutoff = LocalDate.now().minusDays(RETENTION_DAYS);
            daysMap.keySet().removeIf(k -> {
                try { return LocalDate.parse(k).isBefore(cutoff);
                } catch (Exception ignored) { return false;
                }
            });
            m.put("days", daysMap);
        }
        m.put("lastUsedAt", System.currentTimeMillis());
        // recent 追加（去重同 sessionId 只显示最新）
        Object recent = m.get("recent");
        if (recent instanceof List<?> rl) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Object o : rl) {
                if (o instanceof Map<?, ?> r2) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("sessionId", r2.get("sessionId"));
                    item.put("at", r2.get("at"));
                    list.add(item);
                }
            }
            list.removeIf(x -> sessionId != null && sessionId.equals(x.get("sessionId")));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("sessionId", sessionId);
            entry.put("at", System.currentTimeMillis());
            list.add(0, entry);
            if (list.size() > MAX_RECENT){ list = list.subList(0, MAX_RECENT); }
            m.put("recent", list);
        }
        memory.put(uid, data);
        dirty.add(uid);
    }

    /** 后台定时 / 关闭时调用：持锁拷出快照后锁外落盘，问答线程不被磁盘 IO 阻塞。 */
    private void flushAll() {
        for (String uid : new ArrayList<>(dirty)) {
            String text;
            synchronized (lockFor(uid)) {
                Map<String, Object> data = memory.get(uid);
                if (data == null) {
                    dirty.remove(uid);
                    continue;
                }
                text = com.alibaba.fastjson2.JSON.toJSONString(data);
            }
            try {
                Path tmp = Files.createTempFile(root, "stats-", ".tmp");
                TextIo.writeString(tmp, text);
                Files.move(tmp, fileFor(uid),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                dirty.remove(uid);
            } catch (Exception ex) {
                log.warn("[SKILL-STATS] 落盘失败 uid={}: {}", uid, ex.toString());
            }
        }
    }

    private Path fileFor(String uid) {
        return root.resolve(SandboxPaths.uidDirname(uid) + ".json");
    }

    /** 单条技能的 7/30 天汇总（不含序列）。 */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> summarize(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        int reads7d = 0, reads30d = 0;
        LocalDate today = LocalDate.now();
        Object days = m.get("days");
        if (days instanceof Map<?, ?> dm) {
            for (Map.Entry<?, ?> e : dm.entrySet()) {
                String k = String.valueOf(e.getKey());
                int v = e.getValue() instanceof Number nb ? nb.intValue() : 0;
                try {
                    LocalDate d = LocalDate.parse(k);
                    long ago = java.time.temporal.ChronoUnit.DAYS.between(d, today);
                    if (ago >= 0 && ago < 7){ reads7d += v; }
                    if (ago >= 0 && ago < 30){ reads30d += v; }
                } catch (Exception ex) {
                    log.debug("[SKILL-STATS] 忽略非法日期键 {}: {}", k, ex.toString());
                }
            }
        }
        out.put("reads7d", reads7d);
        out.put("reads30d", reads30d);
        out.put("lastUsedAt", m.get("lastUsedAt"));
        // 7 天序列（列表页 sparkline 用）
        List<Integer> s7 = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            String d = today.minusDays(i).format(DATE_FMT);
            int c = 0;
            if (days instanceof Map<?, ?> dm) {
                Object v = dm.get(d);
                if (v instanceof Number n){ c = n.intValue(); }
            }
            s7.add(c);
        }
        out.put("series7d", s7);
        return out;
    }
}
