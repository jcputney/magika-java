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

package dev.jcputney.magika.tika;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("parity")
class MagikaTikaDetectorIT {

  private static final Path CORE_FIXTURES = Path.of("../magika-java/src/test/resources/fixtures");

  @Test
  void tika4_preserves_input_and_treats_metadata_as_read_only() throws Exception {
    byte[] bytes = Files.readAllBytes(CORE_FIXTURES.resolve("images/sample.png"));
    Metadata metadata = new Metadata();
    metadata.set("title", "original");
    try (MagikaTikaDetector detector = new MagikaTikaDetector();
      TikaInputStream input = TikaInputStream.get(bytes)) {
      assertThat(detector.detect(input, metadata, new ParseContext()))
        .isEqualTo(MediaType.image("png"));
      assertThat(input.readAllBytes()).isEqualTo(bytes);
      assertThat(metadata.names()).containsExactly("title");
      assertThat(metadata.get("title")).isEqualTo("original");
    }
  }

  @Test
  void tika4_returns_octet_stream_for_missing_or_empty_input() throws Exception {
    try (MagikaTikaDetector detector = new MagikaTikaDetector();
      TikaInputStream empty = TikaInputStream.get(new byte[0])) {
      assertThat(detector.detect(null, new Metadata(), new ParseContext()))
        .isEqualTo(MediaType.OCTET_STREAM);
      assertThat(detector.detect(empty, new Metadata(), new ParseContext()))
        .isEqualTo(MediaType.OCTET_STREAM);
    }
  }

  @Test
  void tika4_restores_position_on_limit_failure() throws Exception {
    byte[] bytes = new byte[16384];
    bytes[0] = 42;
    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().maxInputBytes(8).build();
      TikaInputStream input = TikaInputStream.get(bytes)) {
      assertThatThrownBy(() -> detector.detect(input, new Metadata(), new ParseContext()))
        .isInstanceOf(IOException.class).hasMessageContaining("maxInputBytes=8");
      assertThat(input.read()).isEqualTo(42);
    }
  }

  @Test
  void limit_failure_preserves_a_secondary_reset_failure() throws Exception {
    byte[] payload = new byte[16384];
    int limit = 8;
    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().maxInputBytes(limit).build();
      FilterInputStream input = new FilterInputStream(new ByteArrayInputStream(payload)) {
        @Override
        public synchronized void reset() throws IOException {
          throw new IOException("reset failed");
        }
      }) {
      assertThatThrownBy(() -> detector.detect(input, new Metadata()))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("maxInputBytes=8")
        .hasSuppressedException(new IOException("reset failed"));
      // Reset failed, so the remaining bytes reveal exactly how far the detector read.
      assertThat(payload.length - input.available()).isEqualTo(limit + 1);
    }
  }

  @Test
  void detects_known_png_and_emits_metadata() throws Exception {
    byte[] bytes = Files.readAllBytes(CORE_FIXTURES.resolve("images/sample.png"));
    Metadata metadata = new Metadata();

    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().build()) {
      MediaType mediaType = detector.detect(new ByteArrayInputStream(bytes), metadata);

      assertThat(mediaType).isEqualTo(MediaType.image("png"));
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_STATUS)).isEqualTo("ok");
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_LABEL)).isEqualTo("png");
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_MIME)).isEqualTo("image/png");
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_GROUP)).isEqualTo("image");
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_VERSION)).isEqualTo("v3_3");
    }
  }

  @Test
  void detect_resets_mark_supported_streams() throws Exception {
    byte[] bytes = Files.readAllBytes(CORE_FIXTURES.resolve("images/sample.png"));
    ByteArrayInputStream input = new ByteArrayInputStream(bytes);

    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().build()) {
      detector.detect(input, new Metadata());
    }

    assertThat(input.read()).isEqualTo(Byte.toUnsignedInt(bytes[0]));
  }

  @Test
  void empty_detection_returns_null_by_default_but_still_emits_metadata() throws Exception {
    Metadata metadata = new Metadata();

    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().build()) {
      MediaType mediaType = detector.detect(new ByteArrayInputStream(new byte[0]), metadata);

      assertThat(mediaType).isNull();
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_STATUS)).isEqualTo("ok");
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_LABEL)).isEqualTo("empty");
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_MIME)).isEqualTo("inode/x-empty");
    }
  }

  @Test
  void unknown_handling_can_return_octet_stream() throws Exception {
    try (MagikaTikaDetector detector = MagikaTikaDetector.builder()
      .unknownHandling(MagikaTikaDetector.UnknownHandling.OCTET_STREAM)
      .build()) {
      MediaType mediaType = detector.detect(new ByteArrayInputStream(new byte[0]), new Metadata());

      assertThat(mediaType).isEqualTo(MediaType.OCTET_STREAM);
    }
  }

  @Test
  void metadata_emission_can_be_disabled() throws Exception {
    Metadata metadata = new Metadata();
    byte[] bytes = Files.readAllBytes(CORE_FIXTURES.resolve("images/sample.png"));

    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().emitMetadata(false).build()) {
      MediaType mediaType = detector.detect(new ByteArrayInputStream(bytes), metadata);

      assertThat(mediaType).isEqualTo(MediaType.image("png"));
      assertThat(metadata.get(MagikaTikaDetector.MAGIKA_LABEL)).isNull();
    }
  }

  @Test
  void exceeding_maxInputBytes_throws_IOException_wrapping_size_message() throws Exception {
    long cap = 1024L;
    byte[] payload = new byte[(int) cap + 16];
    Metadata metadata = new Metadata();

    try (MagikaTikaDetector detector = MagikaTikaDetector.builder()
      .maxInputBytes(cap)
      .build()) {
      assertThatThrownBy(() -> detector.detect(new ByteArrayInputStream(payload), metadata))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("input exceeds maxInputBytes=" + cap);
    }
  }

  @Test
  void default_maxInputBytes_does_not_truncate() throws Exception {
    byte[] bytes = Files.readAllBytes(CORE_FIXTURES.resolve("images/sample.png"));
    Metadata metadata = new Metadata();

    try (MagikaTikaDetector detector = MagikaTikaDetector.builder().build()) {
      MediaType mediaType = detector.detect(new ByteArrayInputStream(bytes), metadata);
      assertThat(mediaType).isEqualTo(MediaType.image("png"));
    }
  }

  @Test
  void builder_rejects_zero_or_negative_maxInputBytes() {
    assertThatThrownBy(() -> MagikaTikaDetector.builder().maxInputBytes(0L))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessageContaining("maxInputBytes must be >= 1");
  }
}
