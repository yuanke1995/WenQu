package com.wenqu.ai.config;

import java.util.LinkedHashMap;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.context.annotation.Configuration;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.openapi.OpenApiRegistry;
import com.wenqu.ai.openapi.RequestIdFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.org.RoleService;
import lombok.RequiredArgsConstructor;

/**
 * 内部鉴权拦截器：三层控制
 * <ol>
 *   <li>API Key 认证：带对 X-Api-Key 且命中问答白名单 → 放行（管理端点不放行）</li>
 *   <li>登录门禁：除登录引导端点、游客分享、租户申请与沙盒回调外须持有效登录令牌</li>
 *   <li>权限模型（RBAC）：白名单只放显式公开通道；其余端点按「端点 → 授权点 → 角色绑定」
 *       判定，管理员级角色展开为全量 allow（仍受 deny 约束），未授权 403 fail-closed
 *       （判定见 {@link com.wenqu.ai.service.org.RoleService}）</li>
 * </ol>
 * <p>登录鉴权由 {@link UserContextInterceptor} 解析 Authorization: Bearer JWT 完成；
 * 除登录引导端点（login/first-run/initialize/logout）等公开通道外均需有效登录令牌。
 * 身份只认登录令牌，不接受任何客户端自报的用户标识请求头。</p>
 *
 * @author yuanke
 */
@Configuration
@RequiredArgsConstructor
public class SecurityConfig implements WebMvcConfigurer {

    private final ObjectMapper objectMapper;
    private final ApiKeyService apiKeyService;
    private final UserContextInterceptor userContextInterceptor;
    private final DeploymentGuard deploymentGuard;
    private final RoleService roleService;
    private final OpenApiRegistry openApiRegistry;

    /** 请求属性名：本次请求通过 API Key 认证（权限固定为问答链路，不参与管理员判定） */
    public static final String ATTR_API_KEY_ID = "ai.apiKeyId";

    /**
     * SCIM 2.0 入站路径（机器凭据，RFC 7644）：整条拦截链豁免——凭据是认证源专属 Bearer
     * （非用户 JWT、非 API Key），鉴权在 {@code ScimService.authenticate} 逐入口强校验，
     * 认不出即 401。挂 /api/ai/scim/** 刻意避开 /api/ai/auth/ 前缀（auth 前缀走精确枚举）。
     */
    private static boolean isScimEndpoint(String path) {
        return path != null && path.startsWith("/api/ai/scim/");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 身份先行：解析登录令牌 → RequestUser（ThreadLocal）；AccessControlInterceptor 后续据「是否已登录」与角色判定
        registry.addInterceptor(userContextInterceptor)
                .addPathPatterns("/api/**");
        // 标准档企业端点直接 404：先于角色判定，避免标准档管理员从错误码看出平台还藏着什么能力
        registry.addInterceptor(new EnterpriseOnlyInterceptor(deploymentGuard))
                .addPathPatterns("/api/**");
        registry.addInterceptor(new AccessControlInterceptor())
                .addPathPatterns("/api/**");
    }

    /**
     * 普通用户问答端点白名单判断：白名单内无需管理员；其余（文档/配置/评估/看板/索引/知识管理等）默认需管理员。
     * <p>
     * 白名单 = 问答链路的最小闭环：
     * chat、会话（列表/新建/历史/删除/置顶收藏/重命名/批量/组删除撤销）、聊天附件上传（按 uid 隔离落盘）、
     * 反馈提交、站内通知（铃铛：列表/未读数/已读，按 uid 过滤）、
     * 引用溯源（GET 单个知识块详情）、公开运行时配置（GET /config/public）、身份查询（/auth/me）、
     * 对话页智能体下拉（GET /agent/available，只读精简字段）。
     */

    /**
     * 显式公开端点集（白名单的唯一形态）：设计上的公开通道<b>逐条列名</b>，
     * 不许前缀通配——这是「看着像同一段就被漏掉自动放行」的结构性收口。
     * 与 {@link #isPublicUserEndpoint}（API Key 的问答白名单）的区别：
     * 这里只放"没有登录态/没有角色语义也必须可达"的通道；普通用户的能力全部走角色授权点。
     */
    public static boolean isPublicChannelEndpoint(String method, String path) {
        if (method == null || path == null){ return false; }
        // SCIM 2.0 入站：认证源专属 Bearer，鉴权在 ScimService 逐入口强校验
        if (isScimEndpoint(path)){ return true; }
        // 登录引导：登录前可达，逐条列在 isAuthBootstrapEndpoint
        if (isAuthBootstrapEndpoint(method, path)){ return true; }
        if (isGuestChannelEndpoint(method, path)){ return true; }
        if (isPublicInfraEndpoint(method, path)){ return true; }
        return isPublicReadEndpoint(method, path);
    }

    private static boolean isGuestChannelEndpoint(String method, String path) {
        // 身份回显：所有登录用户都可查自己（/auth/me 未必在登录引导清单里，显式单列）
        if ("GET".equals(method) && "/api/ai/auth/me".equals(path)){ return true; }
        // 游客分享通道：分享 token 即凭据
        if (isShareGuestEndpoint(path)){ return true; }
        // 工作流 webhook 入站：令牌即凭据（POST /api/ai/v1/workflows/webhook/{token}），
        // 与游客分享同一形态——逐条列名放行，资源级校验在 WorkflowService.runByWebhook
        if (isWorkflowWebhookEndpoint(method, path)){ return true; }
        // 租户开通申请：免登录的唯一写入端点（精确 POST）
        if (isTenantApplyEndpoint(method, path)){ return true; }
        // 租户邀请落地页：token 即凭据（GET 预览 / POST 注册），按 IP 限流在控制器内
        if (isJoinEndpoint(method, path)){ return true; }
        // 沙盒脚本回调：一次性运行凭据
        if (isSandboxCallbackEndpoint(method, path)){ return true; }
        return false;
    }

    private static boolean isPublicInfraEndpoint(String method, String path) {
        // 本机执行器通道与授权码配对：执行器用设备令牌/配对码自证（无登录态），见 isExecutorEndpoint
        if (isExecutorEndpoint(path)){ return true; }
        // 开放契约文档：机器可读，集成方不必先持有 Key 才能读契约
        if (isPublicContractEndpoint(method, path)){ return true; }
        return false;
    }

    private static boolean isPublicReadEndpoint(String method, String path) {
        // 公开只读：运行时公开配置、对话页智能体下拉（脱敏只读）
        if ("GET".equals(method) && ("/api/ai/config/public".equals(path)
                || "/api/ai/agent/available".equals(path))) { return true; }
        // 帮助中心（官方内置手册，只读；入口是全局悬浮按钮，所有角色可用）
        if ("GET".equals(method) && ("/api/ai/manual/documents".equals(path)
                || path.matches("/api/ai/manual/documents/[^/]+/content"))) { return true; }
        return false;
    }

    public static boolean isPublicUserEndpoint(String method, String path) {
        if (method == null || path == null){ return false; }
        if (isSessionEndpoint(path)){ return true; }
        // 分享管理 / 个人记忆 / 消息分组：个人资产面板端点，见 isPersonalAssetEndpoint
        if (isPersonalAssetEndpoint(path)){ return true; }
        if (isChatCoreEndpoint(method, path)){ return true; }
        // 知识库 / 文档 / 智能体对普通用户开放**自建自管**（用户数据隔离由
        // ResourceVisibilityService 在 Controller 内做资源级判定：创建者=可管理、他人按共享范围、
        // 知识库对他人封顶只读）。这里按端点精确放行；不匹配的（如 /agent/{id}/default 设默认、
        // /document/stats 命中统计、/knowledge/list 知识块批量）仍走管理员判定，fail-closed。
        if (isKbOrDocEndpoint(method, path) || isAgentSelfEndpoint(method, path)){ return true; }
        if (isSelfServiceEndpoint(method, path)){ return true; }
        // 对话斜杠命令（chat:use）：目录/执行只作用于登录用户自己的会话，归属由 Service 层按 uid 校验
        if (isSlashCommandEndpoint(method, path)){ return true; }
        return isPublicResourceEndpoint(method, path);
    }

