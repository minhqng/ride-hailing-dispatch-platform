# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| FGS_DUMPSYS_TIMEOUT | wedged dumpsys is COMMAND_TIMEOUT, never absence | PASS | 0 |  | 1.56 |
