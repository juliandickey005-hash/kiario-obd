#!/usr/bin/env sh
APP_HOME=$(dirname "$(readlink -f "$0")")
exec gradle "$@"
