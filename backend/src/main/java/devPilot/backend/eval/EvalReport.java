package devPilot.backend.eval;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import devPilot.backend.eval.RetrievalMetrics.QuestionResult;
import devPilot.backend.eval.RetrievalMetrics.Summary;

/** Renders one evaluation run as Markdown (for people) and a JSON-ready map (for later diffs). */
public final class EvalReport {

    /** Everything needed to know what a run measured, so runs can be compared later. */
    public record RunInfo(
            String label,
            String startedAt,
            String appCommit,
            String repo,
            String repoBranch,
            String repoIndexedAt,
            String repoCommit,
            int filesIndexed,
            int chunkCount,
            String embeddingModel,
            int embeddingDimensions,
            int chunkSizeChars,
            int chunkSizeTokens,
            int topK,
            int chatTopK,
            String questionsFile,
            int questionsVersion,
            String questionsSha256) {
    }

    /**
     * The settings and overall scores of an earlier baseline run, read back from its JSON, so a
     * new run can show its change and warn when the two runs measured different things.
     */
    public record Baseline(
            String file,
            String repoCommit,
            int questionsVersion,
            String questionsSha256,
            String embeddingModel,
            int embeddingDimensions,
            int chunkSizeTokens,
            int topK,
            Map<Integer, Double> recallAtK,
            double mrr) {

        @SuppressWarnings("unchecked")
        public static Baseline fromJson(String file, Map<String, Object> json) {
            Map<String, Object> run = (Map<String, Object>) json.getOrDefault("run", Map.of());
            Map<String, Object> summary = (Map<String, Object>) json.getOrDefault("summary", Map.of());
            Map<Integer, Double> recall = new LinkedHashMap<>();
            for (int k : RetrievalMetrics.KS) {
                if (summary.get("recall@" + k) instanceof Number n) {
                    recall.put(k, n.doubleValue());
                }
            }
            return new Baseline(
                    file,
                    str(run.get("repoCommit")),
                    num(run.get("questionsVersion")),
                    str(run.get("questionsSha256")),
                    str(run.get("embeddingModel")),
                    num(run.get("embeddingDimensions")),
                    num(run.get("chunkSizeTokens")),
                    num(run.get("topK")),
                    recall,
                    summary.get("mrr") instanceof Number n ? n.doubleValue() : 0.0);
        }

        private static String str(Object o) {
            return o == null ? "unknown" : String.valueOf(o);
        }

        private static int num(Object o) {
            return o instanceof Number n ? n.intValue() : 0;
        }
    }

    /**
     * Whether scores can be compared with the baseline: same indexed repo commit (known on both
     * sides), same questions, same embedding model and size. Chunking and top-k may differ on
     * purpose (that's what the retrieval features change), so they don't count.
     */
    public static boolean comparable(RunInfo run, Baseline baseline) {
        return !isUnknown(run.repoCommit())
                && run.repoCommit().equals(baseline.repoCommit())
                && run.questionsSha256().equals(baseline.questionsSha256())
                && run.embeddingModel().equals(baseline.embeddingModel())
                && run.embeddingDimensions() == baseline.embeddingDimensions();
    }

    private static boolean isUnknown(String commit) {
        return commit == null || commit.startsWith("unknown");
    }

    private static final String BACKEND_SRC = "backend/src/main/java/devPilot/backend/";

    private EvalReport() {
    }

    public static String markdown(RunInfo run, List<QuestionResult> results) {
        return markdown(run, results, null);
    }

