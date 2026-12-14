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

package dev.jcputney.magika.io;

import dev.jcputney.magika.InvalidInputException;
import dev.jcputney.magika.config.ThresholdConfig;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Turns an {@link InputSource} into the concatenated {@code beg + mid + end} int[] tensor
 * expected by {@code InferenceEngine.run(...)} (IO-02, IO-04). Algorithm mirrors upstream Python
 * feature extraction in {@code magika.py:_extract_features_from_seekable} verbatim — see
 * {@code docs/algorithm-notes.md} §"Small-file branches" (worked N=3000 walkthrough) and
 * §"Stream handling" (D-09 all-slices buffering contract).
 *
 * <p><strong>Strip-then-window:</strong> {@link ByteStrip} is applied to the raw block BEFORE
 * slicing to {@code beg_size} / {@code end_size}. Reversing the order silently breaks parity on
 * any file whose first/last bytes happen to be in the strip set.
 *
 * <p><strong>Zero String conversion (IO-04):</strong> operates end-to-end on {@code byte[]}.
 * Signed bytes are widened to unsigned ints via {@code (b & 0xFF)} for the model's
 * {@code [0, 256]} token vocabulary.
 *
 * <p><strong>Stream buffer-all-slices (D-09):</strong> for {@link StreamInput}, the full stream
 * (or at minimum enough bytes to cover the first block and the trailing block) must be buffered
 * — an implementation that reads only {@code beg_size} bytes silently breaks parity on
 * tail-signal formats (ZIP end-of-central-directory, TAR trailer, PDF {@code %%EOF}).
 */
public final class ByteWindowExtractor {

  private ByteWindowExtractor() {
    // utility class
  }

  /**
   * Extract the 2048-int tensor row (for {@code standard_v3_3}) from {@code src}, using
   * {@code cfg}'s window sizes and padding token. Throws {@link IOException} on underlying
   * filesystem / stream read failure; callers in the facade layer (Plan 5) translate to
   * {@code InvalidInputException} / {@code InferenceException}.
   */
  public static int[] extract(InputSource src, ThresholdConfig cfg) throws IOException {
    int totalLen = cfg.begSize() + cfg.midSize() + cfg.endSize();
    int[] tokens = new int[totalLen];

    if (src instanceof BytesInput b) {
      return buildFromBytes(b.bytes(), cfg, tokens);
    }
    if (src instanceof PathInput p) {
      return buildFromPath(p.path(), cfg, tokens);
    }
    if (src instanceof StreamInput s) {
      return buildFromBytes(sample(s.stream(), cfg.blockSize(), Long.MAX_VALUE), cfg, tokens);
    }
    throw new IllegalStateException("unreachable: unknown InputSource kind");
  }

  private static int[] buildFromBytes(byte[] bytes, ThresholdConfig cfg, int[] tokens) {
    int n = bytes.length;
    int bytesNumToRead = Math.min(cfg.blockSize(), n);
    int endReadOffset = Math.max(0, n - bytesNumToRead);
    fillBegTokens(bytes, 0, bytesNumToRead, cfg, tokens);
    fillMidTokens(cfg, tokens);
    fillEndTokens(bytes, endReadOffset, bytesNumToRead, cfg, tokens);
    return tokens;
  }

