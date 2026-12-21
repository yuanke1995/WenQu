package com.wenqu.ai.service.config;

import com.wenqu.ai.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.List;

/**
 * 部署级密钥材料：登录令牌签名密钥 + 配置加密 RSA 密钥环。
 *
 * <p><b>登录令牌密钥</b>走 Spring Boot 自己的配置层（env {@code AI_JWT_SECRET} / yml，K8s Secret、
 * docker --secret 注进 env 是同一件事）。判据只用框架的 profile 机制：{@code local}（仓库内的本机
 * 私有配置）允许临时随机生成并告警，其余任何 profile 缺密钥直接启动失败——随机密钥在多副本下
 * 各签各验（登录随机 401），重启还会作废全员登录态与图片签名地址，属企业级红线，不引入额外开关。
 *
 * <p><b>RSA 密钥环</b>是密钥目录里的一批标准 PEM 私钥（{@code {dir}/rsa/v3.key}，文件名里的数字就是版本）：
 * 解析交给 BouncyCastle 的 PEMParser（PKCS#1 / PKCS#8 / OpenSSL 3 的 v2 都认，JCA 自己会报
 * {@code algid parse error}），加密走 JCA/Nimbus，版本号进 JWE header 的 kid。轮换＝往目录里丢一把
 * 更高版本的 PEM 再重启：新写入用当前版本，老密文按自己 kid 里的版本取钥。<b>密文不批量重封</b>，
 * 所以每个用过的版本都要留一把密钥文件在目录里——撤掉旧文件等于让那批密文永远解不开
 * （读侧按原值返回，表现为凭据 401，不是数据被改坏）。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class DeploymentSecrets {

    /** 密钥环里的一把 RSA 密钥（public 由 private 的模数/公钥指数导出，只存私钥文件） */
    public record RsaKey(int version, RSAPrivateKey privateKey, RSAPublicKey publicKey) {
    }

    private final AppProperties properties;
    private final Environment environment;

    private volatile String jwtSecret;
    /** 版本降序，第 0 把是当前加密密钥 */
    private volatile List<RsaKey> rsaRing = List.of();

    public DeploymentSecrets(AppProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @jakarta.annotation.PostConstruct
    void init() {
        this.jwtSecret = new JwtSecretResolver(properties, environment).resolve();
        this.rsaRing = new RsaKeyRingLoader(secretsDir().resolve("rsa")).load();
        log.info("[Secrets] 密钥目录={} 登录令牌密钥={} RSA 密钥环={}（当前版本 v{}）",
                secretsDir(), "已解析", describeRing(), currentRsaVersion());
    }

    /** 密钥目录：env/YAML {@code ai-app.secrets.dir} 优先，默认落盘数据目录下的 secret/ */
    public Path secretsDir() {
        String custom = properties.getSecrets().getDir();
        if (custom != null && !custom.isBlank()) {
            return Paths.get(custom.trim());
        }
        return Paths.get(properties.getImages().getDir(), "secret");
    }

    /** 登录令牌签名密钥（恒非空：非 local profile 缺失即启动失败） */
    public String jwtSecret() {
        return jwtSecret;
    }

    /** 当前用于加密的 RSA 密钥版本（无密钥时为 0） */
    public int currentRsaVersion() {
        return rsaRing.isEmpty() ? 0 : rsaRing.get(0).version();
    }

    public String kidOf(int version) {
        return "v" + version;
    }

    /** kid → 密钥；找不到返回 null（历史密文对应已撤下的密钥） */
    public RsaKey byKid(String kid) {
        if (kid == null) {
            return null;
        }
        for (RsaKey k : rsaRing) {
            if (kidOf(k.version()).equals(kid)) {
                return k;
            }
        }
        return null;
    }

    /** 当前加密密钥（未初始化返回 null） */
    public RsaKey currentRsaKey() {
        return rsaRing.isEmpty() ? null : rsaRing.get(0);
    }

    private String describeRing() {
        if (rsaRing.isEmpty()){ return "空"; }
        StringBuilder sb = new StringBuilder();
        for (RsaKey k : rsaRing) {
            if (sb.length() > 0){ sb.append(','); }
            sb.append('v').append(k.version());
        }
        return sb.toString();
    }
}
