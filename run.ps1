$ErrorActionPreference = "Stop"

# Locate javac/java (prefer PATH, fall back to installed OpenJDK 25)
$javac = Get-Command javac -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source
$java  = Get-Command java  -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source

if (-not $javac -or -not $java) {
    $fallbackBin = "C:\Users\harel\.jdks\openjdk-25.0.2\bin"
    if (Test-Path "$fallbackBin\javac.exe") {
        $javac = "$fallbackBin\javac.exe"
        $java  = "$fallbackBin\java.exe"
    } else {
        Write-Error "Could not find Java JDK. Please install JDK 17+ or add it to PATH."
        exit 1
    }
}

# Compile all main sources into out/
$sources = Get-ChildItem -Path "src\main\java" -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName
& $javac -d out $sources
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

# Launch all-in-one interactive menu
& $java -cp out com.elevators.Launcher
