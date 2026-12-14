package com.xiao.aiagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiao.aiagent.common.LlmJson;
import com.xiao.aiagent.dto.GenerateQuestionsRequest;
import com.xiao.aiagent.dto.GenerateQuestionsResult;
import com.xiao.aiagent.dto.GeneratedQuestionDto;
import com.xiao.aiagent.entity.KnowledgeBase;
import com.xiao.aiagent.entity.QuestionBankItem;
import com.xiao.aiagent.repository.KnowledgeBaseRepository;
import com.xiao.aiagent.repository.QuestionBankRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * LLM 题目生成服务（RAG 回归）——"文档片段 → 结构化题目"的生产线。
 *
 * 为什么这里用 LLM 而 QuestionParser 不用：用户拍板"上传时选模式"——
 * 题目清单自带题目边界，解析即可；知识文档是整段知识、没有题目边界，
 * 必须由模型理解内容后造题。两者分工明确，不互相替代。
 *
 * 流程：按 focus 从向量库检索片段（无 focus 用库名）→ 组 prompt → LLM 结构化输出
 * → LlmJson 提取 + Jackson 反序列化 → 落 DRAFT 题（用户确认后启用，不直接进组卷）。
 *
 * 生成是增强项：解析失败/输出残缺时不抛给前端，返回已成功部分 + 日志；
 * 完全失败才归还 0 条并提示。生成的题一律 DRAFT，坏题不会直接进面试。
 */
@Service
public class QuestionGenerationService {

    private static final Logger log = LoggerFactory.getLogger(QuestionGenerationService.class);

    private static final String GENERATOR_PROMPT = """
            你是面试出题专家。根据提供的知识文档片段，生成指定数量的面试题目。
            每道题必须包含：题干（stem）、参考答案（referenceAnswer）、分类（category）、
            难度（difficulty：EASY/MEDIUM/HARD）、关键点（keyPoints）、评分标准（scoringCriteria）、
            追问（followUps：字符串数组，可为空）。
            题目要有区分度，覆盖片段中的核心知识点，不要重复。参考答案要具体、可核对。
            只输出 JSON 数组，不要任何解释文字或代码块围栏：
            [{"stem":"…","referenceAnswer":"…","category":"…","difficulty":"MEDIUM","keyPoints":"…","scoringCriteria":"…","followUps":["…"]}]
            """;

    private static final int DEFAULT_COUNT = 5;
    private static final int MAX_COUNT = 30;
    private static final int MAX_CHUNKS = 6;
    private static final int MAX_CHUNK_LEN = 3000;

    /** LLM 输出的一道题（Jackson 反序列化目标；followUps 为数组，落库时换行拼接） */
    record GeneratedQuestion(String stem, String referenceAnswer, String category,
                             String difficulty, String keyPoints, String scoringCriteria,
                             List<String> followUps) {
    }

    private final ChatModel chatModel;
    private final ObjectMapper objectMapper;
    private final DocumentVectorService documentVectorService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final QuestionBankRepository questionBankRepository;

    public QuestionGenerationService(ChatModel chatModel, ObjectMapper objectMapper,
                                     DocumentVectorService documentVectorService,
                                     KnowledgeBaseRepository knowledgeBaseRepository,
                                     QuestionBankRepository questionBankRepository) {
        this.chatModel = chatModel;
        this.objectMapper = objectMapper;
        this.documentVectorService = documentVectorService;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.questionBankRepository = questionBankRepository;
    }

    /** 从知识文档生成题目（同步）：生成结果落 DRAFT，返回供用户预览确认 */
    @Transactional
    public GenerateQuestionsResult generate(Long kbId, GenerateQuestionsRequest request) {
        KnowledgeBase kb = knowledgeBaseRepository.findById(kbId)
                .orElseThrow(() -> new IllegalArgumentException("知识库不存在或已删除：id=" + kbId));
        if (kb.getChunkCount() == null || kb.getChunkCount() == 0) {
            throw new IllegalArgumentException("该知识库未向量化，无法基于文档生成题目");
        }

        int count = request == null || request.count() == null || request.count() <= 0
                ? DEFAULT_COUNT : Math.min(request.count(), MAX_COUNT);
        String focus = request == null || request.focus() == null || request.focus().isBlank()
                ? kb.getName() : request.focus().strip();

        List<String> chunks = documentVectorService.searchChunks(kbId, focus, MAX_CHUNKS, 0);
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("未检索到相关文档片段，请检查知识库内容或更换关注方向");
        }
        StringBuilder sb = new StringBuilder();
        for (String chunk : chunks) {
            sb.append("---\n").append(truncate(chunk, MAX_CHUNK_LEN)).append('\n');
        }

        List<Message> messages = List.of(
                new SystemMessage(GENERATOR_PROMPT),
                new UserMessage("生成题数：" + count + "\n关注方向：" + focus + "\n\n文档片段：\n" + sb));
        ChatResponse response = chatModel.call(new Prompt(messages));
        String text = response.getResult().getOutput().getText();

        List<GeneratedQuestion> generated;
        try {
            generated = parseGenerated(text, objectMapper);
        } catch (Exception e) {
            log.warn("题目生成解析失败：kbId={}, {}", kbId, e.getMessage());
            throw new IllegalStateException("题目生成结果解析失败，请重试", e);
        }
        if (generated.isEmpty()) {
            throw new IllegalStateException("模型未生成任何题目，请重试");
        }

        // seq 从该库现有最大序号续起（含 DRAFT，避免撞 uk_qb_kb_seq）
        int nextSeq = questionBankRepository.findByKbIdOrderBySeq(kbId).stream()
                .map(QuestionBankItem::getSeq)
                .filter(s -> s != null)
                .max(Integer::compareTo)
                .orElse(0) + 1;

