#!/usr/bin/env bash
# Entrypoint for the FeurStagram build image.
#
# build.sh looks for the Morphe CLI / APKEditor jars under ./tools/ in the
# repo you mount in at /work. Those jars were already downloaded once at
# image-build time (see Dockerfile) and live at /opt/feurstagram-tools/ inside
# the image. This copies them into your mounted tools/ on every container
# start — but only ever ADDS a file that isn't already there, so if you've
# dropped your own jar into tools/ (a different version, say) this will never
# clobber it.
set -euo pipefail

mkdir -p tools

if [ -d /opt/feurstagram-tools ]; then
    for f in /opt/feurstagram-tools/*; do
        [ -e "$f" ] || continue
        base="$(basename "$f")"
        if [ ! -e "tools/$base" ]; then
            cp "$f" "tools/$base"
            echo "entrypoint: added tools/$base (baked into the image)"
        fi
    done
fi

exec "$@"
