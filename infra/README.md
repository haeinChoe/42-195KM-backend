# 42.195KM 인프라 (Terraform)

2025년에 콘솔로 만들었던 AWS 구조를 나중에 Terraform 으로 다시 작성한 것.
앱 11개를 모두 올린다. 당시의 Eureka 서버는 없애고 ECS Service Connect 로 서로를 찾는다.

```
인터넷 → ALB → gateway → 서비스 10개 ─┬─ RDS(PostgreSQL)
                                      ├─ ElastiCache(Redis)
                                      └─ MSK(Kafka)
    서비스끼리는 http://<서비스명>:<포트> 로 부른다 (Service Connect)
```

| 파일 | 내용 |
|---|---|
| `providers.tf` | 실제 AWS 와 floci 중 어디에 만들지 |
| `network.tf` | VPC, 3티어 서브넷, NAT, 보안 그룹 |
| `data.tf` | RDS, ElastiCache, MSK |
| `app.tf` | 서비스별 환경 변수, ECR, ECS 태스크, ALB |
| `recap-batch.tf` | 리캡 배치 파이프라인 (S3, SES, ECS RunTask, Step Functions, Scheduler) |
| `services.tf`, `ecs-service/` | ECS 서비스와 Service Connect, 만드는 순서 |
| `variables.tf` | Slack, Google Cloud 키 (기본값은 가짜) |
| `github-oidc.tf` | GitHub Actions 가 키 없이 배포하는 역할 |
| `floci/` | 내 PC에서 시험할 때만 쓰는 스크립트 |

## AWS 에 배포

- 2026-12-15: 리캡 배치와 관련 서비스를 실제 AWS에 배포해 5만 명 배치를 측정한 뒤 자원을 삭제했다.
- 11개 서비스 전체는 로컬 에뮬레이터(Floci)에서만 확인했다.

### 먼저 고칠 것

- 데이터베이스 생성(`init.sql` 실행)은 VPC 안에서 해야 한다.
- Kafka: 일부 토픽이 복제본 3개를 요구하는데 브로커는 2개다. 브로커를 늘리거나 복제본 수를 줄인다 (`recap_only=true`에서는 MSK 자체를 생성하지 않는다).
- 챗봇: 키 파일을 이미지에 넣는 방식이라 바꾸는 것이 좋다. 설정된 Gemini 모델이 아직 제공되는지도 확인한다.
- 랭킹(`ddl-auto: create`)은 재시작하면 데이터가 지워진다. (`userrecap-service`와 `recap-batch`는 `var.userrecap_ddl_auto`, `var.recap_batch_ddl_auto`로 덮어씀)
- 비밀번호와 JWT 키는 환경 변수 대신 Secrets Manager 로 넘기는 것이 좋다.

### 리캡 배치 최소 검증 (`recap_only = true`)

MSK, Redis, 리캡과 무관한 7개 앱을 빼고 `gateway`, `user-service`, `runningrecord-service`, `userrecap-service`, RDS, ALB, 배치 파이프라인만 띄우려면 아래 변수를 넘긴다.

```bash
terraform -chdir=infra apply \
  -var recap_only=true \
  -var recap_delivery_rate_limit=1.0 \
  -var recap_from_address=<SES_인증된_발신_이메일>
```

- 배치 단독 실행(`RunTask`)은 Service Connect 사이드카가 붙지 않으므로 Cloud Map Private DNS(`42195km.internal`)를 통해 `runningrecord-service` · `user-service`를 호출한다.
- Private 서브넷의 S3 트래픽은 무료 S3 Gateway Endpoint(`vpce-s3-42195km`)로 우회한다.

### 순서

`.github/workflows/deploy.yml` 은 `release` 브랜치에 push 하면 바뀐 서비스를 배포한다. AWS 키는 저장하지 않는다.

1. Terraform 으로 인프라를 만든다.

```bash
terraform -chdir=infra workspace select default && terraform -chdir=infra apply
```

2. GitHub 저장소 Settings → Secrets and variables → Actions 에 등록한다.
   - Variables: `AWS_DEPLOY_ROLE_ARN` = `terraform -chdir=infra output -raw github_deploy_role_arn` 의 값
   - Secrets: `GOOGLE_KEY_JSON` = Google 서비스 계정 키 파일의 내용
3. 코드를 `release` 에 반영한다. 수동으로 실행할 때도 브랜치는 `release` 를 고른다. 다른 브랜치에서는 AWS 로그인이 거부된다.

AWS 계정에 GitHub OIDC provider 가 이미 있으면 1번에 `-var github_oidc_provider_arn=<ARN>` 을 붙인다.

