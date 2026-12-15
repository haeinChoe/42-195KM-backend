resource "random_password" "db" {
  length  = 20
  special = false
}

# RDS PostgreSQL 하나에 서비스별 데이터베이스를 만든다 (init.sql 과 같은 방식).
resource "aws_db_subnet_group" "this" {
  name       = "db-42195km"
  subnet_ids = local.data_subnet_ids
}

# DB 서버 시간대를 서울로 맞춘다. 앱(JVM)도 Asia/Seoul 이다.
# - timezone 은 동적 파라미터라 값 변경은 재시작 없이 적용된다. 이미 있는 인스턴스에 이 그룹을 처음 붙일 때는
#   RDS 가 그룹 변경을 재부팅 때 반영한다(pending-reboot).
# - log_timezone 은 건드리지 않는다. RDS 는 로그 시각을 UTC 로 두는 것이 기본이고(CloudWatch 와도 맞는다),
#   RDS 에서 이 값을 바꿀 수 있는지는 확인하지 못했다.
# - Java 앱은 PostgreSQL JDBC 드라이버가 접속할 때 JVM 시간대를 세션에 알리므로, 이 파라미터는 psql 같은
#   JDBC 밖의 접속과 DB 안의 now() 기본값에 영향을 준다.
resource "aws_db_parameter_group" "this" {
  name        = "pg-42195km"
  family      = "postgres16"
  description = "42.195km RDS PostgreSQL 16"

  parameter {
    name  = "timezone"
    value = "Asia/Seoul"
  }
}

resource "aws_db_instance" "this" {
  identifier             = "rds-42195km"
  engine                 = "postgres"
  engine_version         = "16"
  instance_class         = "db.t3.micro"
  allocated_storage      = 20
  username               = "postgres"
  password               = random_password.db.result
  db_subnet_group_name   = aws_db_subnet_group.this.name
  parameter_group_name   = aws_db_parameter_group.this.name
  vpc_security_group_ids = [aws_security_group.data.id]
  skip_final_snapshot    = true
}

# ElastiCache Redis: auth-service 의 토큰 저장소
resource "aws_elasticache_subnet_group" "this" {
  count = var.recap_only ? 0 : 1

  name       = "redis-42195km"
  subnet_ids = local.data_subnet_ids
}

resource "aws_elasticache_replication_group" "this" {
  count = var.recap_only ? 0 : 1

  replication_group_id = "redis-42195km"
  description          = "42.195km redis"
  engine               = "redis"
  node_type            = "cache.t3.micro"
  num_cache_clusters   = 1
  port                 = 6379
  subnet_group_name    = aws_elasticache_subnet_group.this[0].name
  security_group_ids   = [aws_security_group.data.id]
}

# Kafka: 당시에는 EC2에 직접 설치했지만, 재현에서는 관리형(MSK)을 쓴다.
# floci 는 MSK 를 Redpanda 컨테이너로 띄운다.
resource "aws_msk_cluster" "this" {
  count = var.recap_only ? 0 : 1

  cluster_name           = "kafka-42195km"
  kafka_version          = "3.6.0"
  number_of_broker_nodes = 2

  broker_node_group_info {
    instance_type   = "kafka.t3.small"
    client_subnets  = local.data_subnet_ids
    security_groups = [aws_security_group.data.id]
  }

  encryption_info {
    encryption_in_transit {
      client_broker = "PLAINTEXT"
    }
  }
}

output "db_address" {
  value = "${aws_db_instance.this.address}:${aws_db_instance.this.port}"
}

output "redis_address" {
  value = var.recap_only ? null : "${one(aws_elasticache_replication_group.this[*].primary_endpoint_address)}:${one(aws_elasticache_replication_group.this[*].port)}"
}

output "kafka_brokers" {
  value = one(aws_msk_cluster.this[*].bootstrap_brokers)
}