    /** 斜杠命令端点：精确列名（不给前缀通配，新端点自动免 RBAC 的老路不走）。 */
    private static boolean isSlashCommandEndpoint(String method, String path) {
        if ("GET".equals(method) && "/api/ai/slash-commands".equals(path)){ return true; }
        return "POST".equals(method) && "/api/ai/slash-commands/execute".equals(path);
    }

    /** 会话管理（含全部方法：GET/DELETE/PUT/POST） */
    private static boolean isSessionEndpoint(String path) {
        return path.equals("/api/ai/session") || path.startsWith("/api/ai/session/")
                || path.equals("/api/ai/sessions") || path.startsWith("/api/ai/sessions/");
    }

    private static boolean isChatCoreEndpoint(String method, String path) {
        if ("POST".equals(method) && path.equals("/api/ai/chat")){ return true; }
        // 问答链路的其余端点（附件/停止/插话/接流/审批卡/提问卡/目标模式）：见 isChatFlowEndpoint
        if (isChatFlowEndpoint(method, path)){ return true; }
        if ("POST".equals(method) && path.equals("/api/ai/feedback")){ return true; }
        return false;
    }

    private static boolean isSelfServiceEndpoint(String method, String path) {
        if (isAccountSelfEndpoint(method, path)){ return true; }
        if (isUserSelfServiceEndpoint(method, path)){ return true; }
        if (isStatsOrAnnouncementEndpoint(method, path)){ return true; }
        // 技能/市场/MCP/供应商/个人偏好：自助资产端点（归属按登录 uid），见 isSelfAssetEndpoint
        if (isSelfAssetEndpoint(method, path)){ return true; }
        return false;
    }

    private static boolean isAccountSelfEndpoint(String method, String path) {
        if (path.equals("/api/ai/auth/me")){ return true; }
        // 登录鉴权相关端点不要求管理员（登录门禁另判：见 isAuthBootstrapEndpoint）。
        // 登录鉴权相关端点按精确枚举放行，不对 /api/ai/auth/** 前缀整体放行——
        // 前缀放行会让新增端点自动对全体登录用户免 RBAC，属于「看着像同一段就被漏掉自动放行」的形状。
        // 登录前可达的端点逐条列在 isAuthBootstrapEndpoint（含 /auth/me）。
        if (isAuthBootstrapEndpoint(method, path)){ return true; }
        if ("GET".equals(method) && path.equals("/api/ai/config/public")){ return true; }
        // 对话页智能体下拉：只读精简列表（不含提示词/知识库范围等管理配置），问答用户可用；
        // 管理端 /api/ai/agent/list 等仍走管理员判定。
        if ("GET".equals(method) && path.equals("/api/ai/agent/available")){ return true; }
        return false;
    }

    private static boolean isUserSelfServiceEndpoint(String method, String path) {
        // 个人资料自助：头像上传 / 通知邮箱 / 首登引导状态——数据一律取登录 uid，只作用于本人。
        // 这三条与 self:preference 授权点整组绑定，漏放行会让普通用户的
        // 偏好、设置、侧栏布局一起 403（授权点粒度整组进出的连带效应）。
        if ("POST".equals(method) && path.equals("/api/ai/user/avatar")){ return true; }
        if ("PUT".equals(method) && path.equals("/api/ai/user/email")){ return true; }
        if ("GET".equals(method) && path.equals("/api/ai/tenant/onboarding")){ return true; }
        return false;
    }

    private static boolean isStatsOrAnnouncementEndpoint(String method, String path) {
        // 个人用量（stats:self）：只读本人台账（uid 取登录态）。/analytics/* 仍在 stats:read（管理面）。
        if ("GET".equals(method) && path.equals("/api/ai/stats/usage")) {
            return true;
        }
        // 平台公告的**用户侧**（announcement:self）：生效公告横幅 + 标记本人已读。
        // 公告管理清单/发布/下线仍在 ops:read 与 ops:manage（管理面）。
        if ("GET".equals(method) && path.equals("/api/ai/ops/announcement/active")){ return true; }
        if ("POST".equals(method) && path.matches("/api/ai/ops/announcement/[^/]+/read")){ return true; }
        return false;
    }

    private static boolean isPublicResourceEndpoint(String method, String path) {
        if (isPersonalExecutorEndpoint(method, path)){ return true; }
        if (isKnowledgeIoSelfEndpoint(method, path)){ return true; }
        if (isUserOwnedPrefixEndpoint(path)){ return true; }
        return isShareOrManualEndpoint(method, path);
    }

    private static boolean isPersonalExecutorEndpoint(String method, String path) {
        // 本机执行器（个人资产，executor:self）：设备清单 / 目录浏览 / 原生选目录 / 撤销设备，
        // 归属一律按 RequestUser.uid() 校验（别人的设备既看不到也撤不掉）。
        if (path.equals("/api/ai/executor/devices") || path.equals("/api/ai/executor/browse")
                || path.equals("/api/ai/executor/pick-dir")
                // 本机 OpenSSH 别名（同一授权点 executor:self，个人资产）
                || path.equals("/api/ai/executor/ssh-aliases")
                || path.equals("/api/ai/executor/ssh-alias") || path.startsWith("/api/ai/executor/ssh-alias/")
                || ("DELETE".equals(method) && path.matches("/api/ai/executor/device/[^/]+"))) { return true; }
        // 浏览器推送订阅（个人资产，webpush:manage）：订阅句柄与测试推送都只针对登录本人
        if (path.equals("/api/ai/webpush/config") || path.equals("/api/ai/webpush/keys")
                || path.equals("/api/ai/webpush/subscribe") || path.equals("/api/ai/webpush/unsubscribe")
                || path.equals("/api/ai/webpush/test")) { return true; }
        return false;
    }

    private static boolean isKnowledgeIoSelfEndpoint(String method, String path) {
        // 知识库导入导出：只作用于可管理的知识库（KnowledgeBaseService 内按归属校验）
        if ("GET".equals(method) && path.matches("/api/ai/kb/[^/]+/export")){ return true; }
        if ("POST".equals(method) && path.matches("/api/ai/kb/[^/]+/import")){ return true; }
        // 知识块：预览/搜索/编辑对「文档可读/可管理」的普通用户开放——资源级判定在
        // KnowledgeController 内做（文档可读=列块与搜索命中，文档可管=改块删块；全局搜索按可见文档过滤）。
        // /knowledge/unmatched（无命中问题分析）与 POST /knowledge（手动补块）仍仅管理员。
        if (path.startsWith("/api/ai/knowledge/") && !path.equals("/api/ai/knowledge/unmatched")){ return true; }
        return false;
    }

