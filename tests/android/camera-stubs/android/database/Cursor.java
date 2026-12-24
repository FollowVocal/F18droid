package android.database;
public interface Cursor {
    boolean moveToFirst();
    default boolean moveToNext() { return false; }
    int getColumnIndex(String columnName);
    int getInt(int columnIndex);
    long getLong(int columnIndex);
    String getString(int columnIndex);
    void close();
}
