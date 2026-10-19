@echo off
setlocal
rem Use an installed Gradle distribution; never bootstrap the Gradle wrapper.
for %%i in ("%~dp0..") do set "REPO_HOME=%%~fi"
rem Preserve the repository-local cache to avoid workstation-wide lock conflicts.
set "GRADLE_USER_HOME=%REPO_HOME%\.gradle-user-home"

if defined GRADLE_HOME goto gradleHome
where.exe gradle >nul 2>&1
if errorlevel 1 goto missingGradle
call gradle %*
exit /b %ERRORLEVEL%

:gradleHome
if not exist "%GRADLE_HOME%\bin\gradle.bat" goto invalidGradleHome
call "%GRADLE_HOME%\bin\gradle.bat" %*
exit /b %ERRORLEVEL%

:invalidGradleHome
echo ERROR: GRADLE_HOME must point to an installed Gradle directory: "%GRADLE_HOME%" 1>&2
exit /b 1

:missingGradle
echo ERROR: No local Gradle found. Set GRADLE_HOME or add Gradle's bin directory to PATH. No Gradle distribution will be downloaded. 1>&2
exit /b 1
