package lab.universe.constellation.eventlog.api;


@FunctionalInterface
public interface ErrorDetailProtector {
    String protect(String plaintext) throws Exception;
}
