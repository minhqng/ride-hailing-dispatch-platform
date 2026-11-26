# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| FGS_DUMPSYS_MALFORMED_EMPTY | exit 0 with empty body is MALFORMED_OUTPUT, never absence | PASS | 0 |  | 0.84 |
