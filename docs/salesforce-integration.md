# Salesforce CRM Integration Guide

This document describes the lightweight, production-grade Salesforce CRM integration for the **Rent2Live (RoomConnect)** backend.

---

## 1. Integration Architecture

The Salesforce integration synchronizes property viewing enquiries (`POST /api/tours`) from Rent2Live into Salesforce as **Lead** records without impacting the synchronous booking flow.

Key components:
- `SalesforceProperties` (`com.roomconnect.shared.config.SalesforceProperties`): Binds `salesforce.*` properties and validates mandatory settings only when `salesforce.enabled=true`.
- `SalesforceAuthService` (`com.roomconnect.services.SalesforceAuthService`): Obtains and caches OAuth 2.0 access tokens using the **Client Credentials Flow**, with automatic re-acquisition on expiry or HTTP `401`.
- `SalesforceLeadSyncService` (`com.roomconnect.services.SalesforceLeadSyncService`): Loads tour, visitor, profile, and listing entities, maps them to a Salesforce Lead payload, and performs an idempotent External ID upsert via `RestClient`.
- `SalesforceLeadSyncJob` (`com.roomconnect.worker.SalesforceLeadSyncJob`): JobRunr background job (`@Job(retries = 5)`) that executes synchronization asynchronously. Retries transient errors (`SalesforceTransientException`) and logs/stops on permanent errors (`SalesforcePermanentException`).
- `SalesforceTourEventListener` (`com.roomconnect.services.SalesforceTourEventListener`): Listens for `SiteVisitCreatedEvent` using `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` and enqueues the JobRunr job using `tourId` as a deterministic job ID.

---

## 2. Data Flow

```text
Visitor
  │
  ▼
POST /api/tours (SiteVisitController)
  │
  ▼
SiteVisitService.createVisit(...)
  ├─► Save SiteVisit in PostgreSQL
  └─► Publish SiteVisitCreatedEvent(tourId)
  │
  ▼  [Transaction Commits]
HTTP 201 Created returned immediately to Frontend
  │
  ▼  [AFTER_COMMIT]
SalesforceTourEventListener
  └─► JobScheduler.enqueue(tourId, () -> salesforceLeadSyncJob.syncLeadForTour(tourId))
  │
  ▼  [JobRunr Background Worker]
SalesforceLeadSyncJob.syncLeadForTour(tourId)
  └─► SalesforceLeadSyncService.syncTourLead(tourId)
        ├─► SalesforceAuthService.getToken()  ──► POST /services/oauth2/token (cached)
        └─► PATCH /services/data/{apiVersion}/sobjects/Lead/RoomConnect_User_ID__c/{visitorUuid}
```

If Salesforce is unavailable, returns an error, or is disabled, the tour booking in PostgreSQL is **never** rolled back or delayed.

---

## 3. Salesforce External Client App Creation

Use a Salesforce **External Client App** (recommended over legacy Connected Apps for new integrations):

1. Log in to **Salesforce Setup**.
2. In Quick Find, search for **External Client App Manager** (or **App Manager** → **New External Client App**).
3. Fill in the basic information:
   - **External Client App Name**: `Rent2Live Backend Sync`
   - **API Name**: `Rent2Live_Backend_Sync`
   - **Contact Email**: your engineering/ops email
4. Under **API (Enable OAuth Settings)**:
   - Check **Enable OAuth**.
   - **Callback URL**: `https://localhost/oauth/callback` (not used by Client Credentials flow, but required by the form).
   - **Selected OAuth Scopes**:
     - `Manage user data via APIs (api)`
   - Check **Enable Client Credentials Flow**.
5. Save the External Client App.

---

## 4. OAuth 2.0 Client Credentials Configuration

1. Open the created External Client App in **External Client App Manager**.
2. Under **Policies** → **OAuth Policies**:
   - Ensure **Enable Client Credentials Flow** is enabled.
   - Select the **Run As** user (your dedicated Salesforce Integration User).
3. Under **Settings** → **OAuth Settings** → **Consumer Key and Secret**:
   - Copy the **Consumer Key** → set as `SALESFORCE_CLIENT_ID`.
   - Copy the **Consumer Secret** → set as `SALESFORCE_CLIENT_SECRET`.
4. Set `SALESFORCE_LOGIN_URL`:
   - Production / Developer Edition: `https://login.salesforce.com` (or your My Domain URL `https://<your-domain>.my.salesforce.com`)
   - Sandbox: `https://test.salesforce.com`

---

## 5. Integration User Permissions

Assign a dedicated Salesforce Integration User (used as the **Run As** user) with minimal required permissions:
- **API Enabled** system permission.
- Object permissions on **Lead**:
  - **Read**, **Create**, **Edit**
- Field-Level Security (FLS) on **Lead**:
  - Visible and Editable for: `FirstName`, `LastName`, `Email`, `Phone`, `Company`, `LeadSource`, `Status`, `Description`, and `RoomConnect_User_ID__c`.

---

## 6. Creation of `RoomConnect_User_ID__c` Custom Field

To guarantee idempotent upserts (one Lead per Rent2Live visitor, no duplicates on retries or repeat tours):

1. In **Salesforce Setup**, go to **Object Manager** → **Lead** → **Fields & Relationships**.
2. Click **New**.
3. Choose **Text** and click **Next**.
4. Configure the field:
   - **Field Label**: `RoomConnect User ID`
   - **Length**: `36` (UUID length; `64` is also fine)
   - **Field Name**: `RoomConnect_User_ID` (API name becomes `RoomConnect_User_ID__c`)
   - **Unique**: Checked (`Do not allow duplicate values`, case-insensitive or case-sensitive)
   - **External ID**: Checked (`Set this field as the unique record identifier from an external system`)
