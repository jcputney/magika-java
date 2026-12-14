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

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
class MainTest {
  private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

  private int run(String... args) {
    return Main.run(args, new PrintStream(stdout), new PrintStream(stderr));
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  void followsOnlyTheRequestedDirectoryLink(
    @TempDir
    Path dir) throws Exception {
    Path data = Files.createDirectory(dir.resolve("data"));
    Files.writeString(data.resolve("sample.txt"), "text");
    Files.createSymbolicLink(data.resolve("loop"), data);
    Path link = Files.createSymbolicLink(dir.resolve("link"), data);
    assertThat(run("identify", "--recursive", link.toString())).isZero();
    assertThat(stdout.toString().lines().toList()).hasSize(1);
    assertThat(stdout.toString()).contains("sample.txt");
  }

  @Test
  void recursiveJsonIsOneObjectPerFile(
    @TempDir
    Path dir) throws Exception {
    Path file = Files.createDirectory(dir.resolve("nested")).resolve("café name.txt");
    Files.writeString(file, "text");
    String[] args = {"identify", "--recursive", "--json", dir.toString()};
    PrintStream console = new PrintStream(stdout, true, StandardCharsets.ISO_8859_1);
    assertThat(Main.run(args, console, new PrintStream(stderr))).isZero();
    assertThat(stdout.toString(StandardCharsets.UTF_8)).endsWith("\n");
    var result = new ObjectMapper().readTree(stdout.toByteArray());
    assertThat(result.path("path").asText()).isEqualTo(file.toString());
    assertThat(result.at("/detected/mimeType").asText()).isEqualTo("text/plain");
    assertThat(stderr.size()).isZero();
  }

  @Test
  void verificationAndInputErrors(
    @TempDir
    Path dir) throws Exception {
    String file = Files.writeString(dir.resolve("sample"), "text").toString();
    assertThat(run("verify", "--allow", "image/png,text/plain", file)).isZero();
    assertThat(run("verify", "--allow", "image/png", file)).isEqualTo(1);
    assertThat(run("verify", "--allow", "image/png", file + ".missing", file)).isEqualTo(2);
    assertThat(stdout.toString()).contains("accepted", "rejected");
    assertThat(stderr.toString()).contains(".missing");
  }

  @Test
  void invalidArguments() {
    assertThat(run("verify", "file")).isEqualTo(2);
    assertThat(run("identify", "--allow", "text/plain", "file")).isEqualTo(2);
    assertThat(run("verify", "--allow", "image/*", "file")).isEqualTo(2);
    assertThat(run("identify", "--unknown")).isEqualTo(2);
    assertThat(run("--help")).isZero();
  }
}
