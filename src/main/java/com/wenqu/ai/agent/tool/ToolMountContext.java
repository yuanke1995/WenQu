package com.wenqu.ai.agent.tool;

/**
 * 本轮的工具装配上下文（Provider 侧入参）。
 * <p>
 * 与 {@link ToolTurnContext} 的分工：那份是「工具已经要执行了，本轮状态给执行层」，本份是
 * 「还没决定挂什么，本轮条件给各族自己判」。分成两个是因为二者的信息面完全不同——装配期要读
 * 智能体配置与开关，执行期要读引用列表与 SSE 落点，合成一份就会变成又一个 86 字段的
 * TurnState 影子。
 * <p>
 * 为什么要让各族自己判：判据若分散在问答侧的装配 if 链里、又为免登录分享会话复制
 * 一遍，改一处就会忘另一处：收紧了常规分支的开关，游客分支照旧放行。
 *
 * @author yuanke
 */
public interface ToolMountContext {

    /** 本轮提问用户（技能/MCP 这类个人资产按人取） */
    String userId();

    /**
     * 本轮生效的智能体 id（没有绑定智能体时为空串）。
     * <p>用途：出站 MCP 调用的审计要回答「谁在哪个智能体里调了外部工具」——装配层能拿到 agent，
     * 但 MCP 回调是通用的，只能由装配处把身份显式传下去。工作流节点没有智能体维度，恒为空。
     */
    default String agentId() {
        return "";
    }

    /** 免登录分享会话（公开链接 /s/{token}）：身份敏感的能力对匿名访客不暴露 */
    boolean guestMode();

    /**
     * 游客轮里发布者显式授权的 MCP server 名单（空/缺=未授权，MCP 照旧整族不挂）。
     * <p>来源：分享配置的 {@code guest_mcp_servers}（发布者在发布弹窗按 server 粒度勾选，
     * 且发布时已校验「是自己登记且启用的 server」）。游客轮的 MCP 连接池按<b>发布者</b> uid
     * 解析（问答侧 userId 本来就是发布者），这份名单只是可见性收窄——名单之外的个人
     * server 照旧对游客不可见，名单之内的工具挂上后按 {@link #guestPreapproved} 免逐次审批。
     */
    default java.util.Set<String> guestMcpServers() {
        return java.util.Set.of();
    }

    /**
     * 游客轮里这个名字是否已被发布者预批（装配与执行期共用这一份判据）。
     * <p>口径：<b>只有</b> guestMode + 名单非空 + 名字像 MCP 工具三者同时成立才预批。
     * 这是安全的，因为游客轮里 MCP 回调只可能来自名单内的 server（{@code McpToolProvider}
     * 按名单收窄过）——「挂上了的 MCP 工具」与「预批的」天然同集；非游客轮恒 false，
     * 审批语义逐字不变。
     */
    default boolean guestPreapproved(String toolName) {
        return guestMode() && !guestMcpServers().isEmpty()
                && ToolFamily.looksLikeMcpTool(toolName);
    }

    /**
     * 本轮是不是<b>子智能体分支</b>（父轮派出去、跑在一条临时会话里的那一轮）。
     * <p>默认 false = 用户在对话里直接发起的轮。它为的是把一件
     * 只有分支才有的事实说清楚：<b>没有人在看那条会话</b>，所以「要等人点」的能力在分支里
     * 不是不能用，是会把这一支挂到超时——于是装配时就不该给它。
     */
    default boolean branchTurn() {
        return false;
    }

    /** 本轮是否为顶层真人用户轮（非游客/API Key/定时/工作流/评测/子智能体/成员轮/重发/插话）。 */
    default boolean directHumanTurn() {
        return false;
    }

    /** 当前智能体是否开启目标模式（与 goalService.enabledFor 同口径，默认关）。 */
    default boolean goalEnabled() {
        return false;
    }

    /**
     * 本轮已处于的工作流嵌套深度（0 = 顶层轮；工作流当工具的防环判据）。
     * <p>工作流的子智能体节点会以触发者身份起完整一轮问答，那轮若再调工作流工具（或它绑定了
     * 另一条工作流被分派）就形成递归——深度随每次嵌套 +1，到
     * {@code WorkflowToolService.MAX_WF_DEPTH} 后整族不再挂载（装配收口）且运行入口 fail-loud
     * （分派收口），两道闸同源这一个常量。默认 0 = 所有既有调用方行为逐字不变。
     */
    default int turnWfDepth() {
        return 0;
    }

