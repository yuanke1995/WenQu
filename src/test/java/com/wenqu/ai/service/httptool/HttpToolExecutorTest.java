package com.wenqu.ai.service.httptool;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpToolExecutorTest {

    private static HttpToolModels.HttpToolset toolset(String baseUrl) {
        HttpToolModels.HttpToolset set = new HttpToolModels.HttpToolset();
        set.setName("t");
        set.setBaseUrl(baseUrl);
        set.setTimeoutMs(1000);
        return set;
    }

    private static HttpToolModels.HttpOp op(String method, String path) {
        HttpToolModels.HttpOp op = new HttpToolModels.HttpOp();
        op.setName("op");
        op.setMethod(method);
        op.setPath(path);
        op.setParams(List.of());
        return op;
    }

    @Test
    @DisplayName("目标指向内网/本机/metadata 时在发起连接前拒绝")
    void rejectsPrivateTargetsBeforeConnecting() {
        String[] blocked = {
                "http://127.0.0.1/api",
                "http://169.254.169.254",
                "http://100.100.100.200",
                "http://[fd00::1]:8080",
                "http://10.0.0.5"
        };
        for (String base : blocked) {
            assertThatThrownBy(() -> HttpToolExecutor.execute(toolset(base), op("GET", "/x"), Map.of(), null))
                    .as("应拒绝 %s", base)
                    .isInstanceOf(HttpToolExecutor.HttpToolException.class)
                    .hasMessageContaining("内网");
        }
    }

    @Test
    @DisplayName("缺少路径参数与非法地址按传输层错误返回")
    void rejectsMissingPathParamAndBadUrl() {
        HttpToolModels.HttpOp withParam = op("GET", "/x/{id}");
        HttpToolModels.HttpParam p = new HttpToolModels.HttpParam();
        p.setName("id");
        p.setIn("path");
        p.setRequired(true);
        withParam.setParams(List.of(p));
        assertThatThrownBy(() -> HttpToolExecutor.execute(toolset("http://8.8.8.8"), withParam, Map.of(), null))
                .isInstanceOf(HttpToolExecutor.HttpToolException.class)
                .hasMessageContaining("缺少路径参数");
        assertThatThrownBy(() -> HttpToolExecutor.execute(toolset("not a url"), op("GET", "/x"), Map.of(), null))
                .isInstanceOf(HttpToolExecutor.HttpToolException.class);
    }
}
