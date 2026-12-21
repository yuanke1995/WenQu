package com.wenqu.ai.agent.chat;

import com.wenqu.ai.service.ChatAttachmentService;
import com.wenqu.ai.service.ChatRunBus;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.service.SessionEventService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.service.UserImageService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ChatRunRuntime 的装配声明（等价于组件扫描下的 @Service，构造参数仍走构造器注入）。
 */
@Configuration
class ChatRuntimeConfiguration {

    @Bean
    ChatRunRuntime chatRunRuntime(ConfigService configService,
                                  ChatRunBus chatRunBus,
                                  SessionEventService sessionEventService,
                                  SessionService sessionService,
                                  TurnStateStore turnStateStore,
                                  UserImageService userImages,
                                  ChatAttachmentService chatAttachments) {
        return new ChatRunRuntime(configService, chatRunBus, sessionEventService, sessionService,
                turnStateStore, userImages, chatAttachments);
    }
}
