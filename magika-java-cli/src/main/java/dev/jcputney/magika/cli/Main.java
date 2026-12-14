/*
 * Copyright 2026 Jonathan Putney
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.jcputney.magika.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jcputney.magika.DetectedContentType;
import dev.jcputney.magika.ExpectedContentTypes;
import dev.jcputney.magika.Magika;
import dev.jcputney.magika.MagikaException;
import dev.jcputney.magika.VerificationResult;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Command-line entry point. Each invocation shares one model across all files. */
public final class Main {
  private static final String USAGE = """
    magika-java identify [--json] [--recursive] [--] PATH...
    magika-java verify --allow MIME[,MIME...] [--json] [--recursive] [--] PATH...
    Exit 0 for success, 1 for a mismatch or 2 for usage or input errors.
    """;
  private static final ObjectMapper JSON = new ObjectMapper();

  private Main() {
  }

  /** Run the CLI and return the process exit code to the shell. */
  public static void main(String[] args) {
    System.exit(run(args, System.out, System.err));
  }

  private record Options(List<Path> paths, boolean recursive, boolean json,
                         ExpectedContentTypes allowed) {

    static Options parse(String[] args) {
      if (args.length == 0 || !(args[0].equals("identify") || args[0].equals("verify"))) {
        throw new IllegalArgumentException("Expected identify or verify");
      }
      boolean recursive = false;
      boolean json = false;
      boolean literal = false;
      List<Path> paths = new ArrayList<>();
      ExpectedContentTypes allow = null;
      for (int i = 1; i < args.length; i++) {
        String arg = args[i];
        if (literal || !arg.startsWith("-")) {
          paths.add(Path.of(arg));
          continue;
        }
        switch (arg) {
          case "--" -> literal = true;
          case "--recursive" -> recursive = true;
          case "--json" -> json = true;
          case "--allow" -> {
            if (allow != null || ++i == args.length || !args[0].equals("verify")) {
              throw new IllegalArgumentException("Expected one --allow list for verify");
            }
            String[] types = args[i].split(",", -1);
            for (String type : types) {
              if (!type.strip().matches("[^/\\s*]+/[^/\\s*]+")) {
                throw new IllegalArgumentException("Expected exact MIME types");
              }
            }
            allow = ExpectedContentTypes.ofMimeTypes(types);
          }
          default -> throw new IllegalArgumentException("Unknown option " + arg);
        }
      }
      if (paths.isEmpty() || args[0].equals("verify") && allow == null) {
        throw new IllegalArgumentException("Missing paths or allowlist");
      }
      return new Options(paths, recursive, json, allow);
    }
  }

  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length == 1 && args[0].equals("--help")) {
      out.print(USAGE);
      return 0;
    }
    Options options;
    try {
      options = Options.parse(args);
    } catch (IllegalArgumentException e) {
      err.println(e.getMessage());
      err.print(USAGE);
      return 2;
    }
    int status = 0;
    try (Magika detector = Magika.create()) {
      for (Path path : options.paths()) {
        try (Stream<Path> files = files(path, options.recursive())) {
          var it = files.iterator();
          if (!it.hasNext()) {
            throw new IOException("No regular files");
          }
          while (it.hasNext()) {
            Path file = it.next();
            try {
              status = Math.max(status, report(detector, file, options, out));
            } catch (MagikaException | IOException e) {
              err.println(file + ": " + e.getMessage());
              status = 2;
            }
          }
        } catch (IOException | UncheckedIOException e) {
          err.println(path + ": " + e.getMessage());
          status = 2;
        }
      }
    } catch (MagikaException e) {
      err.println(e.getMessage());
      return 2;
    }
    return out.checkError() ? 2 : status;
  }

  private static Stream<Path> files(Path path, boolean recursive) throws IOException {
    if (Files.isRegularFile(path)) {
      return Stream.of(path);
    }
    if (recursive && Files.isDirectory(path)) {
      // Resolve only the explicit root. Do not follow nested directory links.
      Path root = Files.isSymbolicLink(path) ? path.toRealPath() : path;
      return Files.walk(root).filter(Files::isRegularFile);
    }
    throw new IOException("Expected a regular file or a directory with --recursive");
  }

  private record Output(String path, DetectedContentType detected, Boolean accepted) {
  }

  private static int report(Magika detector, Path file, Options options, PrintStream out)
    throws IOException {
    DetectedContentType detected = detector.detectPath(file);
    Boolean accepted = options.allowed() == null ? null : VerificationResult.evaluate(detected, options.allowed())
      .accepted();
    if (options.json()) {
      out.writeBytes(JSON.writeValueAsBytes(new Output(file.toString(), detected, accepted)));
      out.write('\n');
    } else {
      String decision = accepted == null ? "" : accepted ? "\taccepted" : "\trejected";
      out.printf("%s\t%s\t%s%s%n", file, detected.label(),
        detected.mimeType() == null ? "-" : detected.mimeType(), decision);
    }
    return Boolean.FALSE.equals(accepted) ? 1 : 0;
  }
}