    private static boolean isUserOwnedPrefixEndpoint(String path) {
        // 产物交付（我的产物）：普通用户可看/删**自己的**产物（ArtifactController 内按 uid 归属校验，
        // 管理员可越权）；文件下载走 /artifacts/** 签名地址，不经过本拦截器。
        if (matchesPathOrSubtree(path, "/api/ai/artifact")){ return true; }
        // 工作区容器（个人资产）：每个登录用户只看/管**自己的**工作区（WorkspaceController 内一律按
        // RequestUser.uid() 过滤）。与产物同口径——工作区不是权限边界，它只是归属与过滤维度。
        if (matchesPathOrSubtree(path, "/api/ai/project")){ return true; }
        // 定时执行智能体（个人资产）：每人管自己的任务（ScheduledJobController 内按 uid 归属校验）
        if (matchesPathOrSubtree(path, "/api/ai/scheduled")){ return true; }
        // 智能体评测（个人资产线，同 /scheduled 口径）：读端点要求智能体对当前用户可读（含共享范围），
        // 写端点与「运行回归」要求可管理（谁建归谁）——归属校验收在 AgentEvalService 的
        // mustReadable / mustManageable，这里只按端点放行
        if (matchesPathOrSubtree(path, "/api/ai/agent-eval")){ return true; }
        // API 密钥（个人资产）：登录用户自管自己的 Key——普通用户签发即绑本人，
        // 列表按共享范围过滤、改动走 ensureManageable（资源级判定在 ApiKeyService 内做）。
        // 这组端点同时在 isKeyDeniedEndpoint 内：Key 本身不能管理 Key（否则一把泄露的 Key
        // 能给自己签发续命、改绑定换身份）
        if (matchesPathOrSubtree(path, "/api/ai/api-key")){ return true; }
        // 站内通知（铃铛，个人资产）：列表/未读数/标记已读——接收人一律取登录 uid（NotificationController 内过滤），
        // 每人只看得到并只操作得了自己的通知，所有角色可用
        if (matchesPathOrSubtree(path, "/api/ai/notification")){ return true; }
        // 沙盒目录浏览（个人资产）：scope=(sessionId,uid)，sandboxId 由二者派生——探别人的会话 id
        // 只会按自己的 uid 派生 sandboxId，天然探不到别人的容器；开关 tool.sandbox.enabled 关闭时控制器 fail-closed
        if (matchesPathOrSubtree(path, "/api/ai/sandbox")){ return true; }
        // 工作流（个人资产）：未发布的工作流仅创建者本人可见可管（WorkflowService 按 uid 归属校验；发布后按共享语义启用共享）
        if (matchesPathOrSubtree(path, "/api/ai/workflow")){ return true; }
        // 工作流凭据（个人资产）：http 节点以 {{credential:名称}} 引用；值加密落库、出参脱敏，
        // 控制器一律按 RequestUser.uid() 过滤（看不到也改不了别人的），故与技能/MCP 同口径不要求管理员
        if (matchesPathOrSubtree(path, "/api/ai/credential")){ return true; }
        return false;
    }

    private static boolean isShareOrManualEndpoint(String method, String path) {
        // 智能体公开分享（游客通道）：免登录，token 即凭据（/s/{token} 的后端 API）
        if (isShareGuestEndpoint(path)){ return true; }
        // 租户开通申请：免登录的公开写入端点（精确路径 + 仅 POST，不给前缀），
        // 与上面游客分享同一形态——没有登录态也就没有角色，RBAC 这一层必须显式放过它
        if (isTenantApplyEndpoint(method, path)){ return true; }
        // 帮助中心（官方内置手册，只读）：数据源为全员只读的内置库，且 ManualController 只暴露手册篇目，
        // 登录即可读——入口是前端右下角全局悬浮按钮，所有角色都要能用
        if ("GET".equals(method) && (path.equals("/api/ai/manual/documents")
                || path.matches("/api/ai/manual/documents/[^/]+/content"))) { return true; }
        return false;
    }

    private static boolean matchesPathOrSubtree(String path, String base) {
        return path.equals(base) || path.startsWith(base + "/");
    }

    /**
     * API Key 身份**不允许**碰的端点：问答白名单里的「账号自服务与能力配置面」那一段。
     * <p>
     * 为什么要在问答白名单之外再窄一层：Key 一旦设了代表账号，下游一切按那个账号走——
     * 而问答白名单的口径是「普通用户能不能用这个功能」，那个账号在界面里当然能改自己的密码、
     * 配自己的技能与 MCP、清空自己的会话。这些能力对**坐在浏览器前的那个人**是对的，
     * 对**一把贴在配置文件里的长期密钥**就是另一回事：泄露一把 Key 等于能改掉那个账号的密码。
     * <p>
     * 判据方向要说清：这里是「白名单 ∩ 非拒绝名单」，所以将来问答白名单里新增端点会**自动**
     * 对 Key 开放。新增端点的人要么把它同时列进这里，要么就接受它对集成方可见——
     * 拒绝名单只有 8 条，比再造一份 30 条的允许名单更容易核对。
     */
    private static boolean isKeyDeniedEndpoint(String method, String path) {
        if (path == null){ return true; }
        // Key 管理本身（登录用户的自服务端点）：带 Key 的调用方不能列 Key /
        // 签发 Key / 改代表账号——否则一把泄露的 Key 能给自己签发续命，还能改绑定换身份
        if (matchesPathOrSubtree(path, "/api/ai/api-key")){ return true; }
        // 账号自服务：改密、资料、偏好、系统设置
        if (matchesPathOrSubtree(path, "/api/ai/user")){ return true; }
        if (path.equals("/api/ai/auth/me")){ return false; }// 只读身份回显，集成方拿它自检代表账号是否正确// 只读身份回显，集成方拿它自检代表账号是否正确
        if (isKeyCapabilityDeniedEndpoint(path)){ return true; }
        // 资源破坏性动作与共享管理：会话可以建、可以读、可以问，但不能删别人的历史
        if (matchesPathOrSubtree(path, "/api/ai/session-shares")){ return true; }
        if (isKeySessionDeleteDenied(method, path)){ return true; }
        // 智能体写与发布/分享配置（Key 不该能改代表账号的智能体或共享口子）
        if (isKeyAgentMutationDenied(method, path)){ return true; }
        return false;
    }

    /**
     * 智能体写端点（创建/编辑/删除/回滚/导入）与发布/分享：API Key 只做问答与只读，
     * 不能改提示词、加 httpTools 或删改智能体——否则一把泄露的 Key 就能把后门写进配置里长期生效。
     */
    private static boolean isKeyAgentMutationDenied(String method, String path) {
        if (!"GET".equalsIgnoreCase(method) && matchesPathOrSubtree(path, "/api/ai/agent")){ return true; }
        return path.startsWith("/api/ai/agent/") && (path.endsWith("/publish") || path.contains("/share"));
    }

    private static boolean isKeyCapabilityDeniedEndpoint(String path) {
        // 能力配置面：技能、MCP、内置工具、市场、定时任务、凭据、工作流编排、对话斜杠命令
        if (matchesPathOrSubtree(path, "/api/ai/skill")){ return true; }
        if (matchesPathOrSubtree(path, "/api/ai/mcp")){ return true; }
        if (matchesPathOrSubtree(path, "/api/ai/market")){ return true; }
        if (matchesPathOrSubtree(path, "/api/ai/scheduled")){ return true; }
        // 智能体评测（跑一轮=两次真实模型调用，批量就是一份账单）：Key 不开放，防一把泄露的 Key
        // 烧光代表账号的额度；界面内评测走登录态且用例数有上限
        if (matchesPathOrSubtree(path, "/api/ai/agent-eval")){ return true; }
        // 对话斜杠命令（改会话状态/团队开关）：Key 只开放问答链路，不代用户敲命令
        if (matchesPathOrSubtree(path, "/api/ai/slash-commands")){ return true; }
        if (matchesPathOrSubtree(path, "/api/ai/credential")){ return true; }
        return false;
    }

