terraform {
  required_providers {
    aws    = { source = "hashicorp/aws", version = "~> 6.0" }
    random = { source = "hashicorp/random", version = "~> 3.0" }
  }
}

# 기본은 실제 AWS. `terraform workspace select floci` 를 하면 내 PC의 floci 를 가리킨다.
# 워크스페이스마다 state 가 따로 저장되어 시험 기록이 실제 인프라 기록과 섞이지 않는다.
# https://developer.hashicorp.com/terraform/language/state/workspaces
locals {
  floci = terraform.workspace == "floci"
}

provider "aws" {
  region  = "ap-northeast-2"
  profile = local.floci ? null : var.aws_profile

  # floci 에서는 가짜 키로 고정해 진짜 자격 증명이 쓰이지 않게 한다.
  # 실제 AWS 에서는 null 이라 PC에 로그인한 자격 증명을 쓴다.
  access_key = local.floci ? "test" : null
  secret_key = local.floci ? "test" : null

  skip_credentials_validation = local.floci
  skip_metadata_api_check     = local.floci
  skip_requesting_account_id  = local.floci
  s3_use_path_style           = local.floci

  dynamic "endpoints" {
    for_each = local.floci ? ["http://localhost:4566"] : []
    content {
      cloudwatchlogs   = endpoints.value
      ec2              = endpoints.value
      ecr              = endpoints.value
      ecs              = endpoints.value
      elasticache      = endpoints.value
      elbv2            = endpoints.value
      iam              = endpoints.value
      kafka            = endpoints.value
      rds              = endpoints.value
      route53          = endpoints.value
      s3               = endpoints.value
      scheduler        = endpoints.value
      servicediscovery = endpoints.value
      ses              = endpoints.value
      sesv2            = endpoints.value
      sfn              = endpoints.value
      sts              = endpoints.value
    }
  }
}
