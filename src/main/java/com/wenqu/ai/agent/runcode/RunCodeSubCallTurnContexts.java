package com.wenqu.ai.agent.runcode;

import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.tool.ToolApprover;
import com.wenqu.ai.agent.tool.ToolEnrichment;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolInvocation;
import com.wenqu.ai.agent.tool.ToolTurnContext;
import org.springframework.ai.tool.ToolCallback;

import java.util.Map;

/**
 * 构造脚本子调用专用的一轮工具上下文。
 */
final class RunCodeSubCallTurnContexts {

    private RunCodeSubCallTurnContexts() {
    }

    /**
     * 子调用的本轮上下文：除预算那三项，其余全部转发给本轮那份。
     * <p>刻意<b>不</b>重算身份：{@code toolTurnContext(st)} 在流水线入口线程捕获了 RequestUser 快照，
     * 子调用来自 Tomcat 线程、那里根本没有这个 ThreadLocal——转发（而不是新建）是唯一正确的做法，
     * 也是「身份快照必须在入口线程捕获」这条结论的复用。
     */
    static ToolTurnContext create(RunCodeTurn turn, int maxSub) {
        return new SubCallTurnContext(turn, turn.baseContext(), maxSub);
    }

    private static final class SubCallTurnContext implements ToolTurnContext {

        private final RunCodeTurn turn;
        private final ToolTurnContext base;
        private final int maxSub;

        private SubCallTurnContext(RunCodeTurn turn, ToolTurnContext base, int maxSub) {
            this.turn = turn;
            this.base = base;
            this.maxSub = maxSub;
        }

        @Override
        public String sessionId() {
            return base.sessionId();
        }

        @Override
        public String userId() {
            return base.userId();
        }

        @Override
        public String turnId() {
            return base.turnId();
        }

        @Override
        public boolean userStopped() {
            return base.userStopped();
        }

        @Override
        public int maxToolSteps() {
            // 子调用有自己的一摞预算，不吃模型的单轮步数（见 RunCodeSubCallPipeline 注释）
            return maxSub;
        }

        @Override
        public int stepsTaken() {
            return turn.board().subCallCount.get();
        }

        @Override
        public void takeStep() {
            turn.board().subCallCount.incrementAndGet();
        }

        @Override
        public String approvalMode() {
            return base.approvalMode();
        }

        @Override
        public boolean requiresApproval(String toolName) {
            return base.requiresApproval(toolName);
        }

        @Override
        public long approvalTimeoutMs() {
            return base.approvalTimeoutMs();
        }

        @Override
        public ToolApprover approver() {
            return base.approver();
        }

        @Override
        public ExecutionPolicy permissionPolicy() {
            return base.permissionPolicy();
        }

        @Override
        public Map<String, Object> baseToolContext() {
            return base.baseToolContext();
        }

        @Override
        public Map<ToolFamily, ToolEnrichment> enrichments() {
            return base.enrichments();
        }

        @Override
        public String execute(ToolCallback raw, String arguments,
                              Map<String, Object> context, ToolInvocation inv, int[] attemptsOut) {
            return base.execute(raw, arguments, context, inv, attemptsOut);
        }

        @Override
        public void observe(ToolInvocation inv, String status, String resultOrError) {
            // 子调用不各开一张顶层卡片：一段脚本扇出 20 次就把过程区刷出 20 行，而它们本来就属于
            // 同一次运行。记进 run_code 那张卡的「扇出清单」，点开看结构（这是过程下钻的落点）。
            // 守卫链其它三道（叫停/步数/权限）与引用登记都照常走，只是不再各占一个操作位。
            // <p>start 也过这里：在途那几条与"本轮额度还剩多少"只有起止两侧才知道。
            // 这里只改计数、不发帧——发帧由面板 ticker 每秒合并一帧（见 RUN_PROGRESS_POOL）。
            if ("start".equals(status)) {
                RunCodeSubCallJournal.markSubCallInFlight(turn, inv.toolName(), true);
                return;
            }
            RunCodeSubCallJournal.recordSubCall(turn, inv.toolName(), status, resultOrError, inv.elapsedMillis());
            RunCodeSubCallJournal.markSubCallInFlight(turn, inv.toolName(), false);
        }

        @Override
        public void onOutput(ToolInvocation inv, String delta) {
            // 刻意不转发：脚本里再调 execute 时的逐行输出属于那次子调用，
            // 顶层那张 run_code 卡已经在流式转发脚本自己的 stdout 了，两路一起推会互相打断
        }

        @Override
        public String decorateResult(ToolInvocation inv, String result) {
            return base.decorateResult(inv, result);
        }
    }
}
