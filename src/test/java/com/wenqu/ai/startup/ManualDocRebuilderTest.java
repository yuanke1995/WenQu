package com.wenqu.ai.startup;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.parser.TextParser;
import com.wenqu.ai.service.document.DocumentService;

/**
 * 官方手册重建旧篇目走彻底清除，不把系统拥有的篇目送进无人可清的回收站。
 */
class ManualDocRebuilderTest {

    @Test
    void oldManualIsPurgedInsteadOfSoftDeleted() {
        DocumentService documentService = mock(DocumentService.class);
        AiDocument old = new AiDocument();
        old.setId("manual-old");
        doThrow(new RuntimeException("stop after purge")).when(documentService).purge("manual-old");
        ManualDocRebuilder rebuilder = new ManualDocRebuilder(documentService,
                mock(AiDocumentMapper.class), mock(KnowledgeMapper.class), mock(TextParser.class));
        ManualSeedService.ManualFile file =
                new ManualSeedService.ManualFile("01-产品简介.md", new byte[]{1}, "hash");

        boolean rebuilt = rebuilder.rebuildDoc(new KnowledgeBase(), file, old);

        assertThat(rebuilt).isFalse();
        verify(documentService).purge("manual-old");
        verify(documentService, never()).delete(anyString());
    }
}
