package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Menu;

/**
 * AI 菜单 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface MenuMapper extends BaseMapper<Menu> {
}
