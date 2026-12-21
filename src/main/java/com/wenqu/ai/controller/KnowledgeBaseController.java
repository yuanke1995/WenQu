package com.wenqu.ai.controller;

import com.wenqu.ai.dto.KbCreateRequest;
import com.wenqu.ai.dto.KbFeedbackRequest;
import com.wenqu.ai.dto.KbMoveDocRequest;
import com.wenqu.ai.dto.KbProbeRequest;
import com.wenqu.ai.dto.KbRecordMissRequest;
import com.wenqu.ai.dto.KbUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.kbadmin.KnowledgeBaseCommandService;
import com.wenqu.ai.service.kbadmin.KnowledgeBaseParamService;
import com.wenqu.ai.service.kbadmin.KnowledgeBaseQueryService;
import com.wenqu.ai.vo.kb.KbAgentRefVo;
import com.wenqu.ai.vo.kb.KbArchiveVo;
import com.wenqu.ai.vo.kb.KbFeedbackVo;
import com.wenqu.ai.vo.kb.KbIdVo;
import com.wenqu.ai.vo.kb.KbInsightsVo;
import com.wenqu.ai.vo.kb.KbMissVo;
import com.wenqu.ai.vo.kb.KbOverviewVo;
import com.wenqu.ai.vo.kb.KbParseEnginesVo;
import com.wenqu.ai.vo.kb.KbProbeVo;
import com.wenqu.ai.vo.kb.KbRowVo;
import com.wenqu.ai.vo.kb.KbUnmatchedVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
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

import java.util.List;
import java.util.Map;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 知识库接口：**用户可自建自管**。
 * <p>
 * 数据隔离口径（{@code ResourceVisibilityService}）——谁建归谁；官方内置库管理页仅管理员级可见。
 * 本类只做 HTTP 路由与请求 DTO 绑定；参数/查询/命令编排在 service.kbadmin 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/kb")
@RequiredArgsConstructor
@Tag(name = "知识库", description = "文档的容器；检索按库隔离，检索参数随库")
public class KnowledgeBaseController {

    private final KnowledgeBaseParamService paramService;
    private final KnowledgeBaseQueryService queryService;
    private final KnowledgeBaseCommandService commandService;

    @Operation(summary = "知识库参数默认值", description = "库级检索/解析参数的内置默认值（新建库模板预填 + 表单占位符展示）；"
            + "重排模型返回空（模型归库级绑定，选了才重排）")
    @Permission("kb:read")
    @GetMapping("/param-defaults")
    public ResultJson<Map<String, String>> paramDefaults() {
        return paramService.paramDefaults();
    }

    @Operation(summary = "版面解析引擎可用性", description = "MinerU / PP-StructureV3 的配置与探活状态（库级解析参数展示用）")
    @Permission("kb:read")
    @GetMapping("/parse-engines")
    public ResultJson<KbParseEnginesVo> parseEngines(@RequestParam(name = "refresh",

            defaultValue = "false") boolean refresh) {
        return paramService.parseEngines(refresh);
    }

    @Operation(summary = "知识库参数说明", description = "检索/解析参数的人话解释（弹窗问号 tooltip 数据源；仅文案，不含任何配置值）")
    @Permission("kb:read")
    @GetMapping("/param-tips")
    public ResultJson<Map<String, String>> paramTips() {
        return paramService.paramTips();
    }

    @Operation(summary = "知识库列表", description = "含每个库的文档数量；个人默认库（问渠）排最前；只返回自己创建的（含个人默认库），谁建归谁")
    @Permission("kb:read")
    @GetMapping("/list")
    public ResultJson<List<KbRowVo>> list() {
        return queryService.list();
    }

    @Operation(summary = "知识库详情", description = "仅自己创建的（含个人默认库）可查（不可见按不存在处理，不泄露存在性）")
    @Permission("kb:read")
    @GetMapping("/{id}")
    public ResultJson<KbRowVo> get(@PathVariable("id") String id) {
        return queryService.get(id);
    }

