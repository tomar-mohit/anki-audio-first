@echo off
setlocal
java -Dorg.gradle.appname=gradle -classpath "%~dp0gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
