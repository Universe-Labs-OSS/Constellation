package lab.universe.constellation.eventlog.adapter.in.aop;

import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.jspecify.annotations.Nullable;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import lab.universe.constellation.eventlog.api.EventTraceContext;
import lab.universe.constellation.eventlog.api.TraceableEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 이벤트 송신과 수신 경계에 방향, 순서, 데이터와 처리 결과를 DEBUG 로그로 기록합니다. */
@Slf4j
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE - 10)
@RequiredArgsConstructor
public class EventCallLoggingAspect {
	private static final ThreadLocal<EventCallContext> EVENT_CONTEXT = new ThreadLocal<>();

	private final EventLogValueFormatter valueFormatter;
	private final EventTraceContext traces;

	/**
	 * 이벤트 발행 메서드를 실행하고 DEBUG 로깅이 활성화된 경우 송신 과정을 기록합니다.
	 *
	 * @param joinPoint 이벤트 발행 메서드의 호출 지점
	 * @return 발행 메서드의 원래 반환값
	 * @throws Throwable 발행 메서드 실행 중 발생한 예외 또는 오류
	 */
	@Around("@annotation(lab.universe.constellation.eventlog.api.EventPublished)")
	public Object logSend(final ProceedingJoinPoint joinPoint) throws Throwable {
		if (log.isDebugEnabled()) {
			return execute(joinPoint, EventDirection.SEND);
		}
		return joinPoint.proceed();
	}

	/**
	 * Spring 이벤트 리스너를 실행하고 DEBUG 로깅이 활성화된 경우 수신 과정과 처리 결과를 기록합니다.
	 *
	 * @param joinPoint 이벤트 리스너의 호출 지점
	 * @return 리스너의 원래 반환값
	 * @throws Throwable 리스너 실행 중 발생한 예외 또는 오류
	 */
	@Around("@annotation(org.springframework.context.event.EventListener)")
	public Object logReceive(final ProceedingJoinPoint joinPoint) throws Throwable {
		if (log.isDebugEnabled()) {
			return execute(joinPoint, EventDirection.RECEIVE);
		}
		return joinPoint.proceed();
	}

	/**
	 * 호출 순번과 중첩 깊이를 부여하고 대상 메서드를 실행합니다.
	 * 동기 결과는 즉시 기록하고 비동기 결과는 완료 시점에 기록합니다.
	 * 최상위 호출을 벗어나면 현재 스레드의 호출 컨텍스트를 제거합니다.
	 *
	 * @param joinPoint 대상 메서드의 호출 지점
	 * @param direction 이벤트 송수신 방향
	 * @return 대상 메서드의 원래 반환값
	 * @throws Throwable 대상 메서드 실행 중 발생한 예외 또는 오류
	 */
	private Object execute(final ProceedingJoinPoint joinPoint, final EventDirection direction) throws Throwable {
		final EventCallContext context = context();
		final boolean rootCall = context.depth() == 0;
		final int sequence = context.nextSequence();
		final int depth = context.enter();
		final Object event = event(joinPoint);
		final EventCall invocation = new EventCall(
			context, sequence, depth, direction, methodName(joinPoint), System.nanoTime());
		logEntry(invocation, event);

		try {
			final Object result = joinPoint.proceed();
			final Object asyncResult = attachCompletionLoggingIfAsync(result, invocation);
			if (asyncResult != null) {
				return asyncResult;
			}
			logCompletion(invocation, new EventCallOutcome(result, null));
			logReturnedEvent(invocation, result);
			return result;
		} catch (final Throwable throwable) {
			logCompletion(invocation, new EventCallOutcome(null, throwable));
			throw throwable;
		} finally {
			context.exit();
			if (rootCall) {
				EVENT_CONTEXT.remove();
			}
		}
	}

	/**
	 * 반환값이 {@link CompletionStage}이면 처리 결과를 기록할 콜백을 등록합니다.
	 * 성공 시 후속 이벤트도 확인하며, 콜백 등록에 실패해도 원래 반환값을 유지합니다.
	 *
	 * @param result 대상 메서드의 반환값
	 * @param invocation 완료 로그에 사용할 호출 정보
	 * @return 비동기 호출이면 원래의 {@code CompletionStage}, 그 외에는 {@code null}
	 */
	private @Nullable Object attachCompletionLoggingIfAsync(final Object result, final EventCall invocation) {
		if (result instanceof CompletionStage<?> completionStage) {
			try {
				completionStage.whenComplete((value, throwable) -> {
					logCompletion(invocation, new EventCallOutcome(value, throwable));
					if (throwable == null) {
						logReturnedEvent(invocation, value);
					}
				});
			} catch (RuntimeException ex) {
				log.debug("Event completion callback unavailable");
			}
			return result;
		}
		return null;
	}

