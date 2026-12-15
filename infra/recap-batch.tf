# 월간 리캡 배치 파이프라인: EventBridge Scheduler -> Step Functions -> ECS RunTask (계산 -> 파일 -> 발송)
# S3 리캡 파일 저장소(Standard, recaps/ 40일 만료, 버전 관리 끔)와 SES 발신자 Identity를 함께 관리한다.

locals {
  recap_public_base_url = var.recap_public_base_url != "" ? var.recap_public_base_url : (
    local.floci ? "http://localhost:8080" : "http://${aws_lb.this.dns_name}"
  )

  floci_recap_endpoints = {
    RECAP_FILE_S3_ENDPOINT        = "http://floci:4566"
    RECAP_FILE_S3_PATH_STYLE      = "true"
    RECAP_FILE_S3_ACCESS_KEY      = "test"
    RECAP_FILE_S3_SECRET_KEY      = "test"
    RECAP_DELIVERY_SES_ENDPOINT   = "http://floci:4566"
    RECAP_DELIVERY_SES_ACCESS_KEY = "test"
    RECAP_DELIVERY_SES_SECRET_KEY = "test"
  }

  recap_batch_env = merge(
    {
      USER_RECAP_SERVER                        = "19024"
      DB_USERRECAP_URL                         = "${local.jdbc}/userrecap"
      DB_USERRECAP_USERNAME                    = aws_db_instance.this.username
      DB_USERRECAP_PASSWORD                    = random_password.db.result
      SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE = "10"
      SPRING_JPA_HIBERNATE_DDL_AUTO            = var.recap_batch_ddl_auto
      JAVA_TOOL_OPTIONS                        = "-XX:InitialRAMPercentage=25.0 -XX:MaxRAMPercentage=60.0"
      RECAP_FILE_BUCKET                        = aws_s3_bucket.recap_files.bucket
      RECAP_FILE_GRID_SIZE                     = "8"
      RECAP_PUBLIC_BASE_URL                    = local.recap_public_base_url
      RECAP_DELIVERY_FROM_ADDRESS              = var.recap_from_address
      RECAP_DELIVERY_RATE_LIMIT                = tostring(var.recap_delivery_rate_limit)
      RECAP_SCHEDULE_ENABLED                   = "false"
      SERVICES_RUNNING_RECORD_URL              = local.floci ? "http://runningrecord-service:19021" : "http://runningrecord-service.${aws_service_discovery_private_dns_namespace.internal.name}:19021"
      SERVICES_USER_URL                        = local.floci ? "http://user-service:19003" : "http://user-service.${aws_service_discovery_private_dns_namespace.internal.name}:19003"
    },
    local.floci ? local.floci_recap_endpoints : {}
  )

  recap_ecs_launch_config = jsondecode(local.floci ? jsonencode({
    LaunchType = "FARGATE"
    }) : jsonencode({
    CapacityProviderStrategy = [{
      CapacityProvider = "FARGATE_SPOT"
      Weight           = 1
    }]
  }))
}

# ---------- S3 리캡 HTML 저장소 ----------
resource "aws_s3_bucket" "recap_files" {
  bucket_prefix = "recap-files-42195km-"
  force_destroy = local.floci
}

resource "aws_s3_bucket_public_access_block" "recap_files" {
  bucket = aws_s3_bucket.recap_files.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_versioning" "recap_files" {
  bucket = aws_s3_bucket.recap_files.id
  versioning_configuration {
    status = "Disabled"
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "recap_files" {
  bucket = aws_s3_bucket.recap_files.id

  rule {
    id     = "expire-recaps-40d"
    status = "Enabled"

    filter {
      prefix = "recaps/"
    }

    expiration {
      days = 40
    }
  }
}

# ---------- SES 발신자 Identity (v1/v2 공통 verified identity 공유, Floci의 빈 계정 ID 태그 조회 오류 회피) ----------
resource "aws_ses_email_identity" "recap_sender" {
  email = var.recap_from_address
}

# ---------- ECS Fargate Spot 연결 & 태스크 역할 ----------
resource "aws_ecs_cluster_capacity_providers" "this" {
  count        = local.floci ? 0 : 1
  cluster_name = aws_ecs_cluster.this.name

  capacity_providers = ["FARGATE", "FARGATE_SPOT"]
}

resource "aws_iam_role" "userrecap_task" {
  name = "ecs-task-userrecap-42195km"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ecs-tasks.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "userrecap_task" {
  name = "userrecap-s3-ses"
  role = aws_iam_role.userrecap_task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject"]
        Resource = "${aws_s3_bucket.recap_files.arn}/recaps/*"
      },
      {
        Effect   = "Allow"
        Action   = ["ses:SendEmail", "ses:SendRawEmail"]
        Resource = "*"
      }
    ]
  })
}

