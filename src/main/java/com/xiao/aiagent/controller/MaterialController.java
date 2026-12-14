package com.xiao.aiagent.controller;

import com.xiao.aiagent.dto.MaterialMeta;
import com.xiao.aiagent.dto.UploadResult;
import com.xiao.aiagent.entity.InterviewSession;
import com.xiao.aiagent.repository.InterviewSessionRepository;
import com.xiao.aiagent.repository.MaterialProfileRepository;
import com.xiao.aiagent.service.DocumentTextExtractor;
import com.xiao.aiagent.service.MaterialAnalysisService;
import com.xiao.aiagent.service.MaterialStoreService;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 上传资料接口（阶段 7 新增）——JD/简历上传直通路径的 HTTP 面。
 *
 * 为什么独立于 /assistant/chat：上传是"用户点按钮选文件"的确定性动作，
 * 类型与文本在落盘时就已锁定；聊天请求只带 materialIds 引用，
 * 资料全文不进聊天消息——这是上传相对粘贴的核心收益（不污染会话记忆窗口）。
 *
 * 双上传通道（多格式支持后）：
 *   - txt/md：纯文本体 straight POST（前端 file.text() 读出），零解析成本；
 *   - PDF/DOC/DOCX：multipart/form-data + @RequestPart FilePart（WebFlux 原生，
 *     非 Spring MVC 的 MultipartFile），交 DocumentTextExtractor 抽成纯文本。
 * 两者最终都调 MaterialStoreService.save，类型推断/去重/截断等业务校验只有一份。
 *
 * 与知识库同步的关系：两者都是"资料进系统"，但知识库进向量库（出题检索用），
 * 上传资料进本地文件存储（分析官画像用），互不相干。
 */
@RequestMapping("/api/materials")
@RestController
public class MaterialController {

    private final MaterialStoreService materialStoreService;
    private final DocumentTextExtractor documentTextExtractor;
    private final MaterialAnalysisService materialAnalysisService;
    private final InterviewSessionRepository interviewSessionRepository;
    private final MaterialProfileRepository materialProfileRepository;

    public MaterialController(MaterialStoreService materialStoreService,
                              DocumentTextExtractor documentTextExtractor,
                              MaterialAnalysisService materialAnalysisService,
                              InterviewSessionRepository interviewSessionRepository,
                              MaterialProfileRepository materialProfileRepository) {
        this.materialStoreService = materialStoreService;
        this.documentTextExtractor = documentTextExtractor;
        this.materialAnalysisService = materialAnalysisService;
        this.interviewSessionRepository = interviewSessionRepository;
        this.materialProfileRepository = materialProfileRepository;
    }

    /**
     * 上传一份 JD/简历文本资料（txt/md 内容直传 body）。
     *
     * @param content 资料文本（body，UTF-8）
     * @param type    资料类型 JD / RESUME（可选；缺省按文件名推断，推断不出报 400）
     * @param name    原始文件名（可选，仅追溯与类型推断用）
     * @return {materialId, type, fileName, charCount, duplicated}——materialId 供聊天请求引用
     */
    @PostMapping(value = "/upload", consumes = MediaType.TEXT_PLAIN_VALUE)
    public UploadResult upload(@RequestParam(value = "type", required = false) String type,
                                                    @RequestParam(value = "name", required = false) String name,
                                                    @RequestBody String content) {
        UploadResult result = materialStoreService.save(content, type, name);
        materialAnalysisService.analyzeAsync(result.materialId());
        return result;
    }

    /**
     * 上传 PDF/DOC/DOCX 资料：multipart 文件 → Tika 抽文本 → 复用同一套存储校验。
     *
     * @param file 文件部分（前端 FormData 的 "file" 字段，原始文件名随 part 携带）
     * @param type 资料类型 JD / RESUME（可选；缺省由文件名推断）
     * @return 同纯文本通道的 UploadResult
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<UploadResult> uploadMultipart(@RequestPart("file") FilePart file,
                                              @RequestParam(value = "type", required = false) String type) {
        return documentTextExtractor.extract(file)
                .map(text -> materialStoreService.save(text, type, file.filename()))
                .doOnNext(result -> materialAnalysisService.analyzeAsync(result.materialId()));
    }

    /**
     * 历史简历列表（阶段 8 新增）——入场页"继续之前的简历"选项的数据源，
     * 按上传时间倒序。JD 不提供列表：JD 在入场时只走上传（弱依赖，不常复用）。
     */
    @GetMapping("/resumes")
    public List<MaterialMeta> listResumes() {
        return materialStoreService.listResumes();
    }

    /**
     * 删除一份简历（阶段 8 简历库页）：先做引用检查——被任何历史会话绑定则拒绝，
     * 避免删掉文件后旧会话继续面试时 loadAsTexts 报 500。
     * 通过后删除文件与按资料归属的画像（下次重传会重新分析）。
     */
    @DeleteMapping("/{materialId}")
    public void delete(@PathVariable String materialId) {
        for (InterviewSession session : interviewSessionRepository.findAll()) {
            if (session.materialIds().contains(materialId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该简历已被面试会话使用，无法删除（删除会导致历史会话无法读取资料）");
            }
        }
        materialStoreService.delete(materialId);
        // 按资料归属的画像随资料删除；投影到会话的副本不动（历史报告仍可读）
        materialProfileRepository.findByMaterialIdOrderByCreatedAtAsc(materialId)
                .forEach(materialProfileRepository::delete);
    }

}