    @Operation(summary = "新建知识库", description = "body: name(必填)/description/icon(emoji 字符，省略=默认库图标；"
            + "wenqu 品牌标为个人默认库专属，新建不可用)/embeddingRef(必填,绑定向量模型)/queryParams/parseParams；"
            + "queryParams/parseParams 为 JSON 字符串，留空表示继承全局检索/解析设置；创建人=当前用户。"
            + "默认知识库（问渠）每人一个、系统自动创建，不经此接口")
    @Permission("kb:write")
    @PostMapping
    public ResultJson<KbRowVo> create(@RequestBody KbCreateRequest body) {
        return commandService.create(body);
    }

    @Operation(summary = "编辑知识库", description = "仅更新 body 中出现的字段；queryParams/parseParams 传 null/空串表示清空并恢复继承全局；"
            + "icon（wenqu 品牌标为默认库专属）与 name 仅默认库不可修改（默认库恒为 wenqu 品牌标，名称/图标改值报错）；"
            + "embeddingRef（绑定向量模型）必填，变更时自动按库重嵌入（异步，模型不可达则保持原绑定）；仅创建者可改")
    @Permission("kb:write")
    @PutMapping("/{id}")
    public ResultJson<KbRowVo> update(@PathVariable("id") String id, @RequestBody KbUpdateRequest body) {
        return commandService.update(id, body);
    }

    @Operation(summary = "删除知识库", description = "先级联彻底删除本库下全部文档（含回收站）与库级图谱，再逻辑删除知识库自身；默认库与官方内置库不可删；仅创建者可删")
    @Permission("kb:delete")
    @DeleteMapping("/{id}")
    public ResultJson<KbIdVo> delete(@PathVariable("id") String id) {
        return commandService.delete(id);
    }

    @Operation(summary = "导出知识库", description = "打包为 zip：各文档源文件平铺在根目录、按原文件名（网页文档为抓取的 HTML 快照）。"
            + "只出纯文件，不带清单，任何工具可直接使用；只带源料不带产物——向量按导入库的绑定重嵌，知识块随解析重算。仅创建者可导")
    @Permission("kb:export")
    @GetMapping("/{id}/export")
    public void export(@PathVariable("id") String id, HttpServletResponse response) throws IOException {
        commandService.export(id, response);
    }

    @Operation(summary = "导入资料到知识库", description = "上传文档（可多选）或压缩包 → 摊平后逐篇走既有上传/URL 导入管线"
            + "（解析/分块/向量化/索引全自动，向量按目标库绑定重嵌）；压缩包内的问渠导出包额外还原标签/描述/url 源。"
            + "同名 upsert，重复导入安全。仅创建者可导")
    @Permission("kb:import")
    @PostMapping("/{id}/import")
    public ResultJson<Map<String, Object>> importFiles(@PathVariable("id") String id,
                                  @RequestParam("file") MultipartFile[] files,
                                  @RequestParam(value = "conflictStrategy", required = false) String conflictStrategy) {
        return commandService.importFiles(id, files, conflictStrategy);
    }

    @Operation(summary = "预览导入清单", description = "只展开清单（压缩包解包、格式准入、目标库同名冲突），不落库、不触发解析；"
            + "前端据此展示清单并让用户选择冲突策略（replace/skip/keepBoth）。仅创建者可导")
    @Permission("kb:import")
    @PostMapping("/{id}/import/preview")
    public ResultJson<Map<String, Object>> importPreview(@PathVariable("id") String id,
                                    @RequestParam("file") MultipartFile[] files) {
        return commandService.importPreview(id, files);
    }

    @Operation(summary = "知识库概览", description = "本人可见知识库 + 体检数据：文档状态分布、知识块、90 天命中、"
            + "最近使用、绑定智能体数、图谱规模；含已归档库（archived 标记）")
    @Permission("kb:read")
    @GetMapping("/overview")
    public ResultJson<KbOverviewVo> overview() {
        return queryService.overview();
    }

    @Operation(summary = "库洞察", description = "单库近 N 天：健康分布、检索趋势、Top 命中文档、未命中问题、最近活动；只读聚合")
    @Permission("kb:read")
    @GetMapping("/{id}/insights")
    public ResultJson<KbInsightsVo> insights(@PathVariable("id") String id,
                               @RequestParam(value = "days", defaultValue = "30") int days) {
        return queryService.insights(id, days);
    }

