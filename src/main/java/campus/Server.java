package campus;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static campus.Database.*;

/** Java 21 HTTP server. Clients never connect directly to the database. */
public final class Server implements AutoCloseable {
    public record Config(String bindHost,int port,String appUrl,String jdbcUrl,String jdbcUser,
                         String jdbcPassword,String adminEmail,String adminPassword) {
        public Config {
            if(port<0 || port>65535) throw new IllegalArgumentException("Invalid port");
            appUrl=origin(appUrl);
            if((adminEmail==null)!=(adminPassword==null)) throw new IllegalArgumentException("Set both ADMIN_EMAIL and ADMIN_PASSWORD");
        }
        public static Config fromEnvironment() { return fromEnvironment(System.getenv()); }
        // Explicit input keeps environment precedence testable without changing process-global variables.
        static Config fromEnvironment(Map<String,String> e) {
            String mode=e.getOrDefault("APP_MODE","production");
            if(!Set.of("production","demo").contains(mode)) throw new IllegalArgumentException("APP_MODE must be production or demo");
            String url=e.get("JDBC_URL");
            if(mode.equals("demo")) {
                String path=e.getOrDefault("DEMO_DB_PATH","./data/campus");
                if(path.contains(";") || path.isBlank()) throw new IllegalArgumentException("Invalid DEMO_DB_PATH");
                url="jdbc:h2:file:"+path.replace('\\','/')+";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
            } else if(url==null || !url.startsWith("jdbc:mysql:")) throw new IllegalArgumentException("Production requires a MySQL JDBC_URL; use APP_MODE=demo explicitly for local H2");
            String appUrl=e.get("APP_URL");
            if(appUrl==null) {
                String renderUrl=e.get("RENDER_EXTERNAL_URL");
                appUrl=(renderUrl==null || renderUrl.isBlank())?"http://localhost:8080":renderUrl;
            }
            // Config validates/canonicalizes the selected origin. An invalid explicit override fails closed.
            return new Config(e.getOrDefault("BIND_HOST","0.0.0.0"),Integer.parseInt(e.getOrDefault("PORT","8080")),
                appUrl,url,e.getOrDefault("JDBC_USER",mode.equals("demo")?"sa":""),
                e.getOrDefault("JDBC_PASSWORD",""),e.get("ADMIN_EMAIL"),e.get("ADMIN_PASSWORD"));
        }
    }
    private record Identity(long id,String name,String email,String role,boolean disabled,String tokenHash,boolean cookie) {
        boolean admin() { return role.equals("ADMIN"); }
        Map<String,Object> dto() { return map("id",id,"name",name,"email",email,"role",role,"disabled",disabled); }
    }
    private static final class ApiError extends RuntimeException {
        final int status; ApiError(int status,String message) { super(message); this.status=status; }
    }
    private static final Gson JSON=new GsonBuilder().disableHtmlEscaping().create();
    private static final Set<String> CATEGORIES=Set.of("Electronics","ID Cards","Books","Keys","Bags","Wallets","Clothing","Other");
    private static final String REPORT_SELECT="SELECT r.*,u.name AS owner_name FROM reports r JOIN users u ON u.id=r.owner_id";
    private static final String CLAIM_SELECT="SELECT c.*,r.title AS report_title,r.status AS report_status,r.owner_id AS report_owner_id,u.name AS claimant_name FROM claims c JOIN reports r ON r.id=c.report_id JOIN users u ON u.id=c.claimant_id";
    private static final long SESSION_MILLIS=Duration.ofDays(7).toMillis();
    private final Security.RateLimiter rateLimiter=new Security.RateLimiter();
    private final Config config;
    private final Database database;
    private final HttpServer http;
    private final ExecutorService executor;
    public Server(Config config) throws IOException,SQLException {
        this.config=config; database=new Database(config.jdbcUrl(),config.jdbcUser(),config.jdbcPassword());
        bootstrap();
        http=HttpServer.create(new InetSocketAddress(config.bindHost(),config.port()),64);
        executor=new ThreadPoolExecutor(4,16,60,TimeUnit.SECONDS,new ArrayBlockingQueue<>(128),new ThreadPoolExecutor.CallerRunsPolicy());
        http.setExecutor(executor); http.createContext("/",this::handle);
    }
    public void start() { http.start(); }
    public int port() { return http.getAddress().getPort(); }
    public Database database() { return database; }
    @Override public void close() { http.stop(1); executor.shutdownNow(); }
    public static void main(String[] args) throws Exception {
        Server server=new Server(Config.fromEnvironment()); server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        System.out.println("Campus Lost and Found listening on port "+server.port()+" ("+(server.database.isDemo()?"demo-h2":"mysql")+")");
    }
    private void bootstrap() throws SQLException {
        if(config.adminEmail()==null) return;
        String email=email(config.adminEmail()), password=config.adminPassword(); validatePassword(password);
        if(Set.of("password123","changeme123","admin123456","1234567890","password1234","adminpassword").contains(password.toLowerCase(Locale.ROOT)))
            throw new IllegalArgumentException("Unsafe bootstrap password; choose a unique strong password");
        try(Connection c=database.connect()) {
            if(count(c,"SELECT COUNT(*) FROM users WHERE email=?",email)>0) {
                try(PreparedStatement s=prepare(c,"SELECT role FROM users WHERE email=?",email);ResultSet r=s.executeQuery()) {
                    r.next(); if(!r.getString(1).equals("ADMIN")) throw new IllegalArgumentException("Bootstrap email belongs to a normal user; refusing automatic privilege escalation");
                }
                return;
            }
            insert(c,"INSERT INTO users(name,email,password_hash,role,disabled) VALUES(?,?,?,'ADMIN',FALSE)","Campus Administrator",email,Security.hashPassword(password));
        }
    }
    private void handle(HttpExchange x) throws IOException {
        try {
            Headers h=x.getResponseHeaders(); h.set("X-Content-Type-Options","nosniff"); h.set("Referrer-Policy","same-origin");
            h.set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
            if(config.appUrl().startsWith("https://")) h.set("Strict-Transport-Security","max-age=31536000");
            String path=x.getRequestURI().getPath();
            if(path.equals("/api") || path.startsWith("/api/")) {
                h.set("Cache-Control","no-store"); checkOrigin(x);
                if(x.getRequestMethod().equals("OPTIONS")) {
                    h.set("Access-Control-Allow-Methods","GET,POST,PATCH,OPTIONS"); h.set("Access-Control-Allow-Headers","Content-Type,Authorization");
                    x.sendResponseHeaders(204,-1); return;
                }
                if(path.equals("/api/health") && method(x,"GET")) { send(x,200,map("status","ok","storage",database.isDemo()?"demo-h2":"mysql")); return; }
                try(Connection c=database.connect()) { route(x,c,path); }
            } else serveStatic(x,path);
        } catch(ApiError e) { send(x,e.status,map("error",e.getMessage())); }
        catch(JsonParseException | IllegalStateException e) { send(x,400,map("error","Malformed JSON request")); }
        catch(Exception e) {
            // Never include SQL, credentials, request bodies or opaque tokens in logs or responses.
            System.err.println("Request failed: "+e.getClass().getSimpleName()); send(x,500,map("error","An internal error occurred"));
        } finally { x.close(); }
    }
    private static String origin(String raw) {
        try {
            URI u=URI.create(raw);
            if(u.getHost()==null || u.getUserInfo()!=null || u.getQuery()!=null || u.getFragment()!=null ||
               !(u.getScheme().equalsIgnoreCase("http")||u.getScheme().equalsIgnoreCase("https")) ||
               (u.getRawPath()!=null && !u.getRawPath().isEmpty() && !u.getRawPath().equals("/"))) throw new IllegalArgumentException();
            int port=u.getPort()<0?(u.getScheme().equalsIgnoreCase("https")?443:80):u.getPort();
            return u.getScheme().toLowerCase(Locale.ROOT)+"://"+u.getHost().toLowerCase(Locale.ROOT)+":"+port;
        } catch(Exception e) { throw new IllegalArgumentException("APP_URL/Origin must be a single HTTP(S) origin"); }
    }
    private void checkOrigin(HttpExchange x) {
        List<String> origins=x.getRequestHeaders().get("Origin");
        if(origins==null) return;
        if(origins.size()!=1) throw error(403,"Origin rejected");
        try { if(!origin(origins.getFirst()).equals(origin(config.appUrl()))) throw error(403,"Origin rejected"); }
        catch(IllegalArgumentException e) { throw error(403,"Origin rejected"); }
        x.getResponseHeaders().set("Access-Control-Allow-Origin",origins.getFirst());
        x.getResponseHeaders().set("Access-Control-Allow-Credentials","true"); x.getResponseHeaders().set("Vary","Origin");
    }
    private void route(HttpExchange x,Connection c,String path) throws Exception {
        if(path.equals("/api/auth/register") && method(x,"POST")) { register(x,c); return; }
        if(path.equals("/api/auth/login") && method(x,"POST")) { login(x,c); return; }
        Identity me=authenticate(x,c);
        boolean write=!Set.of("GET","HEAD","OPTIONS").contains(x.getRequestMethod());
        if(write && me.cookie() && x.getRequestHeaders().getFirst("Origin")==null) throw error(403,"Cookie-authenticated writes require the application Origin");
        if(path.equals("/api/auth/me") && method(x,"GET")) { send(x,200,map("user",me.dto())); return; }
        if(path.equals("/api/auth/logout") && method(x,"POST")) {
            update(c,"DELETE FROM sessions WHERE token_hash=?",me.tokenHash()); cookie(x,"",0); send(x,200,map("ok",true)); return;
        }
        if(path.equals("/api/reports")) {
            if(method(x,"GET")) { send(x,200,listReports(c,me,query(x),false)); return; }
            if(method(x,"POST")) { createReport(x,c,me); return; }
        }
        if(path.matches("/api/reports/[1-9][0-9]*(/matches|/claims)?")) {
            String[] parts=path.split("/"); long id=id(parts[3]); Map<String,Object> report=getReport(c,id);
            if(parts.length==4 && method(x,"GET")) { visible(report,me); send(x,200,map("report",report)); return; }
            if(parts.length==4 && method(x,"PATCH")) { resolve(x,c,me,id); return; }
            if(parts.length==5 && parts[4].equals("matches") && method(x,"GET")) { owner(report,me); send(x,200,map("reports",matches(c,report))); return; }
            if(parts.length==5 && parts[4].equals("claims") && method(x,"POST")) { createClaim(x,c,me,id); return; }
        }
        if(path.equals("/api/claims") && method(x,"GET")) {
            List<Map<String,Object>> claims=new ArrayList<>();
            String filter=me.admin()?"":" WHERE c.claimant_id=? OR r.owner_id=?";
            try(PreparedStatement s=prepare(c,CLAIM_SELECT+filter+" ORDER BY c.id DESC",me.admin()?new Object[]{}:new Object[]{me.id(),me.id()});ResultSet r=s.executeQuery()) { while(r.next()) claims.add(claimDto(r)); }
            send(x,200,map("claims",claims)); return;
        }
        if(path.matches("/api/claims/[1-9][0-9]*") && method(x,"PATCH")) { decideClaim(x,c,me,id(path.substring(path.lastIndexOf('/')+1))); return; }
        if(path.equals("/api/stats") && method(x,"GET")) {
            send(x,200,map("open",count(c,"SELECT COUNT(*) FROM reports WHERE status='OPEN'"),"claimed",count(c,"SELECT COUNT(*) FROM reports WHERE status='CLAIMED'"),
                "returned",count(c,"SELECT COUNT(*) FROM reports WHERE status='RETURNED'"),"legacyResolved",count(c,"SELECT COUNT(*) FROM reports WHERE status='RESOLVED'"),
                "resolved",count(c,"SELECT COUNT(*) FROM reports WHERE status IN ('RETURNED','RESOLVED')"),
                "myReports",count(c,"SELECT COUNT(*) FROM reports WHERE owner_id=?",me.id()),"myClaims",count(c,"SELECT COUNT(*) FROM claims WHERE claimant_id=?",me.id()),
                "pending",me.admin()?count(c,"SELECT COUNT(*) FROM reports WHERE status='PENDING'"):count(c,"SELECT COUNT(*) FROM reports WHERE status='PENDING' AND owner_id=?",me.id()))); return;
        }
        if(path.startsWith("/api/admin/")) { if(!me.admin()) throw error(403,"Administrator access required"); admin(x,c,me,path); return; }
        throw error(404,"API endpoint not found");
    }
    private void rateLimitRemote(HttpExchange x) {
        // Trust the TCP socket peer only, never arbitrary X-Forwarded-For/Forwarded headers.
        requireAuthBudget(x,rateLimiter.allowRemoteAddress(x.getRemoteAddress().getAddress().getHostAddress()));
    }
    private void requireAuthBudget(HttpExchange x,boolean allowed) {
        if(!allowed) {
            x.getResponseHeaders().set("Retry-After","600"); throw error(429,"Too many authentication attempts; try again later");
        }
    }
    private void register(HttpExchange x,Connection c) throws Exception {
        rateLimitRemote(x); JsonObject b=body(x); fields(b,"name","email","password");
        String name=text(b,"name",1,80), email=email(text(b,"email",3,254)), password=password(b);
        requireAuthBudget(x,rateLimiter.allowAccount(email));
        if(count(c,"SELECT COUNT(*) FROM users WHERE email=?",email)>0) throw error(409,"An account with this email already exists");
        long id;
        try { id=insert(c,"INSERT INTO users(name,email,password_hash,role,disabled) VALUES(?,?,?,'USER',FALSE)",name,email,Security.hashPassword(password)); }
        catch(SQLException e) { if(isConstraint(e)) throw error(409,"An account with this email already exists"); throw e; }
        session(x,c,new Identity(id,name,email,"USER",false,"",false),201);
    }
    private void login(HttpExchange x,Connection c) throws Exception {
        rateLimitRemote(x); JsonObject b=body(x); fields(b,"email","password"); String email=email(text(b,"email",3,254)), password=password(b);
        requireAuthBudget(x,rateLimiter.allowAccount(email));
        try(PreparedStatement s=prepare(c,"SELECT * FROM users WHERE email=?",email);ResultSet r=s.executeQuery()) {
            if(!r.next()) { Security.verifyPassword(password,DUMMY_HASH); throw error(401,"Invalid email or password"); }
            if(!Security.verifyPassword(password,r.getString("password_hash"))) throw error(401,"Invalid email or password");
            if(r.getBoolean("disabled")) throw error(403,"Account is disabled");
            session(x,c,user(r,"",false),200);
        }
    }
    private static final String DUMMY_HASH=Security.hashPassword(Security.token());
    private void session(HttpExchange x,Connection c,Identity me,int code) throws Exception {
        String token=Security.token(); long now=System.currentTimeMillis();
        update(c,"DELETE FROM sessions WHERE expires_at<?",now);
        update(c,"INSERT INTO sessions(token_hash,user_id,expires_at) VALUES(?,?,?)",Security.digest(token),me.id(),now+SESSION_MILLIS);
        cookie(x,token,SESSION_MILLIS/1000); send(x,code,map("user",me.dto(),"token",token));
    }
    private void cookie(HttpExchange x,String token,long age) {
        x.getResponseHeaders().add("Set-Cookie","campus_session="+token+"; Path=/; HttpOnly; SameSite=Strict; Max-Age="+age+(config.appUrl().startsWith("https://")?"; Secure":""));
    }
    private Identity authenticate(HttpExchange x,Connection c) throws SQLException {
        String token=null,authorization=x.getRequestHeaders().getFirst("Authorization"); boolean cookie=false;
        if(authorization!=null) {
            if(!authorization.startsWith("Bearer ")) throw error(401,"Invalid authorization"); token=authorization.substring(7);
        } else {
            for(String header:x.getRequestHeaders().getOrDefault("Cookie",List.of())) for(String item:header.split(";")) {
                String[] kv=item.trim().split("=",2); if(kv.length==2 && kv[0].equals("campus_session")) {
                    if(token!=null) throw error(401,"Ambiguous session cookie"); token=kv[1]; cookie=true;
                }
            }
        }
        if(token==null || !token.matches("[A-Za-z0-9_-]{43}")) throw error(401,"Please sign in");
        String hash=Security.digest(token);
        try(PreparedStatement s=prepare(c,"SELECT u.* FROM users u JOIN sessions s ON s.user_id=u.id WHERE s.token_hash=? AND s.expires_at>?",hash,System.currentTimeMillis());ResultSet r=s.executeQuery()) {
            if(!r.next()) throw error(401,"Session expired or invalid");
            if(r.getBoolean("disabled")) throw error(403,"Account is disabled"); return user(r,hash,cookie);
        }
    }
    private static Identity user(ResultSet r,String hash,boolean cookie) throws SQLException { return new Identity(r.getLong("id"),r.getString("name"),r.getString("email"),r.getString("role"),r.getBoolean("disabled"),hash,cookie); }
    private void createReport(HttpExchange x,Connection c,Identity me) throws Exception {
        JsonObject b=body(x); fields(b,"kind","title","description","category","location","eventDate");
        String kind=choice(b,"kind",Set.of("LOST","FOUND")), title=text(b,"title",1,120), description=text(b,"description",1,3000),
               category=choice(b,"category",CATEGORIES), location=text(b,"location",1,160), date=text(b,"eventDate",10,10);
        try { if(!LocalDate.parse(date).toString().equals(date) || LocalDate.parse(date).isAfter(LocalDate.now())) throw error(400,"Event date cannot be in the future"); }
        catch(java.time.format.DateTimeParseException e) { throw error(400,"eventDate must be YYYY-MM-DD"); }
        String now=Instant.now().toString(); long id=insert(c,"INSERT INTO reports(owner_id,kind,title,description,category,location,event_date,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,'PENDING',?,?)",me.id(),kind,title,description,category,location,date,now,now);
        send(x,201,map("report",getReport(c,id)));
    }
    private Map<String,Object> listReports(Connection c,Identity me,Map<String,String> q,boolean admin) throws SQLException {
        StringBuilder where=new StringBuilder(" WHERE 1=1"); List<Object> args=new ArrayList<>();
        String mine=q.getOrDefault("mine","false"); if(!Set.of("true","false").contains(mine)) throw error(400,"mine must be true or false");
        if(!admin && mine.equals("true")) { where.append(" AND r.owner_id=?"); args.add(me.id()); }
        String status=q.getOrDefault("status","");
        if(status.isBlank()) status=(admin || mine.equals("true"))?"":"OPEN";
        if(status.equals("all")) status="";
        // Visibility is independent of the status filter, especially for unfiltered/all requests.
        if(!me.admin() && !mine.equals("true")) where.append(" AND r.status IN ('OPEN','CLAIMED','RETURNED','RESOLVED')");
        if(!status.isEmpty()) {
            if(!Set.of("OPEN","CLAIMED","RETURNED","RESOLVED","PENDING","REJECTED").contains(status)) throw error(400,"Invalid status");
            if(!me.admin() && !mine.equals("true") && !Set.of("OPEN","CLAIMED","RETURNED","RESOLVED").contains(status)) throw error(403,"Only your own unmoderated reports are visible");
            where.append(" AND r.status=?"); args.add(status);
        }
        for(String key:List.of("category","kind")) if(q.containsKey(key)&&!q.get(key).isBlank()) {
            if(!(key.equals("category")?CATEGORIES:Set.of("LOST","FOUND")).contains(q.get(key))) throw error(400,"Invalid "+key);
            where.append(" AND r.").append(key).append("=?"); args.add(q.get(key));
        }
        String search=q.getOrDefault("query","").trim(); if(search.length()>200) throw error(400,"Search is too long");
        if(!search.isEmpty()) { where.append(" AND (LOWER(r.title) LIKE ? ESCAPE '!' OR LOWER(r.description) LIKE ? ESCAPE '!' OR LOWER(r.location) LIKE ? ESCAPE '!')"); String pattern="%"+search.toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%"; args.add(pattern);args.add(pattern);args.add(pattern); }
        int limit=integer(q.getOrDefault("limit","50"),1,100,"limit"), offset=integer(q.getOrDefault("offset","0"),0,1_000_000,"offset");
        long total=count(c,"SELECT COUNT(*) FROM reports r"+where,args.toArray()); args.add(limit);args.add(offset);
        List<Map<String,Object>> reports=new ArrayList<>();
        try(PreparedStatement s=prepare(c,REPORT_SELECT+where+" ORDER BY r.id DESC LIMIT ? OFFSET ?",args.toArray());ResultSet r=s.executeQuery()) { while(r.next()) reports.add(reportDto(r)); }
        return map("reports",reports,"total",total);
    }
    private static Map<String,Object> reportDto(ResultSet r) throws SQLException { return map("id",r.getLong("id"),"ownerId",r.getLong("owner_id"),"ownerName",r.getString("owner_name"),"kind",r.getString("kind"),"title",r.getString("title"),"description",r.getString("description"),"category",r.getString("category"),"location",r.getString("location"),"eventDate",r.getString("event_date"),"status",r.getString("status"),"createdAt",r.getString("created_at"),"updatedAt",r.getString("updated_at")); }
    private static Map<String,Object> claimDto(ResultSet r) throws SQLException { return map("id",r.getLong("id"),"reportId",r.getLong("report_id"),"reportTitle",r.getString("report_title"),"reportStatus",r.getString("report_status"),"reportOwnerId",r.getLong("report_owner_id"),"claimantId",r.getLong("claimant_id"),"claimantName",r.getString("claimant_name"),"evidence",r.getString("evidence"),"message",r.getString("message"),"status",r.getString("status"),"createdAt",r.getString("created_at")); }
    private Map<String,Object> getReport(Connection c,long id) throws SQLException {
        try(PreparedStatement s=prepare(c,REPORT_SELECT+" WHERE r.id=?",id);ResultSet r=s.executeQuery()) { if(!r.next()) throw error(404,"Report not found"); return reportDto(r); }
    }
    private Map<String,Object> getClaim(Connection c,long id) throws SQLException {
        try(PreparedStatement s=prepare(c,CLAIM_SELECT+" WHERE c.id=?",id);ResultSet r=s.executeQuery()) { if(!r.next()) throw error(404,"Claim not found"); return claimDto(r); }
    }
    private static void owner(Map<String,Object> report,Identity me) { if(!me.admin() && ((Number)report.get("ownerId")).longValue()!=me.id()) throw error(403,"Only the report owner or an administrator can do this"); }
    private static void visible(Map<String,Object> report,Identity me) { if(!Set.of("OPEN","CLAIMED","RETURNED","RESOLVED").contains(report.get("status"))) owner(report,me); }
    private static void lockReport(Connection c,long id) throws SQLException {
        try(PreparedStatement s=prepare(c,"SELECT id FROM reports WHERE id=? FOR UPDATE",id);ResultSet r=s.executeQuery()) { if(!r.next()) throw error(404,"Report not found"); }
    }
    @FunctionalInterface private interface Transaction<T> { T run() throws Exception; }
    private static <T> T transaction(Connection c,Transaction<T> work) throws Exception {
        c.setAutoCommit(false);
        try { T value=work.run(); c.commit(); return value; }
        catch(Exception e) { c.rollback(); throw e; }
        finally { c.setAutoCommit(true); }
    }
    private void resolve(HttpExchange x,Connection c,Identity me,long id) throws Exception {
        JsonObject b=body(x); fields(b,"status"); choice(b,"status",Set.of("RETURNED","RESOLVED"));
        Map<String,Object> result=transaction(c,()->{
            lockReport(c,id); Map<String,Object> report=getReport(c,id);
            String status=report.get("status").toString();
            boolean ownerOrAdmin=me.admin() || ((Number)report.get("ownerId")).longValue()==me.id();
            boolean canReturn=ownerOrAdmin;
            if(!canReturn)
                canReturn=count(c,"SELECT COUNT(*) FROM claims WHERE report_id=? AND claimant_id=? AND status='APPROVED'",id,me.id())>0;
            if(!canReturn) throw error(403,"Only the report owner, administrator or approved claimant can confirm return");
            if(!Set.of("PENDING","OPEN","CLAIMED").contains(status)) throw error(409,"Report cannot be returned from its current status");
            if(!ownerOrAdmin && !status.equals("CLAIMED")) throw error(403,"Approved claimants can confirm claimed handovers only");
            update(c,"UPDATE reports SET status='RETURNED',updated_at=? WHERE id=?",Instant.now().toString(),id);
            update(c,"UPDATE claims SET status='REJECTED' WHERE report_id=? AND status='PENDING'",id);
            audit(c,me,"REPORT_RETURNED",id); return getReport(c,id);
        }); send(x,200,map("report",result));
    }
    private List<Map<String,Object>> matches(Connection c,Map<String,Object> source) throws SQLException {
        List<Map<String,Object>> candidates=new ArrayList<>();
        try(PreparedStatement s=prepare(c,REPORT_SELECT+" WHERE r.kind<>? AND r.status='OPEN' ORDER BY r.id",source.get("kind"));ResultSet r=s.executeQuery()) {
            while(r.next()) {
                Map<String,Object> target=reportDto(r); int score=0;
                if(source.get("category").equals(target.get("category"))) score+=40;
                if(source.get("location").toString().equalsIgnoreCase(target.get("location").toString())) score+=25;
                long days=Math.abs(java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(source.get("eventDate").toString()),LocalDate.parse(target.get("eventDate").toString())));
                score+=(int)Math.max(0,20-days*2);
                Set<String> words=new HashSet<>(Arrays.asList(source.get("title").toString().toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
                Set<String> other=new HashSet<>(Arrays.asList(target.get("title").toString().toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
                words.remove(""); other.remove(""); int union=words.size(); Set<String> common=new HashSet<>(words);common.retainAll(other); union+=other.size()-common.size();
                if(union>0) score+=(15*common.size()/union);
                target.put("score",score); candidates.add(target);
            }
        }
        candidates.sort(Comparator.<Map<String,Object>>comparingInt(v->((Number)v.get("score")).intValue()).reversed().thenComparingLong(v->((Number)v.get("id")).longValue()));
        return candidates.stream().limit(20).toList();
    }
    private void createClaim(HttpExchange x,Connection c,Identity me,long reportId) throws Exception {
        JsonObject b=body(x);fields(b,"evidence","message"); String evidence=text(b,"evidence",1,2000),message=text(b,"message",0,1000);
        Map<String,Object> claim=transaction(c,()->{
            // Every mutation of claims locks the parent report first: duplicate claims and simultaneous decisions serialize.
            lockReport(c,reportId); Map<String,Object> report=getReport(c,reportId);
            if(((Number)report.get("ownerId")).longValue()==me.id()) throw error(403,"You cannot claim your own report");
            if(!report.get("status").equals("OPEN")) throw error(409,"Claims require an open report");
            if(count(c,"SELECT COUNT(*) FROM claims WHERE report_id=? AND claimant_id=? AND status='PENDING'",reportId,me.id())>0) throw error(409,"You already have a pending claim");
            long id=insert(c,"INSERT INTO claims(report_id,claimant_id,evidence,message,status,created_at) VALUES(?,?,?,?,'PENDING',?)",reportId,me.id(),evidence,message,Instant.now().toString()); return getClaim(c,id);
        }); send(x,201,map("claim",claim));
    }
    private void decideClaim(HttpExchange x,Connection c,Identity me,long claimId) throws Exception {
        JsonObject b=body(x);fields(b,"status"); String decision=choice(b,"status",Set.of("APPROVED","REJECTED"));
        Map<String,Object> result=transaction(c,()->{
            Map<String,Object> initial=getClaim(c,claimId);long reportId=((Number)initial.get("reportId")).longValue();
            lockReport(c,reportId); Map<String,Object> report=getReport(c,reportId),claim=getClaim(c,claimId); owner(report,me);
            if(((Number)claim.get("claimantId")).longValue()==me.id()) throw error(403,"A claimant cannot decide their own claim");
            if(!claim.get("status").equals("PENDING")) throw error(409,"This claim has already been decided");
            if(!report.get("status").equals("OPEN")) throw error(409,"Report is no longer open");
            update(c,"UPDATE claims SET status=? WHERE id=?",decision,claimId);
            if(decision.equals("APPROVED")) {
                update(c,"UPDATE reports SET status='CLAIMED',updated_at=? WHERE id=?",Instant.now().toString(),reportId);
                update(c,"UPDATE claims SET status='REJECTED' WHERE report_id=? AND status='PENDING' AND id<>?",reportId,claimId);
            }
            if(me.admin()) audit(c,me,"CLAIM_"+decision,claimId); return getClaim(c,claimId);
        }); send(x,200,map("claim",result));
    }
    private void admin(HttpExchange x,Connection c,Identity me,String path) throws Exception {
        if(path.equals("/api/admin/users") && method(x,"GET")) {
            List<Map<String,Object>> users=new ArrayList<>();
            try(PreparedStatement s=prepare(c,"SELECT * FROM users ORDER BY id");ResultSet r=s.executeQuery()) { while(r.next()) users.add(user(r,"",false).dto()); }
            send(x,200,map("users",users));return;
        }
        if(path.matches("/api/admin/users/[1-9][0-9]*") && method(x,"PATCH")) {
            long id=id(path.substring(path.lastIndexOf('/')+1));JsonObject b=body(x);fields(b,"disabled");
            if(!b.has("disabled")||!b.get("disabled").isJsonPrimitive()||!b.getAsJsonPrimitive("disabled").isBoolean()) throw error(400,"disabled must be a boolean");
            boolean disabled=b.get("disabled").getAsBoolean(); if(id==me.id() && disabled) throw error(400,"You cannot disable your own account");
            Map<String,Object> result=transaction(c,()->{
                if(update(c,"UPDATE users SET disabled=? WHERE id=?",disabled,id)==0) throw error(404,"User not found");
                if(disabled) update(c,"DELETE FROM sessions WHERE user_id=?",id);
                audit(c,me,disabled?"USER_DISABLE":"USER_ENABLE",id);
                try(PreparedStatement s=prepare(c,"SELECT * FROM users WHERE id=?",id);ResultSet r=s.executeQuery()) { r.next(); return user(r,"",false).dto(); }
            }); send(x,200,map("user",result));return;
        }
        if(path.equals("/api/admin/reports") && method(x,"GET")) {
            Map<String,String> q=query(x); q.putIfAbsent("status","PENDING");send(x,200,listReports(c,me,q,true));return;
        }
        if(path.matches("/api/admin/reports/[1-9][0-9]*") && method(x,"PATCH")) {
            long id=id(path.substring(path.lastIndexOf('/')+1));JsonObject b=body(x);fields(b,"status");String status=choice(b,"status",Set.of("OPEN","REJECTED"));
            Map<String,Object> report=transaction(c,()->{
                lockReport(c,id); if(!getReport(c,id).get("status").equals("PENDING")) throw error(409,"Only pending reports can be moderated");
                update(c,"UPDATE reports SET status=?,updated_at=? WHERE id=?",status,Instant.now().toString(),id);audit(c,me,"REPORT_"+status,id);return getReport(c,id);
            });send(x,200,map("report",report));return;
        }
        if(path.equals("/api/admin/audit") && method(x,"GET")) {
            List<Map<String,Object>> events=new ArrayList<>();
            try(PreparedStatement s=prepare(c,"SELECT * FROM audit_events ORDER BY id DESC LIMIT 1000");ResultSet r=s.executeQuery()) {
                while(r.next()) events.add(map("id",r.getLong("id"),"actorId",r.getLong("actor_id"),"action",r.getString("action"),"targetId",r.getLong("target_id"),"createdAt",r.getString("created_at")));
            }send(x,200,map("events",events));return;
        }
        throw error(404,"Admin endpoint not found");
    }
    private static void audit(Connection c,Identity me,String action,long id) throws SQLException { insert(c,"INSERT INTO audit_events(actor_id,action,target_id,created_at) VALUES(?,?,?,?)",me.id(),action,id,Instant.now().toString()); }
    private static boolean isConstraint(SQLException e) { return e.getSQLState()!=null && e.getSQLState().startsWith("23"); }
    private static JsonObject body(HttpExchange x) throws IOException {
        String contentType=x.getRequestHeaders().getFirst("Content-Type");
        if(contentType==null || !contentType.split(";",2)[0].trim().equalsIgnoreCase("application/json")) throw error(415,"Content-Type must be application/json");
        String length=x.getRequestHeaders().getFirst("Content-Length");
        if(length!=null) { try { if(Long.parseLong(length)>16_384) throw error(413,"Request body exceeds 16 KiB"); } catch(NumberFormatException e) { throw error(400,"Invalid Content-Length"); } }
        byte[] bytes=x.getRequestBody().readNBytes(16_385);if(bytes.length>16_384) throw error(413,"Request body exceeds 16 KiB");
        // API write DTOs are flat objects of primitives. Streaming avoids deep-nesting attacks and rejects duplicate fields.
        try(JsonReader reader=new JsonReader(new StringReader(new String(bytes,StandardCharsets.UTF_8)))) {
            reader.setStrictness(Strictness.STRICT);
            if(reader.peek()!=JsonToken.BEGIN_OBJECT) throw error(400,"Expected a JSON object");
            reader.beginObject(); JsonObject result=new JsonObject();
            while(reader.hasNext()) {
                String name=reader.nextName();
                if(result.has(name)) throw error(400,"Duplicate JSON field");
                if(reader.peek()==JsonToken.BEGIN_OBJECT || reader.peek()==JsonToken.BEGIN_ARRAY) throw error(400,"Fields must be primitive values");
                result.add(name,JSON.fromJson(reader,JsonElement.class));
            }
            reader.endObject();
            if(reader.peek()!=JsonToken.END_DOCUMENT) throw error(400,"Unexpected trailing JSON content");
            return result;
        } catch(JsonParseException | com.google.gson.stream.MalformedJsonException | EOFException e) { throw error(400,"Malformed JSON request"); }
    }
    private static void fields(JsonObject b,String... allowed) {
        Set<String> keys=Set.of(allowed);for(String key:b.keySet()) if(!keys.contains(key)) throw error(400,"Unsupported field: "+key);
    }
    private static String text(JsonObject b,String key,int min,int max) {
        JsonElement e=b.get(key);if(e==null||!e.isJsonPrimitive()||!e.getAsJsonPrimitive().isString()) throw error(400,key+" must be a string");
        String value=e.getAsString().trim(); if(value.length()<min||value.length()>max||value.indexOf('\0')>=0) throw error(400,key+" must contain "+min+"–"+max+" characters"); return value;
    }
    private static String password(JsonObject b) {
        JsonElement e=b.get("password");if(e==null||!e.isJsonPrimitive()||!e.getAsJsonPrimitive().isString()) throw error(400,"password must be a string");
        String value=e.getAsString();validatePassword(value);return value;
    }
    private static void validatePassword(String value) { if(value==null||value.length()<10||value.length()>128||value.isBlank()) throw error(400,"Password must contain 10–128 characters"); }
    private static String email(String value) {
        String email=value.trim().toLowerCase(Locale.ROOT); if(email.length()>254||!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) throw error(400,"Enter a valid email address");return email;
    }
    private static String choice(JsonObject b,String key,Set<String> values) { String value=text(b,key,1,40);if(!values.contains(value)) throw error(400,"Invalid "+key);return value; }
    private static int integer(String value,int min,int max,String name) { try { int i=Integer.parseInt(value);if(i<min||i>max) throw new NumberFormatException();return i; }catch(NumberFormatException e) { throw error(400,"Invalid "+name); } }
    private static long id(String value) { try { long id=Long.parseLong(value);if(id<=0) throw new NumberFormatException();return id; }catch(NumberFormatException e) { throw error(400,"Invalid identifier"); } }
    private static Map<String,String> query(HttpExchange x) {
        Map<String,String> result=new HashMap<>();String raw=x.getRequestURI().getRawQuery();if(raw==null) return result;
        if(raw.length()>4096) throw error(400,"Query string is too long");
        try { for(String part:raw.split("&")) { String[] pair=part.split("=",2);String key=URLDecoder.decode(pair[0],StandardCharsets.UTF_8),value=pair.length==1?"":URLDecoder.decode(pair[1],StandardCharsets.UTF_8); if(result.putIfAbsent(key,value)!=null) throw error(400,"Duplicate query parameter"); } }
        catch(IllegalArgumentException e) { throw error(400,"Malformed query string"); }return result;
    }
    private void serveStatic(HttpExchange x,String path) throws IOException {
        if(!method(x,"GET")&&!method(x,"HEAD")) throw error(405,"Method not allowed");
        if(path.equals("/")) path="/index.html";
        if(path.contains("..")||path.contains("\\")||path.contains("\0")) throw error(404,"Not found");
        try(InputStream in=Server.class.getResourceAsStream("/web"+path)) {
            if(in==null) throw error(404,"Not found");byte[] data=in.readAllBytes();
            String type=path.endsWith(".html")?"text/html; charset=utf-8":path.endsWith(".js")?"text/javascript; charset=utf-8":path.endsWith(".css")?"text/css; charset=utf-8":path.endsWith(".svg")?"image/svg+xml":path.endsWith(".png")?"image/png":path.endsWith(".ico")?"image/x-icon":"application/octet-stream";
            x.getResponseHeaders().set("Content-Type",type);x.getResponseHeaders().set("Cache-Control","no-cache");
            x.sendResponseHeaders(200,method(x,"HEAD")?-1:data.length);if(!method(x,"HEAD")) x.getResponseBody().write(data);
        }
    }
    private static boolean method(HttpExchange x,String method) { return x.getRequestMethod().equals(method); }
    private static ApiError error(int status,String message) { return new ApiError(status,message); }
    private static Map<String,Object> map(Object... entries) { Map<String,Object> result=new LinkedHashMap<>();for(int i=0;i<entries.length;i+=2) result.put((String)entries[i],entries[i+1]);return result; }
    private static void send(HttpExchange x,int status,Object data) throws IOException {
        byte[] bytes=JSON.toJson(data).getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);
    }
}
