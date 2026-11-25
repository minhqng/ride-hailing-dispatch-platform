# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| DRIVER_FGS_DUMPSYS_TIMEOUT_FAILS | wedged dumpsys fails the driver gate as COMMAND_TIMEOUT | PASS | 0 | 1 | 49.62 |
