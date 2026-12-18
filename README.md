# 🍀 four-leaf-backend

> **Four-Leaf** 프로젝트의 백엔드 서비스입니다.  
> 프런트엔드의 요청을 검증해 AI 서버(FastAPI)로 전달하고, AI 서버가 꺼져 있거나 준비 중일 때 사용자에게 보여 줄 안내 문구로 바꿔 주는 API 게이트웨이입니다.

---

## 🏗 기술 스택

| 분류 | 기술 |
|------|------|
| 프레임워크 | Spring Boot 3.3.4 |
| 언어 | Java 21 |
| 빌드 도구 | Maven 3.9 |
| 데이터베이스 | PostgreSQL 16 |
| 헬스체크 | Spring Boot Actuator |
| 컨테이너 | Docker (eclipse-temurin JRE 21 alpine) |
| CI | GitHub Actions |

---

## 🏛 아키텍처

```
Frontend (/chat, /advisor)
      │  POST /api/v1/chat/stream (화면이 쓰는 경로), /api/v1/chat, /api/v1/advisor/ask
      ▼
Nginx /api/ → Backend :8080
      │  Controller: 입력 검증 (빈 질문, 기간 1~124일)
      │  AiService : RestClient (연결 10초, 응답 120초)
      ▼
AI 서버 :8000  POST /api/v1/tutor/chat, /api/v1/tutor/chat/stream, /api/v1/advisor/ask
      │
      ├── Modal vLLM (답변 생성)
      └── PostgreSQL chat_logs (학생 질문 기록, AI 서버가 저장)
```

### Docker 이미지 구조 (멀티스테이지)

```
Stage 1: eclipse-temurin:21-jdk-alpine
  → mvn package -DskipTests → target/*.jar

Stage 2: eclipse-temurin:21-jre-alpine (JRE만 포함, 이미지 경량화)
  → non-root 사용자로 실행
  → JVM 컨테이너 메모리 자동 인식 (-XX:+UseContainerSupport)
```

---

## 📁 프로젝트 구조

```
four-leaf-backend/
├── .github/
│   └── workflows/
│       ├── ci.yml            # PR/push 시 Maven build + test
│       └── trigger-cd.yml    # main push 시 ECR push → infra dispatch
├── src/
│   ├── main/
│   │   ├── java/com/fourleaf/backend/
│   │   │   ├── BackendApplication.java      # 메인 클래스
│   │   │   ├── config/AiClientConfig.java   # AI 서버 RestClient (주소·타임아웃)
│   │   │   ├── controller/
│   │   │   │   ├── ChatController.java      # POST /api/v1/chat, /api/v1/chat/stream
│   │   │   │   ├── AdvisorController.java   # POST /api/v1/advisor/ask
│   │   │   │   └── HealthController.java    # GET /api/hello
│   │   │   ├── service/AiService.java       # AI 서버 호출, 오류를 안내 문구로 변환
│   │   │   └── dto/                         # 요청·응답 (snake_case JSON)
│   │   └── resources/
│   │       └── application.yml              # dev / prod / test 프로파일, ai.service.url
│   └── test/java/com/fourleaf/backend/      # 컨트롤러·서비스 테스트 (AI 서버는 Mock)
├── Dockerfile                # 프로덕션 (JRE21, non-root)
├── Dockerfile.dev            # 로컬 개발용
└── pom.xml                   # Maven 의존성
```

---

## 📦 의존성

| 의존성 | 용도 |
|--------|------|
| `spring-boot-starter-web` | REST API |
| `spring-boot-starter-actuator` | 헬스체크 (`/actuator/health`) |
| `spring-boot-starter-data-jpa` | ORM / DB 연동 |
| `postgresql` | PostgreSQL 드라이버 (runtime) |
| `h2` | 인메모리 DB (test scope만) |

---

## 🔄 CI/CD 파이프라인

### CI (`ci.yml`) — PR + main push

```
mvn compile
  → mvn test (test 프로파일 / H2 인메모리 DB)
  → mvn package -DskipTests
```

> **test 프로파일**: PostgreSQL 없이 H2 인메모리 DB로 테스트 → GitHub Actions에서 별도 DB 없이 실행 가능

### CD (`trigger-cd.yml`) — main push만

```
CI 통과 (mvn verify)
  → mvn package -DskipTests (JAR 생성)
  → Docker image build
  → AWS ECR push (SHA tag + latest)
  → repository_dispatch → four-leaf-infra
    → EC2에 자동 배포
```

