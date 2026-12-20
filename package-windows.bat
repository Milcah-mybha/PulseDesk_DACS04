@echo off
setlocal EnableDelayedExpansion

REM Dong goi bo cai PulseDesk Client (.exe, doc lap, KHONG kem Server/Spring/SQLite) tren Windows bang JDK 17 jpackage + WiX Toolset 3.x.
REM Mac dinh se doc RMI_HOSTNAME trong .env (neu co) de nhung san IP Server LAN vao bo cai.
REM Hoac chi dinh truc tiep IP Server LAN: package-windows.bat 192.168.2.121
REM Yeu cau truoc khi chay tren Windows:
REM   1) Cai JDK 17 (vi du Eclipse Temurin 17) va set JAVA_HOME
REM   2) Cai WiX Toolset 3.11+ (de jpackage tao file .exe installer)

cd /d "%~dp0"

set "EXTRA_PROPS="
if not "%~1"=="" (
    set "EXTRA_PROPS=-PpulsedeskServerHost=%~1"
    echo Dia chi may chu mac dinh nhung vao bo cai: %~1
) else (
    echo Se tu doc RMI_HOSTNAME trong .env (neu co) hoac tu do Server trong LAN qua UDP 8891.
)

where candle.exe >nul 2>nul
if errorlevel 1 (
    echo [CANH BAO] Chua tim thay WiX Toolset (candle.exe) trong PATH.
    echo Hay cai WiX Toolset 3.11+ tai https://wixtoolset.org/releases/ truoc khi build .exe.
    echo Neu chi muon tao thu muc chay truc tiep (khong can WiX), chay: gradlew.bat packageAppImage %EXTRA_PROPS%
    echo.
)

echo Dang dong goi PulseDesk Client (doc lap, khong kem Server) -> PulseDesk-1.0.0.exe...
call gradlew.bat packageExe %EXTRA_PROPS% --console=plain
if errorlevel 1 (
    echo [LOI] Dong goi that bai. Kiem tra lai JAVA_HOME (JDK 17) va WiX Toolset 3.x.
    exit /b 1
)

echo.
echo Hoan tat! File cai dat nam tai:
dir /b build\dist\*.exe
endlocal
