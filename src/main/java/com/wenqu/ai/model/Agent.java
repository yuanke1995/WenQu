package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * AI 智能体配置表（模型 / 知识库 / 工具 / 提示词）。
 * <p>
 * 智能体 = 一个可调用的预设：把「模型 / 系统提示词 / 知识库范围 / 工具开关」打包成命名配置，
 * 用户在对话页下拉切换；选中后该轮问答按智能体覆盖全局配置（未填的维度继承全局）。
 * 工具开关为三态：1=强制开、0=强制关、NULL=继承全局对应开关。
 *
 * @author yuanke
 */
@Data
@TableName("c_ai_agent")
public class Agent {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    /** 智能体名称 */
    private String name;

    /**
     * 图标：'wenqu'=问渠品牌标（BrandMark）；其它非空值=emoji 字符，原样交给前端渲染；
     * NULL/空=默认展示——内置「问渠」默认用问渠品牌标，其余智能体用机器人图标。
     */
    private String icon;

    /** 描述 */
    private String description;


    /** 系统提示词（提示词归智能体管；空=使用内置默认提示词） */
    private String systemPrompt;

    /** 知识库范围：all 或 文档 ID 逗号分隔（空=all，即继承全局全部文档） */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String knowledgeScope;

    /**
     * 关联的知识库ID（逗号分隔）：决定该助手能看到哪些资料——**这是知识库范围的主路径**。
     * <p>空/NULL = 使用默认知识库；文档归属由 {@code c_ai_document.kb_id} 决定，
     * 因此不需要（也不应该）再由智能体逐个指定文档。
     * 原 {@link #knowledgeScope} 降级为「库内再细选文档」的可选项：先按库过滤，再按文档 ID 取交集。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String knowledgeBaseIds;

    /**
     * 检索标签收窄（逗号分隔的文档标签）：非空时，检索只收所属文档带其中任一标签的命中块——
     * 与 {@link #knowledgeBaseIds} 叠加生效（先按库界检索，再按标签过滤）。标签作为文档级条件
     * 参与召回配额计算，不是召回后削薄；空/NULL=不按标签过滤。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String knowledgeTags;

    /**
     * 检索的文档级条件（JSON：{@code {"fileTypes":["pdf","docx"],"updatedWithinDays":90}}）：
     * 与 {@link #knowledgeTags} / {@link #knowledgeBaseIds} 叠加生效；空/NULL=不限。
     * <p>保存期做白名单校验（类型集合、天数范围），读取期非法 JSON 记 ERROR 并按「无此条件」处理；
     * 新增维度只写本列，不迁移历史标签。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String knowledgeFilter;

    /**
     * 不使用知识库：0=使用（默认，按 knowledgeScope 约束范围）；1=纯角色智能体，整条跳过检索链路
     * （改写/深度思考检索/命中填充/子代理编排都不跑；用户手动 @ 的文档仍会被前置——手动指定优先于配置）。
     * 用于「通用法律顾问 / 写作助手」这类不挂资料的角色；与 knowledgeScope 互斥，开启时忽略范围。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer knowledgeDisabled;

    /**
     * 内置标记：1=系统内置「问渠」智能体——<b>每个租户唯一</b>（启动时由 AgentService 按租户维护：多余降级、缺失播种），
     * 该租户内所有登录用户可读可用，仅管理员级可配置、不可删除；0/NULL=普通智能体。
     * <p>检索范围固定为<b>使用者自己的默认库「问渠」＋官方内置手册库</b>（运行时按使用者解析，见
     * {@code ChatService.builtinScopeKbIds}）：智能体行每租户一只、默认库每人一个，没有可静态绑定的库 ID，
     * 故 {@link #knowledgeBaseIds} / {@link #knowledgeDisabled} 对内置行不参与判定，也不可经 API 修改。
     */
    private Integer isBuiltin;

    /** 知识库检索工具：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolKnowledge;

    /** 内置工具：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolBuiltin;

    /** 技能工具（readSkill）：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolSkill;

    /** 产物交付工具：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolArtifact;

    /** MCP 工具：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolMcp;

    /** 浏览器操作工具（browser_* 统一族）：1=开 0=关 NULL=继承平台 tool.browser.enabled */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolBrowser;

    /** 联网搜索工具（webSearch）：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolWebsearch;

    /** HTTP 工具（OpenAPI 导入的宿主 API 工具集）：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolHttp;

    /** 工作流工具（已发布工作流挂载为对话工具）：1=开 0=关 NULL=继承 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private Integer toolWorkflow;

    /**
     * 记忆域（agent 级记忆）：NULL/0=跟随全局（用户级记忆，现状行为）、
     * 1=专属（记忆根换 {uid}/agents/{agentId}，不再注入全局记忆）、
     * 2=叠加（专属根活跃写 + 用户全局 MEMORY.md 只读注入）。
     * 注意 2 是合法值，不能用 toTri 解析（它把非零归一成 1）。
     */
    private Integer memoryMode;

