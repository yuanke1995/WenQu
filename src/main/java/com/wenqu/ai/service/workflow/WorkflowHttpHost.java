package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import com.wenqu.ai.service.auth.CredentialService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxService;

/**
 * 工作流 HTTP 节点的宿主实现：把沙盒开关/后端/凭据与运行时重放适配为节点所需回调。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowHttpHost {

    private final ConfigService configService;
    private final SandboxService sandboxService;
    private final CredentialService credentialService;
    private final WorkflowRuntimeSupport runtimeSupport;

    private final WorkflowHttpNode httpNode = new WorkflowHttpNode();

    private final WorkflowHttpNode.Host httpHost = new WorkflowHttpNode.Host() {
        @Override
        public boolean sandboxEnabled() {
            return configService.getBoolean("tool.sandbox.enabled");
        }

        @Override
        public ProvisionerSandboxBackend backend(String scope, String uid) {
            return sandboxService.backend(scope, uid);
        }

        @Override
        public <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body) {
            return runtimeSupport.withReplay(ctx, body);
        }

        @Override
        public Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
            return WorkflowExprSupport.resolveRef(ref, ctx, state);
        }

        @Override
        public Map<String, String> credentialPlain(String uid) {
            return credentialService.plainByName(uid);
        }

        @Override
        public WorkflowEngine.NodeOut nodeOut(Map<String, Object> output, Object trace) {
            return new WorkflowEngine.NodeOut(output, null, null, trace);
        }
    };

    /** http 节点（含 SPA 渲染抓取与凭据脱敏，语义见 {@link WorkflowHttpNode}）。 */
    Function<OverAllState, WorkflowEngine.NodeOut> httpBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return httpNode.body(httpHost, n, ctx);
    }
}
