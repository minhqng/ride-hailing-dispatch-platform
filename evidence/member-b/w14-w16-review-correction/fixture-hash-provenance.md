# F-03 — W13/W16 fixture hash provenance

Status: cause identified. No W13 fixture, seed, driver datum, timestamp or
algorithm was changed.

## 1. Exact values

| Size | W13 file SHA-256 | W13 embedded Hash | W13 EOL | W16 file SHA-256 | W16 embedded Hash | W16 EOL | Parsed equality |
|---:|---|---|---|---|---|---|---|
| 50 | `9a8e449c62b822fcbc2eda3c84c2b462dec170e21b6b3a9e002038e501bb8aed` | `79b39caffd180d8294d39865867532b3a38850767a07e31b96df77952cc8240b` | LF | `4fa5ab7309a9a1eb042a58303fc3869040b94d801a1c33fe7335295eb1cf6657` | `25e2c4488600b5115d4fb282b558d908a584022701aee2a921b771c536c53adf` | CRLF | equal excluding Hash |
| 100 | `9bba1f6082d0c6f228b678f8f9cf1c849d3acd2451c1f3cb0016c34e0f4fde44` | `2cf255183dcdf8139eb8618ca69e030050aa830c093e2ab37b4a35136d48ce38` | LF | `10b1240d802e78d3f0aba8d327514de1a6aebf4246b8d67170ffad1ee649690d` | `cced5ef1ddeac94654f006ea2ee15e74c3a14a3c47d5e0e4b1fcd5a4543fe35a` | CRLF | equal excluding Hash |
| 300 | `c712fb475306039c501b54cca3590ac0a6bd9899dc38e09013bf523a279712c2` | `440e99d75a14c058fc6116af5abb7ae6b23958ceef154be4ec9c2fb40190c164` | LF | `7ec0a18eb050c9762fa850c56fceefa3bf018f73baa592511da0407c13d55c67` | `fb227a423408739815f5ee19aaa4a00aa46b03169d446bb8cf1baa2ea49c5a73` | CRLF | equal excluding Hash |
| 500 | `2a2b6f278558804465c15ba173cf09bc13557fd2fac924f423e8cbbee53a2f13` | `9b601c491e926610a0f32bb434575e67392a6c217d2c461c81733be312ab71d8` | LF | `f99679dcbd76ffca609449bc9b090db658df447c798bfb4e158e5128ade91b71` | `e587d9a7a0826d377cc1ba54070526e7b4267da9da71e58d8018ff5f5f42a903` | CRLF | equal excluding Hash |

For every dataset the LF canonical hash equals the W13 embedded Hash and the
CRLF canonical hash equals the W16 embedded Hash. The reconstruction was
independently checked from the driver blocks; see the review evidence and the
recalculation command below.

## 2. What the Hash covers

The harness computes SHA-256 over the deterministic canonical JSON of
`{ seed, size, drivers }` (the progressive fixture builder in
`backend/tests/Matching.Tests/ProgressiveExperimentTests.cs`). The only
difference between the historical and current canonical bytes is newline
convention:

```text
LF canonical   -> 79b39caf… (W13)
CRLF canonical -> 25e2c448… (W16)
```

The parsed JSON objects, seeds, sizes, `evaluatedAtUtc` values, driver arrays,
field selection and ordering are identical after EOL normalization.

## 3. Claims that are now permitted

- Historical W13 and current W16 fixtures are **semantically equivalent after
  line-ending normalization**.
- The embedded Hash and raw file SHA-256 values differ because the canonical
  serialized bytes use LF versus CRLF.
- The original W13 frozen fixture remains valid for its LF bytes and recorded
  file SHA-256.
- The current W16 two runs are byte-identical to each other and reproduce the
  CRLF file SHA-256/embedded Hash.
- The compared driver content and primary non-timing metrics agree.

## 4. Claims that are withdrawn

- “Fixture hashes match W13 exactly.”
- “Driver arrays are byte-identical” without the EOL qualification.
- “Raw byte-for-byte reproduction across W13/W16” — the raw bytes differ by EOL.
- Any suggestion that the cause is unknown; the cause is LF-vs-CRLF
  canonicalization.

No W13 raw fixture was rewritten. No seed, datum, timestamp or algorithm was
changed. The deterministic current-tree experiment remains reproducible.
