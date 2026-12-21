package com.wenqu.ai.agent.runcode;

import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import org.springframework.ai.tool.ToolCallback;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 构造本轮 run_code 的子调用入口。
 */
class RunCodeBridgeFactory {

    private final ConfigService configService;
    private final RunCodeToolSpecBuilder specBuilder;

    RunCodeBridgeFactory(ConfigService configService, ToolRegistry toolRegistry) {
        this.configService = configService;
        this.specBuilder = new RunCodeToolSpecBuilder(toolRegistry);
    }

    /** 本轮 run_code 的子调用入口（按轮回传；容器侧只看到一次 HTTP 回调） */
    RunCodeBridge create(RunCodeTurn turn) {
        return new RunCodeBridge() {
            @Override
            public String sessionId() {
                return turn.sessionId();
            }

            @Override
            public String turnId() {
                return turn.turnId();
            }

            @Override
            public String userId() {
                return turn.userId();
            }

            @Override
            public List<RunCodeBridge.Spec> callableSpecs() {
                Map<String, ToolCallback> map = turn.subCallTools();
                if (map == null) {
                    return List.of();
                }
                List<RunCodeBridge.Spec> out = new ArrayList<>();
                for (ToolCallback cb : map.values()) {
                    out.add(specBuilder.specOf(cb));
                }
                return out;
            }

            @Override
            public String invoke(String tool, String argsJson) {
                Map<String, ToolCallback> map = turn.subCallTools();
                ToolCallback cb = map == null ? null : map.get(tool);
                if (cb == null) {
                    throw new RunLimitException(
                            "本轮没有挂载工具「" + tool + "」，脚本调不到模型也用不了的能力");
                }
                String args = argsJson == null || argsJson.isBlank() ? "{}" : argsJson;
                // 守卫在包装回调内部：这一句就是「再过一遍叫停闸/权限闸/引用登记」的地方。
                // 工具自己抛的业务异常照常向上传，由回调控制器转成 ok=false（脚本看得懂字段）
                return cb.call(args);
            }

            @Override
            public int maxSubCalls() {
                return Math.max(1, configService.getInt("tool.runcode.maxSubCalls", 50));
            }

            @Override
            public long subCallTimeoutMs() {
                return Math.max(5_000L, (long) ConfigDefaults.TOOL_RUNCODE_SUB_CALL_TIMEOUT_MS);
            }

            @Override
            public int callsUsed() {
                return turn.board().subCallCount.get();
            }

            @Override
            public void recordRunOutcome(RunCodeService.Outcome outcome) {
                turn.board().runOutcome = outcome == null ? null : outcome.asCard();
            }
        };
    }
}
