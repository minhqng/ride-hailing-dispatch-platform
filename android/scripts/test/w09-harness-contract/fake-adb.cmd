@rem Fake ADB shim for the wrapper-contract tests. Forwards every argument
@rem to the PowerShell implementation and propagates its exit code.
@powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0fake-adb-impl.ps1" %*
@exit /b %ERRORLEVEL%
