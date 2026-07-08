package dev.connect.voice;

import com.google.api.gax.core.FixedCredentialsProvider;
import com.google.api.gax.rpc.ClientStream;
import com.google.api.gax.rpc.ResponseObserver;
import com.google.api.gax.rpc.StreamController;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.speech.v1.RecognitionConfig;
import com.google.cloud.speech.v1.SpeechClient;
import com.google.cloud.speech.v1.SpeechContext;
import com.google.cloud.speech.v1.SpeechSettings;
import com.google.cloud.speech.v1.StreamingRecognitionConfig;
import com.google.cloud.speech.v1.StreamingRecognitionResult;
import com.google.cloud.speech.v1.StreamingRecognizeRequest;
import com.google.cloud.speech.v1.StreamingRecognizeResponse;
import com.google.protobuf.ByteString;
import dev.connect.util.AppLog;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Line;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wake-word engine that continuously streams the microphone to Google Cloud
 * Speech-to-Text. Starts capturing a command on "hey"; on "send it" the
 * captured command is either emitted directly (no corrector configured) or
 * first passed through the {@link CommandCorrector} — the corrected text is
 * then shown to the user and only emitted after a second, explicit "send it"
 * (AWAITING_CONFIRMATION). The corrected command is never executed without
 * that confirmation; "cancel" discards it, "clear" restarts dictation.
 */
public final class VoiceCommandEngine {

    public enum State { WAITING_FOR_WAKE, CAPTURING_COMMAND, CORRECTING, AWAITING_CONFIRMATION }

    private static final Pattern WAKE_PATTERN = Pattern.compile("(?i)\\bhey\\b");
    private static final Pattern SEND_PATTERN =
            Pattern.compile("(?i)\\bsend(\\s+it|\\s+the\\s+command)?\\b");
    private static final Pattern CLEAR_PATTERN =
            Pattern.compile("(?i)\\bclear(\\s+the\\s+box|\\s+it)?\\b");
    private static final Pattern CANCEL_PATTERN = Pattern.compile("(?i)\\b(cancel|iptal)\\b");
    /** Google STT accepts 8-48kHz for LINEAR16; the first rate the hardware supports is used. */
    private static final float[] CANDIDATE_SAMPLE_RATES = {16_000f, 48_000f, 44_100f, 8_000f};
    /** Spoken symbol names like "space"/"dash"/"underscore"; longer phrases are tried first. */
    private static final Map<String, String> SYMBOL_WORDS = buildSymbolWords();
    private static final int MAX_SYMBOL_PHRASE_WORDS = 3;
    private static final List<String> SHELL_HINTS = List.of(
            "ls", "cd", "pwd", "cat", "grep", "sudo", "systemctl", "docker", "git", "npm",
            "python", "top", "htop", "kill", "mkdir", "rmdir", "rm", "cp", "mv", "tail", "head",
            "chmod", "chown", "curl", "wget", "vim", "nano", "ps", "df", "du", "journalctl",
            "hey", "send it", "send the command", "clear the box", "clear it", "cancel",
            "space", "dash", "hyphen", "underscore", "slash", "backslash", "forward slash",
            "back slash", "double dash", "dot", "period", "colon", "semicolon", "asterisk",
            "pipe", "ampersand", "tilde", "caret", "plus", "equals");

