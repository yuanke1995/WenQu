package com.wenqu.ai.controller;

import com.wenqu.ai.dto.KnowledgeCreateRequest;
import com.wenqu.ai.dto.KnowledgeStatusRequest;
import com.wenqu.ai.dto.KnowledgeUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.knowledge.KnowledgeCommandService;
import com.wenqu.ai.service.knowledge.KnowledgeQueryService;
import com.wenqu.ai.service.knowledge.KnowledgeSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import java.util.List;/**

 * 知识块管理（预览/搜索/编辑/删除）以及无命中问题查询。
 * <p>
 * 归属口径（谁建归谁）：知识块随文档——文档<b>可读</b>（未配置共享跟随所属库）才能列块与
 * 被搜索命中，文档<b>可管理</b>（创建者/被授权人/管理员级）才能改块删块；无归属文档的块仅管理员级可及。
 * {@code /knowledge/unmatched}（无命中分析）与 {@code POST /knowledge}（手动补块）仍仅管理员，
 * 由 SecurityConfig 白名单拦截。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；查询/搜索/写编排在 service.knowledge 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "知识库", description = "无命中问题查询、知识块预览、跨文档搜索、手动创建知识块")
public class KnowledgeController {

    private final KnowledgeQueryService queryService;
    private final KnowledgeSearchService searchService;
    private final KnowledgeCommandService commandService;

    @Operation(summary = "无命中问题列表", description = "获取最近 30 天内无检索命中的问题列表（按频次降序，最多 50 条），供一键入库补齐知识缺口")
    @Permission("knowledge:admin")
    @GetMapping("/knowledge/unmatched")
    public ResultJson<List<Map<String, Object>>> listUnmatched() {
        return ResultJson.ok(queryService.listUnmatched());
    }

    @Operation(summary = "按文档列知识块", description = "获取指定文档下的所有知识块（含标题、正文、图片），用于知识块预览；"
            + "仅文档可读者可用（未配置共享跟随所属库，谁建归谁）")
    @Permission("knowledge:read")
    @GetMapping("/knowledge/list")
    public ResultJson<List<Map<String, Object>>> listByDoc(
            @Parameter(description = "文档 ID")
            @RequestParam("docId") String docId) {
        return ResultJson.ok(queryService.listByDoc(docId));
    }

    @Operation(summary = "知识块问答对", description = "只读展示解析期生成的问答对：问法参与向量召回，答案仅排查展示；"
            + "块随文档可读即可查看")
    @Permission("knowledge:read")
    @GetMapping("/knowledge/{id}/qa")
    public ResultJson<List<Map<String, Object>>> listQa(
            @Parameter(description = "知识块 ID")
            @PathVariable("id") String id) {
        return ResultJson.ok(queryService.listQa(id));
    }

    @Operation(summary = "启停用知识块", description = "块级启停用：停用后不参与召回（关键词/向量/引用扩散同步剔除），用于诊断屏蔽坏块。停用移除关键词索引、恢复回写；答案缓存同步失效")
    @Permission("knowledge:write")
    @PutMapping("/knowledge/{id}/status")
    public ResultJson<String> updateKnowledgeStatus(
            @Parameter(description = "知识块 ID")
            @PathVariable("id") String id,
            @Parameter(description = "{\"status\": 0|1}")
            @Valid @RequestBody KnowledgeStatusRequest body) {
        commandService.updateStatus(id, body);
        return ResultJson.ok("操作成功");
    }

    @Operation(summary = "跨文档搜索知识块", description = "按关键词搜索知识块；命中按请求者可见文档过滤（谁建归谁），"
            + "管理员级全局（含已停用，带状态标记）排查坏块；返回最多 50 条")
    @Permission("knowledge:read")
    @GetMapping("/knowledge/search")
    public ResultJson<List<Map<String, Object>>> searchKnowledge(
            @Parameter(description = "搜索关键词")
            @RequestParam("keyword") String keyword,
            @Parameter(description = "返回上限（默认 50，最大 50）")
            @RequestParam(value = "limit", required = false, defaultValue = "50") Integer limit) {
        return ResultJson.ok(searchService.search(keyword, limit));
    }

    @Operation(summary = "新增知识块", description = "手动创建知识块（自动生成向量），用于补充知识库缺口。可关联已有文档或独立创建")
    @Permission("knowledge:admin")
    @PostMapping("/knowledge")
    public ResultJson<Object> createKnowledge(
            @Parameter(description = "{\"title\": \"问题/标题\", \"content\": \"回答内容\", \"docId\": \"可选关联文档ID\"}")
            @Valid @RequestBody KnowledgeCreateRequest body) {
        return commandService.create(body);
    }

    @Operation(summary = "编辑知识块", description = "修改知识块标题/正文（图片保留），并重新向量化；仅文档可管理者可用")
    @Permission("knowledge:write")
    @PutMapping("/knowledge/{id}")
    public ResultJson<String> updateKnowledge(
            @Parameter(description = "知识块 ID")
            @PathVariable("id") String id,
            @Parameter(description = "{\"title\": \"新标题\", \"content\": \"新内容\"}")
            @Valid @RequestBody KnowledgeUpdateRequest body) {
        commandService.update(id, body);
        return ResultJson.ok("知识块已更新");
    }

    @Operation(summary = "删除知识块", description = "删除知识块（同步移除向量并扣减文档知识块数）；仅文档可管理者可用")
    @Permission("knowledge:delete")
    @DeleteMapping("/knowledge/{id}")
    public ResultJson<String> deleteKnowledge(
            @Parameter(description = "知识块 ID")
            @PathVariable("id") String id) {
        commandService.delete(id);
        return ResultJson.ok("知识块已删除");
    }
}
