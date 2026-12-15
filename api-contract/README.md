# API 계약 (api-contract)

데모 프론트엔드가 호출하는 API의 **손으로 관리하는 계약**이다. 파일은 `openapi.yaml` 하나이고 OpenAPI 3.0.3이다.
**프론트엔드의 단일 기준(source of truth)**이다. 클라이언트 타입과 목(mock)은 이 파일에서 생성한다.

## 왜 있나

- 팀의 Notion 명세는 엔드포인트(메서드, URL, 권한)만 있고 요청/응답 필드가 비어 있다.
- springdoc(`/v3/api-docs`)은 어떤 필드도 `required`로 표시하지 않아서, 그대로 타입을 만들면 모든 필드가 optional이 된다.
- 이 계약은 필드마다 `required`/`nullable`을 코드(엔티티 `nullable=false`, DTO 생성 방식)와 실제 응답으로 확인해 적었다.
  백엔드 코드를 바꾸지 않고, **백엔드가 실제로 하는 일**을 적는다 (이상한 동작도 `info.description`의 "Backend quirks"에 적어 둔다).

범위는 회원가입, 로그인, 러닝 기록(생성/단건/목록/검색), 리캡이다. 경로는 게이트웨이 기준이다.
리캡은 userrecap-service에 구현되어 있고 검증 대상이다. 아직 컨트롤러가 없는 operation을 계약에 먼저 적을 때는
그 operation에 `x-implemented: false`를 붙이면 검증 스크립트가 건너뛴다. 구현하면 플래그를 지우고 `check/check.py`
시나리오에 호출을 추가한다.

## 검증: 계약이 거짓말하지 않는지

`check/check.py`가 실행 중인 스택에 시나리오(정상 + 오류 케이스)를 보내고, 모든 응답의 상태 코드, 헤더, 본문을
[openapi-core](https://openapi-core.readthedocs.io/)로 계약과 대조한다. 계약에 없는 상태 코드, 없는 필드(모든 객체가
`additionalProperties: false`), 빠진 필수 필드, 틀린 타입은 모두 실패한다. 구현된 operation인데 시나리오에 없으면 그것도 실패한다.

```bash
cd api-contract/check
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt

# 게이트웨이를 거치는 경우 (기본 http://localhost:8080). 토큰 없음 -> 401 케이스까지 돈다
GATEWAY_URL=http://localhost:8080 python check.py

# 게이트웨이 없이 서비스 포트로 직접 (401 케이스는 건너뜀)
USER_URL=http://localhost:19003 AUTH_URL=http://localhost:19027 RUNNING_RECORD_URL=http://localhost:19021 \
  USER_RECAP_URL=http://localhost:19024 python check.py
```

직접 칠 때 리캡 서비스에는 토큰 대신 게이트웨이가 넣어 줄 `X-User-Id` / `X-User-Role` 헤더를 보낸다.

종료 코드 0이면 통과, 1이면 어긋난 응답이 있다는 뜻이다. 스택에는 user, auth, runningrecord, userrecap 서비스와 (선택) 게이트웨이,
그리고 이들이 쓰는 PostgreSQL, Redis, Kafka가 필요하다. 가입 때마다 새 username을 쓰므로 같은 DB에 여러 번 돌려도 된다.
리캡 시나리오는 MASTER와 NORMAL 사용자를 가입시키고, 이번 달에 러닝 기록을 만든 뒤 작업을 시작(202)해 끝날 때까지 폴링하고
(러닝 기록의 `createdAt`은 서버가 "지금"으로 정하므로 대상 월은 이번 달(서울 시간대)이다), 리캡 조회, 같은 달 재실행(결과 교체),
권한 오류(403), 없는 실행(404), 같은 달 동시 시작(409)을 확인한다.
그 달의 파일 작업(`POST /api/v1/app/userRecaps/jobs/files`)도 확인한다: 권한·입력 오류, 계산되지 않은 달(409 `RECAP_NOT_CALCULATED`),
작업 시작·폴링(step 구성, 파티션 합계), 같은 달 다시 시작(올릴 파일이 없어야 한다). 이 성공 경로는 userrecap-service가 S3에
접속할 수 있어야 한다(`RECAP_FILE_BUCKET`, 로컬 에뮬레이터면 `RECAP_FILE_S3_ENDPOINT` 등. `userrecap-service/src/main/resources/application.yml`
참고). 파일 작업의 같은 달 동시 시작(409 `RECAP_FILE_JOB_ALREADY_RUNNING`)은 작업이 너무 빨리 끝나 겹치지 않을 수 있어 시나리오에서 뺐다
잘못된 JSON, UUID가 아닌 id, 없는 파라미터, 잘못된 메서드·Content-Type·경로처럼 예전에는 Spring 기본 본문으로 나오던 오류도 모두 envelope인지 (`code` 포함) 확인한다. 409는 요청 4개를 동시에 보내 작업이 도는 동안 겹치게 하는
방식이라 이론상 겹치지 않을 수 있어서 최대 3번 다시 시도한다.
백엔드를 고치면서 응답이 바뀌면 이 검증이 실패하므로, 그때 계약을 같이 고친다 (PR에서 한 번에).

## 클라이언트 생성 (Orval)

```bash
npm i -D orval @faker-js/faker msw typescript
```

`orval.config.cjs`:

```js
module.exports = {
  demo: {
    input: '../api-contract/openapi.yaml', // 프론트엔드 폴더 기준 경로로 맞춘다
    output: {
      target: './src/api/generated/api.ts',
      schemas: './src/api/generated/model',
      client: 'fetch',
      mock: true, // msw 핸들러와 faker 목 데이터
      mode: 'single',
      clean: true,
    },
  },
};
```

```bash
npx orval --config orval.config.cjs
```

- 필수 필드는 `?` 없이, 선택 필드만 `?`로 생성된다 (예: 검색의 `createdAt?`).
- 이 계약에는 `null`이 오는 필드가 없어서 `nullable`이 없다. 나중에 생기면 `nullable: true`로 적고 `T | null`로 생성된다.
- 응답 타입은 상태 코드별 유니온이다 (`createRunningRecordResponse200 | ...400 | ...401 | ...500`).
  401은 본문이 비어 있고(게이트웨이), 그 밖의 오류는 모두 하나의 모양(`ApiErrorResponse`)이다.
- 생성 폴더는 커밋하지 않고 빌드 단계에서 만들거나, 커밋한다면 계약과 같은 PR에서 갱신한다.

## 알아 둘 것

- `Authorization` 응답 헤더와 `data.accessToken`은 같은 문자열이고 `Bearer `가 이미 붙어 있다. 그대로 요청 헤더에 넣는다.
- 오류 응답이 두 종류다 (서비스의 공통 envelope, 게이트웨이의 빈 본문 401). 오류 코드 표는 `openapi.yaml`의 `info.description`.
- 시간대: 서비스와 DB는 모두 `Asia/Seoul`이다. 리캡 응답의 시각은 `+09:00` 오프셋이 있고(`date-time`), 다른 서비스의 시각은 오프셋 없는 서울 시각이다.
