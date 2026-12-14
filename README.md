# Magika for Java

Clean-room Java binding for [Google Magika](https://github.com/google/magika)
file-type detection. **Independent community binding — not official, not
endorsed by Google.** Ships the upstream `standard_v3_3` ONNX model under
Apache License 2.0.

---

[![Maven Central](https://img.shields.io/maven-central/v/dev.jcputney/magika-java.svg)](https://central.sonatype.com/artifact/dev.jcputney/magika-java)

**Parity** tests compare labels, status and overwrite reasons against Python
`magika==1.0.3` (commit `9f225aa480e6`) on 130 fixtures. Scores must differ by
less than `0.0001`. The [bundled registry](docs/MODEL_CARD.md) has 480 metadata
entries. The model predicts [214 labels](docs/content-types.md). See the [Magika 2.0 comparison](docs/upstream.md) for native resolver differences.

## Getting started

### Install

Maven:

```xml
<dependency>
  <groupId>dev.jcputney</groupId>
  <artifactId>magika-java</artifactId>
  <version>0.5.0</version>
</dependency>
```

Gradle:

```groovy
implementation 'dev.jcputney:magika-java:0.5.0'
```

Optional Apache Tika adapter:

```xml
<dependency>
  <groupId>dev.jcputney</groupId>
  <artifactId>magika-java-tika</artifactId>
  <version>0.5.0</version>
</dependency>
```

JPMS module name: `dev.jcputney.magika`. If you consume via the module path,
declare `requires dev.jcputney.magika;` in your `module-info.java`. Only the
public API package is exported — the `inference`, `postprocess`, `io`, `config`,
and `model` subpackages are encapsulated.

### Standalone CLI

Download the CLI ZIP from [Releases](https://github.com/jcputney/magika-java/releases)
and extract it with its `lib/` directory intact. Use Java 17 or later.
From the extracted directory, run

```sh
bin/magika-java identify document.pdf
bin/magika-java identify --recursive --json ./uploads
bin/magika-java verify --allow image/png,image/jpeg photo.jpg
java -jar magika-java-cli.jar identify -- file-with-any-name
```

The JAR command also works on Windows. For a local build run
`mvn -pl magika-java-cli -am package` and use the versioned JAR under
`magika-java-cli/target/`. JSON output is one object per file. Diagnostics
go to stderr. Exit codes are 0 for success, 1 for an allowlist mismatch
and 2 for usage or input errors. Errors take precedence over mismatches.
Use `--` before filenames beginning with a dash.

### Your first call

```java
import dev.jcputney.magika.Magika;
import dev.jcputney.magika.MagikaResult;
import java.nio.file.Path;

try (Magika m = Magika.create()) {
  MagikaResult r = m.identifyPath(Path.of("/tmp/example.zip"));
  System.out.println(r.output().type().label() + " (" + r.score() + ")");
}
```

`Magika.create()` loads the bundled `standard_v3_3` model and creates the ONNX
Runtime session. **This takes hundreds of milliseconds — construct once and
share** (see [Threading model](#threading-model)).

### Reading the result

`MagikaResult` is a 4-component record:

| Field | Type | Meaning |
|---|---|---|
| `dl()` | `MagikaPrediction` | Raw deep-learning prediction (the model's top label, before any overwrite-map adjustment). |
| `output()` | `MagikaPrediction` | Final consumer-facing prediction after the overwrite map and threshold logic — **this is what you usually want**. |
| `score()` | `double` | Confidence score in `[0, 1]`. Same value as `output().score()`. |
| `status()` | `Status` | Outcome: `OK` on every single-call success; one of `FILE_NOT_FOUND_ERROR` / `PERMISSION_ERROR` / `UNKNOWN` for batch per-file failures (see [Batch detection](#batch-detection)). |

`MagikaPrediction` is a 3-component record exposing `type()`, `score()`, and
`overwriteReason()`. The label name (e.g. `"pdf"`, `"png"`, `"java"`) comes
from `prediction.type().label()` — a `String` matching upstream Python's
content-type vocabulary verbatim (214 labels in the bundled model). The
`type()` accessor returns a `ContentTypeLabel` value that pairs the label
string with its metadata row (MIME type, description, group); call
`.label()` on it for the bare string.

```java
String label    = r.output().type().label();            // "pdf"
double score    = r.score();                            // 0.9999
boolean wasOverwritten = !r.dl().type().label()
    .equals(r.output().type().label());                 // true if overwrite-map fired
```

### Detection methods

The library offers five entry points, all on the `Magika` instance:

```java
// 1. By path (the library reads the file off disk for you)
MagikaResult r = m.identifyPath(Path.of("/data/foo.bin"));

// 2. By in-memory bytes
byte[] bytes = Files.readAllBytes(Path.of("/data/foo.bin"));
MagikaResult r = m.identifyBytes(bytes);

// 3. By stream (the stream is fully consumed; reset the caller's stream if needed)
try (InputStream in = Files.newInputStream(Path.of("/data/foo.bin"))) {
  MagikaResult r = m.identifyStream(in);
}

// 4. Seekable channel (reads from offset zero and restores the original position)
try (SeekableByteChannel channel = Files.newByteChannel(Path.of("/data/foo.bin"))) {
  MagikaResult result = m.identifyChannel(channel);
}

// 5. Batch — process many paths in parallel
List<Path> paths = List.of(Path.of("/data/a.bin"), Path.of("/data/b.bin"));
List<MagikaResult> results = m.identifyPaths(paths);
// or with explicit parallelism:
List<MagikaResult> results = m.identifyPaths(paths, /*parallelism=*/ 4);
```

For large files prefer a path or a seekable channel. The bundled model needs
only the first and last 4 KiB blocks. `identifyChannel`, `detectChannel` and
`verifyChannel` leave the channel open and require exclusive access during
the call. A non-seekable stream is consumed to EOF using fixed-size buffers
(12 KiB of working byte arrays for large inputs). No temporary file is needed.

For uploads, set a total input limit such as
`Magika.builder().maxBufferBytes(64L * 1024 * 1024).build()` and configure
a timeout on the source. The default has no length limit. Detection reads
at most one byte beyond the limit before rejecting an oversized stream.
The Tika adapter uses the same sampler with `maxInputBytes`. A caller's
mark/reset implementation can still buffer data to rewind the stream.

### Tika-style detection and verification

For callers replacing `Tika.detect(...)`, use the `detect*` methods to get a
MIME-focused view without giving up Magika metadata:

```java
DetectedContentType detected = m.detectPath(Path.of("/data/upload.bin"));
System.out.println(detected.mimeType()); // e.g. "image/png"
System.out.println(detected.label());    // e.g. "png"
System.out.println(detected.group());    // e.g. "image"
```

For upload allowlists, use `verify*` with `ExpectedContentTypes`:

```java
VerificationResult result =
    m.verifyPath(Path.of("/data/avatar"), ExpectedContentTypes.IMAGE);

if (!result.accepted()) {
  throw new IllegalArgumentException(
      "Expected image, got " + result.detected().mimeType());
}
```

Built-in expected sets are derived from Magika's bundled group metadata:
`IMAGE`, `VIDEO`, `AUDIO`, `DOCUMENT`, `ARCHIVE`, `EXECUTABLE`, `CODE`, `TEXT`,
`FONT`, and `APPLICATION`. Exact MIME allowlists are also supported:

```java
ExpectedContentTypes docs = ExpectedContentTypes.anyOf(
    ExpectedContentTypes.DOCUMENT,
    ExpectedContentTypes.ofMimeTypes("application/pdf"));
```

### Apache Tika adapter

**Version 0.5.0 supports Tika 3.** The Tika 4 entry point is available
in the development snapshot (`0.5.1-SNAPSHOT`).

`dev.jcputney:magika-java-tika` provides a pure-Java
`org.apache.tika.detect.Detector` implementation backed by the embedded ONNX
model. It does not shell out to an installed `magika` executable.

```java
import dev.jcputney.magika.tika.MagikaTikaDetector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;

try (MagikaTikaDetector detector = MagikaTikaDetector.builder().build();
     InputStream in = Files.newInputStream(Path.of("/data/file"))) {
  Metadata metadata = new Metadata();
  MediaType type = detector.detect(in, metadata);
}
```

By default, the two-argument method returns `null` for unknown, empty or
`application/octet-stream` results so composite detector chains can continue.
Set `unknownHandling(MagikaTikaDetector.UnknownHandling.OCTET_STREAM)` to
return `MediaType.OCTET_STREAM` instead. Unless you set `emitMetadata(false)`,
the method writes `magika:*` keys such as `magika:label`, `magika:mime_type`,
`magika:group` and `magika:score` to the supplied metadata.

#### Tika 4 (development snapshot)

The snapshot JAR implements both detector signatures and depends on Tika 3
by default. For Tika 4, declare `org.apache.tika:tika-core` directly at your
Tika 4 version. CI tests the default Tika 3 dependency and Tika 4.3.0.

Tika 4 calls `detect(TikaInputStream, Metadata, ParseContext)`. This method
leaves metadata unchanged and returns `application/octet-stream` for missing,
empty or unrecognized input.

### Batch detection

`identifyPaths(List<Path>)` and `identifyPaths(List<Path>, int parallelism)`
process many files in parallel using an internal worker pool. Result ordering
matches input ordering. The default parallelism is
`Runtime.getRuntime().availableProcessors()`.

Unlike the single-call paths, **per-file IO and inference failures are captured
as `Status` values rather than thrown** — so a batch with one unreadable file
still returns results for the other files. Systemic errors (closed instance,
null arguments, model corruption) still throw — those are programmer errors,
not per-file conditions.

| Status | Cause |
|---|---|
| `OK` | Successful detection. |
| `FILE_NOT_FOUND_ERROR` | `NoSuchFileException` reading the path. |
| `PERMISSION_ERROR` | `AccessDeniedException` reading the path. |
| `UNKNOWN` | Any other failure (`IOException`, `InvalidInputException`, `InferenceException`). |

Non-`OK` results carry sentinel `dl` / `output` predictions; do not interpret
their labels.

```java
List<MagikaResult> results = m.identifyPaths(paths);
for (int i = 0; i < paths.size(); i++) {
  MagikaResult r = results.get(i);
  if (r.status() == Status.OK) {
    System.out.println(paths.get(i) + " -> " + r.output().type().label());
  } else {
    System.err.println(paths.get(i) + " failed: " + r.status());
  }
}
```

### Configuration

Use `Magika.builder()` for non-default settings:

```java
import dev.jcputney.magika.Magika;
import dev.jcputney.magika.PredictionMode;

try (Magika m = Magika.builder()
        .predictionMode(PredictionMode.HIGH_CONFIDENCE)
        .build()) {
  // ...
}
```

`PredictionMode` controls how aggressively the model promotes a top-1 label
versus falling back to a more generic class:

| Mode | Behavior |
|---|---|
| `HIGH_CONFIDENCE` (default) | Strict thresholds. Falls back to `txt` / `unknown` when the top label's confidence is low. Matches upstream Python's default. |
| `MEDIUM_CONFIDENCE` | Looser thresholds; willing to commit to a specific label more often. |
| `BEST_GUESS` | Always returns the top-1 label, no fallback. |

All three modes are upstream-equivalent — the parity test suite covers each
mode against pinned oracle expectations.

### Errors

The single-call paths (`identifyPath`, `identifyBytes`, `identifyStream`, `identifyChannel`) throw
on failure. All exceptions extend the sealed-ish `MagikaException`:

| Exception | When |
|---|---|
| `InvalidInputException` | Caller-supplied input violates a precondition (e.g. null, unreadable path). |
| `InferenceException` | ONNX Runtime native call failed. |
| `ModelLoadException` | Bundled model resource missing / corrupt / SHA-256 mismatch. |

```java
try (Magika m = Magika.create()) {
  MagikaResult r = m.identifyPath(somePath);
  // ...
} catch (InvalidInputException | InferenceException | ModelLoadException e) {
  // log and decide
}
```

For batch (`identifyPaths`), see [Batch detection](#batch-detection) — failures
become `Status` values rather than exceptions.

### Logging

The library uses [SLF4J](https://www.slf4j.org/) for a small, well-defined set
of events:

- **`INFO` — model load:** emitted when the ONNX session is created on first
  `identify*()` call. Includes the model name, version, SHA-256, content-type
  count, and load time in ms.
- **`INFO` — model close:** emitted from `Magika.close()`.
- **`WARN` — close-time error:** emitted if `OrtSession.close()` itself throws
  (treated as already-closed, not propagated).
- **`ERROR` — model SHA-256 mismatch:** emitted before throwing
  `ModelLoadException` if the bundled model's SHA-256 doesn't match the
  expected value (catastrophic — the bundled resource is corrupt).

There is **no per-call log event** in production — single-call and batch
detection paths are silent.

**You must provide an SLF4J implementation on the classpath** to see anything
— the library ships with the API (`slf4j-api`) only:

```xml
<!-- Maven — pick one -->
<dependency>
  <groupId>org.slf4j</groupId>
  <artifactId>slf4j-simple</artifactId>
  <version>2.0.17</version>
</dependency>
<!-- or logback / log4j2 / jul-to-slf4j etc. -->
```

With no implementation on the classpath, SLF4J emits a single warning at
startup and silently drops log events — the library still works, but you
won't see model-load timings, close events, or SHA-256 mismatches surfaced.

## Threading model

- **One `Magika` per process.** Construction is expensive
  (hundreds of ms — loads the ONNX model and creates an `OrtSession`).
- **`identify*` is thread-safe.** Share a single instance across worker threads.
- **`close()` is NOT thread-safe.** Only call it once, at shutdown; calling
  `close()` while another thread is mid-flight in `identify*` is undefined
  behavior and may crash the JVM with a native access violation.
- **`Magika.builder()` and `build()` are NOT thread-safe.** Construct once and
  share the returned instance.

## Supported platforms

| Platform                        | Status                                                                                                                                              |
| ------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| Linux x64                       | CI-gated                                                                                                                                            |
| macOS aarch64 (Apple Silicon)   | CI-gated                                                                                                                                            |
| Windows x64                     | CI-gated                                                                                                                                            |
| Linux aarch64                   | Community-tested (no automated gate)                                                                                                                |
| Intel Mac (`osx-x64`)           | **Unsupported** — ONNX Runtime 1.25.0 dropped this. Downstream users needing Intel Mac can pin ONNX Runtime 1.22.0 in their application.            |
| Windows on ARM64 (`win-aarch64`)| **Unsupported** — ONNX Runtime has never shipped this.                                                                                              |
| Alpine / musl libc              | **Unsupported** — ONNX Runtime requires glibc. Use `gcompat` or a glibc-based base image.                                                           |

## Attribution

This library wraps the `standard_v3_3` ONNX model from
<https://github.com/google/magika> (Apache 2.0). Magika is a research
project by Google; see the [paper on arXiv (2409.13768)](https://arxiv.org/abs/2409.13768).

**This is an independent community binding.** It is not published by
Google, not endorsed by Google, and not part of the official Magika
distribution. See [`docs/MODEL_CARD.md`](./docs/MODEL_CARD.md) for
bundled-model provenance including upstream commit SHA and file SHA-256.

## License

Apache License 2.0. See [`LICENSE`](./LICENSE). Upstream `LICENSE` and
`NOTICE` are vendored verbatim under
`magika-java/src/main/resources/dev/jcputney/magika/models/standard_v3_3/`.

## Trademarks

Java is a registered trademark of Oracle and/or its affiliates.
Oracle does not sponsor or endorse this independent project.
