package dev.connect.voice;

import com.google.cloud.speech.v1.SpeechRecognitionAlternative;
import com.google.cloud.speech.v1.StreamingRecognitionResult;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the "hey" -> command -> "send it"/"clear"/"cancel" state machine
 * by feeding fake recognition results directly to {@code handleResult},
 * without a real microphone or Google Cloud connection.
 */
class VoiceCommandEngineTest {

    private record Engine(VoiceCommandEngine instance, List<VoiceCommandEngine.State> states,
                           List<String> transcripts, List<String> commands, List<String> errors) {
    }

    private Engine newEngine() {
        List<VoiceCommandEngine.State> states = new ArrayList<>();
        List<String> transcripts = new ArrayList<>();
        List<String> commands = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        VoiceCommandEngine engine = new VoiceCommandEngine(Path.of("unused.json"), "en-US",
                states::add, transcripts::add, commands::add, errors::add);
        return new Engine(engine, states, transcripts, commands, errors);
    }

    private void feed(VoiceCommandEngine engine, String transcript, boolean isFinal) throws Exception {
        StreamingRecognitionResult result = StreamingRecognitionResult.newBuilder()
                .addAlternatives(SpeechRecognitionAlternative.newBuilder().setTranscript(transcript).build())
                .setIsFinal(isFinal)
                .build();
        Method m = VoiceCommandEngine.class.getDeclaredMethod("handleResult", StreamingRecognitionResult.class);
        m.setAccessible(true);
        m.invoke(engine, result);
    }

    private static String applySymbolWords(String text) throws Exception {
        Method m = VoiceCommandEngine.class.getDeclaredMethod("applySymbolWords", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, text);
    }

    @Test
    void symbolWordsGlueToNeighborsByDefault() throws Exception {
        assertEquals("my-file", applySymbolWords("my dash file"));
        assertEquals("user_name", applySymbolWords("user underscore name"));
        assertEquals("home/user/docs", applySymbolWords("home slash user slash docs"));
        assertEquals("c:\\users", applySymbolWords("c colon back slash users"));
        assertEquals("(a+b)", applySymbolWords("open paren a plus b close paren"));
        // Note: symbols glue to the preceding word too — use "space" to force
        // a separation between command and argument (see test below).
        assertEquals("cd../project", applySymbolWords("cd dot dot slash project"));
    }

    @Test
    void explicitSpaceWordForcesRealSpace() throws Exception {
        assertEquals("ls -l", applySymbolWords("ls space dash l"));
        assertEquals("cd ../project", applySymbolWords("cd space dot dot slash project"));
    }

    @Test
    void symbolWordsFlowThroughFullVoiceCapture() throws Exception {
        Engine e = newEngine();
        feed(e.instance(), "hey", true);
        feed(e.instance(), "cd space dot dot slash project", true);
        feed(e.instance(), "send it", true);
        assertEquals(List.of("cd ../project"), e.commands());
    }

    @Test
    void wakeThenCommandThenSendIt() throws Exception {
        Engine e = newEngine();
        feed(e.instance(), "hey", true);
        feed(e.instance(), "list all files", true);
        feed(e.instance(), "send it", true);

        assertEquals(List.of("list all files"), e.commands());
        assertEquals(List.of(VoiceCommandEngine.State.CAPTURING_COMMAND,
                VoiceCommandEngine.State.WAITING_FOR_WAKE), e.states());
    }

    @Test
    void sendVariantsAllTrigger() throws Exception {
        for (String phrase : List.of("send it", "send", "send the command")) {
            Engine e = newEngine();
            feed(e.instance(), "hey", true);
            feed(e.instance(), "echo hello", true);
            feed(e.instance(), phrase, true);
            assertEquals(List.of("echo hello"), e.commands(), "failed for phrase: " + phrase);
        }
    }

    @Test
    void clearVariantsResetBufferButKeepListening() throws Exception {
        for (String phrase : List.of("clear", "clear it", "clear the box")) {
            Engine e = newEngine();
            feed(e.instance(), "hey", true);
            feed(e.instance(), "delete everything", true);
            feed(e.instance(), phrase, true);
            feed(e.instance(), "list all files", true);
            feed(e.instance(), "send it", true);
            assertEquals(List.of("list all files"), e.commands(), "failed for phrase: " + phrase);
        }
    }

    @Test
    void cancelReturnsToWaitingWithoutSending() throws Exception {
        Engine e = newEngine();
        feed(e.instance(), "hey", true);
        feed(e.instance(), "delete everything", true);
        feed(e.instance(), "cancel", true);

        assertTrue(e.commands().isEmpty());
        assertEquals(List.of(VoiceCommandEngine.State.CAPTURING_COMMAND,
                VoiceCommandEngine.State.WAITING_FOR_WAKE), e.states());
    }

    @Test
    void resetToWaitingClearsBufferForManualSend() throws Exception {
        // Manual-send flow: user says "hey" plus a partial command, then
        // edits the box and clicks "Send". The UI calls resetToWaiting() in
        // this case; verifies the next voice session isn't affected by the
        // stale buffer.
        Engine e = newEngine();
        feed(e.instance(), "hey", true);
        feed(e.instance(), "delete everything", true);

        setRunning(e.instance(), true);
        e.instance().resetToWaiting();

        feed(e.instance(), "hey", true);
        feed(e.instance(), "list all files", true);
        feed(e.instance(), "send it", true);

        assertEquals(List.of("list all files"), e.commands());
    }

