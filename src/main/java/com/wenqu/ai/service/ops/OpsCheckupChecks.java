package com.wenqu.ai.service.ops;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.agentx.WenquAgentxTools;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import com.wenqu.ai.startup.OrphanTurnRunner;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.ops.OpsCheckupCheckVo;
import lombok.RequiredArgsConstructor;

/**
 * 系统巡检各项检查的执行器：每项互相独立，一项失败不影响其余各项出结果。
 * <p>从 {@link OpsCheckupService} 抽出，检查顺序与文案保持一致。
 */
@Component
@RequiredArgsConstructor
public class OpsCheckupChecks {

    private static final String GROUP_DEPS = "平台依赖";
    private static final String GROUP_SECURITY = "安全与审计";
    private static final String GROUP_CHAIN = "问答链路";

    private final JdbcTemplate jdbc;
    private final RedisUtil redisUtil;
    private final AuditService audit;
    private final KeywordIndexService keywordIndex;
    private final AppProperties properties;
    private final ToolRegistry toolRegistry;
    private final FrameworkSessions frameworkSessions;
    private final OrphanTurnRunner orphanTurns;

    /** 依次执行全部巡检项（顺序即报告展示顺序） */
    public List<OpsCheckupCheckVo> collect() {
        List<OpsCheckupCheckVo> checks = new ArrayList<>();
        checks.add(checkMysql());
        checks.add(checkRedis());
        checks.add(checkKeywordEngine());
        checks.add(checkDisk());
        checks.add(checkAuditChain());
        checks.add(checkProviders());
        checks.add(checkLockedAccounts());
        checks.add(checkToolAssembly());
        checks.add(checkTurnResume());
        return checks;
    }

    // ==================== 各巡检项 ====================

    private OpsCheckupCheckVo checkMysql() {
        long t = System.currentTimeMillis();
        try {
            String version = jdbc.queryForObject("select version()", String.class);
            return new OpsCheckupCheckVo("mysql", GROUP_DEPS, "MySQL 数据库", "ok",
                    "连接正常，版本 " + version, System.currentTimeMillis() - t,
                    "无需处理；版本升级请走维护窗口，避免在业务高峰做 DDL。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("mysql", GROUP_DEPS, "MySQL 数据库", "fail",
                    "连不上：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先确认数据库进程与连接串；数据库不可用时成员/会话/配置/审计全部不可用。");
        }
    }

    private OpsCheckupCheckVo checkRedis() {
        long t = System.currentTimeMillis();
        try {
            String pong = redisUtil.ping();
            if (!"PONG".equals(pong)){ throw new IllegalStateException("ping 返回 " + pong); }
            Properties mem = redisUtil.info("memory");
            String used = mem == null ? "?" : String.valueOf(mem.getProperty("used_memory_human", "?")).trim();
            return new OpsCheckupCheckVo("redis", GROUP_DEPS, "Redis（运行态与协调态）", "ok",
                    "在线，内存占用 " + used + "；启动期硬依赖：Redis 不在线后端起不来",
                    System.currentTimeMillis() - t,
                    "内存接近上限时先查会话缓存与检索缓存；扩容前确认淘汰策略不会误删锁键。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("redis", GROUP_DEPS, "Redis（运行态与协调态）", "fail",
                    "不可用：" + e.getMessage(), System.currentTimeMillis() - t,
                    "Redis 是启动期硬依赖：先恢复实例再重启后端，否则后端会起不来。");
        }
    }

