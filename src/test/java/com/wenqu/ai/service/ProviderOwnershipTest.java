package com.wenqu.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.service.model.ModelRegistryService;

/**
 * 模型供应商「谁建归谁」归属不变量的回归护栏（MEMORY.md 点名的核心链路短板）。
 *
 * <p>归属真源在 {@link ModelRegistryService#canUse} / {@link ModelRegistryService#canManage}：
 * 仅归属人本人可见可用可管理，<b>管理员级对他人供应商同样不放行</b>（不存在平台共享 / 运维全量视角）。
 * {@link ModelRegistryService#assertUsable} 是模型引用进入系统三个入口的统一校验，
 * 命中他人个人级供应商必须 fail-loud，绝不静默回落全局网关（否则会拿平台 Key 跑别人的模型名）。</p>
 *
 * <p>归属判定是纯逻辑（只读 ownerUid 与 uid），用 CALLS_REAL_METHODS 直调真实实现，
 * 不启 Spring 上下文、不碰 Mapper / Redis。</p>
 *
 * @author yuanke
 */
class ProviderOwnershipTest {

    private ModelRegistryService svc;

    @BeforeEach
    void setUp() {
        svc = mock(ModelRegistryService.class, Answers.CALLS_REAL_METHODS);
    }

    private static Provider provider(String ownerUid) {
        Provider p = new Provider();
        p.setId("p1");
        p.setName("DeepSeek");
        p.setOwnerUid(ownerUid);
        return p;
    }

    @Test
    @DisplayName("归属人本人：可见可用、可管理")
    void ownerCanUseAndManage() {
        Provider p = provider("alice");
        assertThat(svc.canUse(p, "alice", "user")).isTrue();
        assertThat(svc.canManage(p, "alice", "user")).isTrue();
    }

    @Test
    @DisplayName("他人一律拒绝，管理员级无例外")
    void othersIncludingAdminDenied() {
        Provider p = provider("alice");
        assertThat(svc.canUse(p, "bob", "user")).isFalse();
        assertThat(svc.canManage(p, "bob", "user")).isFalse();
        // 归属不变量不因角色开口子：admin / superadmin 对他人供应商同样拒绝
        assertThat(svc.canUse(p, "admin", "admin")).isFalse();
        assertThat(svc.canManage(p, "admin", "admin")).isFalse();
        assertThat(svc.canUse(p, "root", "superadmin")).isFalse();
        assertThat(svc.canManage(p, "root", "superadmin")).isFalse();
    }

    @Test
    @DisplayName("未知身份（null / 空白 uid）：fail-closed")
    void blankUidDenied() {
        Provider p = provider("alice");
        assertThat(svc.canUse(p, null, "user")).isFalse();
        assertThat(svc.canUse(p, "  ", "user")).isFalse();
        assertThat(svc.canManage(p, null, "user")).isFalse();
        assertThat(svc.canManage(p, "", "user")).isFalse();
    }

    @Test
    @DisplayName("无主 / null 供应商：fail-closed")
    void nullOrUnownedProviderDenied() {
        assertThat(svc.canUse(null, "alice", "user")).isFalse();
        assertThat(svc.canManage(null, "alice", "user")).isFalse();
        // ownerUid 为空的历史行：任何 uid 都匹配不上，拒绝
        Provider unowned = provider(null);
        assertThat(svc.canUse(unowned, "alice", "user")).isFalse();
        assertThat(svc.canManage(unowned, "alice", "user")).isFalse();
    }

    @Test
    @DisplayName("assertUsable：引用命中他人供应商 fail-loud，本人放行")
    void assertUsableFailsLoudForOtherOwner() {
        Provider p = provider("alice");
        String ref = "p1/deepseek-v4";
        doReturn(new ModelRegistryService.ModelRoute(
                "p1", "https://api.deepseek.com", "sk-x", null, null, "deepseek-v4", "DeepSeek V4"))
                .when(svc).resolveReference(ref);
        doReturn(p).when(svc).providerById("p1");

        assertThatThrownBy(() -> svc.assertUsable(ref, "bob", "user"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("属于他人登记的个人供应商");

        // 归属人本人不抛
        svc.assertUsable(ref, "alice", "user");
    }

    @Test
    @DisplayName("assertUsable：非引用格式（遗留裸模型名）不判归属，直接放行")
    void assertUsableSkipsLegacyBareModel() {
        doReturn(null).when(svc).resolveReference("deepseek-v4");
        // resolveReference 返回 null → assertUsable 直接 return，不查归属
        svc.assertUsable("deepseek-v4", "bob", "user");
    }
}
