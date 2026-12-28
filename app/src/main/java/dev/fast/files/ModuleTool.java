package dev.fast.files;

import android.app.Activity;
import android.content.*;
import android.os.Bundle;
import android.net.Uri;
import android.view.View;
import java.io.File;

public abstract class ModuleTool extends ContextWrapper {
    protected static final int RESULT_OK = Activity.RESULT_OK;
    private final Activity host;

    protected ModuleTool(Activity host) {
        super(host);
        this.host = host;
    }
    protected void setContentView(View view) { host.setContentView(view); }
    protected void runOnUiThread(Runnable action) {
        host.runOnUiThread(() -> {
            if (!host.isFinishing() && !host.isDestroyed()) action.run();
        });
    }
    protected void startActivityForResult(Intent intent, int code) {
        host.startActivityForResult(intent, code);
    }
    protected Uri previewUri(File file) {
        return androidx.core.content.FileProvider.getUriForFile(host, getPackageName() + ".files", file);
    }
    public void onCreate(Bundle state) {}
    public void onActivityResult(int code, int result, Intent data) {}
    public void onDestroy() {}
}
