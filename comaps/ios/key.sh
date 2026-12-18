#!/usr/bin/env bash
# Names a CoMaps iOS build: the CoMaps commit plus a hash of Orbit's iOS bridge and scripts.
here="$(cd "$(dirname "$0")" && pwd)"
echo "$(cut -c1-12 "$here/../COMMIT")-$(cat "$here"/CMakeLists.txt "$here"/*.h "$here"/*.mm "$here"/*.sh "$here"/*.py | sha256sum | cut -c1-12)"
