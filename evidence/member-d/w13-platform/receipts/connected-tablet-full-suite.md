# Full presentation connected gate — LARGE-WINDOW receipt

COMMAND: ./gradlew.bat :presentation:connectedDebugAndroidTest --console=plain --no-daemon
WORKING_DIRECTORY: android/ (D-W13 worktree)
ENVIRONMENT: ANDROID_SERIAL=emulator-5556 (per-process env; shell state untouched)
DEVICE: emulator-5556 W13_API36_Tablet, API 36, wm 2560x1600 @320dpi, sw800dp, gesture navigation
EXIT_CODE: 0
RESULT: BUILD SUCCESSFUL in 14m 22s
TEST_COUNT: 109  FAILURES: 0  SKIPPED: 0
MEASURED_WINDOW: config sw800dp-w1280dp-h800dp-xlarge-land (recorded from device baseline before run)
NOTE: in-repo XML copy was superseded by the later focused per-class rerun (AGP clears the
connected-results directory per subsequent execution); counts above were read directly from
TEST-W13_API36_Tablet(AVD) - 16.xml immediately after completion (testsuites tests="109"
failures="0" errors="0" skipped="0", device property emulator-5556 on every suite).

----- gradle console (verified full retention) -----

> Task :domain:compileKotlin UP-TO-DATE
> Task :domain:compileJava NO-SOURCE
> Task :domain:classes UP-TO-DATE
> Task :presentation:checkDebugAndroidTestDuplicateClasses UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestAssets UP-TO-DATE
> Task :presentation:checkDebugAndroidTestAarMetadata UP-TO-DATE
> Task :presentation:compressDebugAndroidTestAssets UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestResources UP-TO-DATE
> Task :presentation:mergeExtDexDebugAndroidTest UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestManifest UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestNativeLibs UP-TO-DATE
> Task :presentation:processDebugAndroidTestManifest UP-TO-DATE
> Task :presentation:stripDebugAndroidTestDebugSymbols UP-TO-DATE
> Task :presentation:compileDebugKotlin UP-TO-DATE
> Task :presentation:compileDebugAndroidTestKotlin UP-TO-DATE
> Task :presentation:packageDebugAndroidTest UP-TO-DATE

> Task :presentation:connectedDebugAndroidTest
Running tests on devices: W13_API36_Tablet(AVD) - 16

BUILD SUCCESSFUL in 14m 22s
53 actionable tasks: 1 executed, 52 up-to-date
