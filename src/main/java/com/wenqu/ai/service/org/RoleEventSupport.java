package com.wenqu.ai.service.org;

import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 角色权限缓存的跨副本失效广播与订阅（从 {@link RoleService} 抽出）。
 */
@Slf4j
final class RoleEventSupport {

    private RoleEventSupport() {
    }

    /** 启动即订阅跨副本失效广播：别的副本改了角色/绑定，本副本当场清快照。订阅失败只告警（退化为仅 TTL） */
    static void subscribeReplicaInvalidation(RoleService service) {
        try {
            service.replicaCoordination().listen(RoleService.CHANNEL_RBAC_INVALIDATE, (payload, from) -> {
                String scope = payload == null ? null : payload.getString("scope");
                if ("api".equals(scope)) {
                    RoleSnapshotCache.invalidateEndpointSnapshotLocal(service);
                } else {
                    RoleSnapshotCache.invalidateCachesLocal(service);
                }
                log.info("[RBAC] 收到副本 {} 的权限失效广播（scope={}），快照已清除", from, scope);
            });
        } catch (Exception e) {
            log.warn("[RBAC] 订阅跨副本权限失效广播失败（退化为仅 TTL 兜底）: {}", e.getMessage());
        }
    }

    /**
     * 角色或其绑定变化后调用：本地整体失效（表小，重建成本低）+ 广播其它副本当场失效。
     * 写路径统一走这里；被动过期与广播接收侧走 {@code invalidateCachesLocal()}。
     */
    static void invalidateCaches(RoleService service) {
        RoleSnapshotCache.invalidateCachesLocal(service);
        broadcastInvalidation(service, "role");
    }

    /** 端点表变化（扫描登记/增删改）后调用：失效「端点→授权点」映射 + 广播 */
    static void invalidateEndpointCache(RoleService service) {
        RoleSnapshotCache.invalidateEndpointSnapshotLocal(service);
        broadcastInvalidation(service, "api");
    }

    private static void broadcastInvalidation(RoleService service, String scope) {
        try {
            service.replicaCoordination().broadcast(RoleService.CHANNEL_RBAC_INVALIDATE, Map.of("scope", scope));
        } catch (Exception e) {
            // 广播失败不阻断写操作：对方最迟 60s 由 TTL 兜底
            log.debug("[RBAC] 跨副本失效广播失败（scope={}，对方最迟 60s 由 TTL 兜底）: {}", scope, e.getMessage());
        }
    }
}
