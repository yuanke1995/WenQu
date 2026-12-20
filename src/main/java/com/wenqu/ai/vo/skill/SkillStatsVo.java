package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 技能使用统计。
 * <p>两种形状：该技能从无调用记录时回空对象 {@link Empty}（一个键都没有）；
 * 有记录时给 {@link Full}（读取次数 + 7/30 天序列 + 最近使用）。
 */
@Schema(description = "技能使用统计")
public sealed interface SkillStatsVo permits SkillStatsVo.Empty, SkillStatsVo.Full {

    /** 从无调用记录：空对象（与改造前 {@code {}} 逐键一致）。 */
    @Schema(description = "无调用记录的技能统计（空对象）")
    record Empty() implements SkillStatsVo {
    }

    /** 有调用记录。 */
    @Schema(description = "技能使用统计（有调用记录）")
    record Full(
            @Schema(description = "近 7 天被读取次数") int reads7d,
            @Schema(description = "近 30 天被读取次数") int reads30d,
            @Schema(description = "最近一次被读取的时刻（毫秒时间戳；从未为 null）") Object lastUsedAt,
            @Schema(description = "近 7 天逐日读取数（旧→新，共 7 个）") List<Integer> series7d,
            @Schema(description = "近 30 天逐日读取数（结构 {date,count}）") List<SkillStatPointVo> series30d,
            @Schema(description = "最近使用记录") List<SkillRecentUseVo> recent) implements SkillStatsVo {
    }
}
