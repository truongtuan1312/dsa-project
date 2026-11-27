@echo off
echo Compiling...
"C:\Program Files\Java\jdk-25.0.2\bin\javac" -d out src\main\java\com\archivelab\compression\*.java src\main\java\com\archivelab\archive\*.java src\main\java\com\archivelab\util\*.java src\main\java\com\archivelab\gui\*.java
if %ERRORLEVEL% NEQ 0 (
    echo Compilation failed!
    pause
    exit /b 1
)
echo Running...
"C:\Program Files\Java\jdk-25.0.2\bin\java" -cp out com.archivelab.gui.MainApp
