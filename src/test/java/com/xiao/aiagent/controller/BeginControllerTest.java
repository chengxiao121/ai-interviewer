package com.xiao.aiagent.controller;

import com.xiao.aiagent.agent.AgentRouter;
import com.xiao.aiagent.dto.ChatRequest;
import com.xiao.aiagent.entity.InterviewSession;
import com.xiao.aiagent.entity.KnowledgeBase;
import com.xiao.aiagent.repository.InterviewSessionRepository;
import com.xiao.aiagent.repository.KnowledgeBaseRepository;
import com.xiao.aiagent.service.InterviewPlanService;
import com.xiao.aiagent.service.MaterialProfileProjectionService;
import com.xiao.aiagent.service.MaterialStoreService;
import com.xiao.aiagent.service.PaperComposeService;
import com.xiao.aiagent.service.QuestionGenerationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BeginController 入场即开面单测。
 * 锁定四条契约：
 *   1. 已绑定会话 → 400（begin 只服务全新入场）；
 *   2. 知识库模式：缺 kbId → 400；正常 → 先组卷后绑定 + 直连面试官首题；
 *   3. 资料模式：缺简历 → 400；正常 → 绑定 + 画像投影 + 计划生成 + 首题；
 *   4. 校验顺序：资料读取失败 → 不落绑定（无半截会话）。
 */
@DisplayName("BeginController：入场即开面")
class BeginControllerTest {

    private static final String SESSION_ID = "s1";

    private AgentRouter agentRouter;
    private MaterialStoreService materialStoreService;
    private InterviewSessionRepository sessionRepository;
    private PaperComposeService paperComposeService;
    private MaterialProfileProjectionService projectionService;
    private InterviewPlanService planService;
    private QuestionGenerationService questionGenerationService;
    private KnowledgeBaseRepository kbRepository;
    private BeginController controller;

    @BeforeEach
    void setUp() {
        agentRouter = Mockito.mock(AgentRouter.class);
        materialStoreService = Mockito.mock(MaterialStoreService.class);
        sessionRepository = Mockito.mock(InterviewSessionRepository.class);
        paperComposeService = Mockito.mock(PaperComposeService.class);
        projectionService = Mockito.mock(MaterialProfileProjectionService.class);
        planService = Mockito.mock(InterviewPlanService.class);
        questionGenerationService = Mockito.mock(QuestionGenerationService.class);
        kbRepository = Mockito.mock(KnowledgeBaseRepository.class);
        controller = new BeginController(agentRouter, materialStoreService, sessionRepository,
                paperComposeService, projectionService, planService, questionGenerationService, kbRepository);

        // 默认题库是 PARSED（题目清单）→ 走原抽题路径；VECTOR 分支单独测
        KnowledgeBase parsedKb = new KnowledgeBase("Java题库", "", 20, "java.txt", "md5", java.time.LocalDateTime.now());
        parsedKb.setId(9L);
        when(kbRepository.findById(9L)).thenReturn(Optional.of(parsedKb));
        when(sessionRepository.findBySessionId(SESSION_ID)).thenReturn(Optional.empty());
        when(sessionRepository.save(any(InterviewSession.class))).thenAnswer(inv -> inv.getArgument(0));
        when(agentRouter.chatForKnowledge(anyString(), anyString(), anyString())).thenReturn(Flux.just("ok"));
        when(agentRouter.chatWithMaterials(anyString(), anyList(), anyString(), anyString()))
                .thenReturn(Flux.just("ok"));
    }

