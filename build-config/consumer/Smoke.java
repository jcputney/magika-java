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

import dev.jcputney.magika.ExpectedContentTypes;
import dev.jcputney.magika.Magika;
import dev.jcputney.magika.tika.MagikaTikaDetector;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ServiceLoader;
import org.apache.tika.detect.Detector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;

class Smoke {
  public static void main(String[] args) throws Exception {
    Path png = Path.of(args[0]);
    try (Magika magika = Magika.create();
        var channel = Files.newByteChannel(png);
        MagikaTikaDetector detector = (MagikaTikaDetector) ServiceLoader.load(Detector.class)
            .stream().filter(p -> p.type() == MagikaTikaDetector.class).findFirst().orElseThrow().get()) {
      if (!magika.verifyChannel(channel, ExpectedContentTypes.IMAGE).accepted()
          || !magika.detectPath(png).mimeType().equals("image/png")) {
        throw new AssertionError("Core PNG detection failed");
      }
      var input = new ByteArrayInputStream(Files.readAllBytes(png));
      if (!MediaType.image("png").equals(detector.detect(input, new Metadata()))) {
        throw new AssertionError("Tika PNG detection failed");
      }
    }
  }
}
