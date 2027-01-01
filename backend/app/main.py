
import secrets
import json
import urllib.request
import urllib.error
from datetime import date, datetime, timezone
from zoneinfo import ZoneInfo

from fastapi import (
    FastAPI,
    Depends,
    HTTPException,
    Header,
)
from fastapi.security import HTTPBearer, HTTPAuthorizationCredentials
from sqlalchemy.orm import Session
from sqlalchemy import select, inspect, text, func

from .config import settings
from .db import Base, engine, get_db
from . import models, schemas
from .security import (
    hash_password,
    verify_password,
    create_access_token,
    decode_access_token,
)


ALLOWED_PASSPORT_SERIES = {"AD", "AB", "AC", "AE", "AF"}
ALLOWED_PHONE_PREFIXES = {"99", "87", "88", "90", "91", "95", "70", "77", "92", "93", "94", "33"}


def customer_age_on(date_of_birth: date, on_date: date | None = None) -> int:
    today = on_date or datetime.now(ZoneInfo("Asia/Tashkent")).date()
    if date_of_birth > today:
        raise HTTPException(status_code=400, detail="Tug‘ilgan sana kelajakda bo‘lishi mumkin emas")
    return today.year - date_of_birth.year - ((today.month, today.day) < (date_of_birth.month, date_of_birth.day))


def validate_customer_identity(customer):
    if not customer or not customer.birth_date:
        raise HTTPException(status_code=400, detail="Mijozning tug‘ilgan sanasi kiritilmagan")
    age = customer_age_on(customer.birth_date)
    if not 18 <= age <= 70:
        raise HTTPException(status_code=400, detail="Shartnoma faqat 18 yoshdan 70 yoshgacha bo‘lgan mijozga rasmiylashtiriladi")
    passport = (customer.passport_number or "").strip().upper()
    if len(passport) != 9 or passport[:2] not in ALLOWED_PASSPORT_SERIES or not passport[2:].isdigit():
        raise HTTPException(status_code=400, detail="Pasport seriyasi AD, AB, AC, AE yoki AF bo‘lishi va 7 ta raqamdan iborat bo‘lishi kerak")
    phone = (customer.phone or "").strip()
    digits = "".join(ch for ch in phone if ch.isdigit())
    if not phone.startswith("+998") or len(digits) != 12 or digits[:3] != "998" or digits[3:5] not in ALLOWED_PHONE_PREFIXES:
        raise HTTPException(status_code=400, detail="Telefon +998 bilan va ruxsat etilgan operator kodi bilan kiritilishi kerak")


Base.metadata.create_all(bind=engine)

# Existing database uchun mijoz rasmi ustunini qo'shish
customer_columns = {column["name"] for column in inspect(engine).get_columns("customers")}
with engine.begin() as connection:
    if "photo_data" not in customer_columns:
        connection.execute(text("ALTER TABLE customers ADD COLUMN photo_data TEXT"))
    if "offer_accepted" not in customer_columns:
        connection.execute(text("ALTER TABLE customers ADD COLUMN offer_accepted BOOLEAN NOT NULL DEFAULT 0"))
    if "personal_data_consent" not in customer_columns:
        connection.execute(text("ALTER TABLE customers ADD COLUMN personal_data_consent BOOLEAN NOT NULL DEFAULT 0"))
    if "income_type" not in customer_columns:
        connection.execute(text("ALTER TABLE customers ADD COLUMN income_type VARCHAR(30) NOT NULL DEFAULT 'informal'"))
    if "income_source" not in customer_columns:
        connection.execute(text("ALTER TABLE customers ADD COLUMN income_source VARCHAR(80)"))
    contracts_columns = {column["name"] for column in inspect(engine).get_columns("contracts")}
    if "signature_data" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN signature_data TEXT"))
    if "finance_application_id" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN finance_application_id INTEGER"))
    if "amount" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN amount FLOAT"))
    if "supplier" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN supplier VARCHAR(200)"))
    if "device_imei" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN device_imei VARCHAR(15)"))
    if "device_brand" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN device_brand VARCHAR(40)"))
    if "device_model" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN device_model VARCHAR(80)"))
    if "device_consent" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN device_consent BOOLEAN NOT NULL DEFAULT FALSE"))
    if "mdm_sync_status" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN mdm_sync_status VARCHAR(20) NOT NULL DEFAULT 'not_sent'"))
    if "mdm_sync_error" not in contracts_columns:
        connection.execute(text("ALTER TABLE contracts ADD COLUMN mdm_sync_error TEXT"))
    stock_outs_columns = {column["name"] for column in inspect(engine).get_columns("stock_outs")}
    if "signature_data" not in stock_outs_columns:
        connection.execute(text("ALTER TABLE stock_outs ADD COLUMN signature_data TEXT"))
    finance_columns = {column["name"] for column in inspect(engine).get_columns("finance_applications")}
    if "income_type" not in finance_columns:
        connection.execute(text("ALTER TABLE finance_applications ADD COLUMN income_type VARCHAR(30) NOT NULL DEFAULT 'informal'"))
    if "payment_day" not in finance_columns:
        connection.execute(text("ALTER TABLE finance_applications ADD COLUMN payment_day INTEGER NOT NULL DEFAULT 1"))
    if "signature_data" not in finance_columns:
        connection.execute(text("ALTER TABLE finance_applications ADD COLUMN signature_data TEXT"))
    invoices_columns = {column["name"] for column in inspect(engine).get_columns("invoices")}
    if "signature_data" not in invoices_columns:
        connection.execute(text("ALTER TABLE invoices ADD COLUMN signature_data TEXT"))
    # Eski tasdiqlangan shartnomalar uchun ham chiqimni bir marta avtomatik tiklaymiz.
    connection.execute(text("""
        INSERT INTO stock_outs (contract_id, amount, status, created_by, created_at)
        SELECT c.id, COALESCE(c.amount, 0), 'pending', c.created_by, CURRENT_TIMESTAMP
        FROM contracts c
        WHERE c.status = 'approved'
          AND NOT EXISTS (SELECT 1 FROM stock_outs s WHERE s.contract_id = c.id)
    """))
    # Oldin tasdiqlangan chiqimlardan faktura qolib ketgan bo‘lsa, dublikat qilmasdan yaratamiz.
    connection.execute(text("""
        INSERT INTO invoices (supplier, contract_id, amount, status, created_by, created_at)
        SELECT c.supplier, c.id, COALESCE(c.amount, 0), 'pending', COALESCE(s.reviewed_by, c.created_by), CURRENT_TIMESTAMP
        FROM stock_outs s
        JOIN contracts c ON c.id = s.contract_id
        WHERE s.status = 'approved'
          AND c.supplier IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM invoices i WHERE i.contract_id = c.id)
    """))

app = FastAPI(
    title="NEXUS CRM PRO API",
    description="NEXUS CRM PRO management system",
    version="1.0.0",
)

bearer = HTTPBearer()


def get_current_user(
    credentials: HTTPAuthorizationCredentials = Depends(bearer),
    db: Session = Depends(get_db),
):
    payload = decode_access_token(credentials.credentials)

    if not payload or not payload.get("sub"):
        raise HTTPException(
            status_code=401,
            detail="Login muddati tugagan yoki token noto'g'ri",
        )

    user = db.get(models.User, int(payload["sub"]))

    if not user or not user.is_active:
        raise HTTPException(
            status_code=401,
            detail="Foydalanuvchi topilmadi",
        )

    return user


