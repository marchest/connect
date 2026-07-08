package dev.connect.voice;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.vertexai.VertexAI;
import com.google.cloud.vertexai.api.GenerateContentResponse;
import com.google.cloud.vertexai.api.GenerationConfig;
import com.google.cloud.vertexai.generativeai.ContentMaker;
import com.google.cloud.vertexai.generativeai.GenerativeModel;
import com.google.cloud.vertexai.generativeai.ResponseHandler;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * {@link CommandCorrector} backed by a Gemini model on Vertex AI. Uses the
 * same service-account JSON key as speech recognition; the project id is
 * taken from the key file. The service account needs the "Vertex AI User"
 * role and the Vertex AI API must be enabled in the project.
 *
 * <p>The client is created lazily on the first {@link #correct} call so that
 * constructing this object is cheap and cannot fail; configuration problems
 * surface as an exception from {@code correct}, which the voice engine turns
 * into a fall-back to the raw transcript.</p>
 */
public final class GeminiCommandCorrector implements CommandCorrector, Closeable {

    private static final String SYSTEM_PROMPT = """
            You are a Linux system administrator's assistant. The user dictated a
            shell command by voice and speech-to-text may have garbled it (wrong
            words, missing slashes or dashes, split paths). Return the single most
            likely intended shell command, corrected.

            Rules:
            - Output ONLY the command itself: no explanation, no markdown, no code fences.
            - Prefer common Linux commands and paths (e.g. "grab" -> "grep",
              "pseudo" -> "sudo", "var log" -> "/var/log").
            - If the input already looks like a valid command, return it unchanged.
            - Never invent destructive flags or targets that were not clearly dictated.""";

    private final Path credentialsFile;
    private final String modelName;
    private final String location;

    private VertexAI vertexAi;      // lazily created, guarded by this
    private GenerativeModel model;  // lazily created, guarded by this

    public GeminiCommandCorrector(Path credentialsFile, String modelName, String location) {
        this.credentialsFile = credentialsFile;
        this.modelName = modelName;
        this.location = location;
    }

    @Override
    public String correct(String rawCommand) throws Exception {
        GenerateContentResponse response = model().generateContent(rawCommand);
        return sanitize(ResponseHandler.getText(response));
    }

    private synchronized GenerativeModel model() throws IOException {
        if (model != null) {
            return model;
        }
        GoogleCredentials credentials;
        try (InputStream in = Files.newInputStream(credentialsFile)) {
            credentials = GoogleCredentials.fromStream(in)
                    .createScoped(List.of("https://www.googleapis.com/auth/cloud-platform"));
        }
        vertexAi = new VertexAI.Builder()
                .setProjectId(projectIdOf(credentials))
                .setLocation(location)
                .setCredentials(credentials)
                .build();
        model = new GenerativeModel.Builder()
                .setModelName(modelName)
                .setVertexAi(vertexAi)
                .setGenerationConfig(GenerationConfig.newBuilder()
                        .setTemperature(0f)
                        .setMaxOutputTokens(256)
                        .build())
                .setSystemInstruction(ContentMaker.fromString(SYSTEM_PROMPT))
                .build();
        return model;
    }

    private static String projectIdOf(GoogleCredentials credentials) {
        if (credentials instanceof ServiceAccountCredentials sac && sac.getProjectId() != null) {
            return sac.getProjectId();
        }
        throw new IllegalStateException(
                "Could not read the project id from the service account key file");
    }

    /**
     * Defensively normalizes model output: strips markdown code fences and
     * inline backticks, and keeps only the first non-blank line (the prompt
     * asks for a single command, so any extra lines are commentary).
     */
    static String sanitize(String text) {
        if (text == null) {
            return "";
        }
        String t = text.strip();
        if (t.startsWith("```")) {
            int firstNewline = t.indexOf('\n');
            t = firstNewline >= 0 ? t.substring(firstNewline + 1) : "";
            int fenceEnd = t.lastIndexOf("```");
            if (fenceEnd >= 0) {
                t = t.substring(0, fenceEnd);
            }
        }
        for (String line : t.split("\n")) {
            String s = line.strip();
            if (s.isEmpty()) {
                continue;
            }
            if (s.length() >= 2 && s.startsWith("`") && s.endsWith("`")) {
                s = s.substring(1, s.length() - 1).strip();
            }
            return s;
        }
        return "";
    }

    @Override
    public synchronized void close() {
        if (vertexAi != null) {
            vertexAi.close();
            vertexAi = null;
            model = null;
        }
    }
}
