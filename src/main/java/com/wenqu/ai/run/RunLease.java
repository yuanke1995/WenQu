package com.wenqu.ai.run;

import java.time.LocalDateTime;

/** worker 的 lease 凭据（runId + owner + fencingToken + 到期时刻）。 */
public record RunLease(String runId, String owner, long fencingToken, LocalDateTime leaseUntil) {
}
