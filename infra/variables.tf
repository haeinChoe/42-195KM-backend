# 외부 서비스의 키. 로컬 확인용 기본값은 가짜라서 해당 기능은 동작하지 않는다.
# 진짜 값은 terraform.tfvars(커밋하지 않음)나 TF_VAR_ 환경 변수로 넘긴다.

variable "slack_bot_token" {
  description = "alert-service 가 Slack 메시지를 보낼 때 쓰는 봇 토큰"
  type        = string
  default     = "xoxb-local-dummy"
}

variable "google_project_id" {
  description = "chatbot-service 가 쓰는 Google Cloud 프로젝트 ID (Vertex AI Gemini)"
  type        = string
  default     = "local-dummy"
}

variable "google_account_file" {
  description = "chatbot-service/src/main/resources 에 넣은 서비스 계정 키 파일 이름 (.json 제외)"
  type        = string
  default     = "google-account"
}
