package devPilot.backend.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import devPilot.backend.entity.IndexStatus;
import devPilot.backend.entity.Repository;
import devPilot.backend.eval.EvalQuestionSet.EvalQuestion;
import devPilot.backend.eval.RetrievalMetrics.QuestionResult;
import devPilot.backend.repository.RepositoryRepository;
import devPilot.backend.services.ai.CodeContextRetriever;
import devPilot.backend.services.ai.RagSettings;
import devPilot.backend.services.indexing.CodeChunker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/**
 * Retrieval-only evaluation (no chat model calls). Runs only with the {@code eval} profile,
 * against a repo already indexed in the configured database, then exits:
 *
 * <pre>./gradlew bootRun --args='--spring.profiles.active=eval --eval.repo=mshirish/DevPilot --eval.label=baseline'</pre>
 *
 * Each question costs one embedding request. Results go to eval/results/&lt;date&gt;-&lt;label&gt;.md and .json.
 */
@Component
@Profile("eval")
@RequiredArgsConstructor
@Slf4j
public class RetrievalEvalRunner implements ApplicationRunner {

    private final ApplicationContext context;
    private final RepositoryRepository repositoryRepository;
    private final CodeContextRetriever retriever;
    private final CodeChunker codeChunker;
    private final JsonMapper jsonMapper;

