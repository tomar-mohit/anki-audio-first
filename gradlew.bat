@if "%DEBUG%"=="" @echo off
@rem Gradle startup script for Windows

setlocal

echo [DEBUG] JAVA_HOME='%JAVA_HOME%'

if defined JAVA_HOME (
    set JAVA_EXE=%JAVA_HOME%\bin\java.exe
) else (
    set JAVA_EXE=java.exe
)

echo [DEBUG] JAVA_EXE='%JAVA_EXE%'

if not exist "%JAVA_EXE%" (
    echo ERROR: JAVA_HOME is set to an invalid directory: %JAVA_HOME%
    goto fail
)

set APP_HOME=%~dp0
set CLASSPATH=%APP_HOME%gradle\wrapper\gradle-wrapper.jar

echo [DEBUG] CLASSPATH=%CLASSPATH%

"%JAVA_EXE%" -Dorg.gradle.appname=gradle -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain %*

:end
endlocal
goto :eof

:fail
echo ERROR: Could not start Gradle.
endlocal
exit /b 1
