package com.xiao.aiagent.config;

import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Embedding 模型配置（RAG 向量化）——独立于 chat 的第二条模型线。
 *
 * 为什么手动建 bean：Spring AI 的 OpenAI 自动配置让 chat / embedding 共用同一套
 * spring.ai.openai.* 参数（同一个 base-url、同一个 key）。本项目 chat 走阿里云百炼
 * （deepseek-v4.1-flash），embedding 走硅基流动免费 BAAI/bge-m3——两个端点、两把 key。
 * 所以在 application.properties 里把 spring.ai.model.embedding=none 关掉自动配置，
 * 在这里手工建一个只用于向量化的 EmbeddingModel，与其他 OpenAI 调用互不干扰。
 *
 * 模型选择：BAAI/bge-m3 在硅基流动长期免费（有速率限制），默认 1024 维，
 * 与现有 Redis 向量索引 ai-agent-index 的维度一致，无需改索引结构或重建。
 * 换模型 = 换向量空间：若索引里已有旧向量，须清空重建（新库当前为空，无此问题）。
 *
 * key 唯一来源是环境变量 SILICONFLOW_API_KEY，不进代码、不进任何配置文件。
 */
@Configuration
public class EmbeddingConfig {

    @Bean
    @Primary
    public EmbeddingModel embeddingModel(@Value("${app.embedding.base-url}") String baseUrl,
                                         @Value("${app.embedding.api-key}") String apiKey,
                                         @Value("${app.embedding.model}") String model,
                                         RetryTemplate embeddingRetryTemplate) {
        // 关键：显式用 JDK HttpURLConnection 作为 HTTP 客户端（阻塞式）。
        // 不能默认的 ReactorClientHttpRequestFactory——OpenAiEmbeddingModel 是同步调用，
        // 内部 RestClient.exchange 会 .block()；在 WebFlux 的 reactor 线程上 .block() 被禁止，
        // 报 "block()/blockFirst()/blockLast() are blocking, which is not supported in thread reactor-http-nio-N"。
        // JDK 客户端允许在 reactor 线程上同步等待（embedding 是毫秒级调用，阻塞可接受）。
        RestClient.Builder blockingRestClient = RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory());
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .embeddingsPath("/v1/embeddings")
                .restClientBuilder(blockingRestClient)
                .build();
        OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                .model(model)
                .build();
        return new OpenAiEmbeddingModel(api, MetadataMode.NONE, options, embeddingRetryTemplate);
    }

    /**
     * embedding 专用重试策略：禁用退避重试（失败快速抛错，不阻塞 event loop）。
     *
     * Spring AI 默认的 RetryTemplate 对失败会指数退避（Thread.sleep），而上传建库的
     * embedding 调用跑在 reactor 线程上——一旦失败就 sleep 阻塞 event loop，放大问题。
     * embedding 是毫秒级同步调用，失败就该快速返回 500 让前端看到明确错误。
     * （真正的卡死根因是上面的 HTTP 客户端：ReactorClient 在 reactor 线程上禁止 .block()）
     */
    @Bean
    public RetryTemplate embeddingRetryTemplate() {
        return RetryTemplate.builder()
                .maxAttempts(1)
                .build();
    }
}