def require_roles(*roles):
    def checker(user=Depends(get_current_user)):
        if user.role not in roles:
            raise HTTPException(
                status_code=403,
                detail="Bu amal uchun ruxsatingiz yo'q",
            )
        return user

    return checker


def sync_contract_device(contract, customer):
    if not contract.device_imei or not contract.device_consent:
        contract.mdm_sync_status = "not_sent"
        contract.mdm_sync_error = "IMEI yoki mijoz roziligi mavjud emas"
        return False
    if not settings.nexus_mdm_token:
        contract.mdm_sync_status = "failed"
        contract.mdm_sync_error = "CRM serverida NEXUS_MDM_TOKEN sozlanmagan"
        return False
    payload = {"imei": contract.device_imei, "brand": contract.device_brand, "model": contract.device_model,
               "customer_name": customer.full_name, "customer_phone": customer.phone,
               "contract_no": contract.contract_code, "consent_recorded": True}
    request = urllib.request.Request(settings.nexus_mdm_url.rstrip("/") + "/devices",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json", "X-Nexus-Token": settings.nexus_mdm_token}, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=8) as response:
            if response.status not in (200, 201): raise RuntimeError("MDM HTTP " + str(response.status))
        contract.mdm_sync_status = "synced"; contract.mdm_sync_error = None
        return True
    except urllib.error.HTTPError as exc:
        if exc.code == 409:
            contract.mdm_sync_status = "synced"; contract.mdm_sync_error = None
            return True
        contract.mdm_sync_status = "failed"; contract.mdm_sync_error = "MDM HTTP " + str(exc.code)
    except Exception as exc:
        contract.mdm_sync_status = "failed"; contract.mdm_sync_error = str(exc)[:250]
    return False


def add_audit(db, user_id, action, details=None):
    log = models.AuditLog(
        user_id=user_id,
        action=action,
        details=details,
    )
    db.add(log)


@app.get("/")
def home():
    return {
        "name": "NEXUS CRM PRO",
        "status": "running",
        "version": "1.0.0",
    }


@app.get("/health")
def health():
    return {"status": "ok"}


@app.get("/reports/summary")
def reports_summary(db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    def count(model, status=None):
        query = select(func.count()).select_from(model)
        if status is not None:
            query = query.where(model.status == status)
        return int(db.scalar(query) or 0)
    approved_contracts = db.scalars(select(models.Contract).where(models.Contract.status == "approved")).all()
    total_sales = 0.0
    for contract in approved_contracts:
        finance = db.get(models.FinanceApplication, contract.finance_application_id) if contract.finance_application_id else None
        total_sales += float(finance.total_amount if finance else (contract.amount or 0))
    return {
        "customers": count(models.Customer),
        "finance_applications": count(models.FinanceApplication),
        "pending_applications": count(models.FinanceApplication, "pending"),
        "approved_applications": count(models.FinanceApplication, "approved"),
        "rejected_applications": count(models.FinanceApplication, "rejected"),
        "contracts": count(models.Contract),
        "stock_outs": count(models.StockOut),
        "invoices": count(models.Invoice),
        "approved_contracts": len(approved_contracts),
        "total_sales": round(total_sales, 2),
        "approved_stock_amount": round(float(db.scalar(select(func.coalesce(func.sum(models.StockOut.amount), 0)).where(models.StockOut.status == "approved")) or 0), 2),
        "approved_invoice_amount": round(float(db.scalar(select(func.coalesce(func.sum(models.Invoice.amount), 0)).where(models.Invoice.status == "approved")) or 0), 2),
    }


# Birinchi administratorni yaratish
@app.post("/auth/bootstrap-admin", response_model=schemas.UserOut)
def bootstrap_admin(
    data: schemas.UserCreate,
    db: Session = Depends(get_db),
):
    if db.scalar(select(models.User.id).limit(1)) is not None:
        raise HTTPException(
            status_code=403,
            detail="Administrator avval yaratilgan",
        )

    user = models.User(
        full_name=data.full_name,
        username=data.username,
        password_hash=hash_password(data.password),
        role="admin",
    )

    db.add(user)
    db.commit()
    db.refresh(user)

    add_audit(
        db,
        user.id,
        "admin_created",
        "Birinchi administrator yaratildi",
    )
    db.commit()

    return user


# Login
@app.post("/auth/login", response_model=schemas.TokenOut)
def login(
    data: schemas.LoginIn,
    db: Session = Depends(get_db),
):
    user = db.scalar(
        select(models.User).where(
            models.User.username == data.username
        )
    )

    if not user or not verify_password(
        data.password,
        user.password_hash,
    ):
        raise HTTPException(
            status_code=401,
            detail="Login yoki parol noto'g'ri",
        )

    if not user.is_active:
        raise HTTPException(
            status_code=403,
            detail="Hisob faol emas",
        )

    token = create_access_token(user.id, user.role)

    return {
        "access_token": token,
        "token_type": "bearer",
    }


# Administrator parolini xavfsiz tiklash
@app.post("/auth/reset-admin-password")
def reset_admin_password(
    data: schemas.AdminPasswordReset,
    x_admin_reset_key: str = Header(default=""),
    db: Session = Depends(get_db),
):
    if not settings.admin_reset_key:
        raise HTTPException(
            status_code=503,
            detail="Admin reset key sozlanmagan",
        )

    if not secrets.compare_digest(
        x_admin_reset_key,
        settings.admin_reset_key,
    ):
        raise HTTPException(
            status_code=403,
            detail="Ruxsat berilmadi",
        )

    user = db.scalar(
        select(models.User).where(
            models.User.username == data.username
        )
    )

    if not user or user.role != "admin":
        raise HTTPException(
            status_code=404,
            detail="Administrator topilmadi",
        )

    user.password_hash = hash_password(data.new_password)

    add_audit(
        db,
        user.id,
        "admin_password_reset",
        "Administrator paroli xavfsiz tiklandi",
    )

    db.commit()

    return {
        "message": "Administrator paroli yangilandi"
    }


# Joriy foydalanuvchi
@app.get("/me", response_model=schemas.UserOut)
def me(user=Depends(get_current_user)):
    return user


# Xodim yaratish
@app.post("/users", response_model=schemas.UserOut)
def create_user(
    data: schemas.UserCreate,
    db: Session = Depends(get_db),
    admin=Depends(require_roles("admin")),
):
    exists = db.scalar(
        select(models.User).where(
            models.User.username == data.username
        )
    )

    if exists:
        raise HTTPException(
            status_code=409,
            detail="Login band",
        )

    user = models.User(
        full_name=data.full_name,
        username=data.username,
        password_hash=hash_password(data.password),
        role=data.role,
    )

    db.add(user)
    db.flush()

    add_audit(
        db,
        admin.id,
        "user_created",
        f"Xodim ID: {user.id}",
    )

    db.commit()
    db.refresh(user)

    return user


# Xodimlar ro'yxati
@app.get("/users", response_model=list[schemas.UserOut])
def list_users(
    db: Session = Depends(get_db),
    admin=Depends(require_roles("admin")),
):
    return db.scalars(
        select(models.User).order_by(models.User.id)
    ).all()



# Administrator uchun xodim hisoblarini boshqarish.
# Hisobni butunlay o'chirish o'rniga arxivlaymiz: kerak bo'lsa qaytarish mumkin.
@app.patch("/users/{user_id}")
def update_user(user_id: int, data: schemas.UserAdminUpdate, db: Session = Depends(get_db), admin=Depends(require_roles("admin"))):
    target = db.get(models.User, user_id)
    if not target:
        raise HTTPException(status_code=404, detail="Xodim topilmadi")
    values = data.model_dump(exclude_unset=True)
    if "username" in values and values["username"] != target.username:
        exists = db.scalar(select(models.User).where(models.User.username == values["username"]))
        if exists:
            raise HTTPException(status_code=409, detail="Login band")
    for key, value in values.items():
        if value is not None:
            setattr(target, key, value)
    add_audit(db, admin.id, "user_updated", f"Xodim ID: {target.id}; maydonlar: {', '.join(values.keys())}")
    db.commit()
    db.refresh(target)
    return {"id": target.id, "full_name": target.full_name, "username": target.username, "role": target.role, "is_active": target.is_active}

@app.patch("/users/{user_id}/password")
def change_user_password(user_id: int, data: schemas.UserPasswordUpdate, db: Session = Depends(get_db), admin=Depends(require_roles("admin"))):
    target = db.get(models.User, user_id)
    if not target:
        raise HTTPException(status_code=404, detail="Xodim topilmadi")
    target.password_hash = hash_password(data.new_password)
    add_audit(db, admin.id, "user_password_reset", f"Xodim ID: {target.id}")
    db.commit()
    return {"message": "Xodim paroli yangilandi"}

@app.patch("/users/{user_id}/status")
def set_user_status(user_id: int, active: bool, db: Session = Depends(get_db), admin=Depends(require_roles("admin"))):
    target = db.get(models.User, user_id)
    if not target:
        raise HTTPException(status_code=404, detail="Xodim topilmadi")
    if target.id == admin.id and not active:
        raise HTTPException(status_code=400, detail="O'zingizning hisobingizni bloklay olmaysiz")
    target.is_active = active
    add_audit(db, admin.id, "user_activated" if active else "user_archived", f"Xodim ID: {target.id}")
    db.commit()
    return {"id": target.id, "is_active": target.is_active}


# Mijoz yaratish
@app.post("/customers", response_model=schemas.CustomerOut)
def create_customer(
    data: schemas.CustomerCreate,
    db: Session = Depends(get_db),
    user=Depends(require_roles("operator", "manager", "admin")),
):
    if not data.offer_accepted or not data.personal_data_consent:
        raise HTTPException(
            status_code=400,
            detail="Ommaviy oferta va shaxsiy ma’lumotlarga rozilik talab qilinadi",
        )

    customer_age_on(data.birth_date)
    passport = data.passport_number.strip().upper()
    if len(passport) != 9 or passport[:2] not in ALLOWED_PASSPORT_SERIES or not passport[2:].isdigit():
        raise HTTPException(status_code=400, detail="Pasport seriyasi AD, AB, AC, AE yoki AF bo‘lishi va 7 ta raqamdan iborat bo‘lishi kerak")
    digits = "".join(ch for ch in data.phone if ch.isdigit())
    if not data.phone.startswith("+998") or len(digits) != 12 or digits[:3] != "998" or digits[3:5] not in ALLOWED_PHONE_PREFIXES:
        raise HTTPException(status_code=400, detail="Telefon +998 bilan va ruxsat etilgan operator kodi bilan kiritilishi kerak")
    # Telefon raqami avval ro‘yxatdan o‘tgan bo‘lsa, mavjud mijozni qaytaramiz.
    incoming_phone = digits
    existing_customers = db.scalars(select(models.Customer).order_by(models.Customer.id.desc())).all()
    for saved_customer in existing_customers:
        saved_phone = "".join(ch for ch in (saved_customer.phone or "") if ch.isdigit())
        if saved_phone == incoming_phone and len(incoming_phone) >= 7:
            return saved_customer

    if data.passport_number:
        exists = db.scalar(
            select(models.Customer).where(
                models.Customer.passport_number
                == data.passport_number
            )
        )

        if exists:
            raise HTTPException(
                status_code=409,
                detail="Pasport raqami mavjud",
            )

    if data.pinfl:
        exists = db.scalar(
            select(models.Customer).where(
                models.Customer.pinfl == data.pinfl
            )
        )

        if exists:
            raise HTTPException(
                status_code=409,
                detail="PINFL mavjud",
            )

    customer = models.Customer(
        **data.model_dump(),
        created_by=user.id,
    )

    db.add(customer)
    db.flush()

    add_audit(
        db,
        user.id,
        "customer_created",
        f"Mijoz ID: {customer.id}",
    )

    db.commit()
    db.refresh(customer)

    return customer


# Mijozlar ro'yxati
@app.get("/customers", response_model=list[schemas.CustomerOut])
def list_customers(
    phone: str | None = None,
    db: Session = Depends(get_db),
    user=Depends(require_roles("operator", "manager", "admin")),
):
    # Ro‘yxat hech qachon ommaviy ko‘rsatilmaydi; faqat telefon bo‘yicha qidiruv.
    if not phone or len("".join(ch for ch in phone if ch.isdigit())) < 7:
        return []
    needle = "".join(ch for ch in phone if ch.isdigit())
    rows = db.scalars(select(models.Customer).order_by(models.Customer.id.desc())).all()
    return [
        customer for customer in rows
        if needle in "".join(ch for ch in (customer.phone or "") if ch.isdigit())
    ][:20]


# Ariza yaratish
@app.post("/applications", response_model=schemas.ApplicationOut)
def create_application(
    data: schemas.ApplicationCreate,
    db: Session = Depends(get_db),
    user=Depends(require_roles("operator", "manager", "admin")),
):
    customer = db.get(models.Customer, data.customer_id)

    if not customer:
        raise HTTPException(
            status_code=404,
            detail="Mijoz topilmadi",
        )

    application = models.Application(
        **data.model_dump(),
        created_by=user.id,
        status="pending",
    )

    db.add(application)
    db.flush()

    add_audit(
        db,
        user.id,
        "application_created",
        f"Ariza ID: {application.id}",
    )

    db.commit()
    db.refresh(application)

    return application


# Arizalar ro'yxati
@app.get("/applications", response_model=list[schemas.ApplicationOut])
def list_applications(
    db: Session = Depends(get_db),
    user=Depends(require_roles("operator", "manager", "admin")),
):
    return db.scalars(
        select(models.Application).order_by(
            models.Application.id.desc()
        )
    ).all()


# Arizani menejer yoki administrator ko'rib chiqadi
@app.patch(
    "/applications/{application_id}/review",
    response_model=schemas.ApplicationOut,
)
def review_application(
    application_id: int,
    data: schemas.ApplicationReview,
    db: Session = Depends(get_db),
    manager=Depends(require_roles("manager", "admin")),
):
    application = db.get(
        models.Application,
        application_id,
    )

    if not application:
        raise HTTPException(
            status_code=404,
            detail="Ariza topilmadi",
        )

    if application.status != "pending":
        raise HTTPException(
            status_code=409,
            detail="Ariza avval ko'rib chiqilgan",
        )

    application.status = data.status
    application.reviewed_by = manager.id
    application.reviewed_at = datetime.now(timezone.utc)

    add_audit(
        db,
        manager.id,
        "application_reviewed",
        (
            f"Ariza ID: {application.id}; "
            f"holati: {data.status}; "
            f"izoh: {data.comment or ''}"
        ),
    )

    db.commit()
    db.refresh(application)

    return application


# Audit tarixi
@app.get("/audit")
def list_audit(
    db: Session = Depends(get_db),
    admin=Depends(require_roles("admin")),
):
    logs = db.scalars(
        select(models.AuditLog).order_by(
            models.AuditLog.id.desc()
        )
    ).all()

    return [
        {
            "id": log.id,
            "user_id": log.user_id,
            "action": log.action,
            "details": log.details,
            "created_at": log.created_at,
        }
        for log in logs
    ]


# Shartnoma so'rovini yuborish
@app.post("/contracts")
def create_contract(data: schemas.ContractCreate, db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    customer = db.get(models.Customer, data.customer_id)
    if not customer:
        raise HTTPException(status_code=404, detail="Mijoz topilmadi")
    validate_customer_identity(customer)
    finance = db.get(models.FinanceApplication, data.finance_application_id)
    if not finance or finance.customer_id != customer.id:
        raise HTTPException(status_code=404, detail="Mijozga tegishli moliyalashtirish arizasi topilmadi")
    existing = db.scalar(select(models.Contract).where(models.Contract.finance_application_id == finance.id).order_by(models.Contract.id.asc()).limit(1))
    if existing:
        return {"id": existing.id, "contract_code": existing.contract_code, "customer_id": customer.id, "customer_name": customer.full_name, "status": existing.status, "amount": existing.amount, "supplier": existing.supplier, "finance_application_id": existing.finance_application_id, "created_at": existing.created_at, "already_exists": True}
    products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == finance.id)).all()
    if not products:
        raise HTTPException(status_code=400, detail="Shartnoma uchun tovar kiritilmagan")
    supplier_values = [p.supplier.strip() if p.supplier else "" for p in products]
    if any(not name for name in supplier_values):
        raise HTTPException(status_code=400, detail="Har bir mahsulot uchun ta'minotchini tanlang")
    supplier_names = set(supplier_values)
    if len(supplier_names) != 1 or data.supplier.strip() not in supplier_names:
        raise HTTPException(status_code=400, detail="Barcha mahsulotlar bitta ta'minotchiga tegishli bo'lishi kerak")
    registered_supplier = db.scalar(
        select(models.Supplier.id).where(
            models.Supplier.name == data.supplier.strip(),
            models.Supplier.is_active == True,
        )
    )
    if not registered_supplier:
        raise HTTPException(status_code=409, detail="Tanlangan ta'minotchi administrator ro'yxatida faol emas")
    products_total = round(sum(float(p.unit_price) * int(p.quantity) for p in products))
    if products_total != round(float(finance.base_amount)):
        raise HTTPException(status_code=409, detail="Ariza summasi mahsulotlar narxi va miqdori yig'indisiga mos emas")
    if not data.device_consent:
        raise HTTPException(status_code=400, detail="Qurilmani ro‘yxatdan o‘tkazish uchun mijoz roziligi talab qilinadi")
    contract = models.Contract(contract_code="1000" + f"{secrets.randbelow(1000000):06d}", customer_id=customer.id, finance_application_id=finance.id, amount=finance.base_amount, supplier=data.supplier.strip(), device_imei=data.device_imei, device_brand=data.device_brand.strip(), device_model=data.device_model.strip(), device_consent=data.device_consent, status="pending", created_by=user.id)
    db.add(contract)
    db.flush()
    add_audit(db, user.id, "contract_requested", f"Shartnoma kodi: {contract.contract_code}")
    db.commit()
    db.refresh(contract)
    return {"id": contract.id, "contract_code": contract.contract_code, "customer_id": customer.id, "customer_name": customer.full_name, "status": contract.status, "amount": contract.amount, "supplier": contract.supplier, "finance_application_id": contract.finance_application_id, "created_at": contract.created_at}

@app.get("/contracts")
def list_contracts(contract_date: date | None = None, db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    query = select(models.Contract, models.Customer).join(models.Customer, models.Contract.customer_id == models.Customer.id)
    if contract_date is not None:
        tashkent = ZoneInfo("Asia/Tashkent")
        start_local = datetime.combine(contract_date, datetime.min.time(), tzinfo=tashkent)
        end_local = datetime.combine(date.fromordinal(contract_date.toordinal() + 1), datetime.min.time(), tzinfo=tashkent)
        start_utc = start_local.astimezone(timezone.utc).replace(tzinfo=None)
        end_utc = end_local.astimezone(timezone.utc).replace(tzinfo=None)
        query = query.where(models.Contract.created_at >= start_utc, models.Contract.created_at < end_utc)
    rows = db.execute(query.order_by(models.Contract.id.desc())).all()
    result = []
    for contract, customer in rows:
        finance = db.get(models.FinanceApplication, contract.finance_application_id) if contract.finance_application_id else None
        result.append({
            "id": contract.id,
            "contract_code": contract.contract_code,
            "customer_id": contract.customer_id,
            "customer_name": customer.full_name,
            "status": contract.status,
            "amount": contract.amount,
            "supplier": contract.supplier,
            "finance_application_id": contract.finance_application_id,
            "finance_status": finance.status if finance else None,
            "created_at": contract.created_at,
            "reviewed_by": contract.reviewed_by,
            "reviewed_at": contract.reviewed_at,
            "signature_data": contract.signature_data,
            "products": ([{"name": p.name, "category": p.category, "supplier": p.supplier, "unit_price": p.unit_price, "quantity": p.quantity, "line_total": p.unit_price * p.quantity} for p in db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == finance.id)).all()] if finance else []),
            "total_amount": finance.total_amount if finance else contract.amount,
        })
    return result


