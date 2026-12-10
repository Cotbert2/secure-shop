from uuid import UUID

from pydantic import BaseModel


class InternalProduct(BaseModel):
    productId: UUID
    sku: str
    name: str
    unitPrice: str
    stock: int
    active: bool


class InternalProductList(BaseModel):
    items: list[InternalProduct]
