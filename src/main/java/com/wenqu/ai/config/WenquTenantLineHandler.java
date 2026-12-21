package com.wenqu.ai.config;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.wenqu.ai.common.TenantResolutionException;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.schema.Column;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 租户行级过滤判据，交给 MyBatis-Plus 的 {@code TenantLineInnerInterceptor} 用——
 * 谓词由框架拼在 SQL 上，业务代码不写 {@code tenant_id = ?}，写了两处就会漂。
 *
 * <p><b>哪些表不参与过滤</b>（刻意如此，不是漏配）：
 * <ul>
 *   <li>{@code c_ai_tenant}：注册表本身，平台管理动作要跨租户看全；</li>
 *   <li>RBAC 资源定义（{@code c_ai_menu}/{@code c_ai_api}/{@code c_ai_role} 及三张绑定表）：
 *       菜单与接口清单是平台内置的，角色目前是平台级预置（租户自定义角色是后续能力，见 plan §4.5 边界）；</li>
 *   <li>{@code c_ai_provider}/{@code c_ai_model}/{@code c_ai_config}：供应商、模型与平台参数由平台运营统一登记，
 *       各租户共用同一套网关——按租户各配一份是运维负担，也是「同一平台不同租户其实连的是同一个网关」
 *       这种事实的掩盖；</li>
 *   <li>{@code c_ai_image_desc}：内容寻址的图片描述缓存，跨租户命中是省一次视觉调用，不泄露归属信息；</li>
 *   <li>{@code c_ai_market_item}/{@code c_ai_market_install}：市场当前是平台级共享（官方模板 + 同事上架）。
 *       租户内市场要的是「本租户私有 ∪ 平台公共」两档可见性，而 {@code TenantLineHandler} 只能表达
 *       {@code tenant_id = ?} 一个谓词——硬套会把官方模板挡掉，所以留到运营交付刀用显式 SQL 做。</li>
 * </ul>
 *
 * <p><b>未绑定租户时不过滤</b>（{@link #ignoreTable}）：启动任务、调度器、清理任务本就要遍历所有租户的行。
 * 代价写在 {@link TenantContext} 的注释里——这些线程里「给某个用户看」的查询必须显式 {@code TenantContext.as(...)}，
 * 不能指望这道闸替它们兜。
 *
 * @author yuanke
 */
@Component
public class WenquTenantLineHandler implements TenantLineHandler {

    /** 平台全局表：不加租户谓词，也不要求有 tenant_id 列 */
    private static final Set<String> GLOBAL_TABLES = Set.of(
            "c_ai_tenant",
            // 开通申请发生在「还没有租户」的时候：给它编一个归属等于把「谁申请的」写成假值
            "c_ai_tenant_request",
            // 邀请式开通同样发生在开通之前，且是平台级动作
            "c_ai_tenant_open_invite",
            // 角色域四张表按租户隔离（c_ai_role/c_ai_role_menu/c_ai_role_permission/
            // c_ai_role_data_scope 已移出全局名单——菜单与接口定义仍全局共享，租户只分叉角色层）
            "c_ai_menu", "c_ai_menu_api", "c_ai_api",
            // 授权点目录（批次 A）：授权点定义是代码注解的投影，平台全局——角色域的绑定表
            // （c_ai_role_permission/c_ai_role_data_scope）已随批次 F 租户化，不在此列
            "c_ai_permission",
            // 服务账号（批次 C3）：平台级机器身份，v1 不按租户隔离（绑定角色后经 RBAC 判定，
            // 归属租户记在行上、由令牌校验时装载——见 c_ai_service_account.tenant_id）
            "c_ai_service_account",
            "c_ai_provider", "c_ai_model", "c_ai_config", "c_ai_image_desc",
            "c_ai_market_item", "c_ai_market_install",
            // 市场版本历史与安装流水：同样平台级共享，不按租户隔离；
            // 漏登记会被 SchemaMigrator/租户拦截注入 tenant_id（表里没有这一列）
            "c_ai_market_version", "c_ai_market_install_log",
            // 开放 API 调用台账（B5）：写入发生在身份/租户绑定之前（过滤器在拦截器外层，且 finally 里
            // 租户上下文已清），挂租户列会让每一次埋点都依赖请求上下文先就位；查询侧一律按
            // 「当前用户可见的 Key id」收窄，所以这张表本身不需要租户列。
            "c_ai_openapi_call_stat",
            // 智能体团队 AgentScope BaseStore：只被 WenquMysqlBaseStore 用 JdbcTemplate 直连访问，
            // 不经 MyBatis 租户拦截器；租户信息由 namespace 段携带（teams/{tenant}:{rootSessionId}/...）。
            "c_ai_team_store");

    @Override
    public Expression getTenantId() {
        String t = TenantContext.current();
        return new StringValue(t == null ? TenantContext.DEFAULT_TENANT : t);
    }

    @Override
    public String getTenantIdColumn() {
        return "tenant_id";
    }

    /** 是否平台全局表（SchemaMigrator 的租户列归一据此跳过它们） */
    public static boolean isGlobalTable(String tableName) {
        if (tableName == null){ return true; }
        return GLOBAL_TABLES.contains(tableName.toLowerCase(java.util.Locale.ROOT));
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (tableName == null){ return true; }
        String t = tableName.toLowerCase(java.util.Locale.ROOT);
        if (GLOBAL_TABLES.contains(t)){ return true; }
        if (TenantContext.inPlatformView()){ return true; }
        // 归属解析自身的内部查询（如按 uid 查 c_ai_user）必须放行，否则递归
        if (TenantContext.resolving()){ return true; }
        String tenant = TenantContext.current();
        if (tenant != null){ return false; }
        // 未绑定只对真正的系统线成立（启动/调度/清理任务本就要跨租户遍历）。
        // 带真实身份却没有租户 = 归属解析失败或账号已无归属，必须 fail-closed：
        // 退化成「不注入谓词」等于让这条请求读写全平台，正是要堵的静默错位。
        if (!RequestUser.isSystem()) {
            throw new TenantResolutionException(403, "当前请求缺少租户归属，已拒绝跨租户访问");
        }
        return true;
    }

    /**
     * 插入时若语句里已经显式带了 {@code tenant_id} 列，就不再让框架补第二份。
     * <p>第二份会让 MySQL 报「column specified twice」——开通租户、迁移归属这类带显式归属的写入会当场失败。
     */
    @Override
    public boolean ignoreInsert(List<Column> columns, String tenantIdColumn) {
        if (columns == null || columns.isEmpty()){ return false; }
        for (Column c : columns) {
            String name = c.getColumnName() == null ? "" : c.getColumnName().replace("`", "");
            if (tenantIdColumn.equalsIgnoreCase(name)){ return true; }
        }
        return false;
    }
}
