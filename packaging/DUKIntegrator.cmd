@echo off
rem DUKIntegrator: the window (no arguments), or the command line (-v / -p / -s, as the official one).
rem Each declaration's validator and PDF creator come from static.anaf.ro the first time it is chosen.
set JOPTS=-Xms512m -Xmx1024m --add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED --add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED
if "%~1"=="" (
  start "" "%~dp0runtime\bin\javaw.exe" %JOPTS% -cp "%~dp0lib\*" general.Main
) else (
  "%~dp0runtime\bin\java.exe" %JOPTS% -cp "%~dp0lib\*" general.Main %*
)
