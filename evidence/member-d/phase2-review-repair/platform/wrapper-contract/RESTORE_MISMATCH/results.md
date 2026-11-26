# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| RESTORE_MISMATCH | harness exit 2; successful command, wrong readback | PASS | 0 | 2 | 28.46 |
