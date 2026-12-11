package com.wenqu.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 检索评估标签治理扫描报告：一次扫描一行，清单明细在 reportJson。 */
@Data
@TableName("c_ai_retrieval_eval_governance")
public class RetrievalEvalGovernance {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String scopeKbId;

    /** done / empty / error */
    private String status;

    private Integer itemCount;

    private Integer staleCount;

    private Integer unverifiedCount;

    private Integer falseAnswerCount;

    private String reportJson;

    private String createdBy;

    private LocalDateTime createTime;
}
