# ECS 서비스와 Service Connect.
#
# Service Connect에서는 "상대가 배포된 뒤에 시작한 태스크"만 그 이름을 찾을 수 있다.
# https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-connect-concepts-deploy.html
# 그래서 불리는 쪽 → 부르는 쪽 → 게이트웨이 순서로 만든다.

resource "aws_service_discovery_http_namespace" "this" {
  name = "42195km"
}

locals {
  # 다른 서비스를 부르지 않는 서비스
  backends = ["auth-service", "crew-service", "competition-service", "chatbot-service", "alert-service", "runningrecord-service"]
  # backends 를 부르는 서비스 (user → auth, ranking·userrecap → runningrecord)
  callers = ["user-service", "ranking-service", "userrecap-service"]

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

  name            = each.key
  port            = local.services[each.key].port
  task_definition = aws_ecs_task_definition.this[each.key].arn
  common          = local.service_common
}

module "caller" {
  source   = "./ecs-service"
  for_each = toset(local.callers)

  name            = each.key
  port            = local.services[each.key].port
  task_definition = aws_ecs_task_definition.this[each.key].arn
  common          = local.service_common

  depends_on = [module.backend]
}

# achivement 는 user-service 를 부른다
module "achivement" {
  source = "./ecs-service"

  name            = "achivement-service"
  port            = local.services["achivement-service"].port
  task_definition = aws_ecs_task_definition.this["achivement-service"].arn
  common          = local.service_common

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

  depends_on = [module.backend, module.caller, module.achivement, aws_lb_listener.http]
}
