package com.wenqu.ai.controller;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SkillBatchRequest;
import com.wenqu.ai.dto.SkillCreateRequest;
import com.wenqu.ai.dto.SkillDisabledRequest;
import com.wenqu.ai.dto.SkillInstallRequest;
import com.wenqu.ai.dto.SkillRollbackRequest;
import com.wenqu.ai.dto.SkillUpdateRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.skill.SkillCommandService;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.service.skill.SkillDownloadService;
import com.wenqu.ai.service.skill.SkillQueryService;
import com.wenqu.ai.vo.skill.SkillBatchResultVo;
import com.wenqu.ai.vo.skill.SkillContentVo;
import com.wenqu.ai.vo.skill.SkillDeleteVo;
import com.wenqu.ai.vo.skill.SkillDetailVo;
import com.wenqu.ai.vo.skill.SkillDisabledVo;
import com.wenqu.ai.vo.skill.SkillFileContentVo;
import com.wenqu.ai.vo.skill.SkillListVo;
import com.wenqu.ai.vo.skill.SkillRowVo;
import com.wenqu.ai.vo.skill.SkillStatsVo;
import com.wenqu.ai.vo.skill.SkillVersionsVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 技能（Skills）：清单 / 正文审阅 / 用户自助安装与管理。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；查询/命令/下载在 service.skill 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/skill")
@RequiredArgsConstructor
@Tag(name = "技能（Skills）", description = "可插拔能力包：内置 + 用户自装 + 本会话工作区，按用户隔离")
public class SkillController {

    private final SkillQueryService queryService;
    private final SkillCommandService commandService;
    private final SkillDownloadService downloadService;

    // ==================== 读 ====================

    @Operation(summary = "可用技能清单",
            description = "内置 + 用户自装（+ 指定会话的沙盒工作区技能）；不含正文，同名只给生效那条")
    @Permission("skill:read")
    @GetMapping("/available")
    public ResultJson<List<SkillRowVo>> available(@RequestParam(value = "sessionId",

            required = false) String sessionId) {
        return queryService.available(sessionId);
    }

    @Operation(summary = "技能管理清单",
            description = "管理页数据源：来源/停用（本人）/可否编辑删除/体积/文件数/分类/使用统计，"
                    + "附带安装限制与页头统计条汇总")
    @Permission("skill:read")
    @GetMapping("/list")
    public ResultJson<SkillListVo> list(@RequestParam(value = "sessionId", required = false) String sessionId) {
        return queryService.list(sessionId);
    }

    @Operation(summary = "技能使用统计",
            description = "单条技能 30 天序列 + 最近触发会话（带标题反查）；抽屉「使用数据」Tab 数据源")
    @Permission("skill:read")
    @GetMapping("/stats")
    public ResultJson<SkillStatsVo> statsEndpoint(@RequestParam("name") String name) {
        return queryService.statsEndpoint(name);
    }

    @Operation(summary = "技能详情",
            description = "元信息 + 正文（模型看到的同源正文）+ raw（用户自装技能的 SKILL.md 原文，编辑用）+ 文件清单")
    @Permission("skill:read")
    @GetMapping("/detail")
    public ResultJson<SkillDetailVo> detail(@RequestParam("name") String name,
                             @RequestParam(value = "sessionId", required = false) String sessionId) {
        return queryService.detail(name, sessionId);
    }

    @Operation(summary = "技能正文",
            description = "按名取 SKILL.md 正文（含已停用的那条）；与模型本轮吃到的那份同源")
    @Permission("skill:read")
    @GetMapping("/content")
    public ResultJson<SkillContentVo> content(@RequestParam("name") String name,
                              @RequestParam(value = "sessionId", required = false) String sessionId) {
        return queryService.content(name, sessionId);
    }

    @Operation(summary = "技能文件正文", description = "用户自装技能目录下的文本文件（references/scripts 等），供详情页预览")
    @Permission("skill:read")
    @GetMapping("/file")
    public ResultJson<SkillFileContentVo> file(@RequestParam("name") String name,
                           @RequestParam("path") String path) {
        return queryService.file(name, path);
    }

