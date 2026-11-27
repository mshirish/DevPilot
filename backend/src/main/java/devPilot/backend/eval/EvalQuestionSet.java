package devPilot.backend.eval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** The evaluation questions file (eval/devpilot-questions.yaml), parsed and validated. */
public record EvalQuestionSet(int version, String repo, String sha256, List<EvalQuestion> questions) {

    public record EvalQuestion(String id, String category, String question, List<String> expected) {
    }

    public static EvalQuestionSet load(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        try (InputStream in = Files.newInputStream(file)) {
            return parse(new Yaml(new SafeConstructor(new LoaderOptions())).load(in), sha256(bytes));
        }
    }

    @SuppressWarnings("unchecked")
    static EvalQuestionSet parse(Object root, String sha256) {
        if (!(root instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Questions file must be a YAML mapping");
        }
        Object rawQuestions = map.get("questions");
        if (!(rawQuestions instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("Questions file has no 'questions' list");
        }
        List<EvalQuestion> questions = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Object item : list) {
            Map<String, Object> q = (Map<String, Object>) item;
            String id = required(q, "id");
            if (!ids.add(id)) {
                throw new IllegalArgumentException("Duplicate question id: " + id);
            }
            Object expected = q.get("expected");
            if (!(expected instanceof List<?> paths) || paths.isEmpty()) {
                throw new IllegalArgumentException("Question " + id + " has no expected files");
            }
            questions.add(new EvalQuestion(
                    id,
                    required(q, "category"),
                    required(q, "question"),
                    paths.stream().map(String::valueOf).toList()));
        }
        Object version = map.get("version");
        return new EvalQuestionSet(
                version instanceof Number n ? n.intValue() : 0,
                map.get("repo") == null ? null : String.valueOf(map.get("repo")),
                sha256,
                List.copyOf(questions));
    }

    private static String required(Map<String, Object> q, String key) {
        Object value = q.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException("Question is missing '" + key + "': " + q);
        }
        return String.valueOf(value).trim();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
