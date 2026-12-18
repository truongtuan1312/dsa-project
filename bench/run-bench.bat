@echo off
cd /d "%~dp0\.."
javac -d "%TEMP%\alab-bench" src\main\java\com\archivelab\compression\*.java src\main\java\com\archivelab\archive\*.java bench\*.java || exit /b 1
java -cp "%TEMP%\alab-bench" CorrectnessTest || exit /b 1
java -cp "%TEMP%\alab-bench" Benchmark