    private static ResponseStatusException badRequestOf(Runnable call) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, call::run);
        assertEquals(400, e.getStatusCode().value());
        return e;
    }

    @Nested
    @DisplayName("入场前置校验")
    class 前置校验 {
        @Test
        @DisplayName("已绑定会话 → 400，不重复绑定不出题")
        void 已绑定拒绝() {
            when(sessionRepository.findBySessionId(SESSION_ID))
                    .thenReturn(Optional.of(new InterviewSession(SESSION_ID, "张三", List.of("RESUME-1"))));
            ChatRequest request = new ChatRequest("", SESSION_ID, "张三", List.of("RESUME-1"), null, null, null);

            ResponseStatusException e = badRequestOf(() -> controller.begin(request));

            assertTrue(e.getReason().contains("已开始"));
            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("缺 sessionId → 400")
        void 缺sessionId() {
            ChatRequest request = new ChatRequest("", "", "张三", List.of("RESUME-1"), null, null, null);
            badRequestOf(() -> controller.begin(request));
        }
    }

    @Nested
    @DisplayName("知识库模式入场")
    class 知识库入场 {
        @Test
        @DisplayName("缺 kbId → 400，不组卷不绑定")
        void 缺kbId() {
            ChatRequest request = new ChatRequest("", SESSION_ID, "张三", null, "KNOWLEDGE", null, 20);
            badRequestOf(() -> controller.begin(request));
            verify(paperComposeService, never()).compose(anyLong(), any(), anyString(), anyString());
        }

        @Test
        @DisplayName("正常 → 先组卷后绑定，直连面试官首题，不投影不生成计划")
        void 正常入场() {
            ChatRequest request = new ChatRequest("忽略", SESSION_ID, "张三", null, "KNOWLEDGE", 9L, 20);

            controller.begin(request);

            var inOrder = Mockito.inOrder(paperComposeService, sessionRepository);
            inOrder.verify(paperComposeService).compose(9L, 20, SESSION_ID, "张三");
            ArgumentCaptor<InterviewSession> captor = ArgumentCaptor.forClass(InterviewSession.class);
            inOrder.verify(sessionRepository).save(captor.capture());
            assertEquals(InterviewSession.MODE_KNOWLEDGE, captor.getValue().getMode());
            verify(agentRouter).chatForKnowledge(anyString(), eq(SESSION_ID), eq("张三"));
            verify(projectionService, never()).projectToSession(anyList(), anyString());
            verify(planService, never()).ensurePlan(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("知识文档（VECTOR）→ 现场生成题 + composeGenerated，不碰题目表抽题")
        void 知识文档现场生成() {
            KnowledgeBase vectorKb = new KnowledgeBase("Agent讲义", "", 0, "a.txt", "md5", java.time.LocalDateTime.now());
            vectorKb.setId(11L);
            vectorKb.setSourceType("VECTOR");
            when(kbRepository.findById(11L)).thenReturn(Optional.of(vectorKb));
            List<com.xiao.aiagent.entity.QuestionBankItem> generated = List.of(
                    new com.xiao.aiagent.entity.QuestionBankItem(11L, 1, "题1", "答1", "分类", "ACTIVE", java.time.LocalDateTime.now()));
            when(questionGenerationService.generateForInterview(11L, 5)).thenReturn(generated);
            ChatRequest request = new ChatRequest("忽略", SESSION_ID, "张三", null, "KNOWLEDGE", 11L, 5);

            controller.begin(request);

            verify(questionGenerationService).generateForInterview(11L, 5);
            verify(paperComposeService).composeGenerated(eq(11L), eq("Agent讲义"), eq(generated), eq(SESSION_ID), eq("张三"));
            verify(paperComposeService, never()).compose(anyLong(), any(), anyString(), anyString());
        }

        @Test
        @DisplayName("知识文档生成失败 → 400 中文提示，不落绑定")
        void 知识文档生成失败() {
            KnowledgeBase vectorKb = new KnowledgeBase("Agent讲义", "", 0, "a.txt", "md5", java.time.LocalDateTime.now());
            vectorKb.setId(11L);
            vectorKb.setSourceType("VECTOR");
            when(kbRepository.findById(11L)).thenReturn(Optional.of(vectorKb));
            when(questionGenerationService.generateForInterview(11L, 5))
                    .thenThrow(new IllegalStateException("题目生成结果解析失败，请重试"));
            ChatRequest request = new ChatRequest("忽略", SESSION_ID, "张三", null, "KNOWLEDGE", 11L, 5);

            ResponseStatusException e = badRequestOf(() -> controller.begin(request));

            assertTrue(e.getReason().contains("解析失败"));
            verify(sessionRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("资料模式入场")
    class 资料入场 {
        @Test
        @DisplayName("缺简历（只有 JD）→ 400")
        void 缺简历() {
            ChatRequest request = new ChatRequest("", SESSION_ID, "张三", List.of("JD-1"), null, null, null);
            ResponseStatusException e = badRequestOf(() -> controller.begin(request));
            assertTrue(e.getReason().contains("必须基于简历"));
        }

        @Test
        @DisplayName("正常 → 绑定 + 投影 + 计划 + 首题，顺序正确")
        void 正常入场() {
            ChatRequest request = new ChatRequest("忽略", SESSION_ID, "张三",
                    List.of("RESUME-1", "JD-1"), null, null, null);

            controller.begin(request);

            ArgumentCaptor<InterviewSession> captor = ArgumentCaptor.forClass(InterviewSession.class);
            verify(sessionRepository).save(captor.capture());
            assertEquals(InterviewSession.MODE_MATERIAL, captor.getValue().getMode());
            assertEquals(List.of("RESUME-1", "JD-1"), captor.getValue().materialIds());
            var inOrder = Mockito.inOrder(sessionRepository, projectionService, planService, agentRouter);
            inOrder.verify(sessionRepository).save(any());
            inOrder.verify(projectionService).projectToSession(List.of("RESUME-1", "JD-1"), SESSION_ID);
            inOrder.verify(planService).ensurePlan(anyString(), eq(SESSION_ID), eq("张三"));
            inOrder.verify(agentRouter).chatWithMaterials(anyString(), anyList(), eq(SESSION_ID), eq("张三"));
        }

        @Test
        @DisplayName("资料读取失败 → 400，不落绑定（无半截会话）")
        void 资料读取失败() throws Exception {
            when(materialStoreService.loadAsTexts(List.of("RESUME-1")))
                    .thenThrow(new IllegalArgumentException("资料不存在或已被清理：RESUME-1"));
            ChatRequest request = new ChatRequest("", SESSION_ID, "张三", List.of("RESUME-1"), null, null, null);

            ResponseStatusException e = badRequestOf(() -> controller.begin(request));

            assertTrue(e.getReason().contains("资料不存在"));
            verify(sessionRepository, never()).save(any());
            verify(projectionService, never()).projectToSession(anyList(), anyString());
        }
    }
}