  private static int[] buildFromPath(Path path, ThresholdConfig cfg, int[] tokens)
    throws IOException {
    try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
      return buildFromBytes(sample(ch, cfg.blockSize()), cfg, tokens);
    }
  }

  /**
   * Keep the first and last raw blocks. The bundled model has no middle window.
   * Preserve short inputs verbatim for the small-file and UTF-8 fallback branches.
   */
  public static byte[] sample(InputStream stream, int block, long limit) throws IOException {
    byte[] edges = new byte[2 * block];
    int initial = (int) Math.min(limit, edges.length);
    int used = fill(stream, edges, initial);
    if (used < initial) {
      return Arrays.copyOf(edges, used);
    }
    long remaining = limit - used;
    byte[] next = new byte[block];
    while (remaining > 0) {
      int requested = (int) Math.min(remaining, block);
      int n = fill(stream, next, requested);
      if (n == 0) {
        return edges;
      }
      // A complete block replaces the tail. For a partial last block, keep its overlap.
      System.arraycopy(edges, block + n, edges, block, block - n);
      System.arraycopy(next, 0, edges, edges.length - n, n);
      if (n < requested) {
        return edges;
      }
      remaining -= n;
    }
    if (stream.read() != -1) {
      throw new InvalidInputException("input exceeds maxBufferBytes=" + limit);
    }
    return used == edges.length ? edges : Arrays.copyOf(edges, used);
  }

  private static int fill(InputStream stream, byte[] bytes, int requested) throws IOException {
    int used = 0;
    while (used < requested) {
      int n = stream.read(bytes, used, requested - used);
      if (n < 0) {
        break;
      }
      if (n == 0) {
        throw new IOException("no progress reading stream");
      }
      used += n;
    }
    return used;
  }

  /** Read the whole logical file's edges and restore the caller's channel position. */
  public static byte[] sample(SeekableByteChannel channel, int block) throws IOException {
    long original = channel.position();
    try (java.io.Closeable restore = () -> channel.position(original)) {
      long size = channel.size();
      byte[] edges = new byte[(int) Math.min(2L * block, size)];
      channel.position(0);
      if (size <= edges.length) {
        readFully(channel, ByteBuffer.wrap(edges));
      } else {
        readFully(channel, ByteBuffer.wrap(edges, 0, block));
        channel.position(size - block);
        readFully(channel, ByteBuffer.wrap(edges, block, block));
      }
      return edges;
    }
  }

  private static void readFully(SeekableByteChannel ch, ByteBuffer buf) throws IOException {
    int zeroProgressCount = 0;
    while (buf.hasRemaining()) {
      int read = ch.read(buf);
      if (read < 0) {
        throw new EOFException("channel ended before its reported size");
      }
      if (read == 0) {
        if (++zeroProgressCount >= READ_NO_PROGRESS_LIMIT) {
          throw new IOException(
            "no progress reading channel after "
              + READ_NO_PROGRESS_LIMIT
              + " zero-byte reads at position "
              + ch.position());
        }
      } else {
        zeroProgressCount = 0;
      }
    }
  }

  private static final int READ_NO_PROGRESS_LIMIT = 8;

  private static void fillBegTokens(
    byte[] raw, int offset, int length, ThresholdConfig cfg, int[] tokens) {
    int begSize = cfg.begSize();
    int padding = cfg.paddingToken();
    // Step: lstrip the raw block BEFORE windowing (strip-then-window per IO-02).
    int stripCount = ByteStrip.leadingStripCount(raw, offset, length);
    int start = offset + stripCount;
    int available = length - stripCount;
    int copyLen = Math.min(begSize, available);
    for (int i = 0; i < copyLen; i++) {
      tokens[i] = raw[start + i] & 0xFF;
    }
    for (int i = copyLen; i < begSize; i++) {
      tokens[i] = padding;
    }
  }

  private static void fillMidTokens(ThresholdConfig cfg, int[] tokens) {
    int begSize = cfg.begSize();
    int midSize = cfg.midSize();
    int padding = cfg.paddingToken();
    for (int i = 0; i < midSize; i++) {
      tokens[begSize + i] = padding;
    }
  }

  private static void fillEndTokens(
    byte[] raw, int offset, int length, ThresholdConfig cfg, int[] tokens) {
    int begSize = cfg.begSize();
    int midSize = cfg.midSize();
    int endSize = cfg.endSize();
    int padding = cfg.paddingToken();
    // Step: rstrip the raw block BEFORE windowing.
    int stripCount = ByteStrip.trailingStripCount(raw, offset, length);
    int available = length - stripCount;
    int copyLen = Math.min(endSize, available);
    // Left-pad end window with padding token, right-fill with stripped-end bytes.
    int padCount = endSize - copyLen;
    int endBase = begSize + midSize;
    for (int i = 0; i < padCount; i++) {
      tokens[endBase + i] = padding;
    }
    // Source bytes: last `copyLen` bytes of the stripped range (raw[offset..offset+available)).
    int srcStart = offset + available - copyLen;
    for (int i = 0; i < copyLen; i++) {
      tokens[endBase + padCount + i] = raw[srcStart + i] & 0xFF;
    }
  }
}
