@echo off
setlocal enabledelayedexpansion

set "MAVEN_VERSION=3.9.9"
set "MAVEN_URL=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/%MAVEN_VERSION%/apache-maven-%MAVEN_VERSION%-bin.zip"
set "WRAPPER_BASE=%USERPROFILE%\.m2\wrapper\dists\apache-maven-%MAVEN_VERSION%"
set "MAVEN_HOME=%WRAPPER_BASE%\apache-maven-%MAVEN_VERSION%"
set "MAVEN_CMD=%MAVEN_HOME%\bin\mvn.cmd"

REM Respect an already-set JDK 25 JAVA_HOME; otherwise auto-detect Eclipse Adoptium JDK 25
set "IS_JDK25=0"
if not defined JAVA_HOME goto :detect_jdk25
if "%JAVA_HOME%"=="" goto :detect_jdk25
if "%JAVA_HOME:~-1%"=="\" set "JAVA_HOME=%JAVA_HOME:~0,-1%"
if not exist "%JAVA_HOME%\bin\java.exe" goto :detect_jdk25
"%JAVA_HOME%\bin\java.exe" -version 2>&1 | findstr /R /C:"version .25[^0-9]" >nul
if not errorlevel 1 set "IS_JDK25=1"

:detect_jdk25
if "%IS_JDK25%"=="0" (
    for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-25*") do (
        if exist "%%~fD\bin\java.exe" (
            set "JAVA_HOME=%%~fD"
            set "IS_JDK25=1"
        )
    )
)

if "%IS_JDK25%"=="0" (
    echo [ERROR] Java 25 LTS was not found. Set JAVA_HOME to JDK 25 or install Eclipse Temurin 25:
    echo   winget install -e --id EclipseAdoptium.Temurin.25.JDK --accept-source-agreements --accept-package-agreements
    exit /b 1
)

set "PATH=%JAVA_HOME%\bin;%PATH%"

if not exist "%MAVEN_CMD%" (
    echo [mvnw] Bootstrapping Apache Maven %MAVEN_VERSION% into "%WRAPPER_BASE%" ...
    powershell -NoProfile -ExecutionPolicy Bypass -Command ^
        "$ErrorActionPreference='Stop'; " ^
        "New-Item -ItemType Directory -Force -Path '%WRAPPER_BASE%' | Out-Null; " ^
        "$zip = Join-Path '%WRAPPER_BASE%' 'maven.zip'; " ^
        "Invoke-WebRequest -Uri '%MAVEN_URL%' -OutFile $zip -UseBasicParsing; " ^
        "Expand-Archive -Path $zip -DestinationPath '%WRAPPER_BASE%' -Force; " ^
        "Remove-Item $zip -Force"
    if errorlevel 1 (
        echo [ERROR] Failed to download Apache Maven %MAVEN_VERSION%.
        exit /b 1
    )
)

call "%MAVEN_CMD%" %*
exit /b %ERRORLEVEL%
