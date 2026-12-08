package com.nishant.audiorecorder;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.widget.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {
    private Uri selectedAudioUri;
    private TextView tvFileName;
    private EditText etDelay;

    private final ActivityResultLauncher<Intent> audioPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), res -> {
                if (res.getResultCode() == Activity.RESULT_OK && res.getData() != null) {
                    selectedAudioUri = res.getData().getData();
                    if (selectedAudioUri != null) {
                        getContentResolver().takePersistableUriPermission(selectedAudioUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        tvFileName.setText(getFileName(selectedAudioUri));
                    }
                }
            });

    private final ActivityResultLauncher<Intent> screenCaptureLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), res -> {
                if (res.getResultCode() == Activity.RESULT_OK && res.getData() != null) {
                    int delay = 5;
                    try { delay = Integer.parseInt(etDelay.getText().toString().trim()); } catch (Exception ignored) {}
                    Intent serviceIntent = new Intent(this, RecorderService.class);
                    serviceIntent.setAction(RecorderService.ACTION_START);
                    serviceIntent.putExtra("resultCode", res.getResultCode());
                    serviceIntent.putExtra("data", res.getData());
                    serviceIntent.putExtra("audioUri", selectedAudioUri.toString());
                    serviceIntent.putExtra("delaySec", delay);
                    startForegroundService(serviceIntent);
                    moveTaskToBack(true);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 60, 48, 48);

        Button btnPick = new Button(this);
        btnPick.setText("AUDIO");
        btnPick.setBackgroundColor(Color.parseColor("#0D47A1"));
        btnPick.setTextColor(Color.WHITE);
        btnPick.setTextSize(18);
        layout.addView(btnPick);

        tvFileName = new TextView(this);
        tvFileName.setText("कोई ऑडियो नहीं चुना गया");
        tvFileName.setTextColor(Color.parseColor("#E65100"));
        tvFileName.setTextSize(16);
        tvFileName.setPadding(0, 32, 0, 32);
        layout.addView(tvFileName);

        etDelay = new EditText(this);
        etDelay.setText("5");
        etDelay.setHint("सेकंड (जैसे 5)");
        etDelay.setInputType(InputType.TYPE_CLASS_NUMBER);
        layout.addView(etDelay);

        Button btnStart = new Button(this);
        btnStart.setText("START POPUP & RECORDING");
        btnStart.setTextSize(16);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 32;
        btnStart.setLayoutParams(lp);
        layout.addView(btnStart);

        setContentView(layout);

        btnPick.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("audio/*");
            audioPicker.launch(i);
        });

        btnStart.setOnClickListener(v -> {
            if (selectedAudioUri == null) {
                Toast.makeText(this, "पहले AUDIO बटन से फाइल चुनें", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!Settings.canDrawOverlays(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                Toast.makeText(this, "कृपया Overlay परमिशन ऑन करें", Toast.LENGTH_SHORT).show();
                return;
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, 102);
                return;
            }
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent());
        });
    }

    private String getFileName(Uri uri) {
        String result = uri.getLastPathSegment();
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx != -1) result = cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        return result;
    }
}
