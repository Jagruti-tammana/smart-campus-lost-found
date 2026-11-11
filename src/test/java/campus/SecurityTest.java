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
    @Test void rateLimitIsBoundedAndSeparatesClientAddresses() {
        Security.RateLimiter limiter=new Security.RateLimiter();for(int i=0;i<20;i++)assertTrue(limiter.allowAuthentication("one"));assertFalse(limiter.allowAuthentication("one"));assertTrue(limiter.allowAuthentication("two"));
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
    @Test void unsafeAdminPasswordIsRejected() {
        assertThrows(IllegalArgumentException.class,()->new Server(new Server.Config("127.0.0.1",0,"http://localhost:8080",url(),"sa","","admin@campus.test","password123")));
    }
    @Test void existingNormalUserCannotBecomeAdminThroughBootstrap() throws Exception {
        String url=url();Database db=new Database(url,"sa","");
        try(Connection c=db.connect()) {Database.insert(c,"INSERT INTO users(name,email,password_hash,role,disabled) VALUES(?,?,?,'USER',FALSE)","Existing Student","person@campus.test",Security.hashPassword("Unique-existing-password"));}
        assertThrows(IllegalArgumentException.class,()->new Server(new Server.Config("127.0.0.1",0,"http://localhost:8080",url,"sa","","person@campus.test","Unique-bootstrap-password")));
    }
}
