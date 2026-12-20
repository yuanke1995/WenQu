package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 产物批量操作请求（批量移动带 projectId；删除/下载/换签仅用 ids）。 */
@Data
public class ArtifactBatchRequest {
    private List<String> ids;
    private String projectId;
}
