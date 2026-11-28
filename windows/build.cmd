@echo off
rem Builds bin\TapMirror.exe with the .NET Framework 4 compiler that ships with Windows (no SDK needed).
rem The WinRT metadata in System32\WinMetadata (Windows 10+) gives the media controls.
setlocal
cd /d "%~dp0"
set FW=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319
if not exist bin mkdir bin
"%FW%\csc.exe" /nologo /target:winexe /optimize+ /unsafe /out:bin\TapMirror.exe ^
  /win32icon:TapMirror.ico /win32manifest:app.manifest /resource:TapMirror.ico,TapMirror.ico ^
  /r:System.IO.Compression.dll /r:System.IO.Compression.FileSystem.dll ^
  /r:"%FW%\System.Runtime.dll" ^
  /r:"%WINDIR%\System32\WinMetadata\Windows.Foundation.winmd" ^
  /r:"%WINDIR%\System32\WinMetadata\Windows.Media.winmd" ^
  /r:"%WINDIR%\System32\WinMetadata\Windows.Storage.winmd" ^
  src\*.cs
if errorlevel 1 exit /b 1
echo built bin\TapMirror.exe
