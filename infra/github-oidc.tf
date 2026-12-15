# GitHub Actions 가 저장된 AWS 키 없이 배포하게 하는 설정 (OIDC).
# 워크플로가 실행되면 GitHub 가 "이 저장소의 이 브랜치"라는 토큰을 발급하고,
# AWS 는 그 토큰을 확인한 뒤 1시간짜리 임시 권한을 준다.
# https://docs.github.com/en/actions/how-tos/secure-your-work/security-harden-deployments/oidc-in-aws

variable "github_oidc_provider_arn" {
  description = "AWS 계정에 GitHub OIDC provider 가 이미 있으면 그 ARN. 계정당 하나만 만들 수 있다."
  type        = string
  default     = null
}

variable "github_oidc_subject" {
  description = "배포를 허용할 저장소와 브랜치"
  type        = string
  # 이 저장소는 이름 뒤에 바뀌지 않는 고유 번호가 붙는 형식을 쓴다.
  # 확인: gh api repos/<소유자>/<저장소>/actions/oidc/customization/sub
  default = "repo:haeinChoe@280029171/42-195KM-backend@1492174435:ref:refs/heads/release"
}

data "aws_caller_identity" "current" {}
data "aws_region" "current" {}

locals {
  enable_github_oidc       = !var.recap_only
  github_oidc_provider_arn = local.enable_github_oidc ? coalesce(var.github_oidc_provider_arn, one(aws_iam_openid_connect_provider.github[*].arn)) : null
  ecs_arn                  = "arn:aws:ecs:${data.aws_region.current.region}:${data.aws_caller_identity.current.account_id}"
}

resource "aws_iam_openid_connect_provider" "github" {
  count = local.enable_github_oidc && var.github_oidc_provider_arn == null ? 1 : 0

  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

# 누가 이 역할을 쓸 수 있는가: 위에 적은 저장소의 release 브랜치만
data "aws_iam_policy_document" "github_assume" {
  count = local.enable_github_oidc ? 1 : 0

  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = [local.github_oidc_provider_arn]
    }

    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = [var.github_oidc_subject]
    }
  }
}

# 무엇을 할 수 있는가: deploy.yml 이 하는 일(이미지 올리기, 서비스 교체)만
data "aws_iam_policy_document" "github_deploy" {
  count = local.enable_github_oidc ? 1 : 0

  statement {
    sid       = "EcrLogin"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"] # 저장소를 지정할 수 없는 권한
  }

  statement {
    sid = "PushImage"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:InitiateLayerUpload",
      "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload",
      "ecr:PutImage",
    ]
    resources = [for r in aws_ecr_repository.this : r.arn]
  }

  statement {
    sid       = "ReadTaskDefinition"
    actions   = ["ecs:DescribeTaskDefinition"]
    resources = ["*"] # 리소스를 지정할 수 없는 권한
  }

  statement {
    sid       = "RegisterTaskDefinition"
    actions   = ["ecs:RegisterTaskDefinition"]
    resources = [for name in keys(local.services) : "${local.ecs_arn}:task-definition/${name}:*"]
  }

  statement {
    sid       = "DeployService"
    actions   = ["ecs:DescribeServices", "ecs:UpdateService"]
    resources = [for name in keys(local.services) : "${local.ecs_arn}:service/${aws_ecs_cluster.this.name}/${name}"]
  }

  # 새 태스크 정의에 실행 역할을 지정하려면 필요하다
  statement {
    sid       = "PassExecutionRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.task_execution.arn]

    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "github_deploy" {
  count = local.enable_github_oidc ? 1 : 0

  name               = "github-deploy-42195km"
  assume_role_policy = data.aws_iam_policy_document.github_assume[0].json
}

resource "aws_iam_role_policy" "github_deploy" {
  count = local.enable_github_oidc ? 1 : 0

  name   = "deploy"
  role   = aws_iam_role.github_deploy[0].id
  policy = data.aws_iam_policy_document.github_deploy[0].json
}

# 이 값을 GitHub 저장소의 Variables 에 AWS_DEPLOY_ROLE_ARN 으로 등록한다
output "github_deploy_role_arn" {
  value = one(aws_iam_role.github_deploy[*].arn)
}
