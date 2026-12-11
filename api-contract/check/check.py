"""실행 중인 스택에 시나리오를 돌리고, 모든 응답(상태 코드, 헤더, 본문)을 api-contract/openapi.yaml 과 대조한다.

환경 변수 (모두 선택)
  GATEWAY_URL   게이트웨이 주소 (기본 http://localhost:8080). 401(토큰 없음) 케이스는 게이트웨이를 거칠 때만 돈다.
  USER_URL / AUTH_URL / RUNNING_RECORD_URL
                게이트웨이 없이 서비스 포트로 직접 칠 때 서비스별 주소를 덮어쓴다 (예: http://localhost:19003).
  CONTRACT      계약 파일 경로 (기본: 이 파일 옆의 ../openapi.yaml)

종료 코드 0 = 구현된 모든 operation이 계약대로 응답, 1 = 하나라도 어긋남.
"""
import os
import sys
import time
import uuid
from pathlib import Path

import requests
import yaml
from openapi_core import OpenAPI
from openapi_core.contrib.requests import RequestsOpenAPIRequest, RequestsOpenAPIResponse

GATEWAY = os.environ.get("GATEWAY_URL", "http://localhost:8080").rstrip("/")
USER = os.environ.get("USER_URL", GATEWAY).rstrip("/")
AUTH = os.environ.get("AUTH_URL", GATEWAY).rstrip("/")
RR = os.environ.get("RUNNING_RECORD_URL", GATEWAY).rstrip("/")
VIA_GATEWAY = RR == GATEWAY  # 서비스를 직접 치면 토큰 검증(401)이 없다
CONTRACT = Path(os.environ.get("CONTRACT", Path(__file__).parent.parent / "openapi.yaml"))

spec = yaml.safe_load(CONTRACT.read_text(encoding="utf-8"))
validators = {}  # base URL -> OpenAPI. 계약의 servers 대신 실제로 친 주소를 서버로 보게 한다


def validator_for(base):
    if base not in validators:
        validators[base] = OpenAPI.from_dict({**spec, "servers": [{"url": base}]})
    return validators[base]


results = []  # (ok, label, detail)
covered = set()  # 시나리오가 호출한 operationId


def call(base, op_id, label, method, path, expect, headers=None, **kw):
    """요청을 보내고, 기대한 상태 코드인지 + 계약과 맞는지 확인한다. 응답을 돌려준다."""
    req = requests.Request(method, base + path, headers=headers or {}, **kw)
    resp = requests.Session().send(req.prepare(), timeout=30)
    covered.add(op_id)
    problems = []
    if resp.status_code != expect:
        problems.append(f"expected HTTP {expect}, got {resp.status_code}")
    try:  # 계약에 없는 상태 코드/헤더/본문 모양이면 여기서 예외가 난다
        validator_for(base).validate_response(RequestsOpenAPIRequest(req), RequestsOpenAPIResponse(resp))
    except Exception as e:  # noqa: BLE001
        problems.append(f"contract: {type(e).__name__}")
        while e is not None:  # 사슬의 끝에 jsonschema가 알려 주는 구체적인 이유가 있다
            for se in getattr(e, "schema_errors", None) or []:
                problems.append(f"{'/'.join(map(str, se.absolute_path)) or '(root)'}: {se.message[:200]}")
            e = e.__cause__
    results.append((not problems, f"{op_id}: {label} -> {resp.status_code}", "; ".join(problems)))
    return resp


