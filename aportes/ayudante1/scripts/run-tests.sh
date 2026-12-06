#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
python3 test_relay.py -v
