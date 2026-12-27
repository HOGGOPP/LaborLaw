import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.rag.retrieval.*;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import com.laborlaw.ragkbdemo.service.EsIndexService;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

// Standalone runner: only the embedding and ES gateways, never a QA transaction.
public final class RetrievalEval {
    public static void main(String[] args) {
        try {
            run(Path.of(args[0]), Path.of(args[1]));
        } catch (Exception failure) {
            System.err.println("runner failed: " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }

    private static void run(Path source, Path output) throws Exception {
        var json = new ObjectMapper();
        var data = json.readTree(source.toFile());
        var config = new RetrievalProperties();
        var mode = System.getenv("RAG_RETRIEVAL_MODE");
        config.setMode(RetrievalProperties.Mode.valueOf(mode.toUpperCase(Locale.ROOT)));
        config.setMaxChunksPerVersion(Integer.parseInt(System.getenv("RAG_RETRIEVAL_MAX_CHUNKS_PER_VERSION")));
        var agent = new AgentProperties();
        agent.setBm25LongQueryEnabled(parseBooleanEnv("RAG_AGENT_BM25_LONG_QUERY_ENABLED", false));
        agent.setBm25LongQueryThreshold(Integer.parseInt(envOrDefault("RAG_AGENT_BM25_LONG_QUERY_THRESHOLD", "80")));
        agent.setBm25LongQueryMinMatchPercent(
                Integer.parseInt(envOrDefault("RAG_AGENT_BM25_LONG_QUERY_MIN_MATCH_PERCENT", "30")));
        var ai = new RagAiProperties();
        ai.getElasticsearch().setUrl("http://127.0.0.1:9200");
        ai.getElasticsearch().setKnowledgeIndex(
                envOrDefault("RAG_AI_KNOWLEDGE_INDEX", "legal_knowledge_index_v1"));
        var embed = ai.getEmbedding();
        embed.setBaseUrl("https://open.bigmodel.cn/api/paas/v4");
        embed.setApiKey(Objects.requireNonNull(System.getenv("RAG_AI_EMBEDDING_API_KEY")));
        embed.setModel("embedding-3");
        embed.setDimension(2048);
        var service = new LegalRetrievalService(
                new ExistingEmbeddingGateway(new EsIndexService(ai, json)),
                new ElasticsearchRetrievalCandidateGateway(ai, json, agent, config), config);
        var policy = new QaQuestionPolicy();
        var date = LocalDate.parse(data.get("asOfDate").asText());
        var rows = json.createArrayNode();
        for (JsonNode q : data.get("cases")) {
            boolean refused = policy.evaluate(q.get("question").asText()) == QaQuestionPolicy.Decision.REFUSE;
            if (refused != "REFUSED".equals(q.get("expectedStatus").asText())) {
                throw new IllegalStateException("policy mismatch");
            }
        }
        for (JsonNode q : data.get("cases")) {
            if (q.get("expectedChunkIds").isEmpty()) continue;
            var req = new RagRetrievalRequest(q.get("question").asText(), 5, .55, "CN", date);
            long started = System.nanoTime();
            var result = service.retrieve(req);
            double ms = (System.nanoTime() - started) / 1_000_000.0;
            if (result.degraded()) {
                System.err.println("degraded: " + q.get("id").asText() + " " + result.diagnosticCode());
                throw new IllegalStateException();
            }
            var row = rows.addObject();
            row.put("id", q.get("id").asText());
            row.put("mode", mode);
            row.put("cap", config.getMaxChunksPerVersion());
            row.put("ms", Math.round(ms * 1000) / 1000.0);
            row.set("expectedChunkIds", q.get("expectedChunkIds"));
            row.putPOJO("chunkIds", result.hits().stream().map(RagRetrievalHit::chunkRefId).toList());
            row.putPOJO("scores", result.hits().stream().map(RagRetrievalHit::score).toList());
        }
        json.writeValue(output.toFile(), rows);
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value.strip();
    }

    private static boolean parseBooleanEnv(String name, boolean defaultValue) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) return defaultValue;
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        if ("true".equals(normalized)) return true;
        if ("false".equals(normalized)) return false;
        throw new IllegalArgumentException(name + " must be true or false");
    }
}
