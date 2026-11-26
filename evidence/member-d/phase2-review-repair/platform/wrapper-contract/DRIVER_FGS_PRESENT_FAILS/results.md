# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| DRIVER_FGS_PRESENT_FAILS | observed location FGS fails the driver gate, cleanup still runs | PASS | 0 | 1 | 30.62 |
