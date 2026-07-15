# Upgrade To Enterprise Plan

## Purpose

This reference captures the production-grade enterprise upgrade plan for the `body-cam` application.

Use this document when planning work that moves the system beyond the MVP posture into an enterprise evidence platform with stronger guarantees for:

- evidence integrity
- access control
- auditability
- operational reliability
- transcript quality and review
- storage governance
- deployment safety
- observability

This is a planning reference, not a statement that all items are implemented today.

## Enterprise Upgrade Status Tracker

Use this table as the single top-level tracking surface for enterprise upgrade work. Keep detailed scope in the phase sections below, and update this table whenever a phase changes status.

| Phase | Area | Status | Priority | Owner | Target Outcome | Tracking Notes |
| --- | --- | --- | --- | --- | --- | --- |
| 0 | Baseline audit and hardening plan | Not Started | P0 | TBD | Inventory endpoints, storage, DB ownership, envs, roles, and current risks. | Start here before broad implementation. |
| 1 | Evidence integrity and chain of custody | Not Started | P0 | TBD | Raw evidence can be proven unchanged and every sensitive evidence action is audit logged. | Hashing, immutable raw objects, and audit events are the first enterprise controls. |
| 2 | Security, identity, and access control | Not Started | P0 | TBD | Enterprise identity, permission-backed authorization, endpoint guards, and secret hygiene are in place. | OIDC/SAML readiness and RBAC/permission matrix should be tracked together. |
| 3 | Storage governance, retention, and legal hold | Not Started | P0 | TBD | Retention policy, legal hold, lifecycle states, and restore-tested backups are enforceable. | Legal hold must block purge/delete paths. |
| 4 | Durable transcript and media processing pipeline | Partially Implemented | P1 | TBD | Long audio/video jobs are durable, recoverable, and show chunk-level progress. | Current baseline has queued processing and audio/video separation; durable jobs and chunk progress remain. |
| 5 | Observability, alerting, and operational runbooks | Partially Implemented | P1 | TBD | Production health is visible through metrics, traces, dashboards, alerts, and runbooks. | Local console logging and some readiness exist; enterprise telemetry is still future work. |
| 6 | Deployment, environment, and release hardening | Partially Implemented | P1 | TBD | Staging/production releases are repeatable, render-checked, rollback-aware, and secret-safe. | Compose split exists; CI gates and release promotion need hardening. |
| 7 | Frontend enterprise workflows | Partially Implemented | P2 | TBD | Operators can manage upload, transcript review, approval, audit history, legal hold, and exports. | Current UI covers live/review/export basics; approval and audit UX remain. |
| 8 | Scale and resilience | Not Started | P2 | TBD | Workers and infrastructure can scale safely, and DR is documented and tested. | Defer queue/platform upgrades until metrics justify them. |

Status values should use: `Not Started`, `Planned`, `In Progress`, `Partially Implemented`, `Blocked`, `Implemented`, or `Deferred`.

## Current Baseline

The current application is an MVP-oriented Docker-based system:

- Angular operator console for live viewing, recording review, audio upload, transcript review, and export workflows
- Spring Boot backend for authentication, session metadata, recording metadata, recording upload handoff, playback URLs, and transcript orchestration
- Android field worker app for live capture and segmented recording upload
- LiveKit for live media sessions
- MinIO/S3-compatible storage for media and evidence artifacts
- PostgreSQL for sessions, recordings, metadata, transcript state, and operational records
- Faster Whisper and Vosk integration paths for transcription
- Separate video and audio upload/transcription handling
- Local and production Docker Compose topology

The baseline is useful and deployable for controlled environments, but enterprise production use requires stronger controls around security, retention, evidence integrity, observability, and operational recovery.

## Enterprise Target Principles

Enterprise upgrades should follow these principles:

- Preserve raw evidence exactly as received.
- Make every sensitive action auditable.
- Keep video and audio processing pipelines explicitly separated.
- Keep derived artifacts traceable to immutable source media.
- Prefer incremental hardening over large rewrites.
- Keep the backend monolith until scale or compliance requires a split.
- Avoid adding distributed workflow infrastructure before the job model and observability justify it.
- Treat retention, legal hold, and chain of custody as first-class domain concepts.
- Make production operation boring: repeatable deploys, visible health, recoverable data, clear runbooks.

## Phase 0 - Baseline Audit And Hardening Plan

Goal: create a trustworthy inventory and close obvious gaps before adding new systems.

### Scope

