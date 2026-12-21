package com.wenqu.ai.sandbox;

import java.time.Duration;

/**
 * 沙盒连接与 runtime client 构造（从 {@link ProvisionerSandboxBackend} 抽出）。
 */
final class ProvisionerSandboxClientFactory {

    private ProvisionerSandboxClientFactory() {
    }

    static SandboxConnection getConnection(SandboxConnection overrideConnection,
                                           ProvisionerSandboxProvider provider, String threadId, String uid,
                                           boolean createIfMissing, boolean inheritEnv, String workdirPath) {
        if (overrideConnection != null) {
            return overrideConnection;
        }
        SandboxConnection connection = provider.get(threadId, uid, createIfMissing, inheritEnv, workdirPath);
        if (connection == null) {
            throw new RuntimeException("sandbox is unavailable for thread " + threadId);
        }
        return connection;
    }

    static SandboxRuntimeClient getClient(SandboxRuntimeClient overrideClient,
                                          SandboxConnection overrideConnection,
                                          ProvisionerSandboxProvider provider, String threadId, String uid,
                                          boolean createIfMissing, boolean inheritEnv, String workdirPath,
                                          int commandTimeoutSeconds) {
        if (overrideClient != null) {
            return overrideClient;
        }
        // 包一层自愈：容器被带外删除（docker rm / provisioner 重启）时，缓存里的 URL 已死，
        // 正常空闲回收会摘缓存但带外删除绕过那条路 → 当场摘缓存重建并重试一次，
        // 而不是让用户看到「404 sandbox not found」。收口在这一处，所有文件/shell 操作自动受益。
        SandboxConnection connection = getConnection(overrideConnection, provider, threadId, uid,
                createIfMissing, inheritEnv, workdirPath);
        return new SelfHealingRuntimeClient(
                provider,
                threadId,
                uid,
                buildClient(connection.getSandboxUrl(), provider.token(), commandTimeoutSeconds),
                () -> buildClient(getConnectionFresh(overrideConnection, provider, threadId, uid,
                        createIfMissing, inheritEnv, workdirPath).getSandboxUrl(),
                        provider.token(), commandTimeoutSeconds));
    }

    /** 自愈重建用：强制丢掉本作用域缓存再取一次连接（否则又拿到同一个死 URL） */
    private static SandboxConnection getConnectionFresh(SandboxConnection overrideConnection,
                                                        ProvisionerSandboxProvider provider, String threadId,
                                                        String uid, boolean createIfMissing,
                                                        boolean inheritEnv, String workdirPath) {
        provider.invalidate(threadId, uid);
        SandboxConnection connection = getConnection(overrideConnection, provider, threadId, uid,
                createIfMissing, inheritEnv, workdirPath);
        if (connection == null) {
            throw new RuntimeException("sandbox is unavailable for thread " + threadId);
        }
        return connection;
    }

    static SandboxRuntimeClient buildClient(String sandboxUrl, String token, int commandTimeoutSeconds) {
        return new AgentSandboxRuntimeClient(
                sandboxUrl,
                token,
                Duration.ofSeconds(commandTimeoutSeconds));
    }
}
