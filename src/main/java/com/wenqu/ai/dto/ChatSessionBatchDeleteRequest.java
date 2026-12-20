package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 会话批量删除请求。 */
@Data
public class ChatSessionBatchDeleteRequest { private List<Object> ids; }
