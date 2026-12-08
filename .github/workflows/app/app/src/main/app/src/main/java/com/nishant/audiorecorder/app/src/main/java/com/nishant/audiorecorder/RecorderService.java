package com.nishant.audiorecorder;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.DisplayMetrics;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.*;

public class RecorderService extends Service {
    public static final String ACTION_START = "ACTION_START";
    private WindowManager wm;
    private LinearLayout rootLayout, btnRow;
    private TextView tvTimer;
    private ProgressBar progBar;
    private Button btnRew, floatBtn, btnFwd, btnRot, btnSave, btnClose;
    private GradientDrawable bPlayPause;
    private WindowManager.LayoutParams params;

    private MediaPlayer mp;
    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private MediaCodec videoEncoder, audioEncoder;
    private AudioRecord audioRecord;
    private MediaMuxer muxer;
    private Surface inputSurface;

    private volatile boolean isRecording = false;
    private volatile boolean isPaused = false;
    private volatile boolean isClosed = false;
    private volatile boolean muxerStarted = false;
    private int videoTrackIndex = -1, audioTrackIndex = -1;
    private final Object muxerLock = new Object();

    private long pauseOffsetUs = 0;
    private long pauseStartTimeUs = 0;
    private File tempVideoFile;
    private Handler uiHandler = new Handler(Looper.getMainLooper());
    private Runnable progressUpdater;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_START.equals(intent.getAction())) {
            createNotificationChannel();
            Notification notif = new Notification.Builder(this, "REC_CHANNEL")
                    .setContentTitle("Audio & Screen Recorder")
                    .setContentText("Recording ready...")
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .build();
            startForeground(101, notif);

            int resultCode = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED);
            Intent data = intent.getParcelableExtra("data");
            Uri audioUri = Uri.parse(intent.getStringExtra("audioUri"));
            int delaySec = intent.getIntExtra("delaySec", 5);

            setupOverlayAndStart(resultCode, data, audioUri, delaySec);
        }
        return START_NOT_STICKY;
    }

    private void createNotificationChannel() {
        NotificationChannel ch = new NotificationChannel("REC_CHANNEL", "Recorder Service", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    private void setupOverlayAndStart(int resultCode, Intent data, Uri audioUri, int delaySec) {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        mp = MediaPlayer.create(this, audioUri);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setPadding(8, 8, 8, 8);
        GradientDrawable bgShape = new GradientDrawable();
        bgShape.setColor(0xDD181A1F);
        bgShape.setCornerRadius(24f);
        bgShape.setStroke(2, 0x44FFFFFF);
        rootLayout.setBackground(bgShape);

        tvTimer = new TextView(this);
        tvTimer.setText("00:00 / 00:00");
        tvTimer.setTextColor(0xFFE0E0E0);
        tvTimer.setTextSize(9);
        tvTimer.setGravity(Gravity.CENTER);
        tvTimer.setPadding(2, 0, 2, 4);

        progBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progBar.setMax(1000);
        GradientDrawable trackDraw = new GradientDrawable();
        trackDraw.setColor(0x44FFFFFF); trackDraw.setCornerRadius(10f);
        GradientDrawable fillDraw = new GradientDrawable();
        fillDraw.setColor(0xFF00E5FF); fillDraw.setCornerRadius(10f);
        ClipDrawable clipDraw = new ClipDrawable(fillDraw, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable layerDraw = new LayerDrawable(new Drawable[]{trackDraw, clipDraw});
        layerDraw.setId(0, android.R.id.background);
        layerDraw.setId(1, android.R.id.progress);
        progBar.setProgressDrawable(layerDraw);
        LinearLayout.LayoutParams progParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 12);
        progParams.setMargins(2, 0, 2, 6);
        progBar.setLayoutParams(progParams);

        btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.VERTICAL);
        btnRow.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(66, 66);
        btnParams.setMargins(2, 2, 2, 2);

        btnRew = makeBtn("⏪", 0xAA2C303A, 0xFFFFFFFF, btnParams);
        floatBtn = makeBtn("⏸", 0xDD1E88E5, 0xFFFFFFFF, btnParams);
        bPlayPause = (GradientDrawable) floatBtn.getBackground();
        btnFwd = makeBtn("⏩", 0xAA2C303A, 0xFFFFFFFF, btnParams);
        btnRot = makeBtn("↻", 0xAA3A3F4B, 0xFFFFD54F, btnParams);
        btnSave = makeBtn("💾", 0xDD2E7D32, 0xFFFFFFFF, btnParams);
        btnClose = makeBtn("✕", 0xCCE53935, 0xFFFFFFFF, btnParams);

        btnRow.addView(btnRew);
        btnRow.addView(floatBtn);
        btnRow.addView(btnFwd);
        btnRow.addView(btnRot);
        btnRow.addView(btnSave);
        btnRow.addView(btnClose);

        rootLayout.addView(tvTimer);
        rootLayout.addView(progBar);
        rootLayout.addView(btnRow);

        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = 15;
        params.y = 250;

        progressUpdater = new Runnable() {
            @Override
            public void run() {
                if (isClosed) return;
                try {
                    if (mp != null) {
                        int dur = mp.getDuration();
                        int cur = mp.getCurrentPosition();
                        if (dur > 0) {
                            progBar.setProgress((int) ((cur * 1000L) / dur));
                            String curStr = String.format(Locale.US, "%02d:%02d", (cur / 1000) / 60, (cur / 1000) % 60);
                            String durStr = String.format(Locale.US, "%02d:%02d", (dur / 1000) / 60, (dur / 1000) % 60);
                            tvTimer.setText(btnRow.getOrientation() == LinearLayout.VERTICAL ? curStr + "\n" + durStr : curStr + " / " + durStr);
                        }
                    }
                } catch (Exception ignored) {}
                uiHandler.postDelayed(this, 300);
            }
        };
        uiHandler.post(progressUpdater);

        if (mp != null) {
            mp.setOnCompletionListener(m -> {
                isPaused = true;
                pauseStartTimeUs = System.nanoTime() / 1000L;
                floatBtn.setText("▶");
                bPlayPause.setColor(0xDD43A047);
                progBar.setProgress(1000);
            });
        }

        // Delay timer to start both Audio & Internal Screen Recording together
        uiHandler.postDelayed(() -> {
            if (!isClosed) {
                startInternalRecording(resultCode, data);
                if (mp != null) {
                    mp.start();
                    floatBtn.setText("⏸");
                    bPlayPause.setColor(0xDD1E88E5);
                }
            }
        }, delaySec * 1000L);

        btnRew.setOnClickListener(v -> {
            if (mp != null) mp.seekTo(Math.max(0, mp.getCurrentPosition() - 5000));
        });

        floatBtn.setOnClickListener(v -> {
            if (mp == null) return;
            if (mp.isPlaying()) {
                mp.pause();
                isPaused = true;
                pauseStartTimeUs = System.nanoTime() / 1000L;
                floatBtn.setText("▶");
                bPlayPause.setColor(0xDD43A047);
            } else {
                if (isPaused && pauseStartTimeUs > 0) {
                    pauseOffsetUs += (System.nanoTime() / 1000L) - pauseStartTimeUs;
                }
                isPaused = false;
                mp.start();
                floatBtn.setText("⏸");
                bPlayPause.setColor(0xDD1E88E5);
            }
        });

        btnFwd.setOnClickListener(v -> {
            if (mp != null) mp.seekTo(Math.min(mp.getDuration(), mp.getCurrentPosition() + 5000));
        });

        btnRot.setOnClickListener(v -> {
            btnRow.setOrientation(btnRow.getOrientation() == LinearLayout.VERTICAL ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            wm.updateViewLayout(rootLayout, params);
        });

        btnSave.setOnClickListener(v -> finishAndSave(true));
        btnClose.setOnClickListener(v -> finishAndSave(false));

        View.OnTouchListener dragListener = new View.OnTouchListener() {
            int ix, iy; float itx, ity; boolean moved;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    ix = params.x; iy = params.y; itx = e.getRawX(); ity = e.getRawY(); moved = false;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    int dx = (int) (e.getRawX() - itx), dy = (int) (e.getRawY() - ity);
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                        moved = true; params.x = ix + dx; params.y = iy + dy;
                        wm.updateViewLayout(rootLayout, params);
                    }
                    return moved;
                }
                return false;
            }
        };
        for (View v : new View[]{rootLayout, tvTimer, btnRew, floatBtn, btnFwd, btnRot, btnSave, btnClose}) {
            v.setOnTouchListener(dragListener);
        }
        wm.addView(rootLayout, params);
    }

    private Button makeBtn(String txt, int bg, int fg, LinearLayout.LayoutParams lp) {
        Button b = new Button(this);
        b.setText(txt); b.setTextSize(11); b.setTextColor(fg);
        b.setPadding(0,0,0,0); b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        b.setLayoutParams(lp);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg); gd.setCornerRadius(16f);
        b.setBackground(gd);
        return b;
    }

    private void startInternalRecording(int resultCode, Intent data) {
        try {
            DisplayMetrics metrics = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(metrics);
            int width = (metrics.widthPixels / 2) * 2;
            int height = (metrics.heightPixels / 2) * 2;
            if (width > 1080) {
                height = (int) ((height * (1080f / width)) / 2) * 2;
                width = 1080;
            }

            tempVideoFile = new File(getCacheDir(), "temp_rec.mp4");
            muxer = new MediaMuxer(tempVideoFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            // Video Encoder
            MediaFormat vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            vFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            vFormat.setInteger(MediaFormat.KEY_BIT_RATE, 4000000);
            vFormat.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            vFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            videoEncoder.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = videoEncoder.createInputSurface();
            videoEncoder.start();

            // Internal Audio Encoder
            int sampleRate = 44100;
            MediaFormat aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1);
            aFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            aFormat.setInteger(MediaFormat.KEY_BIT_RATE, 128000);
            audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            audioEncoder.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            audioEncoder.start();

            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            mediaProjection = mpm.getMediaProjection(resultCode, data);

            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .build();
            AudioFormat audioFormat = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            int bufSize = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2;
            audioRecord = new AudioRecord.Builder()
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();

            virtualDisplay = mediaProjection.createVirtualDisplay("RecDisplay", width, height, metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null);

            isRecording = true;
            audioRecord.startRecording();

            new Thread(this::drainVideo).start();
            new Thread(() -> drainAudio(bufSize)).start();
        } catch (Exception e) {
            Toast.makeText(this, "Rec Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void drainVideo() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (isRecording) {
            int outIndex = videoEncoder.dequeueOutputBuffer(info, 10000);
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    videoTrackIndex = muxer.addTrack(videoEncoder.getOutputFormat());
                    if (videoTrackIndex != -1 && audioTrackIndex != -1 && !muxerStarted) {
                        muxer.start(); muxerStarted = true;
                    }
                }
            } else if (outIndex >= 0) {
                ByteBuffer buf = videoEncoder.getOutputBuffer(outIndex);
                if (buf != null && info.size > 0 && muxerStarted && !isPaused) {
                    info.presentationTimeUs = (System.nanoTime() / 1000L) - pauseOffsetUs;
                    synchronized (muxerLock) {
                        muxer.writeSampleData(videoTrackIndex, buf, info);
                    }
                }
                videoEncoder.releaseOutputBuffer(outIndex, false);
            }
        }
    }

    private void drainAudio(int bufSize) {
        byte[] pcmBuf = new byte[bufSize];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (isRecording) {
            int read = audioRecord.read(pcmBuf, 0, pcmBuf.length);
            if (read > 0 && !isPaused) {
                int inIndex = audioEncoder.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    ByteBuffer inBuf = audioEncoder.getInputBuffer(inIndex);
                    if (inBuf != null) {
                        inBuf.clear();
                        inBuf.put(pcmBuf, 0, read);
                        long pts = (System.nanoTime() / 1000L) - pauseOffsetUs;
                        audioEncoder.queueInputBuffer(inIndex, 0, read, pts, 0);
                    }
                }
            }
            int outIndex = audioEncoder.dequeueOutputBuffer(info, 10000);
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    audioTrackIndex = muxer.addTrack(audioEncoder.getOutputFormat());
                    if (videoTrackIndex != -1 && audioTrackIndex != -1 && !muxerStarted) {
                        muxer.start(); muxerStarted = true;
                    }
                }
            } else if (outIndex >= 0) {
                ByteBuffer outBuf = audioEncoder.getOutputBuffer(outIndex);
                if (outBuf != null && info.size > 0 && muxerStarted && !isPaused) {
                    synchronized (muxerLock) {
                        muxer.writeSampleData(audioTrackIndex, outBuf, info);
                    }
                }
                audioEncoder.releaseOutputBuffer(outIndex, false);
            }
        }
    }

    private void finishAndSave(boolean saveToGallery) {
        if (isClosed) return;
        isClosed = true;
        uiHandler.removeCallbacks(progressUpdater);
        try { if (mp != null) { mp.stop(); mp.release(); } } catch (Exception ignored) {}
        try { wm.removeView(rootLayout); } catch (Exception ignored) {}

        new Thread(() -> {
            isRecording = false;
            try { Thread.sleep(200); } catch (Exception ignored) {}
            try { if (audioRecord != null) { audioRecord.stop(); audioRecord.release(); } } catch (Exception ignored) {}
            try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) {}
            try { if (videoEncoder != null) { videoEncoder.stop(); videoEncoder.release(); } } catch (Exception ignored) {}
            try { if (audioEncoder != null) { audioEncoder.stop(); audioEncoder.release(); } } catch (Exception ignored) {}
            try { if (muxer != null && muxerStarted) { muxer.stop(); muxer.release(); } } catch (Exception ignored) {}
            try { if (mediaProjection != null) mediaProjection.stop(); } catch (Exception ignored) {}

            if (saveToGallery && tempVideoFile != null && tempVideoFile.exists()) {
                copyToMovies(tempVideoFile);
                uiHandler.post(() -> Toast.makeText(getApplicationContext(), "वीडियो गैलरी (Movies) में सेव हो गई!", Toast.LENGTH_LONG).show());
            }
            stopForeground(true);
            stopSelf();
        }).start();
    }

    private void copyToMovies(File src) {
        try {
            String name = "Lecture_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MyAudioPopup");
            Uri uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri != null) {
                try (InputStream in = new FileInputStream(src); OutputStream out = getContentResolver().openOutputStream(uri)) {
                    byte[] buf = new byte[8192]; int len;
                    while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
                }
            }
            src.delete();
        } catch (Exception ignored) {}
    }
}
