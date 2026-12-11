#!/bin/sh
set -eu

validate_bytes() {
    case "$2" in
        ''|*[!0-9]*) echo "$1 must be a positive byte count" >&2; exit 1 ;;
    esac
    if [ "${#2}" -gt 10 ] || [ "$2" -lt 1 ] || [ "$2" -gt 2147483646 ]; then
        echo "$1 must be between 1 and 2147483646" >&2
        exit 1
    fi
}

validate_bytes YICORE_ENGINE_MAX_BODY_BYTES "$YICORE_ENGINE_MAX_BODY_BYTES"
validate_bytes YICORE_WEBHOOK_MAX_REQUEST_BYTES "$YICORE_WEBHOOK_MAX_REQUEST_BYTES"

# 官方 envsubst 脚本先检查输出目录可写；tmpfs 挂载会遮蔽镜像预建目录。
mkdir -p "$NGINX_ENVSUBST_OUTPUT_DIR"
