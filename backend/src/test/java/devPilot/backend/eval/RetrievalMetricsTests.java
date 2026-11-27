package devPilot.backend.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Test;

import devPilot.backend.eval.RetrievalMetrics.QuestionResult;

class RetrievalMetricsTests {

    private static QuestionResult score(String category, List<String> expected, String... retrieved) {
        return RetrievalMetrics.score("q", category, "?", expected, List.of(retrieved));
    }

    @Test
    void rankIsTheFirstChunkFromAnyExpectedFile() {
        var r = score("c", List.of("b.java", "c.java"), "a.java", "a.java", "c.java", "b.java");

        assertThat(r.firstCorrectRank()).isEqualTo(3);
        assertThat(r.hitAt(1)).isFalse();
        assertThat(r.hitAt(3)).isTrue();
        assertThat(r.reciprocalRank()).isCloseTo(1.0 / 3, within(1e-9));
    }

    @Test
    void missScoresZero() {
        var r = score("c", List.of("x.java"), "a.java", "b.java");

        assertThat(r.firstCorrectRank()).isZero();
        assertThat(r.hitAt(10)).isFalse();
        assertThat(r.reciprocalRank()).isZero();
    }

    @Test
    void pathsCompareRegardlessOfSlashStyle() {
        var r = score("c", List.of("./backend/A.java"), "backend\\A.java");

        assertThat(r.firstCorrectRank()).isEqualTo(1);
    }

    @Test
    void allExpectedRetrievedAndTopDistinctFiles() {
        var r = score("x", List.of("a", "b"), "a", "a", "c", "b");

        assertThat(r.allExpectedRetrieved()).isTrue();
        assertThat(r.topDistinctFiles(3)).containsExactly("a", "c", "b");
        assertThat(score("x", List.of("a", "z"), "a").allExpectedRetrieved()).isFalse();
    }

    @Test
    void summaryAveragesRecallAndMrr() {
        var results = List.of(
                score("id", List.of("a"), "a"),            // rank 1
                score("id", List.of("a"), "b", "b", "a"),  // rank 3
                score("con", List.of("a"), "b"),           // miss
                score("con", List.of("a"), "b", "a"));     // rank 2

        var all = RetrievalMetrics.summarize(results);
        assertThat(all.questions()).isEqualTo(4);
        assertThat(all.recallAtK().get(1)).isEqualTo(0.25);
        assertThat(all.recallAtK().get(3)).isEqualTo(0.75);
        assertThat(all.recallAtK().get(10)).isEqualTo(0.75);
        assertThat(all.mrr()).isCloseTo((1 + 1.0 / 3 + 0 + 0.5) / 4, within(1e-9));

        var byCategory = RetrievalMetrics.summarizeByCategory(results);
        assertThat(byCategory).containsOnlyKeys("id", "con");
        assertThat(byCategory.get("id").recallAtK().get(1)).isEqualTo(0.5);
        assertThat(byCategory.get("con").mrr()).isCloseTo(0.25, within(1e-9));
    }

    @Test
    void emptyInputGivesZeros() {
        var s = RetrievalMetrics.summarize(List.of());
        assertThat(s.questions()).isZero();
        assertThat(s.mrr()).isZero();
        assertThat(s.recallAtK().values()).containsOnly(0.0);
    }
}
