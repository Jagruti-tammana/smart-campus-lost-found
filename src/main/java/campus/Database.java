package campus;

import java.sql.*;
import java.util.*;

/** Small JDBC boundary. Each request owns its connection; statements always bind values. */
public final class Database {
    private final String url, user, password;
    public Database(String url, String user, String password) throws SQLException {
        if (url == null || !(url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:h2:")))
            throw new IllegalArgumentException("Expected a MySQL or explicit demo/test H2 JDBC URL");
        this.url=WindowsH2FilePath.adapt(url); this.user=user == null ? "" : user; this.password=password == null ? "" : password;
        initialize();
    }
    public Connection connect() throws SQLException {
        Connection c=DriverManager.getConnection(url, user, password);
        // Read-committed plus parent-row locking prevents stale snapshots during competing claim approvals.
        c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        return c;
    }
    public boolean isDemo() { return url.startsWith("jdbc:h2:"); }
    private void initialize() throws SQLException {
        String schema = """
CREATE TABLE IF NOT EXISTS users (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(80) NOT NULL, email VARCHAR(254) NOT NULL UNIQUE, password_hash VARCHAR(512) NOT NULL, role VARCHAR(10) NOT NULL DEFAULT 'USER', disabled BOOLEAN NOT NULL DEFAULT FALSE);
CREATE TABLE IF NOT EXISTS sessions (token_hash VARCHAR(64) PRIMARY KEY, user_id BIGINT NOT NULL, expires_at BIGINT NOT NULL, FOREIGN KEY (user_id) REFERENCES users(id));
CREATE TABLE IF NOT EXISTS reports (id BIGINT AUTO_INCREMENT PRIMARY KEY, owner_id BIGINT NOT NULL, kind VARCHAR(10) NOT NULL, title VARCHAR(120) NOT NULL, description VARCHAR(3000) NOT NULL, category VARCHAR(30) NOT NULL, location VARCHAR(160) NOT NULL, event_date VARCHAR(10) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'PENDING', created_at VARCHAR(30) NOT NULL, updated_at VARCHAR(30) NOT NULL, FOREIGN KEY (owner_id) REFERENCES users(id));
CREATE TABLE IF NOT EXISTS claims (id BIGINT AUTO_INCREMENT PRIMARY KEY, report_id BIGINT NOT NULL, claimant_id BIGINT NOT NULL, evidence VARCHAR(2000) NOT NULL, message VARCHAR(1000) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'PENDING', created_at VARCHAR(30) NOT NULL, FOREIGN KEY (report_id) REFERENCES reports(id), FOREIGN KEY (claimant_id) REFERENCES users(id));
CREATE TABLE IF NOT EXISTS audit_events (id BIGINT AUTO_INCREMENT PRIMARY KEY, actor_id BIGINT NOT NULL, action VARCHAR(60) NOT NULL, target_id BIGINT NOT NULL, created_at VARCHAR(30) NOT NULL, FOREIGN KEY (actor_id) REFERENCES users(id));

""";
        try (Connection c=connect(); Statement s=c.createStatement()) {
            for (String sql:schema.split(";")) if (!sql.isBlank()) s.execute(sql);
        }
    }
    public static PreparedStatement prepare(Connection c,String sql,Object... args) throws SQLException {
        PreparedStatement s=c.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
        try { for(int i=0;i<args.length;i++) s.setObject(i+1,args[i]); return s; }
        catch(SQLException e) { s.close(); throw e; }
    }
    public static int update(Connection c,String sql,Object... args) throws SQLException {
        try(PreparedStatement s=prepare(c,sql,args)) { return s.executeUpdate(); }
    }
    public static long insert(Connection c,String sql,Object... args) throws SQLException {
        try(PreparedStatement s=prepare(c,sql,args)) {
            s.executeUpdate(); try(ResultSet r=s.getGeneratedKeys()) { if(r.next()) return r.getLong(1); }
            throw new SQLException("Missing generated key");
        }
    }
    public static long count(Connection c,String sql,Object... args) throws SQLException {
        try(PreparedStatement s=prepare(c,sql,args); ResultSet r=s.executeQuery()) { r.next(); return r.getLong(1); }
    }
}
