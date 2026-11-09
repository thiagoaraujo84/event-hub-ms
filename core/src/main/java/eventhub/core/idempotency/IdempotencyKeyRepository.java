package eventhub.core.idempotency;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class IdempotencyKeyRepository {

    record Stored(String requestHash, UUID resourceId, String responseBody) {
    }

    private final JdbcClient jdbc;

    IdempotencyKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Um pedido concorrente com a mesma chave espera aqui a transação do primeiro. */
    boolean reserve(UUID userId, String key, String requestHash, UUID resourceId) {
        return jdbc.sql("""
                INSERT INTO idempotency_key (user_id, key, request_hash, resource_id)
                VALUES (:userId, :key, :hash, :resourceId)
                ON CONFLICT DO NOTHING
                """)
                .param("userId", userId).param("key", key).param("hash", requestHash).param("resourceId", resourceId)
                .update() == 1;
    }

    Stored find(UUID userId, String key) {
        return jdbc.sql("SELECT request_hash, resource_id, response_body::text AS response_body FROM idempotency_key"
                        + " WHERE user_id = :userId AND key = :key")
                .param("userId", userId).param("key", key)
                .query((rs, n) -> new Stored(rs.getString("request_hash").trim(),
                        rs.getObject("resource_id", UUID.class), rs.getString("response_body")))
                .single();
    }

    void storeResponse(UUID userId, String key, String responseBody) {
        jdbc.sql("UPDATE idempotency_key SET response_body = CAST(:body AS jsonb) WHERE user_id = :userId AND key = :key")
                .param("body", responseBody).param("userId", userId).param("key", key).update();
    }
}
