package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 回答智能体提问请求。 */
@Data
public class HitlAskRequest { private Object ignore; private List<Object> answers; }
