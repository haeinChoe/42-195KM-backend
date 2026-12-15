# Fargate 서비스 하나. 다른 서비스가 http://<name>:<port> 로 부를 수 있게 Service Connect에 등록한다.

variable "name" { type = string }
variable "port" { type = number }
variable "task_definition" { type = string }

variable "common" {
  type = object({
    cluster_id      = string
    namespace_arn   = string
    subnets         = list(string)
    security_groups = list(string)
  })
}

# 로드밸런서에 연결할 때만 준다
variable "target_group_arn" {
  type    = string
  default = null
}

# 독립 실행 RunTask(recap-batch)가 Service Connect 밖에서 찾을 수 있게 Cloud Map 등록이 필요할 때 준다
variable "service_registry_arn" {
  type    = string
  default = null
}

variable "desired_count" {
  type    = number
  default = 1
}

resource "aws_ecs_service" "this" {
  name            = var.name
  cluster         = var.common.cluster_id
  task_definition = var.task_definition
  desired_count   = var.desired_count
  launch_type     = "FARGATE"

  network_configuration {
    subnets         = var.common.subnets
    security_groups = var.common.security_groups
  }

  service_connect_configuration {
    enabled   = true
    namespace = var.common.namespace_arn

    service {
      port_name = "http"
      # 생략하면 port_name 이 이름이 되어 서비스끼리 겹친다
      discovery_name = var.name
      client_alias {
        dns_name = var.name
        port     = var.port
      }
    }
  }

  dynamic "service_registries" {
    for_each = var.service_registry_arn == null ? [] : [var.service_registry_arn]
    content {
      registry_arn = service_registries.value
    }
  }

  dynamic "load_balancer" {
    for_each = var.target_group_arn == null ? [] : [var.target_group_arn]
    content {
      target_group_arn = load_balancer.value
      container_name   = var.name
      container_port   = var.port
    }
  }
}
