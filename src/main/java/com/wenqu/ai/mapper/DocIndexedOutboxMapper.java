package com.wenqu.ai.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.DocIndexedOutbox;

/** 文档解析完成事件出站表 Mapper。 */
@Mapper
public interface DocIndexedOutboxMapper extends BaseMapper<DocIndexedOutbox> {

    /** 到期待投递行（周期兜底扫描用）。 */
    @Select("SELECT * FROM c_ai_doc_indexed_outbox WHERE status = 'pending' AND next_retry_at <= NOW()"
            + " ORDER BY next_retry_at ASC LIMIT #{limit}")
    List<DocIndexedOutbox> selectDue(@Param("limit") int limit);
}
