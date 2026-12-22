package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Announcement;

@Mapper
public interface AnnouncementMapper extends BaseMapper<Announcement> {
}
