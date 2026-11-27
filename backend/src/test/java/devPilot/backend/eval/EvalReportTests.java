package devPilot.backend.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class EvalReportTests {

    private static final EvalReport.RunInfo RUN = new EvalReport.RunInfo(
            "baseline", "2026-11-27T10:00:00Z", "abc123", "me/repo", "main", "2026-11-27T09:00:00Z",
            "def456abc012", 10, 40, "gemini-embedding-001", 1536, 800, 200, 10, 8,
            "eval/devpilot-questions.yaml", 1, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");

    private static final List<RetrievalMetrics.QuestionResult> RESULTS = List.of(
            RetrievalMetrics.score("id-01", "identifier", "Where is A?",
                    List.of("backend/src/main/java/devPilot/backend/A.java"),
                    List.of("backend/src/main/java/devPilot/backend/A.java")),
            RetrievalMetrics.score("x-01", "cross-file", "How do A | B work?",
                    List.of("a.ts", "b.ts"), List.of("c.ts", "a.ts")));

    @Test
    void markdownHasRunInfoSummaryAndPerQuestionRows() {
        String md = EvalReport.markdown(RUN, RESULTS);

        assertThat(md).startsWith("# Retrieval evaluation: baseline");
        assertThat(md).contains("| Embedding model | gemini-embedding-001, 1536 dimensions |");
        assertThat(md).contains("| R@1 | R@3 | R@5 | R@8 | R@10 | MRR |");
        assertThat(md).contains("| **all** | 2 | 0.50 | 1.00 | 1.00 | 1.00 | 1.00 | 0.750 |");
        assertThat(md).contains("| id-01 | identifier | 1 |  | `…/A.java` |");
        // Pipes in questions are escaped so the table doesn't break; multi-file "all" column filled
        assertThat(md).contains("| x-01 | cross-file | 2 | no | `c.ts`<br>`a.ts` | How do A \\| B work? |");
        assertThat(md).doesNotContain("## Misses");
    }

    @Test
    void jsonKeepsEveryRetrievedFile() {
        Map<String, Object> json = EvalReport.json(RUN, RESULTS);

        assertThat(json).containsKeys("run", "summary", "categories", "questions");
        @SuppressWarnings("unchecked")
        var questions = (List<Map<String, Object>>) json.get("questions");
        assertThat(questions.get(1)).containsEntry("retrievedFiles", List.of("c.ts", "a.ts"))
                .containsEntry("firstCorrectRank", 2);
        @SuppressWarnings("unchecked")
        var summary = (Map<String, Object>) json.get("summary");
        assertThat(summary).containsEntry("recall@1", 0.5).containsEntry("mrr", 0.75);
    }

    /** What the runner does: read an earlier run's JSON file back as a baseline. */
    @SuppressWarnings("unchecked")
    private static EvalReport.Baseline baselineFrom(EvalReport.RunInfo run, List<RetrievalMetrics.QuestionResult> results) {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<String, Object> json = mapper.readValue(
                mapper.writeValueAsString(EvalReport.json(run, results)), Map.class);
        return EvalReport.Baseline.fromJson("2026-11-27-baseline.json", json);
    }

    @Test
    void firstRunSaysItIsTheReference() {
        assertThat(EvalReport.markdown(RUN, RESULTS, null))
                .contains("## Compared with baseline")
                .contains("this run is the reference")
                .doesNotContain("Not comparable");
    }

    @Test
    void sameCommitAndQuestionsAreComparableAndShowTheChange() {
        // Baseline: only id-01 found (rank 1); x-01 missed
        var baselineResults = List.of(RESULTS.get(0),
                RetrievalMetrics.score("x-01", "cross-file", "How do A | B work?", List.of("a.ts", "b.ts"), List.of("c.ts")));
        var baseline = baselineFrom(RUN, baselineResults);

        assertThat(EvalReport.comparable(RUN, baseline)).isTrue();
        String md = EvalReport.markdown(RUN, RESULTS, baseline);
        assertThat(md).doesNotContain("Not comparable");
        assertThat(md).contains("| Indexed repo commit | `def456abc012` | `def456abc012` | same |");
        // R@3 0.50 -> 1.00, MRR 0.500 -> 0.750
        assertThat(md).contains("| change | +0.00 | +0.50 | +0.50 | +0.50 | +0.50 | +0.250 |");
    }

    @Test
    void differentRepoCommitIsFlagged() {
        var baseline = baselineFrom(withRepoCommit("999999999999"), RESULTS);

        assertThat(EvalReport.comparable(RUN, baseline)).isFalse();
        String md = EvalReport.markdown(RUN, RESULTS, baseline);
        assertThat(md).contains("> **⚠ Not comparable with the baseline (2026-11-27-baseline.json).**");
        assertThat(md).contains("| Indexed repo commit | `def456abc012` | `999999999999` | **⚠ DIFFERENT (or unknown): not comparable** |");
    }

    @Test
    void unknownRepoCommitIsNeverComparable() {
        var unknown = withRepoCommit("unknown (GitHub API: timeout)");
        assertThat(EvalReport.comparable(unknown, baselineFrom(unknown, RESULTS))).isFalse();
    }

    private static EvalReport.RunInfo withRepoCommit(String commit) {
        return new EvalReport.RunInfo(RUN.label(), RUN.startedAt(), RUN.appCommit(), RUN.repo(), RUN.repoBranch(),
                RUN.repoIndexedAt(), commit, RUN.filesIndexed(), RUN.chunkCount(), RUN.embeddingModel(),
                RUN.embeddingDimensions(), RUN.chunkSizeChars(), RUN.chunkSizeTokens(), RUN.topK(), RUN.chatTopK(),
                RUN.questionsFile(), RUN.questionsVersion(), RUN.questionsSha256());
    }
}
