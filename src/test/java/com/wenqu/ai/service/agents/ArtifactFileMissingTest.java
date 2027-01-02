package com.wenqu.ai.service.agents;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;

/**
 * 产物文件缺失的识别口径：列表标 fileMissing（前端据此不发缩略/预览请求），
 * 文本内容接口回 404（前端据此记住缺失、不再重复请求）。
 */
class ArtifactFileMissingTest {

    @TempDir
    Path dir;

    private ArtifactFileStore store() {
        AppProperties props = new AppProperties();
        props.getImages().setDir(dir.toString());
        return new ArtifactFileStore(props);
    }

    private ArtifactViewMapper mapper() {
        ImageUrlSigner signer = mock(ImageUrlSigner.class);
        when(signer.signUrl(anyString())).thenAnswer(inv -> inv.getArgument(0) + "?expire=1&sig=x");
        ConfigService config = mock(ConfigService.class);
        when(config.getInt(anyString(), anyInt())).thenReturn(30);
        return new ArtifactViewMapper(signer, config, store());
    }

    private Artifact row() {
        Artifact row = new Artifact();
        row.setId("a1");
        row.setUid("u1");
        row.setFilename("index.md");
        row.setExt("md");
        row.setSize(12);
        row.setObjectKey("artifacts/u1/202601/a1_index.md");
        row.setCreateTime(LocalDateTime.now());
        return row;
    }

    @Test
    @DisplayName("列表行：磁盘上没有文件时标 fileMissing，文件在盘上则为 false")
    void listRowMarksMissingFile() throws Exception {
        ArtifactViewMapper mapper = mapper();
        Artifact row = row();
        assertThat(mapper.toDto(row, 30).fileMissing()).isTrue();

        Path file = dir.resolve(row.getObjectKey());
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<html></html>");
        assertThat(mapper.toDto(row, 30).fileMissing()).isFalse();
    }

    @Test
    @DisplayName("读文本原文：文件已被清理回 404（BizException），前端据此记住缺失")
    void readContentReturns404WhenFileCleaned() {
        ArtifactRepository repo = mock(ArtifactRepository.class);
        when(repo.selectById("a1")).thenReturn(row());
        ArtifactService svc = new ArtifactService(store(), mapper(), mock(ArtifactWriter.class),
                repo, mock(ImageUrlSigner.class));

        assertThatThrownBy(() -> svc.readContent("u1", "a1"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException biz = (BizException) e;
                    assertThat(biz.getCode()).isEqualTo(404);
                    assertThat(biz.getMessage()).contains("已被清理");
                });
    }
}
