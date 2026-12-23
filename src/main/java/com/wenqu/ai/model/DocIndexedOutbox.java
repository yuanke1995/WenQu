package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 文档解析完成事件（kb.docIndexed）出站行（事务内落行，提交后投递/周期补投）。 */
@Data
@TableName("c_ai_doc_indexed_outbox")
public class DocIndexedOutbox {

    @TableId(type = IdType.INPUT)
    private String id;

    private String tenantId;

    private String docId;

    private String kbId;

    private String docTitle;

    private String uid;

    /** pending / done / failed */
    private String status;

    private Integer attempts;

    private LocalDateTime nextRetryAt;

    private String lastError;

    private LocalDateTime createTime;

    private LocalDateTime finishTime;
}
