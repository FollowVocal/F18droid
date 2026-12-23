package android.net;
import java.io.*;
public class LocalServerSocket implements Closeable {
    public LocalServerSocket(FileDescriptor fd) throws IOException {}
    public LocalSocket accept() throws IOException { return new LocalSocket(); }
    public void close() throws IOException {}
}
