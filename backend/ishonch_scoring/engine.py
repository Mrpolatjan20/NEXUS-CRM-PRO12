"""ISHONCH SMART SCORING - isolated, review-only scoring foundation."""
from __future__ import annotations
import os, uuid
from datetime import datetime, timezone
from decimal import Decimal
from typing import Generator, Optional
from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import Boolean, DateTime, ForeignKey, Integer, Numeric, String, Text, create_engine, select
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, relationship, sessionmaker

DATABASE_URL = os.getenv("SCORING_DATABASE_URL") or os.getenv("DATABASE_URL") or "sqlite:///./ishonch_scoring_dev.db"
_engine_kwargs = {"connect_args": {"check_same_thread": False}} if DATABASE_URL.startswith("sqlite") else {"pool_pre_ping": True}
engine = create_engine(DATABASE_URL, **_engine_kwargs)
SessionLocal = sessionmaker(bind=engine, autoflush=False, expire_on_commit=False)

class Base(DeclarativeBase):
    pass

class ConsentRecord(Base):
    __tablename__ = "scoring_consents"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    customer_ref: Mapped[str] = mapped_column(String(100), index=True)
    purpose: Mapped[str] = mapped_column(String(250))
    provider_name: Mapped[Optional[str]] = mapped_column(String(120), nullable=True)
    consent_text_version: Mapped[str] = mapped_column(String(40))
    granted: Mapped[bool] = mapped_column(Boolean, default=False)
    captured_by: Mapped[str] = mapped_column(String(100))
    captured_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=lambda: datetime.now(timezone.utc))
    expires_at: Mapped[Optional[datetime]] = mapped_column(DateTime(timezone=True), nullable=True)
    evidence_ref: Mapped[Optional[str]] = mapped_column(String(200), nullable=True)

class ScoringApplication(Base):
    __tablename__ = "scoring_applications"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    customer_ref: Mapped[str] = mapped_column(String(100), index=True)
    created_by: Mapped[str] = mapped_column(String(100))
    requested_amount: Mapped[Decimal] = mapped_column(Numeric(16, 2))
    term_months: Mapped[int] = mapped_column(Integer)
    monthly_income: Mapped[Decimal] = mapped_column(Numeric(16, 2))
    existing_monthly_debt: Mapped[Decimal] = mapped_column(Numeric(16, 2))
    proposed_monthly_payment: Mapped[Decimal] = mapped_column(Numeric(16, 2))
    employment_months: Mapped[int] = mapped_column(Integer)
    prior_late_payments_12m: Mapped[int] = mapped_column(Integer)
    identity_verified: Mapped[bool] = mapped_column(Boolean, default=False)
    status: Mapped[str] = mapped_column(String(60), default="REVIEW_REQUIRED")
    score: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    score_version: Mapped[str] = mapped_column(String(30), default="rules-0.1.0")
    recommendation: Mapped[str] = mapped_column(String(40), default="MANUAL_REVIEW")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=lambda: datetime.now(timezone.utc))
    factors: Mapped[list["ScoringFactor"]] = relationship(back_populates="application", cascade="all, delete-orphan")

class ScoringFactor(Base):
    __tablename__ = "scoring_factors"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    application_id: Mapped[str] = mapped_column(ForeignKey("scoring_applications.id", ondelete="CASCADE"), index=True)
    code: Mapped[str] = mapped_column(String(60))
    label: Mapped[str] = mapped_column(String(160))
    points: Mapped[int] = mapped_column(Integer)
    explanation: Mapped[str] = mapped_column(Text)
    application: Mapped[ScoringApplication] = relationship(back_populates="factors")

class AuditEvent(Base):
    __tablename__ = "scoring_audit_events"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    application_id: Mapped[Optional[str]] = mapped_column(String(36), index=True, nullable=True)
    actor_ref: Mapped[str] = mapped_column(String(100))
    action: Mapped[str] = mapped_column(String(80))
    details: Mapped[str] = mapped_column(Text, default="")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=lambda: datetime.now(timezone.utc))

def init_scoring_db() -> None:
    """Local-development table creation only; production requires migrations."""
    Base.metadata.create_all(bind=engine)

def get_db() -> Generator[Session, None, None]:
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()

class ConsentIn(BaseModel):
    customer_ref: str = Field(min_length=1, max_length=100)
    purpose: str = Field(min_length=5, max_length=250)
    provider_name: Optional[str] = Field(default=None, max_length=120)
    consent_text_version: str = Field(min_length=1, max_length=40)
    granted: bool
    captured_by: str = Field(min_length=1, max_length=100)
    expires_at: Optional[datetime] = None
    evidence_ref: Optional[str] = Field(default=None, max_length=200)

class ApplicationIn(BaseModel):
    customer_ref: str = Field(min_length=1, max_length=100, description="Internal CRM customer ID; never a passport number")
    created_by: str = Field(min_length=1, max_length=100)
    requested_amount: Decimal = Field(gt=0, le=Decimal("1000000000000"))
    term_months: int = Field(ge=1, le=60)
    monthly_income: Decimal = Field(ge=0)
    existing_monthly_debt: Decimal = Field(ge=0)
    proposed_monthly_payment: Decimal = Field(gt=0)
    employment_months: int = Field(ge=0, le=1200)
    prior_late_payments_12m: int = Field(ge=0, le=100)
    identity_verified: bool = False

class ReviewIn(BaseModel):
    reviewer_ref: str = Field(min_length=1, max_length=100)
    decision: str = Field(pattern="^(APPROVE|DECLINE)$")
    reason: str = Field(min_length=5, max_length=1000)

