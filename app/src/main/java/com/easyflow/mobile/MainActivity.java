package com.easyflow.mobile;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_PICK = 1001;
    private static final int MAX_FILES = 100;
    private TextView statusText, pathText;
    private Button selectButton, shareButton, photoButton, openFolderButton;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Uri lastOutputUri;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        statusText = findViewById(R.id.statusText);
        pathText = findViewById(R.id.pathText);
        selectButton = findViewById(R.id.selectButton);
        shareButton = findViewById(R.id.shareButton);
        photoButton = findViewById(R.id.photoButton);
        openFolderButton = findViewById(R.id.openFolderButton);
        refreshOutputPath();
        statusText.setText("EasyFlow v1.4：Excel 穩定轉檔保留；另加入紙本拍照辨識測試。");
        selectButton.setOnClickListener(v -> pickExcelFiles());
        shareButton.setOnClickListener(v -> shareLastOutput());
        photoButton.setOnClickListener(v -> startActivity(new Intent(this, PhotoOcrActivity.class)));
        openFolderButton.setOnClickListener(v -> openOutputFolder());
    }

    private void refreshOutputPath() {
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        pathText.setText("輸出固定位置：\nDownload/EasyFlow/" + today + "/");
    }

    private void pickExcelFiles() {
        // ACTION_GET_CONTENT is intentionally used here instead of keeping a long-lived
        // MediaStore/Downloads Uri. Samsung/Android file pickers can sometimes return a
        // temporary content://media/external/downloads/... Uri that becomes unreadable
        // when conversion starts later. We copy the selected files to app cache immediately.
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(Intent.createChooser(intent, "選擇 Excel 加班資料"), REQ_PICK);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        LinkedHashSet<Uri> set = new LinkedHashSet<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) set.add(data.getClipData().getItemAt(i).getUri());
        }
        if (data.getData() != null) set.add(data.getData());
        if (set.isEmpty()) return;
        if (set.size() > MAX_FILES) {
            Toast.makeText(this, "一次最多選擇 100 個 Excel，目前選了 " + set.size() + " 個。", Toast.LENGTH_LONG).show();
            return;
        }

        // ACTION_OPEN_DOCUMENT returns a document Uri. Persist the read permission first,
        // then copy immediately into app-private cache before any Excel parsing begins.
        try {
            final int takeFlags = data.getFlags() &
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            for (Uri uri : set) {
                try {
                    getContentResolver().takePersistableUriPermission(
                            uri, takeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                    // Some providers grant access without supporting persistable permissions.
                }
            }
            List<InputFile> cached = cacheSelectedFiles(new ArrayList<>(set));
            convertFiles(cached);
        } catch (Exception e) {
            setBusy(false);
            statusText.setText("讀取手機檔案失敗：\n" + e.getMessage()
                    + "\n\n請重新按『選擇 Excel』。若檔案選擇器停在「最近」，請先進入「下載」資料夾再選 .xlsx。 ");
            Toast.makeText(this, "無法讀取所選 Excel", Toast.LENGTH_LONG).show();
        }
    }

    private static class InputFile {
        final File file;
        final String displayName;
        InputFile(File file, String displayName) {
            this.file = file;
            this.displayName = displayName;
        }
    }

    private List<InputFile> cacheSelectedFiles(List<Uri> uris) throws Exception {
        File dir = new File(getCacheDir(), "easyflow-inputs");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("無法建立暫存資料夾。 ");
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();

        ArrayList<InputFile> result = new ArrayList<>();
        for (int i = 0; i < uris.size(); i++) {
            Uri uri = uris.get(i);
            String name = displayName(uri);
            File target = new File(dir, String.format(java.util.Locale.ROOT, "%03d.xlsx", i + 1));
            try (InputStream in = getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(target)) {
                if (in == null) throw new Exception("系統無法開啟：" + name);
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            } catch (Exception e) {
                throw new Exception("讀不到「" + name + "」：" + e.getMessage(), e);
            }
            result.add(new InputFile(target, name));
        }
        return result;
    }

    private void setBusy(boolean busy) {
        selectButton.setEnabled(!busy);
        selectButton.setText(busy ? "正在轉換，請稍候…" : "選擇 Excel 並開始轉換");
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        String s = uri.getLastPathSegment();
        return s == null ? "Excel.xlsx" : s;
    }

    private void convertFiles(List<InputFile> files) {
        setBusy(true);
        shareButton.setEnabled(false);
        statusText.setText("已選 " + files.size() + " 個 Excel，正在掃描所有日期分頁…");
        executor.execute(() -> {
            try {
                ArrayList<EasyFlowConverter.Record> all = new ArrayList<>();
                int okFiles = 0, skippedFiles = 0, sheets = 0;
                for (int i = 0; i < files.size(); i++) {
                    InputFile inputFile = files.get(i);
                    String name = inputFile.displayName;
                    final int idx = i + 1;
                    runOnUiThread(() -> statusText.setText("正在處理第 " + idx + " / " + files.size() + " 個：\n" + name));
                    try (InputStream in = new FileInputStream(inputFile.file)) {
                        EasyFlowConverter.SourceResult r = EasyFlowConverter.collectRecords(in, name);
                        sheets += r.sheetsScanned;
                        if (r.records.isEmpty()) skippedFiles++;
                        else { all.addAll(r.records); okFiles++; }
                    } catch (Exception e) {
                        throw new Exception("「" + name + "」轉換失敗：" + e.getMessage(), e);
                    }
                }
                if (all.isEmpty()) throw new Exception("找不到可轉換的工號、姓名與加班時間。請確認 Excel 分頁名稱包含日期。 ");
                int before = all.size();
                List<EasyFlowConverter.Record> records = EasyFlowConverter.dedupe(all);
                int removed = before - records.size();
                String baseName = EasyFlowConverter.outputName(records);
                Uri outUri = createUniqueDownloadFile(baseName);
                if (outUri == null) throw new Exception("無法建立輸出檔案。 ");
                try {
                    try (InputStream template = getAssets().open("EasyFlow_Template.xlsx");
                         OutputStream out = getContentResolver().openOutputStream(outUri, "w")) {
                        if (out == null) throw new Exception("無法寫入輸出檔案。 ");
                        EasyFlowConverter.writeOutput(template, records, out);
                    }
                    publishDownloadFile(outUri);
                } catch (Exception e) {
                    try { getContentResolver().delete(outUri, null, null); } catch (Exception ignored) {}
                    throw e;
                }
                lastOutputUri = outUri;
                int finalOk = okFiles, finalSkipped = skippedFiles, finalSheets = sheets, finalRemoved = removed;
                runOnUiThread(() -> {
                    setBusy(false);
                    shareButton.setEnabled(true);
                    refreshOutputPath();
                    String msg = "完成！共 " + records.size() + " 筆資料\n"
                            + "成功讀取：" + finalOk + " 個 Excel\n"
                            + "日期分頁：" + finalSheets + " 個";
                    if (finalRemoved > 0) msg += "\n已移除重複：" + finalRemoved + " 筆";
                    if (finalSkipped > 0) msg += "\n略過：" + finalSkipped + " 個無可轉資料檔案";
                    msg += "\n\n已存到今天日期資料夾。";
                    statusText.setText(msg);
                    Toast.makeText(MainActivity.this, "EasyFlow 轉換完成", Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    setBusy(false);
                    statusText.setText("轉換失敗：\n" + e.getMessage());
                    Toast.makeText(MainActivity.this, "轉換失敗", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private Uri createUniqueDownloadFile(String wantedName) throws Exception {
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String relative = "Download/EasyFlow/" + today + "/";
        String name = wantedName;
        int n = 2;
        while (downloadNameExists(relative, name)) {
            int dot = wantedName.toLowerCase().lastIndexOf(".xlsx");
            String stem = dot >= 0 ? wantedName.substring(0, dot) : wantedName;
            name = stem + "_" + n + ".xlsx";
            n++;
        }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        cv.put(MediaStore.Downloads.RELATIVE_PATH, relative);
        cv.put(MediaStore.Downloads.IS_PENDING, 1);
        return getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
    }

    private void publishDownloadFile(Uri uri) {
        ContentValues done = new ContentValues();
        done.put(MediaStore.Downloads.IS_PENDING, 0);
        getContentResolver().update(uri, done, null, null);
    }

    private boolean downloadNameExists(String relative, String name) {
        String[] proj = {MediaStore.Downloads._ID};
        String sel = MediaStore.Downloads.RELATIVE_PATH + "=? AND " + MediaStore.Downloads.DISPLAY_NAME + "=?";
        try (Cursor c = getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, new String[]{relative, name}, null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) { return false; }
    }


    private void openOutputFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setType("vnd.android.document/directory");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            Toast.makeText(this, "請進入 Download > EasyFlow > 今天日期", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.setType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivity(i);
        }
    }

    private void shareLastOutput() {
        if (lastOutputUri == null) return;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        send.putExtra(Intent.EXTRA_STREAM, lastOutputUri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "分享 EasyFlow Excel"));
    }

    @Override protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }
}
