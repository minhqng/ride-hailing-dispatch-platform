# Full presentation connected gate — PHONE receipt

COMMAND: ./gradlew.bat :presentation:connectedDebugAndroidTest --console=plain --no-daemon
WORKING_DIRECTORY: android/ (D-W13 worktree)
ENVIRONMENT: ANDROID_SERIAL=emulator-5554 (per-process env; shell state untouched)
DEVICE: emulator-5554 Pixel_8, API 36, wm 1080x2400 @420dpi, sw411dp, gesture navigation
EXIT_CODE: 0
RESULT: BUILD SUCCESSFUL in 12m 52s
TEST_COUNT: 109  FAILURES: 0  SKIPPED: 0
SUITE: 85 baseline presentation connected tests + 24 platform-behavior tests (D-W13-08/09/10)

----- gradle console (verified full retention) -----

WARNING: A restricted method in java.lang.System has been called
WARNING: java.lang.System::load has been called by net.rubygrapefruit.platform.internal.NativeLibraryLoader in an unnamed module (file:<redacted local gradle user home>/wrapper/dists/gradle-9.6.0-bin/42k10rwplmzkhuboz9kdazi7s/gradle-9.6.0/lib/native-platform-0.22-milestone-29.jar)
WARNING: Use --enable-native-access=ALL-UNNAMED to avoid a warning for callers in this module
WARNING: Restricted methods will be blocked in a future release unless native access is enabled

To honour the JVM settings for this build a single-use Daemon process will be forked.
Daemon will be stopped at the end of the build
Calculating task graph as configuration cache cannot be reused because environment variable 'CI' has changed.
> Task :presentation:generateDebugAssets UP-TO-DATE
> Task :presentation:generateDebugAndroidTestAssets UP-TO-DATE
> Task :domain:checkKotlinGradlePluginConfigurationErrors SKIPPED
> Task :presentation:preBuild UP-TO-DATE
> Task :presentation:preDebugAndroidTestBuild UP-TO-DATE
> Task :presentation:preDebugBuild UP-TO-DATE
> Task :domain:processResources NO-SOURCE
> Task :presentation:javaPreCompileDebug UP-TO-DATE
> Task :presentation:extractDeepLinksDebug UP-TO-DATE
> Task :presentation:generateDebugAndroidTestResources UP-TO-DATE
> Task :presentation:mapDebugSourceSetPaths UP-TO-DATE
> Task :presentation:writeDebugAarMetadata UP-TO-DATE
> Task :presentation:generateDebugResources UP-TO-DATE
> Task :presentation:generateDebugAndroidTestGlobalSynthetics UP-TO-DATE
> Task :presentation:mergeDebugAssets UP-TO-DATE
> Task :presentation:processDebugAndroidTestNavigationResources UP-TO-DATE
> Task :presentation:processDebugNavigationResources UP-TO-DATE
> Task :presentation:desugarDebugAndroidTestFileDependencies UP-TO-DATE
> Task :presentation:writeDebugAndroidTestSigningConfigVersions UP-TO-DATE
> Task :presentation:validateSigningDebugAndroidTest UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestJniLibFolders UP-TO-DATE
> Task :presentation:processDebugManifest UP-TO-DATE
> Task :presentation:compileDebugAndroidTestNavigationResources UP-TO-DATE
> Task :presentation:packageDebugResources UP-TO-DATE
> Task :presentation:packageDebugAndroidTestResources UP-TO-DATE
> Task :presentation:mergeDebugNativeLibs NO-SOURCE
> Task :presentation:parseDebugLocalResources UP-TO-DATE
> Task :presentation:compileDebugLibraryResources UP-TO-DATE
> Task :presentation:copyDebugJniLibsProjectOnly UP-TO-DATE
> Task :presentation:generateDebugRFile UP-TO-DATE
> Task :presentation:generateDebugAndroidTestRFile UP-TO-DATE
> Task :domain:compileKotlin UP-TO-DATE
> Task :domain:compileJava NO-SOURCE
> Task :domain:classes UP-TO-DATE
> Task :domain:jar UP-TO-DATE
> Task :presentation:checkDebugAndroidTestDuplicateClasses UP-TO-DATE
> Task :presentation:checkDebugAndroidTestAarMetadata UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestAssets UP-TO-DATE
> Task :presentation:compressDebugAndroidTestAssets UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestResources UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestNativeLibs UP-TO-DATE
> Task :presentation:stripDebugAndroidTestDebugSymbols UP-TO-DATE
> Task :presentation:mergeExtDexDebugAndroidTest UP-TO-DATE
> Task :presentation:mergeDebugAndroidTestManifest UP-TO-DATE
> Task :presentation:processDebugAndroidTestManifest UP-TO-DATE
> Task :presentation:compileDebugKotlin UP-TO-DATE
> Task :presentation:compileDebugJavaWithJavac NO-SOURCE
> Task :presentation:bundleLibCompileToJarDebug UP-TO-DATE
> Task :presentation:processDebugJavaRes UP-TO-DATE
> Task :presentation:bundleLibRuntimeToDirDebug UP-TO-DATE
> Task :presentation:processDebugAndroidTestResources UP-TO-DATE
> Task :presentation:mergeLibDexDebugAndroidTest UP-TO-DATE
> Task :presentation:compileDebugAndroidTestKotlin UP-TO-DATE
> Task :presentation:compileDebugAndroidTestJavaWithJavac NO-SOURCE
> Task :presentation:processDebugAndroidTestJavaRes UP-TO-DATE
> Task :presentation:dexBuilderDebugAndroidTest UP-TO-DATE
> Task :presentation:mergeProjectDexDebugAndroidTest UP-TO-DATE
> Task :presentation:packageDebugAndroidTest UP-TO-DATE
> Task :presentation:createDebugAndroidTestApkListingFileRedirect UP-TO-DATE

> Task :presentation:connectedDebugAndroidTest
Running tests on devices: Pixel_8(AVD) - 16

BUILD SUCCESSFUL in 12m 52s
53 actionable tasks: 1 executed, 52 up-to-date
