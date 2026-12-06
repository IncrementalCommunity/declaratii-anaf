#!/bin/sh
# DUKIntegrator: the window, or with arguments the command line (-v / -p / -s, as the official one).
# Each declaration's validator and PDF creator come from static.anaf.ro the first time it is chosen.
HERE=$(cd "$(dirname "$0")" && pwd -P)
exec "$HERE/runtime/bin/java" -Xms512m -Xmx1024m \
  --add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED \
  --add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED \
  -cp "$HERE/lib/*" general.Main "$@"