# ---------- 배치 단독 실행용 Task Definition (0.5 vCPU, 1GB) ----------
resource "aws_cloudwatch_log_group" "recap_batch" {
  name              = "/ecs/42195km/recap-batch"
  retention_in_days = 7
}

resource "aws_ecs_task_definition" "recap_batch" {
  family                   = "recap-batch"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = aws_iam_role.task_execution.arn
  task_role_arn            = aws_iam_role.userrecap_task.arn

  container_definitions = jsonencode([{
    name        = "userrecap-service"
    image       = local.floci ? "localhost:4566/000000000000/ap-northeast-2/${aws_ecr_repository.this["userrecap-service"].name}:latest" : "${aws_ecr_repository.this["userrecap-service"].repository_url}:latest"
    essential   = true
    environment = [for k, v in local.recap_batch_env : { name = k, value = v }]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        "awslogs-group"         = aws_cloudwatch_log_group.recap_batch.name
        "awslogs-region"        = data.aws_region.current.region
        "awslogs-stream-prefix" = "ecs"
      }
    }
  }])
}

# ---------- Step Functions (계산 -> 파일 -> 발송 순차 실행) ----------
resource "aws_iam_role" "recap_sfn" {
  name = "sfn-recap-pipeline-42195km"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "states.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "recap_sfn" {
  name = "sfn-ecs-runtask"
  role = aws_iam_role.recap_sfn.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = ["ecs:RunTask"]
        Resource = [aws_ecs_task_definition.recap_batch.arn]
      },
      {
        Effect   = "Allow"
        Action   = ["ecs:StopTask", "ecs:DescribeTasks"]
        Resource = "*"
      },
      {
        Effect   = "Allow"
        Action   = ["iam:PassRole"]
        Resource = [aws_iam_role.task_execution.arn, aws_iam_role.userrecap_task.arn]
      },
      {
        Effect   = "Allow"
        Action   = ["events:PutTargets", "events:PutRule", "events:DescribeRule"]
        Resource = "*"
      }
    ]
  })
}

resource "aws_sfn_state_machine" "recap_pipeline" {
  name     = "recap-monthly-pipeline-42195km"
  type     = "STANDARD"
  role_arn = aws_iam_role.recap_sfn.arn

  definition = jsonencode({
    Comment = "42.195KM 월간 리캡 파이프라인: 계산(recapJob) -> HTML 파일(recapFileJob) -> 메일 발송(recapDeliveryJob)"
    StartAt = "RunCalculateJob"
    States = {
      RunCalculateJob = {
        Type     = "Task"
        Resource = "arn:aws:states:::ecs:runTask.sync"
        Parameters = merge(local.recap_ecs_launch_config, {
          Cluster        = aws_ecs_cluster.this.arn
          TaskDefinition = aws_ecs_task_definition.recap_batch.arn
          NetworkConfiguration = {
            AwsvpcConfiguration = {
              Subnets        = local.app_subnet_ids
              SecurityGroups = [aws_security_group.app.id]
              AssignPublicIp = "DISABLED"
            }
          }
          Overrides = {
            ContainerOverrides = [{
              Name = "userrecap-service"
              Environment = [
                { Name = "RECAP_BATCH_JOB", Value = "recapJob" },
                { Name = "RECAP_BATCH_TARGET_MONTH", "Value.$" = "$.targetMonth" }
              ]
            }]
          }
        })
        Retry = [{
          ErrorEquals     = ["States.TaskFailed", "ECS.AmazonECSException"]
          IntervalSeconds = 30
          MaxAttempts     = 2
          BackoffRate     = 2.0
        }]
        ResultPath = "$.calculateResult"
        Next       = "RunFileJob"
      }
      RunFileJob = {
        Type     = "Task"
        Resource = "arn:aws:states:::ecs:runTask.sync"
        Parameters = merge(local.recap_ecs_launch_config, {
          Cluster        = aws_ecs_cluster.this.arn
          TaskDefinition = aws_ecs_task_definition.recap_batch.arn
          NetworkConfiguration = {
            AwsvpcConfiguration = {
              Subnets        = local.app_subnet_ids
              SecurityGroups = [aws_security_group.app.id]
              AssignPublicIp = "DISABLED"
            }
          }
          Overrides = {
            ContainerOverrides = [{
              Name = "userrecap-service"
              Environment = [
                { Name = "RECAP_BATCH_JOB", Value = "recapFileJob" },
                { Name = "RECAP_BATCH_TARGET_MONTH", "Value.$" = "$.targetMonth" }
              ]
            }]
          }
        })
        Retry = [{
          ErrorEquals     = ["States.TaskFailed", "ECS.AmazonECSException"]
          IntervalSeconds = 30
          MaxAttempts     = 2
          BackoffRate     = 2.0
        }]
        ResultPath = "$.fileResult"
        Next       = "RunDeliveryJob"
      }
      RunDeliveryJob = {
        Type     = "Task"
        Resource = "arn:aws:states:::ecs:runTask.sync"
        Parameters = merge(local.recap_ecs_launch_config, {
          Cluster        = aws_ecs_cluster.this.arn
          TaskDefinition = aws_ecs_task_definition.recap_batch.arn
          NetworkConfiguration = {
            AwsvpcConfiguration = {
              Subnets        = local.app_subnet_ids
              SecurityGroups = [aws_security_group.app.id]
              AssignPublicIp = "DISABLED"
            }
          }
          Overrides = {
            ContainerOverrides = [{
              Name = "userrecap-service"
              Environment = [
                { Name = "RECAP_BATCH_JOB", Value = "recapDeliveryJob" },
                { Name = "RECAP_BATCH_TARGET_MONTH", "Value.$" = "$.targetMonth" },
                { Name = "RECAP_BATCH_RETRY_FAILED", "Value.$" = "$.retryFailed" }
              ]
            }]
          }
        })
        Retry = [{
          ErrorEquals     = ["States.TaskFailed", "ECS.AmazonECSException"]
          IntervalSeconds = 30
          MaxAttempts     = 2
          BackoffRate     = 2.0
        }]
        End = true
      }
    }
  })
}