    private OpsCheckupCheckVo checkKeywordEngine() {
        long t = System.currentTimeMillis();
        try {
            if (!keywordIndex.enabled()) {
                return new OpsCheckupCheckVo("keyword", GROUP_DEPS, "关键词召回引擎", "ok",
                        "当前用 mysql LIKE（零依赖），meilisearch 未启用", System.currentTimeMillis() - t,
                        "无需处理；启用 meilisearch 后这里会开始探测可达性。");
            }
            boolean ok = keywordIndex.checkAvailable();
            String reason = ok ? "" : ("，不可用原因：" + keywordIndex.debugUnavailableReason());
            return new OpsCheckupCheckVo("keyword", GROUP_DEPS, "关键词召回引擎", ok ? "ok" : "warn",
                    "meilisearch " + (ok ? "可达" : "不可达（检索已自动降级回 mysql LIKE，不影响问答，只影响召回质量）") + reason,
                    System.currentTimeMillis() - t,
                    "不可达先查 meili 容器与防火墙；检索已自动降级，问答仍可用，不必停服。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("keyword", GROUP_DEPS, "关键词召回引擎", "warn",
                    "检查失败：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先看 meili 连通性；该项失败不影响问答，只影响召回质量。");
        }
    }

    private OpsCheckupCheckVo checkDisk() {
        long t = System.currentTimeMillis();
        try {
            File root = new File(properties.getImages().getDir());
            if (!root.exists()) {
                return new OpsCheckupCheckVo("disk", GROUP_DEPS, "落盘数据目录", "fail",
                        "目录不存在：" + root.getAbsolutePath(), System.currentTimeMillis() - t,
                        "先确认数据卷挂载与目录权限；目录不存在时源文件/图片/产物写入都会失败。");
            }
            long free = root.getFreeSpace(), total = root.getTotalSpace();
            if (total <= 0) {
                return new OpsCheckupCheckVo("disk", GROUP_DEPS, "落盘数据目录", "warn",
                        "无法读取磁盘容量（" + root.getAbsolutePath() + "）", System.currentTimeMillis() - t,
                        "确认容器内的文件系统是否暴露容量信息；容量不可读时按未检查成功处理。");
            }
            int pctUsed = (int) Math.round(100.0 * (total - free) / total);
            String detail = root.getAbsolutePath()
                + " 所在盘已用 " + pctUsed + "%（剩余 " + gb(free) + " / 共 " + gb(total) + "）";
            String level = pctUsed >= 90 ? "fail" : pctUsed >= 80 ? "warn" : "ok";
            return new OpsCheckupCheckVo("disk", GROUP_DEPS, "落盘数据目录", level,
                    detail + (pctUsed >= 90 ? "：剩余不足 10%，源文件/图片/产物写入随时会失败" : ""),
                    System.currentTimeMillis() - t,
                    "优先清理超过保留期的聊天附件、工具外溢原文与临时目录；再看产物与归档。不要直接删目录。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("disk", GROUP_DEPS, "落盘数据目录", "warn",
                    "检查失败：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先确认数据目录存在且当前进程有读权限；容量不可读时按未检查成功处理。");
        }
    }

    /** 审计链：哈希不符必须为 0（有人动过账）；序号洞如实报——那是历史遗留的序号洞，按设计不算坏 */
    private OpsCheckupCheckVo checkAuditChain() {
        long t = System.currentTimeMillis();
        try {
            List<Map<String, Object>> problems = audit.verify(2000);
            long tampered = problems.stream().filter(p -> String.valueOf(p.get("problem")).startsWith("内容被改写")).count();
            long others = problems.size() - tampered;
            String level = tampered > 0 ? "fail" : "ok";
            String detail = tampered > 0
                    ? "哈希链被改写 " + tampered + " 处——审计记录被人为改动，必须立即追责排查"
                    : "抽验 2000 行无内容改写" + (others > 0 ? "；另有 " + others + " 处历史序号洞（修复前遗留，按设计如实报，非新问题）" : "");
            return new OpsCheckupCheckVo("audit", GROUP_SECURITY, "审计链完整性", level,
                detail,
                    System.currentTimeMillis() - t,
                    "发现内容被改写先冻结写入、导出 CSV 留证，再按审计事件定位操作人；序号洞先确认是否修复前遗留。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("audit", GROUP_SECURITY, "审计链完整性", "fail",
                    "校验跑不起来：" + e.getMessage(), System.currentTimeMillis() - t,
                    "审计链校验失败本身就要处理：先确认审计表可读、副本配置正确，再重跑校验。");
        }
    }