    /** {@code baseline}: the earlier baseline run to compare with, or null if there is none. */
    public static String markdown(RunInfo run, List<QuestionResult> results, Baseline baseline) {
        StringBuilder md = new StringBuilder();
        md.append("# Retrieval evaluation: ").append(run.label()).append("\n\n");
        if (baseline != null && !comparable(run, baseline)) {
            md.append("> **⚠ Not comparable with the baseline (").append(baseline.file()).append(").** ")
                    .append("The indexed repo commit, the questions or the embedding model differ, so a change "
                            + "in scores may come from that rather than from the code change. "
                            + "See \"Compared with baseline\".\n\n");
        }

        md.append("## Run\n\n| | |\n|---|---|\n");
        row(md, "Started", run.startedAt());
        row(md, "App commit", code(run.appCommit()));
        row(md, "Repo", run.repo() + " (" + run.repoBranch() + ")");
        row(md, "Repo indexed at", run.repoIndexedAt());
        row(md, "Repo commit", isUnknown(run.repoCommit())
                ? run.repoCommit()
                : code(run.repoCommit()) + " (branch head at indexedAt, from GitHub)");
        row(md, "Indexed", run.filesIndexed() + " files, " + run.chunkCount() + " chunks");
        row(md, "Embedding model", run.embeddingModel() + ", " + run.embeddingDimensions() + " dimensions");
        row(md, "Chunking", run.chunkSizeChars() + " chars (~" + run.chunkSizeTokens() + " tokens per chunk)");
        row(md, "Top-k retrieved", run.topK() + " chunks (chat uses " + run.chatTopK() + ")");
        row(md, "Questions", code(run.questionsFile()) + " v" + run.questionsVersion()
                + ", sha256 " + code(abbreviate(run.questionsSha256())));
        md.append('\n');

        md.append("## Summary\n\n");
        md.append("Recall@k: share of questions with an expected file among the top-k retrieved chunks. "
                + "MRR: mean of 1/rank of the first correct chunk (0 if none in the top ")
                .append(run.topK()).append(").\n\n");
        md.append("| Group | n | ")
                .append(RetrievalMetrics.KS.stream().map(k -> "R@" + k).collect(Collectors.joining(" | ")))
                .append(" | MRR |\n|---|---|")
                .append("---|".repeat(RetrievalMetrics.KS.size()))
                .append("---|\n");
        summaryRow(md, "**all**", RetrievalMetrics.summarize(results));
        RetrievalMetrics.summarizeByCategory(results).forEach((c, s) -> summaryRow(md, c, s));
        md.append('\n');

        compareWithBaseline(md, run, RetrievalMetrics.summarize(results), baseline);

        md.append("## Per question\n\n");
        md.append("Rank: position of the first chunk from an expected file (— = not in the top ")
                .append(run.topK()).append("). All: every expected file retrieved (multi-file questions).\n\n");
        md.append("| id | category | rank | all | top-3 retrieved files | question |\n|---|---|---|---|---|---|\n");
        for (QuestionResult r : results) {
            md.append("| ").append(r.id())
                    .append(" | ").append(r.category())
                    .append(" | ").append(r.firstCorrectRank() > 0 ? String.valueOf(r.firstCorrectRank()) : "—")
                    .append(" | ").append(r.expected().size() > 1 ? (r.allExpectedRetrieved() ? "yes" : "no") : "")
                    .append(" | ").append(r.topDistinctFiles(3).stream()
                            .map(EvalReport::shortPath).map(EvalReport::code).collect(Collectors.joining("<br>")))
                    .append(" | ").append(escape(r.question()))
                    .append(" |\n");
        }

        List<QuestionResult> misses = results.stream().filter(r -> r.firstCorrectRank() == 0).toList();
        if (!misses.isEmpty()) {
            md.append("\n## Misses (no expected file in the top ").append(run.topK()).append(")\n\n");
            for (QuestionResult r : misses) {
                md.append("- **").append(r.id()).append("** ").append(escape(r.question()))
                        .append("<br>expected: ")
                        .append(r.expected().stream().map(EvalReport::shortPath).map(EvalReport::code)
                                .collect(Collectors.joining(", ")))
                        .append('\n');
            }
        }
        return md.toString();
    }

