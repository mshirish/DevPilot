package devPilot.backend.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import devPilot.backend.services.indexing.CodeFileFilter;

class EvalQuestionSetTests {

    /** Tests run from backend/, so the repo root is one level up. */
    private static final Path REPO_ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final long MAX_FILE_BYTES = 102_400;

    @Test
    void realQuestionFileIsValidAndPointsAtIndexedFiles() throws Exception {
        EvalQuestionSet set = EvalQuestionSet.load(REPO_ROOT.resolve("eval/devpilot-questions.yaml"));
        CodeFileFilter filter = new CodeFileFilter();

        assertThat(set.questions()).hasSizeGreaterThanOrEqualTo(20);
        assertThat(set.sha256()).hasSize(64);
        for (var q : set.questions()) {
            for (String path : q.expected()) {
                Path file = REPO_ROOT.resolve(path);
                assertThat(file).as("%s expects %s", q.id(), path).isRegularFile();
                // Must be a file the indexer actually indexes, or the question can never be answered
                assertThat(filter.isEligible(path, Files.size(file), MAX_FILE_BYTES))
                        .as("%s expects %s, which CodeFileFilter skips", q.id(), path)
                        .isTrue();
            }
        }
    }

    @Test
    void parsesQuestions() {
        var set = EvalQuestionSet.parse(Map.of(
                "version", 3,
                "repo", "me/repo",
                "questions", List.of(Map.of(
                        "id", "a", "category", "config", "question", "Where?", "expected", List.of("x.yml")))),
                "sha");

        assertThat(set.version()).isEqualTo(3);
        assertThat(set.repo()).isEqualTo("me/repo");
        assertThat(set.questions()).containsExactly(
                new EvalQuestionSet.EvalQuestion("a", "config", "Where?", List.of("x.yml")));
    }

    @Test
    void rejectsDuplicateIdsAndMissingExpectedFiles() {
        var q = Map.of("id", "a", "category", "c", "question", "?", "expected", List.of("x"));
        assertThatThrownBy(() -> EvalQuestionSet.parse(Map.of("questions", List.of(q, q)), "sha"))
                .hasMessageContaining("Duplicate question id: a");

        var noExpected = Map.of("id", "b", "category", "c", "question", "?", "expected", List.of());
        assertThatThrownBy(() -> EvalQuestionSet.parse(Map.of("questions", List.of(noExpected)), "sha"))
                .hasMessageContaining("no expected files");
    }
}
