package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 批量操作成员请求。 */
@Data
public class UserBatchRequest {
    private String action;
    private List<Object> uids;
    private List<Object> roles;
    private String departmentId;
    private Object status;
    private Object onlyIfBlank;
}
