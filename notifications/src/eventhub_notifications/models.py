import sqlalchemy as sa

metadata = sa.MetaData()
delivery = sa.Table(
    "notification_delivery",
    metadata,
    sa.Column("message_id", sa.Uuid, primary_key=True),
    sa.Column("event_type", sa.String(100), nullable=False),
    sa.Column("registration_id", sa.Uuid, nullable=False),
    sa.Column("activity_id", sa.Uuid, nullable=False),
    sa.Column("participant_id", sa.Uuid, nullable=False),
    sa.Column("correlation_id", sa.Uuid, nullable=False),
    sa.Column("aggregate_version", sa.BigInteger, nullable=False),
    sa.Column("occurred_at", sa.DateTime(timezone=True), nullable=False),
    sa.Column("state", sa.String(32), nullable=False),
    sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
    sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
    sa.Column("delivered_at", sa.DateTime(timezone=True)),
    sa.CheckConstraint("aggregate_version > 0", name="delivery_version_positive"),
    sa.CheckConstraint(
        "state IN ('PENDING','RETRY_PENDING','DEAD_LETTER_PENDING','DEAD_LETTERED','DELIVERED')",
        name="delivery_state_valid",
    ),
    sa.CheckConstraint("(state = 'DELIVERED') = (delivered_at IS NOT NULL)", name="delivery_timestamp_valid"),
)

attempt = sa.Table(
    "notification_attempt",
    metadata,
    sa.Column("id", sa.Uuid, primary_key=True),
    sa.Column("message_id", sa.Uuid, sa.ForeignKey("notification_delivery.message_id"), nullable=False),
    sa.Column("retry_index", sa.Integer, nullable=False),
    sa.Column("started_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
    sa.Column("finished_at", sa.DateTime(timezone=True)),
    sa.Column("result", sa.String(16), nullable=False),
    sa.Column("failure_code", sa.String(64)),
    sa.CheckConstraint("retry_index BETWEEN 0 AND 3", name="attempt_index_valid"),
    sa.CheckConstraint("result IN ('STARTED','SUCCEEDED','FAILED','DUPLICATE')", name="attempt_result_valid"),
)
sa.Index("attempt_history", attempt.c.message_id, attempt.c.started_at)
sa.Index(
    "attempt_one_success", attempt.c.message_id, unique=True, postgresql_where=attempt.c.result == "SUCCEEDED"
)

processed = sa.Table(
    "processed_events",
    metadata,
    sa.Column("message_id", sa.Uuid, sa.ForeignKey("notification_delivery.message_id"), primary_key=True),
    sa.Column("processed_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
)