	/**
	 * 리스너의 반환값이 있으면 Spring의 후속 이벤트 자동 발행을 새 송신 순번으로 기록합니다.
	 *
	 * @param invocation 원래 호출의 방향과 컨텍스트
	 * @param result 동기 반환값 또는 비동기 완료 값
	 */
	private void logReturnedEvent(final EventCall invocation, final Object result) {
		if (invocation.direction() != EventDirection.RECEIVE || result == null) {
			return;
		}
		final int sequence = invocation.context().nextSequence();
		log.debug(
			"EVENT >>>>> REQ callId={}, sequence={}, depth={}, sender={}, event={}, payload={}, status=AUTO_PUBLISH",
			invocation.context().callId(), sequence(sequence), invocation.depth(), invocation.method(),
			eventName(result),
			valueFormatter.format(result));
	}

	/**
	 * 호출 시작 시 송수신 방향과 이벤트 데이터, 원본 이벤트 식별자를 기록합니다.
	 *
	 * @param invocation 이벤트 호출 정보
	 * @param event 대상 메서드에 전달된 이벤트
	 */
	private void logEntry(final EventCall invocation, final Object event) {
		log.debug("EVENT {} callId={}, sequence={}, depth={}, {}={}, event={}, payload={}, orgEventId={}",
			invocation.direction().marker(), invocation.context().callId(), sequence(invocation.sequence()),
			invocation.depth(), invocation.direction().methodLabel(), invocation.method(), eventName(event),
			valueFormatter.format(event), originalId(event));
	}

	/**
	 * 이벤트 처리 시간과 함께 성공 시 반환값을, 실패 시 예외를 기록합니다.
	 *
	 * @param invocation 시작 시각을 포함한 호출 정보
	 * @param outcome 이벤트 처리 결과
	 */
	private void logCompletion(final EventCall invocation, final EventCallOutcome outcome) {
		if (outcome.throwable() == null) {
			log.debug("EVENT {} callId={}, sequence={}, depth={}, {}={}, status=SUCCESS, result={}, elapsedMs={}",
				invocation.direction().marker(), invocation.context().callId(), sequence(invocation.sequence()),
				invocation.depth(), invocation.direction().methodLabel(), invocation.method(),
				valueFormatter.format(outcome.result()), elapsedMillis(invocation.startedAt()));
			return;
		}
		log.debug("EVENT {} callId={}, sequence={}, depth={}, {}={}, status=FAILURE, exception={}, elapsedMs={}",
			invocation.direction().marker(), invocation.context().callId(), sequence(invocation.sequence()),
			invocation.depth(), invocation.direction().methodLabel(), invocation.method(),
			valueFormatter.formatThrowable(outcome.throwable()), elapsedMillis(invocation.startedAt()));
	}

	/**
	 * 대상 메서드의 첫 번째 인자를 이벤트로 취급합니다.
	 *
	 * @param joinPoint 대상 메서드의 호출 지점
	 * @return 첫 번째 인자 또는 인자가 없으면 {@code null}
	 */
	private Object event(final ProceedingJoinPoint joinPoint) {
		final Object[] arguments = joinPoint.getArgs();
		return arguments == null || arguments.length == 0 ? null : arguments[0];
	}

	/**
	 * 현재 추적 컨텍스트에서 원본 이벤트 식별자를 찾고, 없으면 {@link TraceableEvent}의 추적 정보를 사용합니다.
	 *
	 * @param event 추적 정보를 확인할 이벤트
	 * @return 로그용 식별자, 추적 정보가 없으면 {@code -}, 조회나 변환에 실패하면 {@code [UNAVAILABLE]}
	 */
	private String originalId(Object event) {
		try {
			var trace = traces.find().orElseGet(() -> event instanceof TraceableEvent source ? source.trace() : null);
			return trace == null ? "-" : valueFormatter.format(trace.id().value());
		} catch (RuntimeException ex) {
			return "[UNAVAILABLE]";
		}
	}

