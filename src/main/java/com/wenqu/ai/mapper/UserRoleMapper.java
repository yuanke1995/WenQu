package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.wenqu.ai.model.UserRole;

/**
 * 用户-角色多对多 Mapper（复合主键 {@code (uid, role_code)}，纯关系表，不继承 BaseMapper）。
 * <p>MyBatis-Plus 3.5.12 不支持复合主键：硬标 {@code @TableId("uid")} 会注入 {@code deleteById(uid)}
 * 这类按单列清掉用户全部角色的危险方法。沿用 {@link MenuApiMapper} 的惯例——直接注解 SQL，
 * 从源头避免启动期 TableInfoHelper 的缺主键告警与错误方法注入。
 * <p>租户条件由 {@code TenantLineInnerInterceptor} 注入，SQL 里不写 tenant_id。
 *
 * @author yuanke
 */
@Mapper
public interface UserRoleMapper {

    /** 有效角色口径：未过期或尚未到期；调用方传 Java 时钟，与原有 Wrapper 语义一致。 */
    String ACTIVE = "(expire_at IS NULL OR expire_at > #{now})";

    @Select("SELECT * FROM c_ai_user_role WHERE uid = #{uid}")
    List<UserRole> selectByUid(@Param("uid") String uid);

    @Select("<script>SELECT * FROM c_ai_user_role WHERE uid IN "
            + "<foreach collection='uids' item='u' open='(' separator=',' close=')'>#{u}</foreach>"
            + "</script>")
    List<UserRole> selectByUids(@Param("uids") Collection<String> uids);

    @Select("SELECT * FROM c_ai_user_role WHERE uid = #{uid} AND granted_by = #{grantedBy}")
    List<UserRole> selectByUidAndGrantedBy(@Param("uid") String uid, @Param("grantedBy") String grantedBy);

    @Select("SELECT * FROM c_ai_user_role WHERE " + ACTIVE)
    List<UserRole> selectActive(@Param("now") LocalDateTime now);

    @Select("SELECT * FROM c_ai_user_role WHERE role_code = #{roleCode} AND " + ACTIVE)
    List<UserRole> selectActiveByRoleCode(@Param("roleCode") String roleCode, @Param("now") LocalDateTime now);

    @Select("<script>SELECT * FROM c_ai_user_role WHERE " + ACTIVE + " AND role_code IN "
            + "<foreach collection='roleCodes' item='r' open='(' separator=',' close=')'>#{r}</foreach>"
            + "</script>")
    List<UserRole> selectActiveByRoleCodes(@Param("roleCodes") Collection<String> roleCodes,
                                           @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM c_ai_user_role WHERE role_code = #{roleCode} AND " + ACTIVE)
    long countActiveByRoleCode(@Param("roleCode") String roleCode, @Param("now") LocalDateTime now);

    @Select("<script>SELECT COUNT(*) FROM c_ai_user_role WHERE " + ACTIVE + " AND role_code IN "
            + "<foreach collection='roleCodes' item='r' open='(' separator=',' close=')'>#{r}</foreach>"
            + "</script>")
    long countActiveByRoleCodes(@Param("roleCodes") Collection<String> roleCodes,
                                @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM c_ai_user_role WHERE expire_at > #{from} AND expire_at <= #{to}")
    long countExpiringBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Select("SELECT * FROM c_ai_user_role WHERE expire_at IS NOT NULL AND expire_at < #{now}")
    List<UserRole> selectExpiredBefore(@Param("now") LocalDateTime now);

    @Delete("DELETE FROM c_ai_user_role WHERE expire_at IS NOT NULL AND expire_at < #{now}")
    int deleteExpiredBefore(@Param("now") LocalDateTime now);

    @Select("SELECT * FROM c_ai_user_role WHERE expire_at IS NOT NULL AND expire_at < #{to}"
            + " ORDER BY expire_at ASC")
    List<UserRole> selectExpiringBeforeOrderByExpireAt(@Param("to") LocalDateTime to);

    @Insert("INSERT INTO c_ai_user_role (uid, role_code, granted_by, expire_at, create_time) VALUES"
            + " (#{uid}, #{roleCode}, #{grantedBy}, #{expireAt}, #{createTime})")
    int insert(UserRole row);

    @Delete("DELETE FROM c_ai_user_role WHERE uid = #{uid}")
    int deleteByUid(@Param("uid") String uid);

    @Delete("DELETE FROM c_ai_user_role WHERE uid = #{uid} AND granted_by = #{grantedBy}")
    int deleteByUidAndGrantedBy(@Param("uid") String uid, @Param("grantedBy") String grantedBy);

    @Delete("DELETE FROM c_ai_user_role WHERE uid = #{uid} AND role_code = #{roleCode}"
            + " AND granted_by = #{grantedBy}")
    int deleteByUidAndRoleCodeAndGrantedBy(@Param("uid") String uid, @Param("roleCode") String roleCode,
                                           @Param("grantedBy") String grantedBy);
}
