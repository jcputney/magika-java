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

package dev.jcputney.magika.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.jcputney.magika.ModelLoadException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class MagikaConfigLoaderTest {

  @Test
  void loads_minimal_config() {
    ThresholdConfig cfg = MagikaConfigLoader.loadThresholdConfig(
      "/dev/jcputney/magika/config-minimal.json");

    assertThat(cfg.begSize()).isEqualTo(1024);
    assertThat(cfg.midSize()).isZero();
    assertThat(cfg.endSize()).isEqualTo(1024);
    assertThat(cfg.blockSize()).isEqualTo(4096);
    assertThat(cfg.paddingToken()).isEqualTo(256);
    assertThat(cfg.minFileSizeForDl()).isEqualTo(8);
    assertThat(cfg.mediumConfidenceThreshold()).isEqualTo(0.5);
    assertThat(cfg.useInputsAtOffsets()).isFalse();
    assertThat(cfg.versionMajor()).isEqualTo(3);
    assertThat(cfg.targetLabelsSpace()).contains("html", "randombytes", "randomtxt", "markdown");
    assertThat(cfg.thresholds()).containsEntry("markdown", 0.75);
    assertThat(cfg.overwriteMap()).containsEntry("randombytes", "unknown");
    assertThat(cfg.overwriteMap()).containsEntry("randomtxt", "txt");
  }

  @Test
  void tolerates_unknown_properties() {
    // CFG-05: FAIL_ON_UNKNOWN_PROPERTIES=false — upstream can add fields without breaking us.
    ThresholdConfig cfg = MagikaConfigLoader.loadThresholdConfig(
      "/dev/jcputney/magika/config-extra-field.json");

    assertThat(cfg.begSize()).isEqualTo(1024);
    assertThat(cfg.versionMajor()).isEqualTo(3);
  }

  @Test
  void rejects_missing_required_primitive() {
    // CFG-05: FAIL_ON_NULL_FOR_PRIMITIVES=true — missing min_file_size_for_dl must fail loudly.
    assertThatThrownBy(() -> MagikaConfigLoader.loadThresholdConfig(
      "/dev/jcputney/magika/config-missing-primitive.json"))
      .isInstanceOf(ModelLoadException.class)
      .hasMessageContaining("min_file_size_for_dl");
  }

  @Test
  void parameters_flag_preserves_record_component_names_for_jackson() {
    // CFG-03: -parameters compile flag must be active so Jackson can bind record components by
    // name. If the flag is missing, javac erases constructor parameter names to synthetic
    // "arg0", "arg1", ... placeholders and Jackson silently misses every field.
    RecordComponent[] components = ThresholdConfig.class.getRecordComponents();
    assertThat(components)
      .as("ThresholdConfig must have record components (sanity check)")
      .isNotEmpty();

    boolean anySynthetic = Arrays.stream(components)
      .map(RecordComponent::getName)
      .anyMatch(name -> name.matches("arg\\d+"));

    assertThat(anySynthetic)
      .as(
        "At least one ThresholdConfig record component has a synthetic name (arg0, arg1, …). "
          + "This means the -parameters compiler flag is NOT active — "
          + "add <parameters>true</parameters> to maven-compiler-plugin configuration. "
          + "Without it Jackson cannot bind record fields by name and config loading silently "
          + "produces zero-value records.")
      .isFalse();
  }

  @Test
  void missing_resource_throws_model_load() {
    assertThatThrownBy(() -> MagikaConfigLoader.loadThresholdConfig(
      "/dev/jcputney/magika/does-not-exist.json"))
      .isInstanceOf(ModelLoadException.class)
      .hasMessageContaining("does-not-exist.json");
  }

  @Test
  void bundled_registry_covers_model_labels_and_refreshed_mime_types() {
    String root = "/dev/jcputney/magika/models/standard_v3_3/";
    ContentTypeRegistry registry = MagikaConfigLoader.loadRegistry(root + "content_types_kb.json");
    ThresholdConfig config = MagikaConfigLoader.loadThresholdConfig(root + "config.min.json");

    assertThat(registry.byLabel()).hasSize(480);
    assertThat(registry.byLabel().keySet()).containsAll(config.targetLabelsSpace());
    assertThat(registry.get("sqlite").mimeType()).isEqualTo("application/vnd.sqlite3");
    assertThat(registry.get("rar").mimeType()).isEqualTo("application/vnd.rar");
    assertThat(registry.get("tsv").mimeType()).isEqualTo("text/tab-separated-values");
    assertThat(registry.get("emf").mimeType()).isEqualTo("image/emf");
    assertThat(registry.get("ocaml").mimeType()).isEqualTo("text/ocaml");
    assertThat(registry.get("xlsb").mimeType())
      .isEqualTo("application/vnd.ms-excel.sheet.binary.macroEnabled.12");
    assertThat(registry.get("proteindb").mimeType()).isNull();
  }

  @Test
  void loads_content_types_registry() {
    ContentTypeRegistry registry = MagikaConfigLoader.loadRegistry(
      "/dev/jcputney/magika/content-types-minimal.json");

    assertThat(registry.get("html").isText()).isTrue();
    assertThat(registry.get("html").mimeType()).isEqualTo("text/html");
    assertThat(registry.get("zip").isText()).isFalse();
    // Missing label returns UNDEFINED sentinel (never null).
    assertThat(registry.get("nope")).isSameAs(ContentTypeInfo.UNDEFINED);
  }
}