    private static void setRunning(VoiceCommandEngine engine, boolean value) throws Exception {
        java.lang.reflect.Field f = VoiceCommandEngine.class.getDeclaredField("running");
        f.setAccessible(true);
        ((java.util.concurrent.atomic.AtomicBoolean) f.get(engine)).set(value);
    }

    // ---- Correction + confirmation flow (with a CommandCorrector configured) ----

    /**
     * Engine wired with a corrector. The correction result arrives on a
     * background thread, so callback lists are thread-safe and
     * {@code confirmationReached} signals when AWAITING_CONFIRMATION arrives.
     */
    private record CorrectingEngine(VoiceCommandEngine instance,
                                     List<VoiceCommandEngine.State> states,
                                     List<String> transcripts, List<String> commands,
                                     List<String> errors, CountDownLatch confirmationReached) {
    }

    private CorrectingEngine newCorrectingEngine(CommandCorrector corrector) {
        List<VoiceCommandEngine.State> states = new CopyOnWriteArrayList<>();
        List<String> transcripts = new CopyOnWriteArrayList<>();
        List<String> commands = new CopyOnWriteArrayList<>();
        List<String> errors = new CopyOnWriteArrayList<>();
        CountDownLatch confirmationReached = new CountDownLatch(1);
        VoiceCommandEngine engine = new VoiceCommandEngine(Path.of("unused.json"), "en-US", corrector,
                s -> {
                    states.add(s);
                    if (s == VoiceCommandEngine.State.AWAITING_CONFIRMATION) {
                        confirmationReached.countDown();
                    }
                },
                transcripts::add, commands::add, errors::add);
        return new CorrectingEngine(engine, states, transcripts, commands, errors, confirmationReached);
    }

    private CorrectingEngine dictateAndAwaitCorrection(CommandCorrector corrector,
                                                        String spoken) throws Exception {
        CorrectingEngine e = newCorrectingEngine(corrector);
        feed(e.instance(), "hey", true);
        feed(e.instance(), spoken, true);
        feed(e.instance(), "send it", true);
        assertTrue(e.confirmationReached().await(5, TimeUnit.SECONDS),
                "correction never reached AWAITING_CONFIRMATION");
        return e;
    }

    @Test
    void correctedCommandIsShownButNotSentUntilConfirmed() throws Exception {
        CorrectingEngine e = dictateAndAwaitCorrection(raw -> "grep error /var/log/syslog",
                "grab error var log syslog");

        // Corrected text is displayed, nothing sent yet
        assertTrue(e.commands().isEmpty(), "command must not run before confirmation");
        assertEquals("grep error /var/log/syslog", e.transcripts().get(e.transcripts().size() - 1));

        feed(e.instance(), "send it", true);
        assertEquals(List.of("grep error /var/log/syslog"), e.commands());
        assertEquals(VoiceCommandEngine.State.WAITING_FOR_WAKE,
                e.states().get(e.states().size() - 1));
    }

    @Test
    void cancelDuringConfirmationDiscardsCorrectedCommand() throws Exception {
        CorrectingEngine e = dictateAndAwaitCorrection(raw -> "rm -rf /tmp/build",
                "remove the build directory");

        feed(e.instance(), "cancel", true);
        feed(e.instance(), "send it", true); // no longer capturing; must be ignored

        assertTrue(e.commands().isEmpty());
        assertEquals(VoiceCommandEngine.State.WAITING_FOR_WAKE,
                e.states().get(e.states().size() - 1));
    }

    @Test
    void correctionFailureFallsBackToRawTranscript() throws Exception {
        CorrectingEngine e = dictateAndAwaitCorrection(raw -> {
            throw new java.io.IOException("no network");
        }, "list all files");

        assertFalse(e.errors().isEmpty(), "correction failure must be reported");
        assertEquals("list all files", e.transcripts().get(e.transcripts().size() - 1));

        feed(e.instance(), "send it", true);
        assertEquals(List.of("list all files"), e.commands());
    }

    @Test
    void clearDuringConfirmationRestartsDictation() throws Exception {
        CorrectingEngine e = dictateAndAwaitCorrection(raw -> "ls -la", "list all files");

        feed(e.instance(), "clear", true);
        assertEquals(VoiceCommandEngine.State.CAPTURING_COMMAND,
                e.states().get(e.states().size() - 1));
        assertTrue(e.commands().isEmpty());
    }

    @Test
    void withoutCorrectorCommandsAreSentDirectly() throws Exception {
        // The 6-arg constructor keeps the original single-step behavior
        Engine e = newEngine();
        feed(e.instance(), "hey", true);
        feed(e.instance(), "echo hi", true);
        feed(e.instance(), "send it", true);
        assertEquals(List.of("echo hi"), e.commands());
        assertFalse(e.states().contains(VoiceCommandEngine.State.AWAITING_CONFIRMATION));
    }

    @Test
    void plainCommandWithoutTriggerWordsIsAccumulated() throws Exception {
        Engine e = newEngine();
        feed(e.instance(), "hey", true);
        feed(e.instance(), "just some talk with no trigger words", true);
        feed(e.instance(), "send it", true);

        assertEquals(List.of("just some talk with no trigger words"), e.commands());
    }
}
