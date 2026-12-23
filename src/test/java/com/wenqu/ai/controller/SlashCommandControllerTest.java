package com.wenqu.ai.controller;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.wenqu.ai.agent.slash.SlashCommandContext;
import com.wenqu.ai.agent.slash.SlashCommandResult;
import com.wenqu.ai.agent.slash.SlashCommandService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.slash.SlashCommandVo;

/** 斜杠命令接口契约：路由、字段名、kind 小写 wire 值与请求透传（standalone MockMvc）。 */
class SlashCommandControllerTest {

    private MockMvc mvc;
    private SlashCommandService service;

    @BeforeEach
    void setUp() {
        RequestUser.set("u1", null, List.of("user"));
        service = mock(SlashCommandService.class);
        mvc = MockMvcBuilders.standaloneSetup(new SlashCommandController(service)).build();
    }

    @AfterEach
    void cleanup() {
        RequestUser.clear();
    }

    @Test
    @DisplayName("GET 目录：返回命令项字段，sessionId 透传到服务层")
    void catalogReturnsCommands() throws Exception {
        when(service.catalog(any())).thenReturn(List.of(new SlashCommandVo(
                "team", List.of("团队"), "智能体团队", "开启或关闭当前会话的智能体团队",
                "[on|off]", "server", true, true, "team")));
        mvc.perform(get("/api/ai/slash-commands").param("sessionId", "s9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].name").value("team"))
                .andExpect(jsonPath("$.data[0].aliases[0]").value("团队"))
                .andExpect(jsonPath("$.data[0].title").value("智能体团队"))
                .andExpect(jsonPath("$.data[0].argsHint").value("[on|off]"))
                .andExpect(jsonPath("$.data[0].executor").value("server"))
                .andExpect(jsonPath("$.data[0].requiresSession").value(true))
                .andExpect(jsonPath("$.data[0].mutates").value(true))
                .andExpect(jsonPath("$.data[0].icon").value("team"));
        ArgumentCaptor<SlashCommandContext> cap = ArgumentCaptor.forClass(SlashCommandContext.class);
        verify(service).catalog(cap.capture());
        org.junit.jupiter.api.Assertions.assertEquals("u1", cap.getValue().uid());
        org.junit.jupiter.api.Assertions.assertEquals("s9", cap.getValue().sessionId());
    }

    @Test
    @DisplayName("POST 执行：kind 序列化为小写，effects 原样回传")
    void executeReturnsResult() throws Exception {
        when(service.execute(any(), any())).thenReturn(
                SlashCommandResult.success("已开启智能体团队", Map.of("team", true)));
        mvc.perform(post("/api/ai/slash-commands/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"s1\",\"line\":\"/team on\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.kind").value("success"))
                .andExpect(jsonPath("$.data.text").value("已开启智能体团队"))
                .andExpect(jsonPath("$.data.effects.team").value(true));
        ArgumentCaptor<SlashCommandContext> ctxCap = ArgumentCaptor.forClass(SlashCommandContext.class);
        ArgumentCaptor<String> lineCap = ArgumentCaptor.forClass(String.class);
        verify(service).execute(ctxCap.capture(), lineCap.capture());
        org.junit.jupiter.api.Assertions.assertEquals("s1", ctxCap.getValue().sessionId());
        org.junit.jupiter.api.Assertions.assertEquals("/team on", lineCap.getValue());
    }
}
