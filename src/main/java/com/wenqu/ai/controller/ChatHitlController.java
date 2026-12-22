package com.wenqu.ai.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlApprovalResultVo;
import com.wenqu.ai.vo.hitl.HitlAskAnswerResultVo;
import com.wenqu.ai.vo.hitl.HitlAskCardsVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardsVo;
import com.wenqu.ai.vo.hitl.HitlSessionEventsVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalsVo;
import com.wenqu.ai.vo.hitl.HitlToolOutputSearchVo;
import com.wenqu.ai.dto.HitlApprovalRequest;
import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.HitlPlanApprovalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.hitlapi.HitlWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 人在回路（HITL）的裁决入口：工具审批、提问作答、计划批准，以及工具大输出外溢原文读回。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；裁决/恢复/外溢读回在 {@link HitlWebService}。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "人在回路", description = "工具审批、askUser 提问、执行计划批准与工具外溢原文")
public class ChatHitlController {

    private final HitlWebService hitlWebService;

    @Operation(summary = "工具执行审批", description = "裁决智能体的工具执行请求（approval_required 事件下发）：仅本轮用户本人可批，"
            + "拒绝/超时后模型会收到未执行错误并继续回答；审批挂起为内存态，刷新页面即失效。"
            + "body 传 {approved:true, scope:'session'} 为「本次会话都允许」：同一工具在本次会话内不再弹卡"
            + "（按工具名放行，不过期到别的工具/别的会话）")
    @Permission("chat:approve")
    @PostMapping("/tool-approval/{approvalId}")
    public ResultJson<HitlApprovalResultVo> resolveToolApproval(
            @Parameter(description = "审批请求 ID（approval_required 事件下发）")
            @PathVariable("approvalId") String approvalId,
            @RequestBody HitlApprovalRequest body) {
        return hitlWebService.resolveToolApproval(approvalId, body);
    }

    @Operation(summary = "工具审批记录（恢复）", description = "按审批 ID 取本人的审批记录（tool.approval 通知点击后重建审批卡用）；" +
            "不存在/非本人返回 null。内存态可能已失效（进程重启/超时），此时记录状态为终态，卡片提示已处理。")
    @Permission("chat:approve")
    @GetMapping("/tool-approval/pending")
    public ResultJson<HitlToolApprovalsVo> listPendingToolApprovals(
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId) {
        return hitlWebService.listPendingToolApprovals(sessionId);
    }

    @Permission("chat:approve")
    @GetMapping("/tool-approval/{approvalId}")
    public ResultJson<HitlApprovalRecordVo> getToolApproval(
            @Parameter(description = "审批请求 ID")
            @PathVariable("approvalId") String approvalId) {
        return hitlWebService.getToolApproval(approvalId);
    }

    @Operation(summary = "回答智能体提问", description = "回答智能体的结构化提问（ask_user 事件下发，人在回路）：仅本轮用户本人可答，"
            + "答案作为工具结果回给模型继续本轮回答。提问卡持久化在 c_ai_tool_approval（PENDING→终态），"
            + "等待期间客户端断开不中止本轮，故刷新页面/换设备后仍可经 /ask-user/pending 取回卡片作答。"
            + "body 传 {answers:[...]} 为作答（与问题下标对齐）；传 {ignore:true} 为忽略（不作答）。"
            + "超时与忽略都不替用户选答案。返回 false 表示这次作答没能送达（已收尾，或唤醒句柄随进程重启消失）。"
            + "前台等待已结束的提问卡（CONTINUED）仍可答：本端点只收尾那一行并回 {continued:true}，"
            + "由客户端把整批答案作为一条用户消息送进会话。")
    @Permission("chat:approve")
    @PostMapping("/ask-user/{askId}")
    public ResultJson<HitlAskAnswerResultVo> answerAgentAsk(
            @Parameter(description = "提问 ID（ask_user 事件下发）")
            @PathVariable("askId") String askId,
            @RequestBody HitlAskRequest body) {
        return hitlWebService.answerAgentAsk(askId, body);
    }

    @Operation(summary = "待答提问（恢复）", description = "按会话列本人仍挂在 PENDING 的 askUser 提问卡，"
            + "供前端在会话加载/切换与点开 tool.ask 通知时重建卡片。返回 items：{askId,questions,timeoutMs,"
            + "remainingMs,createdAt,expired,live}；live=false 表示唤醒句柄已不在（进程重启），作答送不到模型。")
    @Permission("chat:approve")
    @GetMapping("/ask-user/pending")
    public ResultJson<HitlAskCardsVo> listPendingAsks(
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId) {
        return hitlWebService.listPendingAsks(sessionId);
    }

