package com.wenqu.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.UsageLog;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 推理用量台账：写入（BaseMapper）+ 统计聚合。<p>
 * 所有账目口径均取自网关 usage（spring 侧累加前的 native 原始值），
 * 与供应商侧计费总量一致。
 */
public interface UsageLogMapper extends BaseMapper<UsageLog> {

    /** 每日总量清单（uid=null 视为系统侧不入个人统计；since 为空则全量） */
    @Select("<script>SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS d, "
            + "SUM(total_tokens) AS t, COUNT(*) AS c "
            + "FROM c_ai_usage_log "
            + "WHERE uid = #{uid} "
            + "<if test='since != null'>AND create_time &gt;= #{since}</if> "
            + "GROUP BY d ORDER BY d</script>")
    List<Map<String, Object>> statDailyTokens(@Param("uid") String uid,
                                              @Param("since") LocalDateTime since);

    /** 按 API Key 聚合（ApiKey 管理页的近 30 天用量小列；uid 空则跨 Key 归属人全查） */
    @Select("<script>SELECT api_key_id AS k, COUNT(*) AS c, COALESCE(SUM(total_tokens), 0) AS t "
            + "FROM c_ai_usage_log "
            + "WHERE api_key_id IS NOT NULL "
            + "<if test='uid != null'>AND uid = #{uid}</if> "
            + "<if test='since != null'>AND create_time &gt;= #{since}</if> "
            + "GROUP BY api_key_id</script>")
    List<Map<String, Object>> statApiKeyUsage(@Param("uid") String uid,
                                              @Param("since") LocalDateTime since);

    /**
     * 单把 Key 的近 N 天用量（{@code GET /v1/me} 自检用）。
     * <p>与管理页列表的 {@link #statApiKeyUsage} 同一本账、同一套字段口径（c=次数，t=total_tokens 求和）。
     * 这里按 api_key_id 精确收窄：自检是外部调用，不该把该用户全部 Key 的账都扫一遍。</p>
     */
    @Select("SELECT COUNT(*) AS c, COALESCE(SUM(total_tokens), 0) AS t "
            + "FROM c_ai_usage_log "
            + "WHERE api_key_id = #{keyId} AND create_time >= #{since}")
    Map<String, Object> statOneApiKeyUsage(@Param("keyId") String keyId,
                                           @Param("since") LocalDateTime since);

    /** 每日×模型（近 N 日趋势与模型占比共用；模型为 NULL 归入 NULL key，聚合层映射为「未记录」） */
    @Select("<script>SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS d, model AS model, "
            + "SUM(total_tokens) AS t FROM c_ai_usage_log "
            + "WHERE uid = #{uid} "
            + "<if test='since != null'>AND create_time &gt;= #{since}</if> "
            + "GROUP BY d, model ORDER BY d</script>")
    List<Map<String, Object>> statModelDaily(@Param("uid") String uid,
                                             @Param("since") LocalDateTime since);

    /** 活跃日期清单（统计卡连续天数：以「当天有用量」为准，比「当天有回答」更贴合实际使用） */
    @Select("SELECT DISTINCT DATE_FORMAT(create_time, '%Y-%m-%d') AS d FROM c_ai_usage_log "
            + "WHERE uid = #{uid} ORDER BY d")
    List<String> statActiveDates(@Param("uid") String uid);

    /**
     * 按用途（kind）聚合：回答之外的每一次辅助调用（深度思考、改写、压缩、引用自检、记忆提取、
     * 按需派遣、子智能体分支）都单独记账，这里就是它们的出口。
     */
    @Select("<script>SELECT kind AS k, SUM(total_tokens) AS t, COUNT(*) AS c "
            + "FROM c_ai_usage_log "
            + "WHERE uid = #{uid} "
            + "<if test='since != null'>AND create_time &gt;= #{since}</if> "
            + "GROUP BY kind ORDER BY t DESC</script>")
    List<Map<String, Object>> statKindTokens(@Param("uid") String uid,
                                             @Param("since") LocalDateTime since);

    /**
     * 近 N 天按模型引用聚合（供应商列表的 7 天用量与模型矩阵同源复用）：
     * 一次查询覆盖全部供应商，Java 侧按 {@code providerId/} 前缀归组，跨全部用户。
     */
    @Select("SELECT model AS model, COUNT(*) AS calls, COALESCE(SUM(prompt_tokens),0) AS p, "
            + "COALESCE(SUM(completion_tokens),0) AS c, COALESCE(SUM(total_tokens),0) AS t "
            + "FROM c_ai_usage_log WHERE create_time >= #{since} AND model IS NOT NULL "
            + "GROUP BY model")
    List<Map<String, Object>> statModelUsageSince(@Param("since") LocalDateTime since);
}
