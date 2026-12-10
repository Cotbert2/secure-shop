from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    BigInteger,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Integer,
    func,
)
from sqlalchemy.dialects.postgresql import UUID as PGUUID
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base_class import Base


class StockMovement(Base):
    """Audit trail of every stock delta applied by a reservation.

    `delta` is the signed change applied to `products.stock`: negative when an
    order takes stock, positive when it gives stock back.
    """

    __tablename__ = "stock_movements"

    __table_args__ = (
        CheckConstraint("delta <> 0", name="chk_stock_movement_delta"),
        CheckConstraint("stock_after >= 0", name="chk_stock_movement_stock_after"),
    )

    id: Mapped[int] = mapped_column(
        BigInteger,
        primary_key=True,
        autoincrement=True,
    )

    product_id: Mapped[UUID] = mapped_column(
        PGUUID(as_uuid=True),
        ForeignKey("products.id"),
        nullable=False,
        index=True,
    )

    order_id: Mapped[UUID] = mapped_column(
        PGUUID(as_uuid=True),
        nullable=False,
        index=True,
    )

    delta: Mapped[int] = mapped_column(Integer, nullable=False)

    stock_after: Mapped[int] = mapped_column(Integer, nullable=False)

    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        server_default=func.now(),
        nullable=False,
    )
