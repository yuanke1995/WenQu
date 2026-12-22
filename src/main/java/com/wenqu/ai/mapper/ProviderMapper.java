package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Provider;

/**
 * AI 模型供应商 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface ProviderMapper extends BaseMapper<Provider> {
}
