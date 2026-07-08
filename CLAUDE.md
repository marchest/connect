# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Connect is a security-focused SSH client for Linux desktops, written in Java 17 with a Swing UI (FlatLaf theme) and Apache MINA SSHD for the SSH protocol. Single Maven module, no framework beyond the JDK + listed dependencies.

## Commands

```sh
mvn package                          # build shaded jar + run all tests
mvn test                             # tests only
mvn test -Dtest=SshEngineTest        # single test class
mvn test -Dtest=SshEngineTest#rejectsChangedHostKey   # single test method
mvn -Pexe package                    # additionally build target/connect.exe via Launch4j (works on Linux)
java -jar target/connect-0.1.0.jar               # run the app (needs a desktop; exits if headless)
java -jar target/connect-0.1.0.jar --algorithms  # print enabled KEX/ciphers, no GUI needed
```

There is no linter/formatter configured; match the existing style by hand.

## Packaging constraint: Bouncy Castle is never shaded

Bouncy Castle is a **signed JCE provider** — embedding it in the fat jar breaks its signature ("cannot authenticate the provider BC"). The build therefore:
- excludes `org.bouncycastle:*` from the shade plugin,
- copies the signed BC jars to `target/lib/` (maven-dependency-plugin, versions stripped),
- references them via the manifest `Class-Path: lib/bcprov-jdk18on.jar ...`.

Keep this arrangement when touching `pom.xml`. The app degrades gracefully without `lib/` (post-quantum KEX and some encrypted key formats disabled), and `App --algorithms` reports whether BC loaded.

## Architecture

Packages under `src/main/java/dev/connect/`:

- **`App`** — entry point: FlatLaf setup, `--algorithms` diagnostic mode, headless guard.
- **`ssh/`** — protocol core, no UI dependencies. `SshEngine` wraps a hardened MINA `SshClient`; `SshConfig` is a validated record of connection params; `HostKeyPrompt` is the callback interface through which the engine asks about unknown/changed host keys.
- **`ui/`** — Swing layer. `MainWindow` owns the `SshEngine` lifecycle and **implements `HostKeyPrompt`** itself (dialogs). `TerminalPanel` is a single JTextPane that both displays remote output and forwards raw keystrokes (no separate input box); coloring is heuristic (echoes/paths yellow, error keywords red, rest green). `SessionPanel` lists saved profiles; `VoiceCommandBar` hosts the voice feature.
- **`voice/`** — `VoiceCommandEngine`: streams the mic to Google Cloud Speech-to-Text; a state machine ("hey" wake word → capture → "send it"/"clear"/"cancel") plus spoken-symbol substitution ("dash" → `-`). When a `CommandCorrector` is configured (default: `GeminiCommandCorrector`, Vertex AI Gemini with a Linux-admin system prompt, same service-account key as speech), "send it" enters `CORRECTING` → `AWAITING_CONFIRMATION`: the corrected command is displayed and **only sent after a second explicit "send it"** — never auto-executed. Correction failure falls back to the raw transcript (still requiring confirmation); the 6-arg engine constructor (no corrector) keeps the original direct-send behavior. Settings: `voice.correction=off`, `voice.correctionModel`, `voice.correctionLocation`.
- **`session/`, `settings/`** — `Properties`-file persistence under `~/.config/connect/` (sessions.properties, settings.properties), written with `rw-------` permissions. `SessionProfile` deliberately excludes passwords/passphrases.
- **`util/`** — `AnsiFilter` (stateful ANSI/VT100 stripper — one instance per connection, chunks may split escape sequences; emits `\f` as the clear-screen signal to TerminalPanel) and `AppLog` (file log at `~/.config/connect/connect.log`).

### Threading model

Swing EDT vs. background threads is the main hazard:
- Connection runs on a dedicated `ssh-connect` daemon thread; shell output arrives on the `ssh-shell-reader` daemon thread inside `SshEngine`.
- All UI mutation goes through `SwingUtilities.invokeLater`; `HostKeyPrompt` callbacks arrive **on the SSH thread** and `MainWindow.askOnEdt` marshals them to the EDT with `invokeAndWait`.
- `MainWindow.onShellClosed` compares engine identity to ignore stale notifications from a previous connection.

## Security invariants (do not weaken)

These come from the project's core purpose; preserve them in any change:

- **Algorithm allowlists** in `SshEngine` (`ALLOWED_KEX/CIPHERS/MACS/SIGNATURES`): modern algorithms only; SHA-1 `ssh-rsa`, `ssh-dss`, and CBC ciphers stay disabled.
- **TOFU host-key flow**: unknown key → user confirms fingerprint, key saved to `~/.config/connect/known_hosts` (600 perms); **changed key → rejected by default, and never saved even if the user accepts the risk** (trust is session-only).
- **Secrets are `char[]` and zeroed after use** (`SshEngine.connect` fills the array with `\0`); no password/passphrase is ever persisted or logged.
- `SshEngine` sets `KeyIdentityProvider.EMPTY_KEYS_PROVIDER` (both on the client and again on the session) so MINA never auto-scans `~/.ssh/id_*` — auto-loaded encrypted keys would abort auth before the user's chosen key is tried. Keep both call sites.

## Tests

Tests run as part of `mvn package`. `SshEngineTest` spins up an **embedded MINA SSH server** on 127.0.0.1 to exercise TOFU acceptance, changed-key rejection, algorithm hardening, and encrypted-key auth (test key pair in `src/test/resources/keys/`, passphrase `test-passphrase`). `TerminalPanelTest` checks color classification via the styled document; `VoiceCommandEngineTest` drives the state machine by feeding fake recognition results (no mic/cloud needed); `AnsiFilterTest` covers escape-sequence stripping including chunk-split sequences.

## Conventions and quirks

- Some comments and strings are in Turkish (e.g. pom.xml comments, `AppLog` levels "BILGI"/"HATA", a few test messages); English is used for new code, but don't "fix" existing Turkish text unless asked.
- The terminal is deliberately **not** a full VT100 emulator (no cursor addressing; full-screen apps like vim won't render). `AnsiFilter` strips sequences rather than interpreting them — keep that scope unless the feature is explicitly requested.
- Config, state, and logs all live under `~/.config/connect/`.
- Icon assets: `packaging/connect.ico` and `src/main/resources/icon/connect-*.png`, regenerable with `tools/IconGen.java`.
