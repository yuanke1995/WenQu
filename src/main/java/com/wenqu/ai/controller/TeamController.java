package com.wenqu.ai.controller;

import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.teamapi.TeamWebService;
import com.wenqu.ai.vo.team.TeamDrainVo;
import com.wenqu.ai.vo.team.TeamEnabledVo;
import com.wenqu.ai.vo.team.TeamFeedVo;
import com.wenqu.ai.vo.team.TeamInterruptVo;
import com.wenqu.ai.vo.team.TeamInboxDropVo;
import com.wenqu.ai.vo.team.TeamInboxVo;
import com.wenqu.ai.vo.team.TeamMemberVo;
import com.wenqu.ai.vo.team.TeamMessageVo;
import com.wenqu.ai.vo.team.TeamPendingVo;
import com.wenqu.ai.vo.team.TeamSendVo;
import com.wenqu.ai.vo.team.TeamTaskEventVo;
import com.wenqu.ai.vo.team.TeamTasksVo;
import com.wenqu.ai.vo.team.TeamToggleVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 智能体团队：会话级开关、成员列表、成员消息（UI 面板用；模型侧走 team_* 工具）。 */
@RestController
@Permission("chat:use")
@RequestMapping("/api/ai/team")
@RequiredArgsConstructor
@Tag(name = "智能体团队", description = "会话级团队开关、成员发现与消息")
public class TeamController {
    private final TeamWebService teamWebService;

    @Operation(summary = "读取会话团队开关", description = "从会话行读取（不是系统设置）")
    @GetMapping("/{sessionId}/enabled")
    public ResultJson<TeamEnabledVo> isEnabled(@PathVariable String sessionId) {
        return teamWebService.isEnabled(sessionId);
    }

    @Operation(summary = "会话团队开关", description = "开启/关闭当前会话的智能体团队模式（写会话行，不是系统设置）")
    @PostMapping("/{sessionId}/enabled")
    public ResultJson<TeamToggleVo> setEnabled(@PathVariable String sessionId,
                                               @RequestParam boolean enabled) {
        return teamWebService.setEnabled(sessionId, enabled);
    }

    @Operation(summary = "团队成员列表", description = "一棵树的成员名字、会话 id、状态（在线由进程内活实例判定）")
    @GetMapping("/{rootId}/members")
    public ResultJson<List<TeamMemberVo>> members(@PathVariable String rootId) {
        return teamWebService.members(rootId);
    }

    @Operation(summary = "最近团队消息", description = "跨成员聚合的最近消息（成员消息卡，读框架 TeamClient 邮箱）")
    @GetMapping("/{rootId}/messages")
    public ResultJson<List<TeamMessageVo>> messages(@PathVariable String rootId,
                                                    @RequestParam(defaultValue = "20") int limit) {
        return teamWebService.messages(rootId, limit);
    }

    @Operation(summary = "向成员发消息", description = "用户从面板向成员发消息（走框架 TeamClient 邮箱 + 唤醒）")
    @PostMapping("/{rootId}/send")
    public ResultJson<TeamSendVo> send(@PathVariable String rootId,
                                       @RequestParam String member,
                                       @RequestParam String message) {
        return teamWebService.send(rootId, member, message);
    }

    @Operation(summary = "叫停成员当前轮", description = "只停目标成员当前轮，排队消息保留；祖先/根可用")
    @PostMapping("/{rootId}/interrupt")
    public ResultJson<TeamInterruptVo> interrupt(@PathVariable String rootId,
                                                 @RequestParam String memberSessionId) {
        return teamWebService.interrupt(rootId, memberSessionId);
    }

    @Operation(summary = "收起整棵团队树", description = "根会话结束时叫停全部在线成员；显式操作，不随普通轮结束触发")
    @PostMapping("/{rootId}/drain")
    public ResultJson<TeamDrainVo> drain(@PathVariable String rootId) {
        return teamWebService.drain(rootId);
    }

    @Operation(summary = "成员会话回放", description = "查看某位团队成员自己的问答历史；归属按根会话校验，成员必须属于这棵树")
    @GetMapping("/{rootId}/member/{memberId}/history")
    public ResultJson<List<Map<String, Object>>> memberHistory(@PathVariable String rootId,
                                                               @PathVariable String memberId) {
        return teamWebService.memberHistory(rootId, memberId);
    }

    @Operation(summary = "成员轮直播流", description = "订阅某位团队成员正在跑的那一轮，事件与主问答完全相同。")
    @GetMapping(value = "/member/{memberId}/live", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter memberLive(@PathVariable String memberId) {
        return teamWebService.memberLive(memberId);
    }

    @Operation(summary = "团队任务图", description = "任务板节点与依赖边（读框架 TeamClient，写入由 team 工具承担）")
    @GetMapping("/{rootId}/tasks")
    public ResultJson<TeamTasksVo> tasks(@PathVariable String rootId) {
        return teamWebService.tasks(rootId);
    }

    @Operation(summary = "任务事件时间线", description = "任务变更账本：创建/依赖/指派/认领/完成/失败，供面板与 DAG 画布展示")
    @GetMapping("/{rootId}/tasks/{taskId}/events")
    public ResultJson<List<TeamTaskEventVo>> taskEvents(@PathVariable String rootId,
                                                        @PathVariable String taskId) {
        return teamWebService.taskEvents(rootId, taskId);
    }

    @Operation(summary = "团队动态时间轴", description = "最近成员消息与任务事件按时间倒序合并")
    @GetMapping("/{rootId}/feed")
    public ResultJson<TeamFeedVo> feed(@PathVariable String rootId,
                                       @RequestParam(defaultValue = "50") int limit) {
        return teamWebService.feed(rootId, limit);
    }

    @Operation(summary = "团队成员待确认项", description = "根会话下所有成员当前挂起的工具审批")
    @GetMapping("/{rootId}/pending")
    public ResultJson<TeamPendingVo> pending(@PathVariable String rootId) {
        return teamWebService.pending(rootId);
    }

    @Operation(summary = "团队收件箱队列投影", description = "排队中与最近已读的团队输入项（成员维度/lead 维度）")
    @GetMapping("/{rootId}/inbox")
    public ResultJson<TeamInboxVo> inbox(@PathVariable String rootId,
                                         @RequestParam(required = false) String member,
                                         @RequestParam(defaultValue = "true") boolean includeApplied,
                                         @RequestParam(defaultValue = "20") int limit) {
        return teamWebService.inbox(rootId, member, includeApplied, limit);
    }

    @Operation(summary = "取消收件箱排队项", description = "只允许取消仍在排队的项；已读项不可撤回")
    @PostMapping("/{rootId}/inbox/{itemId}/drop")
    public ResultJson<TeamInboxDropVo> dropInbox(@PathVariable String rootId,
                                                 @PathVariable String itemId) {
        return teamWebService.dropInbox(rootId, itemId);
    }
}
