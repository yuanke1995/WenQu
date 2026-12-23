package com.wenqu.ai.controller;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.teamapi.TeamWebService;
import com.wenqu.ai.vo.team.TeamInboxDropVo;
import com.wenqu.ai.vo.team.TeamInboxItemVo;
import com.wenqu.ai.vo.team.TeamInboxVo;

/** 团队收件箱队列投影接口契约：路由、参数透传与返回字段。 */
class TeamInboxControllerTest {

    private TeamWebService webService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        webService = mock(TeamWebService.class);
        mvc = MockMvcBuilders.standaloneSetup(new TeamController(webService)).build();
    }

    @Test
    @DisplayName("GET 收件箱队列：返回 queued 与 items 字段")
    void inboxReturnsProjection() throws Exception {
        TeamInboxItemVo item = new TeamInboxItemVo("i1", "child-1", "a", "MESSAGE", "lead",
                "请认领 task-1", "QUEUED", 1700000000000L, 0L, "", 0, "");
        when(webService.inbox("root-1", "child-1", true, 20))
                .thenReturn(ResultJson.ok(new TeamInboxVo("root-1", 1, List.of(item))));

        mvc.perform(get("/api/ai/team/root-1/inbox").param("member", "child-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.queued").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value("i1"))
                .andExpect(jsonPath("$.data.items[0].memberName").value("a"))
                .andExpect(jsonPath("$.data.items[0].status").value("QUEUED"));
        verify(webService).inbox("root-1", "child-1", true, 20);
    }

    @Test
    @DisplayName("POST 取消排队项：返回 dropped 字段")
    void dropReturnsResult() throws Exception {
        when(webService.dropInbox("root-1", "i1"))
                .thenReturn(ResultJson.ok(new TeamInboxDropVo(true)));

        mvc.perform(post("/api/ai/team/root-1/inbox/i1/drop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.dropped").value(true));
        verify(webService).dropInbox("root-1", "i1");
    }
}
