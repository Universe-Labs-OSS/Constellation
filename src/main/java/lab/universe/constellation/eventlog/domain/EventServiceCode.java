package lab.universe.constellation.eventlog.domain;


public record EventServiceCode(String value) {
    public EventServiceCode {
        if (value == null || !value.matches("[A-Z]{4}")) {
            throw new IllegalArgumentException("Expected a four-letter uppercase service code");
        }
    }
}
