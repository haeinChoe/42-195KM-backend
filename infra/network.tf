# 3티어: public(ALB, NAT) / app(ECS) / data(RDS, Redis, Kafka)
locals {
  subnets = {
    public-a = { cidr = "10.0.0.0/24", az = "ap-northeast-2a" }
    public-c = { cidr = "10.0.1.0/24", az = "ap-northeast-2c" }
    app-a    = { cidr = "10.0.10.0/24", az = "ap-northeast-2a" }
    app-c    = { cidr = "10.0.11.0/24", az = "ap-northeast-2c" }
    data-a   = { cidr = "10.0.20.0/24", az = "ap-northeast-2a" }
    data-c   = { cidr = "10.0.21.0/24", az = "ap-northeast-2c" }
  }

  public_subnet_ids = [aws_subnet.this["public-a"].id, aws_subnet.this["public-c"].id]
  app_subnet_ids    = [aws_subnet.this["app-a"].id, aws_subnet.this["app-c"].id]
  data_subnet_ids   = [aws_subnet.this["data-a"].id, aws_subnet.this["data-c"].id]
}

resource "aws_vpc" "this" {
  cidr_block           = "10.0.0.0/16"
  enable_dns_hostnames = true
  tags                 = { Name = "vpc-42195km" }
}

resource "aws_subnet" "this" {
  for_each          = local.subnets
  vpc_id            = aws_vpc.this.id
  cidr_block        = each.value.cidr
  availability_zone = each.value.az
  tags              = { Name = each.key }
}

resource "aws_internet_gateway" "this" {
  vpc_id = aws_vpc.this.id
}

resource "aws_eip" "nat" {
  domain = "vpc"
}

resource "aws_nat_gateway" "this" {
  allocation_id = aws_eip.nat.id
  subnet_id     = aws_subnet.this["public-a"].id
}

# public 서브넷은 인터넷 게이트웨이로, private 서브넷의 바깥 방향 통신은 NAT로 나간다.
resource "aws_route_table" "public" {
  vpc_id = aws_vpc.this.id
  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.this.id
  }
}

resource "aws_route_table" "private" {
  vpc_id = aws_vpc.this.id
  route {
    cidr_block     = "0.0.0.0/0"
    nat_gateway_id = aws_nat_gateway.this.id
  }
}

resource "aws_route_table_association" "this" {
  for_each       = local.subnets
  subnet_id      = aws_subnet.this[each.key].id
  route_table_id = startswith(each.key, "public") ? aws_route_table.public.id : aws_route_table.private.id
}

# 보안 그룹: 인터넷 → ALB → 앱 → 데이터 순서로만 들어올 수 있다.
resource "aws_security_group" "alb" {
  name   = "alb"
  vpc_id = aws_vpc.this.id

  ingress {
    from_port   = 80
    to_port     = 80
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "app" {
  name   = "app"
  vpc_id = aws_vpc.this.id

  ingress {
    description     = "ALB to gateway"
    from_port       = 19091
    to_port         = 19091
    protocol        = "tcp"
    security_groups = [aws_security_group.alb.id]
  }
  ingress {
    description = "service to service"
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    self        = true
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "data" {
  name   = "data"
  vpc_id = aws_vpc.this.id

  ingress {
    from_port       = 0
    to_port         = 0
    protocol        = "-1"
    security_groups = [aws_security_group.app.id]
  }
}

# Private 서브넷의 배치가 NAT Gateway를 거치지 않고 S3에 무료($0)로 직접 붙도록 Gateway Endpoint 추가
resource "aws_vpc_endpoint" "s3" {
  count = local.floci ? 0 : 1

  vpc_id            = aws_vpc.this.id
  service_name      = "com.amazonaws.${data.aws_region.current.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.private.id]

  tags = { Name = "vpce-s3-42195km" }
}
