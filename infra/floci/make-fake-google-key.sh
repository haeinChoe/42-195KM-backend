#!/usr/bin/env bash
# 로컬 확인 전용. chatbot-service 는 시작할 때 Google 서비스 계정 키 파일이 있어야 해서
# 형식만 맞는 가짜 키를 만든다 (Gemini 호출은 실패한다). 이미지를 빌드한 뒤에는 지운다.
set -e
out="$(cd "$(dirname "$0")/../.." && pwd)/chatbot-service/src/main/resources/google-account.json"
# 진짜 키를 덮어쓰지 않는다
if [ -e "$out" ]; then
  echo "이미 파일이 있어 만들지 않았다: $out" >&2
  exit 1
fi
key=$(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null)
jq -n --arg key "$key"$'\n' '{
  type: "service_account",
  project_id: "local-dummy",
  private_key_id: "local",
  private_key: $key,
  client_email: "local@local-dummy.iam.gserviceaccount.com",
  client_id: "0",
  token_uri: "https://oauth2.googleapis.com/token"
}' > "$out"
echo "$out"
