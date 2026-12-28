package com.pixelgig.pixfiles.storage;

import android.graphics.*;
import android.text.format.Formatter;
import java.security.MessageDigest;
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

public class ToolActivity extends dev.fast.files.ModuleTool {
    public ToolActivity(Activity host) { super(host); }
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

    @Override public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    DocumentFile root;
    EditText exclusions;
    CheckBox similar;
    final Map<Long,List<DocumentFile>> sizes = new HashMap<>();
    final Map<Long,List<DocumentFile>> photos = new HashMap<>();
    final Map<String,List<DocumentFile>> matches = new LinkedHashMap<>();
    final Map<DocumentFile,String> paths = new HashMap<>();
    final Set<DocumentFile> selected = new HashSet<>();
    long total;
    int unreadable;

    void home() {
        body.removeAllViews();
        line("Storage review").setTextSize(26);
        button("Choose phone, SD card or USB folder", v ->
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 1));
        if (root == null) return;
        line(root.getName());
        exclusions = new EditText(this);
        exclusions.setHint("Skip folder names, separated by commas");
        body.addView(exclusions);
        similar = new CheckBox(this);
        similar.setText("Look for visually similar photos");
        body.addView(similar);
        button("Scan folder", v -> {
            Set<String> skip = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String s : exclusions.getText().toString().split(",")) skip.add(s.trim());
            boolean images = similar.isChecked();
            submit(() -> scan(skip, images));
        });
    }

    @Override public void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null) return;
        root = DocumentFile.fromTreeUri(this, data.getData());
        home();
    }

    String digest(DocumentFile file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = getContentResolver().openInputStream(file.getUri())) {
            byte[] b = new byte[65536];
            long count = 0;
            for (int n; (n = in.read(b)) != -1;) {
                check();
                md.update(b, 0, n);
                count += n;
            }
            if (count != file.length() || count == 0) throw new IOException("File changed");
        }
        return Arrays.toString(md.digest());
    }

    void photo(DocumentFile file) throws Exception {
        Bitmap thumb = getContentResolver().loadThumbnail(file.getUri(), new android.util.Size(96,96), null);
        Bitmap small = Bitmap.createScaledBitmap(thumb, 9, 8, true);
        long hash = 0;
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++)
                hash = (hash << 1) | (Color.valueOf(small.getPixel(x,y)).luminance() >
                    Color.valueOf(small.getPixel(x+1,y)).luminance() ? 1 : 0);
        photos.computeIfAbsent(hash, k -> new ArrayList<>()).add(file);
    }

    void scan(Set<String> skip, boolean images) throws Exception {
        total = 0;
        unreadable = 0;
        paths.clear(); sizes.clear(); photos.clear(); matches.clear(); selected.clear();
        Deque<DocumentFile> folders = new ArrayDeque<>();
        folders.push(root);
        paths.put(root, root.getName());
        Set<Uri> seen = new HashSet<>();
        while (!folders.isEmpty()) {
            DocumentFile dir = folders.pop();
            if (!seen.add(dir.getUri())) continue;
            for (DocumentFile f : dir.listFiles()) {
                check();
                String name = f.getName();
                if (name == null || (f.isDirectory() && skip.contains(name))) continue;
                paths.put(f, paths.get(dir) + "/" + name);
                if (f.isDirectory()) { folders.push(f); continue; }
                long size = f.length();
                total += size;
                if (size > 0) sizes.computeIfAbsent(size, k -> new ArrayList<>()).add(f);
                if (images && String.valueOf(f.getType()).startsWith("image/")) {
                    try { photo(f); } catch (Exception ignored) { unreadable++; }
                }
            }
        }
        for (List<DocumentFile> group : sizes.values()) {
            if (group.size() < 2) continue;
            for (DocumentFile f : group) {
                check();
                try { matches.computeIfAbsent(digest(f), k -> new ArrayList<>()).add(f); }
                catch (IOException | SecurityException e) { unreadable++; }
            }
        }
        runOnUiThread(this::review);
    }

    String size(long bytes) { return Formatter.formatShortFileSize(this, bytes); }

    void review() {
        body.removeAllViews();
        line("Scanned " + size(total) + " · " + unreadable + " read errors");
        button("New scan", v -> home());
        line("Largest files");
        sizes.keySet().stream().sorted(Comparator.reverseOrder()).flatMap(n -> sizes.get(n).stream())
            .limit(10).forEach(f -> line(size(f.length()) + "  " + paths.get(f)));
        status = line("Exact duplicates · First copy protected");
        Map<DocumentFile,Long> bytes = new HashMap<>();
        for (List<DocumentFile> group : matches.values()) {
            if (group.size() < 2) continue;
            line("Keep  " + paths.get(group.get(0)));
            for (DocumentFile f : group.subList(1, group.size())) {
                bytes.put(f, f.length());
                CheckBox pick = new CheckBox(this);
                pick.setText(paths.get(f));
                pick.setOnCheckedChangeListener((view, checked) -> {
                    if (checked) selected.add(f); else selected.remove(f);
                    status.setText("Recover " + size(selected.stream().mapToLong(bytes::get).sum()));
                });
                body.addView(pick);
            }
        }
        if (bytes.isEmpty()) line("No exact duplicates found");
        else button("Review removal", v -> {
            if (selected.isEmpty()) return;
            new AlertDialog.Builder(this).setTitle("Permanently delete " + selected.size() + " copies?")
                .setMessage("The first copy in each group will be kept. This cannot be undone.")
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (d,w) -> submit(() -> {
                    int removed = 0;
                    for (Map.Entry<String,List<DocumentFile>> entry : matches.entrySet()) {
                        for (DocumentFile f : entry.getValue()) {
                            if (!selected.contains(f)) continue;
                            DocumentFile keep = entry.getValue().get(0);
                            if (keep.getUri().equals(f.getUri())) continue;
                            if (digest(f).equals(entry.getKey()) && digest(keep).equals(entry.getKey()) && f.delete()) removed++;
                        }
                    }
                    int count = removed;
                    runOnUiThread(() -> { home(); line("Deleted " + count + " of " + selected.size()); });
                })).show();
        });
        line("Similar photos · Review only");
        for (List<DocumentFile> group : photos.values()) {
            if (group.size() < 2) continue;
            line("Matching visual pattern");
            for (DocumentFile f : group) button(paths.get(f), v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(f.getUri(), "image/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                } catch (ActivityNotFoundException e) { line("No photo viewer available"); }
            });
        }
    }
}
