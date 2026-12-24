package android.database;
public interface Cursor extends AutoCloseable {
    boolean moveToFirst();
    default boolean moveToNext() { return false; }
    int getColumnIndex(String columnName);
    default int getColumnIndexOrThrow(String columnName) { return getColumnIndex(columnName); }
    int getInt(int columnIndex);
    long getLong(int columnIndex);
    String getString(int columnIndex);
    void close();
}
