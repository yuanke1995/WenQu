package com.wenqu.ai.service.org;

import com.wenqu.ai.model.ApiEndpoint;
import com.wenqu.ai.model.Role;
import org.springframework.util.AntPathMatcher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 角色快照与接口授权点缓存的读写（从 {@link RoleService} 抽出）。
 * <p>快照本身仍保存在 {@link RoleService} 的 {@code snapshots} 字段（按租户键控），
 * 以保证单测可通过反射替换过期快照。
 */
final class RoleSnapshotCache {

    /** 快照 TTL：多副本下广播是主通道，TTL 是单机/无 Redis 形态的唯一保险（与 UserRoleService 60s 同口径） */
    private static final long SNAPSHOT_TTL_MS = 60_000;
    private static final String PLATFORM_KEY = "\u0000platform";

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    /** 角色快照（按租户键控，懒加载/过期重建在 {@link #snap(RoleService)} 内） */
    static Map<String, Role> roles(RoleService service) {
        return snap(service).roles();
    }

    static String tenantKey() {
        if (com.wenqu.ai.util.TenantContext.inPlatformView()){ return PLATFORM_KEY; }
        String t = com.wenqu.ai.util.TenantContext.current();
        return t == null || t.isBlank() ? PLATFORM_KEY : t;
    }

    static RoleService.Snap snap(RoleService service) {
        ConcurrentHashMap<String, RoleService.Snap> snapshots = service.snapshotsMap();
        String key = tenantKey();
        RoleService.Snap s = snapshots.get(key);
        if (s != null && System.currentTimeMillis() < s.expireAt()){ return s; }
        synchronized (service) {
            s = snapshots.get(key);
            if (s == null || System.currentTimeMillis() >= s.expireAt()) {
                s = rebuildSnap(service);
                snapshots.put(key, s);
            }
            return s;
        }
    }

    /** 重建整份快照：角色全量 + 各按角色懒加载的绑定表清零（随访问重建） */
    private static RoleService.Snap rebuildSnap(RoleService service) {
        Map<String, Role> roles = new LinkedHashMap<>();
        for (Role r : service.roleMapper().selectList(null)){ roles.put(r.getCode(), r); }
        return new RoleService.Snap(roles, Map.of(), Map.of(), System.currentTimeMillis() + SNAPSHOT_TTL_MS);
    }

    /** 只清本地（被动过期与收到远端广播时用；不广播，否则两台副本互相触发成死循环）。
     *  广播可能来自任一租户的写操作，失效按全租户清（表小重建便宜，正确性优先）。 */
    static void invalidateCachesLocal(RoleService service) {
        synchronized (service) {
            service.snapshotsMap().clear();
            service.clearApiPermLocal();
        }
    }

    /** 端点表变了（扫描登记/接口增删改）：端点→授权点映射作废，下次判定重建 */
    static void invalidateEndpointSnapshotLocal(RoleService service) {
        synchronized (service) {
            service.clearApiPermLocal();
        }
    }

    /** 角色的授权点绑定（懒加载 + 缓存；角色不存在/停用 → 空绑定，按无授权处理） */
    static RoleService.RolePermBinding permBindingOf(RoleService service, String role) {
        if (role == null || role.isBlank()){ return new RoleService.RolePermBinding(Set.of(), Map.of()); }
        RoleService.Snap s = snap(service);
        RoleService.RolePermBinding cached = s.permBindings().get(role);
        if (cached != null){ return cached; }
        synchronized (service) {
            s = snap(service);
            cached = s.permBindings().get(role);
            if (cached != null){ return cached; }
            Role r = s.roles().get(role);
            if (r == null || (r.getStatus() != null && r.getStatus() == 0)) {
                RoleService.RolePermBinding none = new RoleService.RolePermBinding(Set.of(), Map.of());
                putSnap(service, cur -> new RoleService.Snap(cur.roles(), cur.menuBindings(),
                        put(cur.permBindings(), role, none), cur.expireAt()));
                return none;
            }
            Set<String> allows = new LinkedHashSet<>();
            Map<String, Boolean> denies = new LinkedHashMap<>();
            for (Map<String, Object> row : service.rolePermissionMapper().rowsOfRole(role)) {
                String perm = String.valueOf(row.get("permissionCode"));
                boolean deny = "deny".equalsIgnoreCase(String.valueOf(row.get("effect")));
                if (deny){ denies.put(perm, Integer.valueOf(1).equals(safeInt(row.get("exempt")))); }
                else { allows.add(perm); }
            }
            RoleService.RolePermBinding b = new RoleService.RolePermBinding(Set.copyOf(allows), Map.copyOf(denies));
            putSnap(service, cur -> new RoleService.Snap(cur.roles(), cur.menuBindings(),
                    put(cur.permBindings(), role, b), cur.expireAt()));
            return b;
        }
    }

