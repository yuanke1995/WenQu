package com.wenqu.ai.vo.kb;

/** 单库洞察的按天命中/未命中。 */
public record KbTrendPointVo(String date, long hit, long miss) {
}
