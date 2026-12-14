package com.xiao.aiagent.controller;

import com.xiao.aiagent.agent.AgentRouter;
import com.xiao.aiagent.dto.ChatRequest;
import com.xiao.aiagent.entity.InterviewSession;
import com.xiao.aiagent.entity.KnowledgeBase;
import com.xiao.aiagent.repository.InterviewSessionRepository;
import com.xiao.aiagent.repository.KnowledgeBaseRepository;
import com.xiao.aiagent.service.InterviewPlanService;
import com.xiao.aiagent.service.MaterialProfileProjectionService;
import com.xiao.aiagent.service.QuestionGenerationService;
import com.xiao.aiagent.service.MaterialStoreService;
import com.xiao.aiagent.service.PaperComposeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import com.xiao.aiagent.entity.QuestionBankItem;

/**
 * 入场即开面（2026-12-14）：点「开始面试」一次性完成绑定 + 画像投影 + 计划生成 + 首题流式输出。
 *
 * 为什么独立 Controller 而非塞进 AssistantController：
 *   begin 只处理【全新会话入场】，没有 chat 的"已绑定会话续聊"分支，逻辑更简单；
 *   独立出来不动 chat 的构造签名（单测锁定 5 参数），零回归风险。
 *   两者共用同包的 normalizeMode / normalizeCandidateName（包私有 static）保持口径一致。
 *
 * 与旧 /prepare 预热的关系：本接口取代预热——画像在【上传时】已按资料分析好（上传即分析），
 *   begin 只做投影（画像复制到会话）+ 计划生成，首轮不再干等分析官。
 *   分析还没跑完（异步）时投影为空 → chatWithMaterials 内部流水线按 sessionId 查不到画像
 *   会现场分析兜底，功能不依赖上传即分析的时序。
 */
@RequestMapping("/api/assistant")
@RestController
public class BeginController {

    private static final Logger log = LoggerFactory.getLogger(BeginController.class);

    /** 首题开场句：资料模式（面试官据此结合画像/计划出题） */
    private static final String MATERIAL_OPENING = "请根据我的简历和岗位开始面试我。";
    /** 首题开场句：知识库模式（按卷出第一题） */
    private static final String KNOWLEDGE_OPENING = "开始答题，请出第一题。";

    private final AgentRouter agentRouter;
    private final MaterialStoreService materialStoreService;
    private final InterviewSessionRepository interviewSessionRepository;
    private final PaperComposeService paperComposeService;
    private final MaterialProfileProjectionService projectionService;
    private final InterviewPlanService interviewPlanService;
    private final QuestionGenerationService questionGenerationService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    public BeginController(AgentRouter agentRouter,
                           MaterialStoreService materialStoreService,
                           InterviewSessionRepository interviewSessionRepository,
                           PaperComposeService paperComposeService,
                           MaterialProfileProjectionService projectionService,
                           InterviewPlanService interviewPlanService,
                           QuestionGenerationService questionGenerationService,
                           KnowledgeBaseRepository knowledgeBaseRepository) {
        this.agentRouter = agentRouter;
        this.materialStoreService = materialStoreService;
        this.interviewSessionRepository = interviewSessionRepository;
        this.paperComposeService = paperComposeService;
        this.projectionService = projectionService;
        this.interviewPlanService = interviewPlanService;
        this.questionGenerationService = questionGenerationService;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
    }

    /**
     * 入场即开面（SSE 流式）：一个请求完成绑定 + 投影 + 计划 + 首题。
     * 请求体复用 ChatRequest（userMessage 忽略——首题开场句由服务端固定，避免前端传松散内容）。
     */
    @PostMapping(value = "/begin", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> begin(@RequestBody ChatRequest request) {
        String sessionId = request.sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw badRequest("缺少 sessionId");
        }
        // 已绑定会话：begin 只服务全新入场，已有绑定应走 /chat 续聊
        if (interviewSessionRepository.findBySessionId(sessionId).isPresent()) {
            throw badRequest("本场面试已开始，请继续对话或新建面试");
        }

        String candidateId = AssistantController.normalizeCandidateName(request.candidateName());
        String mode = AssistantController.normalizeMode(request.mode());

        if (InterviewSession.MODE_KNOWLEDGE.equals(mode)) {
            Long kbId = request.kbId();
            if (kbId == null) {
                throw badRequest("知识库面试必须选择一个知识库（kbId）");
            }
            KnowledgeBase kb = knowledgeBaseRepository.findById(kbId)
                    .orElseThrow(() -> badRequest("知识库不存在或已删除：id=" + kbId));
            // 先组卷后绑定：组卷失败不留半截会话
            if ("VECTOR".equals(kb.getSourceType())) {
                // 知识文档：按文档现场生成题（不落库）→ 组成卷子快照。每次新开面试重新生成、天然随机。
                // 生成失败（网络/解析/无片段）→ 400 明确提示，调用方可重试。
                int count = request.questionCount() == null || request.questionCount() <= 0
                        ? PaperComposeService.DEFAULT_QUESTION_COUNT : request.questionCount();
                List<QuestionBankItem> generated;
                try {
                    generated = questionGenerationService.generateForInterview(kbId, count);
                } catch (IllegalArgumentException e) {
                    throw badRequest(e.getMessage());
                } catch (IllegalStateException e) {
                    throw badRequest(e.getMessage());
                }
                paperComposeService.composeGenerated(kbId, kb.getName(), generated, sessionId, candidateId);
                log.info("begin 入场（知识文档·现场生成）：sessionId={}, kbId={}, 题数={}", sessionId, kbId, generated.size());
            } else {
                // 题目清单：从题目表随机抽题（原路径不变）
                paperComposeService.compose(kbId, request.questionCount(), sessionId, candidateId);
                log.info("begin 入场（题目清单）：sessionId={}, kbId={}", sessionId, kbId);
            }
            interviewSessionRepository.save(InterviewSession.knowledgeSession(sessionId, candidateId, kbId));
            log.info("begin 入场（知识库）：sessionId={}, candidateId={}, kbId={}", sessionId, candidateId, kbId);
            return agentRouter.chatForKnowledge(KNOWLEDGE_OPENING, sessionId, candidateId);
        }

        // 资料模式：校验资料 → 落绑定 → 投影画像 → 生成计划 → 首题
        List<String> materialIds = request.materialIds();
        if (materialIds == null || materialIds.isEmpty()) {
            throw badRequest("请先完成面试入场：填写候选人姓名，并选择/上传一份简历");
        }
        if (materialIds.stream().noneMatch(id -> id.startsWith("RESUME-"))) {
            throw badRequest("面试必须基于简历：请选择历史简历或上传新的简历（JD 可选）");
        }
        try {
            materialStoreService.loadAsTexts(materialIds);
        } catch (IllegalArgumentException e) {
            throw badRequest(e.getMessage());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "资料读取失败：" + e.getMessage());
        }

        interviewSessionRepository.save(new InterviewSession(sessionId, candidateId, materialIds));
        // 画像投影（资料级 → 会话级），让面试官/计划能按 sessionId 读到上传时分析好的画像
        projectionService.projectToSession(materialIds, sessionId);
        // 生成计划（ensurePlan 幂等；有 JD 画像时以它为据）
        interviewPlanService.ensurePlan(MATERIAL_OPENING, sessionId, candidateId);
        log.info("begin 入场（资料）：sessionId={}, candidateId={}, materials={}", sessionId, candidateId, materialIds);
        return agentRouter.chatWithMaterials(MATERIAL_OPENING, materialIds, sessionId, candidateId);
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
