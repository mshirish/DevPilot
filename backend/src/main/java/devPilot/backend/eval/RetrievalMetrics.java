package devPilot.backend.eval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Retrieval metrics for the evaluation harness. Pure functions, no Spring, so they are unit
 * tested in CI while the evaluation itself (real embeddings, indexed DB) is run by hand.
 *
 * <p>Ranks count retrieved <em>chunks</em> (what the chat puts in the prompt), best first,
 * starting at 1. A question's rank is the position of the first chunk that comes from any of
 * its expected files; hit@k means that rank is at most k. MRR averages 1/rank (0 for a miss).
 */
public final class RetrievalMetrics {

    /** Cut-offs reported. 8 is what chat retrieves today (RagSettings.TOP_K_CHUNKS). */
    public static final List<Integer> KS = List.of(1, 3, 5, 8, 10);

    private RetrievalMetrics() {
    }

    /** One scored question. {@code retrievedFiles} has one entry per retrieved chunk, in rank order. */
    public record QuestionResult(
            String id,
            String category,
            String question,
            List<String> expected,
            List<String> retrievedFiles,
            int firstCorrectRank) {

        public boolean hitAt(int k) {
            return firstCorrectRank > 0 && firstCorrectRank <= k;
        }

        public double reciprocalRank() {
            return firstCorrectRank > 0 ? 1.0 / firstCorrectRank : 0.0;
        }

        /** Whether every expected file appears somewhere in the retrieved chunks (useful for cross-file questions). */
        public boolean allExpectedRetrieved() {
            Set<String> retrieved = Set.copyOf(retrievedFiles);
            return retrieved.containsAll(expected);
        }

        /** The first {@code n} distinct files, in rank order. */
        public List<String> topDistinctFiles(int n) {
            return new LinkedHashSet<>(retrievedFiles).stream().limit(n).toList();
        }
    }

    /** Aggregate over a group of questions. {@code recallAtK} is keyed by k, in {@link #KS} order. */
    public record Summary(int questions, Map<Integer, Double> recallAtK, double mrr) {
    }

    public static QuestionResult score(
            String id, String category, String question, List<String> expected, List<String> retrievedFiles) {
        List<String> normalizedExpected = expected.stream().map(RetrievalMetrics::normalize).toList();
        List<String> normalizedRetrieved = retrievedFiles.stream().map(RetrievalMetrics::normalize).toList();
        Set<String> expectedSet = Set.copyOf(normalizedExpected);

        int rank = 0;
        for (int i = 0; i < normalizedRetrieved.size(); i++) {
            if (expectedSet.contains(normalizedRetrieved.get(i))) {
                rank = i + 1;
                break;
            }
        }
        return new QuestionResult(id, category, question, normalizedExpected, normalizedRetrieved, rank);
    }

    public static Summary summarize(List<QuestionResult> results) {
        Map<Integer, Double> recall = new LinkedHashMap<>();
        for (int k : KS) {
            long hits = results.stream().filter(r -> r.hitAt(k)).count();
            recall.put(k, results.isEmpty() ? 0.0 : (double) hits / results.size());
        }
        double mrr = results.stream().mapToDouble(QuestionResult::reciprocalRank).average().orElse(0.0);
        return new Summary(results.size(), recall, mrr);
    }

    /** One summary per category, in the order categories first appear. */
    public static Map<String, Summary> summarizeByCategory(List<QuestionResult> results) {
        Map<String, List<QuestionResult>> groups = new LinkedHashMap<>();
        for (QuestionResult r : results) {
            groups.computeIfAbsent(r.category(), c -> new ArrayList<>()).add(r);
        }
        Map<String, Summary> out = new LinkedHashMap<>();
        groups.forEach((category, group) -> out.put(category, summarize(group)));
        return out;
    }

    /** Repo-relative paths compare equal regardless of slash style or a leading "./". */
    static String normalize(String path) {
        String p = path == null ? "" : path.trim().replace('\\', '/');
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        return p;
    }
}
