package com.wenqu.ai.dto;
import lombok.Data;
/** 通用连通性探测请求。 */
@Data
public class ConfigProbeRequest { private String group; private String baseUrl; private String apiKey; private String model; private String path; }
