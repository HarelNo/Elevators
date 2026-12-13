@echo off
setlocal
cd /d "%~dp0"

where javac >nul 2>&1
if %errorlevel%==0 (
    set "JAVAC=javac"
    set "JAVA=java"
) else if exist "C:\Users\harel\.jdks\openjdk-25.0.2\bin\javac.exe" (
    set "JAVAC=C:\Users\harel\.jdks\openjdk-25.0.2\bin\javac.exe"
    set "JAVA=C:\Users\harel\.jdks\openjdk-25.0.2\bin\java.exe"
) else (
    echo ERROR: Could not find Java JDK.
    pause
    exit /b 1
)

if not exist "out" mkdir "out"
dir /s /b "src\main\java\*.java" > "out\test_sources.txt"
dir /s /b "src\test\java\*.java" >> "out\test_sources.txt"

"%JAVAC%" -d out @"out\test_sources.txt"
if errorlevel 1 (
    echo Compilation failed!
    pause
    exit /b 1
)
del /q "out\test_sources.txt" >nul 2>&1

"%JAVA%" -cp out com.elevators.AllTestsRunner
set "EXIT_CODE=%errorlevel%"

echo.
pause
exit /b %EXIT_CODE%
