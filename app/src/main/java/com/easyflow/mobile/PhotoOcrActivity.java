package com.easyflow.mobile;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.*;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

public class PhotoOcrActivity extends Activity {
    private static final int REQ_CAMERA=2001, REQ_GALLERY=2002, REQ_CAMERA_PERMISSION=2003;
    private EditText ocrText;
    private TextView status;
    private Uri cameraUri;
    private TextRecognizer recognizer;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_photo_ocr);
        ocrText=findViewById(R.id.ocrText);
        status=findViewById(R.id.ocrStatus);
        recognizer= TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        findViewById(R.id.cameraButton).setOnClickListener(v->startCamera());
        findViewById(R.id.galleryButton).setOnClickListener(v->pickPhoto());
        findViewById(R.id.saveTextButton).setOnClickListener(v->saveReviewedText());
    }

    private void startCamera() {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)!= PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,new String[]{android.Manifest.permission.CAMERA},REQ_CAMERA_PERMISSION);
            return;
        }
        try {
            File dir=new File(getCacheDir(),"camera"); dir.mkdirs();
            File f=new File(dir,"overtime_photo.jpg");
            cameraUri= FileProvider.getUriForFile(this,getPackageName()+".fileprovider",f);
            Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT,cameraUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i,REQ_CAMERA);
        } catch(Exception e) { status.setText("無法開啟相機："+e.getMessage()); }
    }

    private void pickPhoto() {
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i,REQ_GALLERY);
    }

    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g) {
        super.onRequestPermissionsResult(r,p,g);
        if(r==REQ_CAMERA_PERMISSION && g.length>0 && g[0]==PackageManager.PERMISSION_GRANTED) startCamera();
        else status.setText("需要相機權限才能直接拍照；也可以改用『從相簿選照片』。");
    }

    @Override protected void onActivityResult(int r,int c,Intent data) {
        super.onActivityResult(r,c,data);
        if(c!=RESULT_OK) return;
        Uri uri=null;
        if(r==REQ_CAMERA) uri=cameraUri;
        else if(r==REQ_GALLERY && data!=null) uri=data.getData();
        if(uri!=null) recognize(uri);
    }

    private void recognize(Uri uri) {
        status.setText("正在辨識，請稍候…");
        ocrText.setText("");
        try {
            InputImage image=InputImage.fromFilePath(this,uri);
            recognizer.process(image)
                .addOnSuccessListener(this::showResult)
                .addOnFailureListener(e->status.setText("辨識失敗："+e.getMessage()));
        } catch(Exception e) { status.setText("照片讀取失敗："+e.getMessage()); }
    }

    private void showResult(Text result) {
        String text=result.getText();
        ocrText.setText(text);
        int lines=text.isEmpty()?0:text.split("\\r?\\n").length;
        status.setText("辨識完成，共約 "+lines+" 行。請人工核對卡號、姓名、時間、製令與備註後再保存。");
    }

    private void saveReviewedText() {
        String text=ocrText.getText().toString().trim();
        if(text.isEmpty()) { Toast.makeText(this,"目前沒有可保存的文字",Toast.LENGTH_LONG).show(); return; }
        try {
            String today=LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
            String relative="Download/EasyFlow/"+today+"/";
            String name="紙本加班表_OCR_"+System.currentTimeMillis()+".txt";
            ContentValues cv=new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME,name);
            cv.put(MediaStore.Downloads.MIME_TYPE,"text/plain");
            cv.put(MediaStore.Downloads.RELATIVE_PATH,relative);
            cv.put(MediaStore.Downloads.IS_PENDING,1);
            Uri out=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);
            if(out==null) throw new Exception("無法建立輸出檔");
            try(OutputStream os=getContentResolver().openOutputStream(out,"w")) {
                if(os==null) throw new Exception("無法寫入");
                os.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            ContentValues done=new ContentValues(); done.put(MediaStore.Downloads.IS_PENDING,0);
            getContentResolver().update(out,done,null,null);
            status.setText("已保存。\n位置：Download/EasyFlow/"+today+"/\n檔名："+name);
            Toast.makeText(this,"已保存到 EasyFlow 今天日期資料夾",Toast.LENGTH_LONG).show();
        } catch(Exception e) { status.setText("保存失敗："+e.getMessage()); }
    }

    @Override protected void onDestroy() {
        if(recognizer!=null) recognizer.close();
        super.onDestroy();
    }
}
