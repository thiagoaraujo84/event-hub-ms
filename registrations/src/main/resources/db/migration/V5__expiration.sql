-- S5: o job de expiração procura as inscrições pagas pendentes pelo prazo (research R1).
CREATE INDEX registration_pending_expires_idx ON registration (expires_at) WHERE status = 'PENDING_PAYMENT';
