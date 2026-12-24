package android.database;
public interface Cursor {
    boolean moveToFirst();
    int getColumnIndex(String columnName);
    int getInt(int columnIndex);
    void close();
}
