#!/usr/bin/env bash
set -euo pipefail

PREFIX="antennapod-skip-server"

store_item() {
  local key_name="$1"
  local prompt="$2"
  local value=""
  read -r -s -p "$prompt (leave blank to skip): " value
  echo ""
  if [ -n "$value" ]; then
    security add-generic-password -U -a "$USER" -s "${PREFIX}-${key_name}" -w "$value"
    echo "Stored ${PREFIX}-${key_name} in macOS Keychain."
  fi
}

store_item "bearer-token" "Skip Server Bearer Token"
store_item "openai-api-key" "OpenAI API Key"
store_item "gemini-api-key" "Gemini API Key"
