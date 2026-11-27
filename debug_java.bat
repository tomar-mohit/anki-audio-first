@echo off
setlocal
set JAVA_HOME=%USERPROFILE%\AppData\Local\Android\Sdk\jbr
echo [JAVA_HOME='%JAVA_HOME%']
set JAVA_EXE=%JAVA_HOME%\bin\java.exe
echo [JAVA_EXE='%JAVA_EXE%']
if exist "%JAVA_EXE%" (echo [EXISTS]) else (echo [NOT EXISTS])
dir "%JAVA_EXE%"