- Inventory REST endpoints and classify them by sensitivity.
- Inventory media object prefixes and decide which are raw, derived, temporary, or export artifacts.
- Inventory database tables related to sessions, recordings, transcripts, exports, retention, and auth.
- Map current roles and permissions.
- Document local, staging, and production runtime topology.
- Identify ignored live env files and tracked env examples.
- Confirm video and audio upload paths remain separate.

### Deliverables

- Endpoint sensitivity matrix.
- Storage prefix matrix.
- Database ownership map.
- Environment variable matrix for local, staging, and production.
- Risk register with owner, severity, mitigation, and target phase.

### Acceptance Criteria

- Every sensitive endpoint has a named auth and audit expectation.
- Every object prefix has an owner and retention class.
- Current known production risks are documented before further enterprise work starts.

## Phase 1 - Evidence Integrity And Chain Of Custody

Goal: make evidence defensible and traceable.

### Raw Evidence Preservation

- Store raw uploaded video and audio exactly as received.
- Keep raw media in immutable object keys.
- Never overwrite raw evidence objects.
- Record original filename, content type, size, upload timestamp, uploader identity, and source session.
- Store derived artifacts separately from raw media.

### Hashing

- Compute SHA-256 for each raw upload.
- Store hash, byte size, and content type in the database.
- Compute hashes for export bundles and transcript artifacts.
- Verify object size and hash before export.
- Add a repair/report job for missing hashes on historical rows.

### Chain Of Custody Events

Add an append-only audit/event table for:

- session creation
- recording upload
- audio upload
- transcript requested
- transcript processing started
- transcript completed
- transcript failed
- transcript retried
- playback URL generated
- recording viewed
- transcript viewed
- evidence exported
- export downloaded
- retention policy changed
- legal hold applied or removed
- deletion requested
- deletion completed

### Evidence Export Bundle

Enterprise export should include:

- raw media references or raw media files, depending on export mode
- transcript text
- transcript timeline
- session metadata
- recording metadata
- audit trail
- hash manifest
- system version and model version metadata

### Acceptance Criteria

- A raw upload can be proven unchanged from upload through export.
- Every export contains a machine-readable hash manifest.
- Every playback URL generation is audit logged.

## Phase 2 - Security, Identity, And Access Control

Goal: enforce enterprise-grade access control and reduce accidental data exposure.

### Identity

- Add OIDC/SAML readiness for enterprise identity providers.
- Support MFA through the identity provider.
- Keep local/simple auth only for development or controlled deployments.
- Document token lifetimes, refresh behavior, issuer, audience, and signing key rotation.

### Authorization

Move beyond broad roles into permission-backed access:

- `recording:view`
- `recording:upload`
- `recording:delete`
- `recording:export`
- `recording:playback-url`
- `transcript:view`
- `transcript:generate`
- `transcript:retry`
- `transcript:approve`
- `session:create`
- `session:end`
- `session:archive-view`
- `audit:view`
- `retention:manage`
- `legal-hold:manage`
- `admin:manage-users`

Suggested roles:

- Field Worker
- Operator
- Investigator
- Supervisor
- Evidence Manager
- Auditor
- System Admin

### API Hardening

- Enforce authorization in backend service/controller layers.
- Add consistent forbidden/not-found behavior for inaccessible evidence.
- Add request size limits.
- Add upload content sniffing in addition to extension/content-type checks.
- Add rate limits for login, upload, transcript generation, export, and playback URL requests.
- Add security headers at the reverse proxy and frontend hosting layer.

### Secrets

- Move production secrets out of plain env files.
- Use a secret manager or encrypted deployment secret store.
- Rotate database, MinIO, LiveKit, JWT, and AI/STT secrets.
- Keep tracked env examples free of real values.

### Acceptance Criteria

- Sensitive actions require explicit backend permissions.
- Production secrets are not stored in repo or manually copied plaintext files.
- Audit logs show who accessed or exported evidence.

## Phase 3 - Storage Governance, Retention, And Legal Hold

Goal: make data lifecycle enforceable and compliant.

### Storage Classes

Define storage classes:

- Raw active media
- Raw archived media
- Derived transcript chunks
- Transcript artifacts
- Thumbnail/preview artifacts
- Export bundles
- Temporary processing files

### Retention Policy

Add explicit lifecycle state:

- Active
- Archived
- Legal Hold
- Purge Scheduled
- Purged

### Legal Hold

