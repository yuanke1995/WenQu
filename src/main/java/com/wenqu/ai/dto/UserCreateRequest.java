package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 新建用户请求。 */
@Data
public class UserCreateRequest {
    private String uid;
    private String username;
    private String password;
    private String departmentId;
    private List<Object> roles;
}
