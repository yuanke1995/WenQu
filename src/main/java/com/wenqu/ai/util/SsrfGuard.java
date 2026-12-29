package com.wenqu.ai.util;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import com.wenqu.ai.common.BizException;

/**
 * SSRF 防护（服务端发起 HTTP 请求的唯一出口校验）：仅 http/https；主机解析出的所有地址
 * （含 IPv6）都不得为回环/站点内网/任意/链路本地/多播地址——服务端抓取不能变成内网探测通道。
 * <p>
 * 从 DocumentService.requirePublicHost 提取共用（M3 工作流 HTTP 节点同口径）；
 * 调用方注意：重定向必须手动逐跳跟进、每跳重新过本校验（自动跟随会绕过单次校验）。
 *
 * @author yuanke
 */
public final class SsrfGuard {

    private SsrfGuard() {
    }

    /**
     * 校验联网搜索地址模板指向公网：地址里可能带 {@code {{query}}}/{{count}}/{{model}} 占位符
     * （custom 服务商的 GET URL 模板），直接 {@code URI.create} 会因花括号报错，先把占位符抹掉再解析。
     * 只用于「由用户填写的个人覆盖地址」；平台全局层配置的内置 SearXNG 是部署方自建基础设施，不走这里。
     */
    public static void requirePublicSearchUrl(String urlTemplate) {
        if (urlTemplate == null || urlTemplate.isBlank()){ return; }
        String cleaned = urlTemplate.replaceAll("\\{\\{[a-zA-Z]+\\}\\}", "").trim();
        URI uri;
        try {
            uri = URI.create(cleaned);
        } catch (IllegalArgumentException e) {
            throw new BizException("联网搜索服务地址不是合法 URL：" + urlTemplate);
        }
        requirePublicHost(uri);
    }

    /** 校验 URI 目标为公网地址，不合法抛 BizException（fail-loud） */
    public static void requirePublicHost(URI uri) {
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new BizException("仅支持 http/https 链接");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()){ throw new BizException("URL 缺少主机名"); }
        InetAddress[] addrs;
        try {
            addrs = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new BizException("无法解析主机: " + host);
        }
        for (InetAddress addr : addrs) {
            if (isBlocked(addr)) {
                throw new BizException("禁止访问内网/本机地址（" + host + "）");
            }
        }
    }

    /**
     * 地址判据：JDK 自带的回环/站点内网/任意/链路本地/多播之外，补上 JDK 漏掉的特殊段——
     * IPv4 的 0.0.0.0/8、100.64.0.0/10（CGNAT，含云厂商 metadata 100.100.100.200）、240.0.0.0/4；
     * IPv6 的 fc00::/7（ULA）、64:ff9b::/96（NAT64）、2002::/16（6to4），以及 IPv4-mapped/compatible 内嵌地址。
     */
    private static boolean isBlocked(InetAddress addr) {
        if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()
                || addr.isLinkLocalAddress() || addr.isMulticastAddress()) {
            return true;
        }
        byte[] b = addr.getAddress();
        if (b.length == 4) {
            return isBlockedV4(b);
        }
        return b.length != 16 || isBlockedV6(b);
    }

    private static boolean isBlockedV4(byte[] b) {
        int first = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        if (first == 0 || first >= 240) {
            return true;
        }
        return first == 100 && second >= 64 && second <= 127;
    }

    private static boolean isBlockedV6(byte[] b) {
        int first = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        if ((first & 0xFE) == 0xFC) {
            return true; // fc00::/7 ULA
        }
        if (first == 0x00 && second == 0x64 && b[2] == (byte) 0xFF && b[3] == (byte) 0x9B) {
            return true; // 64:ff9b::/96 NAT64
        }
        if (first == 0x20 && second == 0x02) {
            return true; // 2002::/16 6to4
        }
        boolean mappedOrCompatible = true;
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                mappedOrCompatible = false;
                break;
            }
        }
        boolean v4Tail = (b[10] == 0 && b[11] == 0)
                || (b[10] == (byte) 0xFF && b[11] == (byte) 0xFF);
        if (mappedOrCompatible && v4Tail) {
            byte[] v4 = {b[12], b[13], b[14], b[15]};
            return isBlockedV4(v4);
        }
        return false;
    }
}
