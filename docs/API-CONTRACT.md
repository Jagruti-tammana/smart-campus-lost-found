# Shared implementation contract
Java 21, Maven, package `campus`; Java HttpServer + JDBC + Gson; MySQL production and H2 MySQL mode for local demo/tests. H2 is explicitly demo/test only, not a claim of MySQL verification. One Maven module, server entry `campus.Server`, desktop entry `campus.DesktopApp`. Web resources in `src/main/resources/web/`. Backend owner controls pom.xml.

## Rules
- All API paths use `/api`. JSON request/response, errors `{error: string}` with meaningful HTTP status.
- Authentication: random expiring opaque session token. HttpOnly SameSite=Strict cookie for web; login/register also returns token for Swing (Bearer Authorization). Web does NOT save token in browser storage. Mutating cookie-authenticated requests must verify Origin against configured APP_URL (local allowed own Origin); no permissive CORS. Desktop uses Bearer, no cookies required. HTTPS Secure cookie when APP_URL starts https.
- PBKDF2WithHmacSHA256 salted password hashes, at least 210000 iterations; password 10–128 chars. Email normalized. Prepared statements throughout. Never log password/token, never return hashes. Rate limit auth. Request body limit and validation. Bounded threads.
- No hardcoded real admin credentials. Bootstrap only using ADMIN_EMAIL and ADMIN_PASSWORD env vars. Disable any unsafe/default password. Normal user cannot choose ADMIN role.
- Frontends must render untrusted user text safely. No student registration numbers in public app; presentation stays local.
- Reports require moderation before browsing. All writes enforce roles and ownership on server, not just UI. Claim approval changes the claim to APPROVED and report to CLAIMED (ownership accepted; handover not yet confirmed) transactionally and rejects competing pending claims. Only report owner/admin decides, not claimant. The report owner/admin or approved claimant explicitly confirms handover by moving CLAIMED to RETURNED. Owner/admin may mark an OPEN report RETURNED after off-platform recovery. Never permit PENDING → RETURNED: this would publish an unmoderated report. A pending report must first pass administrator review. Never infer physical handover from approval. Legacy RESOLVED rows remain as legacy; RESOLVED writes map to RETURNED for older clients. Prevent duplicate pending claims/self-claims. Use database-backed sessions so restart does not invalidate unexpectedly except expiration. Audit admin actions without secrets.

## DTOs
User: `{id:number,name:string,email:string,role:"USER"|"ADMIN",disabled:boolean}`.
Report: `{id,ownerId,ownerName,kind:"LOST"|"FOUND",title,description,category,location,eventDate:"YYYY-MM-DD",status:"PENDING"|"OPEN"|"CLAIMED"|"RETURNED"|"RESOLVED" (legacy)|"REJECTED",createdAt,updatedAt}`. Owner email not public.
Claim: `{id,reportId,reportTitle,reportOwnerId,claimantId,claimantName,evidence,message,status:"PENDING"|"APPROVED"|"REJECTED",reportStatus,createdAt}`. Private to claimant/report owner/admin.
Categories: Electronics, ID Cards, Books, Keys, Bags, Wallets, Clothing, Other. Validate kind/category/date (not future), max lengths.

## Endpoints
- GET /api/health -> `{status:"ok",storage:"mysql"|"demo-h2"}`
- POST /api/auth/register `{name,email,password}` -> 201 `{user,token}` and session cookie
- POST /api/auth/login `{email,password}` -> `{user,token}` and cookie
- GET /api/auth/me -> `{user}` (401 if missing)
- POST /api/auth/logout -> `{ok:true}`, delete session/cookie
- GET /api/reports?query=&category=&kind=&status=&mine=true&limit=50&offset=0 -> `{reports:[Report],total:number}`. Auth required. Public browse includes OPEN/CLAIMED/RETURNED/legacy RESOLVED; own mine includes all; admin any status. `status=all` is supported without exposing private pending/rejected reports to ordinary nonowners. Empty status defaults OPEN for public browse.
- POST /api/reports `{kind,title,description,category,location,eventDate}` -> 201 `{report}` with PENDING status
- GET /api/reports/{id} -> `{report}`. Non-owner/non-admin cannot view PENDING/REJECTED.
- PATCH /api/reports/{id} `{status:"RETURNED"}` -> `{report}`. Owner/admin may confirm return/recovery from OPEN or CLAIMED; approved claimant may confirm CLAIMED handover only. PENDING cannot transition to RETURNED (would bypass moderation); publish first. Repeated terminal completion -> 409. Legacy `{status:"RESOLVED"}` write alias maps to RETURNED. Old RESOLVED rows are not rewritten and display as legacy, not confirmed return.
- GET /api/reports/{id}/matches -> `{reports:[Report with score:number]}`. Own/admin source, opposite kind OPEN candidates, deterministic match scoring. Not an AI/identity guarantee.
- POST /api/reports/{id}/claims `{evidence,message}` -> 201 `{claim}`. Other user, OPEN report only.
- GET /api/claims -> `{claims:[Claim]}`. Related to me (claimant OR report owner), admin all. No disclosure to unrelated users.
- PATCH /api/claims/{id} `{status:"APPROVED"|"REJECTED"}` -> `{claim}` owner/admin only; PENDING only.
- GET /api/stats -> `{open:number,claimed:number,returned:number,legacyResolved:number,resolved:number,myReports:number,myClaims:number,pending:number}`; resolved is a compatibility count of RETURNED+legacy RESOLVED. where pending admin overall else own.
- GET /api/admin/users -> `{users:[User]}` admin only
- PATCH /api/admin/users/{id} `{disabled:boolean}` -> `{user}` admin only; cannot disable self; revokes disabled user's sessions.
- GET /api/admin/reports?status=PENDING -> `{reports:[Report],total:number}` admin only
- PATCH /api/admin/reports/{id} `{status:"OPEN"|"REJECTED"}` -> `{report}`, PENDING only
- GET /api/admin/audit -> `{events:[{id,actorId,action,targetId,createdAt}]}` admin only

## Configuration
PORT default 8080; BIND_HOST default 0.0.0.0; APP_URL default http://localhost:8080; JDBC_URL/JDBC_USER/JDBC_PASSWORD for MySQL. APP_MODE=demo explicitly enables local H2 file database, default must fail if production DB absent (never silently lose persistence). DEMO_DB_PATH optional. ADMIN_EMAIL, ADMIN_PASSWORD bootstrap. Tests instantiate an isolated H2 database with Java config constructors and an ephemeral server port; no external accounts.

## Frontend scope
Responsive campus-themed light interface: overview cards, browse with filters, submit report form, my reports, match suggestions, private claim inbox and decisions, account form. Admin moderation queue/users/audit. Loading/errors/empty states; no fake reports or fake successful network actions.

## Desktop scope
Swing uses java.net.http.HttpClient + Gson to same backend. Login/registration, configurable server URL, browser reports, report submission, detail/claim, own reports/matches, claims decisions, admin moderation. All IO via SwingWorker, not EDT. GUI feedback on actual errors. No direct DB credentials in clients.
