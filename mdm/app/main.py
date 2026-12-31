from datetime import date, datetime, timezone
import os
import secrets
from typing import Optional

from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import Boolean, Date, DateTime, Integer, String, create_engine, select
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column, sessionmaker

DATABASE_URL = os.getenv("DATABASE_URL", "sqlite:///./nexus_mdm.db")
API_TOKEN = os.getenv("NEXUS_API_TOKEN", "dev-token-change-me")
engine = create_engine(DATABASE_URL, connect_args={"check_same_thread": False} if DATABASE_URL.startswith("sqlite") else {})
Session = sessionmaker(engine, expire_on_commit=False)

class Base(DeclarativeBase):
    pass

class Device(Base):
    __tablename__ = "devices"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    imei: Mapped[str] = mapped_column(String(15), unique=True, index=True)
    brand: Mapped[str] = mapped_column(String(40))
    model: Mapped[str] = mapped_column(String(80))
    customer_name: Mapped[str] = mapped_column(String(120))
    customer_phone: Mapped[str] = mapped_column(String(24))
    contract_no: Mapped[str] = mapped_column(String(60), index=True)
    consent_recorded: Mapped[bool] = mapped_column(Boolean, default=False)
    status: Mapped[str] = mapped_column(String(24), default="active")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=lambda: datetime.now(timezone.utc))

class Payment(Base):
    __tablename__ = "payments"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    contract_no: Mapped[str] = mapped_column(String(60), index=True)
    amount: Mapped[int] = mapped_column(Integer)
    due_date: Mapped[date] = mapped_column(Date)
    paid: Mapped[bool] = mapped_column(Boolean, default=False)
    paid_at: Mapped[Optional[datetime]] = mapped_column(DateTime, nullable=True)

Base.metadata.create_all(engine)
app = FastAPI(title="NEXUS MDM API", version="0.2.1")

class DeviceIn(BaseModel):
    imei: str = Field(pattern=r"^\d{15}$")
    brand: str = Field(min_length=2, max_length=40)
    model: str = Field(min_length=1, max_length=80)
    customer_name: str = Field(min_length=2, max_length=120)
    customer_phone: str = Field(min_length=7, max_length=24)
    contract_no: str = Field(min_length=2, max_length=60)
    consent_recorded: bool

class PaymentIn(BaseModel):
    contract_no: str = Field(min_length=2, max_length=60)
    amount: int = Field(gt=0)
    due_date: date

def require_token(token: Optional[str]):
    if not token or not secrets.compare_digest(token, API_TOKEN):
        raise HTTPException(status_code=401, detail="Valid NEXUS API token required")

@app.get("/health")
def health():
    return {"status": "ok", "service": "nexus-mdm", "integration_mode": os.getenv("INTEGRATION_MODE", "mock")}

@app.post("/devices")
def register_device(data: DeviceIn, x_nexus_token: Optional[str] = Header(default=None)):
    require_token(x_nexus_token)
    if not data.consent_recorded:
        raise HTTPException(status_code=400, detail="Record customer consent before enrollment")
    with Session() as db:
        if db.scalar(select(Device).where(Device.imei == data.imei)):
            raise HTTPException(status_code=409, detail="IMEI already registered")
        item = Device(**data.model_dump())
        db.add(item)
        db.commit()
        db.refresh(item)
        return {"id": item.id, "imei": item.imei, "contract_no": item.contract_no, "status": item.status}

@app.get("/devices")
def list_devices(x_nexus_token: Optional[str] = Header(default=None)):
    require_token(x_nexus_token)
    with Session() as db:
        rows = db.scalars(select(Device).order_by(Device.id.desc())).all()
        return [{"id": d.id, "imei": d.imei, "brand": d.brand, "model": d.model,
                 "customer_name": d.customer_name, "contract_no": d.contract_no, "status": d.status} for d in rows]

@app.post("/payments")
def create_payment(data: PaymentIn, x_nexus_token: Optional[str] = Header(default=None)):
    require_token(x_nexus_token)
    with Session() as db:
        item = Payment(**data.model_dump())
        db.add(item)
        db.commit()
        db.refresh(item)
        return {"id": item.id, "contract_no": item.contract_no, "due_date": str(item.due_date), "status": "scheduled"}

@app.post("/payments/{payment_id}/mark-paid")
def mark_paid(payment_id: int, x_nexus_token: Optional[str] = Header(default=None)):
    require_token(x_nexus_token)
    with Session() as db:
        item = db.get(Payment, payment_id)
        if not item:
            raise HTTPException(status_code=404, detail="Payment not found")
        item.paid = True
        item.paid_at = datetime.now(timezone.utc)
        db.commit()
        return {"id": item.id, "status": "paid"}

@app.get("/alerts/overdue")
def overdue_alerts(x_nexus_token: Optional[str] = Header(default=None)):
    require_token(x_nexus_token)
    with Session() as db:
        rows = db.scalars(select(Payment).where(Payment.paid.is_(False), Payment.due_date < date.today())).all()
        return [{"payment_id": p.id, "contract_no": p.contract_no, "amount": p.amount,
                 "due_date": str(p.due_date), "action": "warning_only"} for p in rows]

@app.get("/integrations/collaborator/status")
def collaborator_status(x_nexus_token: Optional[str] = Header(default=None)):
    require_token(x_nexus_token)
    return {"connected": False, "state": "waiting_for_official_api_or_sdk",
            "note": "Collaborator 2 FLEF API credentials and vendor documentation are not configured"}