    /**
     * 目标模式开关（资源级）: 1=开 0=关 NULL=开。平台级总闸已去掉，这一格就是唯一判据。
     * <p>关=界面无入口、引擎不接目标上下文、续跑驱动不接管；与「任务上下文投影」解耦，
     * 目标上下文由 GoalService 自己带给模型，不借框架的任务/验收投影。
     */
    private Integer goalEnabled;

    /**
     * 有副作用工具（沙盒/MCP）执行审批（人在回路）：auto=自动执行（默认）、
     * ask=模型每次调用前暂停等用户确认（拒绝/超时以错误结果回给模型继续）、off=禁用这两类工具。
     * NULL=跟随权限档位的建议值（只读调研→建议确认，但该档把这两类工具整个不暴露，通常没有可确认的调用；
     * 常规→不强制；全自主→自动）。
     * 游客分享会话本就不暴露这两类工具，与审批模式无关。
     */
    private String toolApprovalMode;

    /**
     * 权限档位：把「沙盒能干什么」与「要不要逐项确认」两根旋钮捆成一个具名预设。
     * {@code research}=只读调研 {@code standard}=常规（默认）{@code autonomous}=全自主。
     * <p>NULL=跟随平台默认档（standard）。
     * <p>与 {@link #toolApprovalMode} 的分工：本字段是<b>能力上限</b>（哪些工具会进模型的工具表），
     * 审批模式是<b>逐项问不问</b>。智能体显式设过审批模式时以它为准，没设过才用档位的建议值——
     * 常规档不附建议值，所以未选档的存量智能体两件事都没变。
     */
    private String permissionPreset;

    /**
     * 工具黑名单：逗号分隔的<b>工具名</b>，本轮这些工具不进模型的工具表、被调到也拒。
     * <p>与族级三态、具体项白名单的分工：三态管「这一族开不开」，白名单管「只用这几个」，
     * 本字段管「其余照旧、只把点名那几个拿掉」。只有后者能表达"跟随全局挂上来的那些里去掉某一个"——
     * 用白名单表达同一件事要手抄一份全量名单，平台新增工具时那份名单不会自动跟上。
     * <p>它也是 MCP 外部工具唯一的粒度：动态工具没有静态描述符，档位裁剪不到它，只能按名字剔。
     * NULL/空=不禁用任何具体工具。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String toolDeny;

    /**
     * 单轮工具调用步数上限（全部工具合计）：NULL=跟随平台默认（当前不限制）；0=不限制。
     * 防模型陷入"调用工具→不满意→再调用"的失控循环烧 token；达到上限后模型收到
     * 错误结果并被要求直接给出最终回答。
     */
    private Integer maxToolSteps;

    /**
     * 技能范围（具体项筛选，对齐通用智能体平台的 skills 列表语义）：
     * NULL=跟随全局（注入全部可用技能）；空串=显式不注入任何技能；逗号分隔的技能名=只注入这些。
     * 与 toolSkill 的分工：toolSkill 决定"这类能力开不开"，本字段在其开启后限定"具体用哪几个"。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String skills;

    /** MCP Server 范围（具体项筛选）：NULL=跟随全局（连全部已启用 server）；空串=一个都不连；逗号分隔=只连这些 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String mcps;

    /** 内置工具范围（具体项筛选）：NULL=跟随全局；空串=不用任何内置工具；逗号分隔=只用这些 */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String builtinTools;

    /**
     * HTTP 工具集（归一化 JSON 数组，智能体自有配置而非引用他人资产，故不走 mcps 那种引用串）：
     * [{id,name,baseUrl,timeoutMs,enabled,auth:{type,header,value(JWE 密文)},
     *   ops:[{name,method,path,summary,params,hasBody,inputSchema}]}]
     * 每轮由 {@code HttpApiToolProvider} 按它动态构建对话工具。NULL=未配置（该族无工具可挂）。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String httpTools;

    /**
     * 工作流工具集（已发布工作流 id 的 JSON 数组，≤{@code WorkflowToolService.MAX_SELECTED} 个）：
     * 每轮由 {@code WorkflowToolProvider} 按它动态构建对话工具（引用平台内资产而非外部规格，故只存
     * id 不存快照——运行时读发布版本，回滚/重新发布对工具即时生效）。NULL=未配置（该族无工具可挂）。
     */
    // 已迁至 c_ai_agent_binding（见 AgentBindingCodec）：本字段是内存视图，不再映射表列
    @TableField(exist = false)
    private String workflowTools;

