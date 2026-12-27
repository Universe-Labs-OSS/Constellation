package lab.universe.constellation.eventlog.domain;


public record EventFailureDetail(String exceptionType, String protectedMessage, String protectedStack) {}
