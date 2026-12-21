package com.wenqu.ai.executor;

import java.net.InetAddress;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

/** 执行器副本标识与设备凭证生成。 */
final class ExecutorIdentity {

    private static final SecureRandom RANDOM = new SecureRandom();

    private ExecutorIdentity() {
    }

    /** 本副本标识：主机名 + 随机后缀。 */
    static String resolveReplicaId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "node";
        }
        return host + "#" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 新设备 id：ex- 加 12 位随机十六进制。 */
    static String newDeviceId() {
        return "ex-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /** 生成 32 字节随机凭证并十六进制编码。 */
    static String newToken() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return HexFormat.of().formatHex(raw);
    }
}