    private static boolean isKeySessionDeleteDenied(String method, String path) {
        if (!"DELETE".equals(method)){ return false; }
        return matchesPathOrSubtree(path, "/api/ai/session")
                || matchesPathOrSubtree(path, "/api/ai/sessions");
    }

    /** 是否为登录鉴权相关端点（不允许 API Key 访问：凭据语义不同） */
    private static boolean isAuthEndpoint(String path) {
        return path != null && path.startsWith("/api/ai/auth/");
    }

    /**
     * 知识库 / 文档的自建自管端点（普通用户可访问；资源级权限由 Controller 内判定）。
     * <p>刻意排除：{@code /document/stats}（全库命中统计）等跨资源的管理视图，仍仅管理员；
     * {@code /document/queue/stats} 是全局解析队列计数（无用户数据），供普通用户的文档页展示。</p>
     */
    private static boolean isKbOrDocEndpoint(String method, String path) {
        if (path == null || method == null){ return false; }
        // 管理面：命中即拒（逐条列名，不给通配留缝）
        if (isKbOrDocAdminEndpoint(path)){ return false; }
        if (path.equals("/api/ai/document/queue/stats")){ return true; }
        // 知识库：本体 / 列表 / 文档归属 / 导入导出
        if (isKbEndpoint(path)){ return true; }
        // 文档：上传 / 链接导入 / 列表 / 批量 / 回收站（恢复与清理）——均为自建自管范围
        if (isDocumentEndpoint(path)){ return true; }
        // 单个文档的多段动作：逐个列名（rollback 属管理面 document:admin，刻意不在此表）
        if (path.matches("/api/ai/document/[^/]+/(source|versions|status|share|reparse"
                + "|backfill-descriptions|refresh-config|tags|restore|purge)")) { return true; }
        if (path.matches("/api/ai/document/queue/task/[^/]+")){ return true; }
        // 单个文档：GET 详情 / DELETE 删除——id 不透明，归属与共享范围在服务层判定
        if (path.matches("/api/ai/document/[^/]+")){ return true; }
        return false;
    }

    private static boolean isKbOrDocAdminEndpoint(String path) {
        return path.equals("/api/ai/document/stats") || path.equals("/api/ai/document/health")
                || path.equals("/api/ai/document/vector-diagnose")
                || path.equals("/api/ai/document/rebuild-kb");
    }

    private static boolean isKbEndpoint(String path) {
        return path.equals("/api/ai/kb") || path.equals("/api/ai/kb/list")
                || path.matches("/api/ai/kb/doc/[^/]+")
                || path.matches("/api/ai/kb/[^/]+/export")
                || path.matches("/api/ai/kb/[^/]+/import")
                || path.matches("/api/ai/kb/[^/]+");
    }

    private static boolean isDocumentEndpoint(String path) {
        return path.equals("/api/ai/document") || path.equals("/api/ai/document/list")
                || path.equals("/api/ai/document/upload") || path.equals("/api/ai/document/upload/batch")
                || path.equals("/api/ai/document/import-url")
                || path.equals("/api/ai/document/batch/delete") || path.equals("/api/ai/document/batch/reparse")
                || path.equals("/api/ai/document/batch/status")
                || path.equals("/api/ai/document/queue/dead")
                || path.equals("/api/ai/document/recycle") || path.equals("/api/ai/document/recycle/purge")
                || path.equals("/api/ai/document/recycle/batch/restore")
                || path.equals("/api/ai/document/recycle/batch/purge");
    }

    /**
     * 智能体的自建自管端点。刻意排除：{@code /{id}/default}（设默认是全局动作，影响所有人的下拉预选，
     * 仅管理员）；{@code /available}（本就公开，且在更早的白名单分支已放行）。
     * <p><b>按方法逐条列，不用不区分方法的通配。</b>原来这条是
     * {@code path.matches("/api/ai/agent/[^/]+")} 一把抓，任何方法（POST/PUT/DELETE）落在
     * 「/api/ai/agent/任意单段」上都算自建自管端点——今天没有对应的写路由所以没暴露成问题，
     * 但它等于给以后新增的单段写端点默认放行给全体登录用户。这在本仓库是有过教训的形状：
     * {@code /document/vector-diagnose}、{@code /document/rebuild-kb} 就必须显式排除，
     * 否则「看着像同一段」就被漏掉自动放行了（见 isKbOrDocEndpoint 的注释）。
     * <p>PUT/DELETE 的 {@code /api/ai/agent/{id}} 仍按形状放行：id 是不透明串、无法枚举，
     * 归属判定在服务层（创建者或共享 manage 命中，看不见的智能体当不存在）。
     */
    private static boolean isAgentSelfEndpoint(String method, String path) {
        if (path == null || method == null){ return false; }
        switch (method) {
            case "GET":
                return path.equals("/api/ai/agent/list") || path.equals("/api/ai/agent/sub")
                        // 能力名册（内置工具中文名唯一来源，登录用户配置智能体时要读）
                        || path.equals("/api/ai/agent/tool-catalog")
                        // 权限档位名册（同上：配置智能体是普通用户也在做的事，档位选项与「管理员有没有放开
                        // 这一档」都由它下发；漏在这一表里的症状是普通用户打开配置页只看到「加载失败 + 重试」）
                        || path.equals("/api/ai/agent/permission-presets")
                        // 「跟随默认」当前是什么值：与上面两份同属配置页的读侧元数据，
                        // 漏放行的症状是普通用户界面上只剩「跟随系统默认」五个字、不知道默认是哪一档
                        || path.equals("/api/ai/agent/config-defaults")
                        // 可咨询智能体清单（对话页「问其他智能体」下拉的数据源，只读精简字段）
                        || path.equals("/api/ai/agent/consultable")
                        || path.matches("/api/ai/agent/[^/]+/versions")
                        || path.matches("/api/ai/agent/[^/]+/publish");
            case "POST":
                return path.equals("/api/ai/agent") || path.equals("/api/ai/agent/batch-delete")
                        || path.equals("/api/ai/agent/http-tools/preview")
                        || path.matches("/api/ai/agent/[^/]+/rollback")
                        || path.matches("/api/ai/agent/[^/]+/publish");
            case "PUT":
                return path.matches("/api/ai/agent/[^/]+") || path.matches("/api/ai/agent/[^/]+/share");
            case "DELETE":
                return path.matches("/api/ai/agent/[^/]+") || path.matches("/api/ai/agent/[^/]+/publish");
            default:
                return false;
        }
    }

    /**
     * 游客分享端点（公开链接 /s/{token} 的后端 API）：免登录可访问。
     * 安全面收窄在 {@code ShareController} 与 ChatService 游客模式内做：
     * token 校验 + IP 限流 + 工具白名单收窄（沙盒/产物/MCP/技能不暴露）。
     */
    /**
     * 租户开通申请：免登录的唯一<b>写入</b>端点，只此一条路径，不给前缀。
     * <p>它免的是登录门禁，不是所有约束：控制器里不读任何用户态数据、按 IP 限流、
     * 字段全量校验，且提交后只是待审记录——真正的开通动作在平台级管理员手里。
     * <p>同一族里还有三个只读辅助端点（标识可用性 / 进度查询 / 重提预填）、
     * 材料上传与邀请式开通的预览/接受；全部按精确路径枚举，不做前缀放行。
     */
    private static boolean isTenantApplyEndpoint(String method, String path) {
        if (path == null){ return false; }
        if ("POST".equalsIgnoreCase(method)) {
            return "/api/ai/tenant/apply".equals(path)
                    || "/api/ai/tenant/materials".equals(path)
                    || "/api/ai/tenant/open-invites/accept".equals(path);
        }
        if ("GET".equalsIgnoreCase(method)) {
            return "/api/ai/tenant/availability".equals(path)
                    || "/api/ai/tenant/requests/status".equals(path)
                    || "/api/ai/tenant/requests/resubmit".equals(path)
                    || "/api/ai/tenant/open-invites/preview".equals(path);
        }
        return false;
    }

