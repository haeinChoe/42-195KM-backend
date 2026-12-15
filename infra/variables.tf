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

variable "recap_only" {
  description = "true면 리캡 검증에 필요한 최소 구성(gateway, user, runningrecord, userrecap, RDS, ALB, 배치)만 생성하고 MSK/Redis/나머지 7개 앱은 생략"
  type        = bool
  default     = false
}

variable "recap_delivery_rate_limit" {
  description = "SES 초당 발송 제한 (Sandbox 테스트 시 1.0, 프로덕션 기본 14.0)"
  type        = number
  default     = 14.0
}

variable "userrecap_ddl_auto" {
  description = "상시 userrecap-service의 Hibernate ddl-auto 오버라이드 (개발용 create-drop 방지)"
  type        = string
  default     = "update"
}

variable "recap_batch_ddl_auto" {
  description = "Step Functions 배치 RunTask의 Hibernate ddl-auto 오버라이드 (테이블 초기화 방지)"
  type        = string
  default     = "none"
}

variable "aws_profile" {
  description = "실제 AWS(default 워크스페이스)에 연결할 AWS CLI 프로필 이름 (미지정 시 기본 자격 증명 체인 사용)"
  type        = string
  default     = null
}

variable "ecs_desired_count" {
  description = "상시 ECS 서비스 태스크 수 (최초 ECR Push · DB 생성 시 0으로 두고, 준비 후 1로 올림)"
  type        = number
  default     = 1
}

variable "user_ddl_auto" {
  description = "user-service의 Hibernate ddl-auto 오버라이드 (개발용 create로 인한 데이터 초기화 방지)"
  type        = string
  default     = "update"
}
