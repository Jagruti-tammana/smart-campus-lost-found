package campus;

import org.h2.store.fs.FilePath;
import org.h2.store.fs.disk.FilePathDisk;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;

/**
 * H2 2.3 uses Files.isWritable, whose Windows ACL query can return false in a restricted
 * process even when a WRITE channel is permitted. A real write-open is the final authority:
 * it still enforces OS permissions and neither truncates nor changes the existing file.
 * Only local Windows H2 file databases use this adapter; MySQL and all other systems do not.
 */
public final class WindowsH2FilePath extends FilePathDisk {
    private static final String SCHEME="campusdisk";
    public static synchronized String adapt(String jdbcUrl) {
        if(!System.getProperty("os.name","").startsWith("Windows") || !jdbcUrl.startsWith("jdbc:h2:file:")) return jdbcUrl;
        FilePath.register(new WindowsH2FilePath());
        return "jdbc:h2:"+SCHEME+":"+jdbcUrl.substring("jdbc:h2:file:".length());
    }
    @Override public String getScheme() { return SCHEME; }
    @Override public WindowsH2FilePath getPath(String path) {
        WindowsH2FilePath file=new WindowsH2FilePath();
        file.name=path.startsWith(SCHEME+":")?path.substring(SCHEME.length()+1):path;
        return file;
    }
    @Override public String toString() { return SCHEME+":"+name; }
    @Override public boolean canWrite() {
        if(super.canWrite()) return true;
        if(!Files.isRegularFile(Path.of(name))) return false;
        try(FileChannel ignored=FileChannel.open(Path.of(name),StandardOpenOption.WRITE)) { return true; }
        catch(IOException | SecurityException e) { return false; }
    }
}