    @Value("${eval.repo:}")
    private String repoName;
    @Value("${eval.label:run}")
    private String label;
    @Value("${eval.questions:../eval/devpilot-questions.yaml}")
    private String questionsPath;
    @Value("${eval.output-dir:../eval/results}")
    private String outputDir;
    @Value("${eval.top-k:10}")
    private int topK;
    @Value("${spring.ai.openai.embedding.model:unknown}")
    private String embeddingModel;
    @Value("${spring.ai.openai.embedding.dimensions:0}")
    private int embeddingDimensions;
    @Value("${app.indexing.chunk-size:800}")
    private int chunkSizeChars;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        int exitCode;
        try {
            evaluate();
            exitCode = 0;
        } catch (Exception ex) {
            log.error("Retrieval evaluation failed: {}", ex.getMessage());
            exitCode = 1;
        }
        // Done either way: shut down instead of staying up like the normal app
        int code = exitCode;
        System.exit(SpringApplication.exit(context, () -> code));
    }

    private void evaluate() throws IOException {
        if (repoName.isBlank()) {
            throw new IllegalArgumentException("Pass the repo to evaluate, e.g. --eval.repo=mshirish/DevPilot");
        }
        if (!label.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("eval.label may only contain letters, digits, '.', '_' and '-'");
        }
        Path questionsFile = Path.of(questionsPath).toAbsolutePath().normalize();
        EvalQuestionSet set = EvalQuestionSet.load(questionsFile);
        Repository repo = requireIndexedRepo(repoName);
        if (set.repo() != null && !set.repo().equalsIgnoreCase(repo.getFullName())) {
            log.warn("Questions were written for {} but evaluating {}", set.repo(), repo.getFullName());
        }

        log.info("Evaluating retrieval for {} with {} questions (top {}; one embedding request each)",
                repo.getFullName(), set.questions().size(), topK);
        List<QuestionResult> results = new ArrayList<>();
        for (EvalQuestion q : set.questions()) {
            List<String> files = retriever.searchChunks(repo.getId(), q.question(), topK).stream()
                    .map(RetrievalEvalRunner::filePath)
                    .toList();
            results.add(RetrievalMetrics.score(q.id(), q.category(), q.question(), q.expected(), files));
        }

        String today = LocalDate.now(ZoneOffset.UTC).toString();
        var run = new EvalReport.RunInfo(
                label,
                OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS).toString(),
                appCommit(),
                repo.getFullName(),
                repo.getDefaultBranch(),
                String.valueOf(repo.getIndexedAt()),
                repoCommitAtIndexTime(repo),
                repo.getFilesProcessed(),
                repo.getChunkCount(),
                embeddingModel,
                embeddingDimensions,
                chunkSizeChars,
                codeChunker.chunkTokens(),
                topK,
                RagSettings.TOP_K_CHUNKS,
                relativeToRepoRoot(questionsFile),
                set.version(),
                set.sha256());

        Path dir = Path.of(outputDir).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path md = dir.resolve(today + "-" + label + ".md");
        Path json = dir.resolve(today + "-" + label + ".json");
        if (Files.exists(md)) {
            log.warn("Overwriting {} (same date and label)", md);
        }
        EvalReport.Baseline baseline = latestBaseline(dir, json);
        String markdown = EvalReport.markdown(run, results, baseline);
        if (baseline != null && !EvalReport.comparable(run, baseline)) {
            log.warn("This run is NOT comparable with baseline {}: see the warning in the report", baseline.file());
        }
        Files.writeString(md, markdown, StandardCharsets.UTF_8);
        Files.writeString(json, jsonMapper.writerWithDefaultPrettyPrinter()
                .writeValueAsString(EvalReport.json(run, results)) + "\n", StandardCharsets.UTF_8);

        String summary = markdown.substring(markdown.indexOf("## Summary"), markdown.indexOf("## Per question"));
        log.info("Retrieval evaluation done.\n\n{}\nWrote {}\nWrote {}", summary, md, json);
    }

    /**
     * The most recent earlier *-baseline.json in the results folder (file names start with the
     * date, so name order is time order), ignoring the file this run is about to write.
     */
    @SuppressWarnings("unchecked")
    private EvalReport.Baseline latestBaseline(Path dir, Path ownJson) throws IOException {
        List<Path> baselines;
        try (var files = Files.list(dir)) {
            baselines = files
                    .filter(p -> p.getFileName().toString().endsWith("-baseline.json"))
                    .filter(p -> !p.equals(ownJson))
                    .sorted()
                    .toList();
        }
        if (baselines.isEmpty()) {
            return null;
        }
        Path latest = baselines.get(baselines.size() - 1);
        Map<String, Object> parsed = jsonMapper.readValue(Files.readString(latest), Map.class);
        return EvalReport.Baseline.fromJson(latest.getFileName().toString(), parsed);
    }

    /** The READY copy of the repo (several users may have synced it); fails clearly otherwise. */
    private Repository requireIndexedRepo(String fullName) {
        List<Repository> copies = repositoryRepository.findByLowerFullNameIn(
                List.of(fullName.trim().toLowerCase(Locale.ROOT)));
        if (copies.isEmpty()) {
            throw new IllegalStateException(fullName + " is not in the database. Sign in as its owner, "
                    + "Sync, and index it first.");
        }
        return copies.stream()
                .filter(r -> r.getIndexStatus() == IndexStatus.READY && r.getChunkCount() > 0)
                .max(Comparator.comparing(Repository::getIndexedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElseThrow(() -> new IllegalStateException(fullName + " is not indexed (status: "
                        + copies.stream().map(r -> String.valueOf(r.getIndexStatus())).distinct().toList()
                        + "). Index it and wait for READY, then run the evaluation again."));
    }

    private static String filePath(Document chunk) {
        Object path = chunk.getMetadata().get("filePath");
        return path == null ? "(no filePath)" : String.valueOf(path);
    }

    /**
     * Indexing doesn't record a commit; ask GitHub which commit was the branch head when it ran.
     * Returns a 12-character SHA, or a string starting with "unknown" explaining why not.
     */
    private String repoCommitAtIndexTime(Repository repo) {
        if (repo.getIndexedAt() == null) {
            return "unknown (no indexedAt)";
        }
        try {
            List<Map<String, Object>> commits = RestClient.create("https://api.github.com").get()
                    .uri(u -> u.path("/repos/{owner}/{name}/commits")
                            .queryParam("sha", repo.getDefaultBranch())
                            .queryParam("until", repo.getIndexedAt().toString())
                            .queryParam("per_page", 1)
                            .build(repo.getOwner(), repo.getName()))
                    .header("Accept", "application/vnd.github+json")
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (commits == null || commits.isEmpty()) {
                return "unknown (no commits before indexedAt)";
            }
            String sha = String.valueOf(commits.get(0).get("sha"));
            return sha.substring(0, Math.min(12, sha.length()));
        } catch (Exception ex) {
            return "unknown (GitHub API: " + ex.getMessage() + ")";
        }
    }

    private static String appCommit() {
        String sha = git("rev-parse", "--short=12", "HEAD");
        if (sha == null) {
            return "unknown";
        }
        // Whole repo, ignoring earlier evaluation output
        String dirty = git("status", "--porcelain", "--", ":(top)", ":(exclude,top)eval/results");
        return dirty != null && !dirty.isBlank() ? sha + " (+ uncommitted changes)" : sha;
    }

    private static String git(String... args) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("git");
            cmd.addAll(List.of(args));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0 ? out : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static String relativeToRepoRoot(Path file) {
        String root = git("rev-parse", "--show-toplevel");
        if (root == null) {
            return file.toString();
        }
        try {
            return Path.of(root).toAbsolutePath().normalize().relativize(file).toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString();
        }
    }
}
