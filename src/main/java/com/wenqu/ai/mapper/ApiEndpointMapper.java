package com.wenqu.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.ApiEndpoint;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * AI 接口 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface ApiEndpointMapper extends BaseMapper<ApiEndpoint> {

    /**
     * 批量登记内置接口（启动期扫描用）：多条合并为一条 INSERT IGNORE，unique key 冲突的行跳过，
     * 其余行正常写入；返回实际插入行数（Connector/J 默认按 found rows 计数，故不能用 ON DUPLICATE
     * KEY UPDATE 无变化更新来判新增）。调用方负责控制单批行数（避免超过 max_allowed_packet）。
     */
    @Insert("<script>"
            + "INSERT IGNORE INTO c_ai_api (id, method, path, name, module, builtin, permission_code) VALUES "
            + "<foreach collection='list' item='a' separator=','>"
            + "(#{a.id}, #{a.method}, #{a.path}, #{a.name}, #{a.module}, #{a.builtin}, #{a.permissionCode})"
            + "</foreach></script>")
    int insertBatchIgnore(@Param("list") List<ApiEndpoint> list);
}
