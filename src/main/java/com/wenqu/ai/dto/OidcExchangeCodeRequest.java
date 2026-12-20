package com.wenqu.ai.dto;
import lombok.Data;
/** OIDC/SAML 一次性 code 兑换登录结果请求。 */
@Data
public class OidcExchangeCodeRequest { private String code; }
