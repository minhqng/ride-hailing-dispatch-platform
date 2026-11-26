# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| FGS_DUMPSYS_EXIT_NONZERO | nonzero dumpsys exit is ADB_ERROR with the code visible | PASS | 0 |  | 0.64 |
