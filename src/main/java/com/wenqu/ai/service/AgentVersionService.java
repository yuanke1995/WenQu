package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.AgentVersionMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentVersion;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体配置版本管理（从 {@link AgentService} 抽出）：每次保存落一版快照，可看字段级 diff、可回滚。
 *
 * <p>口径对齐工作流版本：回滚 = 把历史配置「再存一版」（历史不被改写，回滚动作本身也可再回滚）。
 *
 * <p>为什么单独一个类：版本白名单（{@link #VERSION_FIELDS}）是「什么改动值得回滚」的唯一判据——
 * 少登记一个字段，该字段的改动既不进快照也无法回滚；多登记一个系统字段，回滚会顺带改动它。
 * 这条白名单必须与快照、diff、回滚、门禁四处同时成立，集中一处才守得住。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentVersionService {

    /**
     * 配置快照字段白名单（有序：字段 → 中文名），只快照「调优内容」——改动才产生新版本的字段。
     * <p>刻意不含 {@code isDefault}（全局下拉预选，非调优）、
     * {@code isBuiltin}（系统标记）——这些不是"改砸了要回滚"的对象，回滚也不该顺带改动它们。
     * 新增可调优字段时记得在此登记（否则该字段的改动不进快照、也无法回滚）。
     */
    public static final Map<String, String> VERSION_FIELDS;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("name", "名称");
        m.put("icon", "图标");
        m.put("description", "描述");
        m.put("systemPrompt", "系统提示词");
        m.put("knowledgeScope", "文档范围");
        m.put("knowledgeBaseIds", "关联知识库");
        m.put("knowledgeTags", "检索标签收窄");
        m.put("knowledgeFilter", "检索文档条件");
        m.put("knowledgeDisabled", "不使用知识库");
        m.put("toolKnowledge", "知识库检索");
        m.put("toolBuiltin", "向用户提问");
        m.put("toolSkill", "技能 Skills");
        m.put("toolArtifact", "产物交付");
        m.put("toolMcp", "MCP 外部工具");
        m.put("toolBrowser", "浏览器操作");
        m.put("toolWebsearch", "联网搜索");
        m.put("toolHttp", "HTTP 工具");
        m.put("httpTools", "HTTP 工具集");
        m.put("toolWorkflow", "工作流工具");
        m.put("workflowTools", "工作流工具集");
        m.put("callbackUrl", "轮终回调地址");
        m.put("memoryMode", "记忆域");
        m.put("toolApprovalMode", "工具审批模式");
        m.put("permissionPreset", "权限档位");
        m.put("toolDeny", "工具黑名单");
        m.put("maxToolSteps", "工具步数上限");
        m.put("skills", "技能范围");
        m.put("mcps", "MCP 范围");
        m.put("builtinTools", "内置工具范围");
        m.put("isSubagent", "用途（主/子智能体）");
        m.put("subAgentIds", "可委派的子智能体");
        m.put("queryParams", "检索开关覆盖（是否重排）");
        VERSION_FIELDS = Collections.unmodifiableMap(m);
    }

    private final AgentVersionMapper versionMapper;
    private final AgentBindingService agentBindingService;
    private final HttpToolService httpToolService;

    /** 需要 AgentService 提供的动作（读行、应用配置、脱敏、归属校验）。 */
    public interface Host {
        Agent agentById(String id);

        /** 把一份配置应用到智能体行（含校验与落库）。 */
        void applyConfig(String agentId, Map<String, Object> cfg, boolean builtin);

        /** 归属校验（不可管理时抛）。 */
        void ensureManageable(Agent a);

        /** 出参脱敏（HTTP 工具密文不出服务层）。 */
        void maskHttpTools(Agent a);
    }

    /**
     * 版本列表（新→旧）：每版带 config、changes（与上一版的字段级差异）、
     * current（是否最新版记录）、identical（内容是否与当前配置一致，回滚过去等于没变）。
     */
    public List<Map<String, Object>> listVersions(Host host, String id) {
        Agent agent = host.agentById(id);
        if (agent == null) throw new BizException(404, "智能体不存在");
        List<AgentVersion> rows = versionMapper.selectList(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, id)
                .orderByDesc(AgentVersion::getVersion));
        Map<String, Object> currentCfg = configOf(agent);
        maskCfgHttpTools(currentCfg);   // 与下方展示快照同一脱敏，否则 identical 比较恒不等
        int latest = rows.isEmpty() ? 0 : rows.get(0).getVersion();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            AgentVersion v = rows.get(i);
            Map<String, Object> cfg = parseConfig(v.getConfig());
            maskCfgHttpTools(cfg);
            Map<String, Object> prev = i + 1 < rows.size() ? parseConfig(rows.get(i + 1).getConfig()) : null;
            maskCfgHttpTools(prev);   // 两侧同脱敏，否则 diff 恒把 httpTools 记成变更
            out.add(versionRow(v, cfg, prev, latest, currentCfg));
        }
        return out;
    }

    private Map<String, Object> versionRow(AgentVersion v, Map<String, Object> cfg, Map<String, Object> prev,
                                           int latest, Map<String, Object> currentCfg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", v.getVersion());
        m.put("reason", v.getReason());
        m.put("operator", v.getOperator());
        m.put("createTime", v.getCreateTime() == null ? null : v.getCreateTime().toString());
        m.put("config", cfg);
        m.put("changes", diffConfig(prev, cfg));
        // 「当前版本」= 最新一条版本记录（配置只经 create/update/rollback 写入，每次写入都落版，
        // 故最新版即当前配置）。**不能按"内容与现状一致"判**：回滚到 v1 后 v1 与新版内容相同，
        // 会把两版同时标成「当前」。
        m.put("current", v.getVersion() == latest);
        // 内容与现状一致（回滚过去等于没变）——前端据此收敛"回滚到此版本"按钮，避免点了没反应
        m.put("identical", diffConfig(cfg, currentCfg).isEmpty());
        return m;
    }

    /** 回滚到指定历史版本：把该版配置重新应用并落一版新快照，返回新版本号。 */
    public Map<String, Object> rollback(Host host, String id, int targetVersion) {
        Agent agent = host.agentById(id);
        if (agent == null) throw new BizException(404, "智能体不存在");
        host.ensureManageable(agent);
        AgentVersion target = versionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, id)
                .eq(AgentVersion::getVersion, targetVersion));
        if (target == null) throw new BizException(404, "版本 v" + targetVersion + " 不存在");
        host.applyConfig(id, parseConfig(target.getConfig()), Integer.valueOf(1).equals(agent.getIsBuiltin()));
        Agent updated = host.agentById(id);
        if (updated != null) agentBindingService.syncFromAgent(updated);
        // 版本记录 best-effort：配置已应用，快照写失败不应把回滚报成失败（否则用户以为没回滚、实际已回滚）
        recordVersion(id, snapshotJson(updated), "回滚自 v" + targetVersion);
        host.maskHttpTools(updated);
        log.info("[AGENT] 回滚智能体 {}（{}）至 v{} → 新版本 uid={}",
                id, updated == null ? "" : updated.getName(), targetVersion, RequestUser.uid());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", id);
        r.put("appliedVersion", targetVersion);
        r.put("agent", updated);
        return r;
    }

    /** 落一版快照（best-effort：版本记录失败不影响本次保存本身）。 */
    public void snapshot(Agent a, String reason) {
        recordVersion(a.getId(), snapshotJson(a), reason);
    }

    /** 落一版快照（best-effort）：快照属审计辅助，任何失败只告警，不拖垮调用方的主流程。 */
    void recordVersion(String agentId, String json, String reason) {
        try {
            insertVersion(agentId, json, reason);
        } catch (Exception e) {
            log.warn("[AGENT] 版本快照写入失败（不影响主流程）id={} reason={}: {}",
                    agentId, reason, e.getMessage());
        }
    }

    /** 插入版本行：内容与最新一版相同则跳过（避免重复保存刷版本）；插入后按保留份数裁剪。 */
    private void insertVersion(String agentId, String json, String reason) {
        AgentVersion latest = latestVersion(agentId);
        if (latest != null && json != null && json.equals(latest.getConfig())) return;
        AgentVersion row = new AgentVersion();
        row.setAgentId(agentId);
        row.setVersion(latest == null ? 1 : latest.getVersion() + 1);
        row.setConfig(json);
        row.setOperator(RequestUser.uid());
        row.setReason(reason);
        row.setCreateTime(LocalDateTime.now());
        versionMapper.insert(row);
        trimVersions(agentId);
    }

    private AgentVersion latestVersion(String agentId) {
        return versionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agentId)
                .orderByDesc(AgentVersion::getVersion)
                .last("LIMIT 1"));
    }

    /** 只保留最近 N 份（平台固定）。 */
    private void trimVersions(String agentId) {
        int keep = Math.max(1, ConfigDefaults.AGENT_VERSION_KEEP);
        List<AgentVersion> rows = versionMapper.selectList(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agentId)
                .orderByDesc(AgentVersion::getVersion));
        for (int i = keep; i < rows.size(); i++) {
            versionMapper.deleteById(rows.get(i).getId());
        }
    }

    /** 智能体行 → 快照串（只取白名单字段；显式写出 null，否则"改回空"这一变更在 diff 里看不见）。 */
    String snapshotJson(Agent a) {
        if (a == null) return null;
        JSONObject all = (JSONObject) JSON.toJSON(a);
        JSONObject o = new JSONObject();
        for (String f : VERSION_FIELDS.keySet()) o.put(f, all.get(f));
        return o.toJSONString(JSONWriter.Feature.WriteMapNullValue);
    }

    /** 智能体行 → 快照对象（与 snapshotJson 同源，供列表比对当前态）。 */
    Map<String, Object> configOf(Agent a) {
        return parseConfig(snapshotJson(a));
    }

    /** 版本快照展示的脱敏（config 里的 httpTools 是 JSON 字符串；与实体出参同一口径）。 */
    void maskCfgHttpTools(Map<String, Object> cfg) {
        if (cfg == null || cfg.get("httpTools") == null) return;
        Object v = cfg.get("httpTools");
        String s = v instanceof String str ? str : JSON.toJSONString(v);
        cfg.put("httpTools", httpToolService.mask(s));
    }

    Map<String, Object> parseConfig(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            JSONObject o = JSON.parseObject(json);
            return new LinkedHashMap<>(o);
        } catch (Exception e) {
            log.warn("[AGENT] 版本快照解析失败: {}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /** 字段级 diff：逐字段比较（按 VERSION_FIELDS 顺序），返回 [{field,label,from,to}]，空 = 无差异。 */
    List<Map<String, Object>> diffConfig(Map<String, Object> from, Map<String, Object> to) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String> e : VERSION_FIELDS.entrySet()) {
            String f = e.getKey();
            String a = AgentCodecs.norm(from == null ? null : from.get(f));
            String b = AgentCodecs.norm(to == null ? null : to.get(f));
            if (a.equals(b)) continue;
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("field", f);
            c.put("label", e.getValue());
            c.put("from", a);
            c.put("to", b);
            out.add(c);
        }
        return out;
    }

    /**
     * 当前版本号（保存即 +1 的计数口径）：评测运行快照与「有变更未评测」门禁判据的读数出口。
     * <p>刻意用<b>条数</b>而不是最新行的 version：裁剪掉旧版本后 version 会跳号，
     * 而「有变更未评测」比的是保存次数，跳号会让门禁误判。
     */
    public int currentVersionNumber(String agentId) {
        Long n = versionMapper.selectCount(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agentId));
        return n == null ? 0 : n.intValue();
    }

    /** 最新快照的 version 号（没有快照返回 null）。 */
    public Integer currentRevision(String agentId) {
        AgentVersion latest = latestVersion(agentId);
        return latest == null ? null : latest.getVersion();
    }
}
