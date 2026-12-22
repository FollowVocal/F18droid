package android.app;

import android.content.Context;
import android.content.Intent;

public class Activity extends Context {
    public Intent started;
    public String getString(int id) { return "string-" + id; }
    public void startActivity(Intent intent) { started = intent; }
}
