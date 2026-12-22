package com.wenqu.ai.service.provider;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.sun.net.httpserver.HttpServer;
import com.wenqu.ai.mapper.ProviderMapper;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.model.ModelQuotaService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.vo.provider.ProviderVerifyVo;

/**
 * 主动核验的状态判定：自部署网关不实现 /v1/models 时返回 404，
 * 不能误判成「网关拒绝」（红色故障），应记中性态 unsupported。
 */
class ProviderVerifyServiceTest {

    private HttpServer server;

    @BeforeEach
    void initTableInfo() {
        // LambdaUpdateWrapper 需要实体元信息缓存，纯单测不会启动 MyBatis 上下文
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Provider.class);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 起一个只回固定状态码的网关，返回核验结果 */
    private ProviderVerifyVo verifyAgainst(int httpCode, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", ex -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(httpCode, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
            ex.close();
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        Provider p = new Provider();
        p.setId("p1");
        p.setName("自部署网关");
        p.setBaseUrl(baseUrl);
        p.setCompletionsPath("");
        p.setApiKey("JWE:encrypted");
        p.setEnabled(1);

        ProviderMapper mapper = mock(ProviderMapper.class);
        when(mapper.selectById("p1")).thenReturn(p);
        ConfigCryptoService crypto = mock(ConfigCryptoService.class);
        when(crypto.decrypt("JWE:encrypted")).thenReturn("sk-test");

        ProviderVerifyService svc = new ProviderVerifyService(
                mapper, mock(ModelRegistryService.class), crypto, mock(ModelQuotaService.class));
        return svc.verify("p1");
    }

    @Test
    void notFoundIsUnsupportedNotRejected() throws Exception {
        ProviderVerifyVo vo = verifyAgainst(404, "{\"error\":\"not found\"}");
        assertThat(vo.verifyStatus()).isEqualTo(ProviderVerifyService.UNSUPPORTED);
        assertThat(vo.verifyMessage()).contains("/v1/models");
    }

    @Test
    void unauthorizedIsRejected() throws Exception {
        ProviderVerifyVo vo = verifyAgainst(401, "{\"error\":\"invalid key\"}");
        assertThat(vo.verifyStatus()).isEqualTo(ProviderVerifyService.REJECTED);
    }

    @Test
    void okStaysOk() throws Exception {
        ProviderVerifyVo vo = verifyAgainst(200, "{\"data\":[]}");
        assertThat(vo.verifyStatus()).isEqualTo(ProviderVerifyService.OK);
        assertThat(vo.verifyMessage()).isNull();
    }
}