    /** 单键 copy-on-write 写回当前租户快照（compute 原子，防并发丢写） */
    private static void putSnap(RoleService service, java.util.function.UnaryOperator<RoleService.Snap> fn) {
        service.snapshotsMap().compute(tenantKey(),
                (k, cur) -> fn.apply(cur == null ? RoleService.Snap.empty() : cur));
    }

    private static <V> Map<String, V> put(Map<String, V> m, String k, V v) {
        Map<String, V> next = new ConcurrentHashMap<>(m);
        next.put(k, v);
        return next;
    }

    private static Integer safeInt(Object o) {
        if (o instanceof Number n){ return n.intValue(); }
        try {
            return o == null ? 0 : Integer.valueOf(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    /** 角色绑定的菜单 id（/auth/me 下发侧边栏用） */
    static List<String> menuIdsOf(RoleService service, String role) {
        if (role == null || role.isBlank()){ return List.of(); }
        RoleService.Snap s = snap(service);
        List<String> cached = s.menuBindings().get(role);
        if (cached != null){ return cached; }
        synchronized (service) {
            s = snap(service);
            cached = s.menuBindings().get(role);
            if (cached != null){ return cached; }
            List<String> ids = List.copyOf(service.roleMenuMapper().menuIdsOfRole(role));
            putSnap(service, cur -> new RoleService.Snap(cur.roles(),
                    put(cur.menuBindings(), role, ids), cur.permBindings(), cur.expireAt()));
            return ids;
        }
    }

    /** 端点归属的授权点：精确 (method|ALL, path) → 占位 pattern 匹配；未标注/未登记 → null */
    static String permissionOfEndpoint(RoleService service, String method, String path) {
        loadApiPermSnapshot(service);
        String p = service.apiPermExactMap().get(method.toUpperCase() + " " + path);
        if (p != null){ return p; }
        p = service.apiPermExactMap().get("ALL " + path);
        if (p != null){ return p; }
        for (RoleService.ApiPermEntry e : service.apiPermPatternsList()) {
            boolean methodOk = "ALL".equals(e.method()) || e.method().equalsIgnoreCase(method);
            if (methodOk && PATH_MATCHER.match(e.path(), path)){ return e.perm(); }
        }
        return null;
    }

    private static void loadApiPermSnapshot(RoleService service) {
        snap(service);
        if (service.apiPermLoadedFlag()){ return; }
        synchronized (service) {
            if (service.apiPermLoadedFlag()){ return; }
            Map<String, String> exact = new LinkedHashMap<>();
            List<RoleService.ApiPermEntry> patterns = new ArrayList<>();
            for (ApiEndpoint api : service.apiEndpointMapper().selectList(null)) {
                if (api.getPermissionCode() == null || api.getPermissionCode().isBlank()){ continue; }
                String m = api.getMethod() == null ? "ALL" : api.getMethod().toUpperCase();
                RoleService.ApiPermEntry e = new RoleService.ApiPermEntry(m, api.getPath(), api.getPermissionCode());
                if (api.getPath() != null && api.getPath().indexOf('{') >= 0){ patterns.add(e); }
                else {
                    exact.put(m + " " + api.getPath(), api.getPermissionCode());
                    exact.put("ALL " + api.getPath(), api.getPermissionCode());
                }
            }
            service.storeApiPermSnapshot(exact, List.copyOf(patterns));
        }
    }

}
