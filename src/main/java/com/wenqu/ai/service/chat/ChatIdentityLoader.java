package com.wenqu.ai.service.chat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.AgentTurnOverride;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.User;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.service.user.UserRoleService;
import lombok.extern.slf4j.Slf4j;

/**
 * 问答轮身份/偏好/配置覆盖装载协作者：租户绑定、用户身份装载、个人配置覆盖与智能体检索开关覆盖。
 *
 * <p>从 {@link ChatService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class ChatIdentityLoader {

    private final ConfigService configService;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final UserConfigService userConfigService;
    private final AgentService agentService;

    public ChatIdentityLoader(ConfigService configService, UserMapper userMapper,
                              UserRoleService userRoleService, UserConfigService userConfigService,
                              AgentService agentService) {
        this.configService = configService;
        this.userMapper = userMapper;
        this.userRoleService = userRoleService;
        this.userConfigService = userConfigService;
        this.agentService = agentService;
    }

    /** 流水线线程是池化复用的：上一轮留下的身份/租户必须先清干净。 */
    public void resetThreadState() {
        RequestUser.clear();
        TenantContext.clear();
    }

    /** 装载本轮租户、身份、个人覆盖与智能体检索开关覆盖（顺序与旧实现一致）。 */
    public void bindTurn(String userId, String agentId, AgentTurnOverride override) {
        bindTurnTenant(userId);
        loadIdentity(userId);
        // 个人配置覆盖（schema personal 字段）：随身份一次性载入，本轮内 configService.get 对
        // 标了 personal 的字段优先读个人值。当前 schema 里没有这类字段，
        // 这一层作为配置四档的通用机制保留，将来再有个人可覆盖项时不必重铺。
        // 与身份同生命周期：池化线程复用，finally 必须清（否则下一轮会带着上一轮用户的偏好）
        configService.putUserOverrides(userConfigService.overrides(userId));
        // 智能体检索开关覆盖（c_ai_agent.query_params）：本轮绑定的智能体只决定“这一轮怎么用检索”
        // （是否重排），阈值/权重归知识库、由检索层逐库生效，不在这里压成回合级标量。
        // 装在与个人覆盖同一段、同一生命周期——下面的 finally 早就在清它。
        // 优先级：显式覆盖(此处) > 个人覆盖 > 全局默认。
        loadAgentQueryOverrides(agentId, override);
    }

    /** 清理本轮身份/租户/覆盖（池化线程复用必须清）。 */
    public void clearTurnState() {
        // 身份与租户同生命周期：池化线程复用，必须清，否则下一轮会带着上一轮的身份
        // 判可见性、带着上一轮的租户去过滤别人的行（跨租户串读）。
        TenantContext.clear();
        RequestUser.clear();
        // 智能体检索开关的作用域覆盖随本轮结束清除（ThreadLocal，池化线程复用必须清，
        // 否则下一轮请求会继承上一轮智能体的检索开关）
        configService.clearOverride();
        configService.clearUserOverrides();
    }

    /** 个人偏好用户行（含三类个人默认模型）；SYSTEM/空 uid/查询失败返回 null（全部走空语义） */
    User loadPrefUser(String userId) {
        if (userId == null || userId.isBlank() || RequestUser.SYSTEM.equals(userId)) {
            return null;
        }
        try {
            return userMapper.selectById(userId);
        } catch (Exception e) {
            log.debug("[PREF] 个人偏好加载失败（视为未配置）: {}", e.getMessage());
            return null;
        }
    }

    /** 模型解析所需的角色：有用户档案按档案角色，否则取当前线程角色。 */
    String roleOf(User prefUser) {
        return prefUser != null ? userRoleService.primaryRole(prefUser.getUid()) : RequestUser.role();
    }

    /**
     * 解析智能体检索参数 JSON → 覆盖表；**白名单之外的键一律丢弃**（防止借参数覆盖改到无关配置），
     * 解析失败只忽略该来源、不中断问答。
     */
    private Map<String, String> parseQueryParams(String json) {
        Map<String, String> ov = new LinkedHashMap<>();
        if (json == null || json.isBlank()){ return ov; }
        try {
            Map<String, Object> m = JSON.parseObject(json);
            if (m == null){ return ov; }
            for (Map.Entry<String, Object> e : m.entrySet()) {
                if (e.getKey() == null || e.getValue() == null){ continue; }
                if (!ChatService.AGENT_QUERY_PARAM_KEYS.contains(e.getKey())) {
                    // 白名单之外一律丢弃：阈值/召回量归知识库、重排模型归库主，历史 JSON 里的
                    // 迁出键与真正的非法键同等处理，不再为存量数据保留静默放行分支
                    log.warn("[AGENT] 检索参数键不在白名单内，已忽略: {}", e.getKey());
                    continue;
                }
                String v = String.valueOf(e.getValue()).trim();
                if (!v.isEmpty()){ ov.put(e.getKey(), v); }
            }
        } catch (Exception e) {
            log.warn("[AGENT] 检索参数解析失败（忽略该来源，使用上层配置）: {}", e.getMessage());
        }
        return ov;
    }

    /**
     * 把本轮智能体的检索开关覆盖装进 {@link ConfigService} 的线程作用域覆盖层。
     * <p>来源是 {@code c_ai_agent.query_params}，白名单见 {@link ChatService#AGENT_QUERY_PARAM_KEYS}——
     * 当前只有 {@code rerank.enabled}，且仅显式 {@code false}（强制关）有语义：
     * 重排本就是「库绑了模型才重排」，智能体只能关、不能开。检索阈值/权重归知识库，由
     * {@link KbRetrievalParamService} 逐库生效，<b>不再经这里装载</b>：
     * 库级参数必须按库取用，压成回合级标量会在跨库检索时丢掉各库差异。
     * <p><b>无智能体绑定 / 参数为空时不装载</b>——留着 {@code OVERRIDE} 为空，检索便一路读全局设置，
     * 与「null/空=全部继承全局设置」的字段口径一致。清理由本轮 finally 的
     * {@code clearOverride()} 负责，本方法不自行清理（它在引擎跑完整轮之前不能撤）。
     */
    private void loadAgentQueryOverrides(String agentId, AgentTurnOverride override) {
        if (agentId == null || agentId.isBlank()){ return; }
        Agent bound;
        try {
            bound = agentService.resolveForTurn(agentId, override);
        } catch (Exception e) {
            log.warn("[AGENT] 智能体检索开关装载失败（本轮按全局设置检索）: agent={} err={}",
                    agentId, e.getMessage());
            return;
        }
        if (bound == null){ return; }
        Map<String, String> ov = parseQueryParams(bound.getQueryParams());
        if (ov.isEmpty()){ return; }
        configService.putOverrides(ov);
        log.info("[AGENT] 本轮装载智能体检索开关覆盖: agent={} keys={}", agentId, ov.keySet());
    }

    /**
     * 在流水线线程内装载本轮用户身份（uid / 部门 / 角色），供检索的文档可见性过滤按**真实用户**判定。
     * <p>背景：问答流水线跑在独立线程池、没有请求上下文，而 {@code HybridRetrievalService} 的
     * 库门下推（{@code loadVisibleKbIds}）与文档可见性晚绑定（{@code loadVisibleDocIdsOfHits}）
     * 都从 {@code RequestUser} 取身份 ⇒ 只会拿到 SYSTEM。其后果是：配了共享范围
     * （{@code access_level=department/user}）的文档，对**包括被授权者在内**的所有人都判为不可见并被过滤——
     * 也就是"共享给我、或我自己限定范围的资料，在问答里检索不到"。
     * <p>身份从用户档案读，与调用线程无关：网页问答（Tomcat 线程）与定时任务（池线程，uid 由参数传入）
     * 走同一来源；代价是每轮多一次用户表主键查询（与 runChat 内取个人偏好那次同表主键查询同一量级）。
     *
     * @return 是否已装载（未装载时调用方不需要清理）
     */
    private boolean loadIdentity(String userId) {
        if (userId == null || userId.isBlank()
                || RequestUser.SYSTEM.equals(userId)) {
            // SYSTEM / 空 uid 没有可装载的用户档案，保持无身份
            return false;
        }
        try {
            User u = userMapper.selectById(userId);
            if (u == null){ return false; }
            RequestUser.set(u.getUid(), u.getDepartmentId(), userRoleService.rolesOf(u.getUid()));
            return true;
        } catch (Exception e) {
            // 装载失败按 SYSTEM 继续（不打断问答），但必须留痕：否则又变成"共享资料检索不到"且无迹可查
            log.warn("[FAIL-LOUD] 流水线线程装载用户身份失败（本轮检索可见性按 SYSTEM 判定）uid={}: {}",
                    userId, e.getMessage());
            return false;
        }
    }

    /**
     * 按本轮用户显式绑定租户（行级过滤的圈定依据）。
     * <p>
     * 为什么不能只靠 {@link TenantContext#current()} 惰性解析：那份解析结果
     * 会缓存在池化线程上（同一线程下一轮换一个租户的用户时仍命中上一轮的租户），于是
     * 「写进去的行」与「查的时候用的租户」对不上——症状是随机出现「会话行不可用」这类
     * 明明刚建好、却查不到的错。显式绑定把租户钉死在本轮用户身上。
     * <p>
     * 解析失败（账号无归属/查询异常）不打断问答：留空即不注入租户谓词，退回旧口径。
     */
    private void bindTurnTenant(String userId) {
        if (userId == null || userId.isBlank()
                || RequestUser.SYSTEM.equals(userId)) {
            return;
        }
        try {
            String tenant = TenantContext.resolveFor(userId);
            if (tenant != null && !tenant.isBlank()) {
                TenantContext.bind(tenant);
            }
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 流水线线程绑定租户失败（本轮行级过滤按未绑定处理）uid={}: {}",
                    userId, e.getMessage());
        }
    }
}
