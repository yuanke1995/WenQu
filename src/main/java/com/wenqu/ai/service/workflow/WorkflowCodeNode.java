package com.wenqu.ai.service.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 工作流代码执行节点体：Python/Node 走 Docker 沙盒，上游数据写唯一路径输入文件注入（代码内契约路径自动替换）。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkflowCodeNode {

    /** 上游数据注入的序列化器（state 值均为节点输出：字符串/数字/List&lt;Map&gt;，JSON 友好） */
    private static final ObjectMapper CODE_INPUTS_MAPPER = new ObjectMapper();

    private final ConfigService configService;
    private final SandboxService sandboxService;
    private final WorkflowRuntimeSupport runtimeSupport;

    // ----code ----

    /**
     * 代码执行节点：Python/Node，走 Docker 沙盒（scope=workflow+uid，跨运行复用同一容器）。
     * 代码<b>原样执行</b>不做变量渲染（{{}} 在代码里语义不可控）；需要上游动态数据时，引擎在进沙盒前
     * 把上游节点输出（state 里全部 {@code wf:<id>.<key>}）写成 JSON 到 {@link WorkflowEngine#CODE_INPUTS_PATH}
     * （/tmp/wf_inputs.json），代码读取该文件取值——这是动态数据进入代码的唯一通道。
     * 超时与输出截断沿用沙盒 provisioner 口径（commandTimeoutSeconds/maxOutputBytes）。
     */
    Function<OverAllState, WorkflowEngine.NodeOut> codeBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            if (!configService.getBoolean("tool.sandbox.enabled")) {
                throw new BizException("节点「" + n.getId() + "」代码执行依赖沙盒，请先在设置页开启「沙盒 API 与工作流节点」（tool.sandbox.enabled）");
            }
            String lang = WorkflowNodeConfig.cfgStr(n, "language", true).toLowerCase(Locale.ROOT);
            if (!List.of("python", "node").contains(lang)) {
                throw new BizException("节点「" + n.getId() + "」仅支持 python / node（当前 " + lang + "）");
            }
            String suffix = n.getId() + "_" + System.currentTimeMillis() + "_"
                    + UUID.randomUUID().toString().substring(0, 8);
            String code = WorkflowNodeConfig.cfgStr(n, "code", true);
            int timeoutSeconds = WorkflowNodeConfig.cfgInt(n, "timeoutSeconds", 60, 1, 300);
            String file = "/tmp/wf_" + suffix + ("python".equals(lang) ? ".py" : ".js");
            String cmd = ("python".equals(lang) ? "python3 " : "node ") + file;
            // 上游数据注入：每次执行用唯一输入文件（避免并发工作流互相覆盖）；用户代码仍按契约字面量
            // /tmp/wf_inputs.json 读取，这里在执行前把代码里的契约路径替换成唯一路径。
            String inputsPath = "/tmp/wf_inputs_" + suffix + ".json";
            code = patchInputsPath(code, inputsPath);
            String inputsJson = serializeInputs(n, ctx, state);
            ProvisionerSandboxBackend.ExecuteResponse resp = executeInSandbox(new SandboxExec(ctx, file,
                    code, cmd, timeoutSeconds, inputsJson, inputsPath));
            String output = resp.output() == null ? "" : resp.output();
            if (resp.exitCode() == null || resp.exitCode() != 0) {
                throw new BizException("节点「" + n.getId() + "」代码执行失败（exit=" + resp.exitCode() + "）："
                        + WorkflowRunCtx.abbreviate(output, 500));
            }
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("language", lang);
            trace.put("exitCode", resp.exitCode());
            trace.put("truncated", resp.truncated());
            trace.put("output", output);
            return new WorkflowEngine.NodeOut(Map.of("output", output, "exitCode", resp.exitCode()), null, null, trace);
        };
    }

    /** 把用户代码里的契约输入路径字面量替换成本次执行唯一路径（保持既有代码写法不变）。 */
    static String patchInputsPath(String code, String inputsPath) {
        return code.replace(WorkflowEngine.CODE_INPUTS_PATH, inputsPath);
    }

    /** 序列化上游输入（开始入参 + wf:* state 键）。 */
    private static String serializeInputs(WorkflowDsl.Node n, WorkflowRunCtx ctx, OverAllState state) {
        Map<String, Object> upstream = new LinkedHashMap<>();
        if (ctx != null && ctx.inputs != null){ upstream.putAll(ctx.inputs); }
        for (Map.Entry<String, Object> e : state.data().entrySet()) {
            if (e.getKey() != null && e.getKey().startsWith("wf:")){ upstream.put(e.getKey(), e.getValue()); }
        }
        try {
            return CODE_INPUTS_MAPPER.writeValueAsString(upstream);
        } catch (Exception ex) {
            throw new BizException("节点「" + n.getId() + "」上游数据序列化失败：" + ex.getMessage());
        }
    }

    private record SandboxExec(WorkflowRunCtx ctx, String file, String code, String cmd,
                               int timeoutSeconds, String inputsJson, String inputsPath) {
    }

    /** 在沙盒内写入代码与唯一输入文件并执行；执行结束清理两个临时文件。 */
    private ProvisionerSandboxBackend.ExecuteResponse executeInSandbox(SandboxExec exec) {
        WorkflowRunCtx ctx = exec.ctx();
        String file = exec.file();
        String code = exec.code();
        String cmd = exec.cmd();
        int timeoutSeconds = exec.timeoutSeconds();
        String inputsJson = exec.inputsJson();
        String inputsPath = exec.inputsPath();
        return runtimeSupport.withReplay(ctx, () -> {
            ProvisionerSandboxBackend backend = sandboxService.backend("workflow", ctx.uid);
            // putFile（覆盖语义、不受 user-data 可写根限制、失败抛异常）而非 write()：
            // write() 会把 /tmp 拒在客户端（可写根守卫），错误返回值若被忽略
            // 就变成执行期 python can't open file（exit=2）
            try {
                backend.putFile(file, code);
                backend.putFile(inputsPath, inputsJson);
                return backend.execute(cmd, timeoutSeconds);
            } finally {
                try {
                    backend.execute("rm -f '" + file + "' '" + inputsPath + "'", 5);
                } catch (Exception e) {
                    log.debug("[WF-CODE] 清理临时文件失败（不影响结果）: {}", e.getMessage());
                }
            }
        });
    }
}
