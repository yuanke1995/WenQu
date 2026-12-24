package com.wenqu.ai.service.document;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.util.RequestUser;

/**
 * 回收站清空的权限与失败口径：管理员能清理列表里可见的系统篇目，删除失败不能伪装成无权限。
 */
class DocumentRecycleAdminTest {

    private static final String KB_ID = "kb-manual";
    private static final String DOC_ID = "doc-manual-old";

    private final DocumentService documentService = mock(DocumentService.class);
    private final KnowledgeBaseService kbService = mock(KnowledgeBaseService.class);
    private final ResourceVisibilityService visibility = mock(ResourceVisibilityService.class);
    private final RoleService roleService = mock(RoleService.class);
    private final DocumentAccessGuard guard = new DocumentAccessGuard(
            documentService, kbService, visibility, roleService);

    private AiDocument recycledSystemDoc() {
        AiDocument doc = new AiDocument();
        doc.setId(DOC_ID);
        doc.setKbId(KB_ID);
        doc.setFileName("01-产品简介.md");
        doc.setCreatedBy("system");
        return doc;
    }

    private DocumentBatchService batchService() {
        return new DocumentBatchService(guard, documentService, mock(AuditService.class));
    }

    private void givenRecycled(AiDocument doc) {
        when(documentService.recycleList(KB_ID)).thenReturn(List.of(doc));
        when(documentService.getRecycled(DOC_ID)).thenReturn(doc);
    }

    @AfterEach
    void clearRequestUser() {
        RequestUser.clear();
    }

    @Test
    void administratorCanClearSystemOwnedBuiltinManualRows() {
        RequestUser.set("admin", null, List.of("admin"));
        when(roleService.isAdminAny(any())).thenReturn(true);
        givenRecycled(recycledSystemDoc());

        ResultJson<String> result = batchService().purgeRecycle(KB_ID);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).isEqualTo("已彻底删除 1 个");
        verify(documentService).purge(DOC_ID);
        verify(visibility, never()).canManage(any(), eq("system"));
    }

    @Test
    void ordinaryUserStillCannotClearSomeoneElsesRecycledRow() {
        RequestUser.set("u1", null, List.of("user"));
        when(roleService.isAdminAny(any())).thenReturn(false);
        when(visibility.canManage(any(), eq("system"))).thenReturn(false);
        givenRecycled(recycledSystemDoc());

        ResultJson<String> result = batchService().purgeRecycle(KB_ID);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMsg()).isEqualTo("已彻底删除 0 个，跳过 1 个无权限文档");
        verify(documentService, never()).purge(DOC_ID);
    }

    @Test
    void purgeFailureIsReportedAsFailureRatherThanMissingPermission() {
        RequestUser.set("admin", null, List.of("admin"));
        when(roleService.isAdminAny(any())).thenReturn(true);
        givenRecycled(recycledSystemDoc());
        doThrow(new BizException("删除向量失败，文档未删除，请稍后重试"))
                .when(documentService).purge(DOC_ID);

        ResultJson<String> result = batchService().purgeRecycle(KB_ID);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMsg()).contains("1 个删除失败", "删除向量失败");
        assertThat(result.getMsg()).doesNotContain("无权限");
    }
}
