@echo off
setlocal
set JAVA_HOME=C:\Users\hp\AppData\Local\Temp\opencode\jdk
echo [JAVA_HOME='%JAVA_HOME%']
set JAVA_EXE=%JAVA_HOME%\bin\java.exe
echo [JAVA_EXE='%JAVA_EXE%']
if exist "%JAVA_EXE%" (echo [EXISTS]) else (echo [NOT EXISTS])
dir "%JAVA_EXE%"