@app.patch("/contracts/{contract_id}/review")
def review_contract(contract_id: int, data: schemas.RecordReview, db: Session = Depends(get_db), manager=Depends(require_roles("manager", "admin"))):
    contract = db.get(models.Contract, contract_id)
    if not contract:
        raise HTTPException(status_code=404, detail="Shartnoma topilmadi")
    if contract.status != "pending":
        raise HTTPException(status_code=409, detail="Shartnoma avval ko'rib chiqilgan")
    if contract.finance_application_id:
        finance = db.get(models.FinanceApplication, contract.finance_application_id)
        if not finance:
            raise HTTPException(status_code=409, detail="Shartnomaga bog‘langan moliyalashtirish arizasi topilmadi")
        # Shartnomani faqat moliyalashtirish arizasi tasdiqlangandan keyin
        # tasdiqlash mumkin. Rad etish esa har qanday ariza holatida mumkin.
        if data.status == "approved" and finance.status != "approved":
            if finance.status == "rejected":
                raise HTTPException(status_code=409, detail="Moliyalashtirish arizasi rad etilgan. Shartnomani tasdiqlab bo‘lmaydi.")
            raise HTTPException(status_code=409, detail="Avval moliyalashtirish arizasini tasdiqlash kerak")
    if data.status == "approved":
        customer = db.get(models.Customer, contract.customer_id)
        validate_customer_identity(customer)
    contract.status = data.status
    contract.signature_data = data.signature_data
    contract.reviewed_by = manager.id
    contract.reviewed_at = datetime.now(timezone.utc)
    # Shartnoma tasdiqlanishi bilan chiqimni avtomatik yaratamiz.
    if data.status == "approved":
        existing_stock = db.scalar(select(models.StockOut.id).where(models.StockOut.contract_id == contract.id).limit(1))
        if not existing_stock:
            stock = models.StockOut(contract_id=contract.id, amount=contract.amount or 0, status="pending", created_by=manager.id)
            db.add(stock)
            db.flush()
            add_audit(db, manager.id, "stock_out_auto_created", f"Shartnoma {contract.contract_code}; chiqim avtomatik yaratildi")
    add_audit(db, manager.id, "contract_reviewed", f"Kod: {contract.contract_code}; status: {data.status}; izoh: {data.comment or ''}")
    db.commit()
    mdm_synced = False
    if data.status == "approved":
        db.refresh(contract)
        customer = db.get(models.Customer, contract.customer_id)
        if customer:
            mdm_synced = sync_contract_device(contract, customer)
            db.commit()
    return {"id": contract.id, "status": contract.status, "stock_out_created": data.status == "approved", "mdm_sync_status": contract.mdm_sync_status, "mdm_synced": mdm_synced}


