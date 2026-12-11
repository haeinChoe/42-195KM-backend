resource "random_password" "db" {
  length  = 20
  special = false
}

# RDS PostgreSQL 하나에 서비스별 데이터베이스를 만든다 (init.sql 과 같은 방식).
resource "aws_db_subnet_group" "this" {
  name       = "db-42195km"
  subnet_ids = local.data_subnet_ids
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
  vpc_security_group_ids = [aws_security_group.data.id]
  skip_final_snapshot    = true
}

# ElastiCache Redis: auth-service 의 토큰 저장소
resource "aws_elasticache_subnet_group" "this" {
  name       = "redis-42195km"
  subnet_ids = local.data_subnet_ids
}

resource "aws_elasticache_replication_group" "this" {
  replication_group_id = "redis-42195km"
  description          = "42.195km redis"
  engine               = "redis"
  node_type            = "cache.t3.micro"
  num_cache_clusters   = 1
  port                 = 6379
  subnet_group_name    = aws_elasticache_subnet_group.this.name
  security_group_ids   = [aws_security_group.data.id]
}

# Kafka: 당시에는 EC2에 직접 설치했지만, 재현에서는 관리형(MSK)을 쓴다.
# floci 는 MSK 를 Redpanda 컨테이너로 띄운다.
resource "aws_msk_cluster" "this" {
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
  value = "${aws_elasticache_replication_group.this.primary_endpoint_address}:${aws_elasticache_replication_group.this.port}"
}

output "kafka_brokers" {
  value = aws_msk_cluster.this.bootstrap_brokers
}
