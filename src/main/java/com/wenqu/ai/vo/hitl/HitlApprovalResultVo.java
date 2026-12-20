package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 工具审批裁决结果。
 * <p>选了「本次会话都允许」时会顺带把同根会话下同工具的其它卡一起批掉，
 * 这时多回 {@code autoResolved}（被顺带批掉的审批 ID）；否则只回提示文案。
 */
@Schema(description = "工具审批裁决结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlApprovalResultVo(
        @Schema(description = "结果文案（已批准/已拒绝）") String msg,
        @Schema(description = "被顺带批准的其它审批 ID（仅「本次会话都允许」时返回）") List<String> autoResolved) {
}
