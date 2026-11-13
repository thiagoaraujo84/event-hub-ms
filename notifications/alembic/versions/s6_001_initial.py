"""Initial notification schema. Applied revisions are immutable; corrections are new revisions."""

import sqlalchemy as sa

from alembic import op

revision = "s6_001"
down_revision = None
branch_labels = None
depends_on = None


def upgrade():
    op.create_table(
        "notification_delivery",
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
        sa.CheckConstraint(
            "(state = 'DELIVERED') = (delivered_at IS NOT NULL)", name="delivery_timestamp_valid"
        ),
    )
    op.create_table(
        "notification_attempt",
        sa.Column("id", sa.Uuid, primary_key=True),
        sa.Column("message_id", sa.Uuid, sa.ForeignKey("notification_delivery.message_id"), nullable=False),
        sa.Column("retry_index", sa.Integer, nullable=False),
        sa.Column("started_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        sa.Column("finished_at", sa.DateTime(timezone=True)),
        sa.Column("result", sa.String(16), nullable=False),
        sa.Column("failure_code", sa.String(64)),
        sa.CheckConstraint("retry_index BETWEEN 0 AND 3", name="attempt_index_valid"),
        sa.CheckConstraint(
            "result IN ('STARTED','SUCCEEDED','FAILED','DUPLICATE')", name="attempt_result_valid"
        ),
    )
    op.create_index("attempt_history", "notification_attempt", ["message_id", "started_at"])
    op.create_index(
        "attempt_one_success",
        "notification_attempt",
        ["message_id"],
        unique=True,
        postgresql_where=sa.text("result = 'SUCCEEDED'"),
    )
    op.create_table(
        "processed_events",
        sa.Column("message_id", sa.Uuid, sa.ForeignKey("notification_delivery.message_id"), primary_key=True),
        sa.Column("processed_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
    )


def downgrade():
    raise RuntimeError("Roll-forward only: create a new corrective migration")
