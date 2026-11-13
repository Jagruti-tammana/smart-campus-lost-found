package campus;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.LongSupplier;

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
    /**
     * Independent ten-minute budgets: 20 attempts per normalized account, 2,000 per
     * socket peer. Shared proxies therefore do not give every account one tiny budget.
     * Counts apply equally to existing and nonexistent accounts, before any user lookup;
     * successful authentication does not clear guesses accumulated against an account.
     * These in-process limits reset on restart and are not a distributed abuse service.
     */
    public static final class RateLimiter {
        public static final int ACCOUNT_ATTEMPTS=20, REMOTE_ATTEMPTS=2_000, MAX_KEYS=10_000;
        public static final long WINDOW_MILLIS=600_000;
        private final Map<String,Window> accounts=new HashMap<>(), addresses=new HashMap<>();
        private final int accountLimit,remoteLimit,maxKeys;
        private final long windowMillis;
        private final LongSupplier clock;
        public RateLimiter() {
            this(ACCOUNT_ATTEMPTS,REMOTE_ATTEMPTS,MAX_KEYS,WINDOW_MILLIS,()->System.nanoTime()/1_000_000);
        }
        // Injectable limits/monotonic clock make expiry and capacity testable without waiting.
        RateLimiter(int accountLimit,int remoteLimit,int maxKeys,long windowMillis,LongSupplier clock) {
            if(accountLimit<1 || remoteLimit<1 || maxKeys<1 || windowMillis<1) throw new IllegalArgumentException("Invalid throttle configuration");
            this.accountLimit=accountLimit;this.remoteLimit=remoteLimit;this.maxKeys=maxKeys;
            this.windowMillis=windowMillis;this.clock=Objects.requireNonNull(clock);
        }
        public synchronized boolean allowRemoteAddress(String socketAddress) {
            return consume(addresses,Objects.requireNonNull(socketAddress),remoteLimit);
        }
        public synchronized boolean allowAccount(String email) {
            // Store digests, not account email addresses, in the bounded throttle map.
            String normalized=Objects.requireNonNull(email).trim().toLowerCase(Locale.ROOT);
            return consume(accounts,digest(normalized),accountLimit);
        }
        private boolean consume(Map<String,Window> windows,String key,int limit) {
            long now=clock.getAsLong();
            windows.entrySet().removeIf(e->now-e.getValue().start()>=windowMillis);
            Window old=windows.get(key);
            if(old==null) {
                // Do not evict active keys: rotating identities must not reset their budgets.
                if(windows.size()>=maxKeys) return false;
                windows.put(key,new Window(now,1));return true;
            }
            if(old.count()>=limit) return false;
            windows.put(key,new Window(old.start(),old.count()+1));return true;
        }
    }
}
