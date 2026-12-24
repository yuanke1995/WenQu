package com.wenqu.ai.dto;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 会话列表项 DTO
 *
 * @author yuanke
 */
@Data
@Schema(description = "会话信息")
public class SessionInfo {

    @Schema(description = "会话 ID")
    private String id;
    @Schema(description = "会话标题")
    private String title;
    @Schema(description = "消息数量")
    private Integer messageCount;
    @Schema(description = "最后更新时间")
    private LocalDateTime updateTime;
    @Schema(description = "是否置顶: 0=否,1=是")
    private Integer isPinned;
    @Schema(description = "是否收藏: 0=否,1=是")
    private Integer isFavorite;
    @Schema(description = "是否正在对外分享（只读链接生效中）：true=列表行展示分享标记")
    private Boolean shared;
    @Schema(description = "会话级绑定的智能体ID（未绑定不发字段；空串=已决定不绑定智能体）")
    private String agentId;
    @Schema(description = "绑定时的智能体名称快照")
    private String agentName;
    @Schema(description = "会话级模型覆盖（聊天页切换过模型才有值，引用或遗留名；空=跟随个人默认）。前端据此恢复该会话的模型选择")
    /** 所属工作区（null=没挂工作区的存量会话）。列表据此显示工作区标签与按工作区筛选 */
    private String workspaceId;

    @Schema(description = "会话级模型覆盖（引用 providerId/modelId；空=跟随个人默认）")
    private String model;
    @Schema(description = "会话级权限档位：research=仅可查看 / standard=工作区内修改 / autonomous=完全权限；null=跟随智能体")
    private String permissionPreset;
    @Schema(description = "上面这个模型已经不能用了的原因（一句话文案；能用或未设置时为空）。"
            + "界面据此把选择器标成失效态，而不是等回答时撞上上游报错")
    private String modelIssue;

    @Schema(description = "最后一句提问的摘录（≤80 字，一行）：工作区页的会话行与动态时间线用它"
            + "说清「这条聊到了哪」。只认用户消息——回答可能又长又是排版过的，一句提问才是这条对话"
            + "在做什么的最短概括。取不到（异常/空会话）为 null，前端按无预览处理")
    private String lastMessage;

    @Schema(description = "归档时间（仅归档列表返回；恢复时清空。主列表不返回）")
    private LocalDateTime archivedTime;

    @Schema(description = "所属工作区名称快照（仅归档列表分组展示用；没挂工作区为 null）")
    private String workspaceName;
}