- Legal hold prevents deletion and lifecycle transition.
- Legal hold changes require privileged permission.
- Legal hold changes are audit logged.
- UI clearly shows hold state.

### Object Storage Governance

- Enable bucket versioning where supported.
- Use object lock for raw evidence if the deployment target supports it.
- Add lifecycle policies for temporary derived chunks.
- Keep raw media lifecycle separate from derived artifact lifecycle.

### Backup And Restore

- Schedule PostgreSQL backups.
- Schedule MinIO/S3 object backup or replication.
- Test restore into a clean environment.
- Keep backup logs and last successful restore test visible.

### Acceptance Criteria

- Legal hold blocks deletion.
- Retention rules are visible and testable.
- Restore process is documented and exercised.

## Phase 4 - Durable Transcript And Media Processing Pipeline

Goal: make long-running transcription reliable, observable, and recoverable.

### Durable Job Model

Replace or harden the simple scheduled poller with a durable job model:

- job id
- recording id
- session id
- media type
- engine
- model version
- priority
- lease owner
- lease expiry
- retry count
- failure stage
- progress counters

This can remain database-backed initially. A queue such as RabbitMQ, Redis streams, or Kafka should only be introduced when throughput and operational needs justify it.

### Audio And Video Separation

Maintain explicit separation:

- Video upload: raw video object, video metadata, transcript path extracts audio from video.
- Audio upload: raw audio object, normalized WAV chunks, audio chunk manifest, transcript path uses direct audio chunks.

Do not use audio fallback logic to mask video metadata defects.

### Chunk Progress

Track:

- chunk count
- current chunk index
- chunk start offset
- chunk duration
- per-chunk status
- per-chunk error
- per-chunk STT latency

### Transcript Stages

Represent stages explicitly:

- Queued
- Claiming
- Extracting or Normalizing
- Chunking
- Transcribing
- Assembling
- Punctuating
- Finalizing
- Indexing
- Summary generation
- Ready
- Failed
- Dead lettered

### Transcript Quality

- Store engine, model, language, confidence, and quality warnings.
- Add manual review workflow.
- Add transcript states: Draft, Needs Review, Approved, Rejected.
- Preserve raw STT output for debugging if storage policy allows.

### Acceptance Criteria

- Long audio/video jobs show real progress in the UI.
- Failed chunks can be retried without rerunning successful chunks.
- Operators can distinguish processing failure from low transcript confidence.

## Phase 5 - Observability, Alerting, And Operational Runbooks

Goal: make production behavior visible and supportable.

### Logging

- Use console logs locally.
- Use structured JSON logs in production.
- Include correlation ids for session, recording, transcript, export, and request id.
- Avoid logging secrets, JWTs, full presigned URLs, or sensitive transcript content unless explicitly redacted.

### Metrics

Track:

- request latency by endpoint
- upload success/failure count
- upload size distribution
- transcript queue depth
- transcript job duration
- chunk STT latency
- STT failure rate by engine/model
- MinIO operation failures
- database connection pool saturation
- playback URL generation count
- export duration and failure rate
- legal hold and purge job counts

### Tracing

- Add OpenTelemetry tracing for backend requests.
- Trace upload, object storage, transcript job, STT call, export generation, and database spans.
- Connect frontend request correlation ids to backend traces where practical.

### Alerting

Alerts should cover:

- backend down
- database down
- MinIO down
- LiveKit down
- transcript jobs stuck
- transcript failure spike
- disk or object storage near capacity
- backup failure
- restore test overdue
- export generation failure spike
- authentication failure spike

### Runbooks

Create runbooks for:

- restart backend
- recreate service after env changes
- recover failed transcript jobs
- restore database
- restore media object
- rotate secrets
- handle object storage capacity
- investigate missing timeline metadata
- troubleshoot LiveKit connectivity

### Acceptance Criteria

- A production operator can see whether the system is healthy without reading raw logs.
- Common incidents have documented recovery steps.
- Alerts distinguish app bugs, infrastructure failures, and slow processing.

## Phase 6 - Deployment, Environment, And Release Hardening

Goal: make releases repeatable and low surprise.

### Environment Separation

- Keep local, staging, and production isolated.
- Use environment-specific compose project names.
- Use separate buckets, databases, domains, JWT issuers, and secrets per environment.
- Keep live env files ignored.
- Keep tracked env examples current.

### CI Gates

Required gates:

- backend tests
- frontend build
- Docker build
- compose render check
- env example consistency check
- migration validation
- secret scanning
- dependency vulnerability scan
- lint/static checks where practical

