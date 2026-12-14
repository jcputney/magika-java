# Upstream compatibility

The [weekly workflow](../.github/workflows/upstream.yml) compares the active
model, binary, configuration and Java metadata fields against a single
Google Magika revision. It also replays the committed fixtures with the
latest stable Python release. A difference fails the check for review.
Pull requests check the pinned Python oracle and report registry changes.
Neither workflow updates the model or rewrites the expected answers.

From the repository root, run

```sh
python3 .github/scripts/catalog.py
python3 .github/scripts/catalog.py --base v0.5.0
python3 .github/scripts/upstream.py assets
uv run --no-project --python 3.12 --with magika==1.0.3 --with onnxruntime==1.32.0 python .github/scripts/upstream.py predictions
uv run --no-project --python 3.12 --with magika==2.0.0rc0 python .github/scripts/upstream.py predictions
```

## Magika 2.0 investigation, 2026-12-14

Replaying 130 fixtures on Linux x86-64 against the Python 1.0.3 sidecars
gave zero differences on 1.0.3 and **61 differences on 2.0.0rc0**, including
13 changed final labels. The check compares status, raw and final labels,
overwrite reason and absolute score error below 0.0001. It deliberately
exits nonzero for the release candidate.

The [2.0.0rc0 release notes](https://github.com/google/magika/blob/90e8d6fe2488e3b32efaacd85a278846f5c89303/python/CHANGELOG.md)
describe a Rust engine with native resolvers and tract inference. The
`standard_v3_3` model bytes remain identical. In 60 of the 61 differing
cases the RC returned an undefined raw model label. For example, the WOFF2
header went from WOFF to WOFF2 and the truncated PNG went from PNG to
unknown. The RC may bypass inference entirely. These measurements describe
this regression corpus and do not estimate accuracy on arbitrary files.

Keep the 1.x contract for 0.6.0. A model binary refresh alone cannot provide
2.0 behavior. Before selecting a new default, prototype an opt-in Rust backend
and compare final labels, resolver vetoes, cold start, native distribution
size and supported operating systems. A Java resolver port avoids extra
native binaries but would require maintaining each format rule and its
ordering. A hybrid would still need independent fixtures for disagreements.
Keep resolver-only labels distinct from the 214 model labels and expose
the detection stage before promising parity with a 2.x release.
