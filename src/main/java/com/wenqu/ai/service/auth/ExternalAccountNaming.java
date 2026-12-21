package com.wenqu.ai.service.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.User;
import com.wenqu.ai.util.Hashes;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * 外部账号标识与昵称的生成、合法化与平台级唯一化。
 */
@Slf4j
@Component
@RequiredArgsConstructor
final class ExternalAccountNaming {

    private final UserMapper userMapper;

    /** 账号标识字符集（与 OrgService 的 uid 校验一致：带冒号的外部标识不能直接当 uid） */
    private static final Pattern UID_PATTERN = Pattern.compile("[A-Za-z0-9_@.\\-]+");
    private static final int UID_MAX = 64;
    private static final int USERNAME_MAX = 100;

    /** 外部用户名 → 账号标识；不合法（超长/含非法字符）时返回 null 由调用方回退到外部标识派生 */
    String rawUid(String username) {
        String u = username == null ? "" : username.trim();
        if (u.isEmpty() || u.length() > UID_MAX || !UID_PATTERN.matcher(u).matches()) {
            if (!u.isEmpty()){ log.warn("[IDENTITY] 外部用户名 {} 不能作为账号标识（含非法字符或过长），改用外部标识派生", u); }
            return null;
        }
        return u;
    }

    /** 外部标识 → 合法账号标识（协议前缀 + 非法字符替换，超长截断）；SCIM 建号等外部场景复用 */
    String sanitizeUid(String prefix, String externalId) {
        String s = externalId.replaceAll("[^A-Za-z0-9_@.\\-]", "_");
        String uid = prefix + "_" + s;
        return uid.length() > UID_MAX ? uid.substring(0, UID_MAX) : uid;
    }

    /** 账号标识是否已被占用——<b>平台级</b>判据，理由见 {@link #ensureUniqueUid}。 */
    private boolean uidTaken(String uid) {
        return TenantContext.asPlatform(() -> userMapper.selectById(uid)) != null;
    }

    /**
     * 账号标识唯一化（冲突时追加短哈希/序号）；SCIM 建号等外部场景复用。
     * <p>查重跨全平台而不是只查本租户：uid 是全平台一个命名空间（磁盘上的记忆目录 {@code agentscope/{uid}}、
     * 沙盒工作区 {@code shared/{uid}/workspace} 与令牌里的身份都只带 uid），两个租户各起一个同名账号
     * 会互相踩对方的文件。本租户过滤下查出「没占用」、插入时撞主键，只会把一条清楚的报错换成一次 500。
     */
    String ensureUniqueUid(String base, String seed) {
        if ("system".equalsIgnoreCase(base)){ base = "user_system"; }
        if (!uidTaken(base)){ return base; }
        String suffix = "_" + shortHash(seed);
        String candidate = base;
        if (base.length() + suffix.length() > UID_MAX){ candidate = base.substring(0, UID_MAX - suffix.length()); }
        candidate = candidate + suffix;
        if (!uidTaken(candidate)){ return candidate; }
        for (int i = 2; i < 100; i++) {
            String c = candidate + "_" + i;
            if (!uidTaken(c)){ return c; }
        }
        throw new BizException("无法生成可用账号标识，请联系管理员");
    }

    /** 用户名（显示名）唯一化（冲突时追加短哈希/序号）；SCIM 建号等外部场景复用 */
    String ensureUniqueUsername(String preferred, String seed) {
        String base = preferred == null ? "" : preferred.trim();
        if (base.isEmpty()){ base = "sso_" + shortHash(seed); }
        if (base.length() > USERNAME_MAX){ base = base.substring(0, USERNAME_MAX); }
        if (usernameFree(base)){ return base; }
        String suffix = "-" + shortHash(seed);
        String candidate = base.length() + suffix.length() > USERNAME_MAX
                ? base.substring(0, USERNAME_MAX - suffix.length()) + suffix : base + suffix;
        if (usernameFree(candidate)){ return candidate; }
        for (int i = 2; i < 100; i++) {
            String c = candidate + "-" + i;
            if (c.length() <= USERNAME_MAX && usernameFree(c)){ return c; }
        }
        throw new BizException("无法生成可用昵称，请联系管理员");
    }

    private boolean usernameFree(String username) {
        return userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, username)) == 0;
    }

    private static String shortHash(String s) {
        return Hashes.sha256HexPrefix(s, 6);
    }
}