@app.post("/contracts/{contract_id}/mdm-retry")
def retry_contract_mdm(contract_id: int, db: Session = Depends(get_db), manager=Depends(require_roles("manager", "admin"))):
    contract = db.get(models.Contract, contract_id)
    if not contract: raise HTTPException(status_code=404, detail="Shartnoma topilmadi")
    if contract.status != "approved": raise HTTPException(status_code=409, detail="Faqat tasdiqlangan shartnoma MDMga yuboriladi")
    customer = db.get(models.Customer, contract.customer_id)
    ok = sync_contract_device(contract, customer)
    db.commit()
    return {"id": contract.id, "mdm_sync_status": contract.mdm_sync_status, "mdm_synced": ok, "error": contract.mdm_sync_error}


# Chiqim tovarlar
@app.post("/stock-outs")
def create_stock_out(data: schemas.StockOutCreate, db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    contract = db.scalar(select(models.Contract).where(models.Contract.contract_code == data.contract_code))
    if not contract:
        raise HTTPException(status_code=404, detail="Shartnoma kodi topilmadi")
    if contract.status != "approved":
        raise HTTPException(status_code=409, detail="Chiqim uchun shartnoma avval tasdiqlangan bo'lishi kerak")
    existing = db.scalar(select(models.StockOut).where(models.StockOut.contract_id == contract.id).order_by(models.StockOut.id.asc()).limit(1))
    if existing:
        customer = db.get(models.Customer, contract.customer_id)
        return {"id": existing.id, "contract_id": contract.id, "contract_code": contract.contract_code, "customer_name": customer.full_name if customer else "", "amount": existing.amount, "status": existing.status, "created_at": existing.created_at, "signature_data": existing.signature_data, "already_exists": True}
    if contract.amount is None or round(data.amount, 2) != round(contract.amount, 2):
        raise HTTPException(status_code=400, detail="Chiqim summasi shartnomadagi tovarlar boshlang‘ich summasiga teng bo‘lishi shart")
    if contract.finance_application_id:
        products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == contract.finance_application_id)).all()
        product_total = round(sum(float(p.unit_price) * int(p.quantity) for p in products), 2)
        supplier_values = [p.supplier.strip() if p.supplier else ' ' for p in products]
        if not products or product_total != round(contract.amount, 2):
            raise HTTPException(status_code=409, detail="Chiqim summasi mahsulotlar boshlang‘ich narxlari yig‘indisiga mos emas")
        if any(not name.strip() for name in supplier_values) or {name.strip() for name in supplier_values} != {(contract.supplier or "").strip()}:
            raise HTTPException(status_code=409, detail="Mahsulot ta'minotchisi shartnoma bilan mos emas")
    item = models.StockOut(contract_id=contract.id, amount=contract.amount, status="pending", created_by=user.id)
    db.add(item)
    db.flush()
    add_audit(db, user.id, "stock_out_created", f"Shartnoma: {contract.contract_code}; summa: {data.amount}")
    db.commit()
    db.refresh(item)
    customer = db.get(models.Customer, contract.customer_id)
    return {"id": item.id, "contract_id": contract.id, "contract_code": contract.contract_code, "customer_name": customer.full_name if customer else "", "amount": item.amount, "status": item.status, "created_at": item.created_at, "signature_data": item.signature_data}