    /**
     * 轮终回调地址：非空时该智能体每轮结束向它 POST 签名结果
     * （X-Wenqu-Event=agent.turn.finished；持久化重试，见 c_ai_webhook_delivery）。NULL=不回调。
     */
    private String callbackUrl;

    /**
     * 轮终回调签名密钥（JWE 密文；回显脱敏——getter 手写并 {@code @JsonIgnore}，密文不出服务端，
     * 前端按 {@code callbackSecretSet} 显「已配置」；重新填写才更换，留空沿用旧值）。
     * 空 = 只带事件头不带签名。
     */
    private String callbackSecret;

    /** 回显脱敏：密文不进任何 API 响应（手写此 getter 压过 Lombok，注解才挂得到序列化点） */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getCallbackSecret() {
        return callbackSecret;
    }

    /** 是否已配置回调签名密钥（前端徽标判据；与 HTTP 工具集凭据同一交互口径） */
    public boolean isCallbackSecretSet() {
        return callbackSecret != null && !callbackSecret.isBlank();
    }

    /**
     * 是否子智能体：0=主智能体（可在对话页直接选用）；1=子智能体（不直接选用，供主智能体委派）。
     * 子智能体说明：子智能体是同一张表里的一级智能体，只是用途不同。
     */
    private Integer isSubagent;

    /**
     * 主智能体可委派的子智能体 ID 列表（运行时模型自主派遣的唯一白名单）：
     * NULL 或空串 → 不派遣任何助手（默认拒绝；对话里 @ 点名视为当场授权，不受这份清单限制）；
     * 逗号分隔 → 只允许派遣这些（已删除或读不到的 id 逐个跳过，失效项在委派编排视图里显形）。
     * 委派编排视图画的也是这一份清单。
     */
    private String subAgentIds;

    /**
     * 知识库范围解析：空 → null（不限制，用全部文档）；非空 → 允许的 docId 集合。
     * 子智能体编排需要按各自的范围过滤命中，故与字段放在一起，免得调用方各写一遍解析。
     */
    public java.util.Set<String> scopeDocIds() {
        if (knowledgeScope == null || knowledgeScope.isBlank()){ return null; }
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        for (String part : knowledgeScope.split(",")) {
            String t = part == null ? "" : part.trim();
            if (!t.isEmpty()){ ids.add(t); }
        }
        return ids.isEmpty() ? null : ids;
    }

    /** 是否默认智能体：0=否 1=是（前端下拉预选，不自动强制应用） */
    private Integer isDefault;

    /**
     * 停用标记：0/NULL=启用，1=停用。
     * <p>与删除的区别是配置与版本历史都保留、可随时恢复。停用后对话页不可选、@/委派不可用、
     * 公开分享链接与 MCP 端点立即失效；管理列表仍对可管理者可见，否则没人能启用回来。
     * <p>默认智能体不允许停用（见 {@code AgentService.doUpdate}）：否则未指定 agentId 的
     * 会话会静默掉回全局配置，用户在界面上看不出换人了。
     */
    private Integer disabled;

    /** 创建人（登录用户 uid） */
    private String createdBy;

    /**
     * 当前请求者是否可管理（列表接口按登录态回填，仅供前端收起配置/共享/发布/删除入口；
     * 真正的判权在写路径按 ResourceVisibilityService 再走一遍，此处不做授权依据）。
     */
    @TableField(exist = false)
    private Integer manageable;

    /**
     * 公开发布状态（列表接口按 c_ai_agent_share 批量回填，仅供前端卡片标「已发布」）：
     * 1=发布中（share 行存在且 enabled=1）；0/NULL=未发布或已停用。
     * 真正的游客判权走 {@link AgentShareService#resolveGuest}，此处不做授权依据。
     */
    @TableField(exist = false)
    private Integer published;

    /**
     * 本智能体的检索开关覆盖（JSON，如 {"rerank.enabled":"false"}；null/空=跟随）。
     * <p><b>只拥有“出水”这一层</b>：是否强制关重排、给模型几条——与资料无关的场景决策。
     * 重排 = 库绑了模型才重排（选了才重排），智能体只能强制关、不能开；
     * 检索阈值 / 两路权重 / 召回量 / 重排模型与窗口归知识库（见 {@code KbParamCodec}），
     * 写在这里也不会生效：库级参数必须逐库取用，压成回合级标量会在跨库检索时丢掉各库差异。
     */
    private String queryParams;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
