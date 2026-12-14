package com.xiao.aiagent.controller;

import com.xiao.aiagent.dto.CreateKnowledgeBaseResult;
import com.xiao.aiagent.dto.EnableDraftsRequest;
import com.xiao.aiagent.dto.GeneratedQuestionDto;
import com.xiao.aiagent.dto.KnowledgeBaseDto;
import com.xiao.aiagent.dto.QuestionPreviewDto;
import com.xiao.aiagent.service.DocumentTextExtractor;
import com.xiao.aiagent.service.QuestionBankService;
import org.springframework.http.MediaType;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 知识库管理接口（阶段 12 新增）——「上传入库」路径的 HTTP 面。
 *
 * 双上传通道（多格式支持后）：
 *   - txt/md：纯文本体 POST（前端 file.text() 读出）；
 *   - PDF/DOC/DOCX：multipart/form-data + @RequestPart FilePart（WebFlux 原生），
 *     交 DocumentTextExtractor 抽文本。
 * 两者都委托 QuestionBankService.create，业务校验（重名/0题/格式）只写一份。
 *
 * 与旧 /api/knowledge（向量同步）的关系：并存至阶段 7，届时随整条向量链路一起删除；
 * 新前端只用本接口，旧的"同步目录"按钮在阶段 6 前端改造时移除。
 *
 * 业务校验（重名 / 解析 0 题 / 格式）在 QuestionBankService 抛 IllegalArgumentException
 * → GlobalExceptionHandler 归口 400 中文提示，Controller 不再包一层。
 */
@RestController
@RequestMapping("/api/knowledge-bases")
public class KnowledgeBaseAdminController {

    private final QuestionBankService questionBankService;
    private final DocumentTextExtractor documentTextExtractor;

    public KnowledgeBaseAdminController(QuestionBankService questionBankService,
                                        DocumentTextExtractor documentTextExtractor) {
        this.questionBankService = questionBankService;
        this.documentTextExtractor = documentTextExtractor;
    }

    /**
     * 新建知识库（上传题库文档）：解析「【考点】+【参考答案】」切题落库，原文不保存。
     *
     * @param name        知识库名（必填，唯一）
     * @param description 描述（可选）
     * @param fileName    原始文件名（可选，扩展名校验 txt/md + 溯源展示）
     * @param content     文档全文（body，UTF-8）
     * @return 建库信息 + 解析统计（parsedCount/skippedCount 供前端提示"跳过了几道"）
     */
    @PostMapping(consumes = MediaType.TEXT_PLAIN_VALUE)
    public CreateKnowledgeBaseResult create(@RequestParam("name") String name,
                                            @RequestParam(value = "description", required = false) String description,
                                            @RequestParam(value = "fileName", required = false) String fileName,
                                            @RequestParam(value = "sourceType", required = false) String sourceType,
                                            @RequestBody String content) {
        return questionBankService.create(name, description, fileName, content, sourceType);
    }

    /**
     * 新建知识库（PDF/DOC/DOCX 题库文档）：multipart 文件 → Tika 抽文本 → 复用同一套建库校验。
     * 元信息（name/description/sourceType）走 query 参数，文件名取 part 自带文件名。
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<CreateKnowledgeBaseResult> createMultipart(
            @RequestParam("name") String name,
            @RequestParam(value = "description", required = false) String description,
            @RequestParam(value = "sourceType", required = false) String sourceType,
            @RequestPart("file") FilePart file) {
        return documentTextExtractor.extract(file)
                .map(text -> questionBankService.create(name, description, file.filename(), text, sourceType));
    }

    /** 知识库列表（含题目数与分类分布，按创建时间倒序）——入场选择器与管理页共用 */
    @GetMapping
    public List<KnowledgeBaseDto> list() {
        return questionBankService.list();
    }

    /** 题目预览（前 limit 道按原序，默认 20）——上传后自查解析质量 */
    @GetMapping("/{id}/questions")
    public List<QuestionPreviewDto> previewQuestions(@PathVariable Long id,
                                                     @RequestParam(value = "limit", required = false) Integer limit) {
        return questionBankService.previewQuestions(id, limit);
    }

    /** 草稿题列表（LLM 生成路径）：供用户逐条预览决定启用 */
    @GetMapping("/{id}/drafts")
    public List<GeneratedQuestionDto> listDrafts(@PathVariable Long id) {
        return questionBankService.listDrafts(id);
    }

    /** 启用草稿题（ids 为空 = 全启用）：返回启用数量 */
    @PostMapping("/{id}/drafts/enable")
    public int enableDrafts(@PathVariable Long id, @RequestBody(required = false) EnableDraftsRequest body) {
        return questionBankService.enableDrafts(id, body == null ? null : body.ids());
    }

    /** 丢弃草稿题（ids 为空 = 全丢弃）：返回丢弃数量 */
    @PostMapping("/{id}/drafts/discard")
    public int discardDrafts(@PathVariable Long id, @RequestBody(required = false) EnableDraftsRequest body) {
        return questionBankService.deleteDrafts(id, body == null ? null : body.ids());
    }

    /** 删除知识库（连带删题 + 向量块；历史会话不受影响，卡片库名降级为空） */
    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) {
        questionBankService.delete(id);
    }
}