# ---------- EventBridge Scheduler (매월 1일 00:05 Asia/Seoul) ----------
resource "aws_iam_role" "recap_scheduler" {
  name = "scheduler-recap-pipeline-42195km"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "scheduler.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "recap_scheduler" {
  name = "scheduler-start-sfn"
  role = aws_iam_role.recap_scheduler.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = ["states:StartExecution"]
      Resource = [aws_sfn_state_machine.recap_pipeline.arn]
    }]
  })
}

resource "aws_scheduler_schedule" "monthly_recap" {
  name                         = "monthly-recap-42195km"
  schedule_expression          = var.recap_schedule_expression
  schedule_expression_timezone = "Asia/Seoul"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = aws_sfn_state_machine.recap_pipeline.arn
    role_arn = aws_iam_role.recap_scheduler.arn
    input = jsonencode({
      targetMonth = ""
      retryFailed = "false"
    })
  }
}

output "recap_bucket_name" {
  value = aws_s3_bucket.recap_files.bucket
}

output "recap_state_machine_arn" {
  value = aws_sfn_state_machine.recap_pipeline.arn
}

output "recap_schedule_arn" {
  value = aws_scheduler_schedule.monthly_recap.arn
}

output "recap_batch_task_definition_arn" {
  value = aws_ecs_task_definition.recap_batch.arn
}

# ---------- Private RDS 접속용 초소형 일회성 DB 관리 태스크 (init.sql · 시드 · 조회) ----------
resource "aws_cloudwatch_log_group" "db_admin" {
  name              = "/ecs/42195km/db-admin"
  retention_in_days = 7
}

resource "aws_ecs_task_definition" "db_admin" {
  family                   = "db-admin-42195km"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 256
  memory                   = 512
  execution_role_arn       = aws_iam_role.task_execution.arn

  container_definitions = jsonencode([{
    name      = "db-admin"
    image     = "public.ecr.aws/docker/library/postgres:16-alpine"
    essential = true
    command   = ["psql", "--version"]
    environment = [
      { name = "PGHOST", value = aws_db_instance.this.address },
      { name = "PGPORT", value = tostring(aws_db_instance.this.port) },
      { name = "PGUSER", value = aws_db_instance.this.username },
      { name = "PGPASSWORD", value = random_password.db.result },
    ]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        "awslogs-group"         = aws_cloudwatch_log_group.db_admin.name
        "awslogs-region"        = data.aws_region.current.region
        "awslogs-stream-prefix" = "ecs"
      }
    }
  }])
}

output "db_admin_task_definition_arn" {
  value = aws_ecs_task_definition.db_admin.arn
}
