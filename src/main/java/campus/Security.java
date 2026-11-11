package campus;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Passwords are salted PBKDF2 hashes; only SHA-256 digests of opaque session tokens reach storage. */
public final class Security {
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final int ITERATIONS=210_000;
    private record Window(long start,int count) {}
    private Security() {}
    public static String hashPassword(String password) {
        byte[] salt=new byte[16]; RANDOM.nextBytes(salt);
        return ITERATIONS+":"+Base64.getEncoder().encodeToString(salt)+":"+Base64.getEncoder().encodeToString(derive(password,salt,ITERATIONS));
    }
    public static boolean verifyPassword(String password,String stored) {
        try {
            String[] p=stored.split(":"); int iterations=Integer.parseInt(p[0]);
            if(iterations<ITERATIONS || iterations>2_000_000) return false;
            return MessageDigest.isEqual(Base64.getDecoder().decode(p[2]),derive(password,Base64.getDecoder().decode(p[1]),iterations));
        } catch(RuntimeException e) { return false; }
    }
    private static byte[] derive(String password,byte[] salt,int iterations) {
        PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),salt,iterations,256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch(GeneralSecurityException e) { throw new IllegalStateException("PBKDF2 unavailable",e); }
        finally { spec.clearPassword(); }
    }
    public static String token() { byte[] b=new byte[32]; RANDOM.nextBytes(b); return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    public static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    /** Fixed-window bound per client address: 20 auth attempts per ten minutes. */
    public static final class RateLimiter {
    private final Map<String,Window> ATTEMPTS=new ConcurrentHashMap<>();
    public synchronized boolean allowAuthentication(String address) {
        long now=System.currentTimeMillis(), window=600_000;
        ATTEMPTS.entrySet().removeIf(e->now-e.getValue().start()>window);
        Window old=ATTEMPTS.get(address);
        if(old==null) { if(ATTEMPTS.size()>=10_000) return false; ATTEMPTS.put(address,new Window(now,1)); return true; }
        if(old.count()>=20) return false;
        ATTEMPTS.put(address,new Window(old.start(),old.count()+1)); return true;
    }
    }
}