class FactorOut(BaseModel):
    code: str
    label: str
    points: int
    explanation: str
    model_config = ConfigDict(from_attributes=True)

class ApplicationOut(BaseModel):
    id: str
    customer_ref: str
    requested_amount: Decimal
    term_months: int
    status: str
    score: Optional[int]
    score_version: str
    recommendation: str
    factors: list[FactorOut]
    model_config = ConfigDict(from_attributes=True)

def _calculate(data: ApplicationIn) -> tuple[int, list[dict[str, object]]]:
    """Transparent demonstration rules, not a validated credit-risk model."""
    factors: list[dict[str, object]] = []
    def add(code: str, label: str, points: int, explanation: str) -> None:
        factors.append({"code": code, "label": label, "points": points, "explanation": explanation})
    add("IDENTITY", "Identity verification", 20 if data.identity_verified else 0,
        "Identity verification marked complete by an authorized workflow." if data.identity_verified else "Identity verification is incomplete; manual verification is required.")
    ratio = Decimal("1") if data.monthly_income <= 0 else (data.existing_monthly_debt + data.proposed_monthly_payment) / data.monthly_income
    debt_points = 25 if ratio <= Decimal("0.25") else 20 if ratio <= Decimal("0.35") else 12 if ratio <= Decimal("0.45") else 5 if ratio <= Decimal("0.60") else 0
    add("PAYMENT_BURDEN", "Monthly payment burden", debt_points,
        f"Existing debt plus proposed payment / declared monthly income = {ratio:.3f}. Income is not independently verified.")
    add("INCOME", "Income information", 15 if data.monthly_income > 0 else 0,
        "Positive monthly income was provided; source verification is still required." if data.monthly_income > 0 else "No positive monthly income was provided.")
    tenure = 10 if data.employment_months >= 24 else 7 if data.employment_months >= 6 else 3 if data.employment_months > 0 else 0
    add("EMPLOYMENT_TENURE", "Employment tenure", tenure, f"Declared employment tenure: {data.employment_months} months.")
    late = 20 if data.prior_late_payments_12m == 0 else 12 if data.prior_late_payments_12m <= 2 else 5 if data.prior_late_payments_12m <= 5 else 0
    add("PAYMENT_HISTORY", "Reported payment history", late,
        f"Reported late payments in the last 12 months: {data.prior_late_payments_12m}. External bureau verification is not connected.")
    return max(0, min(100, sum(int(f["points"]) for f in factors))), factors

router = APIRouter(prefix="/scoring", tags=["ISHONCH SMART SCORING"])

@router.post("/consent", status_code=status.HTTP_201_CREATED)
def record_consent(payload: ConsentIn, db: Session = Depends(get_db)) -> dict[str, str]:
    row = ConsentRecord(**payload.model_dump())
    db.add(row)
    db.flush()
    db.add(AuditEvent(actor_ref=payload.captured_by, action="CONSENT_RECORDED", details=f"consent_id={row.id}; granted={payload.granted}"))
    db.commit()
    return {"consent_id": row.id, "status": "RECORDED"}

@router.post("/apply", response_model=ApplicationOut, status_code=status.HTTP_201_CREATED)
def create_application(payload: ApplicationIn, db: Session = Depends(get_db)) -> ScoringApplication:
    consent = db.scalar(select(ConsentRecord).where(
        ConsentRecord.customer_ref == payload.customer_ref,
        ConsentRecord.granted.is_(True),
        ConsentRecord.expires_at.is_not(None),
        ConsentRecord.expires_at > datetime.now(timezone.utc)
    ).order_by(ConsentRecord.captured_at.desc()))
    if consent is None:
        raise HTTPException(status_code=403, detail="Valid, unexpired customer consent is required before scoring.")
    score, factors = _calculate(payload)
    row = ScoringApplication(**payload.model_dump(), score=score, recommendation="MANUAL_REVIEW", status="REVIEW_REQUIRED")
    row.factors = [ScoringFactor(**factor) for factor in factors]
    db.add(row)
    db.flush()
    db.add(AuditEvent(application_id=row.id, actor_ref=payload.created_by, action="SCORING_CALCULATED", details=f"score={score}; version=rules-0.1.0; recommendation=MANUAL_REVIEW"))
    db.commit()
    db.refresh(row)
    return row

@router.get("/result/{application_id}", response_model=ApplicationOut)
def get_result(application_id: str, db: Session = Depends(get_db)) -> ScoringApplication:
    row = db.get(ScoringApplication, application_id)
    if row is None:
        raise HTTPException(status_code=404, detail="Scoring application not found")
    return row

@router.post("/decision/{application_id}")
def review_application(application_id: str, payload: ReviewIn, db: Session = Depends(get_db)) -> dict[str, str]:
    row = db.get(ScoringApplication, application_id)
    if row is None:
        raise HTTPException(status_code=404, detail="Scoring application not found")
    if row.status != "REVIEW_REQUIRED":
        raise HTTPException(status_code=409, detail="Application has already been reviewed")
    row.status = "APPROVED_BY_AUTHORIZED_REVIEWER" if payload.decision == "APPROVE" else "DECLINED_BY_AUTHORIZED_REVIEWER"
    db.add(AuditEvent(application_id=row.id, actor_ref=payload.reviewer_ref, action="HUMAN_DECISION", details=f"decision={payload.decision}; reason={payload.reason}"))
    db.commit()
    return {"application_id": row.id, "status": row.status}

@router.get("/external-check/status")
def external_provider_status() -> dict[str, object]:
    return {"connected": False, "mode": "NOT_CONFIGURED", "message": "No credit bureau API agreement or credentials configured. No external credit report has been requested."}
