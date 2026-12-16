@echo off
setlocal EnableExtensions
chcp 65001 >nul

set "ROOT=%~dp0"
set "JBR_HOME=C:\Program Files\Android\Android Studio\jbr"
set "JAVA_EXE=%JBR_HOME%\bin\java.exe"

if exist "%JAVA_EXE%" goto :use_jbr
if not defined JAVA_HOME goto :try_path
set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if exist "%JAVA_EXE%" goto :java_ok

:try_path
where java >nul 2>&1
if errorlevel 1 goto :no_java
set "JAVA_EXE=java"
goto :java_ok

:use_jbr
set "JAVA_HOME=%JBR_HOME%"
goto :java_ok

:no_java
echo Não foi possível encontrar o Java do Android Studio.
echo Esperado em: "%JBR_HOME%\bin\java.exe"
echo.
pause
exit /b 1

:java_ok
set "DIST_LIB=%ROOT%license-tool\build\install\license-tool\lib"
if exist "%DIST_LIB%\license-tool.jar" goto :dist_ok

echo Preparando a ferramenta pela primeira vez. Aguarde...
pushd "%ROOT%"
call "%ROOT%gradlew.bat" --no-daemon --max-workers=1 -q :license-tool:installDist
set "BUILD_EXIT=%ERRORLEVEL%"
popd
if not "%BUILD_EXIT%"=="0" goto :dist_fail
if not exist "%DIST_LIB%\license-tool.jar" goto :dist_fail
goto :dist_ok

:dist_fail
echo.
echo Não foi possível preparar a ferramenta de ativação.
echo.
pause
exit /b 1

:dist_ok
echo ==================================================
echo   Barber Flow - Gerador de Código de Ativação
echo ==================================================
echo.

set "DEVICE_CODE=%~1"
if not defined DEVICE_CODE set /p "DEVICE_CODE=Cole o código do aparelho e aperte Enter: "
if not defined DEVICE_CODE goto :invalid_code
set "DEVICE_CODE=%DEVICE_CODE:"=%"
if not defined DEVICE_CODE goto :invalid_code
goto :run_tool

:invalid_code
echo.
echo Código do aparelho inválido. Peça para o barbeiro copiar de novo na aba Ativação.
echo.
pause
exit /b 2

:run_tool
set "OUT_FILE=%TEMP%\bf-ativacao-%RANDOM%-%RANDOM%.tmp"
echo.
"%JAVA_EXE%" -Dfile.encoding=UTF-8 -cp "%DIST_LIB%\*" com.barberflow.licensetool.MainKt gerar "%DEVICE_CODE%" > "%OUT_FILE%"
set "TOOL_EXIT=%ERRORLEVEL%"

if not "%TOOL_EXIT%"=="0" goto :tool_fail

echo Código de ativação gerado:
echo.
type "%OUT_FILE%"
echo.

clip < "%OUT_FILE%" >nul 2>&1
if errorlevel 1 goto :clip_fail
echo Copiado para a área de transferência. Agora é só colar no WhatsApp do barbeiro.
goto :cleanup_ok

:clip_fail
echo Não foi possível copiar automaticamente. Copie o código exibido acima.

:cleanup_ok
if exist "%OUT_FILE%" del /f /q "%OUT_FILE%" >nul 2>&1
echo.
pause
exit /b 0

:tool_fail
if exist "%OUT_FILE%" del /f /q "%OUT_FILE%" >nul 2>&1
echo.
pause
exit /b %TOOL_EXIT%
