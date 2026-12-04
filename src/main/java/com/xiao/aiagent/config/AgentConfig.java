package com.xiao.aiagent.config;
import com.xiao.aiagent.agent.InterviewAssistant;

import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.alibaba.cloud.ai.memory.redis.JedisRedisChatMemoryRepository;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.JedisPooled;

@Configuration
public class AgentConfig {

    /**
     * 向量库 Bean（RAG 回归）：覆盖自动配置，唯一目的是把 kbId 声明为 NUMERIC 元数据字段——
     * RediSearch 只对 schema 里声明过的字段建索引，未声明的元数据无法用于 filterExpression。
     * 多知识库隔离全靠 "kbId == N" 这个过滤条件，漏声明会导致检索串库或查询报错。
     * 索引名/前缀与旧链路一致（ai-agent-index / ai-agent-doc），initialize-schema 由配置驱动。
     *
     * 返回类型必须是实现类 RedisVectorStore，不能写成接口 VectorStore：
     * Spring AI 自动配置的 vectorStore() 标了 @ConditionalOnMissingBean，它按 @Bean 方法的声明返回类型
     * 判断 Bean 是否存在。若这里声明为 VectorStore 接口，自动配置会误判为"没有 RedisVectorStore Bean"，
     * 于是再注册一个同名 vectorStore，启动时报 Bean 冲突（overriding is disabled）。
     */
    @Bean
    public RedisVectorStore vectorStore(RedisProperties redisProperties,
                                   EmbeddingModel embeddingModel,
                                   @Value("${spring.ai.vectorstore.redis.index-name}") String indexName,
                                   @Value("${spring.ai.vectorstore.redis.prefix}") String prefix,
                                   @Value("${spring.ai.vectorstore.redis.initialize-schema}") boolean initializeSchema) {
        // 自动配置的 jedisPooled() 是私有方法、不是 Bean，这里按同样的参数自建连接池
        JedisPooled jedisPooled = new JedisPooled(redisProperties.getHost(), redisProperties.getPort());
        return RedisVectorStore.builder(jedisPooled, embeddingModel)
                .indexName(indexName)
                .prefix(prefix)
                .initializeSchema(initializeSchema)
                .metadataFields(RedisVectorStore.MetadataField.numeric("kbId"))
                .build();
    }


    // 记忆存储：Redis 持久化（memory-redis starter 不带自动装配，手动创建 Bean）
    // 连接参数复用 spring.data.redis.* 配置，不用再写死
    @Bean
    public ChatMemoryRepository chatMemoryRepository(RedisProperties redisProperties) {
        return JedisRedisChatMemoryRepository.builder()
                .host(redisProperties.getHost())
                .port(redisProperties.getPort())
                .database(redisProperties.getDatabase())
                .build();
    }

    // 短期记忆：滑动窗口 + Redis 持久化。
    // maxMessages=60：qwen3.7-plus 上下文窗口 1M token，一场面试全部历史远未到上限，
    // 直接调大窗口全量装入，无需摘要压缩（原"会话内摘要压缩"方案已论证砍掉）。
    // 阶段 3 起不再靠 MessageChatMemoryAdvisor 自动注入，改由 InterviewAssistant 手动读写窗口
    @Bean
    public ChatMemory chatMemory(ChatMemoryRepository chatMemoryRepository) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(chatMemoryRepository)
                .maxMessages(60)
                .build();
    }

    // Agent 运行状态保存器：ReactAgent 的 ReAct 循环 checkpoint（"记录本快照"）按 threadId(=sessionId) 隔离。
    // 用内存版 MemorySaver：RedisSaver 依赖 Redisson 客户端，与向量库强依赖的 Jedis 冲突，不引入；
    // 单次 ReAct 运行结束会 release 掉 checkpoint（见 InterviewAssistant），不会无限累积。
    // 长期会话记忆不靠这里：它由 chatMemory（Redis 窗口）承担，二者分工是"双层记忆"的雏形。
    @Bean
    public MemorySaver memorySaver() {
        return new MemorySaver();
    }

}