        List<QuestionBankItem> toSave = new ArrayList<>();
        for (GeneratedQuestion g : generated) {
            toSave.add(new QuestionBankItem(kbId, nextSeq++, g.stem(), g.referenceAnswer(), g.category(),
                    QuestionBankItem.STATUS_DRAFT, LocalDateTime.now(),
                    normalizeDifficulty(g.difficulty()), g.keyPoints(), g.scoringCriteria(),
                    joinFollowUps(g.followUps())));
        }
        List<QuestionBankItem> saved = questionBankRepository.saveAll(toSave);
        log.info("题目生成完成：kbId={}, 生成 {} 道 DRAFT", kbId, saved.size());

        return new GenerateQuestionsResult(kbId, saved.size(), saved.stream().map(this::toDto).toList());
    }

    /**
     * 面试入场专用：按文档随机生成 N 道题，【不落库】直接返回，供当场组卷快照用。
     *
     * 与 generate() 的区别（为什么单独一个方法而不是复用）：
     *   - generate() 落 DRAFT 供用户确认（知识库页草稿面板，本次已下线）；
     *   - 面试场景题目是一次性的——每次新开场按文档重新生成、组成卷子快照存 plan.paper_json，
     *     不进题目表、不显示在知识库、不累积，天然"每次随机、下次全新"。
     *
     * 生成失败（网络/解析/无片段）由调用方 begin 捕获 → 400 提示重试，不留半截卷子。
     *
     * @param kbId  知识库 id（VECTOR 模式）
     * @param count 生成题数（= 用户入场选的题数）
     * @return 瞬态题目列表（status=ACTIVE，seq 从 1 起，仅用于组卷快照）
     */
    @Transactional(readOnly = true)
    public List<QuestionBankItem> generateForInterview(Long kbId, int count) {
        KnowledgeBase kb = knowledgeBaseRepository.findById(kbId)
                .orElseThrow(() -> new IllegalArgumentException("知识库不存在或已删除：id=" + kbId));
        if (kb.getChunkCount() == null || kb.getChunkCount() == 0) {
            throw new IllegalArgumentException("该知识库未向量化，无法基于文档生成题目");
        }
        int n = Math.max(1, Math.min(count, MAX_COUNT));
        // 随机切片：focus 用库名 + 时间戳扰动，让每次生成命中的片段不同 → 题目随机
        String focus = kb.getName() + " " + System.nanoTime();
        List<String> chunks = documentVectorService.searchChunks(kbId, focus, MAX_CHUNKS, 0);
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("未检索到相关文档片段，请检查知识库内容");
        }
        StringBuilder sb = new StringBuilder();
        for (String chunk : chunks) {
            sb.append("---\n").append(truncate(chunk, MAX_CHUNK_LEN)).append('\n');
        }
        List<Message> messages = List.of(
                new SystemMessage(GENERATOR_PROMPT),
                new UserMessage("生成题数：" + n + "\n关注方向：覆盖文档核心知识点，每次要有变化\n\n文档片段：\n" + sb));
        ChatResponse response = chatModel.call(new Prompt(messages));
        String text = response.getResult().getOutput().getText();
        List<GeneratedQuestion> generated;
        try {
            generated = parseGenerated(text, objectMapper);
        } catch (Exception e) {
            throw new IllegalStateException("题目生成结果解析失败，请重试", e);
        }
        if (generated.isEmpty()) {
            throw new IllegalStateException("模型未生成任何题目，请重试");
        }
        List<QuestionBankItem> result = new ArrayList<>();
        int seq = 1;
        for (GeneratedQuestion g : generated) {
            if (result.size() >= n) break;
            result.add(new QuestionBankItem(kbId, seq++, g.stem(), g.referenceAnswer(), g.category(),
                    QuestionBankItem.STATUS_ACTIVE, LocalDateTime.now(),
                    normalizeDifficulty(g.difficulty()), g.keyPoints(), g.scoringCriteria(),
                    joinFollowUps(g.followUps)));
        }
        log.info("面试入场生成题目（不落库）：kbId={}, 生成 {} 道", kbId, result.size());
        return result;
    }

    /** LLM JSON → 题目列表（包私有 static：纯函数，同包单测直测） */
    static List<GeneratedQuestion> parseGenerated(String text, ObjectMapper objectMapper) throws Exception {
        String json = LlmJson.extract(text);
        return objectMapper.readValue(json,
                objectMapper.getTypeFactory().constructCollectionType(List.class, GeneratedQuestion.class));
    }

    /** 难度归一：只收 EASY/MEDIUM/HARD，其余（含中文、null）归 MEDIUM */
    static String normalizeDifficulty(String difficulty) {
        if (difficulty == null) return "MEDIUM";
        String d = difficulty.strip().toUpperCase(Locale.ROOT);
        return switch (d) {
            case "EASY", "MEDIUM", "HARD" -> d;
            default -> "MEDIUM";
        };
    }

    static String joinFollowUps(List<String> followUps) {
        if (followUps == null || followUps.isEmpty()) return null;
        return String.join("\n", followUps.stream().filter(s -> s != null && !s.isBlank()).toList());
    }

    private static String truncate(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private GeneratedQuestionDto toDto(QuestionBankItem q) {
        return new GeneratedQuestionDto(q.getId(), q.getSeq(), q.getCategory(), q.getStem(),
                q.getReferenceAnswer(), q.getDifficulty(), q.getKeyPoints(), q.getScoringCriteria(),
                q.getFollowUps(), q.getStatus());
    }
}
