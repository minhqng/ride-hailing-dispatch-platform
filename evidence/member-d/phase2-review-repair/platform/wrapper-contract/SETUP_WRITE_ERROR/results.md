# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| SETUP_WRITE_ERROR | harness exit 1; restoration runs after uncertain setup write | PASS | 0 | 1 | 5.19 |
