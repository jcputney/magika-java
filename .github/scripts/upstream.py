"""Read-only drift checks against Google Magika assets and the installed Python oracle."""
import argparse
import json
import sys
import urllib.request
from catalog import fixtures, model, registry, rows


def check_assets():
    def fetch(path):
        url = f"https://raw.githubusercontent.com/google/magika/{revision}/assets/{path}"
        with urllib.request.urlopen(url, timeout=60) as response:
            return response.read()

    with urllib.request.urlopen("https://api.github.com/repos/google/magika/commits/main",
                                timeout=30) as response:
        revision = json.load(response)["sha"]
    print("Comparing google/magika", revision)
    if fetch("active_model.txt").decode().strip() != model.name:
        yield "Active model changed"
    for name in ("model.onnx", "config.min.json"):
        if fetch(f"models/{model.name}/{name}") != (model / name).read_bytes():
            yield f"{name} changed"
    remote = json.loads(fetch("content_types_kb.min.json"))
    local = rows(registry.read_bytes())
    for label in sorted(local.keys() | remote.keys()):
        if label not in local or label not in remote or any(
            remote[label].get(k) != v for k, v in local[label].items() if k != "label"
        ):
            yield f"Metadata changed for {label}"


def check_predictions():
    from importlib.metadata import version
    from magika import Magika, PredictionMode
    print("Comparing Python Magika", version("magika"))
    default = Magika()
    modes = {"best-guess-": Magika(prediction_mode=PredictionMode.BEST_GUESS),
             "medium-confidence-": Magika(prediction_mode=PredictionMode.MEDIUM_CONFIDENCE)}
    cases = sorted(fixtures.rglob("*.expected.json"))
    if not cases:
        raise ValueError("No fixtures discovered")
    for sidecar in cases:
        path = sidecar.with_name(sidecar.name.removesuffix(".expected.json"))
        detector = next((m for prefix, m in modes.items() if path.name.startswith(prefix)), default)
        expected = json.loads(sidecar.read_bytes())
        result = detector.identify_path(path)
        pred = result.prediction
        want = (expected["status"], expected["dl"]["label"], expected["output"]["label"],
                expected["output"]["overwriteReason"])
        got = (result.status.value, pred.dl.label.value, pred.output.label.value,
               pred.overwrite_reason.value.upper())
        if want != got or not abs(expected["score"] - pred.score) < 1e-4:
            yield f"{path}: {want} vs {got}, scores {expected['score']} vs {pred.score}"
    print("Checked", len(cases), "fixtures")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("check", choices=["assets", "predictions"])
    changes = list(check_assets() if parser.parse_args().check == "assets" else check_predictions())
    for change in changes:
        print(change)
    print(len(changes), "differences")
    sys.exit(bool(changes))
