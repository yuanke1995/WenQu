package com.wenqu.ai.agentx;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 会话绑定键的展示口径（从 {@link FrameworkSessions} 抽出）。
 *
 * <p>bindingKey 里含本机绝对路径，不能整条进日志；但排查「是不是同一份绑定」又必须能比对，
 * 所以统一取 SHA-256 前 12 位作短指纹。放在这里而不是留在会话池里，是因为日志里出现的每一个
 * 指纹都必须由同一个函数产出——两处各写一份，指纹就对不上了。
 */
final class FrameworkKeys {

    private FrameworkKeys() {}

    /** bindingKey → 短指纹（SHA-256 前 12 位十六进制）；空值返回 {@code "-"}。 */
    static String bindingFingerprint(String bindingKey) {
        if (bindingKey == null || bindingKey.isEmpty()) return "-";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(bindingKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < digest.length && sb.length() < 12; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(bindingKey.hashCode());
        }
    }
}