5. Set Field-Level Security so the Integration User's profile/permission set has **Read** and **Edit** access.
6. Save the field.

---

## 7. Required Environment Variables

| Variable | Required When Enabled | Default | Description |
|---|---|---|---|
| `SALESFORCE_ENABLED` | Optional | `false` | Master switch (`true` / `false`) |
| `SALESFORCE_LOGIN_URL` | Yes | `https://login.salesforce.com` | Salesforce OAuth base URL |
| `SALESFORCE_CLIENT_ID` | Yes | *(empty)* | External Client App Consumer Key |
| `SALESFORCE_CLIENT_SECRET` | Yes | *(empty)* | External Client App Consumer Secret |
| `SALESFORCE_API_VERSION` | Yes | `v62.0` | Salesforce REST API version (`vXX.X`) |
| `SALESFORCE_EXTERNAL_ID_FIELD` | Yes | `RoomConnect_User_ID__c` | Custom External ID field API name on Lead |
| `SALESFORCE_LEAD_SOURCE` | Yes | `Web` | Picklist value for `Lead.LeadSource` |
| `SALESFORCE_LEAD_STATUS` | Yes | `New` | Picklist value for `Lead.Status` |
| `SALESFORCE_CONNECT_TIMEOUT` | Optional | `5s` | HTTP connect timeout |
| `SALESFORCE_READ_TIMEOUT` | Optional | `10s` | HTTP read timeout |

---

## 8. Salesforce Lead Field Mapping

Upsert endpoint:
`PATCH /services/data/{apiVersion}/sobjects/Lead/{externalIdField}/{visitorUuid}`

| Salesforce Lead Field | Rent2Live Source | Notes |
|---|---|---|
| `RoomConnect_User_ID__c` | `SiteVisit.visitorId` (UUID) | Passed in the PATCH URL as the External ID |
| `FirstName` | `VisitorProfile.fullName` | First word when multi-word; omitted if single-word or missing |
| `LastName` | `VisitorProfile.fullName` | Remaining words, or full single-word name, or `"RoomConnect Visitor"` |
| `Email` | `User.email` | Omitted if blank |
| `Phone` | `User.phone` | Omitted if blank |
| `Company` | Constant `"Rent2Live"` | Required by Salesforce |
| `LeadSource` | `salesforce.lead-source` | Configurable picklist value |
| `Status` | `salesforce.lead-status` | Configurable picklist value |
| `Description` | Tour + Listing details | Tour ID, Listing ID, Title, Address, Requested Time, Status, Notes |

Sensitive fields (`passwordHash`, OTPs, JWT tokens, private chat messages) are **never** sent to Salesforce.

---

## 9. How to Enable / Disable Integration

- **Disable (default)**: Set `SALESFORCE_ENABLED=false` (or omit it). The application starts normally without requiring Salesforce credentials, and no JobRunr sync jobs are scheduled.
- **Enable**: Ensure your privacy notice and user consent cover CRM data processing, configure all required `SALESFORCE_*` environment variables, and set `SALESFORCE_ENABLED=true`.

---

## 10. How to Test Locally

1. Run unit tests (all Salesforce HTTP calls are mocked with `MockRestServiceServer`):
   ```bash
   ./mvnw test -Dtest=SalesforcePropertiesTest,SalesforceAuthServiceTest,SalesforceLeadSyncServiceTest,SalesforceTourAndJobTest
   ```
2. To test against a real Salesforce Developer Org or Sandbox:
   ```bash
   export SALESFORCE_ENABLED=true
   export SALESFORCE_LOGIN_URL=https://login.salesforce.com
   export SALESFORCE_CLIENT_ID=<your-consumer-key>
   export SALESFORCE_CLIENT_SECRET=<your-consumer-secret>
   export SALESFORCE_API_VERSION=v62.0
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
   ```
3. Call `POST /api/tours` as an authenticated visitor and verify the Lead appears/updates in Salesforce under **Leads**.

---

## 11. Troubleshooting Common Salesforce API Errors

| HTTP Status | Likely Cause | Resolution |
|---|---|---|
| `400` on `/oauth2/token` | Invalid `client_id` / `client_secret` or Client Credentials Flow disabled | Verify Consumer Key/Secret and enable Client Credentials Flow + Run As user on the External Client App |
| `400` on `/sobjects/Lead/...` | Invalid `LeadSource` / `Status` picklist value or missing required field | Match `SALESFORCE_LEAD_SOURCE` and `SALESFORCE_LEAD_STATUS` to active picklist values in your org |
| `401 Unauthorized` | Expired token (auto-retried once) or invalid token/scope | Confirm `api` OAuth scope is selected |
| `403 Forbidden` | Integration user lacks Lead object/field permissions | Grant Read/Create/Edit on Lead and FLS on all mapped fields |
| `404 Not Found` | Wrong `SALESFORCE_API_VERSION` or `RoomConnect_User_ID__c` not created/visible | Verify `vXX.X` version and that `RoomConnect_User_ID__c` exists as External ID + Unique on Lead |
| `429` / `5xx` / Timeout | Salesforce rate limit or transient outage | Automatically retried up to 5 times by JobRunr |