    private static Map<String, String> buildSymbolWords() {
        Map<String, String> m = new LinkedHashMap<>();
        // Multi-word phrases (tried before single-word ones)
        m.put("double dash", "--");
        m.put("double hyphen", "--");
        m.put("back slash", "\\");
        m.put("forward slash", "/");
        m.put("open paren", "(");
        m.put("open parenthesis", "(");
        m.put("left paren", "(");
        m.put("close paren", ")");
        m.put("close parenthesis", ")");
        m.put("right paren", ")");
        m.put("open bracket", "[");
        m.put("left bracket", "[");
        m.put("close bracket", "]");
        m.put("right bracket", "]");
        m.put("open brace", "{");
        m.put("open curly brace", "{");
        m.put("left brace", "{");
        m.put("close brace", "}");
        m.put("close curly brace", "}");
        m.put("right brace", "}");
        m.put("exclamation mark", "!");
        m.put("exclamation point", "!");
        m.put("question mark", "?");
        m.put("double quote", "\"");
        m.put("single quote", "'");
        m.put("at sign", "@");
        m.put("dollar sign", "$");
        m.put("percent sign", "%");
        m.put("equal sign", "=");
        m.put("equals sign", "=");
        m.put("greater than", ">");
        m.put("less than", "<");
        m.put("number sign", "#");
        m.put("vertical bar", "|");
        m.put("and sign", "&");
        // Single-word
        m.put("space", " ");
        m.put("hyphen", "-");
        m.put("dash", "-");
        m.put("minus", "-");
        m.put("underscore", "_");
        m.put("slash", "/");
        m.put("backslash", "\\");
        m.put("dot", ".");
        m.put("period", ".");
        m.put("colon", ":");
        m.put("semicolon", ";");
        m.put("comma", ",");
        m.put("equals", "=");
        m.put("asterisk", "*");
        m.put("star", "*");
        m.put("pipe", "|");
        m.put("ampersand", "&");
        m.put("dollar", "$");
        m.put("percent", "%");
        m.put("hash", "#");
        m.put("pound", "#");
        m.put("tilde", "~");
        m.put("caret", "^");
        m.put("plus", "+");
        m.put("quote", "\"");
        m.put("apostrophe", "'");
        return m;
    }

    private final Path credentialsFile;
    private final String languageCode;
    private final CommandCorrector corrector; // null: send raw commands without correction
    private final Consumer<State> onStateChange;
    private final Consumer<String> onTranscriptUpdate;
    private final Consumer<String> onCommandReady;
    private final Consumer<String> onError;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread worker;
    private volatile TargetDataLine microphone;
    private volatile float sampleRate;

    private State state = State.WAITING_FOR_WAKE;
    private final StringBuilder commandBuffer = new StringBuilder();
    private String pendingCommand;    // corrected command awaiting confirmation (guarded by this)
    private int correctionGeneration; // invalidates in-flight corrections on reset (guarded by this)

    public VoiceCommandEngine(Path credentialsFile, String languageCode,
                               Consumer<State> onStateChange, Consumer<String> onTranscriptUpdate,
                               Consumer<String> onCommandReady, Consumer<String> onError) {
        this(credentialsFile, languageCode, null,
                onStateChange, onTranscriptUpdate, onCommandReady, onError);
    }

    public VoiceCommandEngine(Path credentialsFile, String languageCode, CommandCorrector corrector,
                               Consumer<State> onStateChange, Consumer<String> onTranscriptUpdate,
                               Consumer<String> onCommandReady, Consumer<String> onError) {
        this.credentialsFile = credentialsFile;
        this.languageCode = languageCode;
        this.corrector = corrector;
        this.onStateChange = onStateChange;
        this.onTranscriptUpdate = onTranscriptUpdate;
        this.onCommandReady = onCommandReady;
        this.onError = onError;
    }

    public synchronized void start() throws LineUnavailableException {
        if (running.get()) {
            return;
        }
        AudioFormat format = null;
        DataLine.Info info = null;
        for (float rate : CANDIDATE_SAMPLE_RATES) {
            AudioFormat candidate = new AudioFormat(rate, 16, 1, true, false);
            DataLine.Info candidateInfo = new DataLine.Info(TargetDataLine.class, candidate);
            if (AudioSystem.isLineSupported(candidateInfo)) {
                format = candidate;
                info = candidateInfo;
                break;
            }
        }
        if (format == null) {
            AppLog.error("The microphone offers no supported PCM format. Rates tried: "
                    + java.util.Arrays.toString(CANDIDATE_SAMPLE_RATES) + ". "
                    + describeAvailableLines(), null);
            throw new LineUnavailableException(
                    "The microphone does not offer a supported audio format; see "
                            + AppLog.filePath() + " for details");
        }
        TargetDataLine line = (TargetDataLine) AudioSystem.getLine(info);
        line.open(format);
        line.start();
        this.microphone = line;
        this.sampleRate = format.getSampleRate();
        AppLog.info("Microphone opened: " + format);

        state = State.WAITING_FOR_WAKE;
        commandBuffer.setLength(0);
        running.set(true);
        onStateChange.accept(State.WAITING_FOR_WAKE);

        Thread t = new Thread(this::runLoop, "voice-command");
        t.setDaemon(true);
        this.worker = t;
        t.start();
    }

