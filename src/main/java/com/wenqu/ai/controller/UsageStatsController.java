package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.UsageStatsService;
import com.wenqu.ai.vo.ops.UsageStatsVo;
import com.wenqu.ai.util.RequestUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import com.wenqu.ai.security.Permission;

/**
 * 使用统计（个人用量）控制器。
 * 数据口径：推理用量台账 c_ai_usage_log（所有经多供应商路由的 LLM 调用统一记账）；
 * 无真实用户身份（SYSTEM）时没有可归属的个人用量，返回空结构。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "使用统计", description = "个人 Token 用量统计：统计卡/活动热力图/每日趋势/模型占比")
public class UsageStatsController {

    private final UsageStatsService usageStatsService;

    @Operation(summary = "个人用量统计",
            description = "cards=全时段统计卡（累计/峰值 Token、最长聊天时长、当前/最长连续天数）；"
                    + "heatmap=近365天稀疏日清单；trend/models=时间范围内每日×模型趋势与模型占比；"
                    + "kinds=同窗口按用途占比（对话问答 / 子智能体分支 / 历史压缩 / "
                    + "引用自检 / 记忆提取 / 智能体咨询）——辅助调用的开销没有对应消息，只有这里看得见")
    @Permission("stats:self")
    @GetMapping("/stats/usage")
    public ResultJson<UsageStatsVo> usage(
            @Parameter(description = "趋势与模型占比的时间范围（天）：7 或 30")
            @RequestParam(value = "range", defaultValue = "30") Integer range) {
        String uid = RequestUser.uid();
        if (RequestUser.SYSTEM.equals(uid)) {
            return ResultJson.ok(UsageStatsService.empty());
        }
        return ResultJson.ok(usageStatsService.usage(uid, range));
    }
}