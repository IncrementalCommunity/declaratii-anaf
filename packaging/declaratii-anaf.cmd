@echo off
rem declaratii-anaf: the service (default, or "serve") or a folder of declarations ("batch <folder> ...").
rem Lazy: the validators come from static.anaf.ro the first time a declaration needs them (see README).
"%~dp0runtime\bin\java.exe" -Xms256m -Xmx1024m ^
  --add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED ^
  --add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED ^
  -cp "%~dp0lib\*" ro.incremental.anaf.declaratii.JobQueueServer %*
