package com.wenqu.ai.controller;

import com.wenqu.ai.dto.QaFeedbackRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.qaapi.QaWebService;
import com.wenqu.ai.vo.qa.QaActionsVo;
import com.wenqu.ai.vo.qa.QaAlertsVo;
import com.wenqu.ai.vo.qa.QaBadCaseRowVo;
import com.wenqu.ai.vo.qa.QaSummaryVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 问答反馈与数据看板。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.qaapi.QaWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "反馈与看板", description = "回答反馈、数据统计看板")
public class QaController {

    private final QaWebService webService;

    @Operation(summary = "提交回答反馈", description = "对 AI 回答进行 👍👎 评价，可选填写反馈文本（仅能评价本人会话内的消息）")
    @Permission("chat:use")
    @PostMapping("/feedback")
    public ResultJson<String> feedback(
            @Parameter(description = "{\"messageId\": \"消息ID\", \"rating\": 1|0, \"feedbackText\": \"可选反馈文本\"}")
            @RequestBody QaFeedbackRequest body) {
        return webService.feedback(body);
    }

    @Operation(summary = "差评样本列表", description = "👎 样本按时间倒序（含问题/回答摘要/反馈说明/引用块），供看板反馈回流：加入评估集或补知识块")
    @Permission("stats:read")
    @GetMapping("/analytics/badcases")
    public ResultJson<List<QaBadCaseRowVo>> badCases(
            @Parameter(description = "返回上限（默认 50，最大 100）")
            @RequestParam(value = "limit", required = false, defaultValue = "50") Integer limit) {
        return webService.badCases(limit);
    }

    @Operation(summary = "看板统计",
            description = "按时间范围聚合：问答量、满意率、引用率、无命中率、热门/无命中 TOP10、"
                    + "上期对比（prev）、每日趋势（trend）与健康度（health）。range=7/30/90，0=全部")
    @Permission("stats:read")
    @GetMapping("/analytics/summary")
    public ResultJson<QaSummaryVo> analytics(
            @Parameter(description = "统计范围（天）：7 / 30 / 90；0=全部")
            @RequestParam(value = "range", required = false, defaultValue = "30") Integer range) {
        return webService.analytics(range);
    }

    @Operation(summary = "待办闭环队列",
            description = "差评 / 知识缺口 / 待标注三源合一：counts=各类计数与本周已闭环数，rows=按时间倒序的待处理项")
    @Permission("stats:read")
    @GetMapping("/analytics/actions")
    public ResultJson<QaActionsVo> actions(
            @Parameter(description = "统计范围（天）：7 / 30 / 90；0=全部")
            @RequestParam(value = "range", required = false, defaultValue = "30") Integer range) {
        return webService.actions(range);
    }

    @Operation(summary = "看板阈值告警",
            description = "按近 7 天窗口计算无命中率 / 满意率是否越过阈值，并附带最近体检状态；供页头预警横幅与定时任务共用")
    @Permission("stats:read")
    @GetMapping("/analytics/alerts")
    public ResultJson<QaAlertsVo> alerts() {
        return webService.alerts();
    }
}