	/**
	 * 로그에 표시할 이벤트 타입 이름을 구합니다.
	 *
	 * @param event 타입을 확인할 이벤트
	 * @return 클래스의 단순 이름 또는 이벤트가 없으면 {@code N/A}
	 */
	private String eventName(final Object event) {
		return event == null ? "N/A" : event.getClass().getSimpleName();
	}

	/**
	 * 프록시 대신 실제 대상 클래스를 기준으로 메서드 이름을 구성합니다.
	 *
	 * @param joinPoint 대상 메서드의 호출 지점
	 * @return {@code 클래스명.메서드명} 형식의 호출 이름
	 */
	private String methodName(final ProceedingJoinPoint joinPoint) {
		final Class<?> targetClass = AopUtils.getTargetClass(joinPoint.getTarget());
		return targetClass.getSimpleName() + "." + joinPoint.getSignature().getName();
	}

	/**
	 * 현재 스레드의 첫 호출에서 컨텍스트를 생성하고 중첩 호출에서 재사용합니다.
	 *
	 * @return 현재 이벤트 호출 체인의 컨텍스트
	 */
	private EventCallContext context() {
		EventCallContext context = EVENT_CONTEXT.get();
		if (context == null) {
			context = new EventCallContext();
			EVENT_CONTEXT.set(context);
		}
		return context;
	}

	/**
	 * 한 자리 호출 순번 앞에 0을 붙입니다.
	 *
	 * @param sequence 호출 순번
	 * @return 최소 두 자리로 표시한 순번
	 */
	private String sequence(final int sequence) {
		return "%02d".formatted(sequence);
	}

	/**
	 * 호출 시작부터 현재까지의 경과 시간을 계산합니다.
	 *
	 * @param startedAt {@link System#nanoTime()}으로 측정한 시작 시각
	 * @return 밀리초 단위의 경과 시간
	 */
	private double elapsedMillis(final long startedAt) {
		return (System.nanoTime() - startedAt) / 1_000_000.0;
	}

	private enum EventDirection {
		SEND(">>>>> REQ", "sender"),
		RECEIVE("<<<<< RES", "receiver");

		private final String marker;
		private final String methodLabel;

		/**
		 * 송수신 방향별 로그 표현을 설정합니다.
		 *
		 * @param marker 방향 표시 문자열
		 * @param methodLabel 메서드 이름을 기록할 필드명
		 */
		EventDirection(final String marker, final String methodLabel) {
			this.marker = marker;
			this.methodLabel = methodLabel;
		}

		/** @return 송신 요청 또는 수신 응답을 나타내는 로그 기호 */
		private String marker() {
			return marker;
		}

		/** @return 송신이면 {@code sender}, 수신이면 {@code receiver} */
		private String methodLabel() {
			return methodLabel;
		}
	}

	/** 이벤트 송수신 한 번의 방향과 호출 정보를 묶습니다. */
	private record EventCall(
		EventCallContext context,
		int sequence,
		int depth,
		EventDirection direction,
		String method,
		long startedAt
	) {
	}

	/** 이벤트 처리의 반환값과 예외를 하나의 완료 결과로 묶습니다. */
	private record EventCallOutcome(Object result, Throwable throwable) {
	}

	/** 하나의 이벤트 발행 체인에서 송수신 순번과 중첩 깊이를 관리합니다. */
	private static final class EventCallContext {
		private static final AtomicInteger CALL_ID_SEQUENCE = new AtomicInteger();

		private final String callId = "EVT-%08d".formatted(CALL_ID_SEQUENCE.updateAndGet(value ->
			value == Integer.MAX_VALUE ? 1 : value + 1));
		private final AtomicInteger sequence = new AtomicInteger();
		private int depth;

		/** @return 같은 이벤트 호출 체인에서 공유하는 식별자 */
		private String callId() {
			return callId;
		}

		/** @return 호출 체인에서 원자적으로 증가시킨 다음 순번(1부터 시작) */
		private int nextSequence() {
			return sequence.incrementAndGet();
		}

		/**
		 * 중첩 깊이를 한 단계 늘리고 이번 호출에 사용할 깊이를 반환합니다.
		 *
		 * @return 증가 전 깊이(최상위 호출은 0)
		 */
		private int enter() {
			return depth++;
		}

		/** 호출을 마치고 중첩 깊이를 진입 전 값으로 되돌립니다. */
		private void exit() {
			depth--;
		}

		/** @return 현재 호출 체인의 중첩 깊이 */
		private int depth() {
			return depth;
		}
	}
}