@app.get("/stock-outs")
def list_stock_outs(db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    rows = db.execute(select(models.StockOut, models.Contract, models.Customer).join(models.Contract, models.StockOut.contract_id == models.Contract.id).join(models.Customer, models.Contract.customer_id == models.Customer.id).order_by(models.StockOut.id.desc())).all()
    result = []
    for item, contract, customer in rows:
        finance = db.get(models.FinanceApplication, contract.finance_application_id) if contract.finance_application_id else None
        products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == finance.id)).all() if finance else []
        result.append({"id": item.id, "contract_id": contract.id, "contract_code": contract.contract_code, "customer_name": customer.full_name, "amount": item.amount, "status": item.status, "created_at": item.created_at, "supplier": contract.supplier, "products": [{"name": p.name, "category": p.category, "supplier": p.supplier, "unit_price": p.unit_price, "quantity": p.quantity, "line_total": p.unit_price * p.quantity} for p in products]})
    return result


@app.patch("/stock-outs/{item_id}/review")
def review_stock_out(item_id: int, data: schemas.RecordReview, db: Session = Depends(get_db), manager=Depends(require_roles("manager", "admin"))):
    item = db.get(models.StockOut, item_id)
    if not item:
        raise HTTPException(status_code=404, detail="Chiqim yozuvi topilmadi")
    if item.status != "pending":
        raise HTTPException(status_code=409, detail="Chiqim avval ko'rib chiqilgan")
    contract = db.get(models.Contract, item.contract_id)
    if data.status == "approved" and contract and contract.finance_application_id:
        products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == contract.finance_application_id)).all()
        product_total = round(sum(float(p.unit_price) * int(p.quantity) for p in products), 2)
        supplier_values = [p.supplier.strip() if p.supplier else ' ' for p in products]
        if not products or product_total != round(item.amount, 2):
            raise HTTPException(status_code=409, detail="Chiqim summasi mahsulotlar tannarxi bilan mos emas")
        if any(not name.strip() for name in supplier_values) or {name.strip() for name in supplier_values} != {(contract.supplier or "").strip()}:
            raise HTTPException(status_code=409, detail="Chiqim ta'minotchisi mahsulotlar bilan mos emas")
    item.status = data.status
    item.signature_data = data.signature_data
    item.reviewed_by = manager.id
    item.reviewed_at = datetime.now(timezone.utc)

    # Chiqim tasdiqlangach, shu shartnoma uchun fakturani avtomatik yaratamiz.
    # Takroriy tasdiqlash yoki mavjud faktura dublikat yozuv chiqarmaydi.
    if data.status == "approved":
        existing_invoice = db.scalar(
            select(models.Invoice.id)
            .where(models.Invoice.contract_id == item.contract_id)
            .limit(1)
        )
        if not existing_invoice:
            contract = db.get(models.Contract, item.contract_id)
            if contract and contract.supplier and contract.amount is not None:
                invoice = models.Invoice(
                    contract_id=contract.id,
                    supplier=contract.supplier,
                    amount=contract.amount,
                    status="pending",
                    created_by=manager.id,
                )
                db.add(invoice)
                db.flush()
                add_audit(
                    db,
                    manager.id,
                    "invoice_auto_created",
                    f"Faktura avtomatik yaratildi: {contract.contract_code}; summa: {contract.amount}",
                )

    add_audit(db, manager.id, "stock_out_reviewed", f"Chiqim ID: {item.id}; status: {data.status}; izoh: {data.comment or ''}")
    db.commit()
    return {"id": item.id, "status": item.status}