    // ==================== 写：新建 / 安装 ====================

    @Operation(summary = "新建技能", description = "body: {name, description, content,"
            + " overwrite?, category?}；落到当前账号的 uid 级技能目录")
    @Permission("skill:write")
    @PostMapping
    public ResultJson<SkillRowVo> create(@RequestBody SkillCreateRequest body) {
        return commandService.create(body);
    }

    @Operation(summary = "从 URL 安装技能",
            description = "body: {url, name?, overwrite?}；仅 http/https 的 SKILL.md 原文（须含 frontmatter），来源域名白名单见系统设置")
    @Permission("skill:write")
    @PostMapping("/install")
    public CompletableFuture<ResultJson<SkillRowVo>> install(@RequestBody SkillInstallRequest body) {
        return ThreadPoolManager.future(() -> commandService.install(body));
    }

    @Operation(summary = "上传 zip 安装技能",
            description = "multipart: file（含 SKILL.md，可带 references/scripts）+ name? + overwrite?；逐条目做路径与体积校验")
    @Permission("skill:write")
    @PostMapping("/install/zip")
    public ResultJson<SkillRowVo> installZip(@RequestParam("file") MultipartFile file,
                                 @RequestParam(value = "name",
                                     required = false) String name,
                                 @RequestParam(value = "overwrite", required = false,
                                         defaultValue = "false") boolean overwrite) {
        return commandService.installZip(file, name, overwrite);
    }

    // ==================== 写：编辑 / 删除 / 停用 ====================

    @Operation(summary = "编辑技能", description = "body: {description?, content, category?}；只能改自己安装的技能，技能名不可改；旧版自动留快照")
    @Permission("skill:write")
    @PutMapping("/{name}")
    public ResultJson<SkillRowVo> update(@PathVariable("name") String name, @RequestBody SkillUpdateRequest body) {
        return commandService.update(name, body);
    }

    @Operation(summary = "版本历史", description = "编辑/覆盖前自动留存的 SKILL.md 快照列表（新→旧，最多 20 份）")
    @Permission("skill:read")
    @GetMapping("/{name}/versions")
    public ResultJson<SkillVersionsVo> versions(@PathVariable("name") String name) {
        return queryService.versions(name);
    }

    @Operation(summary = "回滚版本", description = "body: {ts}；把 SKILL.md 写回指定快照（当前内容先留新快照，附属文件不动）")
    @Permission("skill:write")
    @PostMapping("/{name}/rollback")
    public ResultJson<SkillRowVo> rollback(@PathVariable("name") String name, @RequestBody SkillRollbackRequest body) {
        return commandService.rollback(name, body);
    }

    @Operation(summary = "批量操作",
            description = "body: {names: [技能名], action: disable|enable|delete}；逐项校验归属与可操作性，返回逐项结果")
    @Permission("skill:write")
    @PostMapping("/batch")
    public ResultJson<SkillBatchResultVo> batch(@RequestBody SkillBatchRequest body) {
        return commandService.batch(body);
    }

    @Operation(summary = "删除技能", description = "只能删自己安装的技能；内置技能只读，工作区技能随会话走")
    @Permission("skill:delete")
    @DeleteMapping("/{name}")
    public ResultJson<SkillDeleteVo> delete(@PathVariable("name") String name) {
        return commandService.delete(name);
    }

    @Operation(summary = "启用/停用技能", description = "body: {\"disabled\": true}；个人级停用，只影响自己；内置技能只能停用不能覆盖")
    @Permission("skill:write")
    @PutMapping("/{name}/disabled")
    public ResultJson<SkillDisabledVo> disabled(@PathVariable("name") String name,
        @RequestBody SkillDisabledRequest body) {
        return commandService.disabled(name, body);
    }

    @Operation(summary = "下载技能包", description = "把自己安装的技能打成 zip（备份/分享）；只有本人技能可下载")
    @Permission("skill:read")
    @GetMapping("/download")
    public void download(@RequestParam("name") String name, HttpServletResponse response) throws IOException {
        downloadService.download(name, response);
    }
}