    @Operation(summary = "未命中问题", description = "该库近 N 天检索为空/低分的问题 + 用户引用差评；可一键加入评测集")
    @Permission("kb:read")
    @GetMapping("/{id}/unmatched")
    public ResultJson<List<KbUnmatchedVo>> unmatched(@PathVariable("id") String id,
                                @RequestParam(value = "days", defaultValue = "30") int days) {
        return queryService.unmatched(id, days);
    }

    @Operation(summary = "绑定该库的智能体", description = "当前用户可见、且 knowledgeBaseIds 含该库的智能体；用于删除影响面与卡片引用数")
    @Permission("kb:read")
    @GetMapping("/{id}/agents")
    public ResultJson<List<KbAgentRefVo>> agents(@PathVariable("id") String id) {
        return queryService.agents(id);
    }

    @Operation(summary = "试检索", description = "body: {query, topK(1-20,默认8), rerank(true/false)}；"
            + "只走检索/重排链路，不调用聊天模型；返回 topK 命中、融合/重排分、命中判定与检索诊断")
    @Permission("kb:read")
    @PostMapping("/{id}/probe")
    public ResultJson<KbProbeVo> probe(@PathVariable("id") String id, @RequestBody KbProbeRequest body) {
        return queryService.probe(id, body);
    }

    @Operation(summary = "引用反馈", description = "body: {knowledgeId, question, useful(true/false)}；"
            + "差评回流到该库未命中问题，供评测集沉淀。kbId 由知识块反查，不接受前端指定")
    @Permission("kb:read")
    @PostMapping("/{id}/feedback")
    public ResultJson<KbFeedbackVo> feedback(@PathVariable("id") String id, @RequestBody KbFeedbackRequest body) {
        return queryService.feedback(id, body);
    }

    @Operation(summary = "对话引用反馈", description = "body: {knowledgeId, docId, question, useful(true/false)}；"
            + "与 /{id}/feedback 同义，但 kbId 由文档归属反查，供对话引用条直接调用")
    @Permission("kb:read")
    @PostMapping("/feedback")
    public ResultJson<KbFeedbackVo> feedbackByChunk(@RequestBody KbFeedbackRequest body) {
        return queryService.feedbackByChunk(body);
    }

    @Operation(summary = "记录试检索未命中", description = "body: {question}；只存问题不绑定知识块，"
            + "进入该库未命中列表，供评测集沉淀")
    @Permission("kb:read")
    @PostMapping("/{id}/miss")
    public ResultJson<KbMissVo> recordMiss(@PathVariable("id") String id, @RequestBody KbRecordMissRequest body) {
        return queryService.recordMiss(id, body);
    }

    @Operation(summary = "归档知识库", description = "保留文档与向量，从列表默认视图、智能体绑定与检索中摘除；可恢复。"
            + "默认库与官方内置库不可归档；仅创建者可操作")
    @Permission("kb:write")
    @PostMapping("/{id}/archive")
    public ResultJson<KbArchiveVo> archive(@PathVariable("id") String id) {
        return commandService.archive(id, true);
    }

    @Operation(summary = "恢复归档知识库", description = "恢复后重新出现在默认列表；不会自动恢复智能体绑定。仅创建者可操作")
    @Permission("kb:write")
    @PostMapping("/{id}/unarchive")
    public ResultJson<KbArchiveVo> unarchive(@PathVariable("id") String id) {
        return commandService.archive(id, false);
    }

    @Operation(summary = "移动文档到知识库", description = "body: {kbId}——传空表示移回自己的默认知识库（问渠）；"
            + "前后两库向量模型不同时自动异步迁移该文档向量；该文档的图谱三元组/实体同步随迁目标库（旧库连带清理）；"
            + "需要对源、目标两个库都有管理权；"
            + "官方内置知识库不接受外部文档移入（内容随版本自动同步）")
    @Permission("kb:write")
    @PutMapping("/doc/{docId}")
    public ResultJson<Map<String, Object>> moveDoc(@PathVariable("docId") String docId,
        @RequestBody KbMoveDocRequest body) {
        return commandService.moveDoc(docId, body);
    }
}
