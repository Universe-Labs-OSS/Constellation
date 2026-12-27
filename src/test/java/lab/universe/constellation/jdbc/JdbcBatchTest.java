package lab.universe.constellation.jdbc;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcBatchTest {
    @Test
    void insertsAndUpdatesInBatches() {
        var database = new EmbeddedDatabaseBuilder()
                .generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2)
                .build();
        try {
            var jdbc = new JdbcTemplate(database);
            jdbc.execute("CREATE TABLE items (id INT PRIMARY KEY, quantity INT NOT NULL)");
            var ids = List.of(new Object[]{1}, new Object[]{2}, new Object[]{3});
            jdbc.batchUpdate("INSERT INTO items (id, quantity) VALUES (?, 0)", ids);
            jdbc.batchUpdate("UPDATE items SET quantity = quantity + 1 WHERE id = ?", ids);

            assertThat(jdbc.queryForList("SELECT quantity FROM items ORDER BY id", Integer.class))
                    .containsExactly(1, 1, 1);
        } finally {
            database.shutdown();
        }
    }
}
