package com.wenqu.ai.dto;
import lombok.Data;
/** 会话置顶/收藏请求。 */
@Data
public class ChatSessionFlagRequest { private Boolean pinned; private Boolean favorite; }
