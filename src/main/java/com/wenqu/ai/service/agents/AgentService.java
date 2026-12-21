package com.wenqu.ai.service.agents;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.AgentBindingMapper;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.AgentVersionMapper;
import com.wenqu.ai.mapper.TenantMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentVersion;
import com.wenqu.ai.model.Tenant;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.workflowtool.WorkflowToolService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.agent.AgentAvailableVo;
import com.wenqu.ai.vo.agent.AgentBriefVo;
import com.wenqu.ai.vo.agent.AgentConfigDefaultsVo;
import com.wenqu.ai.vo.agent.AgentRollbackVo;
import com.wenqu.ai.vo.agent.AgentSubAgentVo;
import com.wenqu.ai.vo.agent.AgentVersionVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService.Principal;

/**
 * 智能体配置服务（模型/知识库/工具/提示词）。
 * <p>
 * 一个智能体把「模型 / 系统提示词 / 知识库范围 / 工具开关」打包成命名预设，对话页下拉切换；
 * 选中后该轮问答按智能体覆盖全局配置（未填维度继承全局）。工具开关三态：1=开 0=关 null=继承。
 * <p>
 * 内置「问渠」智能体是系统默认：<b>每个租户一条</b>（启动时按租户维护：多余降级、缺失播种），
 * 该租户内所有登录用户可读可用（{@link #readable} 豁免），仅管理员级可配置、不可删除。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
@org.springframework.core.annotation.Order(1)
public class AgentService implements org.springframework.boot.ApplicationRunner {

    /** 内置「问渠」智能体的固定名称（产品身份的一部分，不可修改） */
    public static final String BUILTIN_NAME = "问渠";

    /**
     * 内置「问渠」智能体的固定图标：问渠品牌标（不可修改）。
     * <p>与 {@link KnowledgeBaseService#ICON_BRAND} 同值但各表各义——一个是智能体头像、一个是知识库图标，
     * 各自单独声明常量，避免改动其中一处意外波及另一处。</p>
     */
    public static final String BUILTIN_ICON = "wenqu";

    /**
     * 内置「问渠」播种时写入的系统提示词。
     * <p>此前播种只写名称/描述/标记，{@code system_prompt} 留空 → 全新环境启动后，
     * 管理员在智能体配置页看到的是空框，且运行时回落 {@code AppProperties.systemPrompt}
     *（yml/env 兜底、不在配置页露出、不可编辑），等于产品自带的主助手没有任何人设。
     * 自 2026-11-15 起这里是<b>随产品固定的身份提示词</b>：内置「问渠」不再允许管理员修改，
     * 启动维护会把存量自定义值归一为本常量。
     */
    public static final String BUILTIN_SYSTEM_PROMPT =
            "你是「问渠」智能体工作台的主助手，负责结合知识库回答用户问题。\n\n"
            + "回答原则：\n"
            + "1. 先查后答：涉及业务知识、文档内容的问题，优先使用知识检索工具，基于检索到的资料回答，并按要求标注引用来源。\n"
            + "2. 不编造：检索结果没有覆盖的，直接说明资料中未提及；不确定的明说不确定，绝不臆造细节。\n"
            + "3. 通用问题（常识、写作、代码等）可直接回答，不必强行检索。\n"
            + "4. 结构清晰：先给结论，再给依据；内容多时用短段落或列表，不用客套话开场。\n"
            + "5. 默认使用简体中文，专业术语首次出现时给出全称。";
    /**
     * 平台保留租户：全平台共享的单行智能体（如「网页操作助手」）存在这里。
     * <p>它不登记进 {@code c_ai_tenant}，普通租户的查询天然带 {@code tenant_id=当前租户}，
     * 永远扫不到这一行；只有 {@link #globalAgent(String)} 显式切到这个租户去取。
     * 这是多租户行级隔离的唯一特例，且只对 {@link #PLATFORM_BROWSER_AGENT_ID} 这一个 id 生效。
     */
    public static final String PLATFORM_TENANT = PlatformAgentLookup.PLATFORM_TENANT;

    /** 平台预置「网页操作助手」的固定 id：全平台唯一一行，各租户看到的是同一份配置 */
    public static final String PLATFORM_BROWSER_AGENT_ID = PlatformAgentLookup.BROWSER_AGENT_ID;

    /** 是否平台共享单行智能体（只认固定 id，其它行一律按租户隔离） */
    public static boolean isPlatformSharedAgent(String id) {
        return PlatformAgentLookup.isShared(id);
    }

    public static boolean isPlatformSharedAgent(Agent a) {
        return a != null && isPlatformSharedAgent(a.getId());
    }

    private final PlatformAgentLookup platformAgentLookup;
    private final AgentMapper mapper;
    private final AgentVersionMapper versionMapper;
    private final TenantMapper tenantMapper;
    private final ConfigService configService;
    private final ResourceVisibilityService resourceVisibilityService;
    private final RoleService roleService;
    /** 工具注册中心：保存工具黑名单时逐个核对名字真存在（认不出直接拒，与权限档位码同口径） */
    private final ToolRegistry toolRegistry;
    /** HTTP 工具集：保存期归一化/凭据加密、回显脱敏（v1 对外能力第一批） */
    private final HttpToolService httpToolService;
    /** 工作流工具集：保存期归一化（v2 对外能力第二批——工作流当工具） */
    private final WorkflowToolService workflowToolService;
    /** 配置加密（JWE）：轮终回调签名密钥落库前加密（v2 对外能力第二批——webhook 出站） */
    private final ConfigCryptoService cryptoService;
    /** 能力绑定门面：双写与切读（c_ai_agent 能力列 → c_ai_agent_binding） */
    private final AgentBindingService agentBindingService;
    /** 配置版本管理（白名单/快照/diff/回滚的唯一出口） */
    private final AgentVersionService versionService;
    /** 请求体 → 实体/列 的字段映射（三态与空串语义的写入口） */
    private final AgentFieldMapper fieldMapper;
    /** 绑定表删除（智能体删除时清孤儿行） */
    private final AgentBindingMapper bindingMapper;

    /**
     * 启动时按租户维护内置「问渠」智能体：多于一个时保留「默认优先、创建最早」的一条，
     * 其余降级为普通智能体（log.warn 留痕）；一个都没有（全新环境/后建租户）时播种最小配置——
     * 各维度全部继承全局，无需任何手工建档。
     * <p><b>为什么必须逐个租户绑定上下文</b>：{@code c_ai_agent} 是行级租户谓词，
     * 未绑定租户时 {@code selectList} 会跨租户摊开（启动任务的既有口径）。不绑定就会看到
     * 别租户已有一条而误判「已存在」，后建租户永远没有默认助手——症状正是这些租户的
     * 用户在对话页下拉里选不到「问渠」。
     * <p>
     * <b>为什么从 @PostConstruct 改成 ApplicationRunner(@Order(1))</b>：本方法会
     * {@code selectList} 整张 {@code c_ai_agent}（MyBatis-Plus 带上实体全部列），
     * 而给该表加列是 {@code SchemaMigrator} 的活——它在 {@code @Order(0)} 的
     * ApplicationRunner 里跑，<b>比 @PostConstruct 晚</b>。列还没补上时这条查询直接
     * SQLSyntaxErrorException（症状：启动日志一行「内置『问渠』维护失败」，且这次启动里
     * 内置智能体的配置没被归一，下次启动才补上）。迁移器是「让后续启动任务能操作新列/新表」
     * 的那一步，本方法就是那个「后续启动任务」。
     */
    @Override
    public void run(org.springframework.boot.ApplicationArguments args) {
        List<String> tenants = new ArrayList<>();
        try {
            for (Tenant t : tenantMapper.selectList(null)){ tenants.add(t.getId()); }
        } catch (Exception e) {
            log.warn("[AGENT] 租户清单读取失败，按 default 维护内置「问渠」: {}", e.getMessage());
        }
        if (tenants.isEmpty()){ tenants.add(TenantContext.DEFAULT_TENANT); }
        for (String tenant : tenants) {
            TenantContext.as(tenant, this::maintainBuiltinAgent);
        }
    }

    public void maintainBuiltinAgent() {
        try {
            List<Agent> builtins = mapper.selectList(new LambdaQueryWrapper<Agent>()
                    .eq(Agent::getIsBuiltin, 1)
                    .orderByDesc(Agent::getIsDefault)
                    .orderByAsc(Agent::getCreateTime)
                    .orderByAsc(Agent::getId));
            if (builtins.size() > 1) {
                Agent keeper = builtins.get(0);
                for (int i = 1; i < builtins.size(); i++) {
                    Agent extra = builtins.get(i);
                    mapper.update(null, new LambdaUpdateWrapper<Agent>()
                            .eq(Agent::getId, extra.getId())
                            .set(Agent::getIsBuiltin, 0)
                            .set(Agent::getUpdateTime, LocalDateTime.now()));
                    log.warn("[AGENT] 内置智能体全局唯一，已将重复行降级为普通智能体: {}（{}）", extra.getName(), extra.getId());
                }
                log.info("[AGENT] 内置「问渠」唯一性维护完成: 保留 {}（{}），降级 {} 条", keeper.getName(), keeper.getId(),
                        builtins.size() - 1);
                return;
            }
            if (builtins.size() == 1) {
                Agent keeper = builtins.get(0);
                LambdaUpdateWrapper<Agent> fix = new LambdaUpdateWrapper<Agent>().eq(Agent::getId, keeper.getId());
                boolean dirty = false;
                // 用途/图标同为身份锁死项（配置页已隐藏、接口层已拒绝改动）：存量环境里若残留历史错值，
                // 在此归一回来——否则库里存着 is_subagent=1 / 非品牌标，界面上已无从纠正
                if (Integer.valueOf(1).equals(keeper.getIsSubagent())) {
                    fix.set(Agent::getIsSubagent, 0);
                    dirty = true;
                    log.warn("[AGENT] 内置「问渠」固定为主智能体，已修正遗留的子智能体标记: {}（{}）", keeper.getName(), keeper.getId());
                }
                if (!BUILTIN_ICON.equals(keeper.getIcon())) {
                    fix.set(Agent::getIcon, BUILTIN_ICON);
                    dirty = true;
                    log.warn("[AGENT] 内置「问渠」固定使用问渠品牌标，已修正遗留图标: {}（{}，原 {}）",
                            keeper.getName(), keeper.getId(), keeper.getIcon());
                }
                // 提示词与外部出口随产品固定：存量环境里若残留历史自定义值，在此归一（接口层已拒绝再次修改）
                if (!BUILTIN_SYSTEM_PROMPT.equals(asText(keeper.getSystemPrompt(), 60000))) {
                    fix.set(Agent::getSystemPrompt, BUILTIN_SYSTEM_PROMPT);
                    dirty = true;
                    log.warn("[AGENT] 内置「问渠」系统提示词随产品固定，已归一: {}（{}）", keeper.getName(), keeper.getId());
                }
                if (AgentCodecs.hasItems(keeper.getHttpTools()) || Integer.valueOf(1).equals(keeper.getToolHttp())) {
                    fix.set(Agent::getHttpTools, null);
                    fix.set(Agent::getToolHttp, 0);
                    dirty = true;
                    log.warn("[AGENT] 内置「问渠」不支持 HTTP 工具，已清空: {}（{}）", keeper.getName(), keeper.getId());
                }
                if (AgentCodecs.hasItems(keeper.getWorkflowTools()) || Integer.valueOf(1)
                    .equals(keeper.getToolWorkflow())) {
                    fix.set(Agent::getWorkflowTools, null);
                    fix.set(Agent::getToolWorkflow, 0);
                    dirty = true;
                    log.warn("[AGENT] 内置「问渠」不支持工作流工具，已清空: {}（{}）", keeper.getName(), keeper.getId());
                }
                if ((keeper.getCallbackUrl() != null && !keeper.getCallbackUrl().isBlank())
                        || (keeper.getCallbackSecret() != null && !keeper.getCallbackSecret().isBlank())) {
                    fix.set(Agent::getCallbackUrl, null);
                    fix.set(Agent::getCallbackSecret, null);
                    dirty = true;
                    log.warn("[AGENT] 内置「问渠」不支持轮终回调，已清空: {}（{}）", keeper.getName(), keeper.getId());
                }
                if (dirty) {
                    fix.set(Agent::getUpdateTime, LocalDateTime.now());
                    mapper.update(null, fix);
                }
                return;
            }
            Agent seed = new Agent();
            seed.setName(BUILTIN_NAME);
            seed.setIcon(BUILTIN_ICON);
            seed.setDescription("系统内置，全员可用");
            seed.setIsBuiltin(1);
            seed.setSystemPrompt(BUILTIN_SYSTEM_PROMPT);
            clearDefault(null); // 播种行尚未落库，无自身可排除
            seed.setIsDefault(1);
            seed.setCreatedBy("system");
            LocalDateTime now = LocalDateTime.now();
            seed.setCreateTime(now);
            seed.setUpdateTime(now);
            mapper.insert(seed);
            log.info("[AGENT] 已播种内置「问渠」系统默认智能体: {}（{}）", seed.getId(), seed.getName());
        } catch (Exception e) {
            log.warn("[AGENT] 内置「问渠」维护失败（不影响启动，下次启动重试）: {}", e.getMessage());
        }
    }

    /** 当前请求者（可见性/可管性判定的输入） */
    private Principal principal() {
        return new Principal(RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    /**
     * 平台预置智能体：启动期播种、由平台维护的内置助手（{@code created_by='system'} 且非内置「问渠」），
     * 如网页操作助手。
     * <p>为什么不复用 {@code isBuiltin=1}：那一格的语义是「全局唯一的产品默认助手」，启动维护会把
     * 多出来的降级。平台预置可以有多个，只是可见性同样要跨过「谁建归谁」——归属人 'system'
     * 不等于任何登录 uid，不在这里开口子，播种出来的行就没有任何人看得到。
     * <p><b>可见性与内置「问渠」相同</b>：平台预置是平台能力（网页操作等），本租户内全员可读可用，
     * 配置仍只由管理员级维护；它依赖的平台级 MCP 服务同样对全员只读露出。
     */
    public static boolean isPlatformPreset(Agent a) {
        return a != null && "system".equals(a.getCreatedBy())
                && !Integer.valueOf(1).equals(a.getIsBuiltin());
    }

    /**
     * 当前用户是否可读取该智能体。归属口径（谁建归谁）：仅创建者可见；
     * 内置「问渠」是系统默认——给每个人用，所有登录用户可读（配置仍只由管理员级维护）。
     * 平台预置助手同样全员可读（见 {@link #isPlatformPreset}）。
     */
    public boolean readable(Agent a) {
        if (a != null && Integer.valueOf(1).equals(a.getIsBuiltin())){ return true; }
        if (isPlatformPreset(a)){ return true; }
        return resourceVisibilityService.canRead(principal(), a == null ? null : a.getCreatedBy());
    }

    /**
     * 当前用户是否可管理该智能体（可配置/设默认/删除；不可删除者由调用方按 isBuiltin 再拦）。
     * <p><b>与 {@link #readable} 的内置豁免对称</b>：内置「问渠」全员可读，<b>管理员级可配置</b>。
     * 新环境播种的内置行 {@code created_by='system'} 永不等于任何登录 uid，通用判定恒为 NONE——
     * 新环境第一个注册的管理员反而改不了自己的内置智能体，故可管理判定在此收口，
     * 与 {@link #readable} 的产品语义对齐。</p>
     */
    public boolean manageable(Agent a) {
        if (a == null){ return false; }
        // 平台共享单行全平台一份，任何租户管理员改了都会影响别人：配置权只留给平台超级管理员
        if (isPlatformSharedAgent(a)){ return RequestUser.superadmin(); }
        if (Integer.valueOf(1).equals(a.getIsBuiltin()) || isPlatformPreset(a)) {
            return roleService.isAdminAny(RequestUser.roles());
        }
        return resourceVisibilityService.canManage(principal(), a.getCreatedBy());
    }

    /** 当前用户是否可管理该智能体（出现在管理端点前先过这道闸） */
    private void ensureManageable(Agent a) {
        if (!manageable(a)) {
            throw new BizException(403, "无权管理该智能体");
        }
    }

    /** 列表（默认智能体在前，其余按创建时间倒序）；出参脱敏（HTTP 工具集的鉴权密文不出服务层） */
    public List<Agent> list() {
        List<Agent> out = new ArrayList<>(mapper.selectList(new LambdaQueryWrapper<Agent>()
                .orderByDesc(Agent::getIsDefault)
                .orderByDesc(Agent::getCreateTime)));
        // 平台共享行在保留租户里，本租户查不到：补进来（全平台同一份，只补固定 id 这一行）
        Agent global = globalAgent(PLATFORM_BROWSER_AGENT_ID);
        if (global != null && out.stream().noneMatch(a -> PLATFORM_BROWSER_AGENT_ID.equals(a.getId()))) {
            out.add(global);
        }
        // 能力列已退役（V42）：能力只存绑定表，列表回显必须逐行灌回，否则配置页会把已保存的范围/能力读成默认
        for (Agent a : out){ applyBindings(a); }
        for (Agent a : out){ maskHttpTools(a); }
        return out;
    }

    /** 绑定表 → 内存视图；平台共享行的绑定也存放在保留租户里，必须在对应租户上下文读取。 */
    private void applyBindings(Agent a) {
        if (a == null || agentBindingService == null || !agentBindingService.isBindingRead()){ return; }
        if (isPlatformSharedAgent(a)) {
            TenantContext.as(PLATFORM_TENANT, () -> agentBindingService.applyTo(a));
        } else {
            agentBindingService.applyTo(a);
        }
    }

    /**
     * 取平台共享单行（本租户查不到时的兜底）。
     * <p>只认真实存在的固定行：缺失时返回 null，调用方按「不存在」处理——不能凭 id 造一个影子对象，
     * 否则配置页会展示一份改不动的假配置。
     */
    private Agent globalAgent(String id) {
        return platformAgentLookup.find(id);
    }

    /**
     * 对话页下拉用（普通用户可读）：只暴露「选择智能体」所需的最小字段。
     * <p>不返回 systemPrompt / knowledgeScope / 工具开关——那些是管理配置，
     * 不应经由只读接口外泄；对话页只需要 id 与展示名。</p>
     */
    public List<AgentAvailableVo> available() {
        List<AgentAvailableVo> out = new ArrayList<>();
        for (Agent a : list()) {
            // 已停用的智能体不进入对话页下拉：停用的语义就是「现在不能用」
            if (isDisabled(a)){ continue; }
            // 子智能体不出现在对话页下拉：它只能被主智能体委派调用，不能当作问答角色直接选用
            if (Integer.valueOf(1).equals(a.getIsSubagent())){ continue; }
            // 共享范围之外的人不应在对话页看到该智能体（未配置共享＝私有，谁建归谁；内置「问渠」人人可读）
            if (!readable(a)){ continue; }
            // 头像展示字段：icon（wenqu=品牌标 / emoji）与内置标记（内置「问渠」未配图标时前端也按品牌标兜底）；
            // goalEnabled：目标模式资源级三态（1/NULL=开，0=关）；permissionPreset：只给原始档位码，
            // 默认档/上限判定仍归 PermissionPolicyResolver，前端不抄第二套回落规则。
            out.add(new AgentAvailableVo(
                    a.getId(),
                    a.getName(),
                    a.getDescription(),
                    a.getIsDefault() == null ? 0 : a.getIsDefault(),
                    a.getIcon(),
                    Integer.valueOf(1).equals(a.getIsBuiltin()) ? 1 : 0,
                    a.getGoalEnabled() == null ? 1 : a.getGoalEnabled(),
                    a.getPermissionPreset()));
        }
        return out;
    }

    /**
     * 可读助手的 id+名称（含子智能体）：给前端还原「本轮咨询了谁」的徽标用。
     * <p>为什么不复用 {@link #available()}：那份刻意剔除子智能体（它们不能当问答角色），
     * 而咨询清单恰恰包含它们——少一份名称就会出现"徽标上挂着一串裸 id"。
     */
    public List<AgentBriefVo> consultable() {
        List<AgentBriefVo> out = new ArrayList<>();
        for (Agent a : list()) {
            if (!readable(a)){ continue; }
            out.add(new AgentBriefVo(a.getId(), a.getName()));
        }
        return out;
    }

    /**
     * 本轮可派遣的助手清单（提示词清单、执行期鉴权、@ 点名三处共用这一份判据）。
     * <p>清单由主智能体自己的 {@code subAgentIds} 决定（配置页「子智能体委派」）：
     * 非空 = 只允许这几位；空 = 不设限（本租户全部可读助手）。
     * <p>默认档为什么不剔掉主智能体：对话里「@ 助手」的候选就是主智能体（{@link #available()} 只放主智能体），
     * 剔掉等于把 @ 强制咨询整条掐死。白名单一旦显式勾选就只认勾选的那几位。
     * <p>配置里点着已删除或读不到的行时逐个跳过（不留空转位）；失效项在委派编排视图里显形，不会静默。
     * <p>递归靠深度硬顶与每轮咨询上限收口（见问答侧的咨询台账），不在清单里做——清单要按"这人能不能读"
     * 判，与调用链无关，把链算进可读集合会让缓存与权限判定搅在一起。
     */
    public List<Agent> consultCandidates(String selfAgentId) {
        Agent self = StringUtils.hasText(selfAgentId) ? get(selfAgentId) : null;
        List<String> declared = AgentCodecs.splitIds(self == null ? null : self.getSubAgentIds());
        List<Agent> out = new ArrayList<>();
        for (Agent a : list()) {
            if (!readable(a)){ continue; }
            // 停用即不可派遣/咨询：候选清单是模型路由的唯一来源，漏一个就会让主智能体继续用它
            if (isDisabled(a)){ continue; }
            if (selfAgentId != null && selfAgentId.equals(a.getId())){ continue; }
            if (!declared.isEmpty() && !declared.contains(a.getId())){ continue; }
            out.add(a);
        }
        return out;
    }

    /** 逗号串 → 去空白去空的 id 列表（{@code subAgentIds} 的落库形态）。 */

    /**
     * 一位候选助手的说明（{@code 名称：职责范围}，不带 id）。
     * <p>它是派遣清单里那一行的正文：框架的 {@code ## Subagents} 段按 {@code - `agent_id`: 说明} 渲染，
     * 问渠不再抄一份 id 表，但「这位管什么」只有这里说得清。
     * <p>描述为空的助手如实标"未填职责描述"：这等于告诉模型"这位不知道管什么，别派给它"，
     * 比留一行空白让它按名字联想要诚实（描述质量就是路由质量，这一行也是管理员看自己配置好没好的镜子）。
     */
    public String consultLine(Agent a) {
        String desc = a.getDescription() == null ? "" : a.getDescription().strip();
        String name = a.getName() == null || a.getName().isBlank() ? "未命名助手" : a.getName();
        return name + "：" + (desc.isEmpty() ? "通用助手（未填职责描述，除非名称明显对口否则不要派）" : desc);
    }


    /**
     * 可委派的子智能体（供主智能体配置页勾选）。
     * 只返回子智能体（is_subagent=1），且是最小字段——配置页只需要 id 与展示名。
     */
    public List<AgentSubAgentVo> subAgents() {
        List<AgentSubAgentVo> out = new ArrayList<>();
        List<Agent> subs = new ArrayList<>(mapper.selectList(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getIsSubagent, 1)
                .orderByDesc(Agent::getCreateTime)));
        // 平台共享行在保留租户里，本租户的 in/条件查询扫不到：是子智能体时补进候选清单
        Agent global = globalAgent(PLATFORM_BROWSER_AGENT_ID);
        if (global != null && Integer.valueOf(1).equals(global.getIsSubagent())
                && subs.stream().noneMatch(a -> PLATFORM_BROWSER_AGENT_ID.equals(a.getId()))) {
            subs.add(global);
        }
        for (Agent a : subs) {
            if (!readable(a)){ continue; }
            // 停用的子智能体不再出现在「可委派」候选中：配置页勾选了也不会生效（运行期 get 会拒绝）
            if (isDisabled(a)){ continue; }
            out.add(new AgentSubAgentVo(a.getId(), a.getName(), a.getDescription()));
        }
        return out;
    }

    /**
     * 智能体配置页「跟随默认」背后的那份<b>当前生效默认值</b>（普通用户可读）。
     * <p>为什么单开一个端点而不是复用 {@code GET /config}：那是管理端点（普通用户 403），而配置智能体
     * 是普通用户也在做的事。界面写「跟随系统默认」却不说默认是什么，用户只剩两种坏选择——去猜，或者
     * 干脆显式覆盖一份（覆盖一旦写下就不再跟随管理员后续的调整）。
     * 与 {@code /kb/param-defaults} 同一条口径：只回库级/智能体级能覆盖的那几个键，
     * 且都是枚举码、布尔与整数——不含任何网关地址与密钥。
     */
    public AgentConfigDefaultsVo configDefaults() {
        return new AgentConfigDefaultsVo(
                String.valueOf(ConfigDefaults.AGENT_MAX_TOOL_STEPS),
                configService.get("tool.enabled"),
                configService.get("webSearch.enabled"));
    }

    /**
     * 按 ID 取<b>可用于问答/委派/分享</b>的智能体（不存在或已停用返回 null，调用方据此降级为全局配置）。
     * <p>额外做可读校验：共享范围之外的人即使拿到 id，也不能把该智能体套用到自己的问答上——
     * 一律按「不存在」处理，直接回落全局配置（避免用 id 绕过可见性拿到别人的提示词/知识库范围）。</p>
     * <p>停用同样按「不存在」处理：消费路径（问答、@、委派、工作流、对外开放接口）一律走本方法，
     * 停用即立即不可用，不依赖各入口自己记得判。管理端（配置/版本/发布/评测）改用
     * {@link #findReadable}——它不看启停，否则停用后就再也改不回来。</p>
     */
    public Agent get(String id) {
        Agent a = findReadable(id);
        return (a != null && !isDisabled(a)) ? a : null;
    }

    /**
     * 按 ID 取<b>可读</b>智能体，<b>不校验启停</b>：供管理端（配置/版本/删除/发布/评测）
     * 与「这位已停用」的提示文案使用。
     * <p>消费路径必须用 {@link #get}，否则会绕过停用开关把已下架的智能体重新用起来。</p>
     */
    public Agent findReadable(String id) {
        if (!StringUtils.hasText(id)){ return null; }
        Agent a = mapper.selectById(id);
        if (a == null){ a = globalAgent(id); }
        if (a == null){ return null; }
        // 切读：绑定表是能力列的权威存储时，用它覆盖行上的能力字段（身份/人设/策略仍来自行）
        applyBindings(a);
        return readable(a) ? a : null;
    }

    /** 是否已停用（NULL 视为启用：V22 之前的存量行由列默认值归一为 0） */
    public static boolean isDisabled(Agent a) {
        return a != null && Integer.valueOf(1).equals(a.getDisabled());
    }

    /**
     * 按 ID 直取，<b>刻意不套登录用户可读校验</b>：仅供分享 token 免登录通道
     * （{@code AgentShareService.resolveGuest}，同时承载 /s/{token} 与 /ai/mcp/{token}）使用。
     * <p>{@link #readable} 是「谁的资产对谁可见」的登录户口径，游客没有身份，套用后
     * 未配置共享范围（默认＝私有）的智能体即使已发布，链接也一律判成「分享不存在」。
     * 而发布端点已用 {@code canManage} 把关——能生成 token 的人本就有权公开该智能体，
     * 所以这里的授权语义是「持 token 即已获发布者授权」（见 ShareController 类注释）。</p>
     * <p>停用的智能体在此按不存在处理：链接与 MCP 端点立即失效，重新启用后原 token 恢复可用。</p>
     * <p>除分享通道外不要用本方法；需要可见性判定的地方一律用 {@link #get}。</p>
     */
    public Agent getForShare(String id) {
        if (!StringUtils.hasText(id)){ return null; }
        Agent a = mapper.selectById(id);
        if (a == null){ return null; }
        applyBindings(a);
        return isDisabled(a) ? null : a;
    }

    /** 默认智能体（无则返回 null）；已停用的行不参与默认解析 */
    public Agent defaultAgent() {
        Agent a = mapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getIsDefault, 1)
                .and(w -> w.isNull(Agent::getDisabled).or().eq(Agent::getDisabled, 0))
                .last("LIMIT 1"));
        if (a != null){ applyBindings(a); }
        return a;
    }

    /** 新建智能体；isDefault=true 时先清空其它默认 */
    public Agent create(Map<String, Object> body) {
        Agent a = toEntity(body, new Agent());
        // 内置标记不可经 API 产生（toEntity 本就不映射；这里再兜一道，保证「问渠」全局唯一只能由启动维护路径产生）
        a.setIsBuiltin(null);
        // 停用是存量智能体的生命周期动作，新建一律为启用：避免「导入/复制配置」把停用标记带进新行
        a.setDisabled(0);
        a.setCreatedBy(RequestUser.uid());
        a.setCreateTime(LocalDateTime.now());
        a.setUpdateTime(LocalDateTime.now());
        // 子智能体不参与「默认」：它只能被主智能体委派调用，不能作为对话页预选角色
        boolean isSub = Integer.valueOf(1).equals(a.getIsSubagent());
        if (!isSub && (Boolean.TRUE.equals(a.getIsDefault()) || Integer.valueOf(1).equals(a.getIsDefault()))) {
            clearDefault(null); // 新行尚未落库，无自身可排除
            a.setIsDefault(1);
        } else {
            a.setIsDefault(0);
        }
        mapper.insert(a);
        // 能力列已退役（V42）：能力只写绑定表
        agentBindingService.syncFromAgent(a);
        snapshot(a, "创建");
        maskHttpTools(a);
        log.info("[AGENT] 新建智能体 {}（{}）", a.getId(), a.getName());
        return a;
    }

    /** 更新智能体；isDefault 变化时同步处理唯一默认 */
    public Agent update(String id, Map<String, Object> body) {
        // 平台共享行存在保留租户里：更新与版本快照都要在那个租户上下文里跑，否则 SQL 被本租户谓词挡空
        if (isPlatformSharedAgent(id)) {
            if (!RequestUser.superadmin()){ throw new BizException(403, "平台预置智能体仅平台超级管理员可配置"); }
            return TenantContext.as(PLATFORM_TENANT, () -> doUpdate(id, body));
        }
        return doUpdate(id, body);
    }

    private Agent doUpdate(String id, Map<String, Object> body) {
        Agent existing = mapper.selectById(id);
        if (existing == null){ throw new BizException(404, "智能体不存在"); }
        ensureManageable(existing);
        // 平台共享行：名称/图标/用途/系统提示词是产品身份（播种器每次启动归一），改动 fail-loud 拒绝，
        // 避免「保存成功、重启又变回去」这种事后才发现的漂移
        if (isPlatformSharedAgent(existing) && body != null) {
            if (body.containsKey("isSubagent") && !Integer.valueOf(1).equals(toTri(body.get("isSubagent")))) {
                throw new BizException("平台预置智能体「" + existing.getName() + "」固定为子智能体（供主智能体委派），用途不可修改");
            }
            if (body.containsKey("name") && !java.util.Objects.equals(
                    asText(body.get("name"), 200) == null ? null : asText(body.get("name"), 200).trim(),
                    existing.getName())) {
                throw new BizException("平台预置智能体「" + existing.getName() + "」的名称随产品固定，不可修改");
            }
            if (body.containsKey("icon")
                && !java.util.Objects.equals(asText(body.get("icon"), 32), existing.getIcon())) {
                throw new BizException("平台预置智能体「" + existing.getName() + "」的图标随产品固定，不可修改");
            }
            if (body.containsKey("systemPrompt") && !java.util.Objects.equals(
                    asText(body.get("systemPrompt"), 60000), asText(existing.getSystemPrompt(), 60000))) {
                throw new BizException("平台预置智能体「" + existing.getName() + "」的系统提示词随产品固定，不可修改");
            }
            if (body.containsKey("isDefault") && Integer.valueOf(1).equals(toTri(body.get("isDefault")))) {
                throw new BizException("平台预置智能体不能设为全员默认");
            }
        }
        // 内置智能体（「问渠」）的名称是产品身份的一部分：请求体里出现 name 且与现值不一致时直接拒绝（fail-loud，
        // 不做静默忽略——静默会让用户以为改成功了，刷新后名称"自己变回去"更困惑）
        if (body != null && body.containsKey("name") && Integer.valueOf(1).equals(existing.getIsBuiltin())) {
            String requested = body.get("name") == null ? null : String.valueOf(body.get("name")).trim();
            if (!existing.getName().equals(requested)) {
                throw new BizException("内置智能体「" + existing.getName() + "」的名称不可修改");
            }
        }
        // 同理锁死「用途」与「图标」：内置问渠恒为主智能体（改成子智能体会让它从对话页下拉消失，
        // 全局就没有默认角色了）、图标恒为问渠品牌标。配置页已隐藏这两项，这里做接口层兜底，
        // 防止绕过界面直接调接口改掉身份字段。
        if (body != null && Integer.valueOf(1).equals(existing.getIsBuiltin())) {
            if (body.containsKey("isSubagent") && Integer.valueOf(1).equals(toTri(body.get("isSubagent")))) {
                throw new BizException("内置智能体「" + existing.getName() + "」固定为主智能体，用途不可修改");
            }
            if (body.containsKey("icon")) {
                String requestedIcon = asText(body.get("icon"), 32);
                if (!BUILTIN_ICON.equals(requestedIcon)) {
                    throw new BizException("内置智能体「" + existing.getName() + "」固定使用问渠品牌标，图标不可修改");
                }
            }
            // 知识库范围同为身份锁死项：内置「问渠」固定检索使用者自己的默认库「问渠」＋官方内置手册库——智能体
            // 全局一只、默认库每人一个（运行时按使用者解析，见 ChatService），没有可静态绑定的库 ID。与现值等价的
            // 提交放行（旧前端整单保存不受影响），真正改动 fail-loud 拒绝——静默忽略会让人以为改成功了。
            String curKb = asText(existing.getKnowledgeBaseIds(), 1000);
            String reqKb = body.containsKey("knowledgeBaseIds") ? asText(body.get("knowledgeBaseIds"), 1000) : curKb;
            boolean curOff = Integer.valueOf(1).equals(existing.getKnowledgeDisabled());
            boolean reqOff = body.containsKey("knowledgeDisabled")
                    ? Integer.valueOf(1).equals(toTri(body.get("knowledgeDisabled"))) : curOff;
            if (!java.util.Objects.equals(curKb, reqKb) || curOff != reqOff) {
                throw new BizException("内置智能体「" + existing.getName()
                        + "」固定检索默认知识库「问渠」及官方使用手册，知识库范围不可修改");
            }
            // 系统提示词是产品身份；HTTP/工作流工具与轮终回调会把管理员凭据/外部出口挂到全租户共享行，
            // 内置问渠一律随产品固定。与知识库同口径：等价提交放行（整单保存不受影响），真改动 fail-loud。
            if (body.containsKey("systemPrompt")) {
                String curPrompt = asText(existing.getSystemPrompt(), 60000);
                String reqPrompt = asText(body.get("systemPrompt"), 60000);
                if (!java.util.Objects.equals(curPrompt, reqPrompt)) {
                    throw new BizException("内置智能体「" + existing.getName() + "」的系统提示词随产品固定，不可修改");
                }
            }
            if ((body.containsKey("toolHttp") && Integer.valueOf(1).equals(toTri(body.get("toolHttp"))))
                    || (body.containsKey("httpTools") && AgentCodecs.hasItems(body.get("httpTools")))) {
                throw new BizException("内置智能体「" + existing.getName() + "」不支持 HTTP 工具");
            }
            if ((body.containsKey("toolWorkflow") && Integer.valueOf(1).equals(toTri(body.get("toolWorkflow"))))
                    || (body.containsKey("workflowTools") && AgentCodecs.hasItems(body.get("workflowTools")))) {
                throw new BizException("内置智能体「" + existing.getName() + "」不支持工作流工具");
            }
            if (body.containsKey("callbackUrl") && asText(body.get("callbackUrl"), 512) != null) {
                throw new BizException("内置智能体「" + existing.getName() + "」不支持轮终回调");
            }
            if (body.containsKey("callbackSecret")) {
                String s = body.get("callbackSecret") == null ? null : String.valueOf(body.get("callbackSecret"));
                if (s != null && !s.isBlank()) {
                    throw new BizException("内置智能体「" + existing.getName() + "」不支持轮终回调");
                }
            }
        }
        // 能力列已退役（V42）：existing 行上不再有能力的值，先把绑定表灌回来，
        // 否则 toEntity 合并后 a 的能力字段全空，保存会把没提交的能力一并清掉。
        agentBindingService.applyTo(existing);
        // 改动前的快照串先算好：toEntity 会就地改写 existing（合并 body 字段），之后就拿不到原值了
        String beforeJson = versionService.snapshotJson(existing);
        Agent a = toEntity(body, existing);
        a.setUpdateTime(LocalDateTime.now());
        // 默认智能体不允许停用：未显式指定 agentId 的会话全走 defaultAgent()，
        // 停掉默认会让所有人静默掉回全局配置——界面上看不出换人了，属于最难排查的那类问题。
        if (isDisabled(a) && Integer.valueOf(1).equals(a.getIsDefault())) {
            throw new BizException("「" + existing.getName()
                    + "」是当前默认智能体，不能停用：请先把其它智能体设为默认，再回来停用");
        }
        if (Integer.valueOf(1).equals(a.getIsDefault())) {
            // 本行原本可能已是默认：排除自身，否则 clearDefault 会把它清零而 updateColumns 又不写回该列
            clearDefault(id);
            a.setIsDefault(1);
        }
        // 存量智能体（版本表还空着）首次保存：先把改动前的状态补成 v1，这样本次改动本身也能一键回滚
        // （否则首版即当前态，改砸了没有"上一版"可退）
        if (versionService.currentVersionNumber(id) == 0) {
            versionService.recordVersion(id, beforeJson, "初始");
        }
        updateColumns(id, body, a);
        // 能力列已退役（V42）：能力只写绑定表。a 上是本次保存后的完整能力视图，
        // 直接以它为权威做全量覆盖，避免「取消某个能力」在绑定表里留下旧行。
        agentBindingService.syncFromAgent(a);
        snapshot(a, "保存");
        maskHttpTools(a);
        log.info("[AGENT] 更新智能体 {}（{}）", a.getId(), a.getName());
        return a;
    }

    /**
     * 出参脱敏：HTTP 工具集的鉴权密文不出服务层（回显只留 hasValue）。
     * mask 失败返回 null = 整段不回显——宁可编辑表单空白，不回显密文。
     */
    private void maskHttpTools(Agent a) {
        if (a == null || a.getHttpTools() == null){ return; }
        a.setHttpTools(httpToolService.mask(a.getHttpTools()));
    }

    /** 把请求体字段映射到实体（见 {@link AgentFieldMapper#toEntity}）。 */
    private Agent toEntity(Map<String, Object> body, Agent a) {
        return fieldMapper.toEntity(body, a);
    }

    /**
     * 显式 set body 中出现过的字段（见 {@link AgentFieldMapper#updateColumns}）：
     * 不能用 updateById，NOT_NULL 策略会跳过 null 列，「清空/改回跟随」都会静默不生效。
     */
    private void updateColumns(String id, Map<String, Object> body, Agent a) {
        fieldMapper.updateColumns(id, body, a);
    }

    /** 删除智能体（内置标记与平台预置的禁止删除）；主行/版本/绑定三步同事务，不留孤儿 */
    @Transactional(rollbackFor = Exception.class)
    public void delete(String id) {
        // 平台共享行不在本租户里，selectById 查不到——先按固定 id 挡掉，避免落入「删 0 行却报成功」
        if (isPlatformSharedAgent(id)) {
            throw new BizException("平台预置智能体不可删除（如需调整请联系平台管理员）");
        }
        Agent existing = mapper.selectById(id);
        if (existing != null) {
            ensureManageable(existing);
            if (Integer.valueOf(1).equals(existing.getIsBuiltin()) || isPlatformPreset(existing)) {
                throw new BizException("内置智能体不可删除（如需调整请编辑其配置）");
            }
        }
        mapper.deleteById(id);
        // 版本快照随智能体一并清理（无独立价值，留着只是孤儿数据）
        versionMapper.delete(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, id));
        bindingMapper.delete(new LambdaQueryWrapper<com.wenqu.ai.model.AgentBinding>()
                .eq(com.wenqu.ai.model.AgentBinding::getAgentId, id));
        log.info("[AGENT] 删除智能体 {}", id);
    }

    /** 设为默认（其余清零） */
    public void setDefault(String id) {
        if (isPlatformSharedAgent(id)){ throw new BizException("平台预置智能体不能设为全员默认"); }
        Agent target = mapper.selectById(id);
        if (target == null){ throw new BizException(404, "智能体不存在"); }
        ensureManageable(target);
        if (isDisabled(target)) {
            throw new BizException("已停用的智能体不能设为默认：请先启用");
        }
        if (Integer.valueOf(1).equals(target.getIsSubagent())) {
            throw new BizException("子智能体不能设为默认：它只能被主智能体委派调用");
        }
        // 平台预置是能力型助手，不作为全员默认预选：默认助手由管理员在普通助手里显式指定
        if (isPlatformPreset(target)) {
            throw new BizException("内置助手「" + target.getName() + "」不能设为全员默认");
        }
        clearDefault(id);
        Agent a = new Agent();
        a.setId(id);
        a.setIsDefault(1);
        a.setUpdateTime(LocalDateTime.now());
        mapper.updateById(a);
        log.info("[AGENT] 设默认智能体 {}", id);
    }

    /**
     * 清掉其它智能体上的默认标记，为把 {@code keepId} 设为默认做准备。
     * <p><b>必须排除 {@code keepId} 本身</b>：本行若原本就是默认，清零后若请求体没带 isDefault，
     * {@link #updateColumns} 不会把该列写回去（只写 body 里出现过的字段）——本行就永久停在 0，
     * 系统默认智能体凭空消失。</p>
     */
    private void clearDefault(String keepId) {
        List<Agent> all = mapper.selectList(new LambdaQueryWrapper<Agent>().eq(Agent::getIsDefault, 1));
        for (Agent a : all) {
            if (a.getId().equals(keepId)){ continue; }
            mapper.update(null, new LambdaUpdateWrapper<Agent>()
                    .eq(Agent::getId, a.getId())
                    .set(Agent::getIsDefault, 0)
                    .set(Agent::getUpdateTime, LocalDateTime.now()));
        }
    }

    // ==================================================================================================
    // 配置版本管理（委托 AgentVersionService）：白名单、快照、diff、回滚都在那边。
    // ==================================================================================================

    /** 版本列表（新→旧）：每版带 config、changes、current、identical。 */
    public List<AgentVersionVo> listVersions(String id) {
        if (isPlatformSharedAgent(id)) {
            return TenantContext.as(PLATFORM_TENANT, () -> versionService.listVersions(versionHost, id));
        }
        return versionService.listVersions(versionHost, id);
    }

    /** 回滚到指定历史版本：把该版配置重新应用并落一版新快照。 */
    public AgentRollbackVo rollback(String id, int targetVersion) {
        // 平台共享行的名称/用途/提示词随产品固定，历史快照里的身份字段不应被整行写回；
        // 版本列表仍可查看（排查配置漂移），但不提供回滚
        if (isPlatformSharedAgent(id)) {
            throw new BizException("平台预置智能体的配置随产品定型，不提供历史回滚");
        }
        return versionService.rollback(versionHost, id, targetVersion);
    }

    /** 落一版快照（best-effort：版本记录失败不影响本次保存本身）。 */
    private void snapshot(Agent a, String reason) {
        versionService.snapshot(a, reason);
    }

    /** 版本协作者需要回填的动作（读行、应用配置、归属校验、脱敏）。 */
    private final AgentVersionService.Host versionHost = new AgentVersionService.Host() {
        @Override
        public Agent agentById(String id) {
            return mapper.selectById(id);
        }

        @Override
        public void applyConfig(String agentId, Map<String, Object> cfg, boolean builtin) {
            AgentService.this.applyConfig(agentId, cfg, builtin);
        }

        @Override
        public void ensureManageable(Agent a) {
            AgentService.this.ensureManageable(a);
        }

        @Override
        public void maskHttpTools(Agent a) {
            AgentService.this.maskHttpTools(a);
        }
    };

    /**
     * 配置快照 JSON（{@link #VERSION_FIELDS} 白名单）——市场上架「应用模板」用，
     * 与版本回滚同源同口径：模板装到谁名下，就等价于把作者当前的这份配置存成新智能体。
     * <p>HTTP 工具集的鉴权凭据必须摘除后再出模板：密文虽是 JWE，但<b>平台侧持有密钥</b>——
     * 模板装到别人名下后运行期就能拿发布者的凭据去调宿主 API，等于凭据出借。
     * 脱敏后模板携带工具集结构（地址/操作/schema），凭据由安装者自己填。
     */
    public String configJson(Agent a) {
        String json = versionService.snapshotJson(a);
        if (a == null || a.getHttpTools() == null || a.getHttpTools().isBlank()){ return json; }
        try {
            com.alibaba.fastjson2.JSONObject o = com.alibaba.fastjson2.JSON.parseObject(json);
            String masked = httpToolService.mask(a.getHttpTools());
            if (masked == null){ o.remove("httpTools"); }
            else { o.put("httpTools", masked); }
            return o.toJSONString();
        } catch (Exception e) {
            log.warn("[AGENT] 市场模板脱敏失败，移除 httpTools: {}", e.getMessage());
            try {
                com.alibaba.fastjson2.JSONObject o = com.alibaba.fastjson2.JSON.parseObject(json);
                o.remove("httpTools");
                return o.toJSONString();
            } catch (Exception ignored) {
                return json;
            }
        }
    }

    public Agent resolveForTurn(String agentId, com.wenqu.ai.agent.chat.AgentTurnOverride override) {
        Agent current = get(agentId);          // 可读 + 未停用，游客/API 路径也走同一道闸
        if (current == null){ return null; }
        if (override == null || override.isEmpty()){ return current; }

        Agent view = new Agent();
        org.springframework.beans.BeanUtils.copyProperties(current, view);
        Integer revision = override.revision();
        if (revision != null) {
            AgentVersion row = versionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                    .eq(AgentVersion::getAgentId, agentId)
                    .eq(AgentVersion::getVersion, revision));
            if (row == null){ throw new BizException(404, "智能体版本 v" + revision + " 不存在"); }
            applySnapshotToView(view, versionService.parseConfig(row.getConfig()));
        }
        var knowledge = override.knowledge();
        if (knowledge != null) {
            if (Integer.valueOf(1).equals(view.getIsBuiltin())
                    && (knowledge.hasKbIds() || knowledge.disabled() != null)) {
                throw new BizException("内置智能体的知识范围由平台固定，不能在本轮覆盖");
            }
            knowledge.applyTo(view);
        }
        return view;
    }

    /** 把版本快照的配置字段写进内存视图（与 {@link #applyConfig} 同一份白名单和归一口径，但不写库）。 */
    private void applySnapshotToView(Agent a, Map<String, Object> cfg) {
        boolean builtin = Integer.valueOf(1).equals(a.getIsBuiltin());
        String name = AgentCodecs.raw(cfg.get("name"));
        if (StringUtils.hasText(name)){ a.setName(name); }
        if (builtin) {
            a.setIcon(BUILTIN_ICON);
            a.setIsSubagent(0);
        } else {
            a.setIcon(AgentCodecs.raw(cfg.get("icon")));
        }
        a.setDescription(AgentCodecs.raw(cfg.get("description")));
        a.setSystemPrompt(AgentCodecs.raw(cfg.get("systemPrompt")));
        a.setKnowledgeScope(AgentCodecs.raw(cfg.get("knowledgeScope")));
        a.setKnowledgeBaseIds(AgentCodecs.raw(cfg.get("knowledgeBaseIds")));
        a.setKnowledgeTags(AgentCodecs.raw(cfg.get("knowledgeTags")));
        a.setKnowledgeFilter(AgentCodecs.raw(cfg.get("knowledgeFilter")));
        a.setKnowledgeDisabled(AgentCodecs.asInt(cfg.get("knowledgeDisabled")));
        a.setToolKnowledge(AgentCodecs.asInt(cfg.get("toolKnowledge")));
        a.setToolBuiltin(AgentCodecs.asInt(cfg.get("toolBuiltin")));
        a.setToolSkill(AgentCodecs.asInt(cfg.get("toolSkill")));
        a.setToolArtifact(AgentCodecs.asInt(cfg.get("toolArtifact")));
        a.setToolMcp(AgentCodecs.asInt(cfg.get("toolMcp")));
        a.setToolBrowser(AgentCodecs.asInt(cfg.get("toolBrowser")));
        a.setToolWebsearch(AgentCodecs.asInt(cfg.get("toolWebsearch")));
        a.setToolHttp(AgentCodecs.asInt(cfg.get("toolHttp")));
        a.setHttpTools(AgentCodecs.raw(cfg.get("httpTools")));
        a.setToolWorkflow(AgentCodecs.asInt(cfg.get("toolWorkflow")));
        a.setWorkflowTools(AgentCodecs.raw(cfg.get("workflowTools")));
        a.setCallbackUrl(AgentCodecs.raw(cfg.get("callbackUrl")));
        a.setMemoryMode(AgentCodecs.asInt(cfg.get("memoryMode")));
        a.setToolApprovalMode(AgentCodecs.raw(cfg.get("toolApprovalMode")));
        a.setPermissionPreset(AgentCodecs.raw(cfg.get("permissionPreset")));
        a.setToolDeny(AgentCodecs.raw(cfg.get("toolDeny")));
        a.setMaxToolSteps(AgentCodecs.asInt(cfg.get("maxToolSteps")));
        a.setSkills(AgentCodecs.raw(cfg.get("skills")));
        a.setMcps(AgentCodecs.raw(cfg.get("mcps")));
        a.setBuiltinTools(AgentCodecs.raw(cfg.get("builtinTools")));
        if (!builtin){ a.setIsSubagent(AgentCodecs.asInt(cfg.get("isSubagent"))); }
        a.setSubAgentIds(AgentCodecs.raw(cfg.get("subAgentIds")));
        a.setQueryParams(AgentCodecs.raw(cfg.get("queryParams")));
    }

    /** 当前版本号（保存即 +1 的计数口径）：评测运行快照与「有变更未评测」门禁判据的读数出口 */
    public int currentVersionNumber(String agentId) {
        return versionService.currentVersionNumber(agentId);
    }

    /** 当前最新版本快照号（c_ai_agent_version.version；没有快照返回 0）。 */
    public Integer currentRevision(String agentId) {
        return versionService.currentRevision(agentId);
    }

    /**
     * 保存前门禁：待保存 payload 与当前配置的字段级 diff（{@link #VERSION_FIELDS} 白名单）。
     * <p>payload <b>没带的键视为不变</b>（合并在当前快照之上再比）——前端按模式省略字段
     * （内置智能体不带 icon 等）不应被误报成「已修改」。空集合与空值归一
     * （前端 payload 惯带 {@code httpTools: []} 而存量是 null，不归一会每次保存都报一条假变更）。
     * 供评测保存前检查弹窗使用，不落任何数据。</p>
     */
    public List<Map<String, Object>> diffForGate(String agentId, Map<String, Object> payload) {
        Agent a = mapper.selectById(agentId);
        if (a == null){ throw new BizException(404, "智能体不存在"); }
        JSONObject from = (JSONObject) JSON.parse(versionService.snapshotJson(a));
        JSONObject to = new JSONObject();
        to.putAll(from);
        if (payload != null && !payload.isEmpty()) {
            JSONObject p = (JSONObject) JSON.toJSON(payload);
            for (String f : AgentVersionService.VERSION_FIELDS.keySet()) {
                if (p.containsKey(f)){ to.put(f, p.get(f)); }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : versionService.diffConfig(from, to)) {
            if (AgentCodecs.isEmptyish(c.get("from")) && AgentCodecs.isEmptyish(c.get("to"))){ continue; }
            out.add(c);
        }
        return out;
    }

    /** 空值/空串/空集合/字面 "null" 都算「空」——门禁 diff 的噪声归一口径 */

    /** 把快照配置写回智能体行：逐列显式 set（含 null——回滚到"未设置"是合法目标，NOT_NULL 策略会漏掉）
     *  <p>内置「问渠」跳过 icon / isSubagent：这两项是身份锁死项，历史快照里可能存着旧值
     *  （本次锁死之前允许改），回滚若照写会把身份字段改回去，而配置页已无入口可纠正。</p> */
    private void applyConfig(String agentId, Map<String, Object> cfg, boolean builtin) {
        LambdaUpdateWrapper<Agent> uw = new LambdaUpdateWrapper<Agent>().eq(Agent::getId, agentId);
        String name = AgentCodecs.raw(cfg.get("name"));
        // 名称是 NOT NULL 且内置智能体名称不可变：快照里缺名称时保留现值，不写入 null
        if (StringUtils.hasText(name)){ uw.set(Agent::getName, name); }
        if (builtin) {
            uw.set(Agent::getIcon, BUILTIN_ICON).set(Agent::getIsSubagent, 0);
        } else {
            uw.set(Agent::getIcon, AgentCodecs.raw(cfg.get("icon")));
        }
        uw.set(Agent::getDescription, AgentCodecs.raw(cfg.get("description")));
        uw.set(Agent::getSystemPrompt, AgentCodecs.raw(cfg.get("systemPrompt")));
        uw.set(Agent::getCallbackUrl, AgentCodecs.raw(cfg.get("callbackUrl")));
        uw.set(Agent::getMemoryMode, AgentCodecs.asInt(cfg.get("memoryMode")));
        uw.set(Agent::getToolApprovalMode, AgentCodecs.raw(cfg.get("toolApprovalMode")));
        uw.set(Agent::getPermissionPreset, AgentCodecs.raw(cfg.get("permissionPreset")));
        uw.set(Agent::getMaxToolSteps, AgentCodecs.asInt(cfg.get("maxToolSteps")));
        if (!builtin){ uw.set(Agent::getIsSubagent, AgentCodecs.asInt(cfg.get("isSubagent"))); }
        uw.set(Agent::getSubAgentIds, AgentCodecs.raw(cfg.get("subAgentIds")));
        uw.set(Agent::getQueryParams, AgentCodecs.raw(cfg.get("queryParams")));
        uw.set(Agent::getUpdateTime, LocalDateTime.now());
        mapper.update(null, uw);
        // 能力列已退役（V42）：回滚时能力由快照重建到绑定表，与行上的人设/策略分开写
        agentBindingService.syncFromAgent(agentViewOf(agentId, cfg));
    }

    /** 用「行 + 快照里的能力字段」拼一个能力视图（只用于重建绑定，不落库）。 */
    private Agent agentViewOf(String agentId, Map<String, Object> cfg) {
        Agent view = new Agent();
        view.setId(agentId);
        view.setKnowledgeScope(AgentCodecs.raw(cfg.get("knowledgeScope")));
        view.setKnowledgeBaseIds(AgentCodecs.raw(cfg.get("knowledgeBaseIds")));
        view.setKnowledgeTags(AgentCodecs.raw(cfg.get("knowledgeTags")));
        view.setKnowledgeFilter(AgentCodecs.raw(cfg.get("knowledgeFilter")));
        view.setKnowledgeDisabled(AgentCodecs.asInt(cfg.get("knowledgeDisabled")));
        view.setToolKnowledge(AgentCodecs.asInt(cfg.get("toolKnowledge")));
        view.setToolBuiltin(AgentCodecs.asInt(cfg.get("toolBuiltin")));
        view.setToolSkill(AgentCodecs.asInt(cfg.get("toolSkill")));
        view.setToolArtifact(AgentCodecs.asInt(cfg.get("toolArtifact")));
        view.setToolMcp(AgentCodecs.asInt(cfg.get("toolMcp")));
        view.setToolBrowser(AgentCodecs.asInt(cfg.get("toolBrowser")));
        view.setToolWebsearch(AgentCodecs.asInt(cfg.get("toolWebsearch")));
        view.setToolHttp(AgentCodecs.asInt(cfg.get("toolHttp")));
        view.setHttpTools(AgentCodecs.raw(cfg.get("httpTools")));
        view.setToolWorkflow(AgentCodecs.asInt(cfg.get("toolWorkflow")));
        view.setWorkflowTools(AgentCodecs.raw(cfg.get("workflowTools")));
        view.setToolDeny(AgentCodecs.raw(cfg.get("toolDeny")));
        view.setSkills(AgentCodecs.raw(cfg.get("skills")));
        view.setMcps(AgentCodecs.raw(cfg.get("mcps")));
        view.setBuiltinTools(AgentCodecs.raw(cfg.get("builtinTools")));
        return view;
    }



    /** 文本字段：null/空返回 null；超长截断（空字符串也视为未设置→null，避免存空串干扰"继承"判定） */
    private String asText(Object v, int max) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        return s.length() > max ? s.substring(0, max) : s;
    }


    /** 工具集字段是否有内容（前端传数组，存量可能是 JSON 串）：空数组/空串/空 JSON 都算空 */


    /** 三态解析：true/1 → 1，false/0 → 0，null/其它 → null（继承） */
    private Integer toTri(Object v) {
        if (v == null){ return null; }
        if (v instanceof Boolean b){ return b ? 1 : 0; }
        if (v instanceof Number n){ return n.intValue() == 0 ? 0 : 1; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        if ("1".equals(s) || "true".equalsIgnoreCase(s)){ return 1; }
        if ("0".equals(s) || "false".equalsIgnoreCase(s)){ return 0; }
        return null;
    }

}