    /** 问答链路底线：一个启用的供应商都没有，平台就答不了问题 */
    private OpsCheckupCheckVo checkProviders() {
        long t = System.currentTimeMillis();
        try {
            Map<String, Object> row = jdbc.queryForMap(
                    "select count(*) enabled_count, " +
                    "sum(case when api_key is null or api_key = '' then 1 else 0 end) no_key " +
                    "from c_ai_provider where enabled = 1");
            long enabled = ((Number) row.get("enabled_count")).longValue();
            long noKey = row.get("no_key") == null ? 0 : ((Number) row.get("no_key")).longValue();
            if (enabled == 0) {
                return new OpsCheckupCheckVo("providers", GROUP_CHAIN, "模型供应商", "fail",
                        "没有启用的供应商——问答链路整体不可用", System.currentTimeMillis() - t,
                        "至少启用一家有 Key 的供应商，否则问答整体不可用。");
            }
            String level = noKey > 0 ? "warn" : "ok";
            return new OpsCheckupCheckVo("providers", GROUP_CHAIN, "模型供应商", level,
                    "启用 " + enabled + " 家" + (noKey > 0 ? "，其中 " + noKey + " 家未配 API Key（调用会失败）" : "，均配了凭据"),
                    System.currentTimeMillis() - t,
                    noKey > 0 ? "缺 Key 的供应商一调用就失败：补凭据或先停用，别让默认模型指向它。" : "无需处理。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("providers", GROUP_CHAIN, "模型供应商", "warn",
                    "检查失败：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先确认 c_ai_provider 可读；检查失败不等于供应商不可用，但不要当成正常。");
        }
    }

    /** 登录安全态势：当前处于锁定态的账号（有人连撞密码，或真有人忘了密码） */
    private OpsCheckupCheckVo checkLockedAccounts() {
        long t = System.currentTimeMillis();
        try {
            String tenant = TenantContext.current();
            String sql = "select count(*) from c_ai_user where locked_until is not null and locked_until > now()";
            Integer locked = (tenant == null || tenant.isBlank())
                    ? jdbc.queryForObject(sql, Integer.class)
                    : jdbc.queryForObject(sql + " and tenant_id = ?", Integer.class, tenant);
            int n = locked == null ? 0 : locked;
            return new OpsCheckupCheckVo("login", GROUP_SECURITY, "登录安全态势", n > 0 ? "warn" : "ok",
                    n > 0 ? n + " 个账号处于登录锁定态（连续失败触发；管理员重置密码即解锁）" : "无锁定中的账号",
                    System.currentTimeMillis() - t,
                    "锁定数突然升高先看是不是同一 IP 在撞库；确认是本人忘记密码就走「重置密码」。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("login", GROUP_SECURITY, "登录安全态势", "warn",
                    "检查失败：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先确认成员表可读；检查失败不能当成「没有锁定账号」。");
        }
    }

