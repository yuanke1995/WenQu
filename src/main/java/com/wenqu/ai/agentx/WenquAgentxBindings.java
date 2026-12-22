package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.subagent.SubAgentBranchRuntime;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.service.agents.LocalBrowserTools;
import lombok.RequiredArgsConstructor;

/**
 * 工具服务的运行期绑定：会话级放行、本机浏览器收口、后台轮直播台与分支执行入口。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxBindings {

    private final SessionToolGrants sessionToolGrants;
    private final LocalBrowserTools localBrowserTools;
    private final SubAgentBranchRuntime branchRuntime;

    private volatile TeamMemberLiveFeed liveFeed;
    private volatile SubAgentBranchRuntime.TurnRunner branchTurnRunner;

    /** 本轮的根会话放行作用域键；供框架原生工具护栏与装配层共用。 */
    String toolGrantScope(ChatCommand cmd) {
        return sessionToolGrants == null ? null : sessionToolGrants.scopeKeyOf(cmd);
    }

    /** 这个工具是否已在当前根会话被用户放行（跨子助手/团队成员）。 */
    boolean toolGranted(String grantScope, String toolName) {
        return sessionToolGrants != null && sessionToolGrants.allowed(grantScope, toolName);
    }

    /** 收掉用户机器上的浏览器窗口（没有在跑的执行器时是空操作）。 */
    void closeLocalBrowser(String uid) {
        if (localBrowserTools == null) {
            return;
        }
        localBrowserTools.closeQuietly(uid);
    }

    /** 装配期绑定后台轮直播台（与分支执行器共用同一份，启动期一次）。 */
    void bindLiveFeed(TeamMemberLiveFeed feed) {
        this.liveFeed = feed;
        if (branchRuntime != null) {
            branchRuntime.bindLiveFeed(feed);
        }
    }

    /** 由 {@code AgentxConfiguration} 在装配期登记：{@code ChatService::chat}（含轮级互斥外壳的那个入口）。 */
    void bindBranchTurn(SubAgentBranchRuntime.TurnRunner runner) {
        this.branchTurnRunner = runner;
    }

    TeamMemberLiveFeed liveFeed() {
        return liveFeed;
    }

    SubAgentBranchRuntime.TurnRunner branchTurnRunner() {
        return branchTurnRunner;
    }
}