# Fakturalar
@app.post("/invoices")
def create_invoice(data: schemas.InvoiceCreate, db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    contract = db.scalar(select(models.Contract).where(models.Contract.contract_code == data.contract_code))
    if not contract:
        raise HTTPException(status_code=404, detail="Shartnoma kodi topilmadi")
    if contract.status != "approved":
        raise HTTPException(status_code=409, detail="Faktura uchun shartnoma avval tasdiqlangan bo'lishi kerak")
    existing = db.scalar(select(models.Invoice).where(models.Invoice.contract_id == contract.id).order_by(models.Invoice.id.asc()).limit(1))
    if existing:
        if round(existing.amount, 2) != round(data.amount, 2) or existing.supplier.strip() != data.supplier.strip():
            raise HTTPException(status_code=409, detail="Bu shartnoma uchun faktura mavjud, lekin yuborilgan ma'lumotlar mos emas")
        return {"id": existing.id, "supplier": existing.supplier, "contract_id": contract.id, "contract_code": contract.contract_code, "amount": existing.amount, "status": existing.status, "created_at": existing.created_at, "signature_data": existing.signature_data, "already_exists": True}
    approved_stock_out = db.scalar(select(models.StockOut.id).where(models.StockOut.contract_id == contract.id, models.StockOut.status == "approved").limit(1))
    if not approved_stock_out:
        raise HTTPException(status_code=409, detail="Faktura yaratishdan oldin chiqim tasdiqlanishi kerak")
    if contract.amount is None or round(data.amount, 2) != round(contract.amount, 2) or data.supplier.strip() != (contract.supplier or ""):
        raise HTTPException(status_code=400, detail="Faktura summasi va ta'minotchi shartnoma bilan bir xil bo'lishi shart")
    if contract.finance_application_id:
        products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == contract.finance_application_id)).all()
        product_total = round(sum(float(p.unit_price) * int(p.quantity) for p in products), 2)
        supplier_values = [p.supplier.strip() if p.supplier else ' ' for p in products]
        if not products or product_total != round(contract.amount, 2):
            raise HTTPException(status_code=409, detail="Faktura summasi mahsulotlar boshlang‘ich narxlari yig‘indisiga mos emas")
        if any(not name.strip() for name in supplier_values) or {name.strip() for name in supplier_values} != {(contract.supplier or "").strip()}:
            raise HTTPException(status_code=409, detail="Faktura ta'minotchisi mahsulotlar bilan mos emas")
    invoice = models.Invoice(contract_id=contract.id, supplier=contract.supplier, amount=contract.amount, status="pending", created_by=user.id)
    db.add(invoice)
    db.flush()
    add_audit(db, user.id, "invoice_created", f"Ta'minotchi: {invoice.supplier}; shartnoma: {contract.contract_code}; summa: {invoice.amount}")
    db.commit()
    db.refresh(invoice)
    return {"id": invoice.id, "supplier": invoice.supplier, "contract_id": contract.id, "contract_code": contract.contract_code, "amount": invoice.amount, "status": invoice.status, "created_at": invoice.created_at, "signature_data": invoice.signature_data}

@app.get("/invoices")
def list_invoices(db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    rows = db.execute(select(models.Invoice, models.Contract).join(models.Contract, models.Invoice.contract_id == models.Contract.id).order_by(models.Invoice.id.desc())).all()
    result = []
    for invoice, contract in rows:
        finance = db.get(models.FinanceApplication, contract.finance_application_id) if contract.finance_application_id else None
        customer = db.get(models.Customer, contract.customer_id)
        products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == finance.id)).all() if finance else []
        result.append({"id": invoice.id, "supplier": invoice.supplier, "contract_id": contract.id, "contract_code": contract.contract_code, "customer_name": customer.full_name if customer else "", "amount": invoice.amount, "status": invoice.status, "created_at": invoice.created_at, "products": [{"name": p.name, "category": p.category, "supplier": p.supplier, "unit_price": p.unit_price, "quantity": p.quantity, "line_total": p.unit_price * p.quantity} for p in products]})
    return result


@app.patch("/invoices/{invoice_id}/review")
def review_invoice(invoice_id: int, data: schemas.RecordReview, db: Session = Depends(get_db), manager=Depends(require_roles("manager", "admin"))):
    invoice = db.get(models.Invoice, invoice_id)
    if not invoice:
        raise HTTPException(status_code=404, detail="Faktura topilmadi")
    if invoice.status != "pending":
        raise HTTPException(status_code=409, detail="Faktura avval ko'rib chiqilgan")
    invoice.status = data.status
    invoice.signature_data = data.signature_data
    invoice.reviewed_by = manager.id
    invoice.reviewed_at = datetime.now(timezone.utc)
    add_audit(db, manager.id, "invoice_reviewed", f"Faktura ID: {invoice.id}; status: {data.status}; izoh: {data.comment or ''}")
    db.commit()
    return {"id": invoice.id, "status": invoice.status}



