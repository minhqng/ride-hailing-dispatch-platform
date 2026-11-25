# Host wrapper contract results

Runtime: 
5.1.26100.9711

Fake ADB only; no Android lifecycle or backend proof.

| Case | Expected | Result | Test exit | Harness/native exit | Seconds |
| --- | --- | --- | ---: | ---: | ---: |
| FGS_FOREGROUND_FACTS_NON_FOREGROUND | ServiceRecord without isForeground=true never confirms legality | PASS | 0 |  | 0.09 |
