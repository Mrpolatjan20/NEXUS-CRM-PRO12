# NEXUS MDM

Standalone device-finance management module, maintained separately from the existing CRM under the `nexus-mdm` branch.

## Scope (v0.2 foundation)
- FastAPI backend, SQLite for local development and PostgreSQL-ready configuration.
- IMEI-based device registration and contract association.
- Payment schedule records and overdue alerts (warning-only).
- Customer consent record required before device enrollment is registered.
- Integration adapter boundary reserved for Collaborator 2 FLEF; no private API is assumed.

## Run locally
```bash
cd mdm
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
uvicorn app.main:app --reload
```
Open `/docs` for API documentation.

## Not included / important
This is not a production MDM agent and does not make an ordinary APK uninstall-proof. IMEI is an identifier, not a remote-control credential. Any device lock or managed enrollment must use a supported, authorized OEM / Device Lock Controller path, with device/model compatibility and customer terms verified. Collaborator 2 FLEF integration remains pending its official API/SDK docs and authorization. The initial delinquency action is warnings only.

Before deployment, set strong secrets, configure PostgreSQL, TLS, backups, access control, audit logs, and Uzbekistan privacy/data-localization compliance.