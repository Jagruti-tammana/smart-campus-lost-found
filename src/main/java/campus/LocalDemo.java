package campus;

import java.io.Console;
import java.util.Arrays;

/** Explicit loopback-only local demonstration. Never used by production deployment. */
public final class LocalDemo {
 public static void main(String[] args) throws Exception {
  String email=System.getenv("ADMIN_EMAIL"), password=System.getenv("ADMIN_PASSWORD");
  if(Arrays.asList(args).contains("--admin")) {
   Console console=System.console();
   if(console==null) throw new IllegalStateException("Open this launcher in a terminal to enter bootstrap credentials privately.");
   email=console.readLine("Initial administrator email: ");
   char[] secret=console.readPassword("New unique administrator password (10-128 characters): ");
   if(secret==null) return;
   try { password=new String(secret); } finally { Arrays.fill(secret,'\0'); }
  }
  Server server=new Server(new Server.Config("127.0.0.1",8080,"http://localhost:8080",
    "jdbc:h2:file:./data/campus;MODE=MySQL;DATABASE_TO_LOWER=TRUE","sa","",email,password));
  Runtime.getRuntime().addShutdownHook(new Thread(server::close));
  server.start();
  System.out.println("LOCAL H2 DEMO ONLY. Open http://localhost:8080. Ctrl+C stops the server.");
 }
}
