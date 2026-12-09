# ISHONCH SMART SCORING — backend foundation

This is an isolated first implementation for the existing NEXUS-CRM-PRO12 backend.

## Included
- SQLAlchemy 2.x tables for consent, applications, explainable factors and audit events.
- FastAPI router under /scoring.
- Explicit consent gate before a scoring application can be created.
- Transparent demonstration rules only (rules-0.1.0); every result remains MANUAL_REVIEW.
- Human-review decision endpoint with reason and audit record.
- External provider status explicitly reports NOT_CONFIGURED.

## Critical limitations
This is not a production-ready credit model, legal compliance certification, identity verification service, fraud model or external bureau integration. The sample score uses operator-provided inputs and must not be used to approve or decline real customers. Do not send passport numbers, national identifiers, face images or other sensitive identifiers to these endpoints. customer_ref must be an internal CRM identifier.

Before deployment, the host application must enforce authentication, role-based authorization, rate limits, encryption, retention/deletion rules and access logging. Only designated reviewers may record a final decision. This module does not yet know the existing CRM user/role model.

## Dependencies
The existing backend/requirements.txt already includes FastAPI, SQLAlchemy, Pydantic Settings and PostgreSQL drivers.

## Local integration
In the existing FastAPI application, mount the router:

    from ishonch_scoring import router as scoring_router
    app.include_router(scoring_router)

Set SCORING_DATABASE_URL to a dedicated PostgreSQL database/schema connection. For local-only development, the module defaults to SQLite file ishonch_scoring_dev.db.

Initialize tables explicitly for local development:

    from ishonch_scoring import init_scoring_db
    init_scoring_db()

Do not use create_all as the production migration strategy. Production requires reviewed, versioned Alembic migrations and a backup/rollback plan. Do not point this module at a live CRM database until the current application structure and migration plan have been reviewed.

## API
- POST /scoring/consent — record consent evidence and scope.
- POST /scoring/apply — create provisional score; requires granted, unexpired consent.
- GET /scoring/result/{application_id} — retrieve score and factor explanations.
- POST /scoring/decision/{application_id} — record an authorized human review decision.
- GET /scoring/external-check/status — reports whether an external provider is configured (currently false).

## Next tasks
1. Inspect and integrate with the existing FastAPI app and authentication/role model.
2. Add Alembic migrations after reviewing the live database schema and backup plan.
3. Obtain written authorization and provider API specification before implementing a real credit bureau adapter.
4. Replace demonstration rules only after legal/policy approval, historical data validation, fairness testing and model governance.
5. Add automated tests, idempotency, provider error handling, key management, retention and monitoring.