def main():
    name = "contract" + uuid.uuid4().hex[:8]  # 다시 돌려도 중복 가입이 안 되게 매번 새 이름
    signup = {"username": name, "password": "Test1234!", "email": f"{name}@example.com", "birth": "1995-01-01",
              "gender": "M", "role": "NORMAL", "mediaId": "U000TEST", "phone": "010-0000-0000"}
    j = {"Content-Type": "application/json"}

    # ----- signup -----
    user = call(USER, "signup", "ok", "POST", "/api/v1/users", 201, j, json=signup).json()["data"]
    call(USER, "signup", "blank username + bad email (validation)", "POST", "/api/v1/users", 400, j,
         json={**signup, "username": "", "email": "bad"})
    call(USER, "signup", "duplicate username", "POST", "/api/v1/users", 400, j, json=signup)
    call(USER, "signup", "malformed JSON (Spring default)", "POST", "/api/v1/users", 400, j, data="{bad")

    # ----- login (auth-service는 Kafka 이벤트로 유저를 받으므로 잠깐 404일 수 있다: 통과할 때까지 재시도) -----
    creds = {"username": name, "password": "Test1234!"}
    for _ in range(20):
        r = requests.post(AUTH + "/api/v1/auth/login", json=creds, timeout=30)
        if r.status_code == 200:
            break
        time.sleep(1)
    login = call(AUTH, "login", "ok", "POST", "/api/v1/auth/login", 200, j, json=creds)
    assert login.headers["Authorization"] == login.json()["data"]["accessToken"], "header and body token differ"
    assert login.headers["Refresh-Token"] == login.json()["data"]["refreshToken"], "header and body token differ"
    call(AUTH, "login", "wrong password", "POST", "/api/v1/auth/login", 400, j, json={**creds, "password": "nope"})
    call(AUTH, "login", "unknown user", "POST", "/api/v1/auth/login", 404, j, json={"username": "nobody-" + name, "password": "x"})
    call(AUTH, "login", "blank fields (validation)", "POST", "/api/v1/auth/login", 400, j, json={"username": "", "password": ""})
    auth = {"Authorization": login.headers["Authorization"]}  # "Bearer ..." 그대로 보낸다

    # ----- running records -----
    body = {"userId": user["id"], "distance": 5.2, "timer": "PT30M", "pace": 5.77}
    if VIA_GATEWAY:
        call(RR, "createRunningRecord", "no token (gateway 401)", "POST", "/api/v1/running-records", 401, j, json=body)
        call(RR, "createRunningRecord", "garbage token (gateway 401)", "POST", "/api/v1/running-records", 401,
             {**j, "Authorization": "Bearer garbage"}, json=body)
    rec = call(RR, "createRunningRecord", "ok (HTTP 200, body.status 201)", "POST", "/api/v1/running-records", 200,
               {**j, **auth}, json=body).json()["data"]
    call(RR, "createRunningRecord", "without userId (500 envelope)", "POST", "/api/v1/running-records", 500,
         {**j, **auth}, json={"distance": 1})
    call(RR, "createRunningRecord", "malformed JSON (Spring default)", "POST", "/api/v1/running-records", 400,
         {**j, **auth}, data="{bad")

    rid = "/api/v1/running-records/"
    got = call(RR, "getRunningRecord", "ok", "GET", rid + rec["id"], 200, auth).json()["data"]
    assert got == rec, "get returned something else than create"
    call(RR, "getRunningRecord", "unknown id (500 envelope, no 404)", "GET", rid + str(uuid.uuid4()), 500, auth)
    call(RR, "getRunningRecord", "malformed id (Spring default)", "GET", rid + "not-a-uuid", 400, auth)
    if VIA_GATEWAY:
        call(RR, "getRunningRecord", "no token (gateway 401)", "GET", rid + rec["id"], 401)

    call(RR, "listRunningRecords", "ok", "GET", "/api/v1/running-records?page=0&size=2", 200, auth)
    call(RR, "listRunningRecords", "page past the end (empty)", "GET", "/api/v1/running-records?page=9999", 200, auth)
    call(RR, "listRunningRecords", "size=0 (500 Spring default)", "GET", "/api/v1/running-records?size=0", 500, auth)
    call(RR, "listRunningRecords", "page=abc (Spring default)", "GET", "/api/v1/running-records?page=abc", 400, auth)
    if VIA_GATEWAY:
        call(RR, "listRunningRecords", "no token (gateway 401)", "GET", "/api/v1/running-records", 401)

    s = "/api/v1/running-records/search"
    call(RR, "searchRunningRecords", "ok with createdAt", "GET", f"{s}?userId={user['id']}&createdAt=2026-01-01T00:00:00&size=1", 200, auth)
    call(RR, "searchRunningRecords", "ok without createdAt", "GET", f"{s}?userId={user['id']}", 200, auth)
    call(RR, "searchRunningRecords", "missing userId (Spring default)", "GET", s, 400, auth)
    call(RR, "searchRunningRecords", "createdAt without time (Spring default)", "GET", f"{s}?userId={user['id']}&createdAt=2026-01-01", 400, auth)
    if VIA_GATEWAY:
        call(RR, "searchRunningRecords", "no token (gateway 401)", "GET", f"{s}?userId={user['id']}", 401)


def coverage():
    """계약의 operation과 시나리오를 맞춰 본다: 구현된 operation은 모두 시나리오가 있어야 한다."""
    ok = True
    for path, item in spec["paths"].items():
        for method, op in item.items():
            if method not in ("get", "post", "put", "patch", "delete"):
                continue
            op_id = op["operationId"]
            if op.get("x-implemented") is False:
                print(f"SKIP  {op_id} ({method.upper()} {path}): x-implemented: false")
            elif op_id not in covered:
                print(f"FAIL  {op_id} ({method.upper()} {path}): in the contract but not in the scenario")
                ok = False
    return ok


if __name__ == "__main__":
    print(f"contract {CONTRACT}\nuser={USER} auth={AUTH} running-record={RR} (401 cases: {'on' if VIA_GATEWAY else 'off, direct service ports'})")
    try:
        main()
    except (requests.RequestException, AssertionError) as e:
        results.append((False, "scenario aborted", f"{type(e).__name__}: {e}"))
    for ok, label, detail in results:
        print(("PASS  " if ok else "FAIL  ") + label + ("" if ok else f"\n        {detail}"))
    cov_ok = coverage()
    failed = sum(not ok for ok, _, _ in results)
    print(f"\n{len(results) - failed}/{len(results)} responses match the contract" + ("" if cov_ok else "; coverage gap"))
    sys.exit(0 if failed == 0 and cov_ok else 1)
