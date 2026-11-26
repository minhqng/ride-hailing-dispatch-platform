# R-02 resize setup and proof status

The prior independent API 36 1080×1920@420 dpi run timed out in both Rider Home resize identities because the requested window change did not produce the expected configuration width. The source previously toggled between fixed sizes `1080x2400` and `1200x2000`, which can fail to create a meaningful width transition on another physical profile.

The test now reads the actual effective display size, derives a distinct width (for example 1080→810 while retaining 1920 height), rejects a no-op resize before issuing `wm size`, asserts the requested override was applied, and fails if cleanup does not converge. A dedicated negative control requests the current size and requires rejection without changing the display. The existing tests still observe production Activity/recovery behavior and business mutation counts; the instrumentation Kotlin compiled at the source checkpoint.

The two original resize identities and the negative control are `NOT_RUN_NO_DEVICE` on both the failing portrait and historical landscape profiles. Source compilation is not a device proof; the API 36 connected campaign remains required.
