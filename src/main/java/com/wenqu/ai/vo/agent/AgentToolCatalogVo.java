package com.wenqu.ai.vo.agent;

/** 能力名册条目（工具 family/name/label/cardLabel）。 */
public record AgentToolCatalogVo(
        String family,
        String familyLabel,
        String name,
        String label,
        String cardLabel) {
}
