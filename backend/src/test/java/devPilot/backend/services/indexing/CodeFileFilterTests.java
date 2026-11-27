package devPilot.backend.services.indexing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CodeFileFilterTests {

    private static final long MAX_BYTES = 102_400;
    private final CodeFileFilter filter = new CodeFileFilter();

    private boolean eligible(String path) {
        return filter.isEligible(path, 1_000, MAX_BYTES);
    }

    @Test
    void skipsTheTopLevelEvalFolder() {
        // Questions next to their expected paths, and result reports, must never be retrieved
        assertThat(eligible("eval/devpilot-questions.yaml")).isFalse();
        assertThat(eligible("eval/results/2026-11-27-baseline.md")).isFalse();
        assertThat(eligible("eval/results/2026-11-27-baseline.json")).isFalse();
        assertThat(eligible("Eval/README.md")).isFalse();
    }

    @Test
    void stillIndexesEvalFoldersDeeperInARepo() {
        assertThat(eligible("src/eval/metrics.py")).isTrue();
        assertThat(eligible("backend/src/main/java/devPilot/backend/eval/RetrievalMetrics.java")).isTrue();
        assertThat(eligible("evaluation/notes.md")).isTrue();
    }

    @Test
    void existingRulesAreUnchanged() {
        assertThat(eligible("backend/src/main/java/App.java")).isTrue();
        assertThat(eligible("client/node_modules/react/index.js")).isFalse();
        assertThat(eligible("client/package-lock.json")).isFalse();
        assertThat(eligible(".env.example")).isFalse();
        assertThat(eligible("backend/Dockerfile")).isTrue();
        assertThat(eligible("image.png")).isFalse();
        assertThat(filter.isEligible("big.java", MAX_BYTES + 1, MAX_BYTES)).isFalse();
    }
}
