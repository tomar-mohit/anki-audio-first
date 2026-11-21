@echo off
setlocal
rem Add JDK to PATH so gradle.bat finds java.exe without needing JAVA_HOME
set "PATH=C:\Users\hp\AppData\Local\Temp\opencode\jdk\bin;%PATH%"
"C:\Users\hp\.gradle\wrapper\dists\gradle-8.7-bin\bhs2wmbdwecv87pi65oeuq5iu\gradle-8.7\bin\gradle.bat" %*
