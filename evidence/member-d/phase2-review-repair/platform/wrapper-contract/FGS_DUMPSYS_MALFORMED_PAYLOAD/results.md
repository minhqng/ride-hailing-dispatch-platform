# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| FGS_DUMPSYS_MALFORMED_PAYLOAD | exit 0 without the services header is MALFORMED_OUTPUT | PASS | 0 |  | 0.87 |
