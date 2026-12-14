package com.xiao.aiagent.service;

import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * 文档文本抽取（多格式上传）——「二进制文档 → 纯文本」的唯一归口。
 *
 * 为什么单独抽一层：简历/JD（MaterialStoreService）与题库（QuestionBankService）
 * 两个上传入口都要支持 PDF/DOC/DOCX，解析逻辑放一处，Controller 只管 HTTP 外壳。
 *
 * 格式策略：
 *   - TXT/MD/MARKDOWN：按 UTF-8 直读（与前端 file.text() 原行为一致，不经 Tika 猜编码）；
 *   - PDF/DOC/DOCX：Tika 自动探测解析（内部按内容识别，不盲信扩展名）。
 *
 * 失败语义（与项目「不静默降级」一致）：
 *   - 扩展名不在白名单 → IllegalArgumentException（→400）；
 *   - 解析后无文字（扫描件/图片型 PDF）→ IllegalArgumentException 明确提示转文字版，不上 OCR；
 *   - Tika 解析异常 → 包装成 IllegalArgumentException（→400，属用户文件问题，非系统故障）。
 *
 * 响应式处理：FilePart 是流式 DataBuffer，join 成单个 buffer 后读字节；
 * 因为 multipart 上限已设 10MB，join 的内存占用有界，读后 release 防泄漏。
 */
@Service
public class DocumentTextExtractor {

    private static final Logger log = LoggerFactory.getLogger(DocumentTextExtractor.class);

    /** 支持的全部扩展名（两个入口的前端白名单与此保持一致） */
    public static final Set<String> ALLOWED_EXT = Set.of("txt", "md", "markdown", "pdf", "doc", "docx");
    /** 纯文本扩展名：直读不经 Tika */
    private static final Set<String> PLAIN_EXT = Set.of("txt", "md", "markdown");

    /** Tika 实例线程安全，复用避免每次建解析器的开销；取消默认 10 万字符上限，截断交给 Service 层 */
    private static final Tika TIKA = createTika();

    private static Tika createTika() {
        Tika tika = new Tika();
        tika.setMaxStringLength(-1);
        return tika;
    }

    /**
     * 从 multipart 文件部分抽取纯文本。
     *
     * @param part 前端 FormData 里的文件部分
     * @return 纯文本（Mono，失败时 Mono.error(IllegalArgumentException) → 全局归 400）
     */
    public Mono<String> extract(FilePart part) {
        String fileName = part.filename() == null ? "" : part.filename();
        String ext = extension(fileName);
        if (!ALLOWED_EXT.contains(ext)) {
            return Mono.error(new IllegalArgumentException(
                    "仅支持 PDF/DOC/DOCX/TXT/MD 格式，收到：" + fileName));
        }
        return DataBufferUtils.join(part.content())
                .map(dataBuffer -> {
                    try {
                        byte[] bytes = new byte[dataBuffer.readableByteCount()];
                        dataBuffer.read(bytes);
                        return parse(bytes, fileName, ext);
                    } finally {
                        DataBufferUtils.release(dataBuffer);
                    }
                });
    }

    /** 字节 → 纯文本：纯文本直读 UTF-8，二进制交 Tika 探测解析 */
    private String parse(byte[] bytes, String fileName, String ext) {
        if (bytes.length == 0) {
            throw new IllegalArgumentException("文件内容为空：" + fileName);
        }
        if (PLAIN_EXT.contains(ext)) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            Metadata metadata = new Metadata();
            // 给 Tika 一个文件名提示（DOC/DOCX 同属 OLE/OOXML，扩展名帮助区分）
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);
            String text = TIKA.parseToString(in, metadata);
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException(
                        "未能从文档中读取到文字，可能是扫描件或图片型 PDF，请转为文字版后重试：" + fileName);
            }
            log.info("文档文本抽取完成：file={}, ext={}, chars={}", fileName, ext, text.length());
            return text;
        } catch (IOException | TikaException e) {
            // 用户文件损坏/格式异常 → 400（不是系统故障，用 IllegalArgumentException 走既有 handler）
            throw new IllegalArgumentException("文档解析失败（" + fileName + "）：" + e.getMessage(), e);
        }
    }

    private static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