    /**
     * 租户邀请落地页：{@code /api/ai/join/{token}} 的 GET 预览与 POST 注册。
     * <p>token 即凭据（32 字节高熵、只存哈希）；不按前缀通配，只放这一个两段路径。
     */
    /**
     * 自助资产端点：技能与 MCP（控制器统一按 RequestUser.uid() 过滤）、技能市场、
     * 可用模型/供应商登记、个人偏好/设置/侧栏布局/思考档位/改昵称改密。
     * 归属判定都在 Service/Controller 层做，这里只按端点放行。
     */
    private static boolean isSelfAssetEndpoint(String method, String path) {
        if (isSkillMarketMcpEndpoint(path)){ return true; }
        // 可用模型清单（聊天页模型选择器/个人设置数据源）：只读、不含 baseUrl/apiKey
        if ("GET".equals(method) && path.equals("/api/ai/provider/available")){ return true; }
        // 模型供应商：普通用户可登记**自己的**网关与 Key（个人级，仅本人可见可用），
        // 管理员登记的为平台级（所有人可用）。资源级判定在 ProviderController.denyUnlessManageable
        // 内做（改/删/启停/登记模型必须先通过归属校验）。
        if (isProviderSelfEndpoint(method, path)){ return true; }
        if (isUserPreferenceEndpoint(method, path)){ return true; }
        return isUserProfileWriteEndpoint(method, path);
    }

    private static boolean isSkillMarketMcpEndpoint(String path) {
        // 技能侧：内置技能只读，用户自装（user-data/skills-users/{uid}）可增删改，工作区那一路要求会话归属；
        // 所有写端点的归属判定在 SkillController 内做（SYSTEM 直接 401）。
        if (matchesPathOrSubtree(path, "/api/ai/skill")){ return true; }
        // 市场（技能市场，个人资产同口径）：浏览/上架/安装/管理。浏览对全员开放（上架中的物品），
        // 上架/管理/安装的归属判定在 MarketService 内做（上架=本人安装的技能、管理=作者或管理员、
        // 安装=落进本人技能目录且与上传 zip 同一条校验链）。
        if (matchesPathOrSubtree(path, "/api/ai/market")){ return true; }
        if (matchesPathOrSubtree(path, "/api/ai/mcp")){ return true; }
        return false;
    }

    private static boolean isUserPreferenceEndpoint(String method, String path) {
        // 个人偏好（本人默认模型 + 记忆开关）；自助改密（非管理员只能改自己，Controller 内校验）
        if (path.equals("/api/ai/user/preference")){ return true; }
        // 个人按模型的思考档位记忆（本人资产，跨设备）：运行设置里选过的「中/高/超高/极致」随人走，
        // 归属一律取登录 uid。与 /user/preference 同属 self:preference——漏放行会让整组端点对普通用户 403
        if (path.equals("/api/ai/user/think-levels")){ return true; }
        // 我的侧栏布局（个人资产）：读改自己的菜单顺序/显隐，归属一律取登录 uid（MenuController 内），
        // 只重排/隐藏「本人已有」的菜单（保存时按角色白名单过滤）。必须显式放行：/api/ai/menu/**
        // 整体是权限管理页的管理端点，未放行时普通用户点侧栏齿轮直接 403。
        if (path.equals("/api/ai/menu/my-layout")){ return true; }
        // 个人配置覆盖（schema personal 字段）：只读写本人的 c_ai_user_config（uid 取登录态），
        // 键限定为 schema 标记 personal 的字段
        if (path.equals("/api/ai/user/settings")){ return true; }
        // 个人联网搜索连通性探测：与 /user/settings 同属 self:preference 授权点。该授权点是整组进出的
        // （RbacUserRoleSeeder 要求名下全部端点都公开），漏放行会让新租户普通用户的
        // 偏好/设置/侧栏布局一起 403。API Key 仍由 isKeyDeniedEndpoint 的 /api/ai/user/ 前缀挡住。
        if ("POST".equals(method) && path.equals("/api/ai/user/settings/websearch-probe")){ return true; }
        return false;
    }

    private static boolean isUserProfileWriteEndpoint(String method, String path) {
        // 自助修改昵称（PUT /user/profile，仅本人：uid 取登录态，Controller 内只动本人 username 列）
        if ("PUT".equals(method) && path.equals("/api/ai/user/profile")){ return true; }
        if ("PUT".equals(method) && path.matches("/api/ai/user/[^/]+/password")){ return true; }
        return false;
    }

    /** 个人资产面板端点：分享管理、长期记忆、消息分组。归属按登录 uid 解析，Service 层二次校验。 */
    private static boolean isPersonalAssetEndpoint(String path) {
        // 分享管理（个人设置内的面板）：枚举 / 停用 / 清除记录，均只作用于**我自己**分享过的会话。
        // 注意不能靠 "/api/ai/session/" 前缀带过——这里是 "session-shares"（连字符），
        // 不匹配 "session/"，漏写会让普通用户直接 403、只有管理员能看见自己的分享列表。
        // 前缀分支同时覆盖 /session-shares/{id}（停用）与 /session-shares/{id}/record（清除记录）。
        if (path.equals("/api/ai/session-shares") || path.startsWith("/api/ai/session-shares/")) {
            return true;
        }
        // 个人长期记忆面板：查看/编辑/清空自己的 MEMORY.md 与日账。所有路径都由
        // MemoryService 按登录 uid 解析，不接收调用方声明的用户；普通用户必须能用，
        // 否则「我的记忆」对非管理员是坏的。
        if (path.equals("/api/ai/memory") || path.startsWith("/api/ai/memory/")) {
            return true;
        }
        if (path.equals("/api/ai/message-group") || path.startsWith("/api/ai/message-group/")) {
            return true;
        }
        return false;
    }

    /**
     * 问答链路端点（登录用户可用；各端点的资源归属在 Service 层按 uid 严格校验）：
     * 附件上传、消息 diff、停止/插话/接流、工具审批与外溢读回、提问卡、目标模式、会话目标面板。
     */
    private static boolean isChatFlowEndpoint(String method, String path) {
        if (isChatAttachmentEndpoint(method, path)){ return true; }
        if (isChatControlEndpoint(method, path)){ return true; }
        if (isHitlEndpoint(method, path)){ return true; }
        return isDeepExecutionEndpoint(method, path);
    }

    private static boolean isChatAttachmentEndpoint(String method, String path) {
        // 聊天附件上传（问答链路材料）：上传换 fileId，文件按登录 uid 隔离落盘并限频（ChatAttachmentController 内处理）
        if ("POST".equals(method) && path.equals("/api/ai/chat/attachment")){ return true; }
        // 实时聊天附件（同一条上传链路的流式变体）：同样按登录 uid 隔离落盘。
        // 漏放行的症状是普通用户发图直接被 403，管理员靠直通看不出来。
        if ("POST".equals(method) && path.equals("/api/ai/chat/attachment/live")){ return true; }
        // 消息版本 diff（计划/目标修订对比）：归属由消息所属会话的登录 uid 校验
        if ("GET".equals(method) && path.matches("/api/ai/message/[^/]+/changes/[^/]+/diff")){ return true; }
        return false;
    }

