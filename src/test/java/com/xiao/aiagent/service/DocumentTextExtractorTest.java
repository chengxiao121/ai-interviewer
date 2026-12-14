package com.xiao.aiagent.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.codec.multipart.FilePart;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * DocumentTextExtractor 单测：扩展名白名单、纯文本直读、空文件拒绝。
 * 不启 Spring 上下文；FilePart 用 Mockito mock，content() 返回内存 DataBuffer。
 * PDF/DOCX 的真实 Tika 解析属外部库链路，靠端到端手工验证（放一个真实文件走接口）。
 */
@DisplayName("DocumentTextExtractor：多格式文档→纯文本")
class DocumentTextExtractorTest {

    private final DocumentTextExtractor extractor = new DocumentTextExtractor();

    /** 构造一个 mock FilePart：文件名 + 字节内容 */
    private FilePart part(String fileName, byte[] bytes) {
        FilePart part = Mockito.mock(FilePart.class);
        DataBuffer buffer = new DefaultDataBufferFactory().wrap(bytes);
        when(part.filename()).thenReturn(fileName);
        when(part.content()).thenReturn(Flux.just(buffer));
        return part;
    }

    @Nested
    @DisplayName("纯文本直读（txt/md/markdown）")
    class 纯文本 {

        @Test
        @DisplayName("txt：UTF-8 内容原样读出")
        void txt直读() {
            String text = "张三\n10 年 Java 经验\n熟悉 Spring Boot";
            String result = extractor.extract(part("resume.txt", text.getBytes(StandardCharsets.UTF_8))).block();
            assertEquals(text, result);
        }

        @Test
        @DisplayName("md：带 markdown 标记的文本原样读出（不经 Tika 改写）")
        void md直读() {
            String text = "## 考点\n【考点】什么是 Callable\n【参考答案】可返回结果的线程任务";
            String result = extractor.extract(part("bank.md", text.getBytes(StandardCharsets.UTF_8))).block();
            assertEquals(text, result);
        }
    }

    @Nested
    @DisplayName("校验与失败语义")
    class 校验 {

        @Test
        @DisplayName("扩展名不在白名单（.exe）→ IllegalArgumentException，消息含格式说明")
        void 非法扩展名() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> extractor.extract(part("virus.exe", "MZ".getBytes())).block());
            assertTrue(e.getMessage().contains("仅支持 PDF/DOC/DOCX/TXT/MD"));
        }

        @Test
        @DisplayName("无扩展名 → 拒绝")
        void 无扩展名() {
            assertThrows(IllegalArgumentException.class,
                    () -> extractor.extract(part("README", "content".getBytes())).block());
        }

        @Test
        @DisplayName("空文件（0 字节）→ IllegalArgumentException，消息含文件名")
        void 空文件() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> extractor.extract(part("empty.txt", new byte[0])).block());
            assertTrue(e.getMessage().contains("empty.txt"));
        }
    }
}