# Moliyalashtirish arizalari: mustaqil jadvallar, mahsulotlar, kafillar va to'lov grafigi
def finance_application_payload(db, application):
    customer = db.get(models.Customer, application.customer_id)
    products = db.scalars(select(models.FinanceProduct).where(models.FinanceProduct.application_id == application.id)).all()
    guarantors = db.scalars(select(models.FinanceGuarantor).where(models.FinanceGuarantor.application_id == application.id)).all()
    installments = db.scalars(select(models.FinanceInstallment).where(models.FinanceInstallment.application_id == application.id).order_by(models.FinanceInstallment.installment_no)).all()
    return {
        "id": application.id,
        "customer_id": application.customer_id,
        "customer_name": customer.full_name if customer else "",
        "term_months": application.term_months,
        "payment_day": application.payment_day,
        "signature_saved": bool(application.signature_data),
        "income_type": application.income_type,
        "credit_limit": {"informal": 4000000, "budget": 25000000, "formal": 15000000, "pensioner": 10000000}.get(application.income_type, 4000000),
        "markup_percent": application.markup_percent,
        "extra_percent": application.extra_percent,
        "base_amount": application.base_amount,
        "total_amount": application.total_amount,
        "monthly_payment": application.monthly_payment,
        "first_payment_date": application.first_payment_date.date().isoformat(),
        "status": application.status,
        "created_at": application.created_at,
        "products": [{"id": p.id, "name": p.name, "category": p.category, "supplier": p.supplier, "unit_price": p.unit_price, "quantity": p.quantity, "line_total": p.unit_price * p.quantity} for p in products],
        "guarantors": [{"id": g.id, "full_name": g.full_name, "phone": g.phone, "passport_number": g.passport_number} for g in guarantors],
        "schedule": [{"number": s.installment_no, "due_date": s.due_date.date().isoformat(), "amount": s.amount, "status": s.status} for s in installments],
    }


