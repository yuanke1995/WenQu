package com.wenqu.ai.controller;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.wenqu.ai.model.WorkspaceItem;
import com.wenqu.ai.service.workspace.WorkspaceFileService;
import com.wenqu.ai.service.workspace.WorkspaceCommandService;
import com.wenqu.ai.service.workspace.WorkspaceDownloadService;
import com.wenqu.ai.service.workspace.WorkspaceQueryService;
import com.wenqu.ai.service.workspace.WorkspaceViewAssembler;
import com.wenqu.ai.service.workspace.WorkspaceItemService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.util.RequestUser;

/**
 * 工作区事项接口契约：路由、字段名与状态码（standalone MockMvc，不起 Spring 上下文）。
 * 业务判定在 {@code WorkspaceItemServiceTest} 覆盖。
 */
class WorkspaceItemControllerTest {

    private MockMvc mvc;
    private WorkspaceItemService itemService;

    @BeforeEach
    void setUp() {
        RequestUser.set("u1", null, List.of("user"));
        WorkspaceService projectService = mock(WorkspaceService.class);
        WorkspaceFileService fileService = mock(WorkspaceFileService.class);
        itemService = mock(WorkspaceItemService.class);
        WorkspaceViewAssembler view = new WorkspaceViewAssembler(
                projectService, mock(com.wenqu.ai.executor.ExecutorRegistry.class));
        WorkspaceQueryService query = new WorkspaceQueryService(projectService, fileService, itemService, view);
        WorkspaceCommandService command = new WorkspaceCommandService(projectService, fileService, itemService,
                mock(com.wenqu.ai.executor.ExecutorService.class), view);
        WorkspaceDownloadService download = new WorkspaceDownloadService(fileService);
        mvc = MockMvcBuilders.standaloneSetup(new WorkspaceController(query, command, download)).build();
    }

    @AfterEach
    void cleanup() {
        RequestUser.clear();
    }

    private static WorkspaceItem item(String id, String status) {
        WorkspaceItem it = new WorkspaceItem();
        it.setId(id);
        it.setWorkspaceId("p1");
        it.setTitle("把接口文档补完");
        it.setStatus(status);
        return it;
    }

    @Test
    @DisplayName("GET 事项清单：返回 workspaceId/title/status 字段")
    void listsItems() throws Exception {
        when(itemService.list("u1", "p1")).thenReturn(List.of(item("i1", "open")));
        mvc.perform(get("/api/ai/project/p1/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].id").value("i1"))
                .andExpect(jsonPath("$.data[0].title").value("把接口文档补完"))
                .andExpect(jsonPath("$.data[0].status").value("open"));
    }

    @Test
    @DisplayName("POST 新增事项：标题透传，返回新行")
    void createsItem() throws Exception {
        when(itemService.create(eq("u1"), eq("p1"), eq("补测试"), any(), any()))
                .thenReturn(item("i2", "open"));
        mvc.perform(post("/api/ai/project/p1/items").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"补测试\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value("i2"));
    }

    @Test
    @DisplayName("PUT 勾掉事项：状态透传")
    void updatesItemStatus() throws Exception {
        when(itemService.update("u1", "p1", "i1", new WorkspaceItemService.UpdateCmd(null, null, "done", null)))
                .thenReturn(item("i1", "done"));
        mvc.perform(put("/api/ai/project/p1/items/i1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"done\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("done"));
    }

    @Test
    @DisplayName("DELETE 事项：只删这一条")
    void deletesItem() throws Exception {
        mvc.perform(delete("/api/ai/project/p1/items/i1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        verify(itemService).delete("u1", "p1", "i1");
    }
}
