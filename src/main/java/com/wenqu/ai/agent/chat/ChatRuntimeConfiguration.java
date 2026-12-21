package com.wenqu.ai.agent.chat;

import com.wenqu.ai.service.chat.ChatAttachmentService;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserImageService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ChatRunRuntime 的装配声明（等价于组件扫描下的 @Service，构造参数仍走构造器注入）。
 */
@Configuration
@RequiredArgsConstructor
class ChatRuntimeConfiguration {

    private final ConfigService configService;
    private final ChatRunBus chatRunBus;
    private final SessionEventService sessionEventService;
    private final SessionService sessionService;
    private final TurnStateStore turnStateStore;
    private final UserImageService userImages;
    private final ChatAttachmentService chatAttachments;

    @Bean
    ChatRunRuntime chatRunRuntime() {
        return new ChatRunRuntime(configService, chatRunBus, sessionEventService, sessionService,
                turnStateStore, userImages, chatAttachments);
    }
}
