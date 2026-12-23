package com.wenqu.ai.service.ops;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.model.UsageLog;
import com.wenqu.ai.service.chat.ShareBudgetService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.UsageAccumulator;
import com.wenqu.ai.util.UsageAttr;
import lombok.extern.slf4j.Slf4j;

/**
 * 推理用量台账：全公司唯一的记账口。
 * <p>
 * 记账点下沉在 {@link DynamicOpenAiChatModel}（多供应商路由出口）——任何经 platform
 * 发出的 LLM 请求都不可能绕过它，因此新增调用方（工作流节点、未来工具）无需改动即可
 * 被记账，避免"逐处补漏"必然漏的现实。
 * <p>
 * <b>归属</b>：优先用调用方显式给的上下文（流式走 Reactor Context、同步走 ThreadLocal），
 * 其次回落到 {@link RequestUser}；都取不到就是无用户上下文的系统调用（索引/评测/探测），
 * uid 落 NULL——宁可如实留空，也不猜 migrate 归属。
 * <p>
 * <b>幂等</b>：一次模型请求一行。工具调用循环中每一轮是一次真实请求，逐轮各记一行。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class UsageLedgerService {

    private final UsageLogMapper usageLogMapper;

    /**
     * 分享游客额度（可空）：测试与无分享场景不注入也不影响记账。
     */
    private final ShareBudgetService shareBudgetService;

    @Autowired
    public UsageLedgerService(UsageLogMapper usageLogMapper, ObjectProvider<ShareBudgetService> shareBudgetProvider) {
        this.usageLogMapper = usageLogMapper;
        this.shareBudgetService = shareBudgetProvider.getIfAvailable();
    }

    public UsageLedgerService(UsageLogMapper usageLogMapper) {
        this.usageLogMapper = usageLogMapper;
        this.shareBudgetService = null;
    }

    /**
     * 非流式调用记账（即刻浏览器式：usage 随响应一次返回）。
     *
     * @param attr        显式归属（可为 null）
     * @param modelRef    模型引用 providerId/modelId
     * @param usage       Spring AI 响应携带的 usage（可为 null）
     */
    public void recordCall(UsageAttr.Attr attr, String modelRef, org.springframework.ai.chat.metadata.Usage usage) {
        if (usage == null){ return; }
        long prompt = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        long completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        if (prompt <= 0 && completion <= 0){ return; }
        record(new UsageEntry(attr, modelRef, prompt, completion,
                UsageAccumulator.cachedTokensOf(usage), false));
    }

    /**
     * 流式调用收尾记账：把该次订阅内逐轮累加的用量落一行（多次工具轮一并包含）。
     * 中途报错也照记——钱已经花了，账不能丢。
     */
    public void recordStream(UsageAttr.Attr attr, String modelRef, UsageAccumulator acc) {
        if (acc == null || acc.isEmpty()){ return; }
        record(new UsageEntry(attr, modelRef, acc.promptTotal(), acc.completionTotal(),
                acc.cachedTotal(), false));
    }

    /**
     * 框架模型出口记账（{@link com.wenqu.ai.agentx.MeteredModel}）：AgentScope 的
     * {@code ChatUsage} 与 Spring AI 的 {@code Usage} 字段同名不同包，这里统一折算成
     * prompt/completion/cached 三个数，仍走同一行 {@code c_ai_usage_log}。
     */
    public void recordFramework(UsageAttr.Attr attr, String modelRef,
                                int prompt, int completion, int cached) {
        if (prompt <= 0 && completion <= 0){ return; }
        record(new UsageEntry(attr, modelRef, prompt, completion, cached, false));
    }

    /**
     * 中断兜底估算记账：流被取消（ESC 停止/客户端断开/护栏截断）时网关 usage 只随流末块下发、
     * 永远收不到，但这笔钱供应商已按已下发内容照单计费——不记就是台账与账单的整轮缺口。
     * 按实际下发的 prompt 文本与已收到的输出估算入账，estimated=1 标记非网关真实值
     * （估算用 cl100k 词表，与各国产分词器存在分词器级偏差，方向偏保守）。
     */
    public void recordEstimated(UsageAttr.Attr attr, String modelRef, long prompt, long completion) {
        if (prompt <= 0 && completion <= 0){ return; }
        record(new UsageEntry(attr, modelRef, prompt, completion, 0, true));
    }

    /** 一次记账的原始用量。 */
    private record UsageEntry(UsageAttr.Attr attr, String modelRef, long prompt, long completion,
                              long cached, boolean estimated) {
    }

    private void record(UsageEntry entry) {
        String uid = resolveUid(entry.attr());
        UsageLog row = buildRow(entry, uid);
        persist(row, entry, uid);
    }

    private static String resolveUid(UsageAttr.Attr attr) {
        String uid = attr == null ? null : attr.uid();
        if (uid == null || uid.isBlank()) {
            // RequestUser 兜底：同步路径（MVC 线程）通常可见，异步池/工具线程不可见时不强行归属
            try {
                uid = RequestUser.uid();
            } catch (Exception ignored) {
                uid = null;
            }
        }
        return uid;
    }

    private static UsageLog buildRow(UsageEntry entry, String uid) {
        UsageAttr.Attr attr = entry.attr();
        long prompt = entry.prompt();
        long completion = entry.completion();
        UsageLog row = new UsageLog();
        // 租户归属在记账线程就地定（未绑定按默认租户）：见 UsageLog#tenantId 的注释。
        // 线程没有身份时（模型框架的弹性线程）按这笔用量的归属 uid 反查租户——
        // 只靠 current() 会把游客/工作流线程的账落成 default，按租户结算随之失真。
        row.setTenantId(resolveTenant(uid));
        row.setUid(uid == null || uid.isBlank() || RequestUser.SYSTEM.equals(uid) ? null : uid);
        row.setSessionId(attr == null ? null : attr.sessionId());
        row.setMessageId(attr == null ? null : attr.messageId());
        row.setModel(entry.modelRef());
        row.setKind(attr == null || attr.kind() == null ? "chat" : attr.kind());
        row.setApiKeyId(attr == null ? null : attr.apiKeyId());
        row.setPromptTokens(prompt);
        row.setCompletionTokens(completion);
        row.setCachedTokens(entry.cached());
        row.setTotalTokens(prompt + completion);
        row.setEstimated(entry.estimated());
        return row;
    }

    private static String resolveTenant(String uid) {
        String tenant = com.wenqu.ai.util.TenantContext.current();
        if (tenant == null || tenant.isBlank()){ tenant = com.wenqu.ai.util.TenantContext.resolveFor(uid); }
        return tenant == null || tenant.isBlank()
                ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : tenant;
    }

    private void persist(UsageLog row, UsageEntry entry, String uid) {
        long totalTokens = entry.prompt() + entry.completion();
        try {
            usageLogMapper.insert(row);
            // 游客轮：把本笔 token 累加到分享的当日额度（best-effort，不影响记账与问答）
            addShareTokens(entry.attr(), totalTokens);
        } catch (Exception e) {
            // 记账失败不能拖垮问答（该花的钱已花），但必须显形——静默失败会让台账与账单对不上却无从察觉
            log.error("[UsageLedger] 用量台账写入失败（该笔用量不会进入统计）: uid={}, model={}, tokens={}, err={}",
                    uid, entry.modelRef(), totalTokens, e.getMessage());
        }
    }

    private void addShareTokens(UsageAttr.Attr attr, long totalTokens) {
        if (shareBudgetService == null || attr == null){ return; }
        String shareId = attr.shareId();
        if (shareId == null || shareId.isBlank()){ return; }
        shareBudgetService.addTokens(shareId, totalTokens);
    }
}
