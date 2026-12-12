#!/bin/sh
set -eu
mkdir -p /tmp/m0-build/classes
cd /tmp/m0-build
central=https://repo.maven.apache.org/maven2
curl -fsSL "$central/net/portswigger/burp/extensions/montoya-api/2026.7/montoya-api-2026.7.jar" -o montoya.jar
curl -fsSL "$central/org/xerial/sqlite-jdbc/3.51.1.0/sqlite-jdbc-3.51.1.0.jar" -o sqlite.jar
curl -fsSL "$central/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar" -o slf4j.jar
javac --release 17 -cp 'montoya.jar:sqlite.jar' -d classes /work/Probe.java
cd classes
jar xf ../sqlite.jar
jar xf ../slf4j.jar
find META-INF -type f \( -name '*.SF' -o -name '*.RSA' -o -name '*.DSA' \) -delete
jar --create --file /tmp/m0-probe.jar -C . .
cd /work/firefox
zip -q /tmp/m0-firefox.xpi manifest.json background.js content.js
