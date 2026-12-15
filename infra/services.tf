# ECS 서비스와 Service Connect.
#
# Service Connect에서는 "상대가 배포된 뒤에 시작한 태스크"만 그 이름을 찾을 수 있다.
# https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-connect-concepts-deploy.html
# 그래서 불리는 쪽 → 부르는 쪽 → 게이트웨이 순서로 만든다.

resource "aws_service_discovery_http_namespace" "this" {
  name = "42195km"
}

# 독립 실행 RunTask(recap-batch)는 Service Connect 사이드카가 붙지 않으므로,
# user-service·runningrecord-service 를 Private DNS 로도 등록한다.
resource "aws_service_discovery_private_dns_namespace" "internal" {
  name        = "42195km.internal"
  description = "Standalone RunTask(recap-batch) 내부 호출용 Private DNS"
  vpc         = aws_vpc.this.id
}

resource "aws_service_discovery_service" "internal" {
  for_each = toset(["runningrecord-service", "user-service"])

  name = each.key

  dns_config {
    namespace_id = aws_service_discovery_private_dns_namespace.internal.id

    dns_records {
      ttl  = 10
      type = "A"
    }

    routing_policy = "MULTIVALUE"
  }
}

locals {
  # 다른 서비스를 부르지 않는 서비스
  backends = [
    for name in ["auth-service", "crew-service", "competition-service", "chatbot-service", "alert-service", "runningrecord-service"] :
    name if contains(keys(local.services), name)
  ]
  # backends 를 부르는 서비스 (user → auth, ranking·userrecap → runningrecord)
  callers = [
    for name in ["user-service", "ranking-service", "userrecap-service"] :
    name if contains(keys(local.services), name)
  ]

  service_common = {
    cluster_id      = aws_ecs_cluster.this.id
    namespace_arn   = aws_service_discovery_http_namespace.this.arn
    subnets         = local.app_subnet_ids
    security_groups = [aws_security_group.app.id]
  }
}

module "backend" {
  source   = "./ecs-service"
  for_each = toset(local.backends)

  name                 = each.key
  port                 = local.services[each.key].port
  task_definition      = aws_ecs_task_definition.this[each.key].arn
  common               = local.service_common
  service_registry_arn = try(aws_service_discovery_service.internal[each.key].arn, null)
  desired_count        = var.ecs_desired_count
}

module "caller" {
  source   = "./ecs-service"
  for_each = toset(local.callers)

  name                 = each.key
  port                 = local.services[each.key].port
  task_definition      = aws_ecs_task_definition.this[each.key].arn
  common               = local.service_common
  service_registry_arn = try(aws_service_discovery_service.internal[each.key].arn, null)
  desired_count        = var.ecs_desired_count

  depends_on = [module.backend]
}

# achivement 는 user-service 를 부른다
module "achivement" {
  count  = contains(keys(local.services), "achivement-service") ? 1 : 0
  source = "./ecs-service"

  name            = "achivement-service"
  port            = local.services["achivement-service"].port
  task_definition = aws_ecs_task_definition.this["achivement-service"].arn
  common          = local.service_common
  desired_count   = var.ecs_desired_count

  depends_on = [module.caller]
}

# 게이트웨이는 모두를 부르므로 마지막. 외부 요청은 ALB → gateway 로만 들어온다.
module "gateway" {
  source = "./ecs-service"

  name             = "gateway"
  port             = local.services["gateway"].port
  task_definition  = aws_ecs_task_definition.this["gateway"].arn
  common           = local.service_common
  target_group_arn = aws_lb_target_group.gateway.arn
  desired_count    = var.ecs_desired_count

  depends_on = [module.backend, module.caller, module.achivement, aws_lb_listener.http]
}
