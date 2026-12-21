package com.wenqu.ai.agent.runcode;

import com.wenqu.ai.agent.tool.ToolPipelineFactory;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.config.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * run_code 的子调用通道与实时面板。
 * <p>两件事长在一起是有原因的：脚本里那一路子调用<b>必须走与模型直调同一条守卫链</b>
 * （叫停、权限档位、引用登记），而它绕开了模型的工具循环，于是"这一次运行调了哪些工具、
 * 各自多久、额度还剩多少"这份账只能在这里记——面板就是这本账的展示面。分开两处必漂移。
 * <p><b>它能做成 bean 而 {@code BranchRunner} 不能</b>：这一族不需要"跑一整轮问答"，
 * 依赖只有工具管线与投递通道，方向天然单向；而分支那条要回头调问答入口，只能按轮回传函数
 * （见 {@code SubAgentOrchestrator}）。
 * <p>面板只走实时通道：不进 {@code toolCalls}、不进事件账本——它的价值在"当场看得见"，
 * 跑完后终态那一份挂在 run_code 那张卡片上随消息落库，两套真源只会对不上。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class RunCodeSubCallRuntime {

    private final RunCodeSubCallPipeline pipeline;
    private final RunCodeBridgeFactory bridgeFactory;
    private final RunCodeProgressBoard progressBoard;

    public RunCodeSubCallRuntime(ConfigService configService,
                                 ToolRegistry toolRegistry,
                                 ToolPipelineFactory toolPipeline,
                                 ChatRunBus chatRunBus) {
        this.pipeline = new RunCodeSubCallPipeline(configService, toolRegistry, toolPipeline);
        this.bridgeFactory = new RunCodeBridgeFactory(configService, toolRegistry);
        this.progressBoard = new RunCodeProgressBoard(configService, chatRunBus);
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
    public void prepareSubCallPipeline(RunCodeTurn turn, List<ToolCallback> rawTools) {
        pipeline.prepare(turn, rawTools);
    }

    /** 本轮 run_code 的子调用入口（按轮回传；容器侧只看到一次 HTTP 回调） */
    public RunCodeBridge runCodeBridge(RunCodeTurn turn) {
        return bridgeFactory.create(turn);
    }

    /**
     * 一次 run_code 起头：清掉上一段脚本的扇出清单与在途计数，并开一个每秒合并的下发 ticker。
     * <p>清单的作用域是<b>一次运行</b>：同一轮里连跑两段脚本时，第二张卡片不该显示第一段做过的事。
     * <p>刻意<b>不</b>复位 {@code subCallCount}：那是守卫按轮扣的预算，换一段脚本不会让额度回来，
     * 面板上把它如实标成「本轮额度」。
     */
    public void startRunBoard(RunCodeTurn turn) {
        progressBoard.start(turn);
    }

    /** 停掉本段脚本的面板 ticker（终态、自停、整轮收尾三条路都走这里，句柄只有一份） */
    public static void stopRunBoardTicker(RunCodeTurn turn) {
        RunCodeProgressBoard.stop(turn);
    }

    /**
     * 组一份扇出清单（run_code 卡片的看板数据）。
     *
     * @param live 实时帧额外带上在途那几条（它们还没有结果可摘要），终态那份只给已完成的
     */
    public Map<String, Object> buildFanOut(RunCodeTurn turn, boolean live) {
        return progressBoard.buildFanOut(turn, live);
    }
}
