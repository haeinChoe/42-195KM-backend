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

variable "recap_from_address" {
  description = "리캡 메일 발송에 사용할 SES 발신 이메일 주소"
  type        = string
  default     = "noreply@42195km.example.com"
}

variable "recap_public_base_url" {
  description = "메일의 리캡 열람 고정 링크 기준 URL (비어 있으면 기본 ALB/로컬 주소를 사용)"
  type        = string
  default     = ""
}

variable "recap_schedule_expression" {
  description = "월간 리캡 배치 파이프라인 실행 주기 (EventBridge Scheduler, Asia/Seoul)"
  type        = string
  default     = "cron(5 0 1 * ? *)"
}
