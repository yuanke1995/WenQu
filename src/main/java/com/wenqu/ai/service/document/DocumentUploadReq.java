package com.wenqu.ai.service.document;

import com.wenqu.ai.parser.DocumentParser;
import org.springframework.web.multipart.MultipartFile;

/** 文档上传/写入请求包：文件、元信息与解析落地参数（contentSha 为空时现算）。 */
record DocumentUploadReq(MultipartFile file, String fileName, String ext, String description,
                         DocumentParser parser, String targetKbId, String visionRef, String contentSha) {
    DocumentUploadReq(MultipartFile file, String fileName, String ext, String description,
                      DocumentParser parser, String targetKbId, String visionRef) {
        this(file, fileName, ext, description, parser, targetKbId, visionRef, null);
    }
}