    private static void compareWithBaseline(StringBuilder md, RunInfo run, Summary now, Baseline baseline) {
        md.append("## Compared with baseline\n\n");
        if (baseline == null) {
            md.append("No earlier baseline in the results folder: this run is the reference for later runs.\n\n");
            return;
        }
        md.append("Baseline: `").append(baseline.file()).append("`\n\n");
        md.append("| Setting | This run | Baseline | |\n|---|---|---|---|\n");
        boolean sameCommit = !isUnknown(run.repoCommit()) && run.repoCommit().equals(baseline.repoCommit());
        compareRow(md, "Indexed repo commit", run.repoCommit(), baseline.repoCommit(),
                sameCommit ? "same" : "**⚠ DIFFERENT (or unknown): not comparable**");
        boolean sameQuestions = run.questionsSha256().equals(baseline.questionsSha256());
        compareRow(md, "Questions", "v" + run.questionsVersion() + " " + abbreviate(run.questionsSha256()),
                "v" + baseline.questionsVersion() + " " + abbreviate(baseline.questionsSha256()),
                sameQuestions ? "same" : "**⚠ DIFFERENT: not comparable**");
        boolean sameEmbedding = run.embeddingModel().equals(baseline.embeddingModel())
                && run.embeddingDimensions() == baseline.embeddingDimensions();
        compareRow(md, "Embedding", run.embeddingModel() + " / " + run.embeddingDimensions(),
                baseline.embeddingModel() + " / " + baseline.embeddingDimensions(),
                sameEmbedding ? "same" : "**⚠ DIFFERENT: not comparable**");
        compareRow(md, "Chunk size (tokens)", String.valueOf(run.chunkSizeTokens()),
                String.valueOf(baseline.chunkSizeTokens()),
                run.chunkSizeTokens() == baseline.chunkSizeTokens() ? "same" : "changed");
        compareRow(md, "Top-k", String.valueOf(run.topK()), String.valueOf(baseline.topK()),
                run.topK() == baseline.topK() ? "same" : "changed");
        md.append('\n');

        md.append("| | ")
                .append(RetrievalMetrics.KS.stream().map(k -> "R@" + k).collect(Collectors.joining(" | ")))
                .append(" | MRR |\n|---|").append("---|".repeat(RetrievalMetrics.KS.size())).append("---|\n");
        md.append("| change | ");
        for (int k : RetrievalMetrics.KS) {
            Double before = baseline.recallAtK().get(k);
            md.append(before == null ? "n/a" : signed(now.recallAtK().get(k) - before, "%+.2f")).append(" | ");
        }
        md.append(signed(now.mrr() - baseline.mrr(), "%+.3f")).append(" |\n\n");
    }

    private static void compareRow(StringBuilder md, String setting, String now, String before, String verdict) {
        md.append("| ").append(setting).append(" | ").append(code(now)).append(" | ").append(code(before))
                .append(" | ").append(verdict).append(" |\n");
    }

    private static String signed(double delta, String format) {
        return String.format(Locale.ROOT, format, Math.abs(delta) < 1e-9 ? 0.0 : delta);
    }

    private static String abbreviate(String sha) {
        return sha.length() > 12 ? sha.substring(0, 12) : sha;
    }

    /** The full run, including every retrieved chunk's file, for machine comparison. */
    public static Map<String, Object> json(RunInfo run, List<QuestionResult> results) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run", run);
        out.put("summary", summaryJson(RetrievalMetrics.summarize(results)));
        Map<String, Object> categories = new LinkedHashMap<>();
        RetrievalMetrics.summarizeByCategory(results).forEach((c, s) -> categories.put(c, summaryJson(s)));
        out.put("categories", categories);
        out.put("questions", results.stream().map(r -> {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("id", r.id());
            q.put("category", r.category());
            q.put("question", r.question());
            q.put("expected", r.expected());
            q.put("firstCorrectRank", r.firstCorrectRank());
            q.put("allExpectedRetrieved", r.allExpectedRetrieved());
            q.put("retrievedFiles", r.retrievedFiles());
            return q;
        }).toList());
        return out;
    }

    private static Map<String, Object> summaryJson(Summary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("questions", s.questions());
        s.recallAtK().forEach((k, v) -> m.put("recall@" + k, round(v)));
        m.put("mrr", round(s.mrr()));
        return m;
    }

    private static void summaryRow(StringBuilder md, String group, Summary s) {
        md.append("| ").append(group).append(" | ").append(s.questions()).append(" | ");
        s.recallAtK().values().forEach(v -> md.append(String.format(Locale.ROOT, "%.2f", v)).append(" | "));
        md.append(String.format(Locale.ROOT, "%.3f", s.mrr())).append(" |\n");
    }

    private static void row(StringBuilder md, String key, String value) {
        md.append("| ").append(key).append(" | ").append(value).append(" |\n");
    }

    static String shortPath(String path) {
        return path.startsWith(BACKEND_SRC) ? "…/" + path.substring(BACKEND_SRC.length()) : path;
    }

    private static String code(String s) {
        return "`" + s + "`";
    }

    private static String escape(String s) {
        return s.replace("|", "\\|");
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
