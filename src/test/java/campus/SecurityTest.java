package campus;

import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SecurityTest {
    private String url() { return "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1"; }
    @Test void identicalPasswordsHaveIndependentRandomSalts() {
        String a=Security.hashPassword("A-unique-password"),b=Security.hashPassword("A-unique-password");
        assertNotEquals(a,b);assertTrue(Security.verifyPassword("A-unique-password",a));assertFalse(Security.verifyPassword("A-unique-passwordx",a));
        assertFalse(Security.verifyPassword("password","broken"));
    }
    @Test void tokensHaveExpectedEntropyAndStableDigests() {
        Set<String> tokens=new HashSet<>();for(int i=0;i<100;i++) {String token=Security.token();assertTrue(token.matches("[A-Za-z0-9_-]{43}"));assertEquals(64,Security.digest(token).length());assertTrue(tokens.add(token));}
        assertEquals(Security.digest("a"),Security.digest("a"));assertNotEquals(Security.digest("a"),Security.digest("b"));
    }
    @Test void accountsShareNormalizedBudgetButNotEachOthersBudget() {
        Security.RateLimiter limiter=new Security.RateLimiter();
        for(int i=0;i<Security.RateLimiter.ACCOUNT_ATTEMPTS;i++)
            assertTrue(limiter.allowAccount(i%2==0?" Student@Campus.Test ":"student@campus.test"));
        assertFalse(limiter.allowAccount("STUDENT@CAMPUS.TEST"));
        assertTrue(limiter.allowAccount("other@campus.test"));
    }
    @Test void remoteAbuseCapIsMuchHigherAndIndependentFromAccounts() {
        Security.RateLimiter limiter=new Security.RateLimiter();
        assertTrue(Security.RateLimiter.REMOTE_ATTEMPTS>=50*Security.RateLimiter.ACCOUNT_ATTEMPTS);
        for(int i=0;i<Security.RateLimiter.REMOTE_ATTEMPTS;i++) assertTrue(limiter.allowRemoteAddress("one"));
        assertFalse(limiter.allowRemoteAddress("one"));assertTrue(limiter.allowRemoteAddress("two"));
        assertTrue(limiter.allowAccount("unrelated@campus.test"));
    }
    @Test void throttleMapsHaveHardCapacityAndExpiredKeysAreReclaimed() {
        java.util.concurrent.atomic.AtomicLong clock=new java.util.concurrent.atomic.AtomicLong();
        Security.RateLimiter limiter=new Security.RateLimiter(2,6,2,100,clock::get);
        assertTrue(limiter.allowAccount("one@campus.test"));assertTrue(limiter.allowAccount("two@campus.test"));
        assertFalse(limiter.allowAccount("three@campus.test"));
        assertTrue(limiter.allowAccount("one@campus.test"));assertFalse(limiter.allowAccount("one@campus.test"));
        assertTrue(limiter.allowRemoteAddress("ip-one"));assertTrue(limiter.allowRemoteAddress("ip-two"));assertFalse(limiter.allowRemoteAddress("ip-three"));
        clock.set(100);
        assertTrue(limiter.allowAccount("three@campus.test"));assertTrue(limiter.allowAccount("one@campus.test"));
        assertTrue(limiter.allowRemoteAddress("ip-three"));
    }
    @Test void databaseContainsNoAutomaticDemoRecordsOrAdministrator() throws Exception {
        Database db=new Database(url(),"sa","");try(Connection c=db.connect()) {assertEquals(0,Database.count(c,"SELECT COUNT(*) FROM users"));assertEquals(0,Database.count(c,"SELECT COUNT(*) FROM reports"));}
    }
    @Test void invalidUrlsAndPartialBootstrapAreRejected() {
        assertThrows(IllegalArgumentException.class,()->new Server.Config("127.0.0.1",0,"https://app.test/path",url(),"sa","",null,null));
        assertThrows(IllegalArgumentException.class,()->new Server.Config("127.0.0.1",0,"https://app.test",url(),"sa","","admin@campus.test",null));
        assertThrows(IllegalArgumentException.class,()->new Database("jdbc:unknown:data","",""));
    }
    @Test void httpsOriginsAreCanonicalizedForSecureCookieChecks() {
        Server.Config config=new Server.Config("127.0.0.1",0,"HTTPS://APP.TEST/",url(),"sa","",null,null);
        assertEquals("https://app.test:443",config.appUrl());
    }
    @Test void explicitAppUrlOverridesAutomaticRenderOrigin() {
        Server.Config config=Server.Config.fromEnvironment(Map.of("APP_MODE","demo","APP_URL","https://custom.campus.test/","RENDER_EXTERNAL_URL","https://allocated.onrender.com"));
        assertEquals("https://custom.campus.test:443",config.appUrl());
    }
    @Test void renderOriginAutomaticallyEnablesHttpsCookieAndOriginConfiguration() {
        Server.Config config=Server.Config.fromEnvironment(Map.of("APP_MODE","demo","RENDER_EXTERNAL_URL","https://allocated.onrender.com"));
        assertEquals("https://allocated.onrender.com:443",config.appUrl());
        assertTrue(config.appUrl().startsWith("https://"));
    }
    @Test void absentOrBlankRenderOriginDefaultsToLocalhost() {
        assertEquals("http://localhost:8080",Server.Config.fromEnvironment(Map.of("APP_MODE","demo")).appUrl());
        for(String blank:List.of("","   "))
            assertEquals("http://localhost:8080",Server.Config.fromEnvironment(Map.of("APP_MODE","demo","RENDER_EXTERNAL_URL",blank)).appUrl());
    }
    @Test void invalidSelectedOriginFailsRatherThanSilentlyUsingAnotherHost() {
        assertThrows(IllegalArgumentException.class,()->Server.Config.fromEnvironment(Map.of("APP_MODE","demo","APP_URL","","RENDER_EXTERNAL_URL","https://allocated.onrender.com")));
        assertThrows(IllegalArgumentException.class,()->Server.Config.fromEnvironment(Map.of("APP_MODE","demo","RENDER_EXTERNAL_URL","https://allocated.onrender.com/not-an-origin")));
        assertEquals("https://custom.campus.test:443",Server.Config.fromEnvironment(Map.of("APP_MODE","demo","APP_URL","https://custom.campus.test","RENDER_EXTERNAL_URL","invalid unused value")).appUrl());
    }
    @Test void unsafeAdminPasswordIsRejected() {
        assertThrows(IllegalArgumentException.class,()->new Server(new Server.Config("127.0.0.1",0,"http://localhost:8080",url(),"sa","","admin@campus.test","password123")));
    }
    @Test void existingNormalUserCannotBecomeAdminThroughBootstrap() throws Exception {
        String url=url();Database db=new Database(url,"sa","");
        try(Connection c=db.connect()) {Database.insert(c,"INSERT INTO users(name,email,password_hash,role,disabled) VALUES(?,?,?,'USER',FALSE)","Existing Student","person@campus.test",Security.hashPassword("Unique-existing-password"));}
        assertThrows(IllegalArgumentException.class,()->new Server(new Server.Config("127.0.0.1",0,"http://localhost:8080",url,"sa","","person@campus.test","Unique-bootstrap-password")));
    }
}
