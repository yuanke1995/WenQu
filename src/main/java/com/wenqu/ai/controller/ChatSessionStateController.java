package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.vo.session.SessionCompactVo;
import com.wenqu.ai.vo.session.SessionTodosVo;
import com.wenqu.ai.dto.ChatSessionCompactRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.sessionapi.ChatSessionStateWebService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 会话运行态：待办清单与上下文压缩。 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "会话运行态", description = "会话的模型覆盖、上下文压缩、待办与权限档")
public class ChatSessionStateController {
    private final ChatSessionStateWebService stateWebService;

    @Permission("session:read")
    @GetMapping("/session/{sessionId}/todos")
    public ResultJson<SessionTodosVo> getSessionTodos(@PathVariable("sessionId") String sessionId,
                                      @RequestParam(value = "turnId", required = false) String turnId) {
        return stateWebService.getSessionTodos(sessionId, turnId);
    }

    @Permission("session:write")
    @PostMapping("/session/{sessionId}/compact")
    public ResultJson<SessionCompactVo> compactSession(@PathVariable("sessionId") String sessionId,
                                     @RequestBody(required = false) ChatSessionCompactRequest body,
                                     HttpServletRequest httpRequest) {
        return stateWebService.compactSession(sessionId, body, httpRequest);
    }
}