## 내 PC에서 시험 (floci)

floci 는 AWS 를 PC에서 흉내 내는 도구다. 요금 없이 구조를 확인할 수 있다.
저장소 루트에서 시작한다.

```bash
docker network create floci-42195
docker run -d --name floci-42195 --network floci-42195 --network-alias floci -u root \
  -p 127.0.0.1:4566:4566 -p 127.0.0.1:8080:80 \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e FLOCI_HOSTNAME=floci -e FLOCI_SERVICES_DOCKER_NETWORK=floci-42195 \
  -e FLOCI_DEFAULT_REGION=ap-northeast-2 floci/floci:2.6.0
```

1. `floci` 워크스페이스로 바꾸고, DB 와 이미지 저장소를 먼저 만든다.

```bash
terraform -chdir=infra init
terraform -chdir=infra workspace select -or-create floci
terraform -chdir=infra apply -target=aws_db_instance.this -target=aws_ecr_repository.this
```

2. 서비스가 쓸 데이터베이스를 만든다. floci 의 PostgreSQL 에는 pgvector 가 없어서 챗봇 테이블 생성은 실패한다 (RDS 에는 있다).

```bash
export PGPASSWORD=$(jq -r '.resources[]|select(.type=="random_password" and .name=="db")|.instances[0].attributes.result' infra/terraform.tfstate.d/floci/terraform.tfstate) && docker run --rm --network floci-42195 -e PGPASSWORD -v "$PWD/init.sql:/init.sql:ro" postgres:16-alpine psql -h floci -p 7001 -U postgres -f /init.sql
```

3. 챗봇용 가짜 키를 만들고, 이미지를 빌드해서 올린 뒤, 키를 지운다. (zsh 에서는 `$s:latest` 가 깨지므로 `${s}` 로 쓴다)

```bash
bash infra/floci/make-fake-google-key.sh &&
for s in gateway user-service auth-service crew-service competition-service chatbot-service alert-service achivement-service runningrecord-service userrecap-service ranking-service; do
  img="localhost:4566/000000000000/ap-northeast-2/42-195km/${s}:latest"
  docker build -f "${s}/Dockerfile" -t "$img" . && docker push "$img"
done &&
rm chatbot-service/src/main/resources/google-account.json
```

4. 나머지를 전부 만든다. 앱이 모두 뜨는 데 몇 분 걸린다.

```bash
terraform -chdir=infra apply
```

5. 컨테이너가 모두 뜬 뒤 서비스 이름을 연결한다. 컨테이너가 새로 만들어지면 다시 실행한다.

```bash
bash infra/floci/connect-aliases.sh
```

### 확인

```bash
curl -i -X POST localhost:8080/api/v1/users -H 'Content-Type: application/json' -d '{"username":"runner01","password":"Test1234!","email":"runner01@example.com","birth":"1995-01-01","gender":"M","role":"NORMAL","mediaId":"U000TEST","phone":"010-0000-0000"}'
```

가입 정보는 Kafka 를 거쳐 인증 서비스에 저장되므로, 몇 초 뒤에 로그인한다.

```bash
curl -i -X POST localhost:8080/api/v1/auth/login -H 'Content-Type: application/json' -d '{"username":"runner01","password":"Test1234!"}'
```

로그인 응답의 `Authorization` 헤더 값을 아래 `<토큰>` 에 넣는다.

```bash
curl -i -X POST localhost:8080/api/v1/crews -H 'Authorization: <토큰>' -H 'Content-Type: application/json' -d '{"name":"한강 러닝크루","description":"test","capacity":10,"isAutoAgree":true}'
```

### 정리

마지막 줄에서 워크스페이스를 실제 AWS(`default`)로 되돌린다.

```bash
terraform -chdir=infra destroy
```

```bash
docker rm -f -v floci-42195 floci-aws-ecr-registry; docker network rm floci-42195 floci-sc
```

```bash
terraform -chdir=infra workspace select default
```

### 이 시험으로 알 수 없는 것

- Service Connect 자체. floci 는 설정만 받고 이름 연결은 하지 않아 `connect-aliases.sh` 로 흉내 냈다.
- floci 는 VPC 라우팅과 NAT 를 흉내 내지 않고, 보안 그룹도 기본값에서는 트래픽을 막지 않는다. 네트워크 격리는 검증되지 않는다.
- IAM 권한, 요금, 인스턴스 크기가 충분한지도 알 수 없다.
- Slack 알림과 챗봇 응답 (가짜 키).
