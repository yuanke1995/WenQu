package com.wenqu.ai.service.workflow;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.model.ModelRegistryService;

/**
 * 工作流运行期支持协作者：节点体内的身份/配置重放与 run 前模型预解析。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowRuntimeSupport {

    private final ConfigService configService;
    private final UserMapper userMapper;
    private final ModelRegistryService modelRegistryService;

    /**
     * 节点体内的身份与配置重放：线程上已有**同一**身份（顺序执行=触发线程）则不动；
     * 不同/缺失（并行分支跑在 reactor 池）则补设并在 finally 清除。
     * 参数覆盖先存线程现状、finally 原样恢复——不吞触发线程已有的覆盖。
     */
    <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body) {
        if (ctx == null){ return body.get(); }
        boolean foreignIdentity = !ctx.uid.equals(RequestUser.uid());
        if (foreignIdentity) {
            RequestUser.set(ctx.uid, ctx.departmentId, ctx.role);
        }
        Map<String, String> prev = configService.currentOverrides();
        configService.clearOverride();
        configService.putOverrides(ctx.baseOverrides);
        // 个人覆盖同口径重放（归属人参数：不带就会读到全局值，个人层覆盖会失真；
        // 重排开关随 baseOverrides 重放；模型按命中库收敛）
        Map<String, String> prevUv = configService.currentUserOverrides();
        configService.clearUserOverrides();
        configService.putUserOverrides(ctx.baseUserOverrides);
        try {
            return body.get();
        } finally {
            configService.clearOverride();
            configService.putOverrides(prev);
            configService.clearUserOverrides();
            configService.putUserOverrides(prevUv);
            if (foreignIdentity){ RequestUser.clear(); }
        }
    }

    /**
     * run 前的模型预解析（fail-fast：不让模型问题拖到节点执行时才炸）：
     * llm 节点 config.modelRef 为空时回落触发者个人默认聊天模型；均无 → 报错引导配置。
     * 统一过 assertUsable（他人个人级供应商拒用）与类型判定（非 chat 引用拒用）。
     */
    public void resolveModels(WorkflowDsl dsl, WorkflowRunCtx ctx) {
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"llm".equals(n.getType())){ continue; }
            String ref = resolveNodeModelRef(n, ctx);
            modelRegistryService.assertUsable(ref, ctx.uid, ctx.role);
            String type = modelRegistryService.referenceType(ref);
            // chat 闸门放行 omni（全模态本质是对话模型，可对话只是还带视觉/音频）；纯视觉等其他类型维持拒绝
            if (type != null && !"chat".equals(type) && !"omni".equals(type)) {
                throw new BizException("节点「" + n.getId() + "」引用的不是对话模型（" + ref + "，类型 " + type + "）");
            }
            ctx.resolvedModels.put(n.getId(), ref);
        }
    }

    /** 节点声明的模型引用；为空回落到当前用户个人默认聊天模型，仍为空 fail-loud。 */
    private String resolveNodeModelRef(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        Object v = n.getConfig() == null ? null : n.getConfig().get("modelRef");
        String ref = v == null ? "" : String.valueOf(v).trim();
        if (ref.isEmpty()) {
            com.wenqu.ai.model.User pref = ctx.uid == null || ctx.uid.isBlank()
                    || RequestUser.SYSTEM.equals(ctx.uid)
                    ? null : userMapper.selectById(ctx.uid);
            ref = pref == null || pref.getDefaultModel() == null ? "" : pref.getDefaultModel().trim();
        }
        if (ref.isEmpty()) {
            throw new BizException("节点「" + n.getId() + "」未指定模型，且当前账号未配置个人默认模型"
                    + "（个人设置页 → 模型，或在该节点属性里填 modelRef）");
        }
        return ref;
    }
}
