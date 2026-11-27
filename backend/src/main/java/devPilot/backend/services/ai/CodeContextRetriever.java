package devPilot.backend.services.ai;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class CodeContextRetriever {
    private static final String NO_MATCHES = "(no matching code chunks found)";

    private final VectorStore vectorStore;
    private final CitationMapper citationMapper; 

     public RetrievedContext retrieve(UUID repositoryId, String question) {
        var documents = searchChunks(repositoryId, question, RagSettings.TOP_K_CHUNKS);

        var citations = documents.stream()
                .map(citationMapper::fromDocument)
                .distinct()
                .toList();

        var contextText = documents.stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n\n---\n\n"));

        if (contextText.isBlank()) {
            contextText = NO_MATCHES;
        }

        return new RetrievedContext(citations, contextText);
    }

    /**
     * The retrieval step on its own: embeds the question once and returns the {@code topK} most
     * similar chunks of one repository, best first. Chat uses {@link RagSettings#TOP_K_CHUNKS};
     * the retrieval evaluation (eval profile) calls this directly so it measures exactly what
     * chat retrieves.
     */
    public List<Document> searchChunks(UUID repositoryId, String question, int topK) {
        var filter = new FilterExpressionBuilder()
                .eq(RagSettings.METADATA_REPO_ID, repositoryId.toString())
                .build();

        var search = SearchRequest.builder()
                .query(question)
                .topK(topK)
                .filterExpression(filter)
                .build();

        return vectorStore.similaritySearch(search);
    }
}