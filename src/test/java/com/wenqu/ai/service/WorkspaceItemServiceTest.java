package com.wenqu.ai.service;

import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wenqu.ai.mapper.WorkspaceItemMapper;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.WorkspaceItem;
import com.wenqu.ai.service.workspace.WorkspaceItemService;
import com.wenqu.ai.service.workspace.WorkspaceService;

/**
 * 工作区事项判定核：标题校验、状态白名单、模板复制回到 open。
 * 纯单测，Mapper 用 Mockito 假件，不起 Spring 上下文。
 */
class WorkspaceItemServiceTest {

    private WorkspaceItemMapper mapper;
    private WorkspaceService projectService;
    private WorkspaceItemService service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), WorkspaceItem.class);
        mapper = mock(WorkspaceItemMapper.class);
        projectService = mock(WorkspaceService.class);
        when(projectService.ownedOrNull("u", "p")).thenReturn(new Workspace());
        service = new WorkspaceItemService(mapper, projectService);
    }

    @Test
    @DisplayName("标题为空/过长直接拒绝，不落库")
    void rejectsBadTitle() {
        assertThatThrownBy(() -> service.create("u", "p", "  ", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create("u", "p", "x".repeat(201), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        verify(mapper, times(0)).insert(any(WorkspaceItem.class));
    }

    @Test
    @DisplayName("状态只接受 open/doing/done，非法值不静默丢弃")
    void rejectsUnknownStatus() {
        WorkspaceItem item = new WorkspaceItem();
        item.setId("i1");
        item.setUid("u");
        item.setWorkspaceId("p");
        when(mapper.selectById("i1")).thenReturn(item);

        assertThatThrownBy(() -> service.update("u", "p", "i1",
                new WorkspaceItemService.UpdateCmd(null, null, "finished", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("模板复制：事项回到 open、不继承会话关联")
    void copyItemsResetsToOpen() {
        WorkspaceItem src = new WorkspaceItem();
        src.setId("old");
        src.setUid("u");
        src.setWorkspaceId("p");
        src.setTitle("把接口文档补完");
        src.setNote("第二章");
        src.setStatus(WorkspaceItem.STATUS_DONE);
        src.setSessionId("s-old");
        src.setSortNo(2);
        when(mapper.selectList(any())).thenReturn(List.of(src));

        int n = service.copyItems("u", "p", "p-new");

        assertThat(n).isEqualTo(1);
        ArgumentCaptor<WorkspaceItem> captor = ArgumentCaptor.forClass(WorkspaceItem.class);
        verify(mapper).insert(captor.capture());
        WorkspaceItem copy = captor.getValue();
        assertThat(copy.getWorkspaceId()).isEqualTo("p-new");
        assertThat(copy.getStatus()).isEqualTo(WorkspaceItem.STATUS_OPEN);
        assertThat(copy.getSessionId()).isNull();
        assertThat(copy.getTitle()).isEqualTo("把接口文档补完");
    }
}
