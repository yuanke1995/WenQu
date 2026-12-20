package com.wenqu.ai.dto;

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
public class RetrievalDebugRequestBody {

    @NotBlank(message = "请输入问题")
    private String question;

    /** 可选：限定知识库范围（对照实验/单库排查） */
    private List<String> kbIds;

    /** 可选：元数据过滤条件（与生产 RetrievalFilter 同一语义） */
    private Filter filter;

    /** 可选：按智能体复现资料范围与文档条件 */
    private String agentId;

    /** 可选：追问改写（配合 modelRef 真实跑一次） */
    private String sessionId;
    private String modelRef;

    /** 请求体是否显式带了 filter 键（含显式 null） */
    private boolean filterPresent;

    public void setFilter(Filter filter) {
        this.filter = filter;
        this.filterPresent = true;
    }

    /** 调试用元数据过滤={kbIds, docIds, tags, fileTypes, updatedWithinDays, createdBy}。 */
    @Data
    public static class Filter {
        private List<String> kbIds;
        private List<String> docIds;
        private List<String> tags;
        private List<String> fileTypes;
        private Integer updatedWithinDays;
        private String createdBy;
    }
}
