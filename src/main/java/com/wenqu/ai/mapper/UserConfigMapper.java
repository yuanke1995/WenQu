package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.UserConfig;

/**
 * 个人配置覆盖 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface UserConfigMapper extends BaseMapper<UserConfig> {
}