    /** 全局配置开关（tool.* / webSearch.* 等，键名取自 {@link ToolDescriptor#gateKey()}） */
    boolean gateOn(String gateKey);

    /**
     * 工具总闸 {@code tool.enabled}。
     * <p>放进 {@link #gateOnFor} 而不是让每个 provider 各查一遍：装配处有一条「总闸关→一个都不挂」的
     * 提前返回，但提示词侧的能力分工段是直接问「这个工具本轮挂不挂」的。总闸不在这条判据里，
     * 就会出现「关着总闸时提示词还在教模型用 askUser」。
     */
    boolean masterOn();

    /**
     * 本轮的工具业务选择（Agent 列翻译结果，见 {@link ToolSelection}）。
     * <p>装配层与 provider 只读这一份；具体哪列映射到哪个族，在 service 层业务适配器里。
     */
    default ToolSelection selection() {
        return ToolSelection.EMPTY;
    }

    /**
     * 智能体级三态覆盖：1=强制挂、0=强制不挂、null=跟随全局。
     * <p>实现已收口到 {@link #selection()}：本方法只是给 provider 的便捷读法，不再各自持有映射。
     */
    default Integer agentFlag(ToolFamily family) {
        return selection().flag(family);
    }

    /**
     * 智能体对本族「具体项」的选择：null=未指定（本族全挂），空集=显式一个都不用。
     * <p>与 {@link #agentFlag} 是两道独立的闸：三态决定「这一族开不开」，白名单决定「这一族里挂哪几个」。
     */
    default java.util.Set<String> agentSelection(ToolFamily family) {
        return selection().selection(family);
    }

    /**
     * 三态判据：智能体显式设了 1/0 就用它，否则落到全局开关；
     * 总闸关着时恒为否（见 {@link #masterOn()}）。
     */
    default boolean gateOnFor(ToolFamily family, String gateKey) {
        if (!masterOn()){ return false; }
        Integer flag = agentFlag(family);
        if (flag != null){ return flag == 1; }
        // gateKey=null：该族没有平台级子开关，总闸开启即随智能体三态/停用名单收口
        return gateKey == null || gateKey.isBlank() || gateOn(gateKey);
    }

    /**
     * 该工具对本轮请求方是否可见：免登录分享会话只允许描述符显式声明 {@code guestAllowed} 的能力。
     * <p>游客的收窄口径是「描述符上的一个字段」，装配与游客分支读同一份判据——
     * 收紧开关时两处一起生效，不会出现只改常规分支、游客分支照旧放行。
     */
    default boolean visibleToThisTurn(ToolDescriptor descriptor) {
        return !guestMode() || (descriptor != null && descriptor.guestAllowed());
    }

    /**
     * 本族是否在「工具执行确认=off」档下被整族禁掉（沙盒与 MCP 是，联网搜索刻意不是）。
     * <p>这是同一条平台策略，看着像两个 if，其实
     * 作用在两个族上——策略归属见 {@link ToolFamily#blockedWhenApprovalOff()}。
     */
    default boolean approvalPolicyAllows(ToolFamily family) {
        if (!family.blockedWhenApprovalOff()){ return true; }
        if (approvalOff()){ return false; }
        // 「执行前确认」+ 本轮没有可应答的人 = 这一族不给：挂上去只会让这一支在审批等待里
        // 耗尽整支超时。与 off 档同一处置口径——要拦的能力让模型看不见，而不是给了再等一个不会来的答复。
        // 判据是「有没有人可答」而不是「是不是分支轮」：分支/团队成员的卡能上翻到父轮或团队面板，
        // 那是有人的；定时任务/工作流/评测/API Key 才是真的没人。
        return !(approvalAsk() && !approvalCapable());
    }

    /**
     * 本轮能不能把审批卡送到一个活人面前：网页问答、可上翻的分支、团队成员会话都可以；
     * 定时任务/工作流节点/评测/API Key/游客不行。装配期据此决定「需要确认」的能力挂不挂，
     * 执行期 {@code SpringAiToolAdapter} 用同一判据决定「问」还是「拒」。
     */
    default boolean approvalCapable() {
        return true;
    }

