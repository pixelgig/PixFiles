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
        body.setPadding(dp(18), dp(44), dp(18), dp(52));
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

    int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    final int[] colors = {0xff69ddba,0xff8eaaff,0xffffaa65,0xffff80ae,0xffc5a3ff,0xff778493,0xff343f49};
    final String[] categories = {"Photos","Videos","Audio","Documents","Installers & archives","Other & system","Available"};
    int kind(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        String ext = name.substring(name.lastIndexOf('.')+1);
        String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null) {
            if (mime.startsWith("image/")) return 0;
            if (mime.startsWith("video/")) return 1;
            if (mime.startsWith("audio/")) return 2;
            if (mime.startsWith("text/")) return 3;
        }
        if (ext.matches("pdf|docx?|xlsx?|pptx?|odt|epub")) return 3;
        if (ext.matches("apk|apks|zip|rar|7z|tar|gz")) return 4;
        return 5;
    }

    void volume(android.os.storage.StorageVolume volume) {
        File dir = volume.getDirectory();
        if (dir == null || dir.getTotalSpace() <= 0) return;
        long capacity = dir.getTotalSpace(), free = dir.getUsableSpace(), used = capacity-free;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18),dp(18),dp(18),dp(18));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,new int[]{0xff213c40,0xff171c26});
        bg.setCornerRadius(dp(26));
        panel.setBackground(bg);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(8),0,dp(12));
        body.addView(panel,params);
        TextView name = new TextView(this);
        name.setText(volume.isPrimary() ? "Internal storage" : volume.getDescription(this));
        name.setTextColor(Color.WHITE);
        name.setTextSize(20);
        panel.addView(name);
        long[] values = {0,0,0,0,0,used,free};
        View ring = new View(this) {
            protected void onDraw(Canvas canvas) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                float x=getWidth()/2f,y=getHeight()/2f,r=Math.min(x,y)-dp(12),angle=-90;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(15));
                for(int i=0;i<values.length;i++){
                    p.setColor(colors[i]);
                    float arc=360f*values[i]/capacity;
                    canvas.drawArc(x-r,y-r,x+r,y+r,angle,arc,false,p);
                    angle+=arc;
                }
                p.setStyle(Paint.Style.FILL);
                p.setTextAlign(Paint.Align.CENTER);
                p.setColor(Color.WHITE);
                p.setTextSize(dp(28));
                canvas.drawText(Math.round(100.0*used/capacity)+"%",x,y,p);
                p.setTextSize(dp(13));
                canvas.drawText(size(used)+" used",x,y+dp(21),p);
            }
        };
        panel.addView(ring,-1,dp(182));
        TextView info = new TextView(this);
        info.setTextColor(Color.WHITE);
        info.setText(size(capacity)+" total     •     "+size(free)+" available");
        info.setGravity(android.view.Gravity.CENTER);
        panel.addView(info);
        Button scan = new Button(this);
        scan.setAllCaps(false);
        scan.setText("Analyze & clean");
        panel.addView(scan);
        scan.setOnClickListener(v -> {
            if (!android.os.Environment.isExternalStorageManager()) {
                info.setText("Enable All files access in PixFiles permissions or choose a folder below.");
                return;
            }
            scan.setEnabled(false);
            scan.setText("Scanning shared files…");
            worker.execute(() -> {
                long[] totals = new long[7];
                totals[6]=free;
                ArrayDeque<File> dirs = new ArrayDeque<>();
                dirs.push(dir);
                List<List<File>> groups = new ArrayList<>();
                for(int i=0;i<6;i++) groups.add(new ArrayList<>());
                int skipped=0;
                while(!dirs.isEmpty()) {
                    if(Thread.currentThread().isInterrupted() || !panel.isAttachedToWindow()) return;
                    File[] children=dirs.pop().listFiles();
                    if(children==null){skipped++; continue;}
                    for(File f:children){
                        if(f.isHidden() || java.nio.file.Files.isSymbolicLink(f.toPath())) continue;
                        if(f.isDirectory()){
                            if(!f.getParentFile().getName().equals("Android") || !Arrays.asList("data","obb").contains(f.getName())) dirs.push(f);
                        } else if(f.isFile()){
                            int k=kind(f);
                            totals[k]+=f.length();
                            groups.get(k).add(f);
                        }
                    }
                }
                for(List<File> files:groups) {
                    Map<File,Long> lengths=new HashMap<>();
                    for(File f:files) lengths.put(f,f.length());
                    files.sort(Comparator.<File>comparingLong(lengths::get).reversed());
                }
                long remainder=used;
                for(int i=0;i<5;i++) { totals[i]=Math.min(remainder,totals[i]); remainder-=totals[i]; }
                totals[5]=remainder;
                int errors=skipped;
                runOnUiThread(() -> {
                    System.arraycopy(totals,0,values,0,7);
                    ring.invalidate();
                    panel.removeView(scan);
                    for(int i=0;i<6;i++){
                        int k=i;
                        TextView row=new TextView(this);
                        row.setTextColor(colors[i]);
                        row.setTextSize(16);
                        row.setPadding(0,dp(14),0,dp(14));
                        row.setText("●  "+categories[i]+"     "+size(values[i])+(groups.get(i).isEmpty()?"":"    ›"));
                        if(!groups.get(i).isEmpty()) row.setOnClickListener(b -> clean(dir,k,groups.get(k)));
                        panel.addView(row);
                    }
                    TextView note=new TextView(this);
                    note.setTextColor(0xffbdcad4);
                    note.setText("Tap a category to review shared files by size. System, hidden and unavailable space is included in Other. Skipped folders · "+errors);
                    panel.addView(note);
                });
            });
        });
    }

    void clean(File dir,int category,List<File> files) {
        submit(() -> {
            List<File> candidates=new ArrayList<>();
            List<String> labels=new ArrayList<>();
            List<Long> lengths=new ArrayList<>(), dates=new ArrayList<>();
            for(File f:files){
                check();
                if(!f.isFile() || !f.canWrite() || !f.getCanonicalFile().equals(f)) continue;
                long n=f.length();
                candidates.add(f);
                lengths.add(n);
                dates.add(f.lastModified());
                labels.add(size(n)+"  ·  "+f.getPath().substring(dir.getPath().length()+1));
            }
            runOnUiThread(() -> {
                Set<Integer> picks=new HashSet<>();
                new AlertDialog.Builder(this).setTitle(categories[category]+" · largest first")
                    .setMultiChoiceItems(labels.toArray(new String[0]),null,(dialog,i,on)->{
                        if(on) picks.add(i); else picks.remove(i);
                    }).setOnCancelListener(d->home()).setNegativeButton("Back",(d,w)->home())
                    .setPositiveButton("Review",(d,w)->{
                        if(picks.isEmpty()){home();return;}
                        long amount=picks.stream().mapToLong(lengths::get).sum();
                        new AlertDialog.Builder(this).setTitle("Delete "+picks.size()+" files permanently?")
                            .setMessage(size(amount)+" will bypass the recycle bin. This cannot be undone.")
                            .setOnCancelListener(x->home()).setNegativeButton("Cancel",(x,y)->home())
                            .setPositiveButton("Delete",(x,y)->submit(()->{
                                int count=0;
                                for(int i:picks){
                                    check();
                                    File f=candidates.get(i);
                                    if(f.isFile() && f.getCanonicalFile().equals(f) && f.length()==lengths.get(i)
                                        && f.lastModified()==dates.get(i) && f.delete()) count++;
                                }
                                int removed=count;
                                runOnUiThread(()->{home();Toast.makeText(this,"Deleted "+removed+" of "+picks.size(),Toast.LENGTH_LONG).show();});
                            })).show();
                    }).show();
            });
        });
    }

    void home() {
        body.removeAllViews();
        line("Storage Analyzer").setTextSize(28);
        for(android.os.storage.StorageVolume v:getSystemService(android.os.storage.StorageManager.class).getStorageVolumes()) volume(v);
        line("Duplicates & similar photos").setTextSize(21);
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
