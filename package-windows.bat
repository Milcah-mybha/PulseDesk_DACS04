@echo off
setlocal EnableDelayedExpansion

REM Dong goi bo cai PulseDesk Client (.exe, doc lap, KHONG kem Server/Spring/SQLite) tren Windows bang JDK 17 jpackage + WiX Toolset 3.x.
REM Yeu cau truoc khi chay tren Windows:
REM   1) Cai JDK 17 (vi du Eclipse Temurin 17) va set JAVA_HOME
REM   2) Cai WiX Toolset 3.11+ (de jpackage tao file .exe installer)

cd /d "%~dp0"

where candle.exe >nul 2>nul
if errorlevel 1 (
    echo [CANH BAO] Chua tim thay WiX Toolset (candle.exe) trong PATH.
    echo Hay cai WiX Toolset 3.11+ tai https://wixtoolset.org/releases/ truoc khi build .exe.
    echo Neu chi muon tao thu muc chay truc tiep (khong can WiX), chay: gradlew.bat packageAppImage
    echo.
)

echo Dang dong goi PulseDesk Client (doc lap, khong kem Server) -> PulseDesk-1.0.0.exe...
call gradlew.bat packageExe --console=plain
if errorlevel 1 (
    echo [LOI] Dong goi that bai. Kiem tra lai JAVA_HOME (JDK 17) va WiX Toolset 3.x.
    exit /b 1
)

echo.
echo Hoan tat! File cai dat nam tai:
dir /b build\dist\*.exe
endlocal
