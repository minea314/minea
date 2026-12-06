package kr.happycall.voicelab;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Standalone, foreground voice-reference TTS experiment. It does not place calls. */
public final class MainActivity extends Activity {
    private static final int MICROPHONE_REQUEST = 10, IMPORT_REQUEST = 11, EXPORT_REQUEST = 12;
    private static final int INK = 0xff172c3b, MUTED = 0xff566a77, TEAL = 0xff087d72;
    private static final String SCRIPT = "안녕하세요. 수리 후 사용은 괜찮으신가요?";
    private static final String LEGACY_SCRIPT = "안녕하세요. 수리 후 사용 상태를 확인하기 위해 연락드렸습니다. 휴대폰을 사용하시면서 불편한 점이 있으시면 편하게 말씀해 주세요.";
    /** Perceptual presets for existing DSP controls; never injected as emotion prompts. */
    private static final class MoodPreset {
        final String name, description;
        final int speedStep, pitchStep, endStep;
        MoodPreset(String name, String description, int speedStep, int pitchStep, int endStep) {
            this.name = name; this.description = description;
            this.speedStep = speedStep; this.pitchStep = pitchStep; this.endStep = endStep;
        }
        VoiceAudioEffects.Settings settings() {
            return new VoiceAudioEffects.Settings((80 + speedStep * 5) / 100f,
                    (pitchStep - 6) / 2f, endStep / 4f);
        }
    }
    private static final MoodPreset[] MOODS = {
            new MoodPreset("원본", "속도와 높이를 바꾸지 않고 합성 원본 그대로 듣습니다.", 4, 6, 0),
            new MoodPreset("친절한 안내", "속도와 높이를 조금 올리고, 끝부분에는 약한 높이 보정을 더합니다.", 5, 7, 1),
            new MoodPreset("밝게", "속도와 높이를 더 올리고, 끝부분도 약하게 올려 비교합니다.", 6, 8, 2),
            new MoodPreset("차분하게", "말하기 속도를 조금 늦추고 전체 높이를 낮춥니다. 끝부분 보정은 끕니다.", 3, 5, 0),
            new MoodPreset("빠른 안내", "원래 높이를 유지하며 말하기 속도만 빠르게 합니다.", 6, 6, 0),
            new MoodPreset("가볍게 보정", "이전 버전의 가벼운 보정값입니다. 속도·높이·끝부분을 조금씩 올립니다.", 6, 7, 2)
    };
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LocalRecorder recorder = new LocalRecorder();
    private final List<VoiceProfiles.Profile> voices = new ArrayList<>();
    private final StringBuilder diagnostics = new StringBuilder();
    private ModelFiles models;
    private VoiceProfiles profiles;
    private CrashDiagnostics crashDiagnostics;
    private volatile VoiceEngine engine;
    private AtomicBoolean cancellation;
    private boolean busy, recording, destroyed, ready, foreground;
    private long operationId, operationStarted;
    private String taskProgress = "준비 중", selectedId;
    private File referenceFile, generatedFile, rawGeneratedFile, exportFile;
    private volatile File unpublishedOutput, unpublishedAdjustedOutput;
    private VoiceAudioEffects.Settings renderedSettings = VoiceAudioEffects.Settings.DEFAULT;
    private double renderedAudioSeconds, effectsElapsedSeconds;
    private boolean restoringEffectControls;
    private Uri pendingImport, pendingExport;
    private MediaPlayer player;
    private TextView modelState, recordingState, resultState, voiceState, status, clock, crashState;
    private TextView speedLabel, pitchLabel, endLiftLabel, effectState, moodHint;
    private EditText nameField, transcriptField, textField;
    private Spinner voiceSelector;
    private SeekBar speedSlider, pitchSlider, endLiftSlider;
    private ProgressBar progressBar;
    private Button downloadButton, recordButton, importButton, previewReferenceButton;
    private Button registerButton, generateButton, previewVoiceButton, previewResultButton;
    private Button exportButton, stopPlaybackButton, deleteVoiceButton, cancelButton, shortScriptButton;
    private Button previewRawResultButton, gentlePresetButton, resetEffectsButton, moodButton;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (destroyed || !busy) return;
            clock.setText(String.format(Locale.KOREA, "작업 중 · %.0f초", (SystemClock.elapsedRealtime() - operationStarted) / 1000.0));
            main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        models = new ModelFiles(getFilesDir());
        profiles = new VoiceProfiles(getFilesDir());
        crashDiagnostics = new CrashDiagnostics(getApplicationContext());
        buildUi();
        restoreUiState(state);
        log("앱 0.1.4 · " + Build.MODEL + " · Android " + Build.VERSION.RELEASE);
        log("엔진 onnxruntime_cpu_local 1.24.3 · CPU 4 threads");
        log("모델 " + ModelFiles.REPOSITORY + " @ " + ModelFiles.REVISION);
        runTask("모델 파일과 저장한 목소리 확인 중…", false, (token, id) -> {
            post(id, () -> crashState.setText(crashDiagnostics.previousFailureSummary()));
            boolean installed = models.isReady();
            List<VoiceProfiles.Profile> saved = profiles.list();
            post(id, () -> {
                ready = installed;
                updateModelState();
                setVoices(saved, null);
                if (profiles.getSkippedInvalidCount() > 0) log("손상되거나 호환되지 않는 프로필 제외: " + profiles.getSkippedInvalidCount());
            });
            return installed ? "모델 준비 완료. 목소리를 등록하거나 새 문장을 생성해 보세요." : "먼저 음성 모델을 내려받아 주세요. 목소리 녹음은 미리 할 수 있습니다.";
        });
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfff1f5f6);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(22), dp(18), dp(20));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView label = text("VOICE LAB  /  LOCAL 0.1.4", 12, TEAL, true);
        content.addView(label);
        TextView title = text("내 목소리 실험실", 30, INK, true);
        marginAdd(content, title, 8);
        marginAdd(content, text("녹음 한 번, 새로운 문장으로.\n해피콜과 별도로 설치되는 음성 테스트 앱입니다.", 15, MUTED, false), 8);
        LinearLayout intro = card(content, null, "이 앱에서 하는 실험");
        intro.addView(text("내 녹음 + 정확한 녹음 대본 + 새 문장 → 내 음색을 참고한 새 음성", 16, INK, true));
        marginAdd(intro, text("목소리 등록은 참조 음성의 특징을 저장하는 과정입니다. 새 모델을 학습하거나 RVC 모델을 만드는 기능은 아닙니다. 합성이 끝난 뒤 재생하며, 실시간 통화 연결은 포함하지 않습니다.", 14, MUTED, false), 8);

        LinearLayout stabilityCard = card(content, null, "목소리 분위기를 골라 들어 보세요");
        stabilityCard.addView(text("친절한 안내·밝게·차분하게 등 분위기 프리셋을 추가했습니다. 속도·높이·끝부분 보정을 한 번에 선택하고 직접 더 조절할 수 있습니다. 기존 목소리와 모델은 그대로 사용합니다.", 14, MUTED, false));
        crashState = text("이전 앱 종료 기록을 확인하는 중…", 13, INK, false);
        marginAdd(stabilityCard, crashState, 10);
        button(stabilityCard, "진단 정보 복사", false, v -> copyDiagnostics());

        LinearLayout modelCard = card(content, "01", "음성 모델 준비");
        modelState = text("모델 파일 확인 중…", 16, TEAL, true);
        modelCard.addView(modelState);
        marginAdd(modelCard, text("M5-TTS 50M · 음성 코덱 포함 약 1.40 GB\n처음 한 번 Wi-Fi에서 내려받아 주세요. 저장 공간 2 GB 이상을 권장합니다. 파일을 검증한 뒤에는 비행기 모드에서도 등록·생성할 수 있습니다.", 14, MUTED, false), 10);
        downloadButton = button(modelCard, "음성 모델 내려받기", true, v -> download());
        marginAdd(modelCard, text("인터넷은 공개 모델 다운로드에 사용합니다. 녹음·대본·합성 문장을 전송하는 기능은 없습니다.", 12, MUTED, false), 8);

        LinearLayout referenceCard = card(content, "02", "내 목소리 등록");
        referenceCard.addView(text("조용한 곳에서 짧은 한 문장을 3~5초 정도 읽어 주세요. 6초에 자동으로 녹음을 마칩니다. 끝까지 읽지 못했다면 더 짧은 문장으로 다시 녹음해 주세요.", 14, MUTED, false));
        label(referenceCard, "목소리 이름");
        nameField = edit(referenceCard, "내 목소리 1", 1, 40);
        label(referenceCard, "녹음에서 실제로 말할 문장");
        transcriptField = edit(referenceCard, SCRIPT, 4, 500);
        shortScriptButton = button(referenceCard, "짧은 예문으로 새 녹음 준비", false, v -> {
            if (busy || recording) return;
            stopPlayback();
            // Disassociate the draft only. Stored voice profiles and their WAVs are untouched.
            referenceFile = null;
            transcriptField.setText(SCRIPT);
            recordingState.setText("짧은 예문을 준비했습니다. 아래 녹음 버튼을 눌러 처음부터 읽어 주세요.");
            saveDraft();
            updateButtons();
        });
        marginAdd(referenceCard, text("녹음에 없는 말을 대본에 넣지 마세요. 기존 파일을 가져왔다면 위 내용을 실제 녹음과 똑같이 고쳐 주세요.", 12, MUTED, false), 6);
        recordButton = button(referenceCard, "●  이 문장 녹음하기", true, v -> toggleRecording());
        importButton = button(referenceCard, "녹음 파일 가져오기 · WAV / M4A", false, v -> importAudio());
        recordingState = text("아직 준비한 녹음이 없습니다.", 14, MUTED, false);
        marginAdd(referenceCard, recordingState, 10);
        previewReferenceButton = button(referenceCard, "등록할 녹음 듣기", false, v -> play(referenceFile, "등록할 녹음"));
        registerButton = button(referenceCard, "목소리 분석·등록", true, v -> registerVoice());

        LinearLayout synthesisCard = card(content, "03", "새 문장으로 합성");
        synthesisCard.addView(text("등록한 목소리를 고른 뒤 짧은 문장부터 시험해 보세요. 처음 생성할 때는 모델을 여는 시간이 추가됩니다. 같은 화면에서 이어서 생성하면 준비한 모델과 일부 참조 계산을 재사용합니다.", 14, MUTED, false));
        label(synthesisCard, "사용할 목소리");
        voiceSelector = new Spinner(this);
        synthesisCard.addView(voiceSelector, new LinearLayout.LayoutParams(-1, dp(52)));
        voiceSelector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                selectedId = pos >= 0 && pos < voices.size() ? voices.get(pos).id : null;
                updateVoiceState();
                updateButtons();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { selectedId = null; }
        });
        voiceState = text("등록한 목소리가 없습니다.", 13, MUTED, false);
        synthesisCard.addView(voiceState);
        previewVoiceButton = button(synthesisCard, "선택한 목소리의 원본 녹음 듣기", false, v -> {
            VoiceProfiles.Profile p = selectedVoice();
            if (p != null) play(originalAudio(p), "등록 원본");
        });
        deleteVoiceButton = button(synthesisCard, "선택한 목소리 삭제", false, v -> deleteVoice());
        label(synthesisCard, "새로 읽을 문장 · 최대 200자");
        textField = edit(synthesisCard, "충전 속도가 느려 불편하셨겠습니다. 잠시만 기다려 주시면 담당자에게 연결해 드리겠습니다.", 4, 200);
        generateButton = button(synthesisCard, "이 목소리로 음성 생성", true, v -> generate());
        resultState = text("생성 결과와 단계별 소요 시간이 여기에 표시됩니다.", 14, MUTED, false);
        marginAdd(synthesisCard, resultState, 12);

        label(synthesisCard, "목소리 분위기 · 음성 보정");
        marginAdd(synthesisCard, text("분위기 이름은 속도·높이 조합을 비교하기 위한 프리셋입니다. 문장별 감정이나 웃음 섞인 발성을 새로 만들어 내지는 않습니다.", 13, MUTED, false), 6);
        moodButton = button(synthesisCard, "분위기 선택 · 원본", true, v -> showMoodPicker());
        moodHint = text("", 13, TEAL, false);
        marginAdd(synthesisCard, moodHint, 8);
        label(synthesisCard, "속도·높이 세부 조절");
        marginAdd(synthesisCard, text("한 번 합성한 뒤 자유롭게 비교해 보세요. 보정 전 원본을 보관하므로 조절을 반복해도 변형이 누적되지 않습니다.", 13, MUTED, false), 6);
        speedLabel = text("", 15, INK, true);
        marginAdd(synthesisCard, speedLabel, 12);
        speedSlider = effectSlider(synthesisCard, 10, 4, "말하기 속도 0.80배부터 1.30배");
        pitchLabel = text("", 15, INK, true);
        marginAdd(synthesisCard, pitchLabel, 10);
        pitchSlider = effectSlider(synthesisCard, 12, 6, "목소리 높이 마이너스 3반음부터 플러스 3반음");
        endLiftLabel = text("", 15, INK, true);
        marginAdd(synthesisCard, endLiftLabel, 10);
        endLiftSlider = effectSlider(synthesisCard, 6, 0, "끝부분 높이 보정 0반음부터 1.5반음");
        marginAdd(synthesisCard, text("끝부분 보정은 후반의 음높이를 조금씩 올리는 실험 기능입니다. 너무 높이면 질문처럼 들릴 수 있습니다. 음량이 작아지거나 말이 느려지는 현상을 자동으로 교정하지는 않습니다.", 12, MUTED, false), 4);
        gentlePresetButton = button(synthesisCard, "가볍게 보정 · 1.10배 / +0.5반음 / 끝 +0.5", false, v -> setEffectControls(6, 7, 2));
        resetEffectsButton = button(synthesisCard, "원래 속도·높이로 설정", false, v -> setEffectControls(4, 6, 0));
        effectState = text("", 13, TEAL, false);
        marginAdd(synthesisCard, effectState, 10);
        previewResultButton = button(synthesisCard, "설정 적용해서 듣기", true, v -> applyEffects(true, false));
        previewRawResultButton = button(synthesisCard, "보정 전 합성 원본 듣기", false, v -> play(rawGeneratedFile, "보정 전 합성 원본"));
        exportButton = button(synthesisCard, "현재 설정으로 WAV 저장", false, v -> applyEffects(false, true));
        stopPlaybackButton = button(synthesisCard, "재생 정지", false, v -> stopPlayback());
        marginAdd(synthesisCard, text("생성 중에는 이 화면을 켜 두세요. 다른 앱으로 이동하거나 화면을 끄면 진행 중인 작업을 취소합니다. 완성된 음성만 재생할 수 있습니다.", 12, MUTED, false), 8);

        LinearLayout about = card(content, null, "테스트 정보");
        about.addView(text("한국어 · 24 kHz 모노 WAV · 기기 내 CPU 추론\n원본 녹음을 번갈아 들으며 음색을 비교할 수 있습니다. 유사도 점수는 자동으로 계산하지 않습니다. 이 앱은 기본 전화 앱이나 시스템 TTS 엔진으로 등록되지 않습니다.", 13, MUTED, false));
        button(about, "진단 정보 복사", false, v -> copyDiagnostics());
        button(about, "모델·오픈소스 정보", false, v -> new AlertDialog.Builder(this)
                .setTitle("모델·오픈소스 정보")
                .setMessage("M5-TTS-50M-ONNX\nASLP-lab · Apache License 2.0\nhttps://huggingface.co/ASLP-lab/M5-TTS-50M-ONNX\n\nONNX Runtime 1.24.3 · Microsoft · MIT License\nhttps://github.com/microsoft/onnxruntime\n\nSonic Java · Bill Cox · Apache License 2.0\nhttps://github.com/waywardgeek/sonic\n속도·피치 후처리에 사용하며 저작권·변경 고지를 앱에 포함합니다. 모델 가중치는 첫 준비 단계에서 공식 저장소에서 내려받습니다.")
                .setPositiveButton("닫기", null).show());

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(18), dp(10), dp(18), dp(12));
        footer.setBackgroundColor(Color.WHITE);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        footer.addView(progressBar, new LinearLayout.LayoutParams(-1, dp(5)));
        status = text("앱을 준비하는 중입니다.", 13, INK, false);
        status.setMaxLines(4);
        marginAdd(footer, status, 6);
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        clock = text("기기 안에서 처리", 11, MUTED, false);
        controls.addView(clock, new LinearLayout.LayoutParams(0, -2, 1));
        cancelButton = new Button(this);
        cancelButton.setText("작업 취소");
        cancelButton.setTextSize(12);
        cancelButton.setOnClickListener(v -> cancelTask("취소 요청 중… 진행 중인 계산이 멈추면 정리합니다."));
        controls.addView(cancelButton, new LinearLayout.LayoutParams(dp(105), dp(44)));
        footer.addView(controls);
        root.addView(footer);
        setContentView(root);
        updateButtons();
    }

    private void download() {
        runTask("모델 다운로드 준비 중…", true, (token, id) -> {
            models.download(token, (name, done, total) -> {
                int progress = (int) Math.min(1000, done * 1000L / Math.max(1, total));
                report(id, name + "\n" + String.format(Locale.KOREA, "%.0f / %.0f MB · %.1f%%", done / 1e6, total / 1e6, done * 100.0 / total));
                post(id, () -> { progressBar.setIndeterminate(false); progressBar.setProgress(progress); });
            });
            check(token);
            post(id, () -> { ready = true; updateModelState(); });
            return "모델 준비 완료. 이제 인터넷 없이 목소리 등록·생성을 시험할 수 있습니다.";
        });
    }

    private void toggleRecording() {
        if (recording) {
            recordButton.setEnabled(false);
            recordButton.setText("녹음 저장 중…");
            recorder.stop();
            return;
        }
        if (busy || recorder.isRecording()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE_REQUEST);
            return;
        }
        stopPlayback();
        recording = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        File destination = new File(getCacheDir(), "recording-" + System.currentTimeMillis() + ".wav");
        recordingState.setText("녹음 시작 중…");
        status.setText("위에 적힌 문장을 자연스럽게 읽은 뒤 녹음 끝내기를 눌러 주세요.");
        updateButtons();
        recorder.start(destination, new LocalRecorder.Callback() {
            @Override public void onProgress(double seconds) {
                if (!destroyed) recordingState.setText(String.format(Locale.KOREA, "● 녹음 중 %.1f / 6초", seconds));
            }
            @Override public void onCompleted(File file, double seconds) {
                if (destroyed) return;
                recording = false;
                replaceReference(file);
                recordingState.setText(String.format(Locale.KOREA, "녹음 준비 완료 · %.1f초 · 원본을 들어 확인해 주세요.", seconds));
                status.setText("대본과 실제로 읽은 내용이 같으면 목소리 분석·등록을 눌러 주세요.");
                saveDraft();
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                updateButtons();
            }
            @Override public void onError(String message) {
                if (destroyed) return;
                recording = false;
                recordingState.setText(message);
                status.setText(message);
                log("녹음 오류: " + message);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                updateButtons();
            }
        });
    }

    private void importAudio() {
        if (busy || recording) return;
        stopPlayback();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        startActivityForResult(intent, IMPORT_REQUEST);
    }

    private void acceptAudio(Uri uri) {
        runTask("가져온 녹음을 읽는 중…", true, (token, id) -> {
            float[] pcm = AudioFiles.readMono24k(this, uri, token);
            VoiceEngine.validateRegistrationLength(pcm.length);
            String warning = AudioFiles.analyze(pcm).warning();
            check(token);
            File destination = new File(getCacheDir(), "import-" + System.currentTimeMillis() + ".wav");
            try (WavSink sink = new WavSink(destination)) { sink.write(pcm); }
            if (token.get()) { destination.delete(); check(token); }
            post(id, () -> {
                replaceReference(destination);
                recordingState.setText(String.format(Locale.KOREA, "파일 준비 완료 · %.1f초 · 대본을 실제 녹음과 같게 수정해 주세요.", pcm.length / 24000.0) + (warning.isEmpty() ? "" : "\n" + warning));
                saveDraft();
            });
            return "파일을 가져왔습니다. 녹음 대본을 확인한 뒤 목소리를 등록해 주세요.";
        });
    }

    private void registerVoice() {
        if (!ready || referenceFile == null || !referenceFile.isFile()) return;
        final String name = nameField.getText().toString().trim();
        final String transcript = transcriptField.getText().toString().trim();
        final File reference = referenceFile;
        if (name.isEmpty() || transcript.isEmpty()) { status.setText("목소리 이름과 실제 녹음 대본을 입력해 주세요."); return; }
        stopPlayback();
        saveDraft();
        runTask("녹음을 분석할 준비 중…", true, (token, id) -> {
            reportEngine(id, "등록할 녹음 파일을 읽는 중…");
            float[] pcm = AudioFiles.readMono24k(reference, token);
            VoiceEngine.validateRegistrationLength(pcm.length);
            String warning = AudioFiles.analyze(pcm).warning();
            reportEngine(id, String.format(Locale.KOREA, "녹음 읽기 완료 · %.2f초 · 분석 엔진 준비 중…", pcm.length / 24000.0));
            VoiceEngine local = ensureEngine(id);
            long[][] codes = local.registerVoice(pcm, token, message -> reportEngine(id, message));
            check(token);
            reportEngine(id, "분석 완료 · 목소리 프로필을 저장하는 중…");
            VoiceProfiles.Profile profile = profiles.save(name, transcript, codes);
            File original = originalAudio(profile);
            try {
                try (WavSink sink = new WavSink(original)) { sink.write(pcm); }
                check(token);
            } catch (Exception failure) {
                original.delete();
                try { profiles.delete(profile); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
            List<VoiceProfiles.Profile> saved = profiles.list();
            post(id, () -> {
                setVoices(saved, profile.id);
                recordingState.setText("‘" + name + "’ 등록 완료 · 아래에서 새 문장을 생성해 보세요." + (warning.isEmpty() ? "" : "\n" + warning));
                if (!warning.isEmpty()) log("녹음 품질 권고: " + warning);
                saveDraft();
            });
            return "목소리 특징을 폰에 저장했습니다. 새 문장을 입력해 합성해 보세요.";
        });
    }

    private void generate() {
        final VoiceProfiles.Profile profile = selectedVoice();
        final String text = textField.getText().toString().trim();
        final VoiceAudioEffects.Settings settings = selectedEffects();
        if (!ready || profile == null) return;
        if (text.isEmpty()) { status.setText("새로 읽을 문장을 입력해 주세요."); return; }
        stopPlayback();
        saveDraft();
        runTask("합성 모델을 준비하는 중…", true, (token, id) -> {
            File destination = new File(getFilesDir(), "generated-" + System.currentTimeMillis() + ".wav");
            File adjusted = new File(getFilesDir(), "adjusted-" + System.currentTimeMillis() + "-" + id + ".wav");
            unpublishedOutput = destination;
            unpublishedAdjustedOutput = adjusted;
            VoiceEngine.Result result;
            VoiceAudioEffects.Result effects;
            double constructorSeconds, totalGenerationSeconds;
            try {
                long started = System.nanoTime();
                VoiceEngine local = ensureEngine(id);
                constructorSeconds = (System.nanoTime() - started) / 1e9;
                result = local.generate(text, profile.transcript, profile.codes,
                        destination, token, message -> reportEngine(id, message));
                totalGenerationSeconds = (System.nanoTime() - started) / 1e9;
                check(token);
                reportEngine(id, settings.isIdentity() ? "생성 음성을 확인하는 중…" : "생성 음성의 속도·높이를 적용하는 중…");
                effects = VoiceAudioEffects.process(destination, adjusted, settings, token);
                check(token);
            } catch (Exception | OutOfMemoryError failure) {
                destination.delete();
                adjusted.delete();
                unpublishedOutput = null;
                unpublishedAdjustedOutput = null;
                throw failure;
            }
            post(id, () -> {
                if (token.get()) {
                    destination.delete(); adjusted.delete();
                    unpublishedOutput = null; unpublishedAdjustedOutput = null;
                    return;
                }
                File oldRaw = rawGeneratedFile, oldAdjusted = generatedFile;
                rawGeneratedFile = destination;
                generatedFile = effects.file;
                renderedSettings = settings;
                renderedAudioSeconds = effects.audioSeconds;
                effectsElapsedSeconds = effects.elapsedSeconds;
                unpublishedOutput = null;
                unpublishedAdjustedOutput = null;
                deleteSuperseded(oldRaw);
                deleteSuperseded(oldAdjusted);
                String detail = String.format(Locale.KOREA, "%s\nAI 생성 총 %.1f초 · 보정 전 음성 %.1f초\n준비 %.1f초 / 음성 계산 %.1f초 / WAV 변환 %.1f초\nRTF %.2f · CPU 4 threads · 24 kHz WAV\n%s\n%s", profile.name,
                        totalGenerationSeconds, result.audioSeconds,
                        constructorSeconds + result.modelLoadSeconds, result.textToCodesSeconds, result.decodeSeconds,
                        totalGenerationSeconds / Math.max(0.001, result.audioSeconds),
                        result.reusedReferenceDecode ? "같은 목소리의 참조 계산 일부 재사용" : result.reusedSynthesis ? "준비된 합성 모델 재사용" : "첫 생성 · 합성 모델 준비 포함",
                        result.truncated ? "생성 길이 제한에 도달해 문장 끝이 잘렸을 수 있습니다. 짧은 문장으로 다시 시도해 주세요." : "생성 완료. 원본 녹음과 번갈아 들어 보세요.");
                resultState.setText(detail);
                updateEffectLabels();
                saveDraft();
                log("합성 결과: " + result.provider + " · " + result.frames + " frames · " + String.format(Locale.ROOT, "total=%.3fs / audio=%.3fs / prepare=%.3fs / codes=%.3fs / decode=%.3fs", totalGenerationSeconds, result.audioSeconds, constructorSeconds + result.modelLoadSeconds, result.textToCodesSeconds, result.decodeSeconds)
                        + " · reference_frames_reused=" + result.referenceFramesReused + " · reference_cache_tensor_bytes=" + result.referenceCacheBytes + " · truncated=" + result.truncated);
                log("음성 보정: " + effectDescription(settings) + String.format(Locale.ROOT, " · %.3fs", effects.elapsedSeconds));
            });
            return result.truncated ? "길이 제한까지 생성했습니다. 결과를 확인하고 더 짧은 문장으로 다시 시도해 주세요." : "음성 생성 완료. 설정을 조절해서 듣거나 WAV로 저장해 주세요.";
        });
    }

    private void applyEffects(boolean playAfter, boolean exportAfter) {
        if (busy || recording) return;
        final File original = rawGeneratedFile;
        if (original == null || !original.isFile()) { status.setText("먼저 새 문장을 합성해 주세요."); return; }
        final VoiceAudioEffects.Settings settings = selectedEffects();
        stopPlayback();
        if (settings.sameAs(renderedSettings) && generatedFile != null && generatedFile.isFile()) {
            if (playAfter) play(generatedFile, "현재 설정의 음성");
            if (exportAfter) export();
            return;
        }
        runTask("원본 합성 음성에 속도·높이를 적용하는 중…", true, (token, id) -> {
            File destination = new File(getFilesDir(), "adjusted-" + System.currentTimeMillis() + "-" + id + ".wav");
            unpublishedAdjustedOutput = destination;
            VoiceAudioEffects.Result effects;
            try {
                effects = VoiceAudioEffects.process(original, destination, settings, token);
                check(token);
            } catch (Exception | OutOfMemoryError failure) {
                destination.delete(); unpublishedAdjustedOutput = null;
                throw failure;
            }
            post(id, () -> {
                if (token.get()) { destination.delete(); unpublishedAdjustedOutput = null; return; }
                File previous = generatedFile;
                generatedFile = effects.file;
                renderedSettings = settings;
                renderedAudioSeconds = effects.audioSeconds;
                effectsElapsedSeconds = effects.elapsedSeconds;
                unpublishedAdjustedOutput = null;
                deleteSuperseded(previous);
                updateEffectLabels();
                saveDraft();
                log("음성 보정: " + effectDescription(settings) + String.format(Locale.ROOT, " · %.3fs · audio=%.3fs", effects.elapsedSeconds, effects.audioSeconds));
            });
            return settings.isIdentity() ? "보정 전 원본 설정을 적용했습니다." : "속도·높이를 적용했습니다. AI 합성은 다시 실행하지 않았습니다.";
        }, () -> {
            if (playAfter) play(generatedFile, "현재 설정의 음성");
            if (exportAfter) export();
        });
    }

    private void deleteSuperseded(File previous) {
        if (previous != null && !previous.equals(rawGeneratedFile) && !previous.equals(generatedFile)) previous.delete();
    }

    private VoiceAudioEffects.Settings selectedEffects() {
        if (speedSlider == null || pitchSlider == null || endLiftSlider == null) return VoiceAudioEffects.Settings.DEFAULT;
        return new VoiceAudioEffects.Settings((80 + speedSlider.getProgress() * 5) / 100f,
                (pitchSlider.getProgress() - 6) / 2f, endLiftSlider.getProgress() / 4f);
    }

    private String effectDescription(VoiceAudioEffects.Settings settings) {
        int index = moodIndex(settings);
        String name = index < 0 ? "직접 조절" : MOODS[index].name;
        return name + " · " + String.format(Locale.KOREA, "%.2f배 / 높이 %+.1f반음 / 끝 +%.2f반음",
                settings.speed, settings.pitchSemitones, settings.endLiftSemitones);
    }

    private static int moodIndex(VoiceAudioEffects.Settings settings) {
        for (int i = 0; i < MOODS.length; i++) if (MOODS[i].settings().sameAs(settings)) return i;
        return -1;
    }

    private void showMoodPicker() {
        if (busy || recording || destroyed) return;
        String[] names = new String[MOODS.length];
        for (int i = 0; i < MOODS.length; i++) names[i] = MOODS[i].name;
        new AlertDialog.Builder(this)
                .setTitle("목소리 분위기 선택")
                .setSingleChoiceItems(names, moodIndex(selectedEffects()), (dialog, which) -> {
                    if (!busy && !recording && !destroyed && which >= 0 && which < MOODS.length) {
                        MoodPreset preset = MOODS[which];
                        setEffectControls(preset.speedStep, preset.pitchStep, preset.endStep);
                        status.setText("‘" + preset.name + "’ 설정을 선택했습니다. ‘설정 적용해서 듣기’로 비교해 주세요.");
                    }
                    dialog.dismiss();
                })
                .setNegativeButton("닫기", null)
                .show();
    }

    private void setEffectControls(int speed, int pitch, int endLift) {
        restoringEffectControls = true;
        speedSlider.setProgress(speed); pitchSlider.setProgress(pitch); endLiftSlider.setProgress(endLift);
        restoringEffectControls = false;
        onEffectControlsChanged();
    }

    private void onEffectControlsChanged() {
        if (restoringEffectControls || cancelButton == null) return;
        stopPlayback();
        updateEffectLabels();
        saveDraft();
    }

    private void updateEffectLabels() {
        if (effectState == null) return;
        VoiceAudioEffects.Settings settings = selectedEffects();
        int mood = moodIndex(settings);
        moodButton.setText("분위기 선택 · " + (mood < 0 ? "직접 조절" : MOODS[mood].name));
        moodHint.setText(mood < 0 ? "직접 조절한 설정입니다. 원본과 비교하며 원하는 느낌을 찾아보세요." : MOODS[mood].description);
        speedLabel.setText(String.format(Locale.KOREA, "말하기 속도  %.2f배", settings.speed));
        pitchLabel.setText(String.format(Locale.KOREA, "목소리 높이  %+.1f반음", settings.pitchSemitones));
        endLiftLabel.setText(String.format(Locale.KOREA, "끝부분 높이 보정  +%.2f반음 · 실험", settings.endLiftSemitones));
        boolean hasOriginal = rawGeneratedFile != null && rawGeneratedFile.isFile();
        if (!hasOriginal) {
            effectState.setText("새로 생성하는 음성에도 이 설정이 적용됩니다. 기본값은 보정 없는 원본입니다.");
        } else if (!settings.sameAs(renderedSettings) || generatedFile == null || !generatedFile.isFile()) {
            effectState.setText("설정이 바뀌었습니다. ‘설정 적용해서 듣기’ 또는 ‘현재 설정으로 WAV 저장’을 누르면 원본에 적용합니다.");
        } else {
            effectState.setText("현재 결과 · " + effectDescription(settings)
                    + (renderedAudioSeconds > 0 ? String.format(Locale.KOREA, "\n재생 길이 %.1f초 · 보정 처리 %.2f초", renderedAudioSeconds, effectsElapsedSeconds) : "")
                    + "\n말하기 속도 조절은 AI 합성 대기 시간을 줄이지 않습니다.");
        }
    }

    private VoiceEngine ensureEngine(long id) throws Exception {
        if (engine == null) engine = new VoiceEngine(models.getDirectory(), 4, message -> reportEngine(id, message));
        return engine;
    }

    private void deleteVoice() {
        VoiceProfiles.Profile profile = selectedVoice();
        if (profile == null || busy || recording) return;
        new AlertDialog.Builder(this).setTitle("등록한 목소리 삭제")
                .setMessage("‘" + profile.name + "’의 목소리 특징과 앱에 보관한 원본 녹음을 지울까요?")
                .setNegativeButton("취소", null)
                .setPositiveButton("삭제", (dialog, which) -> {
                    stopPlayback();
                    runTask("목소리를 삭제하는 중…", false, (token, id) -> {
                        profiles.delete(profile);
                        File original = originalAudio(profile);
                        boolean cleanupFailed = original.exists() && !original.delete();
                        List<VoiceProfiles.Profile> saved = profiles.list();
                        post(id, () -> setVoices(saved, null));
                        return cleanupFailed ? "목소리 특징은 삭제했습니다. 앱에 보관한 원본 녹음 파일은 정리하지 못했습니다." : "등록한 목소리를 삭제했습니다.";
                    });
                }).show();
    }

    private File originalAudio(VoiceProfiles.Profile profile) {
        return new File(new File(getFilesDir(), "reference-audio"), profile.id + ".wav");
    }

    private void replaceReference(File file) {
        File old = referenceFile;
        referenceFile = file;
        if (old != null && !old.equals(file)) old.delete();
    }

    private void setVoices(List<VoiceProfiles.Profile> saved, String preferId) {
        voices.clear(); voices.addAll(saved);
        List<String> labels = new ArrayList<>();
        int selected = 0;
        String target = preferId != null ? preferId : selectedId;
        for (int i = 0; i < voices.size(); i++) {
            VoiceProfiles.Profile profile = voices.get(i);
            labels.add(profile.name);
            if (profile.id.equals(target)) selected = i;
        }
        if (labels.isEmpty()) labels.add("먼저 목소리를 등록해 주세요");
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        voiceSelector.setAdapter(adapter);
        voiceSelector.setSelection(selected);
        selectedId = voices.isEmpty() ? null : voices.get(selected).id;
        updateVoiceState();
    }

    private VoiceProfiles.Profile selectedVoice() {
        for (VoiceProfiles.Profile voice : voices) if (voice.id.equals(selectedId)) return voice;
        return null;
    }

    private void updateVoiceState() {
        if (voiceState == null) return;
        VoiceProfiles.Profile p = selectedVoice();
        voiceState.setText(p == null ? "등록한 목소리가 없습니다." : "참조 음성 특징 저장됨 · " + String.format(Locale.KOREA, "약 %.1f초", p.codes.length * 0.08) + "\n대본: " + p.transcript);
    }

    private void updateModelState() {
        modelState.setText(ready ? "✓ 모델 준비 완료 · 로컬 사용 가능" : "모델을 아직 준비하지 않았습니다");
        downloadButton.setText(ready ? "모델 준비 완료" : "음성 모델 내려받기 / 이어받기");
    }

    private void play(File file, String name) {
        if (file == null || !file.isFile() || busy || recording) return;
        stopPlayback();
        try {
            MediaPlayer next = new MediaPlayer();
            player = next;
            next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            next.setDataSource(file.getAbsolutePath());
            next.setOnPreparedListener(readyPlayer -> {
                if (player == readyPlayer && !destroyed) { readyPlayer.start(); status.setText(name + " 재생 중…"); updateButtons(); }
            });
            next.setOnCompletionListener(done -> { if (player == done) { stopPlayback(); status.setText(name + " 재생 완료"); } });
            next.setOnErrorListener((failed, what, extra) -> { if (player == failed) stopPlayback(); status.setText("음성을 재생하지 못했습니다 (" + what + ")."); return true; });
            next.prepareAsync();
            updateButtons();
        } catch (Exception error) { stopPlayback(); status.setText("재생 오류: " + error.getMessage()); }
    }

    private void stopPlayback() {
        MediaPlayer previous = player; player = null;
        if (previous != null) { try { previous.stop(); } catch (IllegalStateException ignored) { } previous.release(); }
        if (stopPlaybackButton != null) updateButtons();
    }

    private void export() {
        if (generatedFile == null || !generatedFile.isFile() || busy) return;
        exportFile = generatedFile;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/wav");
        intent.putExtra(Intent.EXTRA_TITLE, "my-voice-" + System.currentTimeMillis() + ".wav");
        startActivityForResult(intent, EXPORT_REQUEST);
    }

    private interface Work { String run(AtomicBoolean cancelled, long id) throws Exception; }

    private void runTask(String description, boolean cancellable, Work work) {
        runTask(description, cancellable, work, null);
    }

    private void runTask(String description, boolean cancellable, Work work, Runnable afterSuccess) {
        if (busy || recording || destroyed) return;
        busy = true;
        long id = ++operationId;
        AtomicBoolean token = new AtomicBoolean(false);
        cancellation = token;
        operationStarted = SystemClock.elapsedRealtime();
        taskProgress = description;
        status.setText(description);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setIndeterminate(true);
        cancelButton.setVisibility(cancellable ? View.VISIBLE : View.GONE);
        cancelButton.setEnabled(cancellable);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        log(description);
        updateButtons();
        main.removeCallbacks(ticker); main.post(ticker);
        worker.execute(() -> {
            String finalMessage;
            boolean failed = false;
            try {
                crashDiagnostics.initialize();
                crashDiagnostics.begin(description);
                finalMessage = work.run(token, id);
            }
            catch (OutOfMemoryError error) {
                failed = true;
                crashDiagnostics.handled(error);
                releaseEngine();
                finalMessage = "메모리가 부족합니다. 다른 앱을 종료하고 더 짧은 녹음·문장으로 다시 시도해 주세요.";
            } catch (LinkageError error) {
                failed = true;
                crashDiagnostics.handled(error);
                finalMessage = "기기의 음성 엔진을 실행하지 못했습니다. 진단 정보를 복사해 알려 주세요.";
            } catch (Exception error) {
                failed = true;
                crashDiagnostics.handled(error);
                finalMessage = token.get()
                        ? "작업을 취소했습니다. 기존 목소리와 완성 음성은 그대로 보관합니다."
                        : error instanceof SocketTimeoutException
                        ? "모델 서버 연결이 지연되었습니다. 네트워크를 확인하고 다운로드를 다시 누르면 이어받습니다."
                        : "오류: " + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            }
            String complete = finalMessage;
            boolean hasFailed = failed;
            crashDiagnostics.finish(token.get() ? "cancelled" : failed ? "handled_failure" : "success");
            post(id, () -> {
                busy = false; cancellation = null;
                main.removeCallbacks(ticker);
                progressBar.setVisibility(View.GONE);
                cancelButton.setVisibility(View.GONE);
                clock.setText("기기 안에서 처리");
                String shown = token.get() ? "작업을 취소했습니다. 기존 목소리와 완성 음성은 그대로 보관합니다." : complete;
                status.setText(shown);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                log((hasFailed || token.get() ? "중단: " : "완료: ") + shown);
                updateButtons();
                if (!hasFailed && !token.get() && foreground && afterSuccess != null) afterSuccess.run();
                dispatchPendingDocument();
            });
        });
    }

    private void report(long id, String message) {
        post(id, () -> {
            if (cancellation != null && cancellation.get()) return;
            taskProgress = message;
            status.setText(message);
        });
    }

    private void reportEngine(long id, String message) {
        crashDiagnostics.stage(message);
        report(id, message);
    }

    private void copyDiagnostics() {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText("Voice Lab diagnostics", crashDiagnostics.report() + "\n\n이번 실행 기록\n" + diagnostics));
        status.setText("진단 정보를 복사했습니다. 다시 종료된다면 앱을 다시 열고 이 내용을 보내 주세요.");
    }

    private void post(long id, Runnable action) {
        main.post(() -> { if (!destroyed && operationId == id) action.run(); });
    }

    private void cancelTask(String message) {
        if (cancellation == null) return;
        cancellation.set(true);
        VoiceEngine local = engine;
        if (local != null) local.cancelCurrent();
        cancelButton.setEnabled(false);
        status.setText(message);
    }

    private static void check(AtomicBoolean token) throws InterruptedIOException {
        if (token.get()) throw new InterruptedIOException("작업을 취소했습니다.");
    }

    private void releaseEngine() {
        VoiceEngine previous = engine; engine = null;
        if (previous != null) { try { previous.close(); } catch (Exception ignored) { } }
    }

    private void updateButtons() {
        if (downloadButton == null || cancelButton == null) return;
        boolean idle = !busy && !recording;
        downloadButton.setEnabled(idle && !ready);
        recordButton.setEnabled(!busy && (recording || !recorder.isRecording()));
        recordButton.setText(recording ? "■  녹음 끝내기" : "●  이 문장 녹음하기");
        importButton.setEnabled(idle);
        previewReferenceButton.setEnabled(idle && referenceFile != null && referenceFile.isFile());
        registerButton.setEnabled(idle && ready && referenceFile != null && referenceFile.isFile());
        nameField.setEnabled(idle); transcriptField.setEnabled(idle); textField.setEnabled(idle);
        shortScriptButton.setEnabled(idle);
        voiceSelector.setEnabled(idle && !voices.isEmpty());
        VoiceProfiles.Profile profile = selectedVoice();
        generateButton.setEnabled(idle && ready && profile != null);
        deleteVoiceButton.setEnabled(idle && profile != null);
        previewVoiceButton.setEnabled(idle && profile != null && originalAudio(profile).isFile());
        boolean hasOriginal = rawGeneratedFile != null && rawGeneratedFile.isFile();
        previewResultButton.setEnabled(idle && hasOriginal);
        previewRawResultButton.setEnabled(idle && hasOriginal);
        exportButton.setEnabled(idle && hasOriginal);
        speedSlider.setEnabled(idle); pitchSlider.setEnabled(idle); endLiftSlider.setEnabled(idle);
        gentlePresetButton.setEnabled(idle); resetEffectsButton.setEnabled(idle); moodButton.setEnabled(idle);
        stopPlaybackButton.setEnabled(player != null);
        updateEffectLabels();
    }

    private void log(String message) {
        diagnostics.append(message).append('\n');
        if (diagnostics.length() > 10000) diagnostics.delete(0, diagnostics.length() - 8000);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode == MICROPHONE_REQUEST) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) toggleRecording();
            else status.setText("녹음하려면 마이크 권한이 필요합니다. 파일 가져오기는 권한 없이 사용할 수 있습니다.");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == IMPORT_REQUEST) pendingImport = data.getData();
        if (requestCode == EXPORT_REQUEST) pendingExport = data.getData();
        dispatchPendingDocument();
    }

    private void dispatchPendingDocument() {
        if (busy || recording || destroyed || !foreground) return;
        if (pendingExport != null) {
            Uri destination = pendingExport;
            pendingExport = null;
            if (exportFile == null || !exportFile.isFile()) {
                status.setText("저장할 합성 음성을 찾을 수 없습니다. 다시 생성한 뒤 WAV로 저장해 주세요.");
                return;
            }
            File source = exportFile;
            runTask("WAV 파일을 저장하는 중…", false, (token, id) -> {
                try (FileInputStream input = new FileInputStream(source);
                     OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) throw new IOException("선택한 위치에 파일을 쓸 수 없습니다.");
                    byte[] bytes = new byte[65536]; int count;
                    while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
                }
                return "선택한 위치에 WAV 파일을 저장했습니다.";
            });
        } else if (pendingImport != null) {
            Uri source = pendingImport;
            pendingImport = null;
            acceptAudio(source);
        }
    }

    private void saveDraft() {
        getPreferences(MODE_PRIVATE).edit()
                .putString("name", nameField.getText().toString())
                .putString("transcript", transcriptField.getText().toString())
                .putString("text", textField.getText().toString())
                .putString("selected", selectedId)
                .putString("reference", referenceFile == null ? null : referenceFile.getAbsolutePath())
                .putString("generated", generatedFile == null ? null : generatedFile.getAbsolutePath())
                .putString("raw_generated", rawGeneratedFile == null ? null : rawGeneratedFile.getAbsolutePath())
                .putInt("speed_step", speedSlider.getProgress())
                .putInt("pitch_step", pitchSlider.getProgress())
                .putInt("end_step", endLiftSlider.getProgress())
                .putFloat("rendered_speed", renderedSettings.speed)
                .putFloat("rendered_pitch", renderedSettings.pitchSemitones)
                .putFloat("rendered_end", renderedSettings.endLiftSemitones)
                .putFloat("rendered_audio_seconds", (float) renderedAudioSeconds)
                .putFloat("effects_seconds", (float) effectsElapsedSeconds)
                .putString("result", resultState.getText().toString()).apply();
    }

    private File privateFile(String path) {
        if (path == null) return null;
        try {
            File file = new File(path).getCanonicalFile();
            String canonical = file.getPath();
            boolean owned = canonical.startsWith(getFilesDir().getCanonicalPath() + File.separator)
                    || canonical.startsWith(getCacheDir().getCanonicalPath() + File.separator);
            return owned && file.isFile() ? file : null;
        } catch (IOException ignored) { return null; }
    }

    private void restoreUiState(Bundle state) {
        android.content.SharedPreferences draft = getPreferences(MODE_PRIVATE);
        nameField.setText(state != null ? state.getString("name", "내 목소리 1") : draft.getString("name", "내 목소리 1"));
        transcriptField.setText(state != null ? state.getString("transcript", SCRIPT) : draft.getString("transcript", SCRIPT));
        textField.setText(state != null ? state.getString("text", textField.getText().toString()) : draft.getString("text", textField.getText().toString()));
        selectedId = state != null ? state.getString("selected") : draft.getString("selected", null);
        referenceFile = privateFile(state != null ? state.getString("reference") : draft.getString("reference", null));
        if (referenceFile == null && LEGACY_SCRIPT.equals(transcriptField.getText().toString())) transcriptField.setText(SCRIPT);
        generatedFile = privateFile(state != null ? state.getString("generated") : draft.getString("generated", null));
        rawGeneratedFile = privateFile(state != null ? state.getString("raw_generated") : draft.getString("raw_generated", null));
        // In versions through 0.1.2, the one saved generation was always unmodified.
        if (rawGeneratedFile == null && !draft.contains("raw_generated") && (state == null || !state.containsKey("raw_generated"))) rawGeneratedFile = generatedFile;
        if (generatedFile == null) generatedFile = rawGeneratedFile;
        restoringEffectControls = true;
        speedSlider.setProgress(state != null ? state.getInt("speed_step", 4) : draft.getInt("speed_step", 4));
        pitchSlider.setProgress(state != null ? state.getInt("pitch_step", 6) : draft.getInt("pitch_step", 6));
        endLiftSlider.setProgress(state != null ? state.getInt("end_step", 0) : draft.getInt("end_step", 0));
        restoringEffectControls = false;
        try {
            renderedSettings = new VoiceAudioEffects.Settings(
                    state != null ? state.getFloat("rendered_speed", 1f) : draft.getFloat("rendered_speed", 1f),
                    state != null ? state.getFloat("rendered_pitch", 0f) : draft.getFloat("rendered_pitch", 0f),
                    state != null ? state.getFloat("rendered_end", 0f) : draft.getFloat("rendered_end", 0f));
        } catch (IllegalArgumentException error) {
            renderedSettings = VoiceAudioEffects.Settings.DEFAULT;
            generatedFile = rawGeneratedFile;
        }
        if (generatedFile != null && generatedFile.equals(rawGeneratedFile)) renderedSettings = VoiceAudioEffects.Settings.DEFAULT;
        renderedAudioSeconds = state != null ? state.getFloat("rendered_audio_seconds", 0f) : draft.getFloat("rendered_audio_seconds", 0f);
        effectsElapsedSeconds = state != null ? state.getFloat("effects_seconds", 0f) : draft.getFloat("effects_seconds", 0f);
        exportFile = state != null ? privateFile(state.getString("export")) : null;
        if (generatedFile != null) resultState.setText(state != null ? state.getString("result", "이전 생성 결과가 있습니다.") : draft.getString("result", "이전 생성 결과가 있습니다."));
        if (referenceFile != null) recordingState.setText("이전에 준비한 녹음이 있습니다. 6초보다 길다면 ‘짧은 예문으로 새 녹음 준비’를 눌러 다시 녹음해 주세요.");
        if (state != null) {
            String input = state.getString("pendingImport"), output = state.getString("pendingExport");
            if (input != null) pendingImport = Uri.parse(input);
            if (output != null) pendingExport = Uri.parse(output);
        }
        updateButtons();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("name", nameField.getText().toString());
        state.putString("transcript", transcriptField.getText().toString());
        state.putString("text", textField.getText().toString());
        state.putString("selected", selectedId);
        state.putString("reference", referenceFile == null ? null : referenceFile.getAbsolutePath());
        state.putString("generated", generatedFile == null ? null : generatedFile.getAbsolutePath());
        state.putString("raw_generated", rawGeneratedFile == null ? null : rawGeneratedFile.getAbsolutePath());
        state.putInt("speed_step", speedSlider.getProgress());
        state.putInt("pitch_step", pitchSlider.getProgress());
        state.putInt("end_step", endLiftSlider.getProgress());
        state.putFloat("rendered_speed", renderedSettings.speed);
        state.putFloat("rendered_pitch", renderedSettings.pitchSemitones);
        state.putFloat("rendered_end", renderedSettings.endLiftSemitones);
        state.putFloat("rendered_audio_seconds", (float) renderedAudioSeconds);
        state.putFloat("effects_seconds", (float) effectsElapsedSeconds);
        state.putString("export", exportFile == null ? null : exportFile.getAbsolutePath());
        state.putString("result", resultState.getText().toString());
        state.putString("pendingImport", pendingImport == null ? null : pendingImport.toString());
        state.putString("pendingExport", pendingExport == null ? null : pendingExport.toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        waitForRecorderRelease();
        dispatchPendingDocument();
    }

    private void waitForRecorderRelease() {
        if (destroyed || !foreground || recording) return;
        updateButtons();
        if (recorder.isRecording()) main.postDelayed(this::waitForRecorderRelease, 100);
    }

    @Override protected void onPause() {
        foreground = false;
        saveDraft();
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        stopPlayback();
        if (recording) {
            recording = false;
            recorder.cancel();
            recordingState.setText("화면을 벗어나 진행 중인 녹음을 취소했습니다. 문장을 처음부터 다시 녹음해 주세요.");
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            updateButtons();
        }
        if (busy) cancelTask("화면을 벗어나 진행 중인 작업을 취소합니다. 잠시 기다려 주세요.");
    }

    @Override protected void onDestroy() {
        destroyed = true;
        recorder.cancel(); stopPlayback();
        if (cancellation != null) cancellation.set(true);
        VoiceEngine local = engine;
        if (local != null) local.cancelCurrent();
        main.removeCallbacksAndMessages(null);
        worker.execute(() -> {
            releaseEngine();
            File pending = unpublishedOutput;
            if (pending != null) pending.delete();
            unpublishedOutput = null;
            File pendingAdjusted = unpublishedAdjustedOutput;
            if (pendingAdjusted != null) pendingAdjusted.delete();
            unpublishedAdjustedOutput = null;
        });
        worker.shutdown();
        super.onDestroy();
    }

    private LinearLayout card(LinearLayout parent, String number, String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(background(Color.WHITE, 18));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(18);
        parent.addView(card, params);
        TextView heading = text((number == null ? "" : number + "  ") + title, 20, INK, true);
        card.addView(heading);
        View spacer = new View(this); card.addView(spacer, new LinearLayout.LayoutParams(1, dp(12)));
        return card;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextColor(color); view.setTextSize(size);
        view.setLineSpacing(dp(3), 1);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void label(LinearLayout parent, String value) { marginAdd(parent, text(value, 13, INK, true), 16); }

    private SeekBar effectSlider(LinearLayout parent, int maximum, int initial, String description) {
        SeekBar slider = new SeekBar(this);
        slider.setMax(maximum); slider.setProgress(initial);
        slider.setContentDescription(description);
        slider.setProgressTintList(android.content.res.ColorStateList.valueOf(TEAL));
        slider.setThumbTintList(android.content.res.ColorStateList.valueOf(TEAL));
        parent.addView(slider, new LinearLayout.LayoutParams(-1, dp(48)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) { onEffectControlsChanged(); }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        return slider;
    }

    private EditText edit(LinearLayout parent, String value, int lines, int max) {
        EditText input = new EditText(this);
        input.setText(value); input.setTextSize(15); input.setTextColor(INK);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setBackground(background(0xffeef4f5, 10));
        input.setMinLines(lines); input.setMaxLines(lines + 3);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | (lines > 1 ? android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES : android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        marginAdd(parent, input, 8);
        return input;
    }

    private Button button(LinearLayout parent, String title, boolean primary, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(title); button.setTextSize(14); button.setAllCaps(false);
        button.setMinHeight(dp(48)); button.setPadding(dp(12), dp(9), dp(12), dp(9));
        button.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{0xff8b9ba3, primary ? Color.WHITE : TEAL}));
        button.setBackgroundTintList(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{0xffe4ebed, primary ? TEAL : 0xffe9f5f2}));
        button.setBackground(background(primary ? TEAL : 0xffe9f5f2, 11));
        button.setOnClickListener(action);
        marginAdd(parent, button, 10);
        return button;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable;
    }

    private void marginAdd(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(top); parent.addView(view, params);
    }

    private int dp(float value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }
}
