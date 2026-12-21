package com.wenqu.ai.agent.chat;

import com.wenqu.ai.service.chat.ChatRunBus;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 别的副本转过来的叫停要在本副本（宿主）落地：动作与本地停止同一条路径，不另写一份。
 */
@Component
@RequiredArgsConstructor
class ChatRemoteCommandBinder {

    private final ChatRunRuntime runtime;
    private final ChatRunBus chatRunBus;

    @PostConstruct
    void bindRemoteCommands() {
        chatRunBus.registerCommandHandler("stop", (session, payload) ->
                runtime.stopTurn(session, payload.getString("userId")));
    }
}
