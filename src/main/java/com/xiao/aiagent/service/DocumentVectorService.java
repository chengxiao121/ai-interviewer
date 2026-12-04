package com.xiao.aiagent.service;

import com.xiao.aiagent.entity.KnowledgeBase;
import com.xiao.aiagent.repository.KnowledgeBaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识文档向量化服务（RAG 回归）——"教材类文档 → 向量块"的唯一生产方。
 *
 * 与 QuestionParser 的分工（用户拍板"上传时选模式"）：
 *   - 题目清单（`【考点】+【参考答案】` 格式）→ QuestionParser 解析成题，零成本；
 *   - 知识文档（整段知识、无题目边界）→ 本服务分块向量化，供两处消费：
 *       ① QuestionGenerationService 按方向检索片段 → LLM 生成题目；
 *       ② RagChatService 检索片段 → 回答问题。
 *
 * 隔离：每个块带 kbId 元数据，检索时按 kbId 过滤——不同知识库的片段不串味。
 * 幂等：knowledge_base.vectorized_hash 记文档 MD5，内容未变跳过重复向量化。
 * 删除：chunk id 形如 kb_{kbId}_{i}，删除知识库时按 chunkCount 构造 id 批量删。
 */
@Service
public class DocumentVectorService {

    private static final Logger log = LoggerFactory.getLogger(DocumentVectorService.class);

    /** 教材类文档分块比题目清单大：保留完整知识点上下文，~800 token/块 */
    private static final int CHUNK_SIZE = 800;
    private static final int MIN_CHUNK_CHARS = 200;
    /** 检索默认参数（与旧 KnowledgeSearchService 一致：topK=3、门槛 0.7） */
    private static final int DEFAULT_TOP_K = 3;
    private static final double DEFAULT_THRESHOLD = 0.7;

    private final VectorStore vectorStore;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final TokenTextSplitter splitter;

    public DocumentVectorService(VectorStore vectorStore, KnowledgeBaseRepository knowledgeBaseRepository) {
        this.vectorStore = vectorStore;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.splitter = TokenTextSplitter.builder()
                .withChunkSize(CHUNK_SIZE)
                .withMinChunkSizeChars(MIN_CHUNK_CHARS)
                .build();
    }

    /**
     * 文档入库（幂等）：内容哈希未变跳过；变化则先删旧块再写新块，并回写 chunkCount/hash。
     * 调用方（QuestionBankService）已将库落库，这里只更新向量相关字段。
     */
    public int ingest(KnowledgeBase kb, String content, String contentHash) {
        if (contentHash != null && contentHash.equals(kb.getVectorizedHash())
                && kb.getChunkCount() != null && kb.getChunkCount() > 0) {
            log.info("文档未变更，跳过向量化：kbId={}, name={}", kb.getId(), kb.getName());
            return kb.getChunkCount();
        }

        if (kb.getChunkCount() != null && kb.getChunkCount() > 0) {
            deleteChunks(kb.getId(), kb.getChunkCount());
        }

        List<Document> rawChunks = splitter.split(new Document(content));
        List<Document> chunks = new ArrayList<>(rawChunks.size());
        for (int i = 0; i < rawChunks.size(); i++) {
            Map<String, Object> metadata = new HashMap<>(rawChunks.get(i).getMetadata());
            metadata.put("kbId", kb.getId());
            metadata.put("chunkIndex", i);
            chunks.add(new Document(chunkId(kb.getId(), i), rawChunks.get(i).getText(), metadata));
        }
        vectorStore.add(chunks);

        kb.setChunkCount(chunks.size());
        kb.setVectorizedHash(contentHash);
        knowledgeBaseRepository.save(kb);
        log.info("文档向量化完成：kbId={}, name={}, {} 块", kb.getId(), kb.getName(), chunks.size());
        return chunks.size();
    }

    /** 按 kbId 检索相关片段（隔离到单库；空结果返回空串，调用方据此跳过） */
    public List<String> searchChunks(Long kbId, String query, int topK, double threshold) {
        List<Document> hits = vectorStore.similaritySearch(SearchRequest.builder()
                .query(query)
                .topK(topK <= 0 ? DEFAULT_TOP_K : topK)
                .similarityThreshold(threshold <= 0 ? DEFAULT_THRESHOLD : threshold)
                .filterExpression("kbId == " + kbId)
                .build());
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        return hits.stream().map(Document::getText).toList();
    }

    /** 删除该库全部向量块（删除知识库时连带执行） */
    @Transactional
    public void deleteByKbId(Long kbId) {
        KnowledgeBase kb = knowledgeBaseRepository.findById(kbId).orElse(null);
        int count = kb == null || kb.getChunkCount() == null ? 0 : kb.getChunkCount();
        if (count > 0) {
            deleteChunks(kbId, count);
        }
        if (kb != null) {
            kb.setChunkCount(0);
            kb.setVectorizedHash(null);
            knowledgeBaseRepository.save(kb);
        }
    }

    private void deleteChunks(Long kbId, int chunkCount) {
        List<String> ids = new ArrayList<>(chunkCount);
        for (int i = 0; i < chunkCount; i++) {
            ids.add(chunkId(kbId, i));
        }
        vectorStore.delete(ids);
        log.info("已删除向量块：kbId={}, {} 块", kbId, chunkCount);
    }

    private static String chunkId(Long kbId, int index) {
        return "kb_" + kbId + "_" + index;
    }
}
