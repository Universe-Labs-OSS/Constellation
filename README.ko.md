# Constellation

[English](./README.md) · 한국어

## 1. 개요

Constellation은 여러 메서드를 거치는 이벤트의 실행 과정을 추적하는 Spring Boot 라이브러리입니다. 예를 들어 주문이 배송 요청으로 이어지면 하나의 이벤트 ID로 두 단계를 연결합니다. 각 메서드 호출에는 별도의 스팬을 부여해 호출 관계, 소요 시간, 실패 지점을 확인할 수 있습니다.

- 기본 ID는 UUID v4이며 직접 만든 생성기로 교체할 수 있습니다.
- 동기 호출 결과와 `CompletionStage`의 최종 완료 상태를 기록합니다.
- 애플리케이션의 `DataSource`를 사용해 실행 이력을 JDBC 배치로 저장할 수 있습니다. JPA는 필요하지 않습니다.

## 2. 라이브러리 추가법

Maven Central 공개 후에는 로컬 JAR 대신 `mavenCentral()`과 `implementation 'io.github.universe-labs-oss:constellation:0.0.1'`을 사용합니다. [Apache License 2.0](LICENSE) · [배포 가이드](docs/maven-central.md)

예제는 Java 21과 Spring Boot 4.2.1을 사용하며 Gradle에서 Spring Boot가 의존성 버전을 관리한다고 가정합니다. 저장소 루트에서 라이브러리 JAR을 빌드합니다.

```sh
./gradlew jar
```

생성된 `build/libs/Constellation-0.0.1.jar`를 사용할 애플리케이션의 `libs/` 폴더에 복사합니다. JAR에는 외부 의존성이 포함되지 않으므로 애플리케이션의 `build.gradle`(Groovy)에 다음 항목을 추가합니다.

```groovy
dependencies {
    implementation files('libs/Constellation-0.0.1.jar')
    implementation 'org.springframework.boot:spring-boot-starter-aspectj'
    implementation 'org.springframework:spring-jdbc'
}
```

Spring AOP를 활성화한 상태로 사용합니다. JDBC 로그 저장에 필요한 커넥션 풀을 Spring Boot가 구성하도록 하려면 `spring-jdbc`를 `org.springframework.boot:spring-boot-starter-jdbc`로 교체하고 DB 드라이버를 추가합니다. PostgreSQL의 경우 `runtimeOnly 'org.postgresql:postgresql'`을 사용합니다. 기존 `DataSource`와 드라이버가 있다면 그대로 사용할 수 있습니다.

## 3. 사용법

### 이벤트 추적 활성화

이벤트 추적과 JDBC 저장은 기본적으로 꺼져 있습니다. DB 없이 추적부터 사용하려면 `application.yml`에 다음 설정을 추가합니다.

```yaml
constellation:
  eventlog:
    enabled: true
```

### 주문 발행부터 리스너까지 추적하기

아래 클래스를 Spring의 컴포넌트 스캔 대상 패키지에 두고 다른 빈에서 `orderService.create(42L)`을 호출합니다. Spring AOP는 프록시를 거치는 호출을 가로채므로 같은 객체 내부에서 직접 호출하면 추적되지 않습니다. 서비스 코드는 영문 대문자 네 자리로 지정합니다.

```java
import lab.universe.constellation.eventlog.api.EventPublished;
import lab.universe.constellation.eventlog.api.EventTraceContext;
import lab.universe.constellation.eventlog.api.EventTracked;
import lab.universe.constellation.eventlog.api.TraceableEvent;
import lab.universe.constellation.eventlog.domain.EventTrace;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static lab.universe.constellation.eventlog.api.EventTracePropagation.*;

record OrderCreated(long orderId, EventTrace trace, UUID parentSpanId)
        implements TraceableEvent {}

@Service
class OrderService {
    private final EventTraceContext traces;
    private final ApplicationEventPublisher events;

    OrderService(EventTraceContext traces, ApplicationEventPublisher events) {
        this.traces = traces;
        this.events = events;
    }

    @EventPublished
    @EventTracked(serviceCode = "ORDR", propagation = ORIGINAL)
    public void create(long orderId) {
        events.publishEvent(new OrderCreated(
                orderId, traces.current(), traces.spanId().orElse(null)));
    }
}

@Service
class ShippingListener {
    private final EventTraceContext traces;

    ShippingListener(EventTraceContext traces) {
        this.traces = traces;
    }

    @EventListener
    @EventTracked(serviceCode = "SHIP", propagation = NEXT)
    public void receive(OrderCreated order) {
        EventTrace current = traces.current();
        System.out.printf("order=%d event=%s step=%02d%n",
                order.orderId(), current.id().value(), current.sequence());
    }
}
```

