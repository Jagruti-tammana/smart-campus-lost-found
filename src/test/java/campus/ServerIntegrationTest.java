package campus;

import com.google.gson.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** These exercise real HTTP and isolated H2 MySQL-mode databases, not a verified MySQL deployment. */
class ServerIntegrationTest {
    private static final Gson JSON=new Gson();
    private static final String ORIGIN="http://localhost:8080";
    private static final String PASSWORD="Test-only!Strong987";
    private Server server;
    private HttpClient client;
    private String base;
    private String admin,alice,bob,carol;
    private long aliceId,bobId,carolId;
    record Reply(int status,JsonObject json,HttpHeaders headers) {
        long id(String key) { return json.getAsJsonObject(key).get("id").getAsLong(); }
        String token() { return json.get("token").getAsString(); }
    }
    @BeforeEach void setup() throws Exception {
        client=HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
        start("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        admin=login("admin@campus.test").token();
        Reply a=register("Alice","Alice@campus.test"); alice=a.token();aliceId=a.id("user");
        Reply b=register("Bob","bob@campus.test"); bob=b.token();bobId=b.id("user");
        Reply c=register("Carol","carol@campus.test"); carol=c.token();carolId=c.id("user");
    }
    private void start(String url) throws Exception {
        server=new Server(new Server.Config("127.0.0.1",0,ORIGIN,url,"sa","","admin@campus.test",PASSWORD));
        server.start();base="http://127.0.0.1:"+server.port();
    }
    @AfterEach void stop() { if(server!=null) server.close(); }
    private Reply call(String method,String path,String token,Object body) throws Exception { return call(method,path,token,body,Map.of()); }
    private Reply call(String method,String path,String token,Object body,Map<String,String> headers) throws Exception {
        HttpRequest.Builder b=HttpRequest.newBuilder(URI.create(base+path)).timeout(java.time.Duration.ofSeconds(20));
        if(token!=null) b.header("Authorization","Bearer "+token);
        if(body!=null) b.header("Content-Type","application/json");headers.forEach(b::header);
        b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.toJson(body)));
        HttpResponse<String> r=client.send(b.build(),HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(),r.body().isBlank()?new JsonObject():JsonParser.parseString(r.body()).getAsJsonObject(),r.headers());
    }
    private Reply register(String name,String email) throws Exception {
        Reply r=call("POST","/api/auth/register",null,Map.of("name",name,"email",email,"password",PASSWORD));assertEquals(201,r.status,r.json.toString());return r;
    }
    private Reply login(String email) throws Exception { Reply r=call("POST","/api/auth/login",null,Map.of("email",email,"password",PASSWORD));assertEquals(200,r.status,r.json.toString());return r; }
    private Map<String,String> report(String kind,String title) { return Map.of("kind",kind,"title",title,"description","Identifying details go here","category","Electronics","location","Library","eventDate",LocalDate.now().minusDays(1).toString()); }
    private long create(String token,String kind,String title) throws Exception { Reply r=call("POST","/api/reports",token,report(kind,title));assertEquals(201,r.status,r.json.toString());return r.id("report"); }
    private void moderate(long id,String status) throws Exception { Reply r=call("PATCH","/api/admin/reports/"+id,admin,Map.of("status",status));assertEquals(200,r.status,r.json.toString()); }
    private long openReport() throws Exception { long id=create(alice,"FOUND","Blue phone");moderate(id,"OPEN");return id; }
    private long claim(long report,String token) throws Exception { Reply r=call("POST","/api/reports/"+report+"/claims",token,Map.of("evidence","Unique identifying evidence","message","Please contact me here"));assertEquals(201,r.status,r.json.toString());return r.id("claim"); }
    private String reportStatus(long id) throws Exception { return call("GET","/api/reports/"+id,alice,null).json.getAsJsonObject("report").get("status").getAsString(); }
    private JsonArray claims(String token) throws Exception { return call("GET","/api/claims",token,null).json.getAsJsonArray("claims"); }

    @Test void authenticationNormalizationHashesWrongPasswordsAndLogout() throws Exception {
        Reply me=call("GET","/api/auth/me",alice,null);assertEquals(200,me.status);assertEquals("alice@campus.test",me.json.getAsJsonObject("user").get("email").getAsString());
        assertFalse(me.json.toString().contains("password"));
        assertEquals(401,call("POST","/api/auth/login",null,Map.of("email","alice@campus.test","password","Incorrect-password")).status);
        assertEquals(401,call("POST","/api/auth/login",null,Map.of("email","missing@campus.test","password",PASSWORD)).status);
        assertEquals(409,call("POST","/api/auth/register",null,Map.of("name","Alice","email"," ALICE@CAMPUS.TEST ","password",PASSWORD)).status);
        try(Connection c=server.database().connect();PreparedStatement s=c.prepareStatement("SELECT password_hash FROM users WHERE id=?")) {
            s.setLong(1,aliceId);try(ResultSet r=s.executeQuery()) {assertTrue(r.next());String hash=r.getString(1);assertNotEquals(PASSWORD,hash);assertTrue(Security.verifyPassword(PASSWORD,hash));assertFalse(Security.verifyPassword("not-the-password",hash));assertTrue(hash.startsWith("210000:"));}
        }
        assertEquals(200,call("POST","/api/auth/logout",alice,Map.of()).status);
        assertEquals(401,call("GET","/api/auth/me",alice,null).status);
        assertEquals(401,call("GET","/api/auth/me",null,null).status);
    }
    @Test void roleEscalationIsRejectedAndAdminRoutesAreServerProtected() throws Exception {
        assertEquals(400,call("POST","/api/auth/register",null,Map.of("name","Mallory","email","mallory@campus.test","password",PASSWORD,"role","ADMIN")).status);
        assertEquals(403,call("GET","/api/admin/users",alice,null).status);
        assertEquals(403,call("GET","/api/admin/audit",alice,null).status);
        assertEquals(403,call("PATCH","/api/admin/users/"+bobId,alice,Map.of("disabled",true)).status);
        assertEquals(400,call("PATCH","/api/admin/users/"+aliceId,admin,Map.of("role","ADMIN")).status);
    }
    @Test void cookieAuthRequiresOriginAndRejectsCrossOriginIncludingNullAndPrefixAttacks() throws Exception {
        Reply login=login("alice@campus.test");String cookie=login.headers.firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
        assertTrue(login.headers.firstValue("Set-Cookie").orElseThrow().contains("HttpOnly; SameSite=Strict"));
        assertEquals(200,call("GET","/api/auth/me",null,null,Map.of("Cookie",cookie)).status);
        assertEquals(403,call("POST","/api/reports",null,report("LOST","Phone"),Map.of("Cookie",cookie)).status);
        for(String evil:List.of("https://evil.example","null","http://localhost:8080.evil.example","http://localhost:8080/path"))
            assertEquals(403,call("POST","/api/reports",null,report("LOST","Phone"),Map.of("Cookie",cookie,"Origin",evil)).status);
        assertEquals(201,call("POST","/api/reports",null,report("LOST","Phone"),Map.of("Cookie",cookie,"Origin",ORIGIN)).status);
        assertEquals(201,call("POST","/api/reports",alice,report("LOST","Desktop bearer without Origin")).status);
        Reply preflight=call("OPTIONS","/api/reports",null,null,Map.of("Origin",ORIGIN));assertEquals(204,preflight.status);
        assertEquals(ORIGIN,preflight.headers.firstValue("Access-Control-Allow-Origin").orElseThrow());
        assertEquals(403,call("OPTIONS","/api/reports",null,null,Map.of("Origin","https://evil.example")).status);
    }
    @Test void pendingRejectedPrivacyModerationAndOwnership() throws Exception {
        long pending=create(alice,"LOST","Private pending item");
        assertEquals("PENDING",reportStatus(pending));
        assertEquals(403,call("GET","/api/reports/"+pending,bob,null).status);
        assertEquals(0,call("GET","/api/reports",bob,null).json.getAsJsonArray("reports").size());
        assertEquals(1,call("GET","/api/reports?mine=true",alice,null).json.getAsJsonArray("reports").size());
        assertEquals(403,call("GET","/api/reports?status=PENDING",bob,null).status);
        assertEquals(403,call("PATCH","/api/admin/reports/"+pending,alice,Map.of("status","OPEN")).status);
        moderate(pending,"REJECTED");assertEquals(403,call("GET","/api/reports/"+pending,bob,null).status);
        assertEquals(409,call("PATCH","/api/admin/reports/"+pending,admin,Map.of("status","OPEN")).status);
        long open=openReport();
        Reply detail=call("GET","/api/reports/"+open,bob,null);assertEquals(200,detail.status);assertFalse(detail.json.toString().contains("alice@"));
        assertEquals(403,call("PATCH","/api/reports/"+open,bob,Map.of("status","RESOLVED")).status);
        assertEquals(403,call("GET","/api/reports/"+open+"/matches",bob,null).status);
    }
    @Test void privateClaimsCompetitionAndApprovalAwaitingHandover() throws Exception {
        long report=openReport();
        assertEquals(403,call("POST","/api/reports/"+report+"/claims",alice,Map.of("evidence","Mine","message","")).status);
        long b=claim(report,bob), c=claim(report,carol);
        assertEquals(409,call("POST","/api/reports/"+report+"/claims",bob,Map.of("evidence","Duplicate","message","")).status);
        String outsider=register("David","david@campus.test").token();assertEquals(0,claims(outsider).size());
        assertEquals(2,claims(alice).size());assertEquals(1,claims(bob).size());
        assertEquals(403,call("PATCH","/api/claims/"+b,outsider,Map.of("status","APPROVED")).status);
        assertEquals(403,call("PATCH","/api/claims/"+b,bob,Map.of("status","APPROVED")).status);
        assertEquals(200,call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED")).status);
        assertEquals("CLAIMED",reportStatus(report));
        assertEquals("REJECTED",claims(carol).get(0).getAsJsonObject().get("status").getAsString());
        assertEquals(409,call("PATCH","/api/claims/"+c,alice,Map.of("status","APPROVED")).status);
        assertEquals(409,call("POST","/api/reports/"+report+"/claims",outsider,Map.of("evidence","Too late","message","")).status);
    }
    @Test void concurrentApprovalsProduceExactlyOneWinner() throws Exception {
        long report=openReport(),b=claim(report,bob),c=claim(report,carol);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch gate=new CountDownLatch(1);
            Future<Reply> one=pool.submit(()->{gate.await();return call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED"));});
            Future<Reply> two=pool.submit(()->{gate.await();return call("PATCH","/api/claims/"+c,alice,Map.of("status","APPROVED"));});
            gate.countDown();List<Integer> statuses=new ArrayList<>(List.of(one.get().status,two.get().status));Collections.sort(statuses);assertEquals(List.of(200,409),statuses);
        }
        long approved=0,rejected=0;for(JsonElement item:claims(alice)) {String status=item.getAsJsonObject().get("status").getAsString();if(status.equals("APPROVED"))approved++;if(status.equals("REJECTED"))rejected++;}
        assertEquals(1,approved);assertEquals(1,rejected);assertEquals("CLAIMED",reportStatus(report));
    }
    @Test void concurrentDuplicateClaimsAreSerialized() throws Exception {
        long report=openReport();try(ExecutorService pool=Executors.newFixedThreadPool(2)) {
            Callable<Reply> action=()->call("POST","/api/reports/"+report+"/claims",bob,Map.of("evidence","Unique mark","message",""));
            Future<Reply> a=pool.submit(action),b=pool.submit(action);List<Integer> statuses=new ArrayList<>(List.of(a.get().status,b.get().status));Collections.sort(statuses);assertEquals(List.of(201,409),statuses);
        }assertEquals(1,claims(bob).size());
    }
    @Test void rejectionKeepsReportOpenAndManualReturnRejectsPendingClaims() throws Exception {
        long report=openReport(),b=claim(report,bob),c=claim(report,carol);
        assertEquals(200,call("PATCH","/api/claims/"+b,alice,Map.of("status","REJECTED")).status);assertEquals("OPEN",reportStatus(report));
        assertEquals(403,call("PATCH","/api/reports/"+report,bob,Map.of("status","RETURNED")).status);
        assertEquals(200,call("PATCH","/api/reports/"+report,alice,Map.of("status","RETURNED")).status);
        assertEquals("RETURNED",reportStatus(report));
        assertEquals("REJECTED",claims(carol).get(0).getAsJsonObject().get("status").getAsString());
        assertEquals(409,call("PATCH","/api/claims/"+c,alice,Map.of("status","APPROVED")).status);
    }
    @Test void disabledUsersLoseSessionsAndAdminActionsAreAudited() throws Exception {
        assertEquals(200,call("PATCH","/api/admin/users/"+bobId,admin,Map.of("disabled",true)).status);
        assertEquals(401,call("GET","/api/auth/me",bob,null).status);
        assertEquals(403,call("POST","/api/auth/login",null,Map.of("email","bob@campus.test","password",PASSWORD)).status);
        Reply adminMe=call("GET","/api/auth/me",admin,null);long id=adminMe.id("user");
        assertEquals(400,call("PATCH","/api/admin/users/"+id,admin,Map.of("disabled",true)).status);
        assertEquals(200,call("PATCH","/api/admin/users/"+bobId,admin,Map.of("disabled",false)).status);
        assertEquals(401,call("GET","/api/auth/me",bob,null).status);assertNotNull(login("bob@campus.test").token());
        long report=create(alice,"FOUND","Audit item");moderate(report,"OPEN");
        JsonArray events=call("GET","/api/admin/audit",admin,null).json.getAsJsonArray("events");assertEquals(3,events.size());
        assertTrue(events.toString().contains("USER_DISABLE"));assertFalse(events.toString().contains("password"));assertFalse(events.toString().contains(admin));
        assertFalse(call("GET","/api/admin/users",admin,null).json.toString().contains("password_hash"));
    }
    @Test void validationRejectsDatesLengthsCategoriesMalformedJsonAndOversizedBodies() throws Exception {
        for(Map.Entry<String,String> bad:Map.of("kind","STOLEN","category","Unknown","eventDate",LocalDate.now().plusDays(1).toString(),"title"," ","location","x".repeat(161)).entrySet()) {
            Map<String,String> input=new HashMap<>(report("LOST","Test"));input.put(bad.getKey(),bad.getValue());assertEquals(400,call("POST","/api/reports",alice,input).status,bad.getKey());
        }
        Map<String,String> input=new HashMap<>(report("LOST","Test"));input.put("eventDate","2026-02-30");assertEquals(400,call("POST","/api/reports",alice,input).status);
        assertEquals(400,call("POST","/api/auth/register",null,Map.of("name","Test","email","invalid","password","short")).status);
        assertEquals(400,call("GET","/api/reports?limit=101",alice,null).status);
        assertEquals(400,call("GET","/api/reports?offset=-1",alice,null).status);
        assertEquals(400,call("GET","/api/reports?kind=LOST&kind=FOUND",alice,null).status);
        assertEquals(413,call("POST","/api/reports",alice,Map.of("description","x".repeat(17000))).status);
        HttpRequest badJson=HttpRequest.newBuilder(URI.create(base+"/api/reports")).header("Authorization","Bearer "+alice).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{oops")).build();
        assertEquals(400,client.send(badJson,HttpResponse.BodyHandlers.ofString()).statusCode());
        HttpRequest noType=HttpRequest.newBuilder(URI.create(base+"/api/reports")).header("Authorization","Bearer "+alice).POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        assertEquals(415,client.send(noType,HttpResponse.BodyHandlers.ofString()).statusCode());
    }
    @Test void strictJsonRejectsDuplicateNestedAndUnquotedFields() throws Exception {
        for(String body:List.of("{\"status\":\"RESOLVED\",\"status\":\"OPEN\"}","{\"status\":{\"nested\":true}}","{status:'RESOLVED'}","{} {}")) {
            HttpRequest req=HttpRequest.newBuilder(URI.create(base+"/api/reports"))
                .header("Authorization","Bearer "+alice).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            assertEquals(400,client.send(req,HttpResponse.BodyHandlers.ofString()).statusCode(),body);
        }
    }
    @Test void searchPaginationStatisticsAndSqlInjectionRemainSafe() throws Exception {
        long first=openReport();long second=create(alice,"LOST","100% laptop");moderate(second,"OPEN");
        Reply list=call("GET","/api/reports?limit=1&offset=1&category=Electronics",bob,null);assertEquals(2,list.json.get("total").getAsInt());assertEquals(1,list.json.getAsJsonArray("reports").size());
        assertEquals(1,call("GET","/api/reports?query=100%25",bob,null).json.get("total").getAsInt());
        assertEquals(0,call("GET","/api/reports?query=%27%20OR%201%3D1%20--",bob,null).json.get("total").getAsInt());
        create(alice,"LOST","Pending report");claim(first,bob);
        JsonObject stats=call("GET","/api/stats",alice,null).json;assertEquals(2,stats.get("open").getAsInt());assertEquals(3,stats.get("myReports").getAsInt());assertEquals(1,stats.get("pending").getAsInt());
        assertEquals(1,call("GET","/api/stats",bob,null).json.get("myClaims").getAsInt());
        assertEquals(1,call("GET","/api/admin/reports",admin,null).json.get("total").getAsInt());
    }
    @Test void deterministicOppositeKindMatchesHaveScoresAndStayPrivate() throws Exception {
        long source=create(alice,"LOST","Blue phone"),target=openReport();create(carol,"FOUND","Private unmoderated phone");
        JsonArray matches=call("GET","/api/reports/"+source+"/matches",alice,null).json.getAsJsonArray("reports");assertEquals(1,matches.size());assertEquals(target,matches.get(0).getAsJsonObject().get("id").getAsLong());assertEquals(100,matches.get(0).getAsJsonObject().get("score").getAsInt());
        assertEquals(403,call("GET","/api/reports/"+source+"/matches",bob,null).status);
    }
    @Test void reportClaimsAndSessionsSurviveFileDatabaseServerRestart(@TempDir Path temp) throws Exception {
        server.close();String url="jdbc:h2:file:"+temp.resolve("persistent").toString().replace('\\','/')+";MODE=MySQL;DATABASE_TO_LOWER=TRUE";start(url);
        admin=login("admin@campus.test").token();alice=register("Alice","alice@campus.test").token();bob=register("Bob","bob@campus.test").token();
        long report=openReport();long claim=claim(report,bob);
        assertEquals(200,call("PATCH","/api/claims/"+claim,alice,Map.of("status","APPROVED")).status);
        String saved=bob;server.close();start(url);
        assertEquals(200,call("GET","/api/auth/me",saved,null).status);assertEquals("CLAIMED",reportStatus(report));assertEquals(claim,claims(saved).get(0).getAsJsonObject().get("id").getAsLong());
        assertEquals("CLAIMED",claims(saved).get(0).getAsJsonObject().get("reportStatus").getAsString());
        assertEquals(200,call("PATCH","/api/reports/"+report,saved,Map.of("status","RETURNED")).status);
        server.close();start(url);
        assertEquals("RETURNED",reportStatus(report));
        assertEquals("RETURNED",claims(saved).get(0).getAsJsonObject().get("reportStatus").getAsString());
        assertEquals(200,call("GET","/api/admin/audit",admin,null).status);
    }
    @Test void expiredSessionsAreRejected() throws Exception {
        try(Connection c=server.database().connect();PreparedStatement s=c.prepareStatement("UPDATE sessions SET expires_at=0 WHERE token_hash=?")) {s.setString(1,Security.digest(alice));s.executeUpdate();}
        assertEquals(401,call("GET","/api/auth/me",alice,null).status);
    }
    @Test void manyDistinctUsersCanLogInBehindOneSocketAddressBeyondTwentyTotal() throws Exception {
        // Every request uses this same local socket address; no forwarding headers or fake IPs.
        for(int i=0;i<24;i++) {
            String email="shared-proxy-"+i+"@campus.test";
            register("Shared proxy student "+i,email);
            Reply loggedIn=login(email);
            assertEquals(200,call("GET","/api/auth/me",loggedIn.token(),null).status);
        }
    }
    @Test void wrongPasswordThrottleIsAccountSpecificNormalizedAndDoesNotRevealExistence() throws Exception {
        // Alice registration consumed one account attempt. Give the absent account one too.
        String missing="absent@campus.test";
        Map<String,String> wrong=Map.of("email",missing,"password","Incorrect-password");
        Reply missingFirst=call("POST","/api/auth/login",null,wrong);assertEquals(401,missingFirst.status);
        for(int i=1;i<Security.RateLimiter.ACCOUNT_ATTEMPTS;i++) {
            Map<String,String> headers=Map.of("X-Forwarded-For","192.0.2."+i,"Forwarded","for=198.51.100."+i);
            Reply existing=call("POST","/api/auth/login",null,Map.of("email",i%2==0?" ALICE@CAMPUS.TEST ":"alice@campus.test","password","Incorrect-password"),headers);
            Reply absent=call("POST","/api/auth/login",null,wrong,headers);
            assertEquals(401,existing.status);assertEquals(existing.status,absent.status);assertEquals(existing.json,absent.json);
        }
        Reply existingBlocked=call("POST","/api/auth/login",null,Map.of("email","Alice@Campus.Test","password",PASSWORD));
        Reply absentBlocked=call("POST","/api/auth/login",null,wrong);
        assertEquals(429,existingBlocked.status);assertEquals(existingBlocked.status,absentBlocked.status);
        assertEquals(existingBlocked.json,absentBlocked.json);
        assertEquals(existingBlocked.headers.firstValue("Retry-After"),absentBlocked.headers.firstValue("Retry-After"));
        assertEquals(200,login("bob@campus.test").status);
        assertEquals(200,call("GET","/api/auth/me",alice,null).status);
    }
    @Test void healthStorageModeAndRateLimits() throws Exception {
        Reply health=call("GET","/api/health",null,null);assertEquals(200,health.status);assertEquals("demo-h2",health.json.get("storage").getAsString());
        Reply last=null;for(int i=0;i<21;i++) last=call("POST","/api/auth/login",null,Map.of("email","unknown@campus.test","password",PASSWORD));
        assertEquals(429,last.status);assertTrue(last.headers.firstValue("Retry-After").isPresent());
        assertEquals(200,call("GET","/api/auth/me",alice,null).status);
    }

    @Test void approvedClaimantConfirmsHandoverAndCannotDecideOwnClaim() throws Exception {
        long report=openReport(),b=claim(report,bob),c=claim(report,carol);
        assertEquals(403,call("PATCH","/api/reports/"+report,bob,Map.of("status","RETURNED")).status);
        assertEquals(403,call("PATCH","/api/claims/"+b,bob,Map.of("status","REJECTED")).status);
        Reply approved=call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED"));
        assertEquals(200,approved.status);assertEquals("CLAIMED",approved.json.getAsJsonObject("claim").get("reportStatus").getAsString());
        assertEquals("CLAIMED",reportStatus(report));
        JsonObject claimant=claims(bob).get(0).getAsJsonObject();
        assertEquals("APPROVED",claimant.get("status").getAsString());assertEquals("CLAIMED",claimant.get("reportStatus").getAsString());
        assertEquals(403,call("PATCH","/api/reports/"+report,carol,Map.of("status","RETURNED")).status);
        assertEquals(409,call("PATCH","/api/claims/"+c,alice,Map.of("status","REJECTED")).status);
        assertEquals(200,call("PATCH","/api/reports/"+report,bob,Map.of("status","RETURNED")).status);
        assertEquals("RETURNED",reportStatus(report));
        assertEquals("APPROVED",claims(bob).get(0).getAsJsonObject().get("status").getAsString());
        assertEquals("RETURNED",claims(bob).get(0).getAsJsonObject().get("reportStatus").getAsString());
        for(String token:List.of(alice,bob,admin)) assertEquals(409,call("PATCH","/api/reports/"+report,token,Map.of("status","RETURNED")).status);
        assertEquals(409,call("POST","/api/reports/"+report+"/claims",carol,Map.of("evidence","Late","message","")).status);
        assertEquals(409,call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED")).status);
        assertEquals(400,call("PATCH","/api/reports/"+report,alice,Map.of("status","OPEN")).status);
        JsonArray events=call("GET","/api/admin/audit",admin,null).json.getAsJsonArray("events");
        JsonObject event=events.get(0).getAsJsonObject();assertEquals("REPORT_RETURNED",event.get("action").getAsString());assertEquals(bobId,event.get("actorId").getAsLong());
        assertEquals(report,event.get("targetId").getAsLong());
    }
    @Test void ownerAndAdminMayConfirmClaimedHandover() throws Exception {
        for(String actor:List.of(alice,admin)) {
            long recovered=openReport();
            assertEquals(200,call("PATCH","/api/reports/"+recovered,actor,Map.of("status","RETURNED")).status);
            assertEquals("RETURNED",reportStatus(recovered));
            long report=openReport(),b=claim(report,bob);
            assertEquals(200,call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED")).status);
            assertEquals(200,call("PATCH","/api/reports/"+report,actor,Map.of("status","RETURNED")).status);
            assertEquals("RETURNED",reportStatus(report));
        }
    }
    @Test void pendingRecoveryCannotBypassModerationAndPublishedReportsCanBeRecovered() throws Exception {
        for(String actor:List.of(alice,admin)) {
            long report=create(alice,"LOST","Recovered before review");
            assertEquals(403,call("PATCH","/api/reports/"+report,bob,Map.of("status","RETURNED")).status);
            // Neither owner nor admin may make unreviewed text public through either write alias.
            for(String privileged:List.of(alice,admin)) for(String requested:List.of("RETURNED","RESOLVED"))
                assertEquals(409,call("PATCH","/api/reports/"+report,privileged,Map.of("status",requested)).status);
            assertEquals("PENDING",reportStatus(report));
            assertEquals(1,call("GET","/api/stats",alice,null).json.get("pending").getAsInt());
            assertEquals(403,call("GET","/api/reports/"+report,bob,null).status);
            for(String query:List.of("","?status=","?status=all","?status=RETURNED")) {
                Reply browse=call("GET","/api/reports"+query,bob,null);assertEquals(200,browse.status);
                for(JsonElement item:browse.json.getAsJsonArray("reports"))
                    assertNotEquals(report,item.getAsJsonObject().get("id").getAsLong());
            }
            // Publication must happen through moderation before owner/admin self-recovery.
            moderate(report,"OPEN");assertEquals("OPEN",reportStatus(report));
            assertEquals(200,call("PATCH","/api/reports/"+report,actor,Map.of("status","RETURNED")).status);
            assertEquals("RETURNED",reportStatus(report));
            assertEquals(200,call("GET","/api/reports/"+report,bob,null).status);
        }
        long rejected=create(alice,"LOST","Rejected report");moderate(rejected,"REJECTED");
        assertEquals(409,call("PATCH","/api/reports/"+rejected,alice,Map.of("status","RETURNED")).status);
        assertEquals(0,call("GET","/api/stats",alice,null).json.get("pending").getAsInt());
    }
    @Test void adminNonownerMayClaimButCannotSelfApproveOrSelfReject() throws Exception {
        long report=openReport(),a=claim(report,admin);
        for(String decision:List.of("APPROVED","REJECTED")) assertEquals(403,call("PATCH","/api/claims/"+a,admin,Map.of("status",decision)).status);
        assertEquals("OPEN",reportStatus(report));
        assertEquals(200,call("PATCH","/api/claims/"+a,alice,Map.of("status","APPROVED")).status);
        assertEquals("CLAIMED",reportStatus(report));
    }
    @Test void legacyResolvedRowsStayLegacyAndOldWriteAliasCreatesReturned() throws Exception {
        long legacy=openReport(),alias=openReport();
        // Fixture only: emulate an existing historical row without changing production data.
        try(Connection c=server.database().connect();PreparedStatement q=c.prepareStatement("UPDATE reports SET status='RESOLVED' WHERE id=?")) {q.setLong(1,legacy);q.executeUpdate();}
        JsonObject before=call("GET","/api/reports/"+legacy,bob,null).json.getAsJsonObject("report");assertEquals("RESOLVED",before.get("status").getAsString());
        assertEquals(200,call("PATCH","/api/reports/"+alias,alice,Map.of("status","RESOLVED")).status);
        assertEquals("RETURNED",reportStatus(alias));
        assertEquals(409,call("PATCH","/api/reports/"+legacy,alice,Map.of("status","RETURNED")).status);
        assertEquals(409,call("PATCH","/api/reports/"+alias,alice,Map.of("status","RESOLVED")).status);
        assertEquals(before,call("GET","/api/reports/"+legacy,alice,null).json.getAsJsonObject("report"));
        JsonObject stats=call("GET","/api/stats",bob,null).json;
        assertEquals(1,stats.get("returned").getAsInt());assertEquals(1,stats.get("legacyResolved").getAsInt());assertEquals(2,stats.get("resolved").getAsInt());assertEquals(0,stats.get("claimed").getAsInt());
        assertEquals(1,call("GET","/api/reports?status=RESOLVED",bob,null).json.get("total").getAsInt());
    }
    @Test void statusFiltersExposePublicLifecycleWithoutPrivateReportsOrEvidence() throws Exception {
        long open=openReport(),claimed=openReport(),returned=openReport(),pending=create(alice,"LOST","Private pending"),rejected=create(alice,"FOUND","Private rejected");
        moderate(rejected,"REJECTED");long b=claim(claimed,bob);
        assertEquals(200,call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED")).status);
        assertEquals(200,call("PATCH","/api/reports/"+returned,alice,Map.of("status","RETURNED")).status);
        for(String status:List.of("OPEN","CLAIMED","RETURNED")) {
            Reply list=call("GET","/api/reports?status="+status,carol,null);assertEquals(200,list.status);assertEquals(1,list.json.get("total").getAsInt());
            assertFalse(list.json.toString().contains("evidence"));assertFalse(list.json.toString().contains("Unique identifying"));
        }
        for(String query:List.of("","?status=")) assertEquals(1,call("GET","/api/reports"+query,carol,null).json.get("total").getAsInt());
        assertEquals(3,call("GET","/api/reports?status=all",carol,null).json.get("total").getAsInt());
        assertEquals(0,call("GET","/api/reports?mine=true&status=all",carol,null).json.get("total").getAsInt());
        assertEquals(5,call("GET","/api/reports?mine=true&status=all",alice,null).json.get("total").getAsInt());
        assertEquals(5,call("GET","/api/admin/reports?status=all",admin,null).json.get("total").getAsInt());
        assertEquals(1,call("GET","/api/admin/reports?status=CLAIMED",admin,null).json.get("total").getAsInt());
        assertEquals(1,call("GET","/api/stats",alice,null).json.get("claimed").getAsInt());
        assertEquals(0,claims(carol).size());
        for(long id:List.of(claimed,returned)) assertEquals(200,call("GET","/api/reports/"+id,carol,null).status);
        for(long id:List.of(pending,rejected)) assertEquals(403,call("GET","/api/reports/"+id,carol,null).status);
    }
    @Test void concurrentReturnConfirmationsProduceOneCompletionAndOneAudit() throws Exception {
        long report=openReport(),b=claim(report,bob);assertEquals(200,call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED")).status);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch gate=new CountDownLatch(1);
            Future<Reply> one=pool.submit(()->{gate.await();return call("PATCH","/api/reports/"+report,alice,Map.of("status","RETURNED"));});
            Future<Reply> two=pool.submit(()->{gate.await();return call("PATCH","/api/reports/"+report,bob,Map.of("status","RETURNED"));});
            gate.countDown();List<Integer> results=new ArrayList<>(List.of(one.get().status,two.get().status));Collections.sort(results);assertEquals(List.of(200,409),results);
        }
        assertEquals("RETURNED",reportStatus(report));int completions=0;
        for(JsonElement e:call("GET","/api/admin/audit",admin,null).json.getAsJsonArray("events")) if(e.getAsJsonObject().get("action").getAsString().equals("REPORT_RETURNED")) completions++;
        assertEquals(1,completions);
    }
    @Test void concurrentApprovalAndManualRecoveryRemainConsistent() throws Exception {
        long report=openReport(),b=claim(report,bob),c=claim(report,carol);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch gate=new CountDownLatch(1);
            Future<Reply> approve=pool.submit(()->{gate.await();return call("PATCH","/api/claims/"+b,alice,Map.of("status","APPROVED"));});
            Future<Reply> recover=pool.submit(()->{gate.await();return call("PATCH","/api/reports/"+report,alice,Map.of("status","RETURNED"));});
            gate.countDown();int approval=approve.get().status;assertTrue(approval==200 || approval==409);assertEquals(200,recover.get().status);
        }
        assertEquals("RETURNED",reportStatus(report));
        for(JsonElement e:claims(alice)) {JsonObject cl=e.getAsJsonObject();assertNotEquals("PENDING",cl.get("status").getAsString());assertEquals("RETURNED",cl.get("reportStatus").getAsString());}
    }
}
