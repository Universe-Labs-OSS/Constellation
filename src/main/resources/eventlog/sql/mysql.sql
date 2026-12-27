CREATE TABLE org_event_log (
    org_event_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin PRIMARY KEY,
    service_code CHAR(4) NOT NULL,
    originated_at TIMESTAMP(6) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE trz_event_log (
    org_event_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    sequence_number SMALLINT NOT NULL CHECK (sequence_number BETWEEN 1 AND 99),
    trz_service_code CHAR(4) NOT NULL,
    handler_service_code CHAR(4) NOT NULL,
    event_name VARCHAR(150) NOT NULL,
    started_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (org_event_id, sequence_number),
    FOREIGN KEY (org_event_id) REFERENCES org_event_log(org_event_id)
) ENGINE=InnoDB;

CREATE TABLE trz_method_log (
    org_event_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    sequence_number SMALLINT NOT NULL,
    method_sequence_number SMALLINT NOT NULL CHECK (method_sequence_number BETWEEN 1 AND 99),
    service_code CHAR(4) NOT NULL,
    span_id CHAR(32) PRIMARY KEY,
    parent_span_id CHAR(32),
    method_signature VARCHAR(500) NOT NULL,
    execution_status VARCHAR(10) NOT NULL,
    started_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6) NOT NULL,
    elapsed_ms BIGINT NOT NULL,
    UNIQUE (org_event_id, span_id),
    FOREIGN KEY (org_event_id, sequence_number) REFERENCES trz_event_log(org_event_id, sequence_number)
) ENGINE=InnoDB;

CREATE INDEX idx_event_method_order ON trz_method_log(org_event_id, sequence_number, method_sequence_number);

CREATE TABLE error_trz_log (
    org_event_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin PRIMARY KEY,
    span_id CHAR(32) NOT NULL,
    exception_type VARCHAR(255) NOT NULL,
    error_message MEDIUMTEXT,
    stack_trace MEDIUMTEXT,
    FOREIGN KEY (org_event_id, span_id) REFERENCES trz_method_log(org_event_id, span_id)
) ENGINE=InnoDB;
