package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.KbFeedback;

/**
 * 知识库引用反馈 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface KbFeedbackMapper extends BaseMapper<KbFeedback> {
}