    private static boolean isChatControlEndpoint(String method, String path) {
        // 停止本轮（问答链路控制）：POST /chat/stop——归属由 ChatService.stopTurn 按
        // 「停止人 uid == 发起本轮 uid」严格校验，别人停不动；不放行则普通用户点停止直接 403
        if ("POST".equals(method) && path.equals("/api/ai/chat/stop")){ return true; }
        // 运行中插话：POST /chat/steer——归属同样由 ChatService.steerTurn 按「发起人 uid == 插话人 uid」校验
        if ("POST".equals(method) && path.equals("/api/ai/chat/steer")){ return true; }
        // 断线重连接流：GET /chat/run（探测）+ GET /chat/resume（接流）——归属由 ChatService 按
        // 「接流人 uid == 发起本轮 uid」严格校验，别人的轮既看不到有没有在跑、也接不走。
        // 不放行则普通用户刷新页面后接不上自己那一轮（只有管理员能重连，等于这功能对多数用户是坏的）
        if ("GET".equals(method) && (path.equals("/api/ai/chat/run") || path.equals("/api/ai/chat/resume"))) {
            return true;
        }
        return false;
    }

    private static boolean isHitlEndpoint(String method, String path) {
        // 工具执行审批（人在回路）：POST /tool-approval/{id}——归属由 ChatService.resolveApproval
        // 按"审批人 uid == 发起轮次用户"严格校验，非本人裁决一律拒绝。
        // GET 同样放行：GET /tool-approval/{id} 是铃铛通知的深链恢复入口、GET /tool-approval/pending 是
        // 会话加载/断线接回时重建审批卡的入口（控制器内都按 uid 过滤）。
        if (("POST".equals(method) || "GET".equals(method)) && (path.equals("/api/ai/tool-approval")
                || path.startsWith("/api/ai/tool-approval/"))) { return true; }
        // 工具完整输出（外溢原文按需读回）：GET /tool-output/{spillId}——归属在 ToolSpillService.read 内
        // 按登录 uid 校验（目录按 uid 哈希 + meta 二次核对），别人的 id 读不到内容
        if ("GET".equals(method) && path.startsWith("/api/ai/tool-output")){ return true; }
        // 智能体提问（人在回路）：POST /ask-user/{id} 同口径——归属由 resolveAsk 按 uid 严格校验；
        // 放行是为了等答复超 120s 后 JWT 过期的场景也能拿到干净的"已失效"错误而不是 401 强登出。
        // GET /ask-user/pending 是卡片恢复入口（会话加载时取自己的待答提问），同样只按 uid 过滤。
        if (("POST".equals(method) || "GET".equals(method)) && (path.equals("/api/ai/ask-user")
                || path.startsWith("/api/ai/ask-user/"))) { return true; }
        // 目标模式的人在回路（计划裁决 + 目标卡）：POST /deep/plan-approval/{id} 归属由
        // resolvePlanApproval 按"裁决人 uid == 发起轮次用户"严格校验；等待窗口默认 10 分钟，
        // 放行保证等待期间 JWT 过期能拿到干净的「已失效」错误。GET /deep/plan-approval/pending 是
        // 卡片恢复入口（会话加载时取自己的待批准计划），同样只按 uid 过滤。
        if (("POST".equals(method) || "GET".equals(method)) && (path.equals("/api/ai/deep/plan-approval")
                || path.startsWith("/api/ai/deep/plan-approval/"))) { return true; }
        return false;
    }

    private static boolean isDeepExecutionEndpoint(String method, String path) {
        // 目标模式：POST /chat/deep（创建即开始）、POST /chat/deep/{id}（暂停/继续/改目标）、
        // GET /chat/deep/pending（目标卡恢复）、GET /chat/session/{id}/deep 与 .../deep/events
        // （右栏面板与过程深链）——归属一律按登录 uid 严格校验（目标行带 user_id，非本人一律拒）；
        // 放行是为了普通用户能用。会话路径挂在 /chat/session 下，不在上面的 /api/ai/session/ 白名单里，
        // 得单列。
        if (("POST".equals(method) || "GET".equals(method))
                && (path.equals("/api/ai/chat/deep") || path.startsWith("/api/ai/chat/deep/"))) { return true; }
        if (("GET".equals(method) || "POST".equals(method))
                && (path.equals("/api/ai/chat/session") || path.startsWith("/api/ai/chat/session/"))) { return true; }
        return false;
    }

    /** 本机执行器通道：设备令牌自证 + 授权码配对（均无登录态），权限归属见各 Service 服务端校验。 */
    private static boolean isExecutorEndpoint(String path) {
        if (path.equals("/api/ai/executor/poll") || path.equals("/api/ai/executor/result")
                || path.equals("/api/ai/executor/heartbeat") || path.equals("/api/ai/executor/ack")) { return true; }
        if (path.equals("/api/ai/executor/device-code")
                || path.equals("/api/ai/executor/device-code/token")
                || path.equals("/api/ai/executor/device-code/approve")) { return true; }
        return false;
    }

    private static boolean isJoinEndpoint(String method, String path) {
        if (!("GET".equalsIgnoreCase(method) || "POST".equalsIgnoreCase(method))){ return false; }
        return path.matches("/api/ai/join/[^/]+");
    }

    private static boolean isShareGuestEndpoint(String path) {
        return path != null && path.startsWith("/api/ai/share/");
    }

    /**
     * 沙盒脚本回调（{@code run_code}）：容器里没有、也不该有用户的登录令牌，
     * 它带的是一次性的<b>运行凭据</b>——发于本次 {@code run_code}、随运行结束撤销，只能调本轮
     * 已挂载的工具（名单在控制器里核，执行一律走守卫链）。
     * <p>所以这里免的是"登录门禁"这一层，不是免鉴权：凭据认不出来就是 401。
     * <p>与游客分享同一形态（token 即凭据），但作用面更小：分享 token 指向一个智能体的问答能力，
     * 这枚凭据指向"某个正在跑的用户这一轮"，且过期即废、不可续用、不落库。
     */
    private static boolean isSandboxCallbackEndpoint(String method, String path) {
        return "POST".equals(method) && "/api/ai/sandbox/tool-call".equals(path);
    }

    /**
     * 本机执行器通道：执行器用设备令牌（Authorization: Bearer &lt;device-token&gt;）自证，
     * 令牌校验在 {@code ExecutorController} 入口按哈希完成。不放进这里的话，登录门禁会先把
     * 轮询判成「请先登录」——设备令牌不是用户 JWT，永远过不了那一关。
     */
    private static boolean isExecutorEndpoint(String method, String path) {
        if (path == null){ return false; }
        if ("GET".equals(method) && "/api/ai/executor/poll".equals(path)){ return true; }
        if ("POST".equals(method) && "/api/ai/executor/result".equals(path)){ return true; }
        if ("POST".equals(method) && "/api/ai/executor/heartbeat".equals(path)){ return true; }
        if ("POST".equals(method) && "/api/ai/executor/ack".equals(path)){ return true; }
        // 授权码配对的前两步是执行器（还没有任何凭据）发起的，必须免登录门禁；
        // 确认/查看两步仍要登录态，不在此列
        return "POST".equals(method)
                && ("/api/ai/executor/device-code".equals(path)
                || "/api/ai/executor/device-code/token".equals(path));
    }