### Deploy Process

- Use versioned images.
- Support rollback.
- Avoid broad destructive cleanup.
- Document single-service recreate commands for env-only changes.
- Make migrations explicit and reversible where possible.

### Production Topology

Minimum production components:

- reverse proxy with TLS
- frontend static serving
- backend API
- PostgreSQL
- MinIO/S3
- LiveKit
- coturn
- transcript engine service
- monitoring stack
- backup target

### Acceptance Criteria

- A release can be promoted from staging to production using the same artifact version.
- Deploy config can be rendered and reviewed before execution.
- Rollback steps are known before production release.

## Phase 7 - Frontend Enterprise Workflows

Goal: make the operator experience support real evidence operations.

### Upload UX

- Add upload progress.
- Add resumable upload for large files.
- Add retry with idempotency.
- Show validation errors before upload where possible.
- Show server-side processing steps after upload.

### Review UX

- Add assignments.
- Add transcript review queue.
- Add transcript approval workflow.
- Add reviewer comments.
- Add low-confidence and failed interval filters.
- Add export readiness status.

### Audit UX

- Show access history for evidence.
- Show export history.
- Show chain-of-custody summary.
- Show retention/legal hold state.

### Accessibility

- Keyboard navigation for review controls.
- Screen-reader labels for playback and transcript controls.
- Color contrast review.
- Focus management for modals and review flows.

### Acceptance Criteria

- Operators can understand upload, transcript, review, and export state without reading logs.
- Supervisors can approve or reject transcript output.
- Auditors can inspect evidence access history.

## Phase 8 - Scale And Resilience

Goal: scale only after the operating model is visible and reliable.

### Horizontal Scale

- Scale backend stateless request handling.
- Scale transcript workers separately from API traffic when needed.
- Use worker leases to avoid duplicate transcript jobs.
- Keep object storage as the media source of truth.

### Queue Upgrade Criteria

Move beyond database-backed jobs when:

- transcript queue regularly backs up
- job lease contention becomes common
- retry/dead-letter needs exceed simple database logic
- multiple worker groups are required
- operational metrics show queue-specific bottlenecks

### Disaster Recovery

- Define RPO and RTO.
- Replicate object storage.
- Replicate or regularly restore database backups.
- Keep infrastructure-as-code or compose/deploy scripts sufficient to recreate environment.
- Test DR restore.

### Acceptance Criteria

- Workers can be scaled without corrupting transcript state.
- A full environment can be restored from documented backups.
- Capacity limits are known and monitored.

## Cross-Cutting Implementation Backlog

### Backend

- Add evidence hash fields and migration.
- Add audit event table and service.
- Add permission model and endpoint guards.
- Add legal hold fields and service methods.
- Add transcript job progress fields.
- Add transcript review status.
- Add object metadata verification.
- Add structured production logging.
- Add OpenTelemetry instrumentation.
- Add export hash manifest.

### Frontend

- Add upload progress and retry states.
- Add transcript progress UI.
- Add review/approval workflow.
- Add audit and export history views.
- Add legal hold controls.
- Add role-aware navigation.
- Add accessibility improvements.

### Infra

- Add secret manager integration plan.
- Add backup service and restore scripts.
- Add monitoring dashboards.
- Add alert definitions.
- Add compose render checks in CI.
- Add vulnerability scanning.
- Add production object storage lifecycle policy.

### Documentation

- Add endpoint permission matrix.
- Add evidence lifecycle diagram.
- Add backup/restore runbook.
- Add transcript failure runbook.
- Add deployment runbook.
- Add security operating guide.

## Suggested Implementation Order

1. Evidence hashing and audit trail.
2. Permission model and endpoint guards.
3. Legal hold and retention hardening.
4. Transcript job progress and failure recovery.
5. Production observability and alerting.
6. Backup/restore automation and drills.
7. Frontend review and approval workflows.
8. CI/deploy hardening.
9. Scale transcript workers and queue model if metrics justify it.

## Definition Of Enterprise Ready

The application should not be considered enterprise production ready until:

- raw evidence integrity can be proven
- sensitive actions are audit logged
- access is permission-controlled
- retention and legal hold are enforceable
- backups are automated and restore-tested
- production health is observable through dashboards and alerts
- long-running transcript jobs are durable and recoverable
- staging and production deployment are repeatable
- incident runbooks exist for common failures
- frontend workflows support evidence review, approval, and export