    public synchronized void stop() {
        running.set(false);
        pendingCommand = null;
        correctionGeneration++;
        TargetDataLine line = this.microphone;
        this.microphone = null;
        if (line != null) {
            line.stop();
            line.close();
        }
        Thread t = this.worker;
        this.worker = null;
        if (t != null) {
            t.interrupt();
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    /** Resets internal state after a manual send (returns to waiting for the wake word). */
    public synchronized void resetToWaiting() {
        if (!running.get()) {
            return;
        }
        commandBuffer.setLength(0);
        pendingCommand = null;
        correctionGeneration++;
        state = State.WAITING_FOR_WAKE;
        onStateChange.accept(State.WAITING_FOR_WAKE);
    }

    private void runLoop() {
        while (running.get()) {
            try (SpeechClient client = SpeechClient.create(buildSettings())) {
                runSession(client);
            } catch (Exception e) {
                if (running.get()) {
                    AppLog.error("Voice command session failed", e);
                    onError.accept(describe(e));
                    sleepQuietly();
                }
            }
        }
    }

    private SpeechSettings buildSettings() throws IOException {
        GoogleCredentials credentials;
        try (InputStream in = Files.newInputStream(credentialsFile)) {
            credentials = GoogleCredentials.fromStream(in)
                    .createScoped(List.of("https://www.googleapis.com/auth/cloud-platform"));
        }
        return SpeechSettings.newBuilder()
                .setCredentialsProvider(FixedCredentialsProvider.create(credentials))
                .build();
    }

    private void runSession(SpeechClient client) {
        TargetDataLine line = this.microphone;
        if (line == null) {
            return;
        }
        ResponseObserverImpl observer = new ResponseObserverImpl();
        ClientStream<StreamingRecognizeRequest> clientStream =
                client.streamingRecognizeCallable().splitCall(observer);

        RecognitionConfig config = RecognitionConfig.newBuilder()
                .setEncoding(RecognitionConfig.AudioEncoding.LINEAR16)
                .setSampleRateHertz((int) sampleRate)
                .setLanguageCode(languageCode)
                .setModel("command_and_search")
                .addSpeechContexts(SpeechContext.newBuilder()
                        .addAllPhrases(SHELL_HINTS)
                        .setBoost(15f)
                        .build())
                .build();
        StreamingRecognitionConfig streamingConfig = StreamingRecognitionConfig.newBuilder()
                .setConfig(config)
                .setInterimResults(true)
                .build();
        clientStream.send(StreamingRecognizeRequest.newBuilder()
                .setStreamingConfig(streamingConfig)
                .build());

        // ~100ms audio chunks (16-bit mono: sampleRate*2 bytes/sec)
        byte[] buffer = new byte[Math.max(1024, (int) (sampleRate * 2 / 10))];
        while (running.get() && !observer.done.get()) {
            int n = line.read(buffer, 0, buffer.length);
            if (n <= 0) {
                continue;
            }
            clientStream.send(StreamingRecognizeRequest.newBuilder()
                    .setAudioContent(ByteString.copyFrom(buffer, 0, n))
                    .build());
        }
        clientStream.closeSend();
    }

    private void sleepQuietly() {
        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String describe(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    /**
     * Diagnostic helper: lists each mixer's name, whether it has an input
     * line, and if not a DataLine, what kind of line it is (e.g. Port-only
     * lines, common when Windows blocks audio access).
     */
    private static String describeAvailableLines() {
        Mixer.Info[] mixers = AudioSystem.getMixerInfo();
        if (mixers.length == 0) {
            return "No audio mixer found on the system (AudioSystem.getMixerInfo() returned empty).";
        }
        StringBuilder sb = new StringBuilder("Mixers found (" + mixers.length + "):");
        for (Mixer.Info mixerInfo : mixers) {
            sb.append("\n  * ").append(mixerInfo.getName())
                    .append(" [").append(mixerInfo.getDescription()).append("]");
            try {
                Mixer mixer = AudioSystem.getMixer(mixerInfo);
                Line.Info[] targetLines = mixer.getTargetLineInfo();
                if (targetLines.length == 0) {
                    sb.append(" -> no input line");
                    continue;
                }
                for (Line.Info lineInfo : targetLines) {
                    if (!(lineInfo instanceof DataLine.Info dataLineInfo)) {
                        sb.append("\n      - (not a DataLine: ").append(lineInfo).append(")");
                        continue;
                    }
                    AudioFormat[] formats = dataLineInfo.getFormats();
                    sb.append("\n      - ");
                    if (formats.length == 0) {
                        sb.append("(no format info)");
                    }
                    for (int i = 0; i < formats.length; i++) {
                        if (i > 0) {
                            sb.append(", ");
                        }
                        sb.append(formats[i]);
                    }
                }
            } catch (Exception e) {
                sb.append(" -> access error: ").append(describe(e));
            }
        }
        return sb.toString();
    }

    private synchronized void handleResult(StreamingRecognitionResult result) {
        String transcript = result.getAlternatives(0).getTranscript();
        boolean isFinal = result.getIsFinal();

        switch (state) {
            case WAITING_FOR_WAKE -> handleWaiting(transcript, isFinal);
            case CAPTURING_COMMAND -> handleCapturing(transcript, isFinal);
            case CORRECTING -> handleCorrecting(transcript, isFinal);
            case AWAITING_CONFIRMATION -> handleConfirmation(transcript, isFinal);
        }
    }

    private void handleWaiting(String transcript, boolean isFinal) {
        if (!isFinal) {
            return;
        }
        Matcher wake = WAKE_PATTERN.matcher(transcript);
        if (!wake.find()) {
            return;
        }
        state = State.CAPTURING_COMMAND;
        commandBuffer.setLength(0);
        onStateChange.accept(State.CAPTURING_COMMAND);
        String remainder = transcript.substring(wake.end()).trim();
        if (remainder.isEmpty()) {
            onTranscriptUpdate.accept("");
        } else {
            handleCapturing(remainder, true);
        }
    }

    /**
     * Converts spoken symbol names like "ls dash l a" into real characters.
     * Symbols glue to neighboring words with no space (e.g. "my dash file" ->
     * "my-file", "home slash user" -> "home/user"); "space" overrides this
     * and forces a real space (e.g. "ls space dash l" -> "ls -l").
     */
    private static String applySymbolWords(String text) {
        String[] words = text.split("\\s+");
        List<String> tokens = new ArrayList<>();
        List<Boolean> glue = new ArrayList<>();
        List<Boolean> explicitSpace = new ArrayList<>();

        int i = 0;
        while (i < words.length) {
            if (words[i].isEmpty()) {
                i++;
                continue;
            }
            boolean matched = false;
            int maxLen = Math.min(MAX_SYMBOL_PHRASE_WORDS, words.length - i);
            for (int len = maxLen; len >= 1; len--) {
                String phrase = String.join(" ", Arrays.copyOfRange(words, i, i + len))
                        .toLowerCase(Locale.ROOT);
                String symbol = SYMBOL_WORDS.get(phrase);
                if (symbol == null) {
                    continue;
                }
                if (symbol.equals(" ")) {
                    tokens.add("");
                    glue.add(false);
                    explicitSpace.add(true);
                } else {
                    tokens.add(symbol);
                    glue.add(true);
                    explicitSpace.add(false);
                }
                i += len;
                matched = true;
                break;
            }
            if (!matched) {
                tokens.add(words[i]);
                glue.add(false);
                explicitSpace.add(false);
                i++;
            }
        }

        StringBuilder sb = new StringBuilder();
        boolean forceSpace = false;
        boolean lastWasGlue = false;
        for (int idx = 0; idx < tokens.size(); idx++) {
            if (explicitSpace.get(idx)) {
                forceSpace = true;
                continue;
            }
            String token = tokens.get(idx);
            boolean isGlue = glue.get(idx);
            if (sb.length() > 0 && (forceSpace || (!isGlue && !lastWasGlue))) {
                sb.append(' ');
            }
            sb.append(token);
            lastWasGlue = isGlue;
            forceSpace = false;
        }
        return sb.toString();
    }

    private void handleCapturing(String rawTranscript, boolean isFinal) {
        String transcript = applySymbolWords(rawTranscript);
        if (isFinal && CANCEL_PATTERN.matcher(transcript).find()) {
            commandBuffer.setLength(0);
            state = State.WAITING_FOR_WAKE;
            onStateChange.accept(State.WAITING_FOR_WAKE);
            return;
        }
        if (isFinal && CLEAR_PATTERN.matcher(transcript).find()) {
            commandBuffer.setLength(0);
            onTranscriptUpdate.accept("");
            return;
        }
        Matcher send = SEND_PATTERN.matcher(transcript);
        if (send.find()) {
            String before = transcript.substring(0, send.start()).trim();
            String full = join(commandBuffer.toString(), before);
            if (!isFinal) {
                onTranscriptUpdate.accept(full);
                return;
            }
            commandBuffer.setLength(0);
            if (full.isBlank()) {
                state = State.WAITING_FOR_WAKE;
                onStateChange.accept(State.WAITING_FOR_WAKE);
            } else if (corrector == null) {
                state = State.WAITING_FOR_WAKE;
                onStateChange.accept(State.WAITING_FOR_WAKE);
                onCommandReady.accept(full);
            } else {
                state = State.CORRECTING;
                onStateChange.accept(State.CORRECTING);
                startCorrection(full);
            }
            return;
        }
        String combined = join(commandBuffer.toString(), transcript.trim());
        if (isFinal) {
            commandBuffer.setLength(0);
            commandBuffer.append(combined);
        }
        onTranscriptUpdate.accept(combined);
    }

    /** While the correction call is in flight only "cancel" is honored. */
    private void handleCorrecting(String transcript, boolean isFinal) {
        if (isFinal && CANCEL_PATTERN.matcher(transcript).find()) {
            abortPending();
        }
    }

    /**
     * The corrected command is on screen; "send it" runs it, "cancel"
     * discards it, "clear" restarts dictation. Anything else is ignored —
     * the user can also edit the text box by hand and press Enter there.
     */
    private void handleConfirmation(String transcript, boolean isFinal) {
        if (!isFinal) {
            return;
        }
        if (CANCEL_PATTERN.matcher(transcript).find()) {
            abortPending();
            return;
        }
        if (CLEAR_PATTERN.matcher(transcript).find()) {
            pendingCommand = null;
            correctionGeneration++;
            commandBuffer.setLength(0);
            state = State.CAPTURING_COMMAND;
            onStateChange.accept(State.CAPTURING_COMMAND);
            onTranscriptUpdate.accept("");
            return;
        }
        if (SEND_PATTERN.matcher(transcript).find()) {
            String command = pendingCommand;
            pendingCommand = null;
            state = State.WAITING_FOR_WAKE;
            onStateChange.accept(State.WAITING_FOR_WAKE);
            if (command != null && !command.isBlank()) {
                onCommandReady.accept(command);
            }
        }
    }

    private void abortPending() {
        pendingCommand = null;
        correctionGeneration++;
        commandBuffer.setLength(0);
        state = State.WAITING_FOR_WAKE;
        onStateChange.accept(State.WAITING_FOR_WAKE);
        onTranscriptUpdate.accept("");
    }

    /** Runs the corrector off-thread; caller holds the lock and has set state to CORRECTING. */
    private void startCorrection(String rawCommand) {
        final int generation = ++correctionGeneration;
        Thread t = new Thread(() -> {
            String corrected = null;
            String error = null;
            try {
                corrected = corrector.correct(rawCommand);
            } catch (Exception e) {
                AppLog.error("Command correction failed", e);
                error = describe(e);
            }
            deliverCorrection(generation, rawCommand, corrected, error);
        }, "voice-correction");
        t.setDaemon(true);
        t.start();
    }

    private synchronized void deliverCorrection(int generation, String rawCommand,
                                                String corrected, String error) {
        if (generation != correctionGeneration || state != State.CORRECTING) {
            return; // canceled or superseded while the call was in flight
        }
        if (error != null) {
            onError.accept("Correction failed (" + error + "); showing the raw transcript");
        }
        pendingCommand = (corrected == null || corrected.isBlank()) ? rawCommand : corrected;
        state = State.AWAITING_CONFIRMATION;
        onStateChange.accept(State.AWAITING_CONFIRMATION);
        onTranscriptUpdate.accept(pendingCommand);
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        return a + " " + b;
    }

    private final class ResponseObserverImpl implements ResponseObserver<StreamingRecognizeResponse> {
        private final AtomicBoolean done = new AtomicBoolean(false);

        @Override
        public void onStart(StreamController controller) {
        }

        @Override
        public void onResponse(StreamingRecognizeResponse response) {
            for (StreamingRecognitionResult result : response.getResultsList()) {
                if (result.getAlternativesCount() == 0) {
                    continue;
                }
                handleResult(result);
            }
        }

        @Override
        public void onError(Throwable t) {
            done.set(true);
            if (running.get()) {
                onError.accept(describe(t));
            }
        }

        @Override
        public void onComplete() {
            done.set(true);
        }
    }
}