    /**
     * 工具装配对账：登记名与实现是否逐字对上、档位名单覆盖的那几把沙盒工具有没有漏进组管理。
     * <p>为什么值得单列一项：这两件事坏起来都是静默的——少一行登记时清单页与审批判据都问不到那把工具，
     * 漏一个组时「档位收紧」退化成「模型看得见、调了被拒」，白烧一步预算而屏幕上没有异常。
     * 这两道本各有启动期 ERROR 日志与每轮双跑比对兜着，这里给的是<b>不用翻日志</b>的那个出口。
     * <p>没有常驻实例时只核登记面并如实说出来：巡检不该为了看一眼就建一条会话实例。
     */
    private OpsCheckupCheckVo checkToolAssembly() {
        long t = System.currentTimeMillis();
        try {
            Map<String, String> gaps = toolRegistry.declarationGaps();
            if (!gaps.isEmpty()) {
                return new OpsCheckupCheckVo("tools", GROUP_CHAIN, "工具装配对账", "fail",
                        "登记名与实现不一致：" + String.join("；", gaps.values()), System.currentTimeMillis() - t,
                        "按清单修 ToolRegistry 的登记名或实现名，两者必须逐字对上。");
            }
            List<String> ungrouped = new ArrayList<>();
            int instances = 0;
            for (var toolkit : frameworkSessions.liveToolkits()) {
                instances++;
                for (String name : WenquAgentxTools.frameworkSurfaceToolNames()) {
                    if (toolkit.getTool(name) != null && toolkit.getToolGroup(name) == null
                            && !ungrouped.contains(name)) { ungrouped.add(name); }
                }
            }
            if (!ungrouped.isEmpty()) {
                return new OpsCheckupCheckVo("tools", GROUP_CHAIN, "工具装配对账", "warn",
                        "这几把沙盒/记忆工具没在档位名单的组管理里（模型一直看得到，档位拦不住）："
                                + String.join("、", ungrouped), System.currentTimeMillis() - t,
                        "把这些工具补进档位名单的组管理；否则模型看得见、档位拦不住。");
            }
            return new OpsCheckupCheckVo("tools", GROUP_CHAIN, "工具装配对账", "ok",
                    instances > 0 ? "登记与实现逐字对上；本进程 " + instances
                            + " 条常驻会话的沙盒与记忆工具都已进档位名单"
                            : "登记与实现逐字对上（本进程暂无常驻会话实例，未核对运行中的工具表）",
                    System.currentTimeMillis() - t,
                    "无需处理；出现不一致时按详情里的清单修登记或档位名单。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("tools", GROUP_CHAIN, "工具装配对账", "warn",
                    "检查失败：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先确认工具注册表可读；检查失败不等于装配正确。");
        }
    }

    /**
     * 长任务接续态势：进程停过之后，那些「发出去了却没人跑完」的轮有没有被接回来。
     * <p>为什么单列一项：这件事的两种结果都不出现在界面上——接回了，用户只看到答案晚了一点；
     * 没接回，那条问题旁边就永远空着，而用户不知道平台有没有试过。让管理员一眼看到「试了几条、接了几条」
     * 是这一项的全部意义。
     */
    private OpsCheckupCheckVo checkTurnResume() {
        long t = System.currentTimeMillis();
        try {
            var sweep = orphanTurns.lastSweep();
            if (sweep.at().isBlank()) {
                return new OpsCheckupCheckVo("resume", GROUP_CHAIN, "长任务接续", "ok",
                        "这一轮还没扫过（服务起来后立即跑首轮，之后按「长任务接续间隔」）", System.currentTimeMillis() - t,
                        "无需处理；等首轮扫描跑完后这里会给出「发现几条、收口几条」。");
            }
            if (sweep.found() == 0) {
                return new OpsCheckupCheckVo("resume", GROUP_CHAIN, "长任务接续", "ok",
                        "没有没答完的轮（最近一次扫描 " + sweep.at() + "）", System.currentTimeMillis() - t,
                        "无需处理。");
            }
            String line = "最近一次扫描发现 " + sweep.found() + " 条没人答完的轮，已按中断收口 "
                    + sweep.taken() + " 条";
            if (sweep.taken() < sweep.found() || !sweep.error().isBlank()) {
                return new OpsCheckupCheckVo("resume", GROUP_CHAIN, "长任务接续", "warn",
                        line + "；接不上的原因：" + sweep.error(), System.currentTimeMillis() - t,
                        "看 error 原因；接续只收口不重跑，不会替用户多算一遍。");
            }
            return new OpsCheckupCheckVo("resume", GROUP_CHAIN, "长任务接续", "ok", line, System.currentTimeMillis() - t,
                    "无需处理。");
        } catch (Exception e) {
            return new OpsCheckupCheckVo("resume", GROUP_CHAIN, "长任务接续", "warn",
                    "检查失败：" + e.getMessage(), System.currentTimeMillis() - t,
                    "先确认接续扫描状态可读；检查失败不等于没有孤儿轮。");
        }
    }

    private static String gb(long bytes) {
        return String.format("%.1f GB", bytes / 1073741824.0);
    }
}
