# R-01 contrast repair

The previous independent device run found five strict ATF failures on API 36 1080×1920@420 dpi: three Login states and two Driver Trip states. It measured Login supporting text `#79747E` on `#F6F8FB` at about 4.28:1 and disabled Driver Trip text `#B2B5B9` on `#F6F8FB` at about 1.93:1.

The production light scheme now supplies `outline = #5F6368`, and Driver Trip's disabled outlined action explicitly uses the production `onSurfaceVariant` text role. The disabled action remains disabled. The relative-luminance calculation in `ColorContrastTest` exercises actual light/dark tokens and asserts at least 4.5:1; all four tests passed at source checkpoint `d76f6ef`. For `#5F6368` on `#F6F8FB`, the independently calculated ratio is about 5.69:1. The test also confirms that both original defective foregrounds fail the same threshold.

This token proof does not replace the five original device ATF cases. They are `NOT_RUN_NO_DEVICE`; no before/after screenshot or strict checker result on the failing profile is claimed for this repair.
