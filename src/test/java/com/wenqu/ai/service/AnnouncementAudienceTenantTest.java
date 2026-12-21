package com.wenqu.ai.service;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.AnnouncementMapper;
import com.wenqu.ai.mapper.AnnouncementReadMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Announcement;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.AnnouncementService;
import com.wenqu.ai.util.TenantContext;

/**
 * 公告受众统计的租户口径回归：统计必须按<b>公告归属租户</b>走，且用平台视图跑
 * （避免 WenquTenantLineHandler 把当前线程租户叠加到显式 tenant_id 上造成空集）。
 * <p>这是 jdbc → Mapper 收编后最易回归的点：裸 jdbc 天然绕过拦截器，Mapper 会被自动改写。
 */
class AnnouncementAudienceTenantTest {

    private final AnnouncementMapper mapper = mock(AnnouncementMapper.class);
    private final AnnouncementReadMapper readMapper = mock(AnnouncementReadMapper.class);
    private final UserMapper userMapper = mock(UserMapper.class);
    private final AuditService audit = mock(AuditService.class);
    private final AnnouncementService service = new AnnouncementService(mapper, readMapper, userMapper, audit);

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static Announcement announcement(String tenant, String audienceType, String ids) {
        Announcement a = new Announcement();
        a.setId("a1");
        a.setTenantId(tenant);
        a.setAudienceType(audienceType);
        a.setAudienceIds(ids);
        return a;
    }

    @Test
    void audienceCountUsesAnnouncementTenantNotThreadTenant() {
        Announcement a = announcement("tenant-a", "all", null);
        when(mapper.selectList(any())).thenReturn(List.of(a));
        when(userMapper.countActiveAll(anyString())).thenReturn(42L);

        // 线程绑在另一个租户，统计仍要按公告的 tenant-a 走
        TenantContext.bind("tenant-b");
        var list = service.adminList();

        assertEquals(42L, list.get(0).getAudienceCount());
        verify(userMapper).countActiveAll("tenant-a");
    }

    @Test
    void audienceCountRunsInPlatformView() {
        Announcement a = announcement("tenant-a", "department", "d1,d2");
        when(mapper.selectList(any())).thenReturn(List.of(a));
        when(userMapper.countActiveByDepts(anyString(), anyCollection())).thenAnswer(inv -> {
            assertTrue(TenantContext.inPlatformView(), "受众统计必须在平台视图里跑，否则租户拦截器会叠加谓词");
            return 7L;
        });

        TenantContext.bind("tenant-b");
        var list = service.adminList();

        assertEquals(7L, list.get(0).getAudienceCount());
        verify(userMapper).countActiveByDepts(anyString(), anyCollection());
    }

    @Test
    void roleAudiencePassesRoleCodes() {
        Announcement a = announcement("tenant-a", "role", "r1,r2");
        when(mapper.selectList(any())).thenReturn(List.of(a));
        when(userMapper.countActiveByRoles(anyString(), anyCollection())).thenReturn(9L);

        service.adminList();

        verify(userMapper).countActiveByRoles("tenant-a", Set.of("r1", "r2"));
    }
}
