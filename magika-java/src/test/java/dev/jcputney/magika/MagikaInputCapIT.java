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

package dev.jcputney.magika;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.jcputney.magika.io.ByteWindowExtractor;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies the {@link MagikaBuilder#maxBufferBytes(long)} cap on caller-supplied
 * {@link InputStream}s. Default ({@link Long#MAX_VALUE}) preserves upstream-Python parity (no
 * cap); configured callers (Tika operators, anyone routing untrusted bytes) trade an OOM /
 * blocked-thread DoS for an {@link InvalidInputException}.
 */
@Tag("parity")
class MagikaInputCapIT {

  @Test
  void edgesMatchBytesAcrossBoundaries(
    @TempDir
    Path dir) throws Exception {
    Path file = dir.resolve("data");
    try (Magika m = Magika.create()) {
      for (int size : new int[] {0, 1, 7, 8, 4095, 4096, 4097, 8191, 8192, 8193, 12287, 12288, 65003}) {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        Files.write(file, bytes);
        MagikaResult expected = m.identifyBytes(bytes);
        assertThat(m.identifyPath(file)).isEqualTo(expected);
        InputStream fragmented = new ByteArrayInputStream(bytes) {
          @Override
          public synchronized int read(byte[] b, int off, int len) {
            return super.read(b, off, Math.min(17, len));
          }
        };
        assertThat(m.identifyStream(fragmented)).isEqualTo(expected);
        try (SeekableByteChannel ch = Files.newByteChannel(file)) {
          ch.position(3);
          assertThat(m.identifyChannel(ch)).isEqualTo(expected);
          assertThat(m.detectChannel(ch)).isEqualTo(m.detectBytes(bytes));
          assertThat(m.verifyChannel(ch, ExpectedContentTypes.IMAGE))
            .isEqualTo(m.verifyBytes(bytes, ExpectedContentTypes.IMAGE));
          assertThat(ch.position()).isEqualTo(3);
        }
      }
    }
  }

  @Test
  void rollingTailRetainsExactRawBytesAndHonorsLimit() throws Exception {
    byte[] bytes = new byte[100003];
    new Random(42).nextBytes(bytes);
    byte[] sample = ByteWindowExtractor.sample(new ByteArrayInputStream(bytes), 4096, bytes.length);
    assertThat(sample).hasSize(8192);
    assertThat(Arrays.copyOf(sample, 4096)).isEqualTo(Arrays.copyOf(bytes, 4096));
    assertThat(Arrays.copyOfRange(sample, 4096, 8192))
      .isEqualTo(Arrays.copyOfRange(bytes, bytes.length - 4096, bytes.length));
    CountingInputStream counted = new CountingInputStream(bytes);
    assertThatThrownBy(() -> ByteWindowExtractor.sample(counted, 4096, 9001))
      .isInstanceOf(InvalidInputException.class);
    assertThat(counted.totalRead()).isEqualTo(9002);
  }

  @Test
  void strippedLeadingBlockPreservesUtf8Fallback() {
    byte[] bytes = new byte[65536];
    Arrays.fill(bytes, (byte) ' ');
    bytes[4095] = (byte) 0xff;
    try (Magika m = Magika.create()) {
      assertThat(m.identifyStream(new ByteArrayInputStream(bytes))).isEqualTo(m.identifyBytes(bytes));
    }
  }

  @Test
  void identifyStream_default_cap_is_unlimited_and_preserves_parity() {
    // Default builder leaves maxBufferBytes at Long.MAX_VALUE (no cap).
    // 64 KiB of zeros is well under any practical cap; this asserts default behavior is
    // unchanged (the underlying byte[] reaches identifyInternal and the model runs).
    byte[] payload = new byte[64 * 1024];
    try (Magika m = Magika.create()) {
      MagikaResult r = m.identifyStream(new ByteArrayInputStream(payload));
      assertThat(r).isNotNull();
      assertThat(r.status()).isEqualTo(Status.OK);
    }
  }

  @Test
  void identifyStream_exceeding_cap_throws_InvalidInputException() {
    long cap = 1024L;
    byte[] payload = new byte[(int) cap + 1]; // one byte over the cap
    try (Magika m = Magika.builder().maxBufferBytes(cap).build()) {
      assertThatThrownBy(() -> m.identifyStream(new ByteArrayInputStream(payload)))
        .isInstanceOf(InvalidInputException.class)
        .hasMessageContaining("input exceeds maxBufferBytes=" + cap);
    }
  }

  @Test
  void identifyStream_at_cap_succeeds() {
    long cap = 4096L;
    byte[] payload = new byte[(int) cap]; // exactly at the cap
    try (Magika m = Magika.builder().maxBufferBytes(cap).build()) {
      MagikaResult r = m.identifyStream(new ByteArrayInputStream(payload));
      assertThat(r).isNotNull();
      assertThat(r.status()).isEqualTo(Status.OK);
    }
  }

  @Test
  void identifyStream_does_not_buffer_beyond_cap() {
    // Adversarial stream that tracks bytes read. With a 1 KiB cap, the library MUST stop reading
    // before consuming the full 16 KiB the stream is willing to provide — proves the cap actually
    // bounds the read and is not just a post-hoc size check.
    long cap = 1024L;
    CountingInputStream counting = new CountingInputStream(new byte[16 * 1024]);
    try (Magika m = Magika.builder().maxBufferBytes(cap).build()) {
      assertThatThrownBy(() -> m.identifyStream(counting))
        .isInstanceOf(InvalidInputException.class);
      assertThat(counting.totalRead()).isEqualTo(cap + 1);
    }
  }

  @Test
  void builder_rejects_zero_or_negative_cap() {
    assertThatThrownBy(() -> Magika.builder().maxBufferBytes(0L))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessageContaining("maxBufferBytes must be >= 1");
    assertThatThrownBy(() -> Magika.builder().maxBufferBytes(-1L))
      .isInstanceOf(IllegalArgumentException.class);
  }

  /** Tracks bytes pulled from the underlying buffer so the test can assert early termination. */
  private static final class CountingInputStream extends InputStream {

    private final byte[] data;
    private int position;
    private long totalRead;

    CountingInputStream(byte[] data) {
      this.data = data;
    }

    long totalRead() {
      return totalRead;
    }

    @Override
    public int read() {
      if (position >= data.length) {
        return -1;
      }
      totalRead++;
      return data[position++] & 0xFF;
    }

    @Override
    public int read(byte[] dst, int off, int len) throws IOException {
      if (position >= data.length) {
        return -1;
      }
      int n = Math.min(len, data.length - position);
      System.arraycopy(data, position, dst, off, n);
      position += n;
      totalRead += n;
      return n;
    }
  }
}
