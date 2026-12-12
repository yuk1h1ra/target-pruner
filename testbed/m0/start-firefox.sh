#!/bin/sh
set -eu
mkdir -p "$HOME/profile"
cp /work/firefox/user.js "$HOME/profile/user.js"
exec /opt/firefox/firefox --no-remote --profile "$HOME/profile" about:addons