    /**
     * 模型供应商的自助端点（普通用户可访问）。
     * <p>
     * 覆盖：列表 / 新建（{@code /provider}）、单个的改删与启停、单个的模型登记、
     * 单个的被引用清单（{@code /{id}/references}）、先测后存用的 {@code /models/fetch} 与 {@code /test}。
     * 写操作的归属判定不在拦截器做——由 {@code ProviderController.denyUnlessManageable}
     * 按「管理员级全部 / 普通用户仅自己登记的个人级」逐资源裁决。
     * {@code /provider/available} 在更早的白名单分支已放行。
     */
    private static boolean isProviderSelfEndpoint(String method, String path) {
        if (path == null){ return false; }
        return path.equals("/api/ai/provider")
                || path.matches("/api/ai/provider/[^/]+")
                || path.matches("/api/ai/provider/[^/]+/(models|enabled|references|clear-session-models)")
                || path.equals("/api/ai/provider/models/fetch")
                || path.equals("/api/ai/provider/test");
    }

    /**
     * 登录引导端点：未登录也必须可访问，否则无法登录（否则死锁）。<b>精确枚举，不做前缀放行</b>。
     * 其余端点在校验完平台信任 token 后，要求携带有效登录令牌。
     * <p>注意：{@code isAuthEndpoint}（API Key 一律不得访问 auth 前缀）保留前缀匹配——那是
     * fail-closed 方向的拒绝，与这里的放行清单无关。</p>
     */
    private static boolean isAuthBootstrapEndpoint(String method, String path) {
        if (path == null){ return false; }
        if (isOidcBootstrapEndpoint(path)){ return true; }
        if (isSamlBootstrapEndpoint(method, path)){ return true; }
        if (isAuthReadBootstrapEndpoint(method, path)){ return true; }
        return isAuthWriteBootstrapEndpoint(method, path);
    }

    private static boolean isOidcBootstrapEndpoint(String path) {
        // OIDC 单点登录：四个端点都发生在"还没有本系统登录令牌"的阶段（配置探测 → 取授权地址 →
        // IdP 回调 → 一次性 code 兑换），若不放行会与登录门禁互相死锁。
        // 仅精确匹配这四个公开路径——认证源管理端点挂在 /api/ai/oidc/**（不含 auth 前缀），不在本豁免内，
        // 走管理员判定（fail-closed）。API Key 仍不可用（isAuthEndpoint 对 /api/ai/auth/** 一律拒绝）。
        return path.equals("/api/ai/auth/oidc/config")
                || path.equals("/api/ai/auth/oidc/login-url")
                || path.equals("/api/ai/auth/oidc/callback")
                || path.equals("/api/ai/auth/oidc/exchange-code");
    }

    private static boolean isSamlBootstrapEndpoint(String method, String path) {
        // SAML 单点登录：登录页取清单 + 发起登录都在无令牌阶段；
        // 兑换复用上面的 /oidc/exchange-code（SSO 一次性 code 与协议无关）。
        // ACS（/login/saml2/sso/{id}）与 metadata（/saml2/**）不在 /api/** 下，由 SAML 过滤链处理。
        if ("GET".equals(method) && path.equals("/api/ai/auth/saml/config")){ return true; }
        if ("GET".equals(method) && path.matches("/api/ai/auth/saml/login/[^/]+")){ return true; }
        return false;
    }

    private static boolean isAuthReadBootstrapEndpoint(String method, String path) {
        if ("GET".equals(method) && path.equals("/api/ai/auth/first-run")){ return true; }
        // 登录页品牌：登录前就要能取到（?tenant= 或子域），只回名称/logo/主色/副标题
        if ("GET".equals(method) && path.equals("/api/ai/auth/brand")){ return true; }
        return false;
    }

    private static boolean isAuthWriteBootstrapEndpoint(String method, String path) {
        return "POST".equals(method) && (path.equals("/api/ai/auth/login")
                || path.equals("/api/ai/auth/initialize")
                || path.equals("/api/ai/auth/logout"));
    }

    /**
     * 工作流 webhook 入站：免登录通道——令牌即凭据（高熵随机，URL 自证明身份）。
     * 只对 POST 且精确前缀 /api/ai/v1/workflows/webhook/ 放行；令牌错/未启用 404、
     * 发布态/审批节点/归档校验收在 WorkflowService.runByWebhook（fail-loud）。
     * 与游客分享同一形态：没有登录态也没有角色的调用方，RBAC 层必须显式放过（isPublicChannelEndpoint 同款分支）。
     */
    public static boolean isWorkflowWebhookEndpoint(String method, String path) {
        return "POST".equals(method) && path != null && path.startsWith("/api/ai/v1/workflows/webhook/");
    }

    /**
     * 公开契约文档：免登录、免 Key 可读。注意第 2 层登录门禁的豁免集是逐条枚举的
     * （isPublicChannelEndpoint 只在第 3 层 RBAC 用），所以这一条要同时挂两层，
     * 只挂 RBAC 层会被门禁 401 挡在前面（实机启动实测踩到）。
     */
    private static boolean isPublicContractEndpoint(String method, String path) {
        return "GET".equals(method) && "/api/ai/v1/openapi.json".equals(path);
    }

    /** 与身份装载同一口径：OpenAI SDK 的 Bearer sk-… 等价于 X-Api-Key */
    private static String bearerApiKey(HttpServletRequest request) {
        String h = request.getHeader("Authorization");
        if (h == null || !h.regionMatches(true, 0, "Bearer sk-", 0, 10)){ return null; }
        String t = h.substring(7).trim();
        return t.startsWith("sk-") ? t : null;
    }

    /**
     * v1 对外端点一律回 OpenAI 形状的错误体（含 code 与 request_id）；内部端点保持平台包络不变。
     * 两套错误体不再由 SDK 在客户端猜，边界就在命名空间上。
     */
    private String accessErrorJson(String path, int status, String type,
                                   String platformMessage, String openApiMessage) throws Exception {
        if (!path.startsWith(OpenApiRegistry.PREFIX)) {
            return objectMapper.writeValueAsString(ResultJson.error(status, platformMessage));
        }
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("message", openApiMessage);
        err.put("type", type);
        err.put("code", type);
        String rid = RequestIdFilter.current();
        err.put("request_id", rid == null ? "" : rid);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("error", err);
        return objectMapper.writeValueAsString(out);
    }