    @Operation(summary = "工具完整输出（外溢原文读回）", description = "读回一条被外溢存储的工具原文（沙盒输出、读到的整份文件等）。"
            + "工具卡片超过展示上限时不再「截断即丢」：完整原文落盘，卡片留 spillId，这里按需读回。"
            + "三种看法：不带参数=从头一次给一段（512K 字符，响应里 next 是下一段偏移）；带 offset=按字符续读；"
            + "带 line=按<b>行</b>窗口读（自动给命中行留上文，翻日志与检索跳读用它，一次最多 500 行）。"
            + "整份找词用 /tool-output/{spillId}/search。"
            + "归属只认发起人本人（目录按 uid 哈希 + meta 二次校验），非本人/已过期清理/未开启外溢一律报错而不是回空壳。")
    @Permission("chat:tool-output")
    @GetMapping("/tool-output/{spillId}")
    public ResultJson<?> getToolOutput(
            @Parameter(description = "外溢标识（工具卡片 spillId / argsSpillId）")
            @PathVariable("spillId") String spillId,
            @Parameter(description = "从第几个字符开始读（默认 0）")
            @RequestParam(value = "offset", defaultValue = "0") Integer offset,
            @Parameter(description = "本次最多读多少字符（默认与上限同为 512K）")
            @RequestParam(value = "limit", required = false) Integer limit,
            @Parameter(description = "按行读：从第几行开始（1-based，给定时走行窗口）")
            @RequestParam(value = "line", required = false) Integer line,
            @Parameter(description = "按行读：最多给几行（默认 200，上限 500）")
            @RequestParam(value = "lines", required = false) Integer lines) {
        return hitlWebService.getToolOutput(spillId, offset, limit, line, lines);
    }

    @Operation(summary = "工具完整输出·服务端检索", description = "在盘上那份<b>整份</b>留存原文里按行找关键字，返回命中行号与字符偏移"
            + "（上限 200 条命中，超出用 limited=true 交代还有多少）。前端只筛已读回那一段时，"
            + "「那句报错在 300 万字的日志里」永远筛不到——这条补齐「搜到 → 跳到那一段」。归属判据与读回同一条。")
    @Permission("chat:tool-output")
    @GetMapping("/tool-output/{spillId}/search")
    public ResultJson<HitlToolOutputSearchVo> searchToolOutput(
            @Parameter(description = "外溢标识")
            @PathVariable("spillId") String spillId,
            @Parameter(description = "关键字（整行包含匹配，忽略大小写）")
            @RequestParam("q") String q) {
        return hitlWebService.searchToolOutput(spillId, q);
    }

    @Operation(summary = "会话事件账本（过程回放）", description = "按会话读 c_ai_session_event：这一轮怎么跑出来的——工具步的起止与耗时、"
            + "人在回路三张卡、产物、子智能体编排、停止与失败，按写入顺序分轮列出（仅本人，默认最近 5 轮、上限 200 条）。"
            + "带 turn=<消息的 turnId> 时只返回那一轮（对话页逐气泡「过程」的取数）。"
            + "账本只服务事后回看与审计，不参与模型输入；正文与逐字增量不在这里（那些随消息落库）。")
    @Permission("session:read")
    @GetMapping("/session/{sessionId}/events")
    public ResultJson<HitlSessionEventsVo> listSessionEvents(
            @Parameter(description = "会话 ID")
            @PathVariable("sessionId") String sessionId,
            @Parameter(description = "最多返回几轮（默认 5，上限 20；带 turn"
                    + " 时无效）") @RequestParam(value = "turns", required = false) Integer turns,
            @Parameter(description = "只看这一轮（消息行的 turnId；"
                    + "留空=按会话分轮列出）") @RequestParam(value = "turn", required = false) String turn) {
        return hitlWebService.listSessionEvents(sessionId, turns, turn);
    }

    @Operation(summary = "深度执行计划裁决", description = "批准/退回重出/继续对话取代/拒绝 deep_plan_approval 事件下发的执行计划（人在回路）："
            + "批准可带编辑后的计划全文（body {approved:true,plan:\"...\"}，plan 空串=按模型原稿执行）；"
            + "退回重出（body {revise:true,plan:\"修改意见\"}）＝用户不满意本版，同一轮内模型按意见产出下一版，"
            + "可反复直到批准/拒绝/超时；继续对话（body {supersede:true,plan:\"修改意见\"}）＝用户带着修改意见继续对话，本版作废"
            + "（意见全文同时记进待办终态；本轮随即收口，前端随后把意见作为用户消息发出，新一轮按意见重做计划）；拒绝（approved:false）或超时=本轮终止。"
            + "仅本轮用户本人可裁决；记录持久化在 c_ai_tool_approval（tool_name=planApproval，"
            + "PENDING→REVISED/APPROVED/REJECTED/SUPERSEDED/TIMEOUT/STOPPED/INTERRUPTED），等待期间断开不中止本轮，"
            + "刷新/换设备后仍可经 /deep/plan-approval/pending 取回卡片（含版本链）继续裁决。")
    @Permission("chat:approve")
    @PostMapping("/deep/plan-approval/{planApprovalId}")
    public ResultJson<String> resolvePlanApproval(
            @Parameter(description = "计划批准 ID（deep_plan_approval"
                    + " 事件下发）") @PathVariable("planApprovalId") String planApprovalId,
            @RequestBody HitlPlanApprovalRequest body) {
        return hitlWebService.resolvePlanApproval(planApprovalId, body);
    }

    @Operation(summary = "待批准计划（恢复）", description = "按会话列本人仍挂在 PENDING 的执行计划批准卡，"
            + "供前端在会话加载/切换与点开 tool.approval 通知时重建卡片。返回 items："
            + "{planApprovalId,plan,timeoutMs,remainingMs,createdAt,expired,live}；live=false 表示唤醒句柄已不在"
            + "（进程重启），批准送不到模型。")
    @Permission("chat:approve")
    @GetMapping("/deep/plan-approval/pending")
    public ResultJson<HitlPlanCardsVo> listPendingPlans(
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId) {
        return hitlWebService.listPendingPlans(sessionId);
    }
}
