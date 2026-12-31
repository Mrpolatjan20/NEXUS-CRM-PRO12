# Collaborator 2 FLEF integration plan

No supported API/SDK for Collaborator 2 FLEF has been verified yet. Do not reverse-engineer private traffic, extract tokens, patch the APK, or bypass app protections.

To implement an official integration, obtain from the app owner/vendor:
- API/SDK documentation and sandbox;
- written permission and client credentials;
- allowed data fields and processing purposes;
- authentication, rate limits, webhook/event specification.

Proposed minimal data exchange (only if approved):
- Collaborator to NEXUS: sale/contract reference, customer reference, IMEI, brand/model, sale timestamp.
- NEXUS to Collaborator: NEXUS device record ID and enrollment status.
- Optional: payment-warning status for display in Collaborator, if its API supports it.

Do not send passport or biometric data unless necessary, legally grounded, and specifically covered by privacy requirements.