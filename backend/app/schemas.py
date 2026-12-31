
from datetime import date, datetime
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator


Role = Literal["operator", "manager", "admin"]


class LoginIn(BaseModel):
    username: str
    password: str


class TokenOut(BaseModel):
    access_token: str
    token_type: str = "bearer"


class UserCreate(BaseModel):
    full_name: str = Field(min_length=2, max_length=150)
    username: str = Field(min_length=3, max_length=80)
    password: str = Field(min_length=8, max_length=72)
    role: Role = "operator"


class UserOut(BaseModel):
    id: int
    full_name: str
    username: str
    role: str
    is_active: bool

    model_config = ConfigDict(from_attributes=True)


class CustomerCreate(BaseModel):
    full_name: str = Field(min_length=2, max_length=150)
    birth_date: date
    passport_number: str = Field(pattern=r"^(AD|AB|AC|AE|AF)\d{7}$")
    pinfl: str | None = Field(default=None, pattern=r"^\d{14}$")
    phone: str = Field(min_length=13, max_length=13, pattern=r"^\+998\d{9}$")
    address: str | None = None
    photo_data: str | None = Field(default=None, max_length=1500000)
    offer_accepted: bool = False
    personal_data_consent: bool = False
    income_type: Literal["formal", "budget", "pensioner", "informal"]
    income_source: str | None = None

    @field_validator("phone")
    @classmethod
    def validate_uzbek_mobile(cls, value: str) -> str:
        allowed = {"99", "87", "88", "90", "91", "95", "70", "77", "92", "93", "94", "33"}
        if not value.startswith("+998") or len(value) != 13 or value[4:6] not in allowed or not value[1:].isdigit():
            raise ValueError("Telefon +998 va ruxsat etilgan operator kodi bilan kiritilishi kerak")
        return value

class CustomerOut(BaseModel):
    id: int
    full_name: str
    birth_date: date | None
    passport_number: str | None
    pinfl: str | None
    phone: str
    address: str | None
    photo_data: str | None = None
    offer_accepted: bool = False
    personal_data_consent: bool = False
    income_type: str
    income_source: str | None = None
    created_by: int

    model_config = ConfigDict(from_attributes=True)


class ApplicationCreate(BaseModel):
    customer_id: int
    title: str = Field(min_length=2, max_length=200)
    description: str | None = None


class ApplicationReview(BaseModel):
    status: Literal["approved", "rejected"]
    comment: str | None = None


class ApplicationOut(BaseModel):
    id: int
    customer_id: int
    title: str
    description: str | None
    status: str
    created_by: int
    reviewed_by: int | None
    created_at: datetime

    model_config = ConfigDict(from_attributes=True)
class AdminPasswordReset(BaseModel):
    username: str = Field(min_length=3, max_length=80)
    new_password: str = Field(min_length=8, max_length=72)

class ContractCreate(BaseModel):
    customer_id: int
    finance_application_id: int
    supplier: str = Field(min_length=2, max_length=200)
    device_imei: str = Field(pattern=r"^\d{15}$")
    device_brand: str = Field(min_length=2, max_length=40)
    device_model: str = Field(min_length=1, max_length=80)
    device_consent: bool


class RecordReview(BaseModel):
    status: Literal["approved", "rejected"]
    comment: str | None = None
    signature_data: str = Field(min_length=100, max_length=1000000)


class StockOutCreate(BaseModel):
    contract_code: str = Field(min_length=4, max_length=20)
    amount: float = Field(gt=0)


class InvoiceCreate(BaseModel):
    contract_code: str = Field(min_length=4, max_length=20)
    amount: float = Field(gt=0)
    supplier: str = Field(min_length=2, max_length=200)


class FinanceProductIn(BaseModel):
    name: str = Field(min_length=2, max_length=200)
    category: str = Field(default="", max_length=150)
    supplier: str = Field(default="", max_length=200)
    unit_price: float = Field(gt=0)
    quantity: int = Field(default=1, ge=1, le=10000)


class FinanceGuarantorIn(BaseModel):
    full_name: str = Field(min_length=2, max_length=150)
    phone: str = Field(min_length=7, max_length=30)
    passport_number: str = Field(default="", max_length=30)


class FinanceApplicationCreate(BaseModel):
    customer_id: int
    income_type: Literal["informal", "budget", "formal", "pensioner"] = "informal"
    term_months: Literal[3, 6, 12] = 12
    payment_day: int = Field(default=1, ge=1, le=28)
    products: list[FinanceProductIn] = Field(min_length=1, max_length=30)
    guarantors: list[FinanceGuarantorIn] = Field(default_factory=list, max_length=5)


class FinanceApplicationReview(BaseModel):
    status: Literal["approved", "rejected"]
    comment: str | None = None
    signature_data: str = Field(min_length=100, max_length=1000000)


class UserAdminUpdate(BaseModel):
    full_name: str | None = Field(default=None, min_length=2, max_length=150)
    username: str | None = Field(default=None, min_length=3, max_length=80)
    role: Role | None = None

class UserPasswordUpdate(BaseModel):
    new_password: str = Field(min_length=8, max_length=72)


class SupplierCreate(BaseModel):
    name: str = Field(min_length=2, max_length=200)
    phone: str = Field(default="", max_length=40)
    address: str = Field(default="", max_length=250)

class SupplierUpdate(BaseModel):
    name: str | None = Field(default=None, min_length=2, max_length=200)
    phone: str | None = Field(default=None, max_length=40)
    address: str | None = Field(default=None, max_length=250)
    is_active: bool | None = None
