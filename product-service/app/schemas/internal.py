from uuid import UUID

from pydantic import BaseModel, Field, field_validator


class InternalProduct(BaseModel):
    productId: UUID
    sku: str
    name: str
    unitPrice: str
    stock: int
    active: bool


class InternalProductList(BaseModel):
    items: list[InternalProduct]


class ReservationItemIn(BaseModel):
    productId: UUID
    quantity: int = Field(ge=1, le=100)


class ReservationIn(BaseModel):
    items: list[ReservationItemIn] = Field(max_length=100)

    @field_validator("items")
    @classmethod
    def product_ids_must_be_unique(
        cls, items: list[ReservationItemIn]
    ) -> list[ReservationItemIn]:
        ids = [item.productId for item in items]
        if len(ids) != len(set(ids)):
            raise ValueError("productId must be unique within a reservation")
        return items


class ReservationItemOut(BaseModel):
    productId: UUID
    sku: str
    name: str
    unitPrice: str
    quantity: int
    stock: int


class ReservationOut(BaseModel):
    orderId: UUID
    items: list[ReservationItemOut]


class StockFailure(BaseModel):
    code: str
    productIds: list[UUID]
