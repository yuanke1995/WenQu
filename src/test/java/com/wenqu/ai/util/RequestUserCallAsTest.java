package com.wenqu.ai.util;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.wenqu.ai.common.BizException;

/**
 * 身份快照执行器：业务异常必须原样透出，不能被统一包成「恢复用户身份失败」。
 */
class RequestUserCallAsTest {

    @AfterEach
    void tearDown() {
        RequestUser.clear();
    }

    @Test
    @DisplayName("业务异常原样透出并保留原消息（团队 spawn 的拒绝文案靠它）")
    void runtimeExceptionPassesThrough() {
        RequestUser.Snapshot s = new RequestUser.Snapshot("u1", null, "user", List.of("user"));

        assertThatThrownBy(() -> RequestUser.callAs(s, () -> {
            throw new BizException(403, "agent_ref「x」未列入委派清单");
        })).isInstanceOf(BizException.class)
                .hasMessageContaining("未列入委派清单");
    }

    @Test
    @DisplayName("执行完复原调用方原有身份")
    void restoresPreviousIdentity() {
        RequestUser.set("outer", null, "user");
        RequestUser.Snapshot s = new RequestUser.Snapshot("inner", null, "user", List.of("user"));

        String inside = RequestUser.callAs(s, RequestUser::uid);

        assertThat(inside).isEqualTo("inner");
        assertThat(RequestUser.uid()).isEqualTo("outer");
    }
}
