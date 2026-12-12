FROM eclipse-temurin:21-jdk-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates xvfb x11-utils xdotool imagemagick openbox libgtk-3-0 libdbus-glib-1-2 libasound2 libxtst6 fonts-dejavu python3 zip xz-utils && rm -rf /var/lib/apt/lists/*
RUN curl -fSL --retry 2 'https://portswigger.net/burp/releases/download?product=desktop&type=Linux&version=2026.12.2' -o /tmp/burp.sh \
    && echo '38d3170bdcabc9af7697036ce1aa7ab551f4b84273edd70659071a859c132ce3  /tmp/burp.sh' | sha256sum -c \
    && sh /tmp/burp.sh -q -dir /opt/burp && rm /tmp/burp.sh
RUN curl -fSL --retry 2 'https://archive.mozilla.org/pub/devedition/releases/163.0b3/linux-x86_64/en-US/firefox-163.0b3.tar.xz' -o /tmp/firefox.tar.xz \
    && tar -xJf /tmp/firefox.tar.xz -C /opt && rm /tmp/firefox.tar.xz
WORKDIR /work
