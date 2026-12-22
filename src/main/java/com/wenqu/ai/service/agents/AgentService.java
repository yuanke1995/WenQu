package com.wenqu.ai.service.agents;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.vo.agent.AgentAvailableVo;
import com.wenqu.ai.vo.agent.AgentBriefVo;
import com.wenqu.ai.vo.agent.AgentConfigDefaultsVo;
import com.wenqu.ai.vo.agent.AgentRollbackVo;
import com.wenqu.ai.vo.agent.AgentSubAgentVo;
import com.wenqu.ai.vo.agent.AgentVersionVo;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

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
public class AgentService {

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
    private final ConfigService configService;
    /** HTTP 工具集：回显脱敏（v1 对外能力第一批） */
    private final HttpToolService httpToolService;
    /** 能力绑定门面：双写与切读（c_ai_agent 能力列 → c_ai_agent_binding） */
    private final AgentBindingService agentBindingService;
    /** 可读/可管判定与请求者身份 */
    private final AgentAccessGuard accessGuard;
    /** 版本管理、快照与回放 */
    private final AgentVersionFacade versionFacade;
    /** 写路径（新建/更新/删除/设默认） */
    private final AgentWriteService writeService;

    /**
     * 当前用户是否可读取该智能体。归属口径（谁建归谁）：仅创建者可见；
     * 内置「问渠」是系统默认——给每个人用，所有登录用户可读（配置仍只由管理员级维护）。
     * 平台预置助手同样全员可读（见 {@link #isPlatformPreset}）。
     */
    public boolean readable(Agent a) {
        return accessGuard.readable(a);
    }

    /**
     * 当前用户是否可管理该智能体（可配置/设默认/删除；不可删除者由调用方按 isBuiltin 再拦）。
     * <p><b>与 {@link #readable} 的内置豁免对称</b>：内置「问渠」全员可读，<b>管理员级可配置</b>。
     * 新环境播种的内置行 {@code created_by='system'} 永不等于任何登录 uid，通用判定恒为 NONE——
     * 新环境第一个注册的管理员反而改不了自己的内置智能体，故可管理判定在此收口，
     * 与 {@link #readable} 的产品语义对齐。</p>
     */
    public boolean manageable(Agent a) {
        return accessGuard.manageable(a);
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
            com.wenqu.ai.util.TenantContext.as(PLATFORM_TENANT, () -> agentBindingService.applyTo(a));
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

    /** 出参脱敏：HTTP 工具集的鉴权密文不出服务层（回显只留 hasValue）。 */
    private void maskHttpTools(Agent a) {
        if (a == null || a.getHttpTools() == null){ return; }
        a.setHttpTools(httpToolService.mask(a.getHttpTools()));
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
     * 本轮可派遣的助手清单（模型自主派遣的唯一判据：提示词清单与执行期鉴权共用）。
     * <p>清单由主智能体自己的 {@code subAgentIds} 决定（配置页「子智能体委派」）：
     * 非空 = 只允许这几位；空 = 不派遣任何助手（默认拒绝，必须显式勾选才授权）。
     * <p>用户 @ 点名是另一种授权（本轮当场生效、不受这份清单限制），由问答侧在
     * {@code AgentxDispatchDirective} / {@code WenquAgentxSubagentService} / {@code SubAgentConsultService}
     * 三处按点名 id 放行，不混进本清单——本清单回答的是「模型自主可以派谁」。
     * <p>配置里点着已删除或读不到的行时逐个跳过（不留空转位）；失效项在委派编排视图里显形，不会静默。
     * <p>递归靠深度硬顶与每轮咨询上限收口（见问答侧的咨询台账），不在清单里做——清单要按"这人能不能读"
     * 判，与调用链无关，把链算进可读集合会让缓存与权限判定搅在一起。
     */
    public List<Agent> consultCandidates(String selfAgentId) {
        Agent self = StringUtils.hasText(selfAgentId) ? get(selfAgentId) : null;
        List<String> declared = AgentCodecs.splitIds(self == null ? null : self.getSubAgentIds());
        if (declared.isEmpty()){ return List.of(); }
        List<Agent> out = new ArrayList<>();
        for (Agent a : list()) {
            if (!readable(a)){ continue; }
            // 停用即不可派遣/咨询：候选清单是模型路由的唯一来源，漏一个就会让主智能体继续用它
            if (isDisabled(a)){ continue; }
            if (selfAgentId != null && selfAgentId.equals(a.getId())){ continue; }
            if (!declared.contains(a.getId())){ continue; }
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
        return writeService.create(body);
    }

    /** 更新智能体；isDefault 变化时同步处理唯一默认 */
    public Agent update(String id, Map<String, Object> body) {
        return writeService.update(id, body);
    }

    /** 删除智能体（内置标记与平台预置的禁止删除）；主行/版本/绑定三步同事务，不留孤儿 */
    public void delete(String id) {
        writeService.delete(id);
    }

    /** 设为默认（其余清零） */
    public void setDefault(String id) {
        writeService.setDefault(id);
    }

    /** 版本列表（新→旧）：每版带 config、changes、current、identical。 */
    public List<AgentVersionVo> listVersions(String id) {
        return versionFacade.listVersions(id);
    }

    /** 回滚到指定历史版本：把该版配置重新应用并落一版新快照。 */
    public AgentRollbackVo rollback(String id, int targetVersion) {
        return versionFacade.rollback(id, targetVersion);
    }

    /**
     * 配置快照 JSON（白名单）——市场上架「应用模板」用，
     * 与版本回滚同源同口径：模板装到谁名下，就等价于把作者当前的这份配置存成新智能体。
     * <p>HTTP 工具集的鉴权凭据必须摘除后再出模板：密文虽是 JWE，但<b>平台侧持有密钥</b>——
     * 模板装到别人名下后运行期就能拿发布者的凭据去调宿主 API，等于凭据出借。
     * 脱敏后模板携带工具集结构（地址/操作/schema），凭据由安装者自己填。
     */
    public String configJson(Agent a) {
        return versionFacade.configJson(a);
    }

    public Agent resolveForTurn(String agentId, com.wenqu.ai.agent.chat.AgentTurnOverride override) {
        return versionFacade.resolveForTurn(agentId, override);
    }

    /** 当前版本号（保存即 +1 的计数口径）：评测运行快照与「有变更未评测」门禁判据的读数出口 */
    public int currentVersionNumber(String agentId) {
        return versionFacade.currentVersionNumber(agentId);
    }

    /** 当前最新版本快照号（c_ai_agent_version.version；没有快照返回 0）。 */
    public Integer currentRevision(String agentId) {
        return versionFacade.currentRevision(agentId);
    }

    /**
     * 保存前门禁：待保存 payload 与当前配置的字段级 diff（白名单）。
     * <p>payload <b>没带的键视为不变</b>（合并在当前快照之上再比）——前端按模式省略字段
     * （内置智能体不带 icon 等）不应被误报成「已修改」。空集合与空值归一
     * （前端 payload 惯带 {@code httpTools: []} 而存量是 null，不归一会每次保存都报一条假变更）。
     * 供评测保存前检查弹窗使用，不落任何数据。</p>
     */
    public List<Map<String, Object>> diffForGate(String agentId, Map<String, Object> payload) {
        return versionFacade.diffForGate(agentId, payload);
    }
}
