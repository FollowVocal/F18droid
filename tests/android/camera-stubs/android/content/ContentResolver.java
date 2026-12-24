package android.content;
import android.database.Cursor;
import android.net.Uri;
import java.io.InputStream;
import java.io.OutputStream;
public class ContentResolver {
    public Uri insert(Uri uri, ContentValues values) { return null; }
    public OutputStream openOutputStream(Uri uri, String mode) { return null; }
    public InputStream openInputStream(Uri uri) { return null; }
    public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    public int delete(Uri uri, String selection, String[] args) { return 0; }
}
