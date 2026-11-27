@echo off
setlocal
rem Add JDK to PATH so gradle.bat finds java.exe without needing JAVA_HOME
set "PATH=C:\Users\hp\AppData\Local\Temp\opencode\jdk\bin;%PATH%"
java -Dorg.gradle.appname=gradle -classpath "%~dp0gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
