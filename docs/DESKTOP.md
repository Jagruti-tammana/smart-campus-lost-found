# Swing desktop client

`campus.DesktopApp` is a Java 21 Swing client for the same API used by the browser application. It talks to the server through `java.net.http.HttpClient` and Gson. It does not connect to MySQL or H2 directly, and it does not need database credentials.

## Start it

Build the shared application from the project root:

```text
mvn clean package
```

Start `campus.Server` separately using the server setup instructions. Then run the desktop client from the project root:

```text
java -cp target/campus-lost-found.jar campus.DesktopApp
```

The default address is `http://localhost:8080`. Supply a different server origin as the first argument:

```text
java -cp target/campus-lost-found.jar campus.DesktopApp https://campus.example.edu
```

You can also change the address on the sign-in screen. Use an origin, not a URL ending in `/api`, and do not include a path, query, fragment, or credentials. The **Check connection** button calls `/api/health` and displays the server's reported storage mode. `demo-h2` means the server is using demo storage; it is not a MySQL connection check.

A graphical Windows, Linux, or macOS desktop and Java 21 are required. Headless launch prints an explanation instead of trying to open a window. The desktop client does not start the API server automatically.

## Account and everyday work

Create an ordinary user account or sign in with an existing one. Registration requires a name, email, and password of 10–128 characters. Administrator access must be configured on the server; registration cannot grant it.

- **Overview** shows real server statistics: open reports, open, claimed, returned/recovered (plus legacy resolved) reports, your reports, your claims, and pending moderation. Use **Refresh overview** to reload them.
- **Browse reports** searches the server by keyword, category, type, and status. Normal users browse OPEN, CLAIMED, RETURNED and legacy RESOLVED reports. Administrators can also inspect other statuses. Choose **Search / refresh** after changing filters. Results use 50-item pages; clicking column headers sorts the current page. Double-click a row, press Enter, or use **Open selected report** for details.
- **Report an item** submits LOST or FOUND reports with a title, description, category, location, and event date. The date must use `YYYY-MM-DD` and cannot be in the future. Newly created reports are PENDING until an administrator publishes or rejects them. The form clears only after a successful server response.
- **My reports & matches** includes your reports in all statuses. Open a report to inspect its status and request opposite-kind OPEN match suggestions. Scores come from deterministic server matching, not AI identification or proof of ownership. Report owners and administrators can mark their OPEN reports RETURNED / recovered after confirmation. PENDING reports must first be published by an administrator to preserve moderation. A CLAIMED report remains awaiting handover.
- An OPEN report owned by someone else has a **Submit private claim** form in its detail window. Evidence is required; the message is optional. The server rejects self-claims and duplicate pending claims.
- **Private claims** shows submissions you made and claims on your reports; administrators see all claims the server permits. Search and relation/status filters operate on the loaded list. Open a claim to read its private evidence and message. Report owners and administrators can approve or reject pending claims, but claimants cannot decide their own claims. Approving a claim marks its status APPROVED and the report CLAIMED (ownership accepted; handover not confirmed), and rejects competing pending claims transactionally. After an actual handover, the report owner/admin or approved claimant confirms the report as RETURNED. Rejected claimants cannot confirm return.

Do not put full student ID numbers, passwords, or other sensitive identity details in public report descriptions. Share identifying proof in the private claim form instead.

## Administrator tools

These tabs appear only when the signed-in API user has role `ADMIN`:

- **Moderation** defaults to PENDING reports and supports server-side search, filters, and paging. Open a pending report to publish it as OPEN or reject it as REJECTED. Decisions require confirmation. All statuses can also be inspected using the status filter.
- **Users** loads the server's account list. Search the loaded accounts, select one, and choose **Enable / disable selected user**. The client prevents selecting your own administrator account for this action. Disabling an account revokes its server sessions. Both actions require confirmation and server approval.
- **Audit log** displays the events returned by `/api/admin/audit`, with local search and sortable columns. The server determines how many events to return; this is not an unlimited audit export.

The server remains responsible for authorization, privacy, validation, moderation transitions, session revocation, and transactional claim approval. Hiding a button in the client is not an access-control boundary.

## Connection and session behavior

All HTTP requests run inside `SwingWorker.doInBackground`, not on Swing's event-dispatch thread. Loading feedback and a progress indicator stay visible while requests run. UI updates run on the event-dispatch thread. The client uses a 10-second connection timeout and a 30-second request timeout, does not follow redirects, and does not bypass HTTPS certificate verification.

Use HTTPS for a remote server. HTTP is intended for trusted local development, not for sending campus passwords over an untrusted network.

The API token is kept only in process memory and sent in an `Authorization: Bearer` header. No token, password, database credentials, or session cookie is saved to disk. Sign out also closes open detail windows and tries to revoke the server session. If revocation fails, the client still clears its local session and explicitly reports that revocation could not be confirmed. Closing the application clears process memory but does not issue a server logout; the server session then expires according to server policy.

A 401 on an authenticated request returns the application to sign-in. Other API errors are shown without pretending that the operation succeeded. The application has no offline reports or fabricated sample results. A timeout or connection loss after a write may mean the server received the write but the response was lost. Refresh the relevant list before retrying, especially after submitting a report or claim.

## Verification and current limits

During implementation, the source compiled successfully using the provisioned Java 21 compiler and the provisioned Maven distribution's Gson 2.13.1 JAR. The project POM selects Gson 2.11.0; the final shared Maven build is a separate check.

Ten isolated checks ran successfully against the actual desktop transport and table helpers: bearer-authenticated JSON GET without cookies; PATCH method/body/content type; API error-message handling; non-JSON error sanitization; rejection of unexpected success JSON; refusal to follow redirects; noneditable tables; disabled HTML interpretation for user text; case-insensitive literal search; and literal handling of regex characters. These used a temporary local HTTP fixture and headless Swing components, not the production backend. A headless `campus.DesktopApp` launch also printed the expected explanatory message.

The full graphical workflow has not been exercised in this implementation check. Neither an end-to-end desktop-to-backend run nor a MySQL run was verified here. Test sign-in, report creation, moderation, matching, claims, user disable, and sign-out interactively against your configured server before presenting those flows as verified.

There is no report editing beyond the supported RESOLVED status change, attachment upload, report deletion, saved login, automatic background polling, or notification system. Data refreshes on tab selection or explicit refresh; an already open detail window is a snapshot, so reopen it to see changes made elsewhere. Claims, accounts, and audit search filter the server-returned list locally; report search uses the server and pages its results. The interface uses layout managers and a resizable window, with a minimum size of 980 × 700 pixels.
