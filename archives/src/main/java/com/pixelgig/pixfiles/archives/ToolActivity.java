package com.pixelgig.pixfiles.archives;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import org.apache.commons.compress.archivers.sevenz.*;
import androidx.core.content.FileProvider;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.widget.*;
import android.view.View;
import androidx.documentfile.provider.DocumentFile;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public class ToolActivity extends Activity {
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    LinearLayout body;
    TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView page = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(36, 90, 36, 100);
        page.addView(body);
        setContentView(page);
        home();
    }

    TextView line(String text) {
        TextView label = new TextView(this);
        label.setTextSize(17);
        label.setPadding(0, 16, 0, 16);
        label.setText(text);
        body.addView(label);
        return label;
    }

    void button(String title, View.OnClickListener run) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(title);
        button.setOnClickListener(run);
        body.addView(button);
    }

    interface Task { void run() throws Exception; }

    void submit(Task task) {
        body.removeAllViews();
        status = line("Working…");
        worker.execute(() -> {
            try { task.run(); }
            catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("Could not finish · " + e.getMessage());
                    button("Start again", v -> home());
                });
            }
        });
    }

    void check() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    File source;
    char[] password;
    final List<String> names = new ArrayList<>();
    final Set<Integer> selected = new LinkedHashSet<>();
    boolean seven;
    File temp;

    void home() {
        body.removeAllViews();
        line("Archives").setTextSize(26);
        EditText input = new EditText(this);
        input.setHint("Password if required");
        input.setInputType(129);
        body.addView(input);
        button("Browse ZIP or 7z", v -> {
            password = input.getText().toString().toCharArray();
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE), 1);
        });
        button("Choose folder with split .7z.001 files", v -> {
            password = input.getText().toString().toCharArray();
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 2);
        });
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (code == 3) {
            DocumentFile folder = DocumentFile.fromTreeUri(this, uri);
            submit(() -> extract(folder));
            return;
        }
        submit(() -> {
            if (source != null) source.delete();
            source = File.createTempFile("source", ".bin", getCacheDir());
            try (OutputStream out = new FileOutputStream(source)) {
                if (code == 1) {
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        copy(in, out, 2147483648L);
                    }
                } else {
                    TreeMap<String,DocumentFile> parts = new TreeMap<>();
                    for (DocumentFile part : DocumentFile.fromTreeUri(this,uri).listFiles()) {
                        String name = part.getName();
                        if (name != null && name.matches("(?i).*\\.7z\\.[0-9]{3}")) parts.put(name,part);
                    }
                    if (parts.isEmpty()) throw new IOException("No .7z.001 set found");
                    String first = parts.firstKey();
                    String prefix = first.substring(0,first.length()-3);
                    for (int n = 1; n <= parts.size(); n++) {
                        String name = prefix + String.format(Locale.ROOT,"%03d",n);
                        if (!parts.containsKey(name)) throw new IOException("Missing " + name + " or multiple sets in folder");
                        try (InputStream in = getContentResolver().openInputStream(parts.get(name).getUri())) {
                            copy(in,out,2147483648L - source.length());
                        }
                    }
                }
            }
            try (InputStream in = new FileInputStream(source)) { seven = in.read() == 0x37; }
            selected.clear();
            names.clear();
            read(null, null);
            runOnUiThread(this::browse);
        });
    }

    void copy(InputStream in, OutputStream out, long remaining) throws Exception {
        byte[] buffer = new byte[65536];
        for (int n; (n = in.read(buffer)) != -1;) {
            check();
            remaining -= n;
            if (remaining < 0) throw new IOException("Size limit exceeded");
            out.write(buffer,0,n);
        }
    }

    void member(String name, int index, Set<Integer> wanted, InputStream in, DocumentFile dir) throws Exception {
        check();
        if (wanted == null) {
            if (names.size() >= 5000) throw new IOException("Archive exceeds 5,000 files");
            names.add(name);
            return;
        }
        if (!wanted.contains(index)) return;
        String base = new File(name.replace('\\','/')).getName();
        if (base.isEmpty() || base.equals(".") || base.equals("..") || base.indexOf(0) >= 0)
            throw new IOException("Invalid member name");
        if (dir == null) {
            File previews = new File(getCacheDir(), "previews");
            previews.mkdirs();
            temp = File.createTempFile("view", "-" + base, previews);
            try (OutputStream out = new FileOutputStream(temp)) { copy(in,out,33554432L); }
        } else {
            if (dir.findFile(base) != null) throw new IOException("Already exists · " + base);
            DocumentFile target = dir.createFile("application/octet-stream", base);
            if (target == null) throw new IOException("Cannot create " + base);
            try (OutputStream out = getContentResolver().openOutputStream(target.getUri())) {
                copy(in,out,536870912L);
            } catch (Exception error) { target.delete(); throw error; }
        }
    }

    void read(Set<Integer> wanted, DocumentFile dir) throws Exception {
        int index = 0;
        if (seven) {
            SevenZFile.Builder builder = SevenZFile.builder().setFile(source).setMaxMemoryLimitKb(65536);
            if (password.length > 0) builder.setPassword(password);
            try (SevenZFile archive = builder.get()) {
                for (SevenZArchiveEntry e : archive.getEntries()) {
                    if (e.isDirectory()) continue;
                    if (wanted == null) member(e.getName(),index,null,null,null);
                    else if (wanted.contains(index)) {
                        try (InputStream in = archive.getInputStream(e)) { member(e.getName(),index,wanted,in,dir); }
                    }
                    index++;
                }
            }
        } else {
            try (ZipFile archive = new ZipFile(source,password)) {
                for (FileHeader e : archive.getFileHeaders()) {
                    if (e.isDirectory()) continue;
                    if (wanted == null) member(e.getFileName(),index,null,null,null);
                    else if (wanted.contains(index)) {
                        try (InputStream in = archive.getInputStream(e)) { member(e.getFileName(),index,wanted,in,dir); }
                    }
                    index++;
                }
            }
        }
    }

    void extract(DocumentFile dir) throws Exception {
        if (dir == null) throw new IOException("Folder unavailable");
        read(selected,dir);
        runOnUiThread(() -> { home(); line("Extracted " + selected.size() + " files"); });
    }

    void browse() {
        body.removeAllViews();
        line(names.size() + " files · Choose one to preview");
        button("Open another archive", v -> home());
        button("Preview selected", v -> {
            if (selected.size() != 1) return;
            submit(() -> {
                read(selected,null);
                Uri uri = FileProvider.getUriForFile(this,getPackageName()+".preview",temp);
                runOnUiThread(() -> {
                    browse();
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri,getContentResolver().getType(uri))
                            .setClassName(getPackageManager().checkSignatures(getPackageName(), "com.pixelgig.pixfiles.test")
                                == android.content.pm.PackageManager.SIGNATURE_MATCH ? "com.pixelgig.pixfiles.test" :
                                "com.pixelgig.pixfiles","dev.fast.files.Viewer")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    } catch (ActivityNotFoundException e) { line("Install PixFiles to preview"); }
                });
            });
        });
        button("Extract selected into one folder", v -> {
            if (!selected.isEmpty()) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),3);
        });
        for (int i = 0; i < names.size(); i++) {
            int id = i;
            CheckBox box = new CheckBox(this);
            box.setText(names.get(i));
            box.setChecked(selected.contains(i));
            box.setOnCheckedChangeListener((b,on) -> { if (on) selected.add(id); else selected.remove(id); });
            body.addView(box);
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (source != null) source.delete();
        if (password != null) Arrays.fill(password,'\0');
    }
}
