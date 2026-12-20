package com.wenqu.ai.controller;

import com.wenqu.ai.vo.session.SessionShareEnabledVo;
import com.wenqu.ai.vo.session.SessionShareRecordVo;
import com.wenqu.ai.vo.session.SessionShareVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.sessionapi.ChatShareWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

/** 会话分享（分享列表 / 开启 / 停止 / 清除记录）。 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "会话分享", description = "会话分享的开启、停用与访问统计")
public class ChatShareController {
    private final ChatShareWebService shareWebService;

    @Operation(summary = "我的会话分享列表", description = "枚举当前用户分享过的全部会话，含状态、访问量与悬空标记")
    @Permission("session:share")
    @GetMapping("/session-shares")
    public ResultJson<List<SessionShareRecordVo>> listMySessionShares() {
        return shareWebService.listMySessionShares();
    }

    @Operation(summary = "按会话停用分享", description = "分享管理页停用；会话已删除的悬空记录同样可停")
    @Permission("session:share")
    @DeleteMapping("/session-shares/{sessionId}")
    public ResultJson<String> stopShareBySession(@PathVariable("sessionId") String sessionId) {
        return shareWebService.stopShareBySession(sessionId);
    }

    @Operation(summary = "清除分享记录", description = "物理删除一条**已停止**的分享记录；生效中的返回 400，须先停止分享")
    @Permission("session:share")
    @DeleteMapping("/session-shares/{sessionId}/record")
    public ResultJson<String> purgeShareRecord(@PathVariable("sessionId") String sessionId) {
        return shareWebService.purgeShareRecord(sessionId);
    }

    @Operation(summary = "查询会话分享状态", description = "返回 {enabled, token, visitCount, lastVisitAt}；未分享返回 enabled=false。仅会话所有者可查")
    @Permission("session:share")
    @GetMapping("/session/{sessionId}/share")
    public ResultJson<SessionShareVo> getSessionShare(@PathVariable("sessionId") String sessionId) {
        return shareWebService.getSessionShare(sessionId);
    }

    @Operation(summary = "开启会话分享", description = "生成（或重新生成）只读分享链接；停止后重新开启会换新 token，旧链接立即失效。仅会话所有者可操作")
    @Permission("session:share")
    @PostMapping("/session/{sessionId}/share")
    public ResultJson<SessionShareEnabledVo> enableSessionShare(@PathVariable("sessionId") String sessionId) {
        return shareWebService.enableSessionShare(sessionId);
    }

    @Operation(summary = "停止会话分享", description = "停用后链接立即失效（记录保留，再次开启会换新 token）")
    @Permission("session:share")
    @DeleteMapping("/session/{sessionId}/share")
    public ResultJson<String> disableSessionShare(@PathVariable("sessionId") String sessionId) {
        return shareWebService.disableSessionShare(sessionId);
    }
}