주문은 `01` 단계에서 시작합니다. 리스너는 동일한 이벤트 ID로 `order=42 event=<uuid> step=02`를 출력합니다. 실제 이벤트 발행은 Spring이 담당하며, `@EventPublished`는 로컬 디버그 로그에 송신 메서드를 표시합니다.

| 전파 방식 | 추적 정보 결정 방식 |
| --- | --- |
| `ORIGINAL` | 새 ID를 생성하고 01 단계에서 시작합니다. |
| `REQUIRED` (기본값) | 현재 추적 정보를 사용하고 없으면 새로 생성합니다. |
| `CURRENT` | 첫 번째 `TraceableEvent` 인자의 추적 정보를 그대로 사용합니다. |
| `NEXT` | 해당 인자의 ID를 유지하고 단계를 1 증가시킵니다. 최대 99까지 지원합니다. |

### 이벤트 ID 생성 방식 변경

설정 클래스에 `EventIdGenerator` 빈을 등록하면 기본 UUID 생성기를 교체할 수 있습니다. 공백으로만 구성되지 않은 128자 이내의 고유 문자열을 반환해야 합니다.

```java
import lab.universe.constellation.eventlog.api.EventIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.UUID;

@Configuration
class EventIdConfig {
    @Bean
    EventIdGenerator eventIdGenerator() {
        return service -> service.value() + "-" + UUID.randomUUID();
    }
}
```

### JDBC로 실행 이력 저장하기

사용할 스키마에 DB별 SQL 스크립트를 한 번 실행합니다. Constellation은 테이블을 자동으로 생성하지 않습니다.

[PostgreSQL](./src/main/resources/eventlog/sql/postgresql.sql) · [MySQL 8.4](./src/main/resources/eventlog/sql/mysql.sql) · [H2](./src/main/resources/eventlog/sql/h2.sql)

`DataSource`가 하나라면 앞선 YAML을 아래 설정으로 교체합니다. 마지막 네 항목은 기본값입니다.

```yaml
constellation:
  eventlog:
    enabled: true
    jdbc:
      enabled: true
      batch-size: 500
      flush-interval: 100ms
      queue-capacity: 10000
      shutdown-timeout: 10s
```

필요하면 `constellation.eventlog` 아래에 `jdbc.data-source-bean`으로 사용할 빈 이름을, `jdbc.schema`로 대상 스키마를 지정합니다. 배치 저장이 끝나면 아래 쿼리의 `<event-id>`를 리스너가 출력한 ID로 교체해 호출 흐름을 확인합니다.

```sql
SELECT sequence_number, method_sequence_number, service_code,
       execution_status, elapsed_ms, span_id, parent_span_id
FROM trz_method_log
WHERE org_event_id = '<event-id>'
ORDER BY sequence_number, method_sequence_number;
```

로그는 별도 트랜잭션에서 비동기로 저장합니다. 큐 포화, 프로세스 종료, 배치 실패 시 로그가 누락될 수 있습니다. `EventLogMetrics`로 저장·누락·실패 명령 수를 확인할 수 있습니다. 오류 상세는 이벤트 ID별 최초 실패 한 건만 저장하며, 예외 메시지와 스택은 `ErrorDetailProtector` 빈이 보호 처리에 성공한 경우에만 저장합니다.

### 로컬에서 송수신 로그 확인하기

`local` 프로필을 활성화하고 아래 로거를 `DEBUG`로 설정하면 JDBC 없이도 송수신 로그를 확인할 수 있습니다. 마스킹은 필드명을 기준으로 적용하므로 자유 형식 문자열에 민감 정보를 넣지 마세요.

```yaml
logging:
  level:
    lab.universe.constellation.eventlog.adapter.in.aop.EventCallLoggingAspect: DEBUG
```

[설계 및 검증 기록](./docs/eventlog-design.md)
