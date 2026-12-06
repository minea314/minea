package com.minelab.foldtone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.BroadcastReceiver;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowInsetsController;
import android.view.ViewConfiguration;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.Locale;

public final class MainActivity extends Activity implements SensorEventListener {
    private static final int BG = Color.rgb(12,16,32), CARD = Color.rgb(23,29,48), INK = Color.rgb(245,245,254);
    private static final int MUTED = Color.rgb(158,169,194), PURPLE = Color.rgb(178,161,255), MINT = Color.rgb(105,224,207);
    private static final int LINE = Color.rgb(46,55,79), AMBER = Color.rgb(255,199,135);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ControlModel model = new ControlModel();
    private SensorManager sensors;
    private Sensor hinge, motion;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private AudioEngine audio;
    private ShizukuAngleReader shizukuReader;
    private CoverDisplayController coverDisplay;
    private PortraitOrientationController portraitOrientation;
    private UnfoldPromptPolicy unfoldPrompt;
    private AlertDialog unfoldDialog, coverPreviewDialog;
    private CoverNoteView coverPreview;
    private SharedPreferences prefs;
    private boolean active, latched, manual, hasFocus, receiverRegistered, performing;
    private boolean shizukuMode;
    private boolean promptToUnfold;
    private boolean shizukuStartPending, shizukuRequestPending, shizukuResumeArmed = true;
    private boolean hingeRegistered, motionRegistered, motionReady, neutralPending = true, accelerometerReady;
    private String hingeFailure = "", motionFailure = "";
    private double rawHinge = Double.NaN, manualAngle = 105, tilt, rawTilt, neutral;
    private double gx, gy, gz;
    private long motionTimestamp, resumeAt;
    private int hingeEvents, rotation = -1;
    private float lastRecordedAngle = Float.NaN;
    private final ArrayDeque<String> hingeSamples = new ArrayDeque<String>();
    private TextView status, noteValue, syllableValue, frequencyValue, scaleValue, hingeValue, hingeHint, tiltValue, tiltHint, bendValue, inputLabel, transitionValue;
    private TextView coverStatus;
    private Button playButton, modeButton, shizukuButton, chromaticButton, continuousButton;
    private Button coverButton;
    private SeekBar angleSlider, tiltSlider, transitionSlider;
    private Spinner scalePicker;
    private LinearLayout manualArea, fallbackTiltArea;
    private FoldCharacterView instrument, characterStage;
    private LinearLayout setupUi;
    private FrameLayout screenFrame;
    private OnBackInvokedCallback backCallback;
    private int stagePointer = -1;
    private boolean stageDragging;
    private float stageDownX, stageDownY, lastTapX, lastTapY;
    private double stageStartAngle;
    private long stageDownAt, lastStageTapAt;
    private boolean writingSeek;
    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!active) return;
            if (audio != null && audio.getError() != null && (latched || hasFocus)) stopPlaying();
            else updateSound();
            refreshUi();
            updateUnfoldPrompt();
            handler.postDelayed(this, 33);
        }
    };
    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { stopPlaying(); }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        portraitOrientation = new PortraitOrientationController(this,
            savedInstanceState != null && savedInstanceState.getBoolean("reversePortrait", false));
        prefs = getSharedPreferences("foldtone", MODE_PRIVATE);
        loadSettings();
        // A restored Activity does not create another startup reminder.
        unfoldPrompt = new UnfoldPromptPolicy(promptToUnfold && savedInstanceState == null);
        sensors = (SensorManager)getSystemService(SENSOR_SERVICE);
        audioManager = (AudioManager)getSystemService(AUDIO_SERVICE);
        audio = new AudioEngine(this);
        hinge = sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE);
        motion = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if (motion == null) motion = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        manual = prefs.getBoolean("manual", hinge == null);
        if (hinge == null) manual = true;
        shizukuMode = prefs.getBoolean("shizukuMode", true);
        if (shizukuMode) manual = false;
        shizukuReader = new ShizukuAngleReader(this, new ShizukuAngleReader.Listener() {
            @Override public void onAngle(double angle, String source) {
                if (!shizukuMode || shizukuReader == null) return;
                if (angle <= 8) stopPlaying();
                else updateSound();
                refreshUi();
            }
            @Override public void onStateChanged() {
                if (shizukuReader == null) return;
                if (shizukuMode && !shizukuReader.hasAngle()) stopPlaying();
                else refreshUi();
            }
        });
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().setNavigationBarContrastEnforced(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener(change -> {
                if (change != AudioManager.AUDIOFOCUS_GAIN) stopPlaying();
            }, handler).build();
        coverDisplay = new CoverDisplayController(this, () -> {
            refreshCoverStatus();
            updateCoverContent();
        });
        buildUi();
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = () -> handleBack();
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
    }

    private void loadSettings() {
        model.scale = (int)ControlModel.clamp(prefs.getInt("scale", 3), 0, 4);
        model.transitionMs = (float)ControlModel.clamp(prefs.getFloat("transitionMs", 60f), 0, 150);
        model.octave = (int)ControlModel.clamp(prefs.getInt("octave", 4), 3, 5);
        model.octaves = (int)ControlModel.clamp(prefs.getInt("octaves", 1), 1, 2);
        model.timbre = (int)ControlModel.clamp(prefs.getInt("timbre", 0), 0, 2);
        model.lowAngle = ControlModel.clamp(prefs.getFloat("low", 40), 20, 100);
        model.highAngle = ControlModel.clamp(prefs.getFloat("high", 170), Math.max(110, model.lowAngle + 20), 180);
        model.maxBend = ControlModel.clamp(prefs.getFloat("bend", 2), 1, 12);
        model.tiltAtMax = ControlModel.clamp(prefs.getFloat("sensitivity", 25), 10, 45);
        model.reverseHinge = prefs.getBoolean("reverseHinge", false);
        model.reverseTilt = prefs.getBoolean("reverseTilt", false);
        model.volume = (float)ControlModel.clamp(prefs.getFloat("volume", .55f), 0, 1);
        promptToUnfold = prefs.getBoolean("promptToUnfold", true);
        // Upgrade the old default once. Later explicit scale choices persist.
        if (!prefs.getBoolean("smoothPitchV14", false)) {
            if (model.scale == 0) model.scale = 3;
            model.transitionMs = 60f;
            prefs.edit().putBoolean("smoothPitchV14", true).putInt("scale", model.scale)
                .putFloat("transitionMs", model.transitionMs).apply();
        }
    }
    private void saveSettings() {
        prefs.edit().putInt("scale", model.scale).putInt("octave", model.octave).putInt("octaves", model.octaves)
            .putInt("timbre", model.timbre).putFloat("low", (float)model.lowAngle).putFloat("high", (float)model.highAngle)
            .putFloat("bend", (float)model.maxBend).putFloat("sensitivity", (float)model.tiltAtMax)
            .putBoolean("reverseHinge", model.reverseHinge).putBoolean("reverseTilt", model.reverseTilt)
            .putFloat("volume", model.volume).putFloat("transitionMs", model.transitionMs)
            .putBoolean("promptToUnfold", promptToUnfold)
            .putBoolean("manual", manual).putBoolean("shizukuMode", shizukuMode).apply();
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        resumeAt = SystemClock.elapsedRealtime();
        if (portraitOrientation != null) portraitOrientation.resume();
        if (unfoldPrompt != null) unfoldPrompt.onResume(resumeAt);
        if (coverDisplay != null) coverDisplay.resume();
        latched = hasFocus = false;
        rawHinge = Double.NaN;
        hingeRegistered = motionRegistered = motionReady = accelerometerReady = false;
        neutralPending = true;
        tilt = rawTilt = 0;
        motionTimestamp = 0;
        model.updateTilt(0);
        if (tiltSlider != null) tiltSlider.setProgress(50);
        hingeFailure = motionFailure = "";
        try {
            if (hinge != null) {
                hingeRegistered = sensors.registerListener(this, hinge, SensorManager.SENSOR_DELAY_GAME, 0);
                if (!hingeRegistered) hingeFailure = "각도 센서 등록 실패";
            }
        } catch (RuntimeException e) { hingeFailure = "각도 센서 접근 불가: " + e.getClass().getSimpleName(); }
        try {
            if (motion != null) {
                motionRegistered = sensors.registerListener(this, motion, SensorManager.SENSOR_DELAY_GAME, 0);
                if (!motionRegistered) motionFailure = "기울기 센서 등록 실패";
            }
        } catch (RuntimeException e) { motionFailure = "기울기 센서 접근 불가: " + e.getClass().getSimpleName(); }
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(noisyReceiver, filter);
            receiverRegistered = true;
        }
        audio.start();
        if (shizukuResumeArmed) { shizukuStartPending = shizukuMode; shizukuResumeArmed = false; }
        startShizukuIfReady();
        handler.removeCallbacks(frame);
        handler.post(frame);
    }
    @Override protected void onPause() {
        if (portraitOrientation != null) portraitOrientation.pause();
        if (unfoldPrompt != null) unfoldPrompt.onPause(SystemClock.elapsedRealtime());
        active = false;
        handler.removeCallbacks(frame);
        stopPlaying();
        sensors.unregisterListener(this);
        if (receiverRegistered) { unregisterReceiver(noisyReceiver); receiverRegistered = false; }
        audio.stop();
        saveSettings();
        super.onPause();
    }
    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (portraitOrientation != null) portraitOrientation.pause();
        dismissUnfoldDialog();
        dismissCoverPreview();
        if (coverDisplay != null) coverDisplay.dispose();
        audio.stop();
        if (shizukuReader != null) shizukuReader.dispose();
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null)
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        super.onDestroy();
    }
    @Override protected void onStop() {
        // Permission UI may pause this activity. Fully leaving the foreground
        // cancels pending work and destroys our Shizuku UserService.
        shizukuStartPending = false;
        shizukuRequestPending = false;
        shizukuResumeArmed = true;
        if (unfoldPrompt != null) unfoldPrompt.onBackground();
        dismissUnfoldDialog();
        dismissCoverPreview();
        // System consent may only pause us. End display sessions when the
        // Activity actually leaves the foreground, not for a transient dialog.
        if (coverDisplay != null) coverDisplay.pause();
        if (shizukuReader != null) shizukuReader.stop();
        super.onStop();
    }
    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (portraitOrientation != null) portraitOrientation.configurationChanged();
        neutralPending = true;
        tilt = 0;
        model.updateTilt(0);
        buildUi();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        if (portraitOrientation != null) state.putBoolean("reversePortrait", portraitOrientation.isReverse());
        super.onSaveInstanceState(state);
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus && audio != null) stopPlaying();
        if (focus) { startShizukuIfReady(); applyPerformanceUi(); }
    }
    @Override public void onBackPressed() { handleBack(); }
    private void handleBack() {
        if (performing) stopPlaying();
        else finish();
    }
    private void startShizukuIfReady() {
        if (active && shizukuMode && shizukuStartPending && shizukuReader != null && hasWindowFocus()) {
            // Only an explicit Connect action can request permission. Resuming
            // never creates a permission-dialog retry loop.
            boolean requestPermission = shizukuRequestPending;
            shizukuStartPending = false;
            shizukuRequestPending = false;
            if (requestPermission) shizukuReader.requestPermissionAndStart();
            else shizukuReader.start();
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (!active || event.values.length == 0) return;
        if (event.sensor.getType() == Sensor.TYPE_HINGE_ANGLE) {
            float v = event.values[0];
            if (ControlModel.finite(v) && v >= 0 && v <= 360) {
                rawHinge = v;
                hingeEvents++;
                if (Float.isNaN(lastRecordedAngle) || Math.abs(v - lastRecordedAngle) >= .1) {
                    if (hingeSamples.size() >= 18) hingeSamples.removeFirst();
                    hingeSamples.addLast(String.format(Locale.US, "%.1f", v));
                    lastRecordedAngle = v;
                }
                if (!manual && !shizukuMode && v <= 8) stopPlaying();
            }
        } else if (event.values.length >= 3) {
            double x = event.values[0], y = event.values[1], z = event.values[2];
            if (!ControlModel.finite(x) || !ControlModel.finite(y) || !ControlModel.finite(z)) return;
            double dt = motionTimestamp == 0 ? .02 : ControlModel.clamp((event.timestamp - motionTimestamp) / 1e9, .001, .2);
            motionTimestamp = event.timestamp;
            if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                if (!accelerometerReady) { gx = x; gy = y; gz = z; accelerometerReady = true; }
                double a = 1 - Math.exp(-dt / .11);
                gx += a * (x - gx); gy += a * (y - gy); gz += a * (z - gz);
                x = gx; y = gy; z = gz;
            }
            int newRotation = getDisplay() == null ? 0 : getDisplay().getRotation();
            if (newRotation != rotation) { rotation = newRotation; neutralPending = true; }
            double r = ControlModel.screenTilt(x, y, z, rotation);
            if (!ControlModel.finite(r)) return;
            rawTilt = r;
            if (neutralPending) { neutral = r; tilt = 0; neutralPending = false; }
            double a = 1 - Math.exp(-dt / .035);
            tilt += a * (r - neutral - tilt);
            motionReady = true;
            model.updateTilt(tilt);
        }
        updateSound();
    }
    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    private double inputAngle() {
        if (manual) return manualAngle;
        if (shizukuMode) return shizukuReader != null && shizukuReader.hasAngle() ? shizukuReader.getAngle() : Double.NaN;
        return rawHinge;
    }
    private boolean inputReady() {
        if (manual) return true;
        if (shizukuMode) return shizukuReader != null && shizukuReader.isRunning() && shizukuReader.hasAngle() && shizukuReader.getAngle() > 8;
        return hingeRegistered && ControlModel.finite(rawHinge) && rawHinge > 8;
    }
    private boolean gate() { return active && hasFocus && latched && inputReady(); }
    private void updateSound() {
        model.updateAngle(inputAngle());
        if (audio != null) audio.setMusicalParameters(model.baseMidi(), model.bend(), model.volume, model.timbre, gate(), model.transitionMs);
    }
    private boolean beginPlaying() {
        if (!inputReady()) {
            toast(shizukuMode ? "Shizuku 연결 후 접힘 각도를 기다리고 있어요. ‘Shizuku 연결’ 또는 연결 안내를 확인하세요." : "접힘 각도를 아직 받지 못했어요. ‘입력 방식’에서 터치 시험을 선택할 수 있어요.");
            return false;
        }
        if (!audio.isRunning()) audio.start();
        if (audio.getError() != null) { toast("소리 출력 오류: " + audio.getError()); return false; }
        if (!hasFocus) {
            try { hasFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED; }
            catch (RuntimeException e) { hasFocus = false; }
        }
        if (!hasFocus) { toast("다른 앱의 오디오가 끝난 뒤 다시 눌러주세요."); return false; }
        return true;
    }
    private void stopPlaying() {
        latched = false;
        boolean wasPerforming = performing;
        performing = false;
        stagePointer = -1;
        stageDragging = false;
        lastStageTapAt = 0;
        if (hasFocus) {
            hasFocus = false;
            if (audioManager != null && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
        }
        if (wasPerforming) applyPerformanceUi();
        if (angleSlider != null) angleSlider.setProgress((int)Math.round(manualAngle));
        updateSound();
        refreshUi();
    }
    private void startPerformance() {
        finishStartupPrompt();
        if (!beginPlaying()) return;
        latched = true;
        performing = true;
        lastStageTapAt = 0;
        stagePointer = -1;
        stageDragging = false;
        updateSound();
        applyPerformanceUi();
        refreshUi();
    }
    private void applyPerformanceUi() {
        if (setupUi == null || characterStage == null) return;
        setupUi.setVisibility(performing ? View.GONE : View.VISIBLE);
        setupUi.setImportantForAccessibility(performing ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        characterStage.setVisibility(performing ? View.VISIBLE : View.GONE);
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (performing) bars.hide(WindowInsets.Type.systemBars());
            else bars.show(WindowInsets.Type.systemBars());
        }
        if (performing) characterStage.requestFocus();
    }
    private boolean handleStageTouch(View view, MotionEvent event) {
        if (!performing) return false;
        int action = event.getActionMasked();
        long now = event.getEventTime();
        if (action == MotionEvent.ACTION_DOWN) {
            stagePointer = event.getPointerId(0);
            stageDownX = event.getX(); stageDownY = event.getY();
            stageDownAt = now; stageStartAngle = manualAngle; stageDragging = false;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            stageDragging = true; lastStageTapAt = 0;
        } else if (action == MotionEvent.ACTION_MOVE && stagePointer != -1) {
            int index = event.findPointerIndex(stagePointer);
            if (index >= 0) {
                float x = event.getX(index), y = event.getY(index);
                int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                if (Math.hypot(x - stageDownX, y - stageDownY) > slop) { stageDragging = true; lastStageTapAt = 0; }
                if (manual && stageDragging) {
                    manualAngle = ControlModel.clamp(stageStartAngle + (stageDownY - y) / Math.max(dp(160), view.getHeight() * .65) * 180, 0, 180);
                    updateSound(); refreshUi();
                }
            }
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            if (event.getPointerId(event.getActionIndex()) == stagePointer) stagePointer = -1;
            stageDragging = true; lastStageTapAt = 0;
        } else if (action == MotionEvent.ACTION_UP) {
            if (!stageDragging && now - stageDownAt <= ViewConfiguration.getLongPressTimeout()) {
                float x = event.getX(), y = event.getY();
                int slop = ViewConfiguration.get(this).getScaledDoubleTapSlop();
                if (lastStageTapAt > 0 && now - lastStageTapAt <= ViewConfiguration.getDoubleTapTimeout()
                    && Math.hypot(x - lastTapX, y - lastTapY) <= slop) {
                    lastStageTapAt = 0;
                    view.performClick();
                } else { lastStageTapAt = now; lastTapX = x; lastTapY = y; }
            } else lastStageTapAt = 0;
            stagePointer = -1;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            stagePointer = -1; stageDragging = false; lastStageTapAt = 0;
        }
        return true;
    }
    private void setManual(boolean enabled) {
        finishStartupPrompt();
        stopPlaying();
        shizukuMode = false;
        shizukuStartPending = false;
        shizukuRequestPending = false;
        if (shizukuReader != null) shizukuReader.stop();
        manual = enabled;
        model.resetQuantizer();
        if (enabled && ControlModel.finite(rawHinge)) manualAngle = ControlModel.clamp(rawHinge, 0, 180);
        writingSeek = true;
        if (angleSlider != null) angleSlider.setProgress((int)Math.round(manualAngle));
        writingSeek = false;
        saveSettings();
        updateSound();
        refreshUi();
    }
    private void setShizukuMode() {
        finishStartupPrompt();
        stopPlaying();
        shizukuReader.stop();
        manual = false;
        shizukuMode = true;
        shizukuStartPending = true;
        shizukuRequestPending = true;
        model.resetQuantizer();
        saveSettings();
        updateSound();
        refreshUi();
        // A dialog button may be closing: wait for this activity's foreground
        // window before showing Shizuku's permission request.
        startShizukuIfReady();
        handler.postDelayed(() -> startShizukuIfReady(), 250);
    }
    private void showInputChoices() {
        finishStartupPrompt();
        stopPlaying();
        new AlertDialog.Builder(this).setTitle("음계 입력 방식")
            .setItems(new String[]{"Shizuku 각도 · 삼성 기기", "표준 접힘 센서", "터치 시험", "Shizuku 연결 안내 / 상태"}, (dialog, which) -> {
                if (which == 0) setShizukuMode();
                else if (which == 1) setManual(false);
                else if (which == 2) setManual(true);
                else showShizukuGuide();
            }).show();
    }
    private void showShizukuGuide() {
        finishStartupPrompt();
        stopPlaying();
        String connection = shizukuReader.isShizukuRunning() ? "Shizuku: 실행 중" : "Shizuku: 실행 또는 연결 확인 필요";
        String access = shizukuReader.getPermissionGranted() ? "폴드톤 권한: 허용됨" : "폴드톤 권한: 연결 버튼을 눌러 허용하세요";
        new AlertDialog.Builder(this).setTitle("Shizuku로 각도 연결")
            .setMessage(connection + "\n" + access
                + "\n\n1. Shizuku 앱에서 ‘실행 중’인지 확인하세요.\n\n2. 폴드톤으로 돌아와 ‘연결 / 권한 허용’을 누르고, Shizuku가 묻는 폴드톤 사용 권한을 허용하세요.\n\n3. 내부 화면에서 천천히 접었다 펼치세요. 각도가 들어오면 ‘연주 시작’을 누르세요."
                + "\n\n폴드톤에는 PC 연결이나 터미널 명령 입력이 필요하지 않습니다. Shizuku를 아직 시작하지 않았다면 Android 11 이상에서 휴대폰의 무선 디버깅으로 시작할 수 있습니다. 휴대폰을 재부팅한 뒤에는 Shizuku를 다시 시작해야 할 수 있습니다."
                + "\n\n연결되어도 이 기기의 펌웨어가 중간 각도 기록을 제공해야 동작합니다. 10~20초 움직여도 각도가 안 들어오면 설정 → 센서 진단에서 확인하세요."
                + "\n\n앱은 접힘 각도 기록만 읽고 원문을 저장하거나 전송하지 않습니다. 앱이 화면 뒤로 가면 읽기를 멈춥니다.")
            .setPositiveButton("연결 / 권한 허용", (d, w) -> setShizukuMode())
            .setNeutralButton("Shizuku 열기", (d, w) -> openShizuku())
            .setNegativeButton("닫기", null).show();
    }
    private void openShizuku() {
        finishStartupPrompt();
        stopPlaying();
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (launch != null) startActivity(launch);
            else startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/")));
        } catch (RuntimeException ignored) {
            toast("Shizuku 앱을 직접 열어 실행 상태를 확인하세요.");
        }
    }
    private void calibrate() {
        finishStartupPrompt();
        if (motionReady) {
            neutral = rawTilt; tilt = 0;
            model.updateTilt(0); updateSound();
            toast("지금 자세를 기울기 중앙으로 맞췄어요.");
        } else {
            tilt = 0;
            model.updateTilt(0);
            if (tiltSlider != null) tiltSlider.setProgress(50);
            neutralPending = true;
            toast("기울기 센서 대기 중이에요.");
        }
        updateSound();
        refreshUi();
    }

    /** Physical readings only: a touch-test slider must not dismiss this hint. */
    private double physicalHingeAngle() {
        if (shizukuReader != null && shizukuReader.isRunning() && shizukuReader.hasAngle())
            return shizukuReader.getAngle();
        return rawHinge;
    }
    private void updateUnfoldPrompt() {
        if (!active || unfoldPrompt == null) return;
        if (!promptToUnfold || performing) { finishStartupPrompt(); return; }
        long now = SystemClock.elapsedRealtime();
        unfoldPrompt.tick(now);
        // Let the fine Shizuku reading arrive before consulting a coarse
        // platform hinge value. No aspect-ratio guess is treated as an angle.
        if (now - resumeAt >= 800) unfoldPrompt.onAngle(physicalHingeAngle(), true, now);
        if (unfoldPrompt.isFinished()) { dismissUnfoldDialog(); return; }
        if (!unfoldPrompt.shouldShowPrompt() || unfoldDialog != null || !hasWindowFocus()
            || isFinishing() || isDestroyed()) return;
        stopPlaying();
        unfoldPrompt.onPromptShown();
        final AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("휴대폰을 펼쳐 주세요")
            .setMessage("연주하기 편하게 휴대폰을 조금 펼쳐 주세요.\n\n펼쳐진 각도가 확인되면 이 안내는 자동으로 닫혀요. 완전히 평평하게 펼칠 필요는 없어요.")
            .setPositiveButton("지금은 건너뛰기", (d, w) -> finishStartupPrompt())
            .setNeutralButton("이 안내 끄기", (d, w) -> {
                promptToUnfold = false;
                saveSettings();
                finishStartupPrompt();
            }).create();
        unfoldDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (unfoldDialog == dialog) {
                unfoldDialog = null;
                unfoldPrompt.onUserDismissed();
            }
        });
        dialog.show();
    }
    private void finishStartupPrompt() {
        if (unfoldPrompt != null) unfoldPrompt.onUserDismissed();
        dismissUnfoldDialog();
    }
    private void dismissUnfoldDialog() {
        AlertDialog previous = unfoldDialog;
        unfoldDialog = null;
        if (previous != null) previous.dismiss();
    }
    private void toggleCoverDisplay() {
        finishStartupPrompt();
        stopPlaying();
        if (coverDisplay == null) return;
        if (coverDisplay.isRunning() || coverDisplay.isConnecting()) coverDisplay.stopDisplay();
        else coverDisplay.startDisplay();
        refreshCoverStatus();
        updateCoverContent();
    }
    private void refreshCoverStatus() {
        if (coverDisplay == null) return;
        setText(coverStatus, coverDisplay.getStatus());
        setText(coverButton, coverDisplay.isConnecting() ? "외부 화면 연결 취소"
            : coverDisplay.isRunning() ? "외부 화면 연결 해제" : "외부 화면 연결");
        if (coverStatus != null) coverStatus.setTextColor(coverDisplay.isRunning() ? MINT : MUTED);
    }
    private void updateCoverContent() {
        if (coverDisplay == null && coverPreview == null) return;
        boolean ready = inputReady();
        String note = ready ? model.noteName() : "—";
        String syllable = ready ? model.solfege() : "각도 대기";
        double hz = ready ? model.frequency() : Double.NaN;
        String scale = ControlModel.SCALE_NAMES[model.scale] + " · " + model.rangeLabel();
        if (coverDisplay != null) coverDisplay.update(note, syllable, hz, inputAngle(), scale, gate());
        if (coverPreview != null) coverPreview.update(note, syllable, hz, inputAngle(), scale, gate());
    }
    private void showCoverPreview() {
        finishStartupPrompt();
        stopPlaying();
        dismissCoverPreview();
        coverPreview = new CoverNoteView(this);
        LinearLayout body = column();
        body.addView(coverPreview, new LinearLayout.LayoutParams(-1, dp(360)));
        TextView hint = text("이 화면은 미리 보기예요. 실제 외부 화면은 ‘외부 화면 연결’로 켜세요.", 12, MUTED);
        hint.setPadding(dp(20), dp(12), dp(20), dp(8));
        body.addView(hint);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        final AlertDialog dialog = new AlertDialog.Builder(this).setTitle("외부 화면 미리 보기")
            .setView(scroll).setPositiveButton("닫기", null).create();
        coverPreviewDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (coverPreviewDialog == dialog) {
                coverPreviewDialog = null;
                coverPreview = null;
            }
        });
        updateCoverContent();
        dialog.show();
    }
    private void dismissCoverPreview() {
        AlertDialog previous = coverPreviewDialog;
        coverPreviewDialog = null;
        coverPreview = null;
        if (previous != null) previous.dismiss();
    }

    private void buildUi() {
        stagePointer = -1;
        stageDragging = false;
        lastStageTapAt = 0;
        final LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), dp(12), dp(20), dp(16));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets v = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int extra = Math.max(0, (view.getWidth() - dp(940)) / 2);
            view.setPadding(v.left + dp(20) + extra, v.top + dp(10), v.right + dp(20) + extra, v.bottom + dp(12));
            return insets;
        });
        LinearLayout header = row();
        LinearLayout brand = column();
        TextView title = text("FOLDTONE", 24, INK); title.setTypeface(Typeface.DEFAULT, Typeface.BOLD); title.setLetterSpacing(.08f);
        brand.addView(title);
        brand.addView(text("접고, 기울이고, 연주하세요", 12, MUTED));
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        Button help = smallButton("도움말"); help.setOnClickListener(v -> showHelp());
        header.addView(help, new LinearLayout.LayoutParams(dp(72), dp(48)));
        Button settings = smallButton("설정"); settings.setOnClickListener(v -> showSettings());
        header.addView(settings, new LinearLayout.LayoutParams(dp(62), dp(48)));
        root.addView(header);
        status = text("센서를 준비하고 있어요", 12, MINT);
        status.setPadding(dp(12), dp(10), dp(12), dp(10));
        status.setBackground(round(CARD, 12, 0));
        root.addView(status, margin(-1, -2, 0, 14, 0, 12));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false); scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = column();
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout workspace = wide ? row() : column();
        workspace.setGravity(Gravity.TOP);
        LinearLayout hero = panel();
        LinearLayout top = row();
        top.addView(text("NOW PLAYING", 10, MUTED), new LinearLayout.LayoutParams(0, -2, 1));
        inputLabel = text("HINGE → NOTE", 10, PURPLE); top.addView(inputLabel);
        hero.addView(top);
        LinearLayout noteRow = row(); noteRow.setGravity(Gravity.CENTER_VERTICAL);
        noteValue = text("C4", 54, INK); noteValue.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        noteRow.addView(noteValue, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout meta = column(); meta.setGravity(Gravity.RIGHT);
        syllableValue = text("도", 23, MINT); meta.addView(syllableValue);
        frequencyValue = text("261.6 Hz", 13, MUTED); meta.addView(frequencyValue);
        noteRow.addView(meta);
        hero.addView(noteRow, margin(-1, -2, 0, 9, 0, 0));
        instrument = new FoldCharacterView(this);
        hero.addView(instrument, new LinearLayout.LayoutParams(-1, dp(wide ? 182 : 132)));
        scaleValue = text("반음계 · 12음 · C4 – C5", 12, MUTED);
        scaleValue.setGravity(Gravity.CENTER);
        hero.addView(scaleValue, margin(-1, -2, 0, 12, 0, 2));
        hero.addView(musicControls(), margin(-1, -2, 0, 14, 0, 0));
        if (wide) workspace.addView(hero, new LinearLayout.LayoutParams(0, -2, 1));
        else workspace.addView(hero, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout controls = column();
        LinearLayout hingeCard = panel();
        LinearLayout hingeTop = row();
        hingeTop.addView(text("01  접힘으로 음 고르기", 13, PURPLE), new LinearLayout.LayoutParams(0, -2, 1));
        hingeValue = text("—°", 24, INK); hingeValue.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        hingeTop.addView(hingeValue); hingeCard.addView(hingeTop);
        hingeHint = text("40° 낮은 도  →  170° 높은 도", 12, MUTED);
        hingeCard.addView(hingeHint, margin(-1, -2, 0, 7, 0, 8));
        modeButton = smallButton("입력 방식 선택"); modeButton.setOnClickListener(v -> showInputChoices());
        hingeCard.addView(modeButton, new LinearLayout.LayoutParams(-1, dp(44)));
        shizukuButton = button("Shizuku 연결 / 권한 허용", MINT, BG);
        shizukuButton.setTextSize(13);
        shizukuButton.setOnClickListener(v -> {
            if (shizukuReader.isShizukuRunning()) setShizukuMode();
            else showShizukuGuide();
        });
        hingeCard.addView(shizukuButton, margin(-1, dp(46), 0, 8, 0, 0));
        manualArea = column();
        TextView ml = text("수동 각도 · 슬라이더를 움직이세요", 11, AMBER);
        manualArea.addView(ml, margin(-1, -2, 0, 9, 0, 0));
        angleSlider = slider(180, (int)manualAngle, PURPLE);
        angleSlider.setContentDescription("수동 접힘 각도");
        angleSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int p, boolean fromUser) { if (!writingSeek && fromUser) { manualAngle = p; updateSound(); refreshUi(); } }
            public void onStartTrackingTouch(SeekBar bar) { }
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        manualArea.addView(angleSlider, new LinearLayout.LayoutParams(-1, dp(48)));
        hingeCard.addView(manualArea);
        controls.addView(hingeCard, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout tiltCard = panel();
        LinearLayout tiltTop = row();
        tiltTop.addView(text("02  기울기로 피치 조절", 13, MINT), new LinearLayout.LayoutParams(0, -2, 1));
        tiltValue = text("0.0°", 24, INK); tiltValue.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tiltTop.addView(tiltValue); tiltCard.addView(tiltTop);
        bendValue = text("← 낮게      0 cent      높게 →", 12, MINT);
        bendValue.setGravity(Gravity.CENTER);
        tiltCard.addView(bendValue, margin(-1, -2, 0, 10, 0, 5));
        tiltHint = text("편한 자세로 잡은 뒤 중앙을 맞추세요", 11, MUTED);
        tiltCard.addView(tiltHint, margin(-1, -2, 0, 0, 0, 8));
        Button center = smallButton("현재 자세로 중앙 맞춤"); center.setOnClickListener(v -> calibrate());
        tiltCard.addView(center, new LinearLayout.LayoutParams(-1, dp(44)));
        fallbackTiltArea = column();
        fallbackTiltArea.addView(text("기울기 입력 대기 · 수동 피치", 11, AMBER));
        tiltSlider = slider(100, 50, MINT); tiltSlider.setContentDescription("수동 피치 벤드");
        tiltSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (fromUser && !motionReady) { tilt = (p - 50) / 50.0 * model.tiltAtMax; model.updateTilt(tilt); updateSound(); }
            }
            public void onStartTrackingTouch(SeekBar bar) { }
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        fallbackTiltArea.addView(tiltSlider, new LinearLayout.LayoutParams(-1, dp(48)));
        tiltCard.addView(fallbackTiltArea);
        controls.addView(tiltCard, margin(-1, -2, 0, 12, 0, 0));

        LinearLayout coverCard = panel();
        coverCard.addView(text("03  외부 화면에 음계 표시", 13, PURPLE));
        coverCard.addView(text("내부 화면으로 연주하면서 바깥 화면에 음을 보여줘요. 동시 화면을 지원하는 기기에서 사용할 수 있어요.", 12, MUTED), margin(-1, -2, 0, 8, 0, 10));
        coverStatus = text("외부 화면 지원 여부 확인 중", 12, MUTED);
        coverCard.addView(coverStatus, margin(-1, -2, 0, 0, 0, 10));
        coverButton = button("외부 화면 연결", PURPLE, BG);
        coverButton.setOnClickListener(v -> toggleCoverDisplay());
        coverCard.addView(coverButton, new LinearLayout.LayoutParams(-1, dp(46)));
        Button coverPreviewButton = smallButton("외부 화면 미리 보기");
        coverPreviewButton.setOnClickListener(v -> showCoverPreview());
        coverCard.addView(coverPreviewButton, margin(-1, dp(44), 0, 8, 0, 0));
        controls.addView(coverCard, margin(-1, -2, 0, 12, 0, 0));
        if (wide) {
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1); cp.leftMargin = dp(18);
            workspace.addView(controls, cp);
        } else workspace.addView(controls, margin(-1, -2, 0, 12, 0, 0));
        content.addView(workspace);
        TextView foot = text("기본: 펼치면 높은 음 · 오른쪽으로 기울이면 음정 상승", 11, MUTED);
        foot.setGravity(Gravity.CENTER); content.addView(foot, margin(-1, -2, 0, 14, 0, 12));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout playRow = row();
        playButton = button("▶  연주 시작", PURPLE, BG);
        playButton.setTextSize(16);
        playButton.setContentDescription("연주 시작. 캐릭터 전체 화면에서 연주합니다.");
        playButton.setOnClickListener(v -> startPerformance());
        playRow.addView(playButton, new LinearLayout.LayoutParams(0, dp(62), 1));
        root.addView(playRow, margin(-1, -2, 0, 10, 0, 0));
        TextView stageHint = text("연주 중에는 캐릭터만 표시 · 뒤로 가기 / 화면 두 번 탭으로 종료\n터치 시험에서는 화면을 위아래로 쓸어 음과 입 모양을 바꿔요", 11, MUTED);
        stageHint.setGravity(Gravity.CENTER);
        root.addView(stageHint, margin(-1, -2, 0, 9, 0, 2));
        setupUi = root;
        screenFrame = new FrameLayout(this);
        screenFrame.setBackgroundColor(BG);
        screenFrame.addView(setupUi, new FrameLayout.LayoutParams(-1, -1));
        characterStage = new FoldCharacterView(this);
        characterStage.setStageMode(true);
        characterStage.setVisibility(View.GONE);
        characterStage.setFocusableInTouchMode(true);
        characterStage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        characterStage.setContentDescription("폴드톤 캐릭터 연주 화면. 뒤로 가기 또는 두 번 탭으로 연주 종료.");
        characterStage.setOnClickListener(v -> stopPlaying());
        characterStage.setOnTouchListener((v, event) -> handleStageTouch(v, event));
        screenFrame.addView(characterStage, new FrameLayout.LayoutParams(-1, -1));
        setContentView(screenFrame);
        root.requestApplyInsets();
        applyPerformanceUi();
        syncMusicControls();
        refreshCoverStatus();
        updateSound(); refreshUi();
    }

    private void refreshUi() {
        updateCoverContent();
        if (status == null) return;
        if (performing) {
            if (characterStage != null) characterStage.update(inputAngle(), tilt, gate());
            return;
        }
        String state;
        int color = MINT;
        if (audio != null && audio.getError() != null) { state = "소리 출력 오류 · 설정의 센서 진단을 확인하세요"; color = AMBER; }
        else if (shizukuMode) {
            if (!shizukuReader.isShizukuRunning()) { state = "Shizuku 실행 필요 · 아래 연결 버튼에서 안내 확인"; color = AMBER; }
            else if (!shizukuReader.getPermissionGranted()) { state = "Shizuku · " + shizukuReader.getStatus(); color = AMBER; }
            else if (!shizukuReader.hasAngle()) { state = "Shizuku · " + shizukuReader.getStatus(); color = AMBER; }
            else if (shizukuReader.getAngle() <= 8) { state = "거의 접힌 상태 · 펼친 뒤 연주를 누르세요"; color = AMBER; }
            else state = gate() ? "●  Shizuku로 연주 중" : "●  Shizuku 각도 수신 · 아래 연주 버튼을 누르세요";
        }
        else if (manual) { state = hinge == null ? "터치 시험 모드 · 표준 접힘 각도 센서가 없어요" : "터치 시험 모드 · 접힘 각도를 슬라이더로 조절해요"; color = AMBER; }
        else if (!hingeFailure.isEmpty()) { state = hingeFailure + " · 터치 시험 사용 가능"; color = AMBER; }
        else if (hinge == null) { state = "표준 접힘 각도 센서 없음 · 터치 시험을 사용하세요"; color = AMBER; }
        else if (!ControlModel.finite(rawHinge)) {
            state = SystemClock.elapsedRealtime() - resumeAt > 4000 ? "각도값 수신 대기 · 살짝 접어보거나 터치 시험을 켜세요" : "접힘 센서 대기 중 · 휴대폰을 살짝 접어보세요";
            color = AMBER;
        } else if (rawHinge <= 8) { state = "거의 접힌 상태 · 펼친 뒤 연주를 눌러주세요"; color = AMBER; }
        else state = gate() ? "●  연주 중 · 접힘과 기울기가 소리에 반영돼요" : "●  접힘 각도 수신 중 · 아래 연주 버튼을 누르세요";
        if (audioManager != null && audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) { state = "미디어 음량이 0이에요 · 휴대폰 볼륨을 올려주세요"; color = AMBER; }
        setText(status, state); status.setTextColor(color);
        setText(noteValue, inputReady() ? model.noteName() : "—");
        setText(syllableValue, inputReady() ? model.solfege() : "대기");
        setText(frequencyValue, inputReady() ? String.format(Locale.US, "%.1f Hz", model.frequency()) : "각도 입력 필요");
        setText(scaleValue, ControlModel.SCALE_NAMES[model.scale] + " · " + model.rangeLabel());
        setText(inputLabel, manual ? "TOUCH → NOTE" : (shizukuMode ? "SHIZUKU → NOTE" : "HINGE → NOTE"));
        setText(hingeValue, ControlModel.finite(inputAngle()) ? String.format(Locale.US, "%.1f°", inputAngle()) : "—°");
        setText(hingeHint, String.format(Locale.KOREA, "%.0f° %s  →  %.0f° %s", model.lowAngle,
            model.reverseHinge ? "높은 음" : "낮은 음", model.highAngle, model.reverseHinge ? "낮은 음" : "높은 음"));
        setText(modeButton, "입력 방식 · " + (manual ? "터치 시험" : (shizukuMode ? "Shizuku" : "표준 센서")));
        setText(shizukuButton, shizukuMode && shizukuReader.isRunning() ? "Shizuku 다시 연결" : "Shizuku 연결 / 권한 허용");
        manualArea.setVisibility(manual ? View.VISIBLE : View.GONE);
        setText(tiltValue, String.format(Locale.US, "%+.1f°", tilt));
        setText(bendValue, String.format(Locale.KOREA, "← 낮게       %+.0f cent       높게 →", model.bend() * 100));
        setText(tiltHint, motionReady ? String.format(Locale.KOREA, "중앙 기준 · %.0f° 기울이면 최대 ±%.0f반음", model.tiltAtMax, model.maxBend) : "기울기 센서값 대기 중 · 아래 슬라이더로 시험 가능");
        fallbackTiltArea.setVisibility(!motionReady && SystemClock.elapsedRealtime() - resumeAt > 2500 ? View.VISIBLE : View.GONE);
        setText(playButton, "▶  연주 시작");
        instrument.update(inputAngle(), tilt, false);
    }

    private interface IntSetting { void changed(int value); }
    // Sync only on model changes, never from the frame refresh: a Spinner's
    // user selection can be waiting for its deferred onItemSelected callback.
    private void syncMusicControls() {
        if (scalePicker != null && scalePicker.getSelectedItemPosition() != model.scale) scalePicker.setSelection(model.scale);
        setText(chromaticButton, model.scale == 3 ? "✓ 반음 포함" : "반음 포함");
        setText(continuousButton, model.scale == 4 ? "✓ 연속으로" : "연속으로");
        setText(transitionValue, "음 전환 부드러움  " + Math.round(model.transitionMs) + "ms");
        if (transitionSlider != null && transitionSlider.getProgress() != Math.round(model.transitionMs))
            transitionSlider.setProgress(Math.round(model.transitionMs));
    }
    private LinearLayout musicControls() {
        LinearLayout body = column();
        body.addView(text("음계 / 음 이어짐", 13, PURPLE));
        final Spinner picker = new Spinner(this);
        scalePicker = picker;
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, ControlModel.SCALE_NAMES);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        picker.setSelection(model.scale);
        picker.setContentDescription("연주 음계");
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (picker != scalePicker || position != picker.getSelectedItemPosition() || position == model.scale) return;
                model.scale = position;
                settingsChanged();
            }
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        body.addView(picker, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout shortcuts = row();
        chromaticButton = smallButton("반음 포함");
        chromaticButton.setOnClickListener(v -> { model.scale = 3; settingsChanged(); });
        continuousButton = smallButton("연속으로");
        continuousButton.setOnClickListener(v -> { model.scale = 4; settingsChanged(); });
        shortcuts.addView(chromaticButton, new LinearLayout.LayoutParams(0, dp(44), 1));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, dp(44), 1); second.leftMargin = dp(8);
        shortcuts.addView(continuousButton, second);
        body.addView(shortcuts);
        transitionValue = text("음 전환 부드러움  " + Math.round(model.transitionMs) + "ms", 12, PURPLE);
        body.addView(transitionValue, margin(-1, -2, 0, 14, 0, 0));
        transitionSlider = slider(150, Math.round(model.transitionMs), PURPLE);
        transitionSlider.setContentDescription("음 전환 부드러움, 0부터 150 밀리초");
        transitionSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) { model.transitionMs = value; settingsChanged(); }
            }
            public void onStartTrackingTouch(SeekBar bar) { }
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        body.addView(transitionSlider, new LinearLayout.LayoutParams(-1, dp(44)));
        body.addView(text("0ms 빠르게 · 높일수록 길게 이어짐\n‘연속으로’는 음 사이의 모든 높이를 연주해요", 11, MUTED));
        return body;
    }
    private void addChoice(LinearLayout parent, String label, String[] choices, int selected, IntSetting setting) {
        parent.addView(text(label, 13, PURPLE), margin(-1, -2, 0, 16, 0, 4));
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, choices);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter); spinner.setSelection(selected);
        spinner.setContentDescription(label);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { setting.changed(pos); settingsChanged(); }
            public void onNothingSelected(AdapterView<?> p) { }
        });
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, dp(48)));
    }
    private void addSettingSlider(LinearLayout parent, String label, int lo, int hi, int current, String suffix, IntSetting setting) {
        TextView caption = text(label + "  " + current + suffix, 13, PURPLE);
        parent.addView(caption, margin(-1, -2, 0, 16, 0, 0));
        SeekBar bar = slider(hi - lo, current - lo, PURPLE); bar.setContentDescription(label);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                int value = p + lo; caption.setText(label + "  " + value + suffix);
                if (fromUser) { setting.changed(value); settingsChanged(); }
            }
            public void onStartTrackingTouch(SeekBar b) { }
            public void onStopTrackingTouch(SeekBar b) { }
        });
        parent.addView(bar, new LinearLayout.LayoutParams(-1, dp(48)));
    }
    private void addToggle(LinearLayout parent, String label, boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        Switch control = new Switch(this); control.setText(label); control.setTextColor(INK); control.setTextSize(13);
        control.setChecked(checked); control.setPadding(0, dp(8), 0, dp(8));
        control.setOnCheckedChangeListener(listener); parent.addView(control, new LinearLayout.LayoutParams(-1, dp(56)));
    }
    private void settingsChanged() { model.resetQuantizer(); model.updateTilt(tilt); saveSettings(); updateSound(); syncMusicControls(); refreshUi(); }
    private void showSettings() {
        finishStartupPrompt();
        stopPlaying();
        LinearLayout body = column(); body.setPadding(dp(24), dp(4), dp(24), dp(12));
        body.addView(text("연주 감각에 맞게 바꿔보세요. 설정은 자동 저장됩니다.", 12, MUTED));
        body.addView(text("화면은 세로·거꾸로 세로만 사용해요. 자동 회전을 끄면 현재 세로 방향을 유지합니다.", 11, MUTED), margin(-1, -2, 0, 10, 0, 4));
        addToggle(body, "앱 시작 시 펼치기 안내", promptToUnfold, (b, checked) -> {
            promptToUnfold = checked;
            saveSettings();
        });
        body.addView(text("접힌 상태로 앱을 실행하면 ‘휴대폰을 펼쳐 주세요’라고 안내해요. 조금 펼치면 닫히며 건너뛸 수도 있어요.", 11, MUTED));
        addChoice(body, "음계", ControlModel.SCALE_NAMES, model.scale, value -> model.scale = value);
        addSettingSlider(body, "음 전환 부드러움", 0, 150, Math.round(model.transitionMs), "ms", value -> model.transitionMs = value);
        body.addView(text("기본 60ms · 높일수록 음을 길게 이어줍니다. 좌우 피치는 빠르게 반응해요.", 11, MUTED));
        addChoice(body, "기준 음역", new String[]{"낮게 · C3부터", "기본 · C4부터", "높게 · C5부터"}, model.octave - 3, value -> model.octave = value + 3);
        addChoice(body, "연주 범위", new String[]{"1옥타브", "2옥타브"}, model.octaves - 1, value -> model.octaves = value + 1);
        addChoice(body, "소리", ControlModel.TIMBRE_NAMES, model.timbre, value -> model.timbre = value);
        String[] bendLabels = {"±1반음 · 섬세하게", "±2반음 · 기본", "±5반음", "±12반음 · 한 옥타브"};
        final int[] bends = {1, 2, 5, 12}; int bi = 1; for (int i = 0; i < bends.length; i++) if (model.maxBend == bends[i]) bi = i;
        addChoice(body, "피치 변화 폭", bendLabels, bi, value -> model.maxBend = bends[value]);
        addSettingSlider(body, "최대 피치에 도달하는 기울기", 10, 45, (int)model.tiltAtMax, "°", value -> model.tiltAtMax = value);
        addSettingSlider(body, "연주 시작 각도", 20, 90, (int)model.lowAngle, "°", value -> model.lowAngle = value);
        addSettingSlider(body, "연주 끝 각도", 110, 180, (int)model.highAngle, "°", value -> model.highAngle = value);
        addSettingSlider(body, "앱 음량", 0, 100, (int)(model.volume * 100), "%", value -> model.volume = value / 100f);
        addToggle(body, "접을수록 높은 음으로", model.reverseHinge, (b, checked) -> { model.reverseHinge = checked; settingsChanged(); });
        addToggle(body, "좌우 피치 방향 반대로", model.reverseTilt, (b, checked) -> { model.reverseTilt = checked; settingsChanged(); });
        Button diag = smallButton("센서·화면 진단 / 정보 복사"); diag.setOnClickListener(v -> showDiagnostics());
        body.addView(diag, margin(-1, dp(48), 0, 16, 0, 8));
        Button logs = smallButton("Shizuku 연결 안내 / 상태"); logs.setOnClickListener(v -> showShizukuGuide());
        body.addView(logs, margin(-1, dp(48), 0, 0, 0, 8));
        Button defaults = smallButton("기본 연주 설정으로 복원"); defaults.setOnClickListener(v -> {
            model.scale = 3; model.octave = 4; model.octaves = 1; model.timbre = 0; model.transitionMs = 60f;
            model.lowAngle = 40; model.highAngle = 170; model.maxBend = 2; model.tiltAtMax = 25;
            model.reverseHinge = model.reverseTilt = false; model.volume = .55f;
            settingsChanged(); toast("기본 설정으로 복원했어요. 설정 창을 다시 열면 반영됩니다.");
        });
        body.addView(defaults, new LinearLayout.LayoutParams(-1, dp(48)));
        ScrollView scroll = new ScrollView(this); scroll.addView(body);
        new AlertDialog.Builder(this).setTitle("폴드톤 설정").setView(scroll).setPositiveButton("완료", (d, w) -> { settingsChanged(); }).show();
    }
    private void showHelp() {
        finishStartupPrompt();
        stopPlaying();
        new AlertDialog.Builder(this).setTitle("폴드톤 연주 방법")
            .setMessage("1. 내부 화면에서 휴대폰을 책처럼 세로로 잡으세요.\n\n2. ‘현재 자세로 중앙 맞춤’을 누르세요.\n\n3. ‘연주 시작’을 누르면 메뉴가 사라지고 폴드톤 캐릭터만 나옵니다. 손을 떼어도 소리는 계속 납니다.\n\n4. 접으면 입이 작아지고, 펼치면 입이 크게 열립니다. 기본 반음계는 40°~170°에 도·도♯·레·레♯·미·파·파♯·솔·솔♯·라·라♯·시·높은 도를 배정하며, 음 사이를 부드럽게 이어줍니다. 입 모양은 실제 각도 0°~180°를 따르며 음계나 방향 반전 설정과 독립적입니다.\n\n5. 오른쪽으로 기울이면 피치가 올라가고, 왼쪽으로 기울이면 내려갑니다.\n\n‘음계 / 음 이어짐’에서 ‘연속으로’를 누르면 각도에 따라 음정이 끊김 없이 바뀝니다. ‘음 전환 부드러움’은 기본 60ms이며, 0~150ms에서 바꿀 수 있습니다. 높일수록 음을 길게 이어주지만 반응이 더 느긋해집니다.\n\n종료: 뒤로 가기 또는 캐릭터 화면을 같은 곳에서 두 번 톡톡 누르세요. 소리가 멈추고 설정 화면으로 돌아옵니다.\n\n‘입력 방식 → 터치 시험’으로 시작한 경우, 연주 화면에서 위로 쓸면 입이 열리고 음이 올라가며 아래로 쓸면 반대로 움직입니다.\n\n각도 입력은 ‘Shizuku 연결 / 권한 허용’으로 시작하세요. Shizuku 앱이 실행 중이어야 하며, 폴드톤 권한을 허용한 뒤 휴대폰을 접었다 펼치면 됩니다. 명령어를 입력할 필요는 없습니다. 기기가 중간 각도 기록을 제공해야 세밀하게 반응합니다. ‘입력 방식’에서 표준 센서나 터치 시험으로 바꿀 수도 있습니다.\n\n홈 화면·화면 잠금·다른 앱이나 창으로 이동하면 연주가 멈춥니다. 화면 크기나 방향이 바뀔 때는 가능한 한 캐릭터 화면을 유지하고 기울기 중앙을 다시 잡습니다.\n\n외부 화면: 시작 화면의 ‘외부 화면 연결’을 누른 뒤 연주를 시작하세요. 지원되는 기기에서는 내부 화면의 캐릭터와 함께 바깥 화면에 선택한 음·계이름·목표 주파수를 표시합니다. Shizuku 권한과 별도로 기기가 동시 표시를 지원해야 해요. ‘미리 보기’로 표시 모양을 확인할 수 있습니다. 앱을 나가면 연결을 해제하므로 돌아온 뒤 다시 연결하세요.\n\n시작 안내: 설정의 ‘앱 시작 시 펼치기 안내’를 켜면 접힌 상태로 실행했을 때 펼쳐 달라는 안내가 나옵니다. 조금 펼치면 자동으로 닫히며 ‘지금은 건너뛰기’도 가능합니다. 실제 각도를 확인할 수 없으면 안내를 띄우지 않습니다.\n\n화면 방향: 자동 회전을 켜도 세로와 거꾸로 세로(180°)로만 전환합니다. 90° 가로 방향으로는 돌아가지 않아요. 자동 회전을 끄면 현재 세로 방향을 유지합니다.\n\n소리가 안 들리면 미디어 음량을 확인하세요.")
            .setPositiveButton("알겠어요", null).setNeutralButton("센서 진단", (d, w) -> showDiagnostics()).show();
    }
    private String sensorInfo(Sensor s) {
        if (s == null) return "없음";
        return s.getName() + "\n제조사: " + s.getVendor() + "\n타입: " + s.getType() + " / " + s.getStringType()
            + "\n범위: " + s.getMaximumRange() + " / 해상도: " + s.getResolution() + "\n보고 모드: " + s.getReportingMode();
    }
    private String diagnosticText() {
        StringBuilder b = new StringBuilder();
        b.append("FoldTone 1.5.1\n").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" / Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT);
        b.append("\n\n[접힘 각도 센서]\n").append(sensorInfo(hinge));
        b.append("\n등록 성공: ").append(hingeRegistered).append("\n현재 raw: ").append(rawHinge)
            .append("\n받은 이벤트: ").append(hingeEvents).append("\n최근 변화 값: ").append(hingeSamples.toString());
        if (!hingeFailure.isEmpty()) b.append("\n오류: ").append(hingeFailure);
        b.append("\n\n[Shizuku 각도]\n선택: ").append(shizukuMode)
            .append("\nShizuku 실행: ").append(shizukuReader.isShizukuRunning())
            .append("\nShizuku 권한: ").append(shizukuReader.getPermissionGranted())
            .append("\nShizuku UID: ").append(shizukuReader.getBackendUid())
            .append("\n읽기 실행: ").append(shizukuReader.isRunning()).append("\n상태: ").append(shizukuReader.getStatus())
            .append("\n받은 추가 각도 수: ").append(shizukuReader.getReadingCount())
            .append("\n현재 각도: ").append(shizukuReader.getAngle()).append("\n출처: ").append(shizukuReader.getSource());
        b.append("\n\n[기울기]\n").append(sensorInfo(motion)).append("\n등록 성공: ").append(motionRegistered)
            .append("\n수신: ").append(motionReady).append("\nraw tilt: ").append(rawTilt).append("\n중앙: ").append(neutral)
            .append("\n현재 tilt: ").append(tilt).append("\n화면 회전: ").append(rotation);
        if (!motionFailure.isEmpty()) b.append("\n오류: ").append(motionFailure);
        b.append("\n\n[소리]\n실행: ").append(audio.isRunning()).append("\n샘플레이트: ").append(audio.getSampleRate())
            .append("\n음계: ").append(ControlModel.SCALE_NAMES[model.scale])
            .append("\n음 전환: ").append(model.transitionMs).append("ms")
            .append("\n목표 주파수: ").append(model.frequency()).append("\n오류: ").append(audio.getError());
        b.append("\n\n[외부 화면]\n").append(coverDisplay == null ? "초기화되지 않음" : coverDisplay.getDiagnostics());
        b.append("\n\n[세로 화면 방향]\n").append(portraitOrientation == null ? "초기화되지 않음" : portraitOrientation.getDiagnostics());
        b.append("\n\n[시작 안내]\n펼치기 안내: ").append(promptToUnfold)
            .append("\n물리 각도: ").append(physicalHingeAngle())
            .append("\n이번 실행 안내 종료: ").append(unfoldPrompt == null || unfoldPrompt.isFinished());
        b.append("\n\n[공개 센서 목록]\n");
        for (Sensor s : sensors.getSensorList(Sensor.TYPE_ALL)) b.append(s.getType()).append(" | ").append(s.getStringType()).append(" | ").append(s.getName()).append("\n");
        b.append("\n기기의 각도 보고 범위와 정밀도는 서로 다릅니다. 최근 값은 0.1° 이상 달라진 최대 18개입니다. 몇 단계만 바뀌는 경우 기기를 여러 각도로 움직인 뒤 값을 확인하세요. 움직이지 않을 때 이벤트가 멈추는 것은 정상입니다. 진단 정보는 복사 버튼을 누를 때만 클립보드에 복사됩니다.");
        return b.toString();
    }
    private void showDiagnostics() {
        finishStartupPrompt();
        stopPlaying();
        final String report = diagnosticText();
        TextView details = text(report, 12, INK); details.setTextIsSelectable(true); details.setPadding(dp(22), dp(10), dp(22), dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(details);
        new AlertDialog.Builder(this).setTitle("센서·화면 진단 · 현재 상태").setView(scroll)
            .setPositiveButton("닫기", null).setNeutralButton("정보 복사", (d, w) -> {
                ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("FoldTone sensor info", report));
                toast("진단 정보를 복사했어요.");
            }).show();
    }

    private int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }
    private TextView text(String s, float size, int color) { TextView v = new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(color); v.setIncludeFontPadding(false); v.setLineSpacing(dp(2), 1.04f); return v; }
    private LinearLayout column() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private LinearLayout row() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.HORIZONTAL); v.setGravity(Gravity.CENTER_VERTICAL); return v; }
    private LinearLayout panel() { LinearLayout v = column(); v.setPadding(dp(18), dp(16), dp(18), dp(16)); v.setBackground(round(CARD, 22, LINE)); return v; }
    private GradientDrawable round(int color, int radius, int border) { GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius)); if (border != 0) g.setStroke(dp(1), border); return g; }
    private Button button(String label, int bg, int fg) { Button v = new Button(this); v.setText(label); v.setTextColor(fg); v.setTextSize(13); v.setAllCaps(false); v.setMinWidth(0); v.setMinimumWidth(0); v.setPadding(dp(8), 0, dp(8), 0); v.setBackground(round(bg, 17, bg == CARD ? LINE : 0)); v.setStateListAnimator(null); return v; }
    private Button smallButton(String label) { return button(label, Color.rgb(36,43,65), INK); }
    private SeekBar slider(int max, int progress, int color) { SeekBar v = new SeekBar(this); v.setMax(max); v.setProgress(progress); v.setThumbTintList(ColorStateList.valueOf(color)); v.setProgressTintList(ColorStateList.valueOf(color)); v.setProgressBackgroundTintList(ColorStateList.valueOf(LINE)); return v; }
    private LinearLayout.LayoutParams margin(int width, int height, int l, int t, int r, int b) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height); p.setMargins(dp(l), dp(t), dp(r), dp(b)); return p; }
    private void setText(TextView v, String s) { if (v != null && !s.contentEquals(v.getText())) v.setText(s); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
