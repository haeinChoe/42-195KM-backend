# 앱 11개. 이름은 .github/workflows/deploy.yml 의 ECR·ECS 이름이고,
# 이름과 포트는 서비스끼리 부르는 주소(application-aws.yml의 http://<이름>:<포트>)와 같아야 한다.
locals {
  # port_env: 앱이 자기 포트를 읽는 환경 변수
  # db: 데이터베이스 이름(init.sql) / db_env: 접속 정보 환경 변수의 가운데 이름 (DB_<db_env>_URL)
  all_services = {
    gateway               = { port = 19091, port_env = "GATEWAY_SERVER", db = "", db_env = "", kafka = false, redis = false }
    user-service          = { port = 19003, port_env = "USER_SERVER", db = "users", db_env = "USER", kafka = true, redis = false }
    auth-service          = { port = 19027, port_env = "AUTH_SERVER", db = "auth", db_env = "AUTH", kafka = true, redis = true }
    crew-service          = { port = 19009, port_env = "CREW_SERVER", db = "crew", db_env = "CREW", kafka = false, redis = false }
    competition-service   = { port = 19006, port_env = "COMPETITION_SERVER", db = "competition", db_env = "COMPETITION", kafka = true, redis = true }
    chatbot-service       = { port = 19012, port_env = "CHATBOT_SERVER", db = "chatbot", db_env = "CHATBOT", kafka = false, redis = false }
    alert-service         = { port = 19015, port_env = "ALERT_SERVER", db = "alert", db_env = "ALERT", kafka = true, redis = false }
    achivement-service    = { port = 19018, port_env = "ACHIEVEMENT_SERVER", db = "achievement", db_env = "ACHIEVEMENT", kafka = true, redis = false }
    runningrecord-service = { port = 19021, port_env = "RUNNING_RECORD_SERVER", db = "runningrecord", db_env = "RUNNING_RECORD", kafka = true, redis = false }
    userrecap-service     = { port = 19024, port_env = "USER_RECAP_SERVER", db = "userrecap", db_env = "USERRECAP", kafka = false, redis = false }
    ranking-service       = { port = 19030, port_env = "RANKING_SERVER", db = "ranking", db_env = "RANKING", kafka = false, redis = false }
  }

  recap_services = toset(["gateway", "user-service", "runningrecord-service", "userrecap-service"])

  services = var.recap_only ? {
    for k, v in local.all_services : k => v if contains(local.recap_services, k)
  } : local.all_services

  jdbc       = "jdbc:postgresql://${aws_db_instance.this.address}:${aws_db_instance.this.port}"
  jwt_secret = base64encode(random_password.jwt.result)

  # 서비스 하나에만 필요한 환경 변수. 이름은 각 application-aws 설정에 있는 그대로다.
  extra_env = {
    # CORS 설정이 모든 서비스의 포트를 참조한다 (recap_only여도 gateway가 전체 포트 env를 요구함)
    gateway = merge(
      { for s in local.all_services : s.port_env => tostring(s.port) },
      { JWT_SECRET_KEY = local.jwt_secret }
    )
    auth-service = {
      JWT_SECRET_KEY         = local.jwt_secret
      JWT_ACCESS_EXPIRATION  = "3600000"   # 1시간 (ms)
      JWT_REFRESH_EXPIRATION = "604800000" # 7일 (ms)
    }
    alert-service = {
      SLACK_BOT_TOKEN = var.slack_bot_token
    }
    chatbot-service = {
      "PROJECT-ID" = var.google_project_id
      ACCOUNT      = var.google_account_file
    }
    user-service = {
      SPRING_JPA_HIBERNATE_DDL_AUTO = var.user_ddl_auto
      SPRING_JPA_SHOW_SQL           = "false"
    }
    runningrecord-service = {
      SPRING_JPA_SHOW_SQL = "false"
    }
    userrecap-service = merge(
      {
        RECAP_FILE_BUCKET             = aws_s3_bucket.recap_files.bucket
        RECAP_PUBLIC_BASE_URL         = local.recap_public_base_url
        RECAP_DELIVERY_FROM_ADDRESS   = var.recap_from_address
        SPRING_JPA_HIBERNATE_DDL_AUTO = var.userrecap_ddl_auto
        JAVA_TOOL_OPTIONS             = "-XX:InitialRAMPercentage=25.0 -XX:MaxRAMPercentage=60.0"
      },
      local.floci ? local.floci_recap_endpoints : {}
    )
  }

  env = {
    for name, s in local.services : name => merge(
      { (s.port_env) = tostring(s.port) },
      { for k, v in {
        "DB_${s.db_env}_URL"      = "${local.jdbc}/${s.db}"
        "DB_${s.db_env}_USERNAME" = aws_db_instance.this.username
        "DB_${s.db_env}_PASSWORD" = random_password.db.result
        # 앱 10개가 작은 RDS 하나를 같이 쓰므로 연결 수를 줄인다
        SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE = "3"
      } : k => v if s.db != "" },
      s.kafka ? merge(
        { KAFKA_BOOTSTRAP_SERVERS = var.recap_only ? "localhost:9092" : one(aws_msk_cluster.this[*].bootstrap_brokers) },
        var.recap_only ? { SPRING_KAFKA_LISTENER_AUTO_STARTUP = "false" } : {}
      ) : {},
      { for k, v in {
        DB_REDIS_HOST     = one(aws_elasticache_replication_group.this[*].primary_endpoint_address)
        DB_REDIS_PORT     = try(tostring(one(aws_elasticache_replication_group.this[*].port)), "")
        DB_REDIS_USERNAME = ""
        DB_REDIS_PASSWORD = ""
      } : k => v if s.redis && !var.recap_only },
      try(local.extra_env[name], {})
    )
  }
}

