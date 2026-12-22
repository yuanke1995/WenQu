package com.wenqu.ai.startup;

import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.agents.DynamicEmbeddingModel;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.parser.TextParser;
import com.wenqu.ai.util.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 启动期官方内置库空壳补建：只建库行、不调向量模型（新部署也能看到官方手册入口）。
 */
class ManualKbShellSeedTest {

    private final KnowledgeBaseMapper kbMapper = mock(KnowledgeBaseMapper.class);
    private final ModelRegistryService modelRegistryService = mock(ModelRegistryService.class);
    private final DynamicEmbeddingModel dynamicEmbeddingModel = mock(DynamicEmbeddingModel.class);

    private ManualSeedService service() {
        return new ManualSeedService(kbMapper, mock(AiDocumentMapper.class),
                mock(KnowledgeMapper.class), mock(DocumentService.class),
                mock(TextParser.class), modelRegistryService, dynamicEmbeddingModel);
    }

    @AfterEach
    void cleanThread() {
        TenantContext.clear();
    }

    @Test
    void createsEmptyOfficialShellWithoutCallingEmbeddingModel() {
        when(kbMapper.selectOne(any())).thenReturn(null);

        service().ensureBuiltinKbShell();

        ArgumentCaptor<KnowledgeBase> captor = ArgumentCaptor.forClass(KnowledgeBase.class);
        verify(kbMapper).insert(captor.capture());
        KnowledgeBase kb = captor.getValue();
        assertThat(kb.getName()).isEqualTo(ManualSeedService.MANUAL_KB_NAME);
        assertThat(kb.getBuiltin()).isEqualTo(1);
        assertThat(kb.getCreatedBy()).isEqualTo("system");
        assertThat(kb.getEmbeddingRef()).as("空壳不绑定向量模型").isNull();
        assertThat(TenantContext.inPlatformView()).isFalse();
        verifyNoInteractions(modelRegistryService, dynamicEmbeddingModel);
    }

    @Test
    void skipsWhenOfficialKbAlreadyExists() {
        when(kbMapper.selectOne(any())).thenReturn(new KnowledgeBase());

        service().ensureBuiltinKbShell();

        verify(kbMapper, never()).insert(any(KnowledgeBase.class));
        verifyNoInteractions(modelRegistryService, dynamicEmbeddingModel);
    }
}