    /**
     * 访问控制：API Key 放行 → 登录门禁 → 管理员判定（三层，fail-closed）。
     * <p>身份一律取自 {@link UserContextInterceptor} 装载的登录态，不读取用户自报请求头。</p>
     */
    class AccessControlInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
            Object handler) throws Exception {
            String method = request.getMethod();
            String path = request.getRequestURI().substring(request.getContextPath().length());
            // 0. SCIM 机器凭据通道：不走 API Key/登录态/RBAC 任何一层，鉴权在 ScimController 入口强校验
            if (isScimEndpoint(path)){ return true; }
            boolean v1Path = path.startsWith(OpenApiRegistry.PREFIX);
            Boolean keyLayer = handleApiKeyLayer(request, response, method, path, v1Path);
            if (keyLayer != null){ return keyLayer; }
            // 1c. Key 身份的硬边界（fail-closed）：Key 认证的请求没走上面白名单放行的，到此一律 403，
            //     不再进入登录门禁与 RBAC。没有这一层，Key 请求会带着「代表账号的角色」落进第 3 层
            //     RBAC——代表账号是管理员级就直通全部管理端点（包括用 Key 再签发 Key），「Key 只开放
            //     问答链路」的承诺就只剩一句注释。绑定侧已在 ApiKeyService 禁掉管理员级代表账号，
            //     这里是结构性兜底：就算日后有人把代表账号的角色改成管理员，Key 的 API 面也恒为问答白名单。
            //     唯一例外 /auth/me：只读回显代表账号身份，供集成方自检（与 isKeyDeniedEndpoint 同口径）。
            //     判据用「身份是否由 Key 装载」（ATTR_API_KEY_UID）而不是「请求里带了可用 Key」：
            //     后者会让「JWT + 顺手带了个 Key 头」的管理员请求被误伤。
            if (request.getAttribute(UserContextInterceptor.ATTR_API_KEY_UID) != null) {
                return handleApiKeyBoundary(response, method, path, v1Path);
            }
            // 2. 登录门禁：除登录引导端点、游客分享端点、租户开通申请与沙盒脚本回调外，必须持有效登录令牌
            if (!isRequestAuthenticated(request, method, path)) {
                writeUnauthorized(response, path);
                return false;
            }
            return checkRbac(response, method, path);
        }

        /**
         * 1. API Key 认证：v1 开放面查契约注册表（未标注 @OpenApi 的路径默认拒绝），
         * 非 v1 的既有问答链路仍按问答白名单 ∩ 非拒绝名单判定——client.native 与
         * 业务系统代理形态依赖这条链，不是本轮要迁移的对外契约，原样保留。
         * 身份（RequestUser）由 UserContextInterceptor 装载，这里只管「能碰哪些端点」。
         *
         * @return true=Key 放行；false=Key 命中账号自服务拒绝面；null=未由 Key 层决定
         */
        private Boolean handleApiKeyLayer(HttpServletRequest request, HttpServletResponse response,
                                          String method, String path, boolean v1Path) throws Exception {
            String plainKey = request.getHeader("X-Api-Key");
            if (plainKey == null || plainKey.isBlank()){ plainKey = bearerApiKey(request); }
            var rec = apiKeyService.verify(plainKey);
            if (apiKeyAllowed(rec != null, method, path, v1Path)) {
                request.setAttribute(ATTR_API_KEY_ID, rec.getId());
                apiKeyService.touchLastUsed(rec.getId());
                return true;
            }
            // 1b. 非 v1 的账号自服务面：当场拒绝并说清原因，不静默走到登录门禁去——
            //     那一层的判据是「这个账号能不能用这个端点」，而代表账号在界面里当然能改自己的密码，
            //     放过去等于让一把 Key 拥有该账号的账号自服务能力（改密/改设置/清会话）。fail-loud 才看得见。
            if (isKeyDeniedSelfService(rec != null, method, path, v1Path)) {
                writeKeyDeniedSelfService(response, path);
                return false;
            }
            return null;
        }

        private boolean apiKeyAllowed(boolean keyPresent, String method, String path, boolean v1Path) {
            if (!keyPresent || isAuthEndpoint(path)){ return false; }
            return v1Path
                    ? openApiRegistry.match(method, path).isPresent()
                    : isPublicUserEndpoint(method, path) && !isKeyDeniedEndpoint(method, path);
        }

        private static boolean isKeyDeniedSelfService(boolean keyPresent, String method, String path,
                                                      boolean v1Path) {
            if (v1Path || !keyPresent || isAuthEndpoint(path)){ return false; }
            return isPublicUserEndpoint(method, path) && isKeyDeniedEndpoint(method, path);
        }

        private void writeKeyDeniedSelfService(HttpServletResponse response, String path) throws Exception {
            com.wenqu.ai.openapi.OpenApiCallAttr.mark(com.wenqu.ai.openapi.OpenApiCallAttr.KEY_DENIED);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(accessErrorJson(path, 403, "permission_error",
                    "该 API Key 不能访问这个端点：Key 只开放问答链路，账号自服务与能力配置面"
                            + "（改密/资料/偏好/技能/MCP 配置/共享管理/定时任务/删除会话）请用登录态在界面里做",
                    "该 API Key 无权访问账号自服务与能力配置面，请用登录态在界面里操作"));
        }

        private boolean handleApiKeyBoundary(HttpServletResponse response, String method, String path,
                                             boolean v1Path) throws Exception {
            if (path.equals("/api/ai/auth/me")){ return true; }
            // webhook 入站是「令牌即凭据」的公开通道，带不带 Key 都应可达（与改造前同口径）
            if (isWorkflowWebhookEndpoint(method, path)){ return true; }
            // 归因：v1 的 403 与「Key 碰了账号自服务面」的 403 解法完全不同，
            // 台账要能分开（前者改契约登记/换端点，后者改用登录态）
            com.wenqu.ai.openapi.OpenApiCallAttr.mark(v1Path
                    ? com.wenqu.ai.openapi.OpenApiCallAttr.ENDPOINT_NOT_REGISTERED
                    : com.wenqu.ai.openapi.OpenApiCallAttr.KEY_DENIED);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(accessErrorJson(path, 403, "permission_error",
                    "该 API Key 只开放问答链路（问答 / 会话 / 反馈 / 引用溯源等）：这个端点不对 Key 开放；"
                            + "已开放的端点见「对接文档 → 能力清单」，账号自服务面请用登录态操作",
                    v1Path ? "该端点不在开放契约注册表内，默认拒绝；请从 GET "
                            + OpenApiRegistry.PREFIX + "openapi.json 查已开放端点，"
                            + "或让管理员把该能力登记进开放契约" : "该端点不对 API Key 开放"));
            return false;
        }

        private static boolean isRequestAuthenticated(HttpServletRequest request, String method, String path) {
            boolean authenticated = Boolean.TRUE
                .equals(request.getAttribute(UserContextInterceptor.ATTR_AUTHENTICATED));
            if (authenticated){ return true; }
            return isLoginExemptEndpoint(method, path);
        }

        private static boolean isLoginExemptEndpoint(String method, String path) {
            return isAuthBootstrapEndpoint(method, path)
                    || isShareGuestEndpoint(path)
                    || isTenantApplyEndpoint(method, path)
                    || isJoinEndpoint(method, path)
                    || isSandboxCallbackEndpoint(method, path)
                    || isExecutorEndpoint(method, path)
                    || isWorkflowWebhookEndpoint(method, path)
                    || isPublicContractEndpoint(method, path);
        }

        private void writeUnauthorized(HttpServletResponse response, String path) throws Exception {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            // v1 对外面的 401 同样回 OpenAI 形状（实机测试抓到：门禁层漏分流，401 仍是平台包络）
            response.getWriter().write(accessErrorJson(path, 401, "authentication_error",
                    "请先登录", "未提供有效凭据（X-Api-Key 或 Authorization: Bearer sk-…）"));
        }

        // 3. RBAC 判定（fail-closed）：白名单只放「显式公开通道」（isPublicChannelEndpoint，
        //    逐条列名、不许前缀通配）；其余一切端点都进判定——新端点默认拒绝，
        //    没有「落进前缀就自动放行」这一层。
        //    OPTIONS 预检放行（浏览器 CORS 预检不携带语义，交给 CORS 配置处理）。
        private boolean checkRbac(HttpServletResponse response, String method, String path) throws Exception {
            if (isPublicChannelEndpoint(method, path)){ return true; }
            var roles = com.wenqu.ai.util.RequestUser.roles();
            // 判定只剩一个入口：管理员级展开在 RoleService 内，因为它必须能被 deny 压住
            // （「只读管理员」= admin_flag 角色 + deny 写类授权点）。
            boolean pass = "OPTIONS".equals(method) || roleService.canAccessAny(roles, method, path);
            if (!pass) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write(objectMapper.writeValueAsString(
                        ResultJson.error(403, "无权访问该功能（角色未授权，可在权限管理中为角色绑定该接口）")));
                return false;
            }
            return true;
        }
    }
}