# HMAC 서명 키는 32바이트 이상이어야 한다.
resource "random_password" "jwt" {
  length  = 64
  special = false
}

resource "aws_ecr_repository" "this" {
  for_each     = local.services
  name         = "42-195km/${each.key}"
  force_delete = true
}

resource "aws_iam_role" "task_execution" {
  name = "ecs-task-execution-42195km"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ecs-tasks.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

# ECR에서 이미지를 받으려면 필요하다 (floci에서는 없어도 동작한다)
resource "aws_iam_role_policy_attachment" "task_execution" {
  role       = aws_iam_role.task_execution.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

resource "aws_ecs_cluster" "this" {
  name = "ecs-cluster-42195km"
}

resource "aws_cloudwatch_log_group" "service" {
  for_each = local.services

  name              = "/ecs/42195km/${each.key}"
  retention_in_days = 7
}

resource "aws_ecs_task_definition" "this" {
  for_each                 = local.services
  family                   = each.key
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = aws_iam_role.task_execution.arn
  task_role_arn            = each.key == "userrecap-service" ? aws_iam_role.userrecap_task.arn : null

  container_definitions = jsonencode([{
    name = each.key
    # floci 는 경로 방식 주소를 쓴다 (Docker Desktop 이 *.localhost 주소를 찾지 못한다)
    image     = local.floci ? "localhost:4566/000000000000/ap-northeast-2/${aws_ecr_repository.this[each.key].name}:latest" : "${aws_ecr_repository.this[each.key].repository_url}:latest"
    essential = true
    # name 은 Service Connect가 이 포트를 가리킬 때 쓴다
    portMappings = [{ name = "http", containerPort = each.value.port, protocol = "tcp" }]
    environment  = [for k, v in local.env[each.key] : { name = k, value = v }]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        "awslogs-group"         = aws_cloudwatch_log_group.service[each.key].name
        "awslogs-region"        = data.aws_region.current.region
        "awslogs-stream-prefix" = "ecs"
      }
    }
  }])
}

resource "aws_lb" "this" {
  name               = "alb-42195km"
  load_balancer_type = "application"
  subnets            = local.public_subnet_ids
  security_groups    = [aws_security_group.alb.id]
}

resource "aws_lb_target_group" "gateway" {
  name                 = "tg-gateway"
  port                 = 19091
  protocol             = "HTTP"
  target_type          = "ip"
  vpc_id               = aws_vpc.this.id
  deregistration_delay = 5

  # gateway 의 "/" 는 인증 필터 때문에 200 이 아니므로, 응답만 오면 정상으로 본다.
  health_check {
    path    = "/"
    matcher = "200-499"
  }
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.this.arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.gateway.arn
  }
}

output "ecr_urls" {
  value = { for k, r in aws_ecr_repository.this : k => r.repository_url }
}

output "alb_dns_name" {
  value = aws_lb.this.dns_name
}

output "ecs_cluster_name" {
  value = aws_ecs_cluster.this.name
}

output "app_subnet_ids" {
  value = local.app_subnet_ids
}

output "app_security_group_id" {
  value = aws_security_group.app.id
}