@app.post("/finance-applications")
def create_finance_application(data: schemas.FinanceApplicationCreate, db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    customer = db.get(models.Customer, data.customer_id)
    if not customer:
        raise HTTPException(status_code=404, detail="Mijoz topilmadi")
    validate_customer_identity(customer)
    if data.term_months not in (3, 6, 12):
        raise HTTPException(status_code=400, detail="Faqat 3, 6 yoki 12 oylik muddat mavjud")
    if data.income_type != customer.income_type:
        raise HTTPException(status_code=400, detail="Daromad kategoriyasi mijoz anketasidagi tanlov bilan mos bo‘lishi kerak")

    base_amount = round(sum(float(p.unit_price) * p.quantity for p in data.products))
    credit_limits = {"informal": 4_000_000, "budget": 25_000_000, "formal": 15_000_000, "pensioner": 10_000_000}
    credit_limit = credit_limits[data.income_type]
    if data.term_months == 3:
        markup_percent = 26.0
    elif data.term_months == 6:
        markup_percent = 35.0
    elif data.term_months == 12:
        markup_percent = 50.0 if data.income_type == "informal" else 42.0
    else:
        raise HTTPException(status_code=400, detail="Hozircha faqat 3, 6 yoki 12 oylik muddat mavjud")
    if base_amount <= 0 or base_amount > credit_limit:
        raise HTTPException(status_code=400, detail=f"Mijoz limiti: {credit_limit:,} so'm. Tovar summasini tekshiring")
    total_amount = round(base_amount * (1 + markup_percent / 100))
    if total_amount <= 0:
        raise HTTPException(status_code=400, detail="Tovar summasini tekshiring")

    today = datetime.now(timezone.utc).date()
    if today.month == 12:
        first_due = today.replace(year=today.year + 1, month=1, day=1)
    else:
        first_due = today.replace(month=today.month + 1, day=1)

    app_row = models.FinanceApplication(
        customer_id=customer.id,
        term_months=data.term_months,
        payment_day=data.payment_day,
        income_type=data.income_type,
        markup_percent=markup_percent,
        extra_percent=0.0,
        base_amount=base_amount,
        total_amount=total_amount,
        monthly_payment=round(total_amount / data.term_months, 2),
        first_payment_date=datetime.combine(first_due, datetime.min.time()),
        status="pending",
        created_by=user.id,
    )
    db.add(app_row)
    db.flush()

    for product in data.products:
        db.add(models.FinanceProduct(
            application_id=app_row.id,
            name=product.name,
            category=product.category,
            supplier=product.supplier,
            unit_price=product.unit_price,
            quantity=product.quantity,
        ))

    for guarantor in data.guarantors:
        db.add(models.FinanceGuarantor(
            application_id=app_row.id,
            full_name=guarantor.full_name,
            phone=guarantor.phone,
            passport_number=guarantor.passport_number,
        ))

    # To'lovlardagi qoldiq birinchi oylarga taqsimlanadi, jami aniq teng bo'ladi.
    base_installment = total_amount // data.term_months
    remainder = total_amount % data.term_months
    for index in range(data.term_months):
        due_year = first_due.year + (first_due.month - 1 + index) // 12
        due_month = (first_due.month - 1 + index) % 12 + 1
        due_date = first_due.replace(year=due_year, month=due_month, day=data.payment_day)
        amount = base_installment + (1 if index < remainder else 0)
        db.add(models.FinanceInstallment(
            application_id=app_row.id,
            installment_no=index + 1,
            due_date=datetime.combine(due_date, datetime.min.time()),
            amount=amount,
            status="unpaid",
        ))

    add_audit(db, user.id, "finance_application_created", f"Ariza ID: {app_row.id}; mijoz: {customer.full_name}; daromad turi: {data.income_type}; limit: {credit_limit}; ustama: {markup_percent}%; jami: {total_amount}; muddat: {data.term_months} oy")
    db.commit()
    db.refresh(app_row)
    return finance_application_payload(db, app_row)


@app.get("/finance-applications")
def list_finance_applications(db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    rows = db.scalars(select(models.FinanceApplication).order_by(models.FinanceApplication.id.desc())).all()
    return [finance_application_payload(db, row) for row in rows]


@app.get("/finance-applications/{application_id}")
def get_finance_application(application_id: int, db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    row = db.get(models.FinanceApplication, application_id)
    if not row:
        raise HTTPException(status_code=404, detail="Moliyalashtirish arizasi topilmadi")
    return finance_application_payload(db, row)


@app.patch("/finance-applications/{application_id}/review")
def review_finance_application(application_id: int, data: schemas.FinanceApplicationReview, db: Session = Depends(get_db), manager=Depends(require_roles("manager", "admin"))):
    row = db.get(models.FinanceApplication, application_id)
    if not row:
        raise HTTPException(status_code=404, detail="Moliyalashtirish arizasi topilmadi")
    if row.status != "pending":
        raise HTTPException(status_code=409, detail="Ariza avval ko'rib chiqilgan")
    row.status = data.status
    row.signature_data = data.signature_data
    row.reviewed_by = manager.id
    row.reviewed_at = datetime.now(timezone.utc)
    add_audit(db, manager.id, "finance_application_reviewed", f"Ariza ID: {row.id}; status: {data.status}; izoh: {data.comment or ''}")
    db.commit()
    db.refresh(row)
    return finance_application_payload(db, row)


# Ta'minotchilar: faqat administrator yaratadi va boshqaradi.
@app.get("/suppliers")
def list_suppliers(db: Session = Depends(get_db), user=Depends(require_roles("operator", "manager", "admin"))):
    rows = db.scalars(select(models.Supplier).where(models.Supplier.is_active == True).order_by(models.Supplier.name)).all()
    return [{"id": x.id, "name": x.name, "phone": x.phone, "address": x.address, "is_active": x.is_active} for x in rows]

@app.post("/suppliers")
def create_supplier(data: schemas.SupplierCreate, db: Session = Depends(get_db), admin=Depends(require_roles("admin"))):
    name = data.name.strip()
    if db.scalar(select(models.Supplier.id).where(models.Supplier.name == name)):
        raise HTTPException(status_code=409, detail="Bu ta'minotchi avval yaratilgan")
    row = models.Supplier(name=name, phone=data.phone.strip(), address=data.address.strip(), created_by=admin.id)
    db.add(row); db.commit(); db.refresh(row)
    add_audit(db, admin.id, "supplier_created", f"Ta'minotchi: {row.name}")
    db.commit()
    return {"id": row.id, "name": row.name, "phone": row.phone, "address": row.address, "is_active": row.is_active}

@app.patch("/suppliers/{supplier_id}")
def update_supplier(supplier_id: int, data: schemas.SupplierUpdate, db: Session = Depends(get_db), admin=Depends(require_roles("admin"))):
    row = db.get(models.Supplier, supplier_id)
    if not row: raise HTTPException(status_code=404, detail="Ta'minotchi topilmadi")
    for key, value in data.model_dump(exclude_unset=True).items():
        if isinstance(value, str): value = value.strip()
        setattr(row, key, value)
    db.commit(); db.refresh(row)
    return {"id": row.id, "name": row.name, "phone": row.phone, "address": row.address, "is_active": row.is_active}


# Tayyor mahsulot katalogi. Narx va miqdor shartnomachi tomonidan kiritiladi.
def _catalog_seed():
    catalog = []
    def add(category, brand, models_list, variants):
        for model_name in models_list:
            for variant in (variants or [""]):
                catalog.append({"id": len(catalog)+1, "category": category, "brand": brand, "name": f"{brand} {model_name} {variant}".strip(), "variant": variant})
    phones = {
      "Apple": ["iPhone 11","iPhone 12","iPhone 13","iPhone 14","iPhone 15","iPhone 16","iPhone 16e","iPhone 17","iPhone 17 Pro","iPhone 17 Pro Max"],
      "Samsung": ["Galaxy A05","Galaxy A06","Galaxy A15","Galaxy A16","Galaxy A25","Galaxy A26","Galaxy A35","Galaxy A36","Galaxy A55","Galaxy A56","Galaxy S23","Galaxy S24","Galaxy S25","Galaxy S25 Ultra"],
      "Xiaomi": ["Redmi 13C","Redmi 14C","Redmi Note 13","Redmi Note 14","Redmi Note 14 Pro","Xiaomi 13T","Xiaomi 14T","Xiaomi 15"],
      "POCO": ["C65","C75","M6","M7","X6","X7","X7 Pro","F6","F7"],
      "HONOR": ["X6b","X7c","X8c","X9c","200 Lite","200","400","Magic 7 Pro"],
      "TECNO": ["Spark 20","Spark 30","Spark 40","Camon 30","Camon 40","Pova 6","Pova 7"],
      "Infinix": ["Smart 8","Smart 9","Hot 40","Hot 50","Note 40","Note 50","GT 20 Pro"],
      "OPPO": ["A38","A58","A60","A78","Reno 11F","Reno 12F","Reno 13F"],
      "Vivo": ["Y18","Y28","Y29","V30 Lite","V40 Lite","V50 Lite"],
      "Realme": ["C53","C61","C63","C75","12","13+","14 Pro"]
    }
    for brand, models_list in phones.items():
        add("Smartfonlar", brand, models_list, ["4/64 GB","4/128 GB","6/128 GB","8/128 GB","8/256 GB","12/256 GB","12/512 GB"])
    household = {
      "Artel": ["Muzlatgich","Kir yuvish mashinasi","Televizor","Konditsioner","Mikroto‘lqinli pech","Gaz plita","Changyutgich"],
      "Samsung": ["Muzlatgich","Kir yuvish mashinasi","Televizor","Konditsioner"],
      "LG": ["Muzlatgich","Kir yuvish mashinasi","Televizor","Konditsioner"],
      "Avalon": ["Muzlatgich","Kir yuvish mashinasi","Televizor","Konditsioner","Suv isitgich"],
      "Shivaki": ["Muzlatgich","Kir yuvish mashinasi","Televizor","Konditsioner"],
      "Midea": ["Konditsioner","Mikroto‘lqinli pech","Changyutgich","Suv isitgich"],
      "Beko": ["Muzlatgich","Kir yuvish mashinasi","Gaz plita","Idish yuvish mashinasi"],
      "Bosch": ["Kir yuvish mashinasi","Muzlatgich","Idish yuvish mashinasi","Changyutgich"]
    }
    for brand, models_list in household.items():
        add("Maishiy texnikalar", brand, models_list, [])
    construction = {
      "Knauf": ["Gipsokarton","Shpaklyovka","Gipsli suvoq","Profil"],
      "Ceresit": ["Kafel yelimi","Fasad yelimi","Gruntovka","Gidroizolyatsiya"],
      "Uzmetkombinat": ["Armatura","Metall list","Burchak profil","Shveller"],
      "Akfa": ["Plastik quvur","Deraza profili","Eshik profili"],
      "Poliplast": ["Sement","Quruq qorishma","Qum-shag‘al aralashmasi"],
      "Mahalliy": ["Sement","G‘isht","Gazoblok","Shlakoblok","Tom yopish profnastil","Shifer","OSB plita","Fanera","Mineral paxta","Penoplast","Keramik plitka","Laminat","Linoleum","Bo‘yoq","Emulsiya","Yog‘och brus","Taxta","Mix","Samorez","Elektr kabel"]
    }
    for brand, models_list in construction.items():
        add("Qurilish mahsulotlari", brand, models_list, [])
    tools = {
      "Bosch": ["Perforator","Drel","Bolgarka","Lobzik","Diskli arra","Shurupovyort","Payvandlash apparati"],
      "Makita": ["Perforator","Drel","Bolgarka","Lobzik","Diskli arra","Shurupovyort"],
      "DeWalt": ["Perforator","Drel","Bolgarka","Diskli arra","Shurupovyort"],
      "Ingco": ["Perforator","Drel","Bolgarka","Lobzik","Shurupovyort","Generator","Kompressor"],
      "Total": ["Perforator","Drel","Bolgarka","Lobzik","Shurupovyort","Generator","Kompressor"],
      "Sturm": ["Perforator","Drel","Bolgarka","Payvandlash apparati"],
      "Resanta": ["Payvandlash apparati","Stabilizator","Generator"],
      "Mahalliy": ["Beton aralashtirgich","Suv nasosi","Havo kompressori","Generator","Narvon","Iskala","Beton vibrator","Plitka kesgich","Lazerli nivelir","Elektr uzaytirgich","Qo‘l aravasi","Silliqlash mashinasi"]
    }
    for brand, models_list in tools.items():
        add("Qurilish uskunalari", brand, models_list, [])
    return catalog

PRODUCT_CATALOG = _catalog_seed()

@app.get("/catalog")
def get_product_catalog(category: str | None = None, q: str | None = None, user=Depends(require_roles("operator", "manager", "admin"))):
    rows = PRODUCT_CATALOG
    if category:
        rows = [x for x in rows if x["category"] == category]
    if q:
        needle = q.strip().casefold()
        rows = [x for x in rows if needle in x["name"].casefold() or needle in x["brand"].casefold()]
    return {"categories": ["Smartfonlar", "Maishiy texnikalar", "Qurilish mahsulotlari", "Qurilish uskunalari"], "total": len(rows), "items": rows[:2000]}
