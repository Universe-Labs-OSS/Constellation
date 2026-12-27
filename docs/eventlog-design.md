# Constellation EventLog 독립 모듈 설계서

2026-12-22 · 구현 및 검증 기록 포함 · Java 21, Spring Boot 4.2.1

[분석한 원본 소스](https://github.com/kr-tomas/backend/tree/67efa2dc917bd53b2d4423aa9d52232cf8d91cc6/src/main/java/kr/ai/tomas/eventlog) · [원본 테스트](https://github.com/kr-tomas/backend/tree/67efa2dc917bd53b2d4423aa9d52232cf8d91cc6/src/test/java/kr/ai/tomas/eventlog)

## 1. 목표와 경계

**독립 배포 단위는 `lab.universe.constellation.eventlog` 하나다.** 기존 프로젝트의 네임스페이스는 유지하고 모든 제품 코드를 이 루트 아래에 둔다. 이 문서에서 다른 패키지에 대한 의존 금지는 원본의 다른 업무 모듈과 Constellation의 형제 패키지를 모두 포함한다. JDK와 현재 빌드에 있는 Spring AOP, Spring JDBC, Spring Transaction, SLF4J는 사용한다. 도메인에는 JDK만 사용한다.

라이브러리는 호출을 관측하고 실행 결과를 사용자의 RDBMS에 저장한다. 호출자가 업무 이벤트를 생성하고 발행한다. 로그 저장 실패가 업무 반환값, 예외, 트랜잭션 결과를 바꾸지 않아야 한다. 비동기 메모리 큐를 사용하므로 프로세스 장애 시 영속적 전달을 보장하지 않는다.

| 기능 | 유지할 동작 | 독립화에 따른 결정 |
| --- | --- | --- |
| 실행 이력 | 원거래, 거래 단계, 메서드, 최초 오류 상세를 연결 | JDBC 배치 저장과 명시적인 복합 키 사용 |
| 추적 | 호출 진입 순번, 부모·자식 span, 동기·비동기 결과 | 모듈 내부 어노테이션 및 추적 컨텍스트 제공 |
| 송수신 관측 | local 프로필에서 송신·수신·자동 발행과 결과 표시 | 특정 발행기 클래스 대신 송신 메서드에 표시 |
| 사용자 확장 | 발행 서비스와 처리 서비스 구분 | ID 생성기, 데이터 소스, 오류 상세 보호 방식 교체 가능 |
| 제외 | 기존 프로젝트에서 제거한 Retry, GlobalException, JPA | 재시도 횟수와 관련 컬럼도 제외 |

## 2. 패키지와 의존 방향

```text
lab.universe.constellation.eventlog
├── api
│   ├── EventTracked, EventTracePropagation, EventPublished
│   ├── EventIdGenerator, TraceableEvent, EventTraceContext
│   └── ErrorDetailProtector
├── domain
│   ├── EventId, EventTrace, EventServiceCode
│   └── EventExecutionLog, EventExecutionStatus, EventFailureDetail
├── application
│   ├── command        PrepareEventTransactionCommand, RecordEventExecutionCommand
│   ├── port.in        RecordEventExecutionUseCase
│   ├── port.out       EventExecutionLogPort
│   └── service        RecordEventExecutionService, EventLogWriter
├── adapter
│   ├── in.aop         EventTraceAspect, EventLoggingAspect, EventInvocationTracker
│   │                  EventCallLoggingAspect, EventLogValueFormatter
│   └── out.jdbc       JdbcEventExecutionLogAdapter, EventLogSqlDialect
└── config             EventLogAutoConfiguration, EventLogProperties
```

도메인은 외부 계층을 참조하지 않는다. API는 도메인 값만 노출한다. 애플리케이션은 명령과 포트로 기록 절차를 정의한다. AOP 어댑터는 입력 포트에 명령을 제출하고 JDBC 어댑터는 출력 포트를 구현한다. 설정 계층이 구현체를 연결한다. SQL 파일은 라이브러리 전용 리소스 경로 `eventlog/sql/`에 둔다.

설계 당시 작업 트리에는 메인 Java 소스가 없었으며 자동 구성 등록 파일은 기존 `lab.universe.constellation.config.EventAutoConfiguration`을 가리켰다. 구현 과정에서 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`를 새 루트의 `config.EventLogAutoConfiguration`으로 교체했다.

## 3. 외부 의존성 대체 목록

원본 README 외에 실제 import, AOP 포인트컷, 엔티티 변환기와 비동기 설정을 기준으로 정리했다.

| 원본 의존성 | 대체 설계 | 차이와 이유 |
| --- | --- | --- |
| common.annotation의 Adapter, AdapterType, UseCase 및 Modulith 표시 | 자동 구성에서 명시적으로 빈 등록 | 애플리케이션의 컴포넌트 스캔과 Modulith 불필요 |
| common.event의 EventTracked, EventTraceContext, TraceableEvent | 내부 api와 EventTraceAspect | 외부 어노테이션을 자동 인식하지 않으므로 소비자가 import 변경 |
| common.event의 EventId, EventServiceCode, EventTrace | 내부 값 객체와 EventIdGenerator | UUID v4 기본값, 사용자 문자열 ID와 서비스 코드 지원 |
| common.event.ReliableEventPublisher.publish* | 내부 @EventPublished 포인트컷 | 발행기 구현을 복제하지 않는다. 직접 호출하는 Spring 발행기는 별도 표시가 없으면 송신 로그 대상에서 제외 |
| common.persistence의 ObjectId, ObjectIdConverter, EventIdentifierParts의 고정 위치 파싱 | 원본 ID와 생성 시각, 서비스, 거래 순번을 분리 | ID에 날짜나 서비스 코드가 들어 있을 필요가 없다 |
| UuidWithoutHyphenConverter | UUID를 하이픈 없는 32자리 문자열로 JDBC 바인딩 | 원본 span 저장 형식 유지 |
| EncryptedStringConverter | 사용자 제공 ErrorDetailProtector | 보호 구현이 없으면 메시지·스택 원문 생략. 기존 암호문과 자동 호환되지 않음 |
| GlobalException, GlobalErrorCode, GlobalSystemErrorCode, EventLogException | IllegalArgumentException, IllegalStateException, Spring JDBC의 DataAccessException 경계 처리 | 업무 오류는 원래 예외의 클래스명으로 분류. 전역 코드와 error_code 컬럼 제거 |
| RetryAttemptContext | 제거 | retry_attempt 컬럼, 재시도 AOP, 자동 재발행 없음 |
| JPA 엔티티, 연관관계, Repository, flush | JdbcTemplate.batchUpdate, TransactionTemplate | 저장 순서와 제약 처리를 SQL에 명시. JPA와 DB 드라이버를 강제하지 않음 |
| Caffeine 순번 캐시 | JDK 기반 크기 제한 접근 순서 맵과 동기화된 순번 할당 | 원본의 최대 10만 거래, 마지막 접근 후 10분 만료 유지. 부하 테스트에서 잠금 경합 측정 |
| @EnableAsync, AsyncConfigurer, @Async | 모듈 전용 유한 큐와 단일 기록 스레드 | 애플리케이션의 기본 실행기나 비동기 예외 처리기를 변경하지 않음 |
| 외부 Clock 빈, Lombok 빌더 | 기본 Clock.systemUTC(), Java record와 생성자 | 테스트용 시계 주입 가능. 실행 시간은 단조 시계로 측정 |

## 4. 추적 계약과 호출 순서

### 사용자 API 예시

아래는 구현 예정인 계약이다. Spring 프록시를 통해 호출하는 빈의 메서드에 적용한다.

```java
// 별도 빈이 없으면 UUID.randomUUID().toString()을 사용한다.
@Bean
EventIdGenerator eventIdGenerator() {
    return serviceCode -> serviceCode.value() + "-" + UUID.randomUUID();
}

record OrderCreated(EventTrace trace, long orderId) implements TraceableEvent {}

@EventTracked(serviceCode = "ORDR", propagation = ORIGINAL)
public void createOrder(long orderId) {
    sender.send(new OrderCreated(traceContext.current(), orderId));
}

// sender는 별도 Spring 빈이다.
@EventPublished
public void send(OrderCreated event) {
    applicationEventPublisher.publishEvent(event);
}

@EventListener
@EventTracked(serviceCode = "SHIP", propagation = NEXT)
public void receive(OrderCreated event) {
    // 업무 처리
}
```

서비스 코드는 원본처럼 영문 대문자 4자리로 검증하되 원본 서비스 목록에 제한하지 않는다. 원본 ID는 공백이 아닌 최대 128자 문자열로 제안한다. 생성기는 전역에서 고유한 값을 반환해야 한다. 절단, 대소문자 변환, 구분자 분해를 하지 않는다. DB 키의 문자 비교 규칙도 이에 맞춘다.

| 전파 방식 | 추적 정보 결정 |
| --- | --- |
| ORIGINAL | 새 원본 ID, 발행 서비스, 생성 시각을 확정하고 거래 순번 01로 시작 |
| REQUIRED | 현재 추적 정보를 재사용하고 없으면 ORIGINAL과 같이 생성 |
| CURRENT | 첫 TraceableEvent 인자의 추적 정보를 그대로 사용 |
| NEXT | 인자의 원본 정보를 유지하고 거래 순번을 1 증가 |

거래 순번은 01~99다. NEXT는 입력 순번을 기준으로 계산하므로 같은 입력에서 갈라진 호출은 동일 단계에 속한다. 분기별 호출은 span으로 구별한다. 단일 거래의 처리 서비스와 이벤트명은 최초 진입 기준이며 각 메서드에도 실제 처리 서비스를 남긴다.

### 실행 흐름

1. EventTraceAspect가 순서 0으로 추적 정보를 결정하고 스레드별 스택에 넣는다. 기존 업무 호출을 가로막지 않도록 자동 관측 중 인자 누락, 잘못된 생성 결과, 순번 초과가 발생하면 진단을 남기고 해당 호출의 기록만 건너뛴다. 이때 부모 추적을 잘못 재사용하지 않도록 비활성 프레임을 넣는다. 공개 값 객체를 직접 잘못 생성하면 IllegalArgumentException을 던진다.
2. EventLoggingAspect가 순서 1로 실행된다. 진입 시 거래별 메서드 순번 01~99, UUID span, 부모 span, 시작 시각과 단조 시계 값을 확정한다. 순번 초과 시 업무는 한 번 실행하고 관측 누락을 집계한다. 이벤트명은 첫 TraceableEvent 인자의 단순 클래스명이며 없으면 메서드명이다.
3. 첫 단계에서는 원거래 준비, 각 단계에서는 거래 준비 명령을 제출한다. 준비가 끝날 때까지 업무 스레드를 대기시키지 않는다. 준비 명령과 완료 명령에 각각 부모 행을 재구성할 메타데이터를 담는다.
4. 동기 반환은 SUCCESS, 예외는 FAILED로 기록하고 원래 값 또는 동일 예외를 호출자에게 전달한다. CompletionStage는 완료 콜백에서 한 번 기록하며 호출자에게 원래 객체를 돌려준다. 취소는 FAILED로 분류한다. 경과 시간은 완료 시점까지의 나노초 차이를 밀리초로 변환한다.
5. 프록시 반환 시 finally에서 span과 추적 스택을 복원한다. 비동기 콜백은 진입 당시의 불변 스냅샷만 사용한다. 임의의 스레드 풀로 ThreadLocal이 전달된다고 가정하지 않는다. 다른 스레드의 리스너는 이벤트에 실은 trace와 선택적 부모 span으로 연결한다. 부모를 알 수 없으면 null을 남긴다.

예를 들어 ORDR의 생성 호출이 SHIP 리스너를 동기로 호출하면 원거래 1건, 거래 01과 02 각각 1건, 메서드 2건이 생긴다. 리스너 오류가 상위로 전파되면 두 메서드 모두 FAILED이고 오류 상세는 먼저 기록된 리스너에만 연결된다.

## 5. JDBC 저장 모델

원본의 네 테이블과 관계를 유지한다. 기존 EVLG 테이블은 고정 길이 ID와 거래 일시를 키로 사용하므로 새 DDL과 호환되지 않는다. 기존 데이터를 사용한다면 별도 스키마에 새 테이블을 만들고 원본 키별 매핑을 검증한 뒤 전환한다. 자동 DDL 실행이나 기존 테이블 변경은 하지 않는다.

| 테이블 | 기본 키 | 주요 컬럼과 제약 |
| --- | --- | --- |
| org_event_log | org_event_id | VARCHAR(128), 발행 서비스 service_code, 원거래 발생 시각 originated_at |
| trz_event_log | org_event_id, sequence_number | 원거래 FK, 거래 순번 1~99, trz_service_code, handler_service_code, event_name(150), started_at |
| trz_method_log | span_id | 거래 복합 FK, parent_span_id(선택), method_sequence_number 1~99, service_code, method_signature(500), execution_status, started_at, completed_at, elapsed_ms |
| error_trz_log | org_event_id | 최초 실패 span_id, exception_type(255), 보호된 error_message와 stack_trace(선택). 원거래당 최대 한 행 |

- 거래 순번과 메서드 순번은 SMALLINT로 저장하고 출력 시 두 자리로 표시한다. 시각은 UTC 기준으로 저장한다. DB별 시간대 및 정밀도 차이는 어댑터 테스트에서 확인한다.
- 메서드에는 (org_event_id, sequence_number, method_sequence_number) 조회 인덱스와 (org_event_id, span_id) 유일 제약을 둔다. 오류 행은 후자에 복합 FK를 걸어 다른 원거래의 span에 연결되지 않도록 한다.
- 원본의 메서드 복합 키를 span_id로 바꾼다. 여러 JVM이나 캐시 만료 후 같은 순번이 생겨도 행을 덮어쓰지 않는다. 순번은 프로세스와 캐시 수명 안에서의 진입 순서다. 전역 정렬을 보장하지 않는다. 자식이 먼저 끝날 수 있어 parent_span_id에는 즉시 검사하는 FK를 두지 않는다.
- 최초 실패는 원거래 키에 대해 저장에 먼저 성공한 실패다. 같은 배치에서는 큐 순서상 첫 실패를 선택한다. 별도 SELECT 후 INSERT하는 경쟁을 피하고 DB의 유일 제약과 충돌 무시 구문으로 경쟁을 처리한다. 후속 실패의 메서드 행은 모두 저장한다.

### 쓰기 경로와 트랜잭션

```text
호출 진입 → 준비 명령 ─┐
                       ├→ 유한 FIFO 큐 → 단일 기록 스레드 → 독립 트랜잭션
실행 완료 → 결과 명령 ─┘                       원거래 → 거래 → 메서드 → 오류
```

1. 원본과 동일하게 큐 기본 용량은 10,000개, 소비자는 1개, 종료 대기는 최대 10초로 둔다. 신규 제안값은 최대 500개 명령 또는 첫 명령 이후 100ms 중 먼저 도달한 조건에서 배치를 비우는 것이다. 실제 처리량과 지연 목표에 맞춰 조정한다.
2. 배치 내 원거래와 거래는 키별 첫 명령으로 합친다. 완료 명령만 도착해도 부모를 먼저 확보한다. 기존 부모 행은 바꾸지 않는다. 메서드 결과는 완료 시 한 번 INSERT한다. 현재 모델에는 상태 UPDATE가 필요하지 않다.
3. 기록 전용 TransactionTemplate에서 REQUIRES_NEW로 배치마다 한 번 커밋한다. 네 테이블을 위 순서대로 JDBC 배치 처리한다. 원본의 명령별 트랜잭션과 달리 한 배치가 실패하면 함께 롤백된다. 업무 트랜잭션의 롤백 여부와 메서드 호출 성공 여부는 별개다.
4. DB 오류는 해당 배치를 롤백하고 실패 건수와 원인 유형을 남긴다. 자동 재시도는 하지 않는다. 큐 포화 시 신규 명령을 버리고 누락 수를 증가시킨다. 종료 시 신규 접수를 중단하고 남은 명령을 제한 시간까지 처리한다. 시간 초과 시 미처리 수를 보고한다.
5. 큐에는 메서드 인자, JoinPoint, Throwable 전체를 보관하지 않는다. 예외 유형과 제한된 상세만 추출한다. 원문 보호기가 없거나 보호에 실패하면 상세 두 필드는 null로 두고 실패 사실을 남긴다. 진단 로그에도 SQL 바인딩 값과 원문을 노출하지 않는다.

### 사용자 선택 RDBMS

사용자가 JDBC 드라이버, DataSource, 스키마와 DDL 배포를 관리한다. 운영 DB를 기본값으로 강제하지 않는다. 단일 후보 또는 명시한 빈 이름으로 DataSource를 선택한다. 여러 후보가 모호하면 자동 선택하지 않는다. 해당 DataSource에 연결된 JDBC 트랜잭션 관리자를 기록기 내부에서 사용한다.

일반 INSERT는 공통 JDBC로 처리하고 키 충돌 처리, 긴 텍스트, 시간 타입 및 식별자 인용은 EventLogSqlDialect로 분리한다. PostgreSQL은 ON CONFLICT DO NOTHING, MySQL은 기존 값을 유지하는 ON DUPLICATE KEY UPDATE, H2는 미일치 시에만 삽입하는 MERGE를 우선 검증한다. 다른 오류까지 숨기는 INSERT IGNORE는 사용하지 않는다. 기존 오류 상세가 바뀌지 않는지 각 DB에서 확인해야 한다. H2는 테스트 전용이다.

지원 여부는 실제 통합 테스트를 통과한 방언별로 명시한다. 미지원 DB는 사용자 제공 방언을 등록할 수 있게 한다. 스키마명은 검증한 식별자만 허용하고 값은 PreparedStatement로 전달한다.

## 6. 로컬 송수신 로그

local 프로필이면서 EventCallLoggingAspect 로거가 DEBUG일 때만 페이로드를 포맷한다. JDBC 활성화와 독립적으로 동작한다.

| 경계 | 출력 및 처리 |
| --- | --- |
| @EventPublished | 송신 REQ, sender, 이벤트명, 마스킹한 payload |
| Spring @EventListener | 수신 RES, receiver, 이벤트명, 마스킹한 payload |
| 리스너의 null이 아닌 반환값 | AUTO_PUBLISH 관측 로그만 남기고 실제 발행은 Spring에 위임 |
| 동기 종료와 CompletionStage 완료 | 성공·실패, 경과 시간, 동일 callId, 증가하는 sequence, 중첩 depth |

동일 호출 스택은 callId를 공유하고 최상위 반환 시 정리한다. 스레드가 바뀌면 캡처한 완료 정보만 재사용한다. 별도 비동기 리스너에서 호출 정보가 없으면 새 callId를 부여하고 원거래 ID로 연관시킨다. 프록시를 거치지 않는 자기 호출과 직접 ApplicationEventPublisher 호출은 자동 송신 관측 범위 밖이다.

포매터는 원본의 최대 500자, 컬렉션 10개, 깊이 3을 유지한다. 필드와 Map 키를 대소문자·구분자 정규화 후 password, passwd, secret, token, authorization, credential, apikey, clientid, accountnumber, accountno, accountid와 대조해 [MASKED]로 치환한다. 순환 참조와 접근 실패는 대체 문자열로 표시한다. 임의 객체의 toString으로 우회 출력하지 않는다. DB에는 payload를 저장하지 않는다.

## 7. 활성화와 검증 기준

아래는 제안 설정이다. 기존 EVLG 스키마는 필요할 때 지정하며 기본적으로 사용자 연결의 기본 스키마를 따른다.

```yaml
constellation:
  eventlog:
    enabled: true
    jdbc:
      enabled: true
      data-source-bean: dataSource
      schema: EVLG
      batch-size: 500
      flush-interval: 100ms
      queue-capacity: 10000
      shutdown-timeout: 10s
```

자동 구성은 라이브러리 추가만으로 DB 쓰기가 시작되지 않도록 명시적으로 활성화한다. JDBC를 사용하지 않으면 저장용 큐와 스레드를 만들지 않는다. 저장을 명시했는데 DataSource나 방언을 결정할 수 없으면 시작 시 설정 오류를 알린다. 실행 중의 기록 장애는 업무 흐름과 격리한다.

| 검증 대상 | 통과 기준 |
| --- | --- |
| 패키지 독립성 | eventlog 소스와 전용 리소스만으로 컴파일한다. 형제 패키지, kr.ai.tomas, JPA, Retry, GlobalException 참조가 없어야 한다. 문자열 포인트컷과 자동 구성 파일도 확인한다. |
| 생성과 전파 | UUID 기본값, 사용자 ID, 구분자 포함 ID, 네 전파 모드, 99 경계와 잘못된 입력을 검증한다. |
| 실행 추적 | 중첩 호출의 진입 순서와 부모 span, 예외 후 스택 정리, 비동기 성공·실패·취소를 검증한다. 업무 메서드는 한 번만 실행한다. |
| 저장 정합성 | 자식 선완료, 준비 명령 유실, 중복 부모, 다중 기록기 동시 실패에서도 원거래당 오류 1건과 모든 완료 메서드가 유지된다. |
| 장애 격리 | 업무 롤백, DB 장애, 큐 포화, 종료 제한 초과에서 업무 결과와 누락 집계를 확인한다. |
| 보안과 콘솔 | local과 DEBUG 조건, 민감 키와 크기 제한, 보호기 미등록·실패 시 원문 미저장, 자동 발행 중복 방지를 검증한다. |
| 처리량 | 대상 DB별 초당 기록 수, 호출 지연 p95·p99, 큐 최고 점유율, 누락 건수, 커밋 횟수를 배치 크기별로 측정한다. 성능 수치는 측정 후 확정한다. |

구현은 독립 API와 도메인 → 추적 AOP → JDBC 방언 및 네 테이블 → 비동기 배치 기록기 → 로컬 관측 및 자동 구성 통합 순으로 진행한다. 각 단계에서 영어 테스트 메서드명을 사용한다. 구현 결과는 8절에 기록했다.

## 8. 구현 결과와 실행 가이드

1. 일반 JAR에는 의존성이 내장되지 않는다. Java 21, Spring Boot 4.2.1, Spring AOP, Spring JDBC와 사용자 DB 드라이버를 준비한다. Spring Boot의 AOP 자동 구성을 활성화한다.
2. [PostgreSQL](../src/main/resources/eventlog/sql/postgresql.sql), [MySQL 8.4](../src/main/resources/eventlog/sql/mysql.sql), [테스트용 H2](../src/main/resources/eventlog/sql/h2.sql) 중 하나를 빈 대상 스키마에 한 번 적용한다. 라이브러리는 DDL을 자동 실행하지 않는다. MySQL 연결과 세션 시간대는 UTC로 맞춘다.
3. 7절 설정에서 enabled와 jdbc.enabled의 기본값은 각각 false다. 단일 DataSource에 기본 스키마를 쓰면 아래 두 줄만 필요하다.

```properties
constellation.eventlog.enabled=true
constellation.eventlog.jdbc.enabled=true
```

4. [api](../src/main/java/lab/universe/constellation/eventlog/api)의 EventTracked를 Spring 빈 메서드에 붙인다. 기본 전파는 REQUIRED다. 다른 스레드로 넘길 때는 발행 시점의 EventTraceContext.current()와 spanId().orElse(null)을 이벤트에 담아 TraceableEvent.trace()와 parentSpanId()로 제공한다.
5. local 프로필에서 `logging.level.lab.universe.constellation.eventlog.adapter.in.aop.EventCallLoggingAspect=DEBUG`로 콘솔 추적을 켠다. 키와 레코드 필드 기준으로 마스킹하므로 자유 형식 문자열에는 민감 정보를 넣지 않는다.
6. ErrorDetailProtector 빈을 제공하면 메시지 2,048자, 최상위 예외 스택 프레임 16,384자까지 보호해 저장한다. 보호기가 없거나 실패하면 원문은 저장하지 않는다. EventLogMetrics의 savedCommands(), failedCommands(), droppedCommands()는 명령 단위이며 추적 누락도 droppedCommands에 포함된다.

### 구현 중 변경 사항

- 원거래와 거래 준비를 PrepareEventTransactionCommand로 합쳤다. 완료 명령에도 준비 정보를 실어 부모 행을 복원한다.
- H2 동시 MERGE에서 신규 키 삽입 충돌을 재현했다. H2에만 보조 테이블 eventlog_writer_lock의 한 행을 SELECT FOR UPDATE로 잠가 배치를 직렬화했다. PostgreSQL과 MySQL은 각 DB의 고유 키 충돌 처리 구문을 사용한다.
- 종료 제한 시간은 기록 스레드를 기다리는 상한이다. 드라이버가 인터럽트를 무시할 경우 진행 중인 SQL의 완료 여부는 보장되지 않는다.

### 검증 범위

`./gradlew clean build`는 외부 DB 없이 15개 테스트를 실행한다. 실제 DB 테스트는 테이블을 만들고 데이터를 남기므로 **빈 일회용 DB**에만 실행한다. 환경 변수 접두사 EVENTLOG_TEST_POSTGRESQL 또는 EVENTLOG_TEST_MYSQL에 _URL, _USER, _PASSWORD를 붙여 설정하고 같은 명령을 실행한다. URL이 설정된 DB에 한해 테스트 런타임 드라이버가 추가된다.

2026-12-22 H2, PostgreSQL 16.9, MySQL 8.4.11을 포함한 테스트 17개가 통과했다. 세 DB에서 최초 오류 보존, 네 개의 동시 기록 작업, 중복 span에 의한 배치 롤백, 외부 트랜잭션 롤백과의 격리를 확인했다.

별도 로컬 실행에서 성공 호출 5,000건을 서비스 계층에 제출했다. 호출당 준비와 완료 명령 각 1개, 큐 10,000개, 배치 500개, 기록 스레드 1개, DriverManagerDataSource를 사용했다. 지연은 AOP와 커밋 대기를 제외한 명령 제출 시간이며 전체 시간은 큐 소진을 포함한다.

| 환경 | 전체 시간 | 제출 p95 / p99 | 커밋 | 메서드 행 | 실패 / 누락 명령 |
| --- | ---: | ---: | ---: | ---: | ---: |
| PostgreSQL 16.9 | 0.451초 | 9.50 / 23.79µs | 20 | 5,000 | 0 / 0 |
| MySQL 8.4.11 | 4.013초 | 4.04 / 11.08µs | 20 | 5,000 | 0 / 0 |

단일 로컬 측정이므로 운영 성능을 보장하지 않는다. 큐 최고 점유율과 장시간 부하는 추가 측정 대상이다.
