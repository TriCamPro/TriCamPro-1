@rem Gradle startup script for Windows
@echo off
setlocal
set DIRNAME=%~dp0
if exist "%DIRNAME%gradle\wrapper\gradle-wrapper.jar" (
  java -Xmx2048m -jar "%DIRNAME%gradle\wrapper\gradle-wrapper.jar" %*
) else (
  gradle %*
)
endlocal
