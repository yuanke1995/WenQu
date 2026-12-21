package com.wenqu.ai.controller;

import com.wenqu.ai.dto.MemorySaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.memoryapi.MemoryWebService;
import com.wenqu.ai.vo.memory.MemoryFileVo;
import com.wenqu.ai.vo.memory.MemoryOverviewVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 个人长期记忆面板（仅本人）：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.memoryapi.MemoryWebService。 */
@RestController
@RequestMapping("/api/ai/memory")
@RequiredArgsConstructor
@Tag(name = "长期记忆", description = "个人记忆文件查看与治理（仅本人）")
public class MemoryController {

    private final MemoryWebService webService;

    @Operation(summary = "我的记忆概览", description = "返回 MEMORY.md 内容、大小/token、上限、日账清单与最后合并时间")
    @Permission("self:memory")
    @GetMapping
    public ResultJson<MemoryOverviewVo> overview(
            @Parameter(description = "智能体 id（可空=用户级记忆；非空=该智能体的专属记忆，须为本人的智能体）")
            @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.overview(agentId);
    }

    @Operation(summary = "读取某个记忆文件", description = "path=MEMORY.md 或 memory/YYYY-MM-DD.md；日账只读")
    @Permission("self:memory")
    @GetMapping("/content")
    public ResultJson<MemoryFileVo> content(
            @Parameter(description = "MEMORY.md 或 memory/YYYY-MM-DD.md")
            @RequestParam("path") String path,
            @Parameter(description = "智能体 id（可空=用户级记忆）")
            @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.content(path, agentId);
    }

    @Operation(summary = "保存 MEMORY.md", description = "{\"content\":\"...\"}；仅本人；超过 token 上限拒绝")
    @Permission("self:memory")
    @PutMapping
    public ResultJson<MemoryOverviewVo> save(@RequestBody MemorySaveRequest body,
            @Parameter(description = "智能体 id（可空=用户级记忆）")
            @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.save(body, agentId);
    }

    @Operation(summary = "按上限裁剪 MEMORY.md", description = "把 MEMORY.md 确定性裁剪到容量上限（固定 3000 token）对应的字符预算")
    @Permission("self:memory")
    @PostMapping("/compact")
    public ResultJson<MemoryOverviewVo> compact(
            @Parameter(description = "智能体 id（可空=用户级记忆）")
            @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.compact(agentId);
    }

    @Operation(summary = "清空我的全部记忆", description = "删除 MEMORY.md、全部日账、归档与 consolidation 游标；不可恢复")
    @Permission("self:memory")
    @DeleteMapping
    public ResultJson<MemoryOverviewVo> clear(
            @Parameter(description = "智能体 id（可空=用户级记忆）")
            @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.clear(agentId);
    }

    @Operation(summary = "删除某天日账", description = "date=YYYY-MM-DD；只删那一天的原始记录，不回改 MEMORY.md")
    @Permission("self:memory")
    @DeleteMapping("/daily")
    public ResultJson<MemoryOverviewVo> deleteDaily(
            @Parameter(description = "YYYY-MM-DD")
            @RequestParam("date") String date,
            @Parameter(description = "智能体 id（可空=用户级记忆）")
            @RequestParam(value = "agentId", required = false) String agentId) {
        return webService.deleteDaily(date, agentId);
    }
}
