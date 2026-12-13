@echo off
setlocal
cd /d "%~dp0"

set "CLI=C:\Program Files\Arduino CLI\arduino-cli.exe"
if not exist "%CLI%" (
    where arduino-cli >nul 2>&1
    if errorlevel 1 (
        echo ERROR: arduino-cli not found. Install it with: winget install ArduinoSA.CLI
        pause
        exit /b 1
    )
    set "CLI=arduino-cli"
)

set "PORT=COM3"
if not "%~1"=="" set "PORT=%~1"
set "FQBN=esp32:esp32:esp32s3:CDCOnBoot=cdc"
set "SKETCH=esp32\elevator_allocator_esp32"

echo ============================================================
echo   Flashing Smart Elevator Firmware to ESP32-S3 (%PORT%)
echo ============================================================
echo Make sure you set WIFI_SSID and WIFI_PASSWORD in:
echo   esp32\elevator_allocator_esp32\elevator_allocator_esp32.ino
echo.

"%CLI%" compile --fqbn "%FQBN%" "%SKETCH%"
if errorlevel 1 (
    echo.
    echo Compile failed!
    pause
    exit /b 1
)

echo.
echo Uploading to %PORT%...
"%CLI%" upload -p "%PORT%" --fqbn "%FQBN%" "%SKETCH%"
if errorlevel 1 (
    echo.
    echo Upload failed! Check that the ESP32-S3 is connected on %PORT%
    echo Or pass another port: flash_esp32.bat COM4
    pause
    exit /b 1
)

echo.
echo Upload succeeded! Waiting 3 seconds for ESP32-S3 USB (COM3) to reboot...
timeout /t 3 /nobreak >nul

echo Opening Serial Monitor (115200 baud) to show ESP32 IP...
echo Press Ctrl+C to close Serial Monitor once you have noted the IP address.
echo.
"%CLI%" monitor -p "%PORT%" -c baudrate=115200
echo.
echo Serial Monitor exited.
pause
endlocal
