package com.wenqu.ai.startup;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 孤儿轮扫描的真孤儿判据：回答消息行尚未落库、但 Run 仍活跃时，
 * 只是「慢」不是「没人跟」，既不接续也不计入「发现 N 条」。
 */
class OrphanTurnRunnerTest {

    @BeforeEach
    void initTableInfo() {
        // LambdaQueryWrapper 依赖 MP 的 TableInfo lambda 缓存；纯单测手动补登记
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Message.class);
        TableInfoHelper.initTableInfo(assistant, ToolApproval.class);
    }

    private static Message ask(String sessionId, String turnId) {
        Message m = new Message();
        m.setSessionId(sessionId);
        m.setTurnId(turnId);
        m.setRole("user");
        m.setCreateTime(LocalDateTime.now());
        return m;
    }

    @Test
    @DisplayName("有活轮把手的候选不算孤儿：不接续、发现数为 0、不报假 WARN")
    void aliveTurnIsNotAnOrphan() {
        MessageMapper messageMapper = mock(MessageMapper.class);
        ToolApprovalMapper approvalMapper = mock(ToolApprovalMapper.class);
        OrphanOwnerResolver ownerResolver = mock(OrphanOwnerResolver.class);
        FrameworkSessions sessions = mock(FrameworkSessions.class);
        ConfigService configService = mock(ConfigService.class);
        RunLiveEventPublisher chatRunBus = mock(RunLiveEventPublisher.class);

        when(configService.getInt(anyString(), any(Integer.class))).thenReturn(60);
        when(messageMapper.selectList(any())).thenReturn(List.of(ask("s-alive", "t1")));
        when(approvalMapper.selectList(any())).thenReturn(List.of());
        when(chatRunBus.aliveAnywhere("s-alive")).thenReturn(true);

        OrphanTurnRunner runner = new OrphanTurnRunner(messageMapper, approvalMapper, ownerResolver,
                sessions, configService, chatRunBus);

        assertThat(runner.sweep()).isZero();
        assertThat(runner.lastSweep().found()).isZero();
        verify(sessions, never()).requestFollow(anyString(), anyString(), anyString(), anyBoolean(), any());
    }

    @Test
    @DisplayName("无活轮把手且总线无活轮才判真孤儿并接续")
    void deadTurnIsResumed() {
        MessageMapper messageMapper = mock(MessageMapper.class);
        ToolApprovalMapper approvalMapper = mock(ToolApprovalMapper.class);
        OrphanOwnerResolver ownerResolver = mock(OrphanOwnerResolver.class);
        FrameworkSessions sessions = mock(FrameworkSessions.class);
        ConfigService configService = mock(ConfigService.class);
        RunLiveEventPublisher chatRunBus = mock(RunLiveEventPublisher.class);

        when(configService.getInt(anyString(), any(Integer.class))).thenReturn(60);
        when(messageMapper.selectList(any())).thenReturn(List.of(ask("s-orphan", "t2")));
        when(approvalMapper.selectList(any())).thenReturn(List.of());
        when(chatRunBus.aliveAnywhere("s-orphan")).thenReturn(false);
        when(ownerResolver.resolve("s-orphan")).thenReturn(new OrphanOwnerResolver.Owner("u1", null));

        OrphanTurnRunner runner = new OrphanTurnRunner(messageMapper, approvalMapper, ownerResolver,
                sessions, configService, chatRunBus);

        assertThat(runner.sweep()).isEqualTo(1);
        assertThat(runner.lastSweep().found()).isEqualTo(1);
        verify(sessions).requestFollow("s-orphan", "u1", "t2", true, null);
    }
}