    /** 智能体的「工具执行确认」档位是否为 off（禁用有副作用能力） */
    boolean approvalOff();

    /** 智能体的「工具执行确认」档位是否为 ask（每次执行前等人的答复） */
    default boolean approvalAsk() {
        return false;
    }

    /**
     * 本轮的权限档位策略。
     * <p>默认 null = 本轮没有档位判定，装配不做能力面裁剪。问答侧从
     * {@code PermissionPolicyResolver} 取值后填这里，于是「挂不挂」与「执行时被不被拒」读同一份策略。
     */
    default com.wenqu.ai.agent.permission.ExecutionPolicy permissionPolicy() {
        return null;
    }

    /**
     * 档位是否允许这个工具出现在模型的工具表里。
     * <p>收紧发生在装配（模型看不见），而不是执行（点了被拒）：被档位禁掉的能力要与不存在不可区分，
     * 否则模型会反复尝试一个它本来不该知道的操作，白烧步数预算与 token。
     */
    default boolean policyAllows(ToolDescriptor d) {
        var policy = permissionPolicy();
        return policy == null || policy.allowsTool(d);
    }

    /**
     * 这个名字是否被本轮点名禁用（按名黑名单走这条，档位裁剪走 {@link #policyAllows}）。
     * <p>MCP 那族必须用它：动态工具没有静态描述符，{@code policyAllows(null)} 一律放行，
     * 于是"禁掉某个外部服务里的那一个工具"只能按名字判——名字由外部 server 自定，
     * 平台不猜它的性质，只按用户写下的名字逐字匹配。
     */
    default boolean deniesTool(String toolName) {
        var policy = permissionPolicy();
        return policy != null && policy.denies(toolName);
    }

    /**
     * 这件工具本轮开不开——<b>跨族判据的唯一汇聚点</b>，装配与提示词两侧都问它。
     * <p>落在这一层而不是各族的 {@code exposes} 里，理由与按名黑名单相同：判据按族写就迟早
     * 漏掉没重写 {@code exposes} 的那几族（检索族还因「反思轮强制暴露」直接 {@code ||} 掉了默认实现）。
     * <p>分支轮（{@link #branchTurn()}）不收 {@code viewerRequired} 的工具：提问卡在没人看的临时会话里
     * 只会把这一支挂到超时，任务清单写进去也没有人读——与其挂上去等一件永远不会发生的事，
     * 不如让模型压根看不到这个能力（与档位裁剪同一条「收窄要与不存在不可区分」的口径）。
     */
    default boolean turnAllows(ToolDescriptor d) {
        if (!policyAllows(d)){ return false; }
        // 游客轮不挂「要等人点确认」的工具：分享页没有审批卡通道（ShareChatPage 不处理
        // approval_required、服务端也没有游客审批端点），挂上去那轮只会静默等到审批超时。
        // 与「本轮没人可答」同一条口径——要拦的能力让模型看不见，而不是给了再等一个不会来的答复。
        if (guestMode() && d != null && d.requiresApproval()){ return false; }
        // 审批档是 ask、而本轮没有任何人能应答：有副作用的工具在装配期就不挂。
        // 动态族（MCP）没有描述符，由 approvalPolicyAllows 走同一判据。
        if (approvalAsk() && !approvalCapable() && d != null && d.requiresApproval()){ return false; }
        return !branchTurn() || d == null || !d.viewerRequired();
    }

    /**
     * 登记一条本轮可见降级（fail-loud：让用户看见「为什么这个能力没生效」，而不是静默少挂一个工具）。
     * <p>MCP 与技能的具体项引用会用到：智能体指定了别人的服务、或指定了自己没登记的服务，
     * 都要说出来。不说，「智能体挂了这个外部工具」就静默变成「什么都没挂」。
     */
    void degrade(String code, String message);

    /** 本工具是否在智能体本轮选中的「具体项」里（未指定=全都要，与 {@link #agentSelection} 同语义） */
    default boolean selectedByAgent(ToolFamily family, String toolName) {
        java.util.Set<String> only = agentSelection(family);
        return only == null || (toolName != null && only.contains(toolName));
    }
}
