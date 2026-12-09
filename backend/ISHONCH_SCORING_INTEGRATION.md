# ISHONCH SMART SCORING — integration note

Branch: feature/ishonch-smart-scoring-foundation

## Files added
- backend/ishonch_scoring/engine.py — isolated SQLAlchemy models, FastAPI routes, consent gate and provisional explainable rule calculator.
- backend/ishonch_scoring/__init__.py — package exports.
- backend/ishonch_scoring/README.md — setup, limitations and integration instructions.

## Repository discovery
The repository root README only describes the CRM. The known backend dependency file is backend/requirements.txt. The current FastAPI application entry point and authentication/role model were not identified from the available repository files. This change is intentionally additive and does not modify existing startup, database, authentication, deployment or production configuration.

## Do not deploy to production yet
The router must be mounted by the existing application and protected by its real authentication and authorization middleware. Database tables need reviewed migrations. The current score is a demonstration rule set and every application remains in manual review. External credit data is not connected.
