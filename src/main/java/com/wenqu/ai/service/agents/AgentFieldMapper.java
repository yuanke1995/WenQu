package com.wenqu.ai.service.agents;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.service.workflowtool.WorkflowToolService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 智能体请求体 → 实体/列 的映射（从 {@link AgentService} 抽出的写入口）。
 *
 * <p>两条硬约束决定了它必须集中一处：
 * <ol>
 *   <li><b>显式 set 而不是 updateById</b>：MyBatis-Plus 默认 NOT_NULL 策略会跳过 null 列，
 *       于是「清空描述」「能力改回跟随全局」「知识库范围改回全部」都会静默不生效。</li>
 *   <li><b>三态与空串各有语义</b>：{@code null}=跟随全局、{@code ""}=显式一个都不用、
 *       {@code "a,b"}=仅这些；把空串归一成 null 会把「不使用」变成「跟随」。</li>
 * </ol>
 *
 * <p>拆出来的理由：每个字段的取值口径（三态/步数/黑名单/检索条件）都不同，写入口是「配错了
 * 界面上看不出来」的高发区，集中一处才能逐条对齐。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentFieldMapper {

    /** 检索文档条件可接受的类型（与文档解析器支持的扩展名一致） */
    private static final Set<String> KNOWLEDGE_FILTER_TYPES = Set.of(
            "pdf", "docx", "xlsx", "ppt", "pptx", "url", "html", "htm", "txt", "md", "markdown", "csv");

    private final AgentMapper mapper;
    private final HttpToolService httpToolService;
    private final WorkflowToolService workflowToolService;
    private final ToolRegistry toolRegistry;
    /** 凭据加密（回调密钥与 HTTP 工具同一套 JWE 口径） */
    private final ConfigCryptoService cryptoService;

    /** 请求体 → 实体（仅覆盖 body 中出现的字段，其余保持原值）。 */
    public Agent toEntity(Map<String, Object> body, Agent a) {
        if (body == null){ return a; }
        applyIdentity(body, a);
        applyKnowledge(body, a);
        applyTools(body, a);
        applyHttpAndCallback(body, a);
        applyPolicy(body, a);
        applyScopes(body, a);
        return a;
    }

    private void applyIdentity(Map<String, Object> body, Agent a) {
        if (body.containsKey("name")) {
            String name = body.get("name") == null ? null : String.valueOf(body.get("name")).trim();
            if (!StringUtils.hasText(name)){ throw new BizException("智能体名称不能为空"); }
            if (name.length() > 200){ name = name.substring(0, 200); }
            a.setName(name);
        }
        if (body.containsKey("description")){ a.setDescription(asText(body.get("description"), 500)); }
        // 图标：'wenqu'=问渠品牌标 / emoji 字符；空串归一为 null（= 默认展示，前端按内置标记兜底品牌标）。
        // 品牌标为内置「问渠」专属：非内置智能体（含新建）不可使用，直接拒绝（fail-loud）
        if (body.containsKey("icon")) {
            String icon = asText(body.get("icon"), 32);
            if ("wenqu".equals(icon) && !Integer.valueOf(1).equals(a.getIsBuiltin())) {
                throw new BizException("问渠品牌标为内置「问渠」专属，其它智能体不可使用");
            }
            a.setIcon(icon);
        }
        if (body.containsKey("systemPrompt")){ a.setSystemPrompt(asText(body.get("systemPrompt"), 60000)); }
    }

    private void applyKnowledge(Map<String, Object> body, Agent a) {
        if (body.containsKey("knowledgeScope")){ a.setKnowledgeScope(asText(body.get("knowledgeScope"), 2000)); }
        if (body.containsKey("knowledgeBaseIds")){ a.setKnowledgeBaseIds(asText(body.get("knowledgeBaseIds"), 1000)); }
        // 检索标签收窄：逗号分隔文档标签，检索只收命中其一的文档（空=不过滤）
        if (body.containsKey("knowledgeTags")){ a.setKnowledgeTags(asText(body.get("knowledgeTags"), 500)); }
        // 检索文档条件（类型/最近更新）：JSON 白名单校验后落库；空串=不限制
        if (body.containsKey("knowledgeFilter")) {
            a.setKnowledgeFilter(normalizeKnowledgeFilter(body.get("knowledgeFilter")));
        }
        // 「不使用知识库」：纯角色智能体（法律顾问/写作助手等）——1=跳过检索链路；null 视为 0
        if (body.containsKey("knowledgeDisabled")){ a.setKnowledgeDisabled(toTri(body.get("knowledgeDisabled"))); }
    }

    /** 工具开关（知识库/提问/技能/产物/MCP）：五态三值，缺省=跟随全局。 */
    private void applyTools(Map<String, Object> body, Agent a) {
        if (body.containsKey("toolKnowledge")){ a.setToolKnowledge(toTri(body.get("toolKnowledge"))); }
        if (body.containsKey("toolBuiltin")){ a.setToolBuiltin(toTri(body.get("toolBuiltin"))); }
        if (body.containsKey("toolSkill")){ a.setToolSkill(toTri(body.get("toolSkill"))); }
        if (body.containsKey("toolArtifact")){ a.setToolArtifact(toTri(body.get("toolArtifact"))); }
        if (body.containsKey("toolMcp")){ a.setToolMcp(toTri(body.get("toolMcp"))); }
        applyWebTools(body, a);
    }

    /** 联网类工具开关 + 工具集内容（HTTP 工具集先于黑名单校验，后者要认识新配置里的动态工具名）。 */
    private void applyWebTools(Map<String, Object> body, Agent a) {
        if (body.containsKey("toolBrowser")){ a.setToolBrowser(toTri(body.get("toolBrowser"))); }
        if (body.containsKey("toolWebsearch")){ a.setToolWebsearch(toTri(body.get("toolWebsearch"))); }
        if (body.containsKey("toolHttp")){ a.setToolHttp(toTri(body.get("toolHttp"))); }
        if (body.containsKey("httpTools")) {
            a.setHttpTools(httpToolService.normalizeFromSave(body.get("httpTools"), a.getHttpTools()));
        }
    }

    private void applyHttpAndCallback(Map<String, Object> body, Agent a) {
        applyCallback(body, a);
        applyMemory(body, a);
        applyWorkflowTools(body, a);
    }

    /** 轮终回调（v2 对外能力第二批）：URL 保存期过 scheme+SSRF 校验（fail-loud）；
     * 密钥留空=沿用旧密文（前端掩码回显），非空=新明文 JWE 加密——与 HTTP 工具凭据同一口径。 */
    private void applyCallback(Map<String, Object> body, Agent a) {
        if (body.containsKey("callbackUrl")) {
            String u = asText(body.get("callbackUrl"), 512);
            if (u != null && !u.isBlank()){ com.wenqu.ai.util.OutboundWebhook.assertUrl(u); }
            a.setCallbackUrl(u == null || u.isBlank() ? null : u.trim());
        }
        if (body.containsKey("callbackSecret")) {
            String s = body.get("callbackSecret") == null ? null : String.valueOf(body.get("callbackSecret"));
            if (s != null && !s.isBlank()){ a.setCallbackSecret(cryptoService.encrypt(s.trim())); }
        }
    }

    /** 记忆域三态：NULL/0=跟随全局 1=专属 2=叠加。不用 toTri（非零归一成 1 会把叠加压成专属），
     * 认不得的值直接拒——静默归 null 会让「配了叠加」变成「其实跟着全局」，配置页看不出漂移。 */
    private void applyMemory(Map<String, Object> body, Agent a) {
        if (!body.containsKey("memoryMode")){ return; }
        Integer m = toIntOrNull(body.get("memoryMode"));
        if (m != null && m != 0 && m != 1 && m != 2) {
            throw new BizException("记忆域取值无法识别：" + m
                    + "（可选 0=跟随全局 / 1=专属 / 2=叠加，留空=跟随全局）");
        }
        a.setMemoryMode(m == null || m == 0 ? null : m);
    }

    /** 工作流工具 + 目标模式（工作流工具集先于黑名单校验）。 */
    private void applyWorkflowTools(Map<String, Object> body, Agent a) {
        if (body.containsKey("toolWorkflow")){ a.setToolWorkflow(toTri(body.get("toolWorkflow"))); }
        if (body.containsKey("workflowTools")) {
            a.setWorkflowTools(workflowToolService.normalizeFromSave(body.get("workflowTools")));
        }
        // 目标模式（资源级三态）：与任务态投影/候选要求工具同源判据，改它要重建常驻实例
        if (body.containsKey("goalEnabled")){ a.setGoalEnabled(toTri(body.get("goalEnabled"))); }
    }

    private void applyPolicy(Map<String, Object> body, Agent a) {
        applyApprovalAndPreset(body, a);
        if (body.containsKey("toolDeny")){ a.setToolDeny(normalizeToolDeny(body, a)); }
        // 单轮工具步数上限（NULL=继承全局；0=不限制；N=上限。负数归一 null）
        // 注意：不能用 toTri——它是三态解析器（任何非零数字都归一成 1），会把 15 存成 1，
        // 等于把"上限 15 步"变成"只准 1 步"，用工具的智能体直接被卡死
        if (body.containsKey("maxToolSteps")) {
            Integer steps = toIntOrNull(body.get("maxToolSteps"));
            a.setMaxToolSteps(steps != null && steps < 0 ? null : steps);
        }
    }

    /** 审批模式与权限档位：认不出的值一律拒（静默归 null 等于把「写错了的全自主」变成「其实没设」）。 */
    private void applyApprovalAndPreset(Map<String, Object> body, Agent a) {
        // 工具执行审批三态（auto/ask/off；null/空=跟随权限档位的建议值）
        // auto 必须原样落库：null 的含义是「跟随档位」，常规档的建议值又是 ask，把 auto 归一成 null
        // 会让「自动执行」保存后回显成「执行前确认」，且实际仍然逐次弹卡。
        if (body.containsKey("toolApprovalMode")) {
            String m = body.get("toolApprovalMode") == null
                    ? null : String.valueOf(body.get("toolApprovalMode")).trim();
            a.setToolApprovalMode("auto".equals(m) || "ask".equals(m) || "off".equals(m) ? m : null);
        }
        if (!body.containsKey("permissionPreset")){ return; }
        String rawPreset = body.get("permissionPreset") == null
                ? null : String.valueOf(body.get("permissionPreset")).trim();
        if (rawPreset == null || rawPreset.isEmpty()) {
            a.setPermissionPreset(null);
            return;
        }
        com.wenqu.ai.agent.permission.PermissionPreset p =
                com.wenqu.ai.agent.permission.PermissionPreset.fromCode(rawPreset);
        if (p == null) {
            throw new BizException("权限档位无法识别：" + rawPreset
                    + "（可选 research / standard / autonomous，留空=跟随平台默认档）");
        }
        a.setPermissionPreset(p.code());
    }

    /**
     * 工具黑名单：逐个核对名字。存一个拼错的名字不会报错、只会静默不生效——
     * 「我明明禁了 webSearch，它怎么还在被调用」这种问题从界面上完全看不出来，所以在写入口就拒。
     * <p>但只有静态声明的工具核对得了：MCP 工具名由外部 server 自定，离线无从核对；而运行时
     * {@code ExecutionPolicy#denies} 本来就两种写法都认（挂载名与 server 裸名）。所以认不出的名字
     * 只在这个智能体<b>根本不挂 MCP 族</b>、且不是库里已有的旧值时判为拼错。
     */
    private String normalizeToolDeny(Map<String, Object> body, Agent a) {
        Object rawDeny = body.get("toolDeny");
        String text = rawDeny == null ? null : String.valueOf(rawDeny).trim();
        if (text == null || text.isEmpty()){ return null; }
        DenyContext ctx = new DenyContext(a);
        List<String> names = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String part : text.split(",")) {
            String n = part.trim();
            if (n.isEmpty()){ continue; }
            if (names.contains(n)){ continue; }// 重复项去重，不报错（同一条禁两次没有第二种语义）// 重复项去重，不报错（同一条禁两次没有第二种语义）
            if (!ctx.known(n)){ unknown.add(n); }
            names.add(n);
        }
        if (!unknown.isEmpty()) {
            throw new BizException("工具黑名单里有平台不认识的名字："
                    + String.join("、", unknown)
                    + "（工具名以配置页下拉为准；外部 MCP 工具可直接按名填写，需先启用「MCP 外部工具」）");
        }
        return names.isEmpty() ? null : String.join(",", names);
    }

    /** 黑名单校验上下文：库里旧值、是否可能挂 MCP 族、动态工具名集合，一次算好供逐名判定。 */
    private final class DenyContext {
        private final Set<String> before = new LinkedHashSet<>();
        private final Set<String> httpOps;
        private final Set<String> workflowOps;
        private final boolean mcpFamilyPossible;

        private DenyContext(Agent a) {
            // toolMcp 三态：0=不挂 MCP 族；1=按 mcps 指定挂；null=跟随全局（可能挂）
            this.mcpFamilyPossible = a.getToolMcp() == null || a.getToolMcp() != 0;
            // 此刻尚未被本次覆盖，仍是库里的旧值（新建为 null）
            if (a.getToolDeny() != null) {
                for (String s : a.getToolDeny().split(",")) {
                    if (!s.isBlank()){ before.add(s.trim()); }
                }
            }
            this.httpOps = new LinkedHashSet<>(httpToolService.opNames(a.getHttpTools()));
            this.workflowOps = new LinkedHashSet<>(workflowToolService.opNames(a.getWorkflowTools()));
        }

        /** 静态工具表、MCP 裸名、HTTP/工作流动态工具名、库里旧值——任一认识即放行。 */
        private boolean known(String name) {
            if (!toolRegistry.find(name).isEmpty()){ return true; }
            if (com.wenqu.ai.agent.tool.ToolFamily.looksLikeMcpTool(name)){ return true; }
            if (httpOps.contains(name) || workflowOps.contains(name)){ return true; }
            if (mcpFamilyPossible){ return true; }
            return before.contains(name);
        }
    }

    private void applyScopes(Map<String, Object> body, Agent a) {
        // 具体项范围（技能 / MCP Server / 内置工具）：null=跟随全局、空串=不使用、逗号串=仅这些
        if (body.containsKey("skills")){ a.setSkills(toScopeText(body.get("skills"), 1000)); }
        if (body.containsKey("mcps")){ a.setMcps(toScopeText(body.get("mcps"), 1000)); }
        if (body.containsKey("builtinTools")){ a.setBuiltinTools(toScopeText(body.get("builtinTools"), 500)); }
        applyFlags(body, a);
    }

    /** 用途/委派/默认/停用/检索覆盖：全是二态或文本列。 */
    private void applyFlags(Map<String, Object> body, Agent a) {
        if (body.containsKey("isSubagent")){ a.setIsSubagent(toTri(body.get("isSubagent"))); }
        // 委派列表为空串/空时归一为 null（= 不设限，派遣全部可读助手）
        if (body.containsKey("subAgentIds")){ a.setSubAgentIds(asText(body.get("subAgentIds"), 1000)); }
        if (body.containsKey("isDefault")){ a.setIsDefault(toTri(body.get("isDefault"))); }
        // 停用开关是二态：null/缺省归一为启用（不沿用 toTri 的「null=继承」语义）
        if (body.containsKey("disabled")) {
            a.setDisabled(Integer.valueOf(1).equals(toTri(body.get("disabled"))) ? 1 : 0);
        }
        if (body.containsKey("queryParams")){ a.setQueryParams(asText(body.get("queryParams"), 2000)); }
    }

    /**
     * 显式 set body 中出现过的字段    /**
     * 显式 set body 中出现过的字段（<b>含 null</b>），只更新这些列。
     * <p><b>不能用 {@code updateById}</b>：MyBatis-Plus 默认更新策略是 NOT_NULL，会跳过 null 列，
     * 于是「清空描述」「把能力改回跟随全局」「知识库范围改回全部文档」这类操作都会静默不生效，
     * 故一律用显式 set。
     */
    public void updateColumns(String id, Map<String, Object> body, Agent a) {
        Map<String, Object> b = body == null ? Map.of() : body;
        LambdaUpdateWrapper<Agent> uw = new LambdaUpdateWrapper<Agent>().eq(Agent::getId, id);
        setTextColumns(uw, b, a);
        setPolicyColumns(uw, b, a);
        setFlagColumns(uw, b, a);
        uw.set(Agent::getUpdateTime, LocalDateTime.now());
        mapper.update(null, uw);
    }

    /** 文本/回调/记忆列。 */
    private static void setTextColumns(LambdaUpdateWrapper<Agent> uw, Map<String, Object> b, Agent a) {
        if (b.containsKey("name")){ uw.set(Agent::getName, a.getName()); }
        if (b.containsKey("icon")){ uw.set(Agent::getIcon, a.getIcon()); }
        if (b.containsKey("description")){ uw.set(Agent::getDescription, a.getDescription()); }
        if (b.containsKey("systemPrompt")){ uw.set(Agent::getSystemPrompt, a.getSystemPrompt()); }
        if (b.containsKey("callbackUrl")){ uw.set(Agent::getCallbackUrl, a.getCallbackUrl()); }
        if (b.containsKey("callbackSecret")){ uw.set(Agent::getCallbackSecret, a.getCallbackSecret()); }
        if (b.containsKey("memoryMode")){ uw.set(Agent::getMemoryMode, a.getMemoryMode()); }
    }

    /** 审批/档位/步数列。 */
    private static void setPolicyColumns(LambdaUpdateWrapper<Agent> uw, Map<String, Object> b, Agent a) {
        if (b.containsKey("toolApprovalMode")){ uw.set(Agent::getToolApprovalMode, a.getToolApprovalMode()); }
        if (b.containsKey("permissionPreset")){ uw.set(Agent::getPermissionPreset, a.getPermissionPreset()); }
        if (b.containsKey("maxToolSteps")){ uw.set(Agent::getMaxToolSteps, a.getMaxToolSteps()); }
    }

    /** 用途/委派/默认/停用/检索覆盖列。 */
    private static void setFlagColumns(LambdaUpdateWrapper<Agent> uw, Map<String, Object> b, Agent a) {
        if (b.containsKey("isSubagent")){ uw.set(Agent::getIsSubagent, a.getIsSubagent()); }
        if (b.containsKey("subAgentIds")){ uw.set(Agent::getSubAgentIds, a.getSubAgentIds()); }
        if (b.containsKey("isDefault")){ uw.set(Agent::getIsDefault, a.getIsDefault()); }
        // 停用开关（二态，null 归一为启用）：是生命周期状态，不进版本快照，回滚不会顺带启用/停用
        if (b.containsKey("disabled")) {
            uw.set(Agent::getDisabled, Integer.valueOf(1).equals(a.getDisabled()) ? 1 : 0);
        }
        // 检索开关覆盖（rerank.enabled；仅显式 false=强制关有语义；可清空：null=跟随）
        if (b.containsKey("queryParams")){ uw.set(Agent::getQueryParams, a.getQueryParams()); }
    }

    // ==================== 取值归一 ====================

    /** 文本字段：去空白、空串归一 null、超长截断。 */
    String asText(Object v, int max) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        return s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * 「具体项范围」字段解析：null → null（跟随全局）；空串 → ""（显式一个都不用）；
     * "a,b" → 归一化后的 "a,b"。
     * <p>与 asText 的关键区别：<b>保留空串语义</b>——空串表示"显式不使用"，
     * 若像 asText 那样归一成 null 就变成"跟随全局"，两者含义正好相反。
     */
    String toScopeText(Object v, int max) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return ""; }
        String joined = Arrays.stream(s.split(","))
                .map(String::trim)
                .filter(x -> !x.isEmpty())
                .distinct()
                .collect(Collectors.joining(","));
        if (joined.isEmpty()){ return ""; }
        return joined.length() > max ? joined.substring(0, max) : joined;
    }

    /** 三态解析：true/1 → 1，false/0 → 0，null/其它 → null（继承）。 */
    Integer toTri(Object v) {
        if (v == null){ return null; }
        if (v instanceof Boolean b){ return b ? 1 : 0; }
        if (v instanceof Number n){ return n.intValue() == 0 ? 0 : 1; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        if ("1".equals(s) || "true".equalsIgnoreCase(s)){ return 1; }
        if ("0".equals(s) || "false".equalsIgnoreCase(s)){ return 0; }
        return null;
    }

    /** 整数字段解析（保留任意值，不做 0/1 归一）：null/空/非法 → null。 */
    Integer toIntOrNull(Object v) {
        if (v == null){ return null; }
        if (v instanceof Number n){ return n.intValue(); }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        try {
            return Integer.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 检索文档条件（{@code knowledge_filter}）的保存期归一：只保留白名单键与合法值。
     * <ul>
     *   <li>JSON 非法 / 类型不在白名单 / 天数越界 → 400（不静默丢弃用户提交的条件）；</li>
     *   <li>空数组、空白值、未知键 → 丢弃；归一后为空 → null（= 不限制）。</li>
     * </ul>
     */
    String normalizeKnowledgeFilter(Object v) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        JSONObject in;
        try {
            in = JSON.parseObject(s);
        } catch (Exception e) {
            throw new BizException("检索文档条件不是有效 JSON");
        }
        if (in == null){ return null; }
        LinkedHashSet<String> types = parseFileTypes(in);
        Integer days = parseWithinDays(in);
        Map<String, Object> out = new LinkedHashMap<>();
        if (!types.isEmpty()){ out.put("fileTypes", new ArrayList<>(types)); }
        if (days != null){ out.put("updatedWithinDays", days); }
        return out.isEmpty() ? null : JSON.toJSONString(out);
    }

    /** 文件类型白名单校验（去重、小写；不认识即 400——不静默丢弃用户提交的条件）。 */
    private static LinkedHashSet<String> parseFileTypes(JSONObject in) {
        LinkedHashSet<String> types = new LinkedHashSet<>();
        var arr = in.getJSONArray("fileTypes");
        if (arr == null){ return types; }
        for (int i = 0; i < arr.size(); i++) {
            String t = arr.getString(i);
            if (t == null || t.isBlank()){ continue; }
            t = t.trim().toLowerCase(Locale.ROOT);
            if (!KNOWLEDGE_FILTER_TYPES.contains(t)) {
                throw new BizException("不支持的文档类型：" + t);
            }
            types.add(t);
        }
        return types;
    }

    /** 最近更新天数（1~3650；越界即 400）。 */
    private static Integer parseWithinDays(JSONObject in) {
        Integer days = in.getInteger("updatedWithinDays");
        if (days != null && (days < 1 || days > 3650)) {
            throw new BizException("最近更新天数需在 1~3650 之间");
        }
        return days;
    }
}
