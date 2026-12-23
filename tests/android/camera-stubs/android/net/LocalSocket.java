package android.net;
import java.io.*;
public class LocalSocket implements Closeable {
    public static final int SOCKET_STREAM = 1;
    private Credentials creds = new Credentials(1000);
    private InputStream in = new ByteArrayInputStream(new byte[0]);
    private OutputStream out = new ByteArrayOutputStream();
    public int closeCount;
    public LocalSocket() {}
    public LocalSocket(int sockType) throws IOException {}
    public Credentials getPeerCredentials() { return creds; }
    public void setPeerCredentials(Credentials c) { creds = c; }
    public void setInputStream(InputStream i) { in = i; }
    public void bind(LocalSocketAddress a) throws IOException {}
    public void setSoTimeout(int ms) throws IOException {}
    public InputStream getInputStream() throws IOException { return in; }
    public OutputStream getOutputStream() throws IOException { return out; }
    public int getOutputStreamSize() { return ((ByteArrayOutputStream)out).size(); }
    public void shutdownInput() throws IOException {}
    public void shutdownOutput() throws IOException {}
    public FileDescriptor getFileDescriptor() throws IOException { return new FileDescriptor(); }
    public void close() throws IOException { closeCount++; }
}
