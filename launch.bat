@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

REM Locate javac and java (check PATH first, fall back to installed OpenJDK 25)
where javac >nul 2>&1
if %errorlevel%==0 (
    set "JAVAC=javac"
    set "JAVA=java"
) else if exist "C:\Users\harel\.jdks\openjdk-25.0.2\bin\javac.exe" (
    set "JAVAC=C:\Users\harel\.jdks\openjdk-25.0.2\bin\javac.exe"
    set "JAVA=C:\Users\harel\.jdks\openjdk-25.0.2\bin\java.exe"
) else (
    echo ERROR: Could not find Java JDK. Please install JDK 17+ or add it to PATH.
    pause
    exit /b 1
)

REM Collect all Java source files under src\main\java
if not exist "out" mkdir "out"
dir /s /b "src\main\java\*.java" > "out\sources.txt"

REM Compile
"%JAVAC%" -d out @"out\sources.txt"
if errorlevel 1 (
    echo.
    echo Compilation failed!
    pause
    exit /b 1
)
del /q "out\sources.txt" >nul 2>&1

REM Run all-in-one interactive launcher
"%JAVA%" -cp out com.elevators.Launcher

echo.
pause
endlocal
