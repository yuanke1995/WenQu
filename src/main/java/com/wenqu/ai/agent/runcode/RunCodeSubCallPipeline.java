package com.wenqu.ai.agent.runcode;

import com.wenqu.ai.agent.tool.ToolDescriptor;
import com.wenqu.ai.agent.tool.ToolPipelineFactory;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.agent.tool.ToolTurnContext;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxTools;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;

import java.util.ArrayList;
import java.util.List;

/**
 * 为本轮准备「脚本子调用」的管线。
 */
@Slf4j
class RunCodeSubCallPipeline {

    private final ConfigService configService;
    private final ToolRegistry toolRegistry;
    private final ToolPipelineFactory toolPipeline;

    RunCodeSubCallPipeline(ConfigService configService,
                           ToolRegistry toolRegistry,
                           ToolPipelineFactory toolPipeline) {
        this.configService = configService;
        this.toolRegistry = toolRegistry;
        this.toolPipeline = toolPipeline;
    }

    /**
     * 为本轮准备「脚本子调用」的管线。
     * <p>
     * 只在真挂了 {@code run_code} 时构建，其余轮次一个对象都不多造（默认关的功能不该给每轮加开销）。
     * <p><b>为什么要再包一条</b>：脚本里的子调用必须与模型直调走<b>同一条守卫链</b>（叫停、权限档位、
     * 引用登记、工具卡片），绕过去就不是"少几次模型往返"而是"少一层管控"。但<b>不能共用同一份步数预算</b>：
     * 一段扇出 30 份资料的脚本会把 15 步的模型预算一次吃光，主模型随后就没工具可用了。
     * 所以这条管线与本轮同源，只换预算那一项（{@code maxToolSteps}/{@code takeStep}
     * 走本轮的子调用计数，上限是 {@code tool.runcode.maxSubCalls}）。
     */
    /**
     * 同上，但认的是「这一轮」的抽象（{@link RunCodeTurn}）——运行时共用这一条子调用管线。
     */
    void prepare(RunCodeTurn turn, List<ToolCallback> rawTools) {
        ToolTurnContext turnCtx = turn.baseContext();
        boolean runCodeMounted = rawTools.stream().anyMatch(
                cb -> cb.getToolDefinition() != null
                        && SandboxTools.RUN_CODE_TOOL_NAME.equals(cb.getToolDefinition().name()));
        if (!runCodeMounted) {
            return;
        }
        List<ToolCallback> subRaw = new ArrayList<>();
        for (ToolCallback cb : rawTools) {
            String n = cb.getToolDefinition() == null ? null : cb.getToolDefinition().name();
            if (n == null || SandboxTools.RUN_CODE_TOOL_NAME.equals(n)) {
                continue;
            }
            // 脚本里不给 execute（嵌套命令行）：四路并发时平台把四条响应都组装好并写回，
            // 容器里的脚本只收到部分，剩下的连接永远等不到返回（丢在容器→宿主这条回程上，
            // 本机环境无法从平台侧修好）。所以切断入口：命令行请用工具本身（模型直调，
            // 看得见且走平台自己的流式通道）。文件类（读写列目录交付）走文件 API、不碰那条会话。
            if (SandboxTools.STREAMING_TOOL_NAME.equals(n)) {
                continue;
            }
            // 「要有人在场」的工具不给脚本：askUser 在脚本里既没人答、又会把整段运行挂住——
            // 判据与本轮装配同一条（描述符 viewerRequired），不在这里再抄一份名字表
            ToolDescriptor d = toolRegistry.find(n).orElse(null);
            if (d != null && d.viewerRequired()) {
                continue;
            }
            subRaw.add(cb);
        }
        if (subRaw.isEmpty()) {
            log.info("[P3B] 本轮挂了 run_code 但没有可子调用的工具，脚本只能用 Python 自己算");
            return;
        }
        // 清单就地重建（ofFramework 已把它与 turn.subCallTools() 绑成同一张表，这里不换引用）
        turn.subCallTools().clear();
        int maxSub = Math.max(1, configService.getInt("tool.runcode.maxSubCalls", 50));
        ToolTurnContext subContext = RunCodeSubCallTurnContexts.create(turn, maxSub);
        for (ToolCallback cb : toolPipeline.wrap(subRaw, subContext)) {
            String n = cb.getToolDefinition() == null ? null : cb.getToolDefinition().name();
            if (n != null) {
                turn.subCallTools().put(n, cb);
            }
        }
        log.info("[P3B] 本轮子调用通道就绪：{} 个工具，上限 {} 次",
                turn.subCallTools().size(), configService.getInt("tool.runcode.maxSubCalls", 50));
    }
}
