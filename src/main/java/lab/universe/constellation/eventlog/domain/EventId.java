package lab.universe.constellation.eventlog.domain;


public record EventId(String value) {
    public EventId {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalArgumentException("Event ID must contain 1 to 128 characters");
        }
    }
}