---

## 🌐 API 엔드포인트

| Method | 경로 | 설명 |
|--------|------|------|
| `POST` | `/api/v1/chat` | AI 튜터. 요청 `message`, `session_id`(선택), `course_name`(선택) → 응답 `answer`, `sources`, `session_id`, `course_name`, `options`(AI가 되물을 때의 선택지) |
| `POST` | `/api/v1/chat/stream` | AI 튜터 스트리밍. 요청은 `/api/v1/chat`과 같고, 응답은 생성되는 대로 흘러오는 NDJSON(`application/x-ndjson`)입니다. 한 줄에 이벤트 하나: `delta`(답변 조각), `done`(마지막 이벤트, 최종 `answer`·`sources`·`session_id`·`options`), `error`(실패 안내) |
| `POST` | `/api/v1/advisor/ask` | AI 어드바이저. 요청 `question`, `days`(선택, 1~124) → 응답 답변·질문 묶음·집계 |
| `GET` | `/api/hello` | 기본 동작 확인 |
| `GET` | `/actuator/health` | 헬스체크 (CD 파이프라인 사용) |

스트리밍(`/api/v1/chat/stream`)은 응답을 모아 두지 않고 받는 대로 바로 브라우저로 전달합니다(`X-Accel-Buffering: no`). 비동기 응답은 최대 180초까지 기다리며(`spring.mvc.async.request-timeout`), 기본값 30초이면 Modal 콜드 스타트 중에 끊기기 때문입니다. 아래 표의 실패 상황은 스트림에서는 HTTP 오류 대신 `error` 이벤트 한 줄로 전달됩니다(빈 질문만 400 + `error` 이벤트).

AI 서버 응답 처리:

| 상황 | 튜터 응답 | 어드바이저 응답 |
|------|-----------|-----------------|
| 빈 질문 | 400 + 안내 문구 | 400 + 안내 문구 |
| AI 서버 503 (Modal GPU 켜지는 중) | 200 + "AI 모델을 준비하고 있어요…" | 503 + 안내 문구 |
| 연결 실패·타임아웃 | 200 + "점검 중이거나 일시적인 장애…" | 503 + 안내 문구 |

---

## 🔧 Spring 프로파일

| 프로파일 | 사용 환경 | DB |
|----------|-----------|-----|
| `dev` | 로컬 Docker (`docker-compose.dev.yml`) | PostgreSQL (컨테이너) |
| `prod` | EC2 프로덕션 | PostgreSQL (환경변수 기반) |
| `test` | CI / 단위테스트 | H2 인메모리 |

---

## 💻 로컬 개발

### Maven으로 직접 실행

```bash
# Java 21, Maven 필요
export JAVA_HOME=$(/usr/libexec/java_home -v 21)

# 테스트 포함 빌드
mvn verify

# 개발 서버 실행 (dev 프로파일, PostgreSQL 별도 필요)
# dev 프로파일의 DB 주소는 Docker용(db:5432)이므로 로컬에서는 덮어씁니다
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/fourleaf_dev
# AI 서버를 로컬에서 띄웠다면(four-leaf-AI README 참고) localhost:8000으로 연결됩니다
mvn spring-boot:run -Dspring-boot.run.profiles=dev

# 확인
curl -X POST localhost:8080/api/v1/chat -H "Content-Type: application/json" \
  -d '{"message": "수강정정 기간 언제야?"}'
```

### Docker로 실행 (전체 스택)

```bash
cd ../four-leaf-infra
cp .env.dev.example .env.dev
docker compose -f docker-compose.dev.yml up -d --build
# http://localhost/api/hello
```

---

## 🌍 환경변수 (prod 프로파일)

| 변수 | 설명 |
|------|------|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://db:5432/fourleaf` |
| `SPRING_DATASOURCE_USERNAME` | DB 유저명 |
| `SPRING_DATASOURCE_PASSWORD` | DB 비밀번호 |
| `AI_SERVICE_URL` | AI 서버 주소 (기본 `http://localhost:8000`, Docker에서는 `http://ai:8000`) |

---

## 🔐 GitHub Secrets (CD 사용 시)

| Secret | 설명 |
|--------|------|
| `AWS_ACCESS_KEY_ID` | ECR push 권한 IAM 키 |
| `AWS_SECRET_ACCESS_KEY` | IAM 시크릿 |
| `INFRA_DISPATCH_TOKEN` | infra 레포 트리거용 PAT |