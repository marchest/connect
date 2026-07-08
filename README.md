# Connect — SSH Client

A simple, security-focused SSH client written in Java for Debian (and other
Linux desktops). It uses [Apache MINA SSHD](https://mina.apache.org/sshd-project/)
for the SSH protocol; the UI is written in Swing and needs no extra desktop
dependencies.

## Features

- **Simple interface:** a compact server / port / user / auth bar, a saved-session
  list on the left, and a dark-themed terminal you type directly into. A `Ctrl+C`
  button interrupts the running command.
- **Password or public-key** authentication (OpenSSH-format ed25519 / ECDSA / RSA
  key files, including passphrase-protected files).
- Interactive shell (PTY); ANSI escape sequences are filtered and shown as plain text.
- **Optional voice commands:** say "hey", speak a command, and say "send it"
  (requires a Google Cloud service account key with Speech-to-Text access).
  The transcript is then cleaned up by a **Gemini model on Vertex AI** acting
  as a Linux-admin assistant (fixes speech-to-text garbling such as
  "grab error var log" → `grep error /var/log`); the corrected command is
  shown in the box and only runs after you confirm with a second "send it"
  (or edit it and press Enter). Say "cancel" to discard, "clear" to redictate.
  - Requirements: the Vertex AI API enabled in the project and the
    "Vertex AI User" role on the service account. If the correction call
    fails, the raw transcript is shown instead (still requiring confirmation).
  - Tuning via `~/.config/connect/settings.properties`:
    `voice.correction=off` disables the corrector (old direct-send behavior),
    `voice.correctionModel` (default `gemini-2.5-flash`) and
    `voice.correctionLocation` (default `us-central1`) override the model.

## Security

- **Server key verification (TOFU):** on the first connection the key's SHA-256
  fingerprint is shown for your approval. An accepted key is saved to
  `~/.config/connect/known_hosts` (with 600 permissions) and verified
  automatically on later connections.
- **Changed key = reject by default:** if a stored key does not match the key the
  server offers (possible MITM), the connection is refused with a clear warning.
  Even if the user explicitly accepts the risk, the new key is not saved.
- **Modern algorithms only:**
  - Key exchange: post-quantum hybrids (`mlkem768x25519-sha256`,
    `sntrup761x25519-sha512`), `curve25519-sha256`, `ecdh-sha2-nistp*`,
    `diffie-hellman-group-exchange-sha256`, `diffie-hellman-group14+-sha256/512`
  - Ciphers: `chacha20-poly1305`, `aes-gcm`, `aes-ctr`
  - MAC: `hmac-sha2-256/512` (ETM preferred)
  - Signatures: `ssh-ed25519`, `ecdsa-sha2-*`, `rsa-sha2-256/512`
  - SHA-1 based `ssh-rsa`, `ssh-dss` and CBC ciphers are **disabled**.
- Passwords are handled as `char[]` and zeroed after use; no credential is ever
  written to disk or logged.

## Requirements (Debian)

```sh
sudo apt install openjdk-17-jre        # to run (17 or newer)
sudo apt install openjdk-17-jdk maven  # to build from source
```

## Build and run

```sh
mvn package
java -jar target/connect-0.1.0.jar
```

For troubleshooting you can list the enabled crypto algorithms:

```sh
java -jar target/connect-0.1.0.jar --algorithms
```

**Distribution note:** Bouncy Castle is a signed JCE provider and cannot be
embedded inside the main jar; the build copies it under `target/lib/` in its
original (signed) form and loads it via the manifest. When moving the app
elsewhere, copy the neighbouring `lib/` folder along with the jar. Without
`lib/` the app still runs; only post-quantum key exchange and some encrypted
key-file formats are disabled.

## Windows executable (connect.exe)

```sh
mvn -Pexe package
```

This wraps the jar into `target/connect.exe` with the Connect icon (a "C" with
an outgoing arrow) using [Launch4j](https://launch4j.sourceforge.net/); it works
even when building on Linux. The target machine needs **Java 17+** installed.
Ship these three items together in the same folder:

```
connect.exe
lib/            (the signed Bouncy Castle jars, from target/lib)
```

The icon assets live in `packaging/connect.ico` and `src/main/resources/icon/`
and can be regenerated with `tools/IconGen.java`.

For a fully self-contained installer that bundles its own Java runtime (no Java
needed on the target), build with `jpackage` **on Windows** instead:

```bat
jpackage --type exe --name Connect --input target ^
  --main-jar connect-0.1.0.jar --main-class dev.connect.App ^
  --icon packaging\connect.ico --win-shortcut --win-menu
```

`mvn package` also runs all tests; they verify the TOFU flow, rejection of a
changed key, and algorithm hardening against an embedded SSH server. Tests
only: `mvn test`.

## Limitations

- The terminal area is not a full VT100 emulator; full-screen apps like `vim`
  or `htop` will not render correctly. It is suited to command-line use.
- No SFTP / port forwarding yet.
