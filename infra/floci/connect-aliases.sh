#!/usr/bin/env bash
# floci 전용. floci(2.6.0)는 Service Connect 설정을 받아 주지만 이름 연결은 만들지 않아서,
# 태스크 컨테이너에 같은 이름(= ECS 서비스 이름)의 Docker 별칭을 붙여 준다.
# 실제 AWS에서는 Service Connect가 하는 일이라 필요 없다.
set -e
net=floci-sc
docker network inspect $net >/dev/null 2>&1 || docker network create $net >/dev/null

for c in $(docker ps --format '{{.Names}}' | grep '^floci-aws-ecs-'); do
  name=$(echo "$c" | sed -E 's/^floci-aws-ecs-[0-9a-f]+-//')
  # 이미 연결된 컨테이너는 건너뛴다
  docker inspect "$c" --format '{{json .NetworkSettings.Networks}}' | grep -q "\"$net\"" && continue
  docker network connect --alias "$name" $net "$c"
  echo "연결: $name"
done
