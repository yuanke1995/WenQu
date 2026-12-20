package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
import java.util.Map;
/** 修改用户请求。 */
@Data
public class UserUpdateRequest {
    private String username;
    private String departmentId;
    private List<Object> roles;
    private Object status;
    private Map<String, Object> roleExpires;
}
