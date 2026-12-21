package com.wenqu.ai.agentx;

import com.wenqu.ai.util.Hashes;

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
        if (bindingKey == null || bindingKey.isEmpty()){ return "-"; }
        // 摘要口径统一走 Hashes（输出与原先的「前 12 位十六进制」逐字一致）：
        // 内联版在 NoSuchAlgorithmException 时降级成 Integer.toHexString(hashCode())，
        // 那会让「到底换没换绑」的排障结论静默失效（碰撞概率 2^-128 → 2^-32）。
        return Hashes.sha256HexPrefix(bindingKey, 12);
    }
}
