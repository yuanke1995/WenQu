package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

/**
 * 检索调试请求体（/api/ai/debug/retrieval）。
 * <p>
 * filter 显式出现（哪怕为 null/空对象）优先于 agentId 的资料范围，故用 setter 记录 filterPresent。
 *
 * @author yuanke
 */
@Data
@Schema(description = "检索调试请求（诊断台用；不产生回答、不计费）")
public class RetrievalDebugRequestBody {

    @NotBlank(message = "请输入问题")
    @Schema(description = "要调试的问题（必填，非空白）")
    private String question;

    /** 可选：限定知识库范围（对照实验/单库排查） */
    @Schema(description = "限定的知识库 ID 清单（空=全部可见库）")
    private List<String> kbIds;

    /** 可选：元数据过滤条件（与生产 RetrievalFilter 同一语义） */
    @Schema(description = "文档级过滤条件（空=不限）")
    private Filter filter;

    /** 可选：按智能体复现资料范围与文档条件 */
    @Schema(description = "按该智能体的检索范围与参数执行（空=当前用户默认范围）")
    private String agentId;

    /** 可选：追问改写（配合 modelRef 真实跑一次） */
    @Schema(description = "按该会话的历史上下文做追问改写（空=不改写）")
    private String sessionId;
    @Schema(description = "追问改写所用的模型引用（空=不发起改写）")
    private String modelRef;

    /** 请求体是否显式带了 filter 键（含显式 null） */
    @Schema(description = "请求体中是否显式出现了 filter 键（用于区分「未传」与「传了空值」）")
    private boolean filterPresent;

    public void setFilter(Filter filter) {
        this.filter = filter;
        this.filterPresent = true;
    }

    /** 调试用元数据过滤={kbIds, docIds, tags, fileTypes, updatedWithinDays, createdBy}。 */
    @Data
    public static class Filter {
        @Schema(description = "限定知识库 ID")
        private List<String> kbIds;
        @Schema(description = "限定文档 ID（最多 500 个）")
        private List<String> docIds;
        @Schema(description = "限定文档标签")
        private List<String> tags;
        @Schema(description = "限定文件类型")
        private List<String> fileTypes;
        @Schema(description = "仅取最近 N 天更新的文档")
        private Integer updatedWithinDays;
        @Schema(description = "限定文档上传人 uid")
        private String createdBy;
    }
}
